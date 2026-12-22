package com.jose.yotuve

import android.content.Context
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * Pantalla web vinculada por QR (la página de GitHub Pages, en tele, ordenador o tablet).
 * El móvil busca y saca los enlaces; la web solo los reproduce. Se hablan por un tema privado del puente de
 * yotuve (carpeta puente/, en tu Debian; pub/sub por HTTP): el móvil escribe en "<id>a" y lee "<id>b"; la web al revés.
 */
object Screen {
    /** Único puente con el que habla la app: un QR no puede llevarla a otro servidor. */
    private const val SRV = "https://yotuve.canetloroig.info"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val plain = "text/plain; charset=utf-8".toMediaType()
    private val http by lazy {
        // El puente da señales cada 20 s: si pasan 50 sin nada, la conexión está muerta (cambio de wifi a datos…) y se rehace
        Http.client.newBuilder().readTimeout(50, TimeUnit.SECONDS).build()
    }

    /** Hay una pantalla vinculada: lo que se reproduce va a ella y el móvil hace de mando. */
    var on by mutableStateOf(false); private set
    /** "tv", "desktop", "tablet"… cuando la web se ha presentado; null si aún no. */
    var kind by mutableStateOf<String?>(null); private set
    /** El usuario ha pulsado pausa desde el móvil (solo para el icono). */
    var paused by mutableStateOf(false)
    /** Última posición que ha comunicado la web (segundos) y de qué vídeo. */
    var lastPos = 0L; private set
    var lastId: String? = null; private set

    var onEnded: ((String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null
    /** La web se ha (re)conectada sin nada reproduciéndose: hay que volver a mandarle lo actual. */
    var onWebReady: (() -> Unit)? = null
    var onUnlinked: (() -> Unit)? = null

    @Volatile private var id: String? = null
    private var job: Job? = null
    private val seq = java.util.concurrent.atomic.AtomicInteger()   // varias respuestas se envían a la vez

    private fun prefs() = App.instance.getSharedPreferences("pantalla", Context.MODE_PRIVATE)

    fun init() {
        id = prefs().getString("id", null)
        if (id != null) { on = true; listen() }
    }

    /** Texto del QR (JSON {y,t,s}) o el código escrito a mano (12 letras/cifras, con o sin guiones). */
    fun link(text: String): Boolean {
        var code: String? = null
        val t = text.trim()
        if (t.startsWith("{")) {
            runCatching { JSONObject(t) }.getOrNull()?.let { o ->
                code = o.optString("t").ifBlank { null }
                if (o.optString("s", SRV).trimEnd('/') != SRV) return false
            }
        } else code = t.lowercase().replace("-", "").replace(" ", "")
        val c = code?.takeIf { Regex("[a-z0-9]{12}").matches(it) } ?: return false
        unlink(silent = true)
        id = c
        prefs().edit().putString("id", c).remove("srv").apply()
        on = true; kind = null; paused = false
        listen()
        scope.launch { send(JSONObject().put("t", "link").put("name", Build.MODEL ?: "tu móvil")) }
        onWebReady?.invoke()
        return true
    }

    fun unlink(silent: Boolean = false, fromWeb: Boolean = false) {
        val old = id
        val had = old != null
        // Con el código viejo por delante: al vincular otra pantalla, el aviso no debe llegarle a la nueva
        if (old != null) scope.launch { send(JSONObject().put("t", "bye"), old) }
        job?.cancel(); job = null
        id = null; on = false; kind = null; paused = false
        prefs().edit().remove("id").apply()
        if (fromWeb) {
            // Se ha cortado allí: se avisa aquí, sin que el móvil se ponga a sonar por su cuenta
            if (Music.active) Music.stop()
            android.widget.Toast.makeText(App.instance, "La pantalla web se ha desvinculado", android.widget.Toast.LENGTH_LONG).show()
        } else if (had && !silent) onUnlinked?.invoke()
    }

    // ---------- Lo que se manda a la web
    fun playVideo(v: Video, st: Streams, posMs: Long) {
        paused = false; lastId = v.id; lastPos = posMs / 1000
        val o = JSONObject().put("t", "play").put("mode", "video").put("id", v.id).put("title", v.title)
            .put("ch", v.channel).put("pos", posMs / 1000.0).put("v", st.video).put("thumb", v.thumb)
        st.audio?.let { o.put("a", it) }
        if (st.audio != null && st.videos.isNotEmpty()) {
            val a = JSONArray(); st.videos.forEach { a.put(JSONObject().put("h", it.height).put("u", it.url)) }
            o.put("hs", a)
        }
        scope.launch { send(o) }
    }

    fun playMusic(t: Track, url: String) {
        paused = false; lastId = t.id; lastPos = 0
        val o = JSONObject().put("t", "play").put("mode", "music").put("id", t.id ?: "").put("title", t.title)
            .put("ch", t.artist).put("pos", 0).put("a", url).put("thumb", t.thumb ?: "")
        scope.launch { send(o) }
    }

    /** pause, play, toggle, seek (v = segundos relativos), seekto (v = segundos), stop. */
    fun cmd(c: String, v: Double? = null) {
        if (c == "pause") paused = true else if (c == "play") paused = false else if (c == "toggle") paused = !paused
        scope.launch { send(JSONObject().put("t", "cmd").put("c", c).apply { v?.let { put("v", it) } }) }
    }

    // ---------- Red
    /** Respuesta a una petición de la web (ver Remote). */
    fun reply(o: JSONObject) = send(o)

    private fun send(o: JSONObject, to: String? = id) {
        val i = to ?: return
        val s = o.toString()
        val url = "$SRV/${i}a"
        if (s.length <= 2800) { post(url, s); return }
        // El servicio limita cada mensaje a 4 KB: los enlaces de YouTube son largos, se parten en trozos
        val m = seq.incrementAndGet().toString() + System.currentTimeMillis().toString(36)
        val parts = s.chunked(2400)
        parts.forEachIndexed { k, p -> post(url, JSONObject().put("p", m).put("i", k).put("n", parts.size).put("d", p).toString()) }
    }

    private fun post(url: String, body: String) {
        runCatching {
            http.newCall(Request.Builder().url(url).post(body.toRequestBody(plain)).build()).execute().use { }
        }
    }

    private fun listen() {
        job?.cancel()
        val i = id ?: return
        job = scope.launch {
            var wait = 2000L
            while (isActive) {
                try {
                    val req = Request.Builder().url("$SRV/${i}b/json").build()
                    http.newCall(req).execute().use { r ->
                        if (!r.isSuccessful) throw java.io.IOException("puente ${r.code}")
                        wait = 2000L
                        val src = r.body?.source() ?: return@use
                        while (isActive) {
                            val line = src.readUtf8Line() ?: break
                            if (line.isBlank()) continue
                            runCatching { handle(JSONObject(line)) }
                        }
                    }
                } catch (_: Exception) { }
                delay(wait); wait = (wait * 2).coerceAtMost(30_000L)
            }
        }
    }

    private fun handle(ev: JSONObject) {
        if (ev.optString("event") != "message") return
        val d = runCatching { JSONObject(ev.optString("message")) }.getOrNull() ?: return
        when (d.optString("t")) {
            "hello" -> {
                kind = d.optString("kind").ifBlank { null }
                scope.launch { send(JSONObject().put("t", "link").put("name", Build.MODEL ?: "tu móvil")) }
                if (d.isNull("playing") || d.optString("playing").isBlank()) onWebReady?.invoke()
            }
            "st" -> {
                d.optString("id").takeIf(Safe::videoId)?.let { lastId = it }
                lastPos = d.optLong("pos")
                paused = !d.optBoolean("playing", true)
                val id = lastId
                if (id != null && Music.active.not()) Positions.save(id, lastPos * 1000, d.optLong("dur") * 1000)
            }
            "rpc" -> Remote.handle(d)
            "bye" -> { val from = id; scope.launch(Dispatchers.Main) { if (from != null && id == from) unlink(fromWeb = true) } }   // desvinculada desde la web
            "end" -> finished(d.optString("id"), null)
            "err" -> finished(d.optString("id"), "La pantalla no pudo reproducir esa canción, paso a la siguiente")
        }
    }

    /** Acabó o falló en la web. La música sigue desde aquí: así avanza aunque la pantalla de la app esté cerrada. */
    private fun finished(id: String, error: String?) {
        scope.launch(Dispatchers.Main) {
            when {
                Music.active -> if (Music.current?.id == id) {
                    if (error != null) { Music.status = error; Music.skipFailed() }
                    else { Music.played(); if (Music.repeat == 2) Music.playAt(Music.index) else Music.next() }
                }
                error == null -> onEnded?.invoke(id)
                else -> onError?.invoke(id)
            }
        }
    }
}
