package com.jose.yotuve

import android.os.Build
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject

/**
 * La interfaz completa de la web: la web pide ("busca esto", "dame el inicio", "pon esta canción") y el móvil
 * responde con lo que ya sabe hacer. Los datos (historial, lista de música, posiciones) se quedan en el móvil.
 * Mensaje de la web: {t:"rpc", i:<n>, m:"<método>", a:{…}}; respuesta: {t:"res", i:<n>, ok:true, d:<datos>}.
 */
object Remote {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    /** Peticiones a la vez como mucho: una web con fallos (o alguien con el código) no puede ahogar el móvil. */
    private val slots = Semaphore(8)
    private val done = Lru<String, Boolean>(400)
    /** Un vídeo pedido desde la web empieza: el móvil cierra el suyo si lo había. */
    var onRemotePlay: (() -> Unit)? = null

    private var ahead: kotlinx.coroutines.Job? = null
    /** Enlaces por adelantado de lo que probablemente se va a abrir (solo con wifi; una petición pequeña por vídeo). */
    private fun prefetch(list: List<Video>) {
        if (!Repo.unmetered()) return
        ahead?.cancel(); ahead = scope.launch { list.forEach { Repo.prefetchLinks(it) } }
    }

    fun handle(d: JSONObject) {
        val i = d.optInt("i"); val s = d.optString("s")
        // Acuse de recibo: si no le llega, la web repite la petición (con el mismo número: aquí no se hace dos veces)
        if (s.isNotEmpty()) {
            Screen.reply(JSONObject().put("t", "ack").put("i", i).put("s", s))
            if (synchronized(done) { done.put("$s:$i", true) } != null) return
        }
        val m = d.optString("m"); val a = d.optJSONObject("a") ?: JSONObject()
        scope.launch {
            val res = JSONObject().put("t", "res").put("i", i).put("s", s)
            try { res.put("ok", true).put("d", slots.withPermit { run(m, a) }) }
            catch (e: CancellationException) { throw e }
            catch (e: Throwable) { res.put("ok", false).put("e", (e.message ?: e.javaClass.simpleName).lineSequence().first().take(140)) }
            Screen.reply(res)
        }
    }

    // ---------- Conversión de datos (formato corto para que quepa en pocos mensajes)
    private fun card(v: Video) = JSONObject().put("id", v.id).put("t", v.title).put("c", v.channel).apply {
        v.duration?.let { put("d", it) }; v.views?.let { put("v", it) }
        fmtAgo(v.timestamp)?.let { put("a", it) }
        Positions.progress(v.id)?.let { put("p", Math.round(it * 100) / 100.0) }
        Repo.reason(v.id)?.let { put("w", it.take(120)) }
    }
    private fun cards(l: List<Video>) = JSONArray().also { a -> l.forEach { a.put(card(it)) } }
    private fun id(a: JSONObject): String = a.getString("id").also { require(Safe.videoId(it)) { "vídeo no válido" } }
    private fun text(a: JSONObject, k: String) = a.optString(k).take(300)
    private fun video(a: JSONObject) = Video(id(a), text(a, "t"), text(a, "c"),
        a.optLong("d", -1).takeIf { it >= 0 }, a.optLong("v", -1).takeIf { it >= 0 },
        "https://i.ytimg.com/vi/${a.getString("id")}/hqdefault.jpg")
    private fun track(a: JSONObject) = Track(id(a), text(a, "t"), text(a, "c"), a.optLong("d", -1).takeIf { it >= 0 })

    /** Una canción por su vídeo o, si aún no se le ha buscado (importada de Spotify), por su puesto en la lista. */
    private fun song(a: JSONObject): Track = if (a.optString("id").isNotEmpty()) track(a)
        else Music.queue.getOrNull(a.optInt("i", -1))?.takeIf { it.title == a.optString("t") } ?: error("esa canción ya no está en la lista")
    private fun choices(l: List<DlChoice>, id: String?) = JSONArray().also { a -> l.forEach { c ->
        a.put(JSONObject().put("q", c.key).put("l", c.label).put("n", c.note).put("s", fmtSize(c.size) ?: "").put("h", Downloads.has(id, c.key))) } }

    private fun musicState(): JSONObject {
        val q = JSONArray()
        Music.queue.take(300).forEach { t ->
            q.put(JSONObject().put("id", t.id ?: "").put("t", t.title).put("c", t.artist).apply {
                t.duration?.let { put("d", it) }; if (t.auto) put("x", 1)
            })
        }
        val r = JSONObject()
        Music.queue.take(300).forEach { t -> t.id?.let { id -> Music.ratings[id]?.r?.let { v -> if (v != 0) r.put(id, v) } } }
        return JSONObject().put("q", q).put("i", Music.index).put("on", Music.active).put("sh", Music.shuffle)
            .put("rp", Music.repeat).put("vibe", Music.vibe).put("r", r).put("st", Music.status ?: "")
            .put("dj", JSONObject().put("on", Dj.on).put("lv", Dj.level))
    }

    private suspend fun main(f: () -> Unit) = withContext(Dispatchers.Main) { f() }

    private suspend fun run(m: String, a: JSONObject): Any = when (m) {
        "ping" -> JSONObject().put("name", Build.MODEL ?: "móvil").put("music", musicState())

        // ----- Inicio, búsqueda, historial
        "home" -> {
            val hist = History.list()
            val items = if (a.optBoolean("cache")) FeedCache.load().takeIf { it.isNotEmpty() } ?: Repo.home(hist).also { FeedCache.save(it) }
                        else Repo.home(hist).also { FeedCache.save(it) }
            prefetch(items.take(4))
            JSONObject().put("items", cards(items)).put("cont", cards(hist.filter { Positions.get(it.id) > 0 }.take(12)))
        }
        "search" -> {
            val q = a.getString("q").take(200); val start = a.optInt("start", 1).coerceIn(1, 1000)
            if (start == 1 && a.optBoolean("user", true)) Searches.add(q)
            JSONObject().put("items", cards(Repo.search(q, 20, start).also { if (start == 1) prefetch(it.take(3)) }))
        }
        "suggest" -> JSONObject().put("items", JSONArray(Repo.suggestions(a.getString("q").take(200)).take(8)))
        "history" -> JSONObject().put("items", cards(History.list()))

        // ----- Ficha de un vídeo: descripción, comentarios y relacionados
        "video" -> {
            val v = video(a)
            val d = runCatching { Innertube.details(v) }.getOrNull() ?: Repo.detailsFallback(v)
            val rel = d?.related?.takeIf { it.size >= 5 }?.let { Repo.relatedFrom(it, v) }
                ?: runCatching { Repo.related(v) }.getOrDefault(emptyList())
            val avatar = d?.channelId?.let { id -> withTimeoutOrNull(3000) { Repo.channelAvatar(id) } }
            prefetch(rel.take(1))   // el que sigue solo al acabar
            val o = JSONObject().put("rel", cards(rel.take(24)))
            if (d != null) {
                o.put("desc", d.description.take(1500)).put("ch", d.channel)
                d.likes?.let { o.put("likes", it) }; d.date?.let { o.put("date", it) }; d.views?.let { o.put("views", it) }
                d.channelUrl?.let { o.put("curl", it) }; d.followers?.let { o.put("fol", it) }
                d.commentCount?.let { o.put("nc", it) }; avatar?.let { o.put("av", it) }
                val cs = JSONArray()
                d.comments.take(20).forEach { c -> cs.put(JSONObject().put("a", c.author).put("x", c.text.take(500)).put("l", c.likes ?: 0).put("tm", c.time)) }
                o.put("com", cs)
            }
            o
        }
        "channel" -> {
            val c = Repo.channel(a.getString("url"), a.optInt("start", 1).coerceIn(1, 5000))
            JSONObject().put("name", c.name).put("url", c.url).put("av", c.avatar ?: "").put("ban", c.banner ?: "")
                .put("fol", c.followers ?: 0).put("desc", c.description.take(500)).put("items", cards(c.videos))
        }

        // ----- Reproducir un vídeo en la pantalla web
        "play" -> {
            val v = video(a)
            History.add(v)
            main { onRemotePlay?.invoke(); if (Music.active) Music.stop(); PlayerHolder.current()?.pause() }
            val from = System.currentTimeMillis()
            val retry = a.optInt("retry")   // la web pide otros enlaces: YouTube le ha rechazado los de antes
            val st = try { if (retry > 0) Repo.webStreams(v, retry) else Repo.fastStreams(v) } catch (e: CancellationException) { throw e }
                catch (e: Throwable) { Repo.invalidate(v.id); throw e }
            Screen.playVideo(v, st, if (a.has("pos")) (a.optDouble("pos", 0.0) * 1000).toLong().coerceAtLeast(0) else Positions.get(v.id))
            JSONObject().put("ok", true).put("how", Diag.links).also { Diag.log("${v.id} web: enviado a los ${fmtSec(System.currentTimeMillis() - from)}") }
        }
        "diag" -> JSONObject().put("x", Diag.measure().take(9000))
        // El ratón (o el mando) está sobre un vídeo: se van pidiendo los enlaces. Con «now» ya se ha pulsado
        "warm" -> {
            val v = video(a)
            if (a.optBoolean("now")) runCatching { Repo.fastStreams(v) } else Repo.prefetchLinks(v)
            JSONObject()
        }

        // Acabó (o falló) lo que sonaba en la web. Como petición, con acuse de recibo: si se perdiera, la música se pararía
        "ended" -> {
            Screen.finished(id(a), if (a.optBoolean("err")) "La pantalla no pudo reproducir esa canción, paso a la siguiente" else null)
            JSONObject()
        }

        // ----- Música
        "music" -> musicState()
        "music.search" -> JSONObject().put("items", cards(Innertube.musicSearch(a.getString("q").take(200)).map { it.video }.take(25)))
        "music.add" -> { main { Music.add(track(a)) }; musicState() }
        "music.playNow" -> {   // al final de la lista, y suena esa
            main { val t = track(a); val i = Music.queue.indexOfFirst { it.id == t.id }
                if (i >= 0) Music.playAt(i) else { Music.add(t); Music.playAt(Music.queue.lastIndex) } }
            delay(300); musicState()
        }
        "music.play" -> { main { Music.playAt(a.getInt("i")) }; delay(300); musicState() }
        "music.next" -> { main { Music.next() }; delay(300); musicState() }
        "music.prev" -> { main { Music.prev() }; delay(300); musicState() }
        "music.toggle" -> { main { Music.toggle() }; musicState() }
        "music.shuffle" -> { main { Music.toggleShuffle() }; musicState() }
        "music.repeat" -> { main { if (a.has("v")) Music.changeRepeat(a.getInt("v")) else Music.cycleRepeat() }; musicState() }
        "music.like" -> { main { Music.like() }; musicState() }
        "music.dislike" -> { main { Music.dislike() }; delay(300); musicState() }
        "music.remove" -> { main { Music.remove(a.getInt("i")) }; musicState() }
        "music.vibe" -> { main { Music.updateVibe(a.optString("v").take(200)) }; musicState() }
        "lyrics" -> Lyrics.find(track(a), a.optDouble("d", 0.0).takeIf { it > 0 })
        "dj" -> { main { if (a.has("lv")) Dj.changeLevel(a.getInt("lv")); if (a.has("on")) Dj.set(a.getBoolean("on")) }; delay(150); musicState() }
        "dj.next" -> { val id = a.optString("id"); var o = JSONObject(); main { o = Music.webNext(id) }; o }
        "dj.went" -> { val id = a.optString("id"); main { Music.webWent(id, a.optInt("n", -1)) }; musicState() }
        "music.clear" -> { main { Music.clear() }; musicState() }

        // ----- Descargas: en el móvil o, pasando por el puente, en el ordenador donde está la web
        "dl.options" -> {
            val vid = a.optString("k") == "v"
            val r = JSONObject().put("m", !Repo.unmetered()).put("last", Downloads.lastChoice(vid))
            if (a.optBoolean("all")) r.put("a", choices(DlPlan.audio(null, Music.queue.sumOf { it.duration ?: 210L }), null)).put("n", Music.queue.size)
            else {
                val t = if (vid) null else song(a)
                val v = if (vid) video(a) else t!!.id?.let { Video(it, t.title, t.artist, t.duration, null, "") }
                val st = v?.let { try { Repo.fastStreams(it) } catch (e: CancellationException) { throw e } catch (_: Exception) { null } }
                if (vid) r.put("v", choices(st?.let { DlPlan.video(it) } ?: listOf(1080, 720, 480, 360).map { DlChoice("v$it", "${it}p", "", null) }, v?.id))
                r.put("a", choices(DlPlan.audio(st, v?.duration ?: t?.duration), v?.id))
            }
        }
        "dl.start" -> {
            val q = a.getString("q").also { require(DlPlan.valid(it)) { "calidad no válida" } }
            val web = a.optString("w").ifEmpty { null }?.also { require(Regex("[a-z0-9]{32,64}").matches(it)) { "clave no válida" } }
            var k = ""
            if (a.optString("k") == "v") { val v = video(a); main { k = Downloads.add(v, q, send = web) } }
            else { val t = song(a); main { k = Downloads.add(t, q, send = web) } }
            JSONObject().put("k", k)
        }
        "dl.all" -> { val q = a.getString("q"); require(DlPlan.isAudio(q)) { "calidad no válida" }
            var n = 0; main { n = Downloads.addAll(Music.queue, q) }; JSONObject().put("n", n) }
        "dl.state" -> JSONObject().put("l", JSONArray().also { l ->
            Downloads.items.let { all -> all.filter { it.active }.take(20) + all.filter { !it.active }.takeLast(10) }.forEach { d ->
                l.put(JSONObject().put("k", d.key).put("t", d.title.take(120)).put("s", d.state.name).put("p", (d.progress * 100).toInt()).put("n", d.label).put("w", d.send != null)) }
        }).put("left", Downloads.items.count { it.active })
        "dl.cancel" -> { val k = a.optString("k"); main { if (k.isEmpty()) Downloads.cancelAll() else Downloads.cancel(k) }; JSONObject() }
        else -> throw IllegalArgumentException("método desconocido: $m")
    }
}
