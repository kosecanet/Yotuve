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
    const val SRV = "https://yotuve.canetloroig.info"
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
    @Volatile private var call: okhttp3.Call? = null
    /** Última señal del puente y último mensaje de la web (reloj desde el arranque). */
    @Volatile private var lastSignal = 0L
    @Volatile var lastWeb = 0L; private set
    private fun clock() = android.os.SystemClock.elapsedRealtime()

    /** Mientras la web pide cosas, el móvil no se duerme (se suelta solo a los 3 minutos sin nada). */
    private val wake by lazy {
        App.instance.getSystemService(android.os.PowerManager::class.java)
            .newWakeLock(android.os.PowerManager.PARTIAL_WAKE_LOCK, "yotuve:pantalla").apply { setReferenceCounted(false) }
    }

    /** Todo lo que se manda sale por aquí de uno en uno: así llega en orden (un «para» no adelanta a un «reproduce»). */
    private class Out(val to: String, val parts: List<String>, val at: Long)
    private val outbox = kotlinx.coroutines.channels.Channel<Out>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    private val seq = java.util.concurrent.atomic.AtomicInteger()   // varias respuestas se envían a la vez

    private fun prefs() = App.instance.getSharedPreferences("pantalla", Context.MODE_PRIVATE)

    fun init() {
        id = prefs().getString("id", null)
        scope.launch { for (m in outbox) runCatching { deliver(m) } }
        if (id != null) { on = true; listen() }
        // Al cambiar de red (wifi ↔ datos) la conexión vieja ya no sirve: se rehace al momento
        runCatching {
            App.instance.getSystemService(android.net.ConnectivityManager::class.java)
                .registerDefaultNetworkCallback(object : android.net.ConnectivityManager.NetworkCallback() {
                    private var first = true   // el primer aviso es la red que ya había
                    override fun onAvailable(network: android.net.Network) { 
                        if (first) { first = false; return }
                        Repo.forgetLinks(); Music.forgetLinks()
                        if (id != null) listen()
                    }
                })
        }
    }

    /** Al abrir la app: si la conexión lleva rato callada (Android la congeló), se rehace sin esperar. */
    fun wakeUp() { if (id != null && clock() - lastSignal > 25_000) listen() }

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
        hello()
        onWebReady?.invoke()
        ScreenService.start(App.instance)
        return true
    }

    fun unlink(silent: Boolean = false, fromWeb: Boolean = false) {
        val old = id
        val had = old != null
        // Con el código viejo por delante: al vincular otra pantalla, el aviso no debe llegarle a la nueva
        if (old != null) send(JSONObject().put("t", "bye"), old)
        job?.cancel(); job = null; call?.cancel()
        ScreenService.stop(App.instance)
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
            // Las muy pequeñas no se usan en una pantalla: sin ellas el mensaje pesa menos y llega antes
            val a = JSONArray(); st.videos.filter { it.height >= 360 }.ifEmpty { st.videos }.forEach { a.put(JSONObject().put("h", it.height).put("u", it.url)) }
            o.put("hs", a)
        }
        send(o)
    }

    fun playMusic(t: Track, url: String) {
        paused = false; lastId = t.id; lastPos = 0
        val o = JSONObject().put("t", "play").put("mode", "music").put("id", t.id ?: "").put("title", t.title)
            .put("ch", t.artist).put("pos", 0).put("a", url).put("thumb", t.thumb ?: "")
        send(o)
    }

    /** pause, play, toggle, seek (v = segundos relativos), seekto (v = segundos), stop. */
    fun cmd(c: String, v: Double? = null) {
        if (c == "pause") paused = true else if (c == "play") paused = false else if (c == "toggle") paused = !paused
        send(JSONObject().put("t", "cmd").put("c", c).apply { v?.let { put("v", it) } })
    }

    /** DJ Opus: que la web diga esto con su voz, o que mezcle ya con otra canción. */
    fun say(text: String) = send(JSONObject().put("t", "say").put("say", text))
    fun mix(o: JSONObject) = send(o.put("t", "mix"))
    /** La web ha pasado sola a esta canción (mezcla del DJ). */
    fun went(t: Track) { paused = false; lastId = t.id; lastPos = 0 }

    private var changed: Job? = null
    /** La lista de música ha cambiado (también por canciones añadidas solas): la web la vuelve a pedir. */
    fun musicChanged() {
        if (id == null) return
        changed?.cancel()
        changed = scope.launch { delay(400); send(JSONObject().put("t", "music")) }
    }

    // ---------- Red
    /** Respuesta a una petición de la web (ver Remote). */
    fun reply(o: JSONObject) = send(o)
    private fun hello() = send(JSONObject().put("t", "link").put("name", Build.MODEL ?: "tu móvil"))

    private fun send(o: JSONObject, to: String? = id) {
        val i = to ?: return
        val s = o.toString()
        val now = clock()
        if (s.length <= 2800) { outbox.trySend(Out(i, listOf(s), now)); return }
        // El servicio limita cada mensaje a 4 KB: los enlaces de YouTube son largos, se parten en trozos
        val m = seq.incrementAndGet().toString() + System.currentTimeMillis().toString(36)
        val parts = s.chunked(2400)
        outbox.trySend(Out(i, parts.mapIndexed { k, p -> JSONObject().put("p", m).put("i", k).put("n", parts.size).put("d", p).toString() }, now))
    }

    /** Entrega un mensaje; si falla la red o el puente pide calma, insiste. Lo que lleva 40 s esperando ya no sirve. */
    private suspend fun deliver(m: Out) = kotlinx.coroutines.coroutineScope {
        // Los trozos de un mensaje van a la vez (la web los junta por su número); los mensajes, de uno en uno
        m.parts.chunked(6).forEach { some -> some.map { launch { post(m, it) } }.forEach { it.join() } }
    }

    private suspend fun post(m: Out, body: String) {
        for (pause in longArrayOf(400, 1500, 4000, 0)) {
            if (clock() - m.at > 40_000) return
            val code = runCatching {
                http.newCall(Request.Builder().url("$SRV/${m.to}a").post(body.toRequestBody(plain)).build()).execute().use { it.code }
            }.getOrDefault(0)
            if (code in 200..299 || code == 403 || code == 404 || code == 413) return
            delay(pause)
        }
    }

    private fun listen() {
        job?.cancel(); call?.cancel()
        val i = id ?: return
        lastSignal = clock()
        job = scope.launch {
            var wait = 2000L
            while (isActive) {
                try {
                    val req = Request.Builder().url("$SRV/${i}b/json").build()
                    val c = http.newCall(req)
                    if (!isActive) return@launch
                    call = c
                    c.execute().use { r ->
                        if (!r.isSuccessful) throw java.io.IOException("puente ${r.code}")
                        wait = 2000L
                        val src = r.body?.source() ?: return@use
                        while (isActive) {
                            val line = src.readUtf8Line() ?: break
                            if (!isActive) return@launch
                            lastSignal = clock()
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
        if (ev.optString("event") == "open") { hello(); return }   // (re)conectado: la web repite lo que tuviera pendiente
        if (ev.optString("event") != "message") return
        val d = runCatching { JSONObject(ev.optString("message")) }.getOrNull() ?: return
        lastWeb = clock(); runCatching { wake.acquire(180_000) }
        when (d.optString("t")) {
            "hello" -> {
                kind = d.optString("kind").ifBlank { null }
                hello()
                if (d.isNull("playing") || d.optString("playing").isBlank()) onWebReady?.invoke()
            }
            "st" -> {
                val vid = d.optString("id").takeIf(Safe::videoId); val pos = d.optLong("pos")
                // Lo visto en la web también cuenta para los recomendados
                if (vid != null && vid == lastId && !Music.active && pos - lastPos in 1..90) WatchTime.add(vid, (pos - lastPos).toInt())
                if (vid != null) { lastId = vid; if (pos > lastPos) Repo.linkWorked(vid) }
                lastPos = pos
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
    fun finished(id: String, error: String?) {
        scope.launch(Dispatchers.Main) {
            when {
                Music.active -> if (Music.current?.id == id) {
                    if (error != null) { if (!Music.retryCurrent()) { Music.status = error; Music.skipFailed() } }
                    else { Music.played(); if (Music.repeat == 2) Music.playAt(Music.index) else Music.next() }
                }
                error == null -> onEnded?.invoke(id)
                else -> onError?.invoke(id)
            }
        }
    }
}
