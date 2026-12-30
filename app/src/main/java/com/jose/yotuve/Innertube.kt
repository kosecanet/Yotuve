package com.jose.yotuve

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Búsqueda directa en YouTube (la misma API que usa la web), sin arrancar Python/yt-dlp:
 * mucho más rápida y trae la fecha de subida ("hace 3 días"), que yt-dlp no da en las búsquedas.
 * Si falla, Repo vuelve a usar yt-dlp.
 */
object Innertube {
    private const val VERSION = "2.20251110.00.00"
    private val conts = Lru<String, String?>(40)   // página siguiente de cada búsqueda

    private fun lang() = java.util.Locale.getDefault().language.ifBlank { "es" }
    private fun country() = java.util.Locale.getDefault().country.ifBlank { "ES" }

    /** Busca [q]. Con [next] = true devuelve la página siguiente de la última búsqueda de [q]. */
    /** Filtro de YouTube "subidos esta semana" (para tendencias sobre un tema). */
    const val THIS_WEEK = "EgIIAw%3D%3D"
    /** Filtro de YouTube "subidos este mes". */
    const val THIS_MONTH = "EgIIBA%3D%3D"

    suspend fun search(q: String, next: Boolean = false, params: String? = null,
                       track: Boolean = true): List<Video> = withContext(Dispatchers.IO) {
        val body = JSONObject().put("context", JSONObject().put("client", JSONObject()
            .put("clientName", "WEB").put("clientVersion", VERSION).put("hl", lang()).put("gl", country())))
        if (next) {
            val token = synchronized(conts) { conts[q] } ?: return@withContext emptyList()
            body.put("continuation", token)
        } else {
            body.put("query", q)
            params?.let { body.put("params", java.net.URLDecoder.decode(it, "UTF-8")) }
        }
        val json = JSONObject(Http.post("https://www.youtube.com/youtubei/v1/search?prettyPrint=false", body.toString(), webHeaders(), readTimeoutMs = 10000))
        val out = ArrayList<Video>()
        var token: String? = null
        walk(json) { key, obj ->
            when (key) {
                "videoRenderer" -> parseVideo(obj)?.let { out += it }
                "lockupViewModel" -> parseLockup(obj)?.let { out += it }   // formato nuevo de YouTube
                "continuationCommand" -> if (token == null) token = obj.optString("token").ifBlank { null }
            }
        }
        if (track) synchronized(conts) { conts[q] = token }   // track=false: no pisa la paginación de la búsqueda del usuario
        out.distinctBy { it.id }
    }

    private fun webHeaders() = mapOf(
        "User-Agent" to "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/130 Safari/537.36",
        "X-YouTube-Client-Name" to "1", "X-YouTube-Client-Version" to VERSION,
        "Accept-Language" to "${lang()}-${country()},${lang()};q=0.9",
        "Cookie" to "SOCS=CAI; CONSENT=YES+cb")

    private fun post(endpoint: String, body: JSONObject): JSONObject =
        JSONObject(Http.post("https://www.youtube.com/youtubei/v1/$endpoint?prettyPrint=false", body.toString(), webHeaders(), readTimeoutMs = 8000))

    private fun ctx() = JSONObject().put("client", JSONObject()
        .put("clientName", "WEB").put("clientVersion", VERSION).put("hl", lang()).put("gl", country()))

    /**
     * Datos del vídeo (descripción, visitas, fecha, canal, suscriptores, "me gusta", nº de comentarios)
     * directamente de YouTube: 2 peticiones HTTP rápidas, sin Python. Va en paralelo con yt-dlp.
     */
    suspend fun details(v: Video): Details = withContext(Dispatchers.IO) {
        val body = JSONObject().put("context", ctx()).put("videoId", v.id)
        val (player, next) = kotlinx.coroutines.coroutineScope {
            val n = async { runCatching { post("next", JSONObject().put("context", ctx()).put("videoId", v.id)) }.getOrNull() }
            post("player", body) to n.await()
        }
        val vd = player.optJSONObject("videoDetails")
        val mf = player.optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")
        val dateIso = mf?.optString("publishDate")?.ifBlank { null } ?: mf?.optString("uploadDate")?.ifBlank { null }
        val ts = dateIso?.let { d ->
            runCatching {
                java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                    .parse(d.take(10))!!.time / 1000
            }.getOrNull()
        }
        val date = dateIso?.take(10)?.split("-")?.takeIf { it.size == 3 }?.let { "${it[2]}/${it[1]}/${it[0]}" }
        var subs: Long? = null; var comments: Long? = null
        if (next != null) walk(next) { k, o ->
            if (k == "subscriberCountText" && subs == null) subs = text(o)?.let(::parseCount)
            if (k == "commentsEntryPointHeaderRenderer" && comments == null) comments = text(o.optJSONObject("commentCount"))?.let(::parseCount)
        }
        val likes = next?.toString()?.let { raw ->
            Regex(""""likeCount":"(\d+)"""").find(raw)?.groupValues?.get(1)?.toLongOrNull()
                ?: Regex(""""likeCountIfIndifferentNumber":"(\d+)"""").find(raw)?.groupValues?.get(1)?.toLongOrNull()
        }
        val channelId = vd?.optString("channelId")?.ifBlank { null }
        // Recomendados que da YouTube para este vídeo (vienen en la misma respuesta)
        val rel = ArrayList<Video>()
        if (next != null) walk(next) { k, o ->
            when (k) {
                "compactVideoRenderer" -> parseVideo(o)?.let { rel += it }
                "lockupViewModel" -> parseLockup(o)?.let { rel += it }
            }
        }
        Details(
            description = vd?.optString("shortDescription") ?: "",
            likes = likes, date = date,
            channel = vd?.optString("author")?.ifBlank { null } ?: v.channel,
            channelUrl = channelId?.let { "https://www.youtube.com/channel/$it" },
            followers = subs, commentCount = comments, comments = emptyList(),
            channelId = channelId, timestamp = ts,
            views = vd?.optString("viewCount")?.toLongOrNull(),
            related = rel.filter { it.id != v.id }.distinctBy { it.id },
        )
    }

    // ---------- Enlaces directos (sin Python) con clientes de YouTube que no necesitan JavaScript ni sesión
    private data class Cli(val name: String, val id: Int, val version: String, val ua: String, val make: String,
                           val model: String, val sdk: Int?, val os: String, val osVersion: String)

    /** Texto de _base.py del yt-dlp instalado (null si no se puede leer). */
    private val ytdlpBase: String? by lazy { YtdlpDir.read("yt_dlp/extractor/youtube/_base.py") }

    /**
     * Datos de un cliente, leídos del propio yt-dlp instalado en la app (así, cuando yt-dlp se actualiza porque
     * YouTube cambia algo, esto también); si no se puede, los valores conocidos [def].
     */
    private fun load(key: String, def: Cli): Cli = runCatching {
        val src = ytdlpBase ?: return@runCatching def
        val i = src.indexOf("'$key': {").takeIf { it >= 0 } ?: return@runCatching def
        val block = src.substring(i, minOf(src.length, i + 1500))
        fun g(k: String) = Regex("""'$k':\s*'([^']+)'""").find(block)?.groupValues?.get(1)
        Cli(def.name, def.id, g("clientVersion") ?: def.version, g("userAgent") ?: def.ua, g("deviceMake") ?: def.make,
            g("deviceModel") ?: def.model,
            if (def.sdk == null) null else Regex("""'androidSdkVersion':\s*(\d+)""").find(block)?.groupValues?.get(1)?.toIntOrNull() ?: def.sdk,
            g("osName") ?: def.os, g("osVersion") ?: def.osVersion)
    }.getOrDefault(def)

    private val vr: Cli by lazy {
        load("android_vr", Cli("ANDROID_VR", 28, "1.65.10", "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; " +
            "Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip", "Oculus", "Quest 3", 32, "Android", "12L"))
    }
    /** El que usa hoy yt-dlp cuando no hay JavaScript: da los enlaces ya listos si se le presenta una visita. */
    private val vision: Cli by lazy {
        load("visionos", Cli("VISIONOS", 101, "1.02", "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 " +
            "(KHTML, like Gecko) Version/26.0 Safari/605.1.15", "Apple", "RealityDevice17,1", null, "visionOS", "26.5.23O471"))
    }
    /** Para los vídeos «para niños»: YouTube no se los da a los otros dos (es lo mismo que hace yt-dlp). */
    private val kids: Cli by lazy {
        load("ios_producer", Cli("IOS_PRODUCER", 92, "0.147.945", "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            "Apple", "iPhone16,2", null, "iPhone", "18.3.2.22D82"))
    }
    /** Lee ya los datos de los clientes (abre el fichero de yt-dlp una sola vez, al iniciar). */
    fun init() { vision; vr; kids }

    /** Resultado de pedir los enlaces directamente: [st] null si no los dio, y entonces [why] dice por qué. */
    class Direct(val st: Streams?, val why: String = "", val client: String = "") {
        /** YouTube ha dicho que no a este vídeo (no es un fallo de red). */
        val refused get() = st == null && (why.startsWith("estado") || why.startsWith("no vale"))
    }

    // Si YouTube deja de aceptar las peticiones directas, se descansa un rato en vez de perder tiempo en cada vídeo
    private var refused = 0; private var broken = 0
    @Volatile private var restUntil = 0L
    val directResting get() = System.currentTimeMillis() < restUntil
    private fun rest(min: Long) { refused = 0; broken = 0; restUntil = System.currentTimeMillis() + min * 60_000 }
    /** Un enlace directo no se dejó reproducir: con tres, se descansa una hora. */
    @Synchronized fun linkFailed() { if (++broken >= 3) rest(60) }
    /** Un enlace directo ha sonado bien. */
    @Synchronized fun linkWorked() { broken = 0 }
    /** Red nueva: puede que aquí sí. */
    @Synchronized fun networkChanged() { YtVisit.forget(); refused = 0; broken = 0; restUntil = 0 }
    @Synchronized private fun noteRefused() { if (++refused >= 4) rest(20) }

    /**
     * Enlaces para reproducir pedidos directamente a YouTube (una petición HTTP, sin Python). null si no da
     * enlaces para ese vídeo (entonces se usa yt-dlp).
     */
    suspend fun streams(v: Video, maxHeight: Int, with: YtVisit.Visit? = null): Direct {
        if (directResting) return Direct(null, "estado en pausa")
        val t0 = System.currentTimeMillis()
        val visit = with ?: visit()
        fun ok(st: Streams, who: String): Direct { synchronized(this) { refused = 0 }; return Direct(st, "", who) }
        val (st, why) = streamsWith(vision, v, maxHeight, visit)
        if (st != null) return ok(st, "visionos")
        // No disponible para este cliente: casi siempre, un vídeo infantil
        var also = ""
        if ("UNPLAYABLE" in why || "ERROR" in why) {
            Diag.hard = v
            val (k, whyKids) = streamsWith(kids, v, maxHeight, visit)
            if (k != null) return ok(k, "ios_producer")
            also = "; infantil: $whyKids"
        }
        // Pide sesión con una visita que ya tiene un rato: se abre otra y se prueba una vez más
        if ("LOGIN" in why && "(edad)" !in why && visit != null && visit.age > 10 * 60_000)
            streamsWith(vision, v, maxHeight, visit(60_000)).first?.let { return ok(it, "visionos (visita nueva)") }
        // El otro cliente, solo si no ha sido un «no» y queda tiempo
        if ("estado" !in why && System.currentTimeMillis() - t0 < 2500)
            streamsWith(vr, v, maxHeight, visit).first?.let { return ok(it, "vr") }
        if ("LOGIN" in why && "(edad)" !in why) noteRefused()
        return Direct(null, why + also + if (visit == null) " sin visita" else "")
    }

    /** Para el medidor: un cliente concreto, sin contar aciertos ni fallos. */
    suspend fun probe(who: String, v: Video): Pair<Streams?, String> = streamsWith(when (who) { "visionos" -> vision; "ios_producer" -> kids; else -> vr }, v, 1080, visit())

    /** La visita, sin esperar más de 2,5 s a que se abra (sigue abriéndose para el siguiente vídeo). */
    private suspend fun visit(maxAge: Long? = null): YtVisit.Visit? {
        val job = App.instance.scope.async { if (maxAge != null) YtVisit.get(maxAge) else YtVisit.get() }
        return kotlinx.coroutines.withTimeoutOrNull(2500) { job.await() }
    }

    private suspend fun streamsWith(c: Cli, v: Video, maxHeight: Int, visit: YtVisit.Visit?): Pair<Streams?, String> = withContext(Dispatchers.IO) {
        var why = ""
        val cl = JSONObject().put("clientName", c.name).put("clientVersion", c.version)
            .put("deviceMake", c.make).put("deviceModel", c.model)
            .put("userAgent", c.ua).put("osName", c.os).put("osVersion", c.osVersion)
            .put("hl", lang()).put("timeZone", "UTC").put("utcOffsetMinutes", 0)
        c.sdk?.let { cl.put("androidSdkVersion", it) }
        val body = JSONObject().put("context", JSONObject().put("client", cl))
            .put("videoId", v.id).put("contentCheckOk", true).put("racyCheckOk", true)
            .put("playbackContext", JSONObject().put("contentPlaybackContext", JSONObject().put("html5Preference", "HTML5_PREF_WANTS")))
        val j = JSONObject(try {
            Http.post("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body.toString(), mapOf(
                "User-Agent" to c.ua, "X-YouTube-Client-Name" to c.id.toString(), "X-YouTube-Client-Version" to c.version,
                "Origin" to "https://www.youtube.com") + (visit?.let { mapOf("X-Goog-Visitor-Id" to it.id, "Cookie" to it.cookies) } ?: emptyMap()),
                readTimeoutMs = 5000)
        } catch (e: kotlinx.coroutines.CancellationException) { throw e
        } catch (e: Exception) { why = e.message?.take(40) ?: e.javaClass.simpleName; return@withContext null to why })
        val play = j.optJSONObject("playabilityStatus"); val ps = play?.optString("status")
        if (ps != "OK") {
            val age = Regex("(?i)\\bage\\b|\\bedad\\b").containsMatchIn(play?.optString("reason") ?: "")
            why = "estado $ps" + (if (age) " (edad)" else "") + (play?.optString("reason")?.take(50)?.ifBlank { null }?.let { ": $it" } ?: ""); return@withContext null to why
        }
        val sd = j.optJSONObject("streamingData") ?: run { why = "sin streamingData"; return@withContext null to why }
        fun list(a: JSONArray?) = (0 until (a?.length() ?: 0)).map { a!!.getJSONObject(it) }.filter { it.has("url") }
        val adaptive = list(sd.optJSONArray("adaptiveFormats"))
        if (adaptive.isEmpty()) why = "formatos sin url"
        val videos = adaptive.filter { "avc1" in it.optString("mimeType") && it.optInt("height") in 144..maxHeight }
            .groupBy { it.optInt("height") }
            .map { (h, l) -> VFormat(h, l.maxBy { it.optLong("bitrate") }.getString("url")) }
            .sortedBy { it.height }
        // Con varios idiomas, el original (no un doblaje); y sin la versión con el volumen comprimido
        val mp4a = adaptive.filter { it.optString("mimeType").startsWith("audio/mp4") }
        val audio = mp4a.filter { it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault") != false && !it.optBoolean("isDrc") }
            .ifEmpty { mp4a }.maxByOrNull { it.optLong("bitrate") }
        val sound = adaptive.filter { it.optString("mimeType").startsWith("audio/") }
        val audios = sound.filter { it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault") != false && !it.optBoolean("isDrc") }
            .ifEmpty { sound }.mapNotNull {
                val m = it.optString("mimeType")
                val ext = if ("mp4a" in m) "m4a" else if ("opus" in m) "webm" else return@mapNotNull null
                AFormat(ext, (it.optLong("averageBitrate", it.optLong("bitrate")) / 1000).toInt(), it.getString("url"))
            }
        if (videos.isNotEmpty() && audio != null)
            return@withContext Streams(videos.last().url, audio.getString("url"), v.title, videos, c.ua,
                dash = runCatching { dashManifest(adaptive, maxHeight) }.getOrNull(), audios = audios, visit = visit) to ""
        // Solo calidad básica (vídeo+audio juntos, 360p): sirve para empezar ya; luego se sube de calidad
        val prog = list(sd.optJSONArray("formats")).maxByOrNull { it.optInt("height") } ?: return@withContext null to why
        Streams(prog.getString("url"), null, v.title, emptyList(), c.ua, visit = visit) to ""
    }

    /**
     * Manifiesto DASH (como hace NewPipe) con todas las calidades H.264 y el audio. Con él, el reproductor
     * arranca en una calidad baja (empieza al instante) y va subiendo sola sin cortes según la conexión
     * y el tamaño de la pantalla. null si a algún formato le faltan los datos necesarios.
     */
    private fun dashManifest(adaptive: List<JSONObject>, maxHeight: Int): String? {
        fun range(o: JSONObject, k: String) = o.optJSONObject(k)?.let { "${it.optString("start")}-${it.optString("end")}" }
        fun codecs(o: JSONObject) = Regex("""codecs="([^"]+)"""").find(o.optString("mimeType"))?.groupValues?.get(1)
        fun esc(u: String) = u.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        val ok = adaptive.filter { range(it, "initRange") != null && range(it, "indexRange") != null && codecs(it) != null }
        val vids = ok.filter { "avc1" in it.optString("mimeType") && it.optInt("height") in 144..maxHeight }
            .groupBy { it.optInt("height") }.map { (_, l) -> l.maxBy { it.optLong("bitrate") } }
        var auds = ok.filter { it.optString("mimeType").startsWith("audio/mp4") }
        // Vídeos con varios idiomas de audio: solo el original
        if (auds.any { it.has("audioTrack") }) auds = auds.filter { it.optJSONObject("audioTrack")?.optBoolean("audioIsDefault") == true }
        auds = auds.filter { "drc" !in it.optString("xtags") }
        if (vids.isEmpty() || auds.isEmpty()) return null
        val durMs = (vids + auds).firstNotNullOfOrNull { it.optString("approxDurationMs").toLongOrNull() } ?: return null
        val sb = StringBuilder()
        sb.append("""<?xml version="1.0" encoding="UTF-8"?><MPD xmlns="urn:mpeg:dash:schema:mpd:2011" """)
        sb.append("""profiles="urn:mpeg:dash:profile:isoff-on-demand:2011" type="static" minBufferTime="PT1.5S" """)
        sb.append("""mediaPresentationDuration="PT${durMs / 1000.0}S"><Period>""")
        sb.append("""<AdaptationSet mimeType="video/mp4" subsegmentAlignment="true">""")
        for (f in vids) {
            sb.append("""<Representation id="v${f.optInt("itag")}" codecs="${codecs(f)}" bandwidth="${f.optLong("bitrate")}" """)
            sb.append("""width="${f.optInt("width")}" height="${f.optInt("height")}" frameRate="${f.optInt("fps", 30)}">""")
            sb.append("<BaseURL>${esc(f.getString("url"))}</BaseURL>")
            sb.append("""<SegmentBase indexRange="${range(f, "indexRange")}"><Initialization range="${range(f, "initRange")}"/></SegmentBase></Representation>""")
        }
        sb.append("</AdaptationSet><AdaptationSet mimeType=\"audio/mp4\" subsegmentAlignment=\"true\">")
        for (f in auds) {
            sb.append("""<Representation id="a${f.optInt("itag")}" codecs="${codecs(f)}" bandwidth="${f.optLong("bitrate")}" """)
            sb.append("""audioSamplingRate="${f.optString("audioSampleRate", "44100")}">""")
            sb.append("""<AudioChannelConfiguration schemeIdUri="urn:mpeg:dash:23003:3:audio_channel_configuration:2011" value="${f.optInt("audioChannels", 2)}"/>""")
            sb.append("<BaseURL>${esc(f.getString("url"))}</BaseURL>")
            sb.append("""<SegmentBase indexRange="${range(f, "indexRange")}"><Initialization range="${range(f, "initRange")}"/></SegmentBase></Representation>""")
        }
        sb.append("</AdaptationSet></Period></MPD>")
        return sb.toString()
    }

    /** Solo los recomendados de YouTube para un vídeo (una petición rápida, sin Python). */
    suspend fun related(id: String): List<Video> = withContext(Dispatchers.IO) {
        val next = post("next", JSONObject().put("context", ctx()).put("videoId", id))
        val rel = ArrayList<Video>()
        walk(next) { k, o ->
            when (k) {
                "compactVideoRenderer" -> parseVideo(o)?.let { rel += it }
                "lockupViewModel" -> parseLockup(o)?.let { rel += it }
            }
        }
        rel.filter { it.id != id }.distinctBy { it.id }
    }

    // ---------- YouTube Music (solo canciones)
    private const val MUSIC_VERSION = "1.20251110.01.00"

    /** Tipo de vídeo en YouTube Music: ATV = grabación de estudio, OMV = videoclip oficial, UGC = subido por usuarios. */
    data class Song(val video: Video, val type: String)

    private fun musicPost(endpoint: String, body: JSONObject): JSONObject =
        JSONObject(Http.post("https://music.youtube.com/youtubei/v1/$endpoint?prettyPrint=false", body.toString(),
            webHeaders() + mapOf("Origin" to "https://music.youtube.com", "Referer" to "https://music.youtube.com/",
                "X-YouTube-Client-Name" to "67", "X-YouTube-Client-Version" to MUSIC_VERSION),
            what = "YouTube Music", readTimeoutMs = 8000))

    private fun musicCtx(hl: String = lang()) = JSONObject().put("client", JSONObject()
        .put("clientName", "WEB_REMIX").put("clientVersion", MUSIC_VERSION).put("hl", hl).put("gl", country()))

    private fun musicType(o: JSONObject): String {
        var t = ""
        walk(o) { k, obj -> if (k == "watchEndpointMusicConfig" && t.isEmpty()) t = obj.optString("musicVideoType") }
        return t.removePrefix("MUSIC_VIDEO_TYPE_")
    }

    /**
     * La "radio" de YouTube Music para una canción: canciones de estilo parecido (como la cola de reproducción
     * de YouTube Music). Solo canciones: cada una con su tipo (estudio, videoclip, usuario).
     */
    suspend fun musicRadio(id: String): List<Song> = withContext(Dispatchers.IO) {
        val j = musicPost("next", JSONObject().put("context", musicCtx()).put("videoId", id)
            .put("playlistId", "RDAMVM$id").put("isAudioOnly", true))
        val out = ArrayList<Song>()
        walk(j) { k, o ->
            if (k == "playlistPanelVideoRenderer") {
                val vid = o.optString("videoId").takeIf { it.length == 11 } ?: return@walk
                val artist = o.optJSONObject("longBylineText")?.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: ""
                out += Song(Video(vid, text(o.optJSONObject("title")) ?: "", artist,
                    text(o.optJSONObject("lengthText"))?.let(::parseDuration), null,
                    "https://i.ytimg.com/vi/$vid/hqdefault.jpg"), musicType(o))
            }
        }
        out.filter { it.video.id != id }.distinctBy { it.video.id }
    }

    /** Buscar solo canciones en YouTube Music (para encontrar las de Spotify y el botón "+"). */
    suspend fun musicSearch(q: String): List<Song> = withContext(Dispatchers.IO) {
        val j = musicPost("search", JSONObject().put("context", musicCtx()).put("query", q)
            .put("params", java.net.URLDecoder.decode("EgWKAQIIAWoKEAkQBRAKEAMQBA%3D%3D", "UTF-8")))   // filtro "Canciones"
        songRows(j)
    }

    /** Las canciones de una respuesta de YouTube Music: resultados de búsqueda o contenido de una lista. */
    private fun songRows(j: JSONObject): List<Song> {
        val out = ArrayList<Song>()
        walk(j) { k, o ->
            if (k == "musicResponsiveListItemRenderer") {
                var vid: String? = o.optJSONObject("playlistItemData")?.optString("videoId")?.takeIf { it.length == 11 }
                if (vid == null) walk(o) { kk, oo -> if (kk == "watchEndpoint" && vid == null) vid = oo.optString("videoId").takeIf { it.length == 11 } }
                val id = vid ?: return@walk
                if ("GREY_OUT" in o.optString("musicItemRendererDisplayPolicy")) return@walk   // no disponible aquí
                val cols = o.optJSONArray("flexColumns") ?: return@walk
                fun runs(a: JSONArray?, i: Int, kind: String) = a?.optJSONObject(i)?.optJSONObject(kind)?.optJSONObject("text")?.optJSONArray("runs")
                fun col(i: Int) = runs(cols, i, "musicResponsiveListItemFlexColumnRenderer")
                val title = col(0)?.optJSONObject(0)?.optString("text") ?: return@walk
                val runs = col(1)
                val parts = (0 until (runs?.length() ?: 0)).map { runs!!.getJSONObject(it).optString("text") }
                    .filter { it.isNotBlank() && it.trim() != "•" && it.trim() != "&" && it.trim() != "," }
                // En la búsqueda la duración va con el artista; en una lista, en su propia columna
                val time = parts.lastOrNull { Regex("""^\d+:\d\d(:\d\d)?$""").matches(it.trim()) }
                    ?: runs(o.optJSONArray("fixedColumns"), 0, "musicResponsiveListItemFixedColumnRenderer")?.optJSONObject(0)?.optString("text")
                val artist = parts.firstOrNull { it != "Canción" && it != "Song" } ?: ""
                out += Song(Video(id, title, artist, time?.let(::parseDuration), null, "https://i.ytimg.com/vi/$id/hqdefault.jpg"), musicType(o).ifEmpty { "ATV" })
            }
        }
        return out.distinctBy { it.video.id }
    }

    /** Una lista de reproducción de YouTube Music. */
    data class MusicList(val id: String, val title: String)

    /** Busca listas: [featured] las que hace YouTube Music; si no, las de la gente. */
    suspend fun musicLists(q: String, featured: Boolean): List<MusicList> = withContext(Dispatchers.IO) {
        val j = musicPost("search", JSONObject().put("context", musicCtx()).put("query", q)
            .put("params", if (featured) "EgeKAQQoADgBagwQDhAKEAMQBBAJEAU=" else "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU="))
        val out = ArrayList<MusicList>()
        walk(j) { k, o ->
            if (k == "musicResponsiveListItemRenderer") {
                val id = o.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("VL") } ?: return@walk
                val title = text(o.optJSONArray("flexColumns")?.optJSONObject(0)?.optJSONObject("musicResponsiveListItemFlexColumnRenderer")?.optJSONObject("text")) ?: return@walk
                out += MusicList(id, title)
            }
        }
        out.distinctBy { it.id }
    }

    /** Una sección de «ambientes y géneros» de YouTube Music. */
    data class Shelf(val title: String, val params: String)

    /** Las secciones que hay. Se piden en inglés para reconocerlas por su nombre; el país sigue siendo el tuyo. */
    suspend fun musicShelves(): List<Shelf> = withContext(Dispatchers.IO) {
        val j = musicPost("browse", JSONObject().put("context", musicCtx("en")).put("browseId", "FEmusic_moods_and_genres"))
        val out = ArrayList<Shelf>()
        walk(j) { k, o ->
            if (k == "musicNavigationButtonRenderer") {
                val title = text(o.optJSONObject("buttonText")) ?: return@walk
                val p = o.optJSONObject("clickCommand")?.optJSONObject("browseEndpoint")?.optString("params")?.ifBlank { null } ?: return@walk
                out += Shelf(title, p)
            }
        }
        out.distinctBy { it.title }
    }

    /** Las listas de una sección, en el orden en que las pone YouTube Music. */
    suspend fun shelfLists(s: Shelf): List<MusicList> = withContext(Dispatchers.IO) {
        val j = musicPost("browse", JSONObject().put("context", musicCtx("en")).put("browseId", "FEmusic_moods_and_genres_category").put("params", s.params))
        val out = ArrayList<MusicList>()
        walk(j) { k, o ->
            if (k == "musicTwoRowItemRenderer") {
                val id = o.optJSONObject("navigationEndpoint")?.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("VL") } ?: return@walk
                out += MusicList(id, text(o.optJSONObject("title")) ?: return@walk)
            }
        }
        out.distinctBy { it.id }
    }

    /** Las canciones de una lista (las 100 primeras). */
    suspend fun musicList(id: String): List<Song> = withContext(Dispatchers.IO) {
        songRows(musicPost("browse", JSONObject().put("context", musicCtx()).put("browseId", id)))
    }

    /** Etiquetas, descripción, categoría y año de un vídeo/canción (petición ligera). */
    data class Meta(val tags: List<String>, val description: String, val category: String, val year: Int?, val views: Long? = null)

    private val metaCache = Lru<String, Meta>(200)

    suspend fun meta(id: String): Meta? = withContext(Dispatchers.IO) {
        synchronized(metaCache) { metaCache[id] }?.let { return@withContext it }
        val j = runCatching { post("player", JSONObject().put("context", ctx()).put("videoId", id)) }.getOrNull() ?: return@withContext null
        val vd = j.optJSONObject("videoDetails")
        val mf = j.optJSONObject("microformat")?.optJSONObject("playerMicroformatRenderer")
        val kw = vd?.optJSONArray("keywords")
        val desc = vd?.optString("shortDescription") ?: ""
        // Año de la canción: "Released on: 1985-…" / "℗ 1985" en las grabaciones de estudio; si no, fecha de subida
        val year = Regex("""Released on: (\d{4})""").find(desc)?.groupValues?.get(1)?.toIntOrNull()
            ?: Regex("""℗ ?(\d{4})""").find(desc)?.groupValues?.get(1)?.toIntOrNull()
            ?: mf?.optString("publishDate")?.take(4)?.toIntOrNull()
        val m = Meta((0 until (kw?.length() ?: 0)).map { kw!!.getString(it) }, desc, mf?.optString("category") ?: "", year, vd?.optString("viewCount")?.toLongOrNull())
        synchronized(metaCache) { metaCache[id] = m }
        m
    }

    /** Recorre todo el JSON llamando a [f] con cada objeto y su clave. */
    private fun walk(o: Any?, f: (String, JSONObject) -> Unit) {
        when (o) {
            is JSONObject -> o.keys().forEach { k ->
                val v = o.opt(k)
                if (v is JSONObject) f(k, v)
                walk(v, f)
            }
            is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i), f)
        }
    }

    private fun text(o: JSONObject?): String? {
        if (o == null) return null
        o.optString("simpleText").takeIf { it.isNotEmpty() }?.let { return it }
        val runs = o.optJSONArray("runs") ?: return null
        return (0 until runs.length()).joinToString("") { runs.getJSONObject(it).optString("text") }.ifBlank { null }
    }

    private fun parseVideo(v: JSONObject): Video? {
        val id = v.optString("videoId").takeIf { it.length == 11 } ?: return null
        return Video(
            id = id,
            title = text(v.optJSONObject("title")) ?: "",
            channel = text(v.optJSONObject("ownerText")) ?: text(v.optJSONObject("longBylineText")) ?: "",
            duration = text(v.optJSONObject("lengthText"))?.let(::parseDuration),
            views = text(v.optJSONObject("viewCountText"))?.filter { it.isDigit() }?.toLongOrNull(),
            thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            timestamp = text(v.optJSONObject("publishedTimeText"))?.let(::parseAgo),
        )
    }

    /** Formato nuevo de YouTube (lockupViewModel): título, canal, visitas, fecha y duración en "partes". */
    private fun parseLockup(o: JSONObject): Video? {
        if (!o.optString("contentType").contains("VIDEO")) return null
        val id = o.optString("contentId").takeIf { it.length == 11 } ?: return null
        val meta = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel") ?: return null
        val title = meta.optJSONObject("title")?.optString("content") ?: ""
        val parts = ArrayList<String>()
        walk(meta.optJSONObject("metadata")) { k, obj -> if (k == "text") obj.optString("content").takeIf { it.isNotBlank() }?.let { parts += it } }
        var dur: Long? = null
        walk(o.optJSONObject("contentImage")) { k, obj ->
            if (k == "text" || k == "thumbnailBadgeViewModel") {
                val t = obj.optString("content").ifBlank { obj.optString("text") }
                if (dur == null && Regex("""^\d+(:\d\d)+$""").matches(t)) dur = parseDuration(t)
            }
        }
        // El canal va primero; visitas y fecha pueden venir abreviadas ("62 K", "2 d") y sin decir qué son
        val viewsRx = Regex("""visualiz|view|vista|espectador|^[\d.,]+\s?(k|m|mil|mill\.?)?$"""); val agoRx = Regex("""\bhace\b|\bago\b|^\d+\s?(min|h|d|sem|mes|meses|a|w|mo|y)\.?$""")
        val channel = parts.firstOrNull { "hace " !in it.lowercase() && "visualiz" !in it.lowercase() } ?: ""
        val rest = parts.filter { it != channel }
        val ago = rest.firstOrNull { agoRx.containsMatchIn(it.lowercase().trim()) }
        val views = rest.firstOrNull { it != ago && viewsRx.containsMatchIn(it.lowercase().trim()) }
        return Video(id, title, channel, dur,
            views?.let { v -> parseCount(v) }, "https://i.ytimg.com/vi/$id/hqdefault.jpg", ago?.let(::parseAgo))
    }

    /** "1,2 M visualizaciones" / "26.433 views" → número. */
    private fun parseCount(s: String): Long? {
        val t = s.lowercase()
        val num = Regex("""[\d.,]+""").find(t)?.value ?: return null
        val mult = when {
            "mill" in t || Regex("""\d\s?m(\s|$)""").containsMatchIn(t) -> 1_000_000.0   // "1,2 M", "1.2M"
            " mil" in t || Regex("""\d\s?k""").containsMatchIn(t) -> 1_000.0              // "66 mil", "66K"
            else -> 1.0
        }
        return if (mult > 1) num.replace(",", ".").toDoubleOrNull()?.let { (it * mult).toLong() }
        else num.filter { it.isDigit() }.toLongOrNull()
    }

    /** "1:16:16" → segundos. */
    private fun parseDuration(s: String): Long? =
        s.split(":").mapNotNull { it.trim().toLongOrNull() }.takeIf { it.isNotEmpty() }?.fold(0L) { a, n -> a * 60 + n }

    /** "hace 3 días" / "3 days ago" / "Emitido hace 2 semanas" → fecha aproximada (segundos). */
    fun parseAgo(s: String): Long? {
        val t = s.lowercase()
        val n = Regex("""\d+""").find(t)?.value?.toLongOrNull() ?: 1
        val unit = when {
            "segundo" in t || "second" in t -> 1L
            "minuto" in t || "minute" in t -> 60L
            "hora" in t || "hour" in t -> 3600L
            "día" in t || "dia" in t || "day" in t -> 86400L
            "semana" in t || "week" in t -> 7 * 86400L
            "mes" in t || "month" in t -> 30 * 86400L
            "año" in t || "ano" in t || "year" in t -> 365 * 86400L
            Regex("""\d\s?min""").containsMatchIn(t) -> 60L
            Regex("""\d\s?h\b""").containsMatchIn(t) -> 3600L
            Regex("""\d\s?d\b""").containsMatchIn(t) -> 86400L
            Regex("""\d\s?(sem|w)\b""").containsMatchIn(t) -> 7 * 86400L
            Regex("""\d\s?mo\b""").containsMatchIn(t) -> 30 * 86400L
            Regex("""\d\s?[ay]\b""").containsMatchIn(t) -> 365 * 86400L
            else -> return null
        }
        return System.currentTimeMillis() / 1000 - n * unit
    }
}
