package com.jose.yotuve

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.async
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Video(
    val id: String,
    val title: String,
    val channel: String,
    val duration: Long?,      // segundos
    val views: Long?,
    val thumb: String,
    val timestamp: Long? = null,   // fecha de subida (segundos Unix; aproximada en listas)
) {
    val url get() = "https://www.youtube.com/watch?v=$id"
}

/** "hace 3 días", "hace 2 meses"… */
fun fmtAgo(ts: Long?): String? {
    if (ts == null || ts <= 0) return null
    val s = System.currentTimeMillis() / 1000 - ts
    return when {
        s < 3600 -> "hace ${maxOf(1, s / 60)} min"
        s < 86400 -> "hace ${s / 3600} h"
        s < 7 * 86400 -> (s / 86400).let { "hace $it ${if (it == 1L) "día" else "días"}" }
        s < 30 * 86400 -> (s / (7 * 86400)).let { "hace $it ${if (it == 1L) "semana" else "semanas"}" }
        s < 365 * 86400 -> (s / (30 * 86400)).let { "hace $it ${if (it == 1L) "mes" else "meses"}" }
        else -> (s / (365 * 86400)).let { "hace $it ${if (it == 1L) "año" else "años"}" }
    }
}

/** Un formato de vídeo disponible (solo imagen) con su altura en píxeles. */
data class VFormat(val height: Int, val url: String)
/** Una pista de sonido: [ext] "m4a" (AAC) o "webm" (Opus). */
data class AFormat(val ext: String, val kbps: Int, val url: String)

/**
 * Streams separados de vídeo y audio (YouTube ya no da >360p progresivo).
 * [videos] son todas las calidades H.264 disponibles, para cambiar de calidad sin volver a llamar a yt-dlp.
 */
data class Streams(val video: String, val audio: String?, val title: String, val videos: List<VFormat> = emptyList(),
                   val ua: String? = null /* User-Agent con el que se pidieron (enlaces directos) */,
                   val dash: String? = null /* manifiesto con TODAS las calidades: el reproductor elige y sube solo */,
                   val audios: List<AFormat> = emptyList() /* para descargar eligiendo calidad */,
                   val visit: YtVisit.Visit? = null /* visita con la que se pidieron (enlaces directos) */) {
    /** YouTube solo va a dar el primer minuto con estos enlaces. */
    val limited get() = LinkInfo.limited(audio ?: video) || LinkInfo.limited(video)

    /** El formato más pequeño que cubra [target] píxeles de alto (o el mayor si ninguno llega). */
    fun videoFor(target: Int): String {
        if (videos.isEmpty() || audio == null) return video
        return (videos.filter { it.height >= target }.minByOrNull { it.height } ?: videos.maxBy { it.height }).url
    }
}

object Repo {

    private suspend fun waitReady() {
        while (!App.ready) {
            App.initError?.let { error("yt-dlp no pudo iniciarse:\n$it") }
            delay(100)
        }
    }

    /**
     * Ejecuta yt-dlp.
     * - [yt]: argumentos extra para YouTube; se juntan con el idioma en UN solo --extractor-args
     *   (si se pasan varios para "youtube", el último pisa a los anteriores).
     * - [timeoutMs]: si YouTube no responde en ese tiempo se mata el proceso (nada se queda cargando infinito).
     * - Si el fichero de yt-dlp está dañado, lo reinstala y reintenta.
     * - Si YouTube dice que el vídeo "no está disponible", reintenta con otros clientes de YouTube.
     */
    private suspend fun exec(req: YoutubeDLRequest, id: String? = null, cb: ((Float, Long, String) -> Unit)? = null,
                             retried: Boolean = false, yt: String = "", timeoutMs: Long = 60_000,
                             altClient: Boolean = false): com.yausername.youtubedl_android.YoutubeDLResponse {
        req.addOption("--cache-dir", File(App.instance.cacheDir, "yt-dlp").absolutePath)
        req.addOption("--no-warnings")
        req.addOption("--socket-timeout", "15")
        val lang = java.util.Locale.getDefault().language.ifBlank { "es" }
        val extra = listOf("lang=$lang", yt, if (altClient) "player_client=web_embedded,tv,web_safari,mweb" else "")
            .filter { it.isNotBlank() }.joinToString(";")
        req.addOption("--extractor-args", "youtube:$extra")
        // Solo en el reintento: intérprete de JavaScript (QuickJS) para los clientes web de YouTube,
        // necesarios para vídeos "para niños" o con restricciones. En el resto no se usa (más rápido).
        if (altClient) qjsPath()?.let {
            req.addOption("--js-runtimes", "quickjs:$it")
            req.addOption("--remote-components", "ejs:github")
        }
        req.addOption("--add-header", "Accept-Language:$lang-${java.util.Locale.getDefault().country.ifBlank { "ES" }},$lang;q=0.9")
        val pid = id ?: java.util.UUID.randomUUID().toString()
        val timedOut = java.util.concurrent.atomic.AtomicBoolean(false)
        App.gate.acquire()   // antes de contar el tiempo límite: esperar a una actualización no es culpa de YouTube
        val watchdog = if (timeoutMs > 0) kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch {
            delay(timeoutMs); timedOut.set(true)
            runCatching { YoutubeDL.getInstance().destroyProcessById(pid) }
        } else null
        val r = try {
            Result.success(YoutubeDL.getInstance().execute(req, pid, cb))
        } catch (e: Exception) {
            val m = e.message ?: ""
            if ("ZipImportError" in m || "bad local file header" in m || "zipimport" in m ||
                "can't find '__main__'" in m || "No module named 'yt_dlp'" in m) {
                // Fichero de yt-dlp dañado: reinstalar el incluido en la app y reintentar
                val ctx = App.instance
                File(ctx.noBackupFilesDir, "youtubedl-android/yt-dlp").deleteRecursively()
                File(ctx.applicationInfo.dataDir, "shared_prefs").listFiles()
                    ?.filter { it.name.contains("youtubedl", true) }?.forEach { it.delete() }
                YoutubeDL.getInstance().init_ytdlp(ctx, File(ctx.noBackupFilesDir, "youtubedl-android/yt-dlp"))   // deja el .zip original
                App.setStatus("yt-dlp reparado")
                runCatching { YoutubeDL.getInstance().execute(req, pid, cb) }
            } else Result.failure(e)
        } finally { App.gate.release(); watchdog?.cancel() }
        r.exceptionOrNull()?.let { e ->
            if (timedOut.get()) throw Exception("YouTube tarda demasiado en responder. Inténtalo de nuevo.")
            val m = e.message ?: ""
            // "Video unavailable / This content isn't available": probar con otros clientes de YouTube
            if (!altClient && id == null && unavailable(m))
                return exec(req, id, cb, retried, yt, timeoutMs, altClient = true)
            // Error de YouTube (cambió algo): actualizar yt-dlp y reintentar una vez
            if (!retried && id == null && ("[youtube]" in m || "HTTP Error 403" in m) && App.forceUpdateIfStale())
                return exec(req, id, cb, retried = true, yt = yt, timeoutMs = timeoutMs, altClient = altClient)
            throw Exception(friendly(m))
        }
        return r.getOrThrow()
    }

    /** Ruta del intérprete QuickJS incluido en la app (si está compilado para este móvil). */
    private fun qjsPath(): String? =
        File(App.instance.applicationInfo.nativeLibraryDir, "libqjs.so").takeIf { it.exists() }?.absolutePath

    private fun unavailable(m: String) = "navailable" in m || "isn't available" in m || "not available" in m ||
        "no está disponible" in m || "no disponible" in m

    /** Mensaje de error comprensible a partir del de yt-dlp. */
    private fun friendly(m: String): String {
        val line = m.lines().lastOrNull { it.contains("ERROR") }?.substringAfter("ERROR:")?.trim() ?: m.take(200)
        return when {
            "Sign in to confirm your age" in m || "age" in line.lowercase() && "confirm" in line.lowercase() ->
                "Este vídeo tiene restricción de edad y YouTube pide iniciar sesión."
            "Private video" in m -> "Es un vídeo privado."
            "members-only" in m || "Join this channel" in m -> "Vídeo solo para miembros del canal."
            "not available in your country" in m -> "Este vídeo no está disponible en tu país."
            "try again later" in m || "rate" in m.lowercase() && "limit" in m.lowercase() ->
                "YouTube está limitando las peticiones. Espera un poco y vuelve a intentarlo."
            unavailable(m) -> (if (qjsPath() == null) "Falta el intérprete JavaScript (QuickJS) en esta versión; " else "") +
                "YouTube no deja reproducir este vídeo. Detalle: $line"
            else -> line
        }
    }

    suspend fun execPublic(req: YoutubeDLRequest, yt: String = "", timeoutMs: Long = 60_000) =
        exec(req, yt = yt, timeoutMs = timeoutMs)

    suspend fun execPublic(req: YoutubeDLRequest) = exec(req)

    /** Sugerencias del buscador: el mismo endpoint que usa YouTube. */
    suspend fun suggestions(q: String): List<String> = withContext(Dispatchers.IO) {
        if (q.isBlank()) return@withContext emptyList()
        try {
            val u = "https://suggestqueries-clients6.youtube.com/complete/search?client=firefox&ds=yt&hl=es&gl=ES&q=" +
                URLEncoder.encode(q, "UTF-8")
            val c = URL(u).openConnection() as HttpURLConnection
            c.connectTimeout = 4000; c.readTimeout = 4000
            val txt = c.inputStream.bufferedReader().use { it.readText() }
            val arr = JSONArray(txt).getJSONArray(1)
            List(arr.length()) { arr.getString(it) }.take(10)
        } catch (e: Exception) { emptyList() }
    }

    private fun parse(e: JSONObject): Video? {
        val id = e.optString("id").takeIf { it.length == 11 } ?: return null // solo vídeos, no canales/listas
        if (e.optString("ie_key") == "YoutubeTab") return null
        return Video(
            id = id,
            title = e.optString("title"),
            channel = e.optString("channel", e.optString("uploader", "")).let { if (it == "null") "" else it },
            duration = e.optDouble("duration").takeIf { !it.isNaN() }?.toLong(),
            views = e.optLong("view_count", -1).takeIf { it >= 0 },
            thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg",
            timestamp = tsOf(e),
        )
    }

    /** Fecha de subida en segundos (timestamp, o upload_date AAAAMMDD). */
    fun tsOf(e: JSONObject): Long? {
        e.optLong("timestamp", 0).takeIf { it > 0 }?.let { return it }
        e.optLong("release_timestamp", 0).takeIf { it > 0 }?.let { return it }
        val d = e.optString("upload_date").takeIf { it.length == 8 } ?: return null
        return runCatching {
            java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }
                .parse(d)!!.time / 1000
        }.getOrNull()
    }

    /** Una sola ejecución de yt-dlp para varias fuentes (búsquedas y/o mixes); devuelve vídeos por fuente. */
    private suspend fun fetch(urls: List<String>, perUrl: Int, start: Int = 1): List<List<Video>> = withContext(Dispatchers.IO) {
        // Búsquedas ("ytsearchN:texto"): directas a YouTube, sin Python y con fecha de subida
        val searchRx = Regex("""^ytsearch(\d*):(.*)$""")
        if (start == 1 && urls.any { searchRx.matches(it) }) {
            val results = arrayOfNulls<List<Video>>(urls.size)
            urls.forEachIndexed { i, u ->
                searchRx.find(u)?.let { m ->
                    val n = m.groupValues[1].toIntOrNull() ?: perUrl
                    results[i] = runCatching { Innertube.search(m.groupValues[2]).take(minOf(n, perUrl)) }.getOrNull()
                }
            }
            // Lo que no sea búsqueda (o haya fallado) va por yt-dlp en una sola ejecución
            val rest = urls.indices.filter { results[it] == null }
            if (rest.isNotEmpty()) {
                val r = fetchYtDlp(rest.map { urls[it] }, perUrl, start)
                rest.forEachIndexed { k, i -> results[i] = r.getOrNull(k) ?: emptyList() }
            }
            return@withContext results.map { it ?: emptyList() }
        }
        fetchYtDlp(urls, perUrl, start)
    }

    private suspend fun fetchYtDlp(urls: List<String>, perUrl: Int, start: Int = 1): List<List<Video>> = withContext(Dispatchers.IO) {
        waitReady()
        fun req(u: List<String>) = YoutubeDLRequest(u).apply {
            addOption("--flat-playlist"); addOption("-j")
            addOption("--playlist-items", "$start-${start + perUrl - 1}")   // paginado
            addOption("--extractor-args", "youtubetab:approximate_date")      // fecha de subida aproximada
            addOption("--no-warnings")
        }
        fun lines(out: String) = out.lines().filter { it.startsWith("{") }.mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
        try {
            // Todas a la vez (más rápido: Python arranca una vez). Agrupamos por la lista de origen.
            val all = lines(exec(req(urls)).out)
            if (urls.size == 1) return@withContext listOf(all.mapNotNull(::parse))
            val groups = all.groupBy { it.optString("playlist_webpage_url", it.optString("playlist", "")) }.values
            groups.map { g -> g.mapNotNull(::parse) }
        } catch (e: Exception) {
            if (urls.size == 1) throw e
            // Si una fuente falla (p. ej. un vídeo sin mix), probamos una a una ignorando las que fallen
            urls.map { u -> runCatching { lines(exec(req(listOf(u))).out).mapNotNull(::parse) }.getOrDefault(emptyList()) }
        }
    }

    /** Búsqueda rápida con yt-dlp (--flat-playlist: no resuelve cada vídeo). */
    suspend fun search(q: String, count: Int = 20, start: Int = 1): List<Video> {
        runCatching { Innertube.search(q, next = start > 1) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it }
        return fetchYtDlp(listOf("ytsearch${start + count - 1}:$q"), count, start).flatten().distinctBy { it.id }
    }

    /** URL del "Mix" automático de YouTube para un vídeo: son las recomendaciones de YouTube. */
    private fun mix(id: String) = "https://www.youtube.com/watch?v=$id&list=RD$id"

    /** Palabras clave del título para buscar vídeos del mismo tema en otros canales. */
    private fun keywords(v: Video): String {
        val stop = setOf("para", "como", "este", "esta", "pero", "with", "from", "that", "this", "the", "and",
            "your", "sobre", "desde", "todo", "todos", "video", "vídeo", "oficial", "official", "parte", "capitulo", "capítulo")
        val chan = v.channel.lowercase().split(" ").toSet()
        return v.title.replace(Regex("""#\S+|\[.*?]|\(.*?\)|[|:\-–—"'¡!¿?.,]"""), " ")
            .split(Regex("""\s+""")).map { it.trim() }
            .filter { it.length > 3 && !it.any(Char::isDigit) && it.lowercase() !in stop && it.lowercase() !in chan }
            .take(5).joinToString(" ")
    }

    /**
     * Variedad: como mucho [max] vídeos por canal y repartidos (no seguidos).
     * Si queda poco, se completa con los que sobraban.
     */
    private fun diversify(list: List<Video>, max: Int, min: Int = 12): List<Video> {
        val count = HashMap<String, Int>(); val kept = ArrayList<Video>(); val extra = ArrayList<Video>()
        for (v in list) {
            val k = v.channel.lowercase().ifBlank { v.id }
            val n = count.getOrDefault(k, 0)
            if (n < max) { kept += v; count[k] = n + 1 } else extra += v
        }
        // Evitar dos del mismo canal seguidos
        val out = ArrayList<Video>(); val pool = kept.toMutableList()
        while (pool.isNotEmpty()) {
            val last = out.lastOrNull()?.channel
            val i = pool.indexOfFirst { it.channel != last || it.channel.isBlank() }.takeIf { it >= 0 } ?: 0
            out += pool.removeAt(i)
        }
        return if (out.size >= min) out else out + extra.take(min - out.size)
    }

    /**
     * Prioriza lo más nuevo: cada vídeo baja un puesto por cada ~5 días de antigüedad
     * (sin fecha conocida cuenta como de hace 2 meses). Así lo reciente sube arriba sin perder relevancia.
     */
    private fun rankFresh(list: List<Video>): List<Video> {
        val now = System.currentTimeMillis() / 1000
        return list.withIndex().sortedBy { (i, v) ->
            val days = v.timestamp?.let { ((now - it) / 86400.0).coerceAtLeast(0.0) } ?: 60.0
            i + days / 5.0
        }.map { it.value }
    }

    /** Relacionados: Mix de YouTube + mismo tema en otros canales; máx. 3 del mismo canal. */
    suspend fun related(v: Video): List<Video> {
        val kw = keywords(v)
        val urls = buildList {
            add(mix(v.id))
            if (kw.isNotBlank()) add("ytsearch12:$kw")
            if (v.channel.isNotBlank()) add("ytsearch4:${v.channel}")
        }
        return diversify(rankFresh(interleave(fetch(urls, 20)).filter { it.id != v.id }), max = 3)
    }

    /** Por qué se propone cada vídeo del inicio (id → motivo): la web lo enseña al pasar el ratón. */
    private val reasons = Lru<String, String>(200)
    fun reason(id: String): String? = synchronized(reasons) { reasons[id] }

    /**
     * Inicio: candidatos a partir de lo que ves de verdad (≥ 30 s) y de lo que has buscado estos días, más lo nuevo
     * de tus canales. Quién entra y en qué orden lo decide [Recommend].
     */
    suspend fun home(history: List<Video>): List<Video> = kotlinx.coroutines.coroutineScope {
        val h = history.take(50); val now = System.currentTimeMillis()
        val seen = h.filter { WatchTime.seconds(it.id) >= WatchTime.MIN_SECONDS }.map { v ->
            Recommend.Seen(v, WatchTime.seconds(v.id), History.watchedAt(v.id)?.let { (now - it) / 86_400_000.0 }) }
        val searches = Searches.recent(14, 5)
        if (seen.isEmpty() && searches.isEmpty())
            return@coroutineScope diversify(rankFresh(runCatching { Innertube.search("tendencias", params = Innertube.THIS_WEEK, track = false) }
                .getOrDefault(emptyList()).ifEmpty { search("tendencias", 15) }), max = 2).take(10)
        val p = Recommend.profile(seen, searches)
        suspend fun month(q: String) = runCatching { Innertube.search(q, params = Innertube.THIS_MONTH, track = false) }.getOrDefault(emptyList())
        val jobs = p.seeds.map { v -> async { Recommend.Source("Porque viste «${v.title}»", v.title,
                runCatching { Innertube.related(v.id) }.getOrDefault(emptyList())) } } +
            searches.take(3).map { q -> async { Recommend.Source("Porque buscaste «$q»", q, month(q)) } } +
            p.seeds.map { it.channel }.filter { it.isNotBlank() }.distinct().take(3).map { c -> async {
                Recommend.Source("Nuevo de $c", "", month(c).filter { Recommend.channelKey(it.channel) == Recommend.channelKey(c) }.take(4)) } }
        val ids = h.map { it.id }.toSet()
        var sources = jobs.map { it.await() }
        var picks = Recommend.rank(p, sources, ids, now / 1000)
        if (picks.size < 6 && p.seeds.isNotEmpty()) {   // YouTube no respondió: el mix de cada vídeo con yt-dlp, con el mismo filtro
            sources = sources + p.seeds.take(3).map { v ->
                Recommend.Source("Porque viste «${v.title}»", v.title, runCatching { fetch(listOf(mix(v.id)), 12).flatten() }.getOrDefault(emptyList())) }
            picks = Recommend.rank(p, sources, ids, now / 1000)
        }
        synchronized(reasons) { picks.forEach { reasons[it.video.id] = it.why } }
        picks.map { it.video }.ifEmpty { search("tendencias", 10) }
    }

    /** 10 Shorts relacionados con lo que ves (temas y canales del historial), de hasta 3 minutos. */
    suspend fun shorts(history: List<Video>): List<Video> {
        val watched = history.filter { WatchTime.seconds(it.id) >= WatchTime.MIN_SECONDS }   // solo lo visto de verdad
        val topics = (watched.take(8).shuffled().take(2).map(::keywords) + Searches.recent(14, 3).shuffled().take(1))
            .filter { it.isNotBlank() }
        val channel = watched.map { it.channel }.filter { it.isNotBlank() }.distinct().take(3).shuffled().firstOrNull()
        val urls = topics.map { "ytsearch8:$it #shorts" } + listOfNotNull(channel?.let { "ytsearch6:$it #shorts" })
        var list = if (urls.isEmpty()) emptyList()
            else diversify(rankFresh(interleave(fetch(urls, 8)).filter { (it.duration ?: 999) <= 180 }), max = 2, min = 10)
        if (list.size < 5) list = list + search("#shorts", 15).filter { (it.duration ?: 999) <= 180 }
        return list.distinctBy { it.id }.take(10)
    }

    /** Vídeos de una lista de YouTube (hasta 300). */
    suspend fun playlist(url: String): List<Video> =
        Safe.playlistUrl(url)?.let { fetchYtDlp(listOf(it), 300).flatten().distinctBy { v -> v.id } } ?: emptyList()

    /** Intercala las listas (1º de cada una, 2º de cada una…) como el inicio de YouTube. */
    private fun interleave(lists: List<List<Video>>): List<Video> {
        val out = LinkedHashMap<String, Video>()
        val max = lists.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) for (l in lists) l.getOrNull(i)?.let { out.putIfAbsent(it.id, it) }
        return out.values.toList()
    }

    private val infoCache = Lru<String, Pair<Long, Pair<Streams, Details>>>(60)

    /**
     * Una sola ejecución de yt-dlp da los enlaces para reproducir y la descripción/canal.
     * Se guarda en memoria 3 h (los enlaces de YouTube caducan a las ~6 h): reabrir un vídeo es instantáneo.
     */
    private val streamsCache = Lru<String, Pair<Long, Streams>>(150)
    /** Vídeos cuyo enlace directo falló dos veces seguidas al reproducirse: solo para esos se usa yt-dlp. */
    private val noDirect = HashSet<String>()
    fun skipDirectFor(id: String) {
        if (synchronized(noDirect) { noDirect.add(id) } && synchronized(fromDirect) { fromDirect.remove(id) }) Innertube.linkFailed()
    }
    /** Vídeos cuyos enlaces en uso vienen de la petición directa. */
    private val fromDirect = HashSet<String>()
    /** Ya se está viendo: el enlace era bueno. */
    fun linkWorked(id: String) { if (synchronized(fromDirect) { id in fromDirect }) Innertube.linkWorked() }

    /** Peticiones de enlaces en marcha: si al tocar ya se empezaron a pedir, al abrir se espera a esas mismas. */
    private val inFlight = HashMap<String, kotlinx.coroutines.Deferred<Streams>>()

    /**
     * SOLO los enlaces para reproducir, lo más rápido posible (lo primero que se necesita):
     * 1) petición directa a YouTube por HTTP (cliente visionos, sin Python): ~0,5 s
     * 2) si falla, yt-dlp en modo rápido; 3) si falla, yt-dlp completo (y otros clientes).
     */
    suspend fun fastStreams(v: Video, maxHeight: Int = 1080): Streams {
        val st = anyStreams(v, maxHeight)
        return if (Screen.on) whole(v, st) else st   // la web lee el enlace por su cuenta: no puede cambiarlo a mitad
    }

    /**
     * Para quien no pasa por el reproductor de la app (la web, las descargas): enlaces que den el vídeo entero. El
     * reproductor no los necesita: empieza ya con los que haya y [Links] se los cambia sobre la marcha.
     */
    suspend fun whole(v: Video, st: Streams): Streams {
        fun good() = Links.streams(v.id)?.takeIf { !it.limited }
        if (!st.limited) return st
        good()?.let { return it }
        kotlinx.coroutines.withTimeoutOrNull(25_000) { Links.renew(v.id, true) }
        return good() ?: st
    }

    /** Guarda los enlaces y, si solo valen para el primer minuto, va pidiendo otros mientras empieza el vídeo. */
    private fun remember(v: Video, st: Streams, deep: Boolean = true) {
        synchronized(streamsCache) { streamsCache[v.id] = System.currentTimeMillis() to st }
        Links.put(v, st)
        if (st.limited) Links.heal(v.id, deep)
    }

    /**
     * Enlaces nuevos para un vídeo cuyos enlaces ha rechazado (o va a rechazar) YouTube: los mismos pedidos como otra
     * visita y, si no, con yt-dlp. [n]: qué intento es; [deep]: false si es solo por adelantar (nunca yt-dlp).
     */
    suspend fun renewed(v: Video, old: Streams, n: Int, deep: Boolean): Streams? = withContext(Dispatchers.IO) {
        var st: Streams? = null; var bad = old.visit
        if (n == 1 || old.limited) for (i in 1..3) {
            val visit = YtVisit.other(bad)?.takeIf { it !== bad } ?: break
            val got = Innertube.streams(v, 1080, visit).st ?: break
            if (!got.limited) { st = got; break }
            bad = visit
        }
        if (st == null && deep) st = runCatching { fullStreams(v) }.getOrNull()?.takeIf { !it.limited }
        st?.also { s ->
            synchronized(streamsCache) { streamsCache[v.id] = System.currentTimeMillis() to s }
            synchronized(fromDirect) { if (s.visit != null) fromDirect += v.id else fromDirect -= v.id }
        }
    }

    private suspend fun anyStreams(v: Video, maxHeight: Int): Streams {
        val job = synchronized(inFlight) {
            inFlight[v.id]?.takeIf { it.isActive } ?: App.instance.scope.async { findStreams(v, maxHeight) }.also { inFlight[v.id] = it }
        }
        try { return job.await() }
        finally { if (job.isCompleted) synchronized(inFlight) { if (inFlight[v.id] === job) inFlight.remove(v.id) } }
    }

    private suspend fun findStreams(v: Video, maxHeight: Int): Streams = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        synchronized(streamsCache) { streamsCache[v.id] }?.let { (t, st) ->
            if (System.currentTimeMillis() - t < 3 * 3600_000L) {
                Diag.links = "enlaces: ya listos"
                if (st.limited) Links.heal(v.id, true)
                return@withContext st
            }
        }
        synchronized(infoCache) { infoCache[v.id] }?.let { (t, r) ->
            if (System.currentTimeMillis() - t < 3 * 3600_000L) { Diag.links = "enlaces: ya listos"; return@withContext r.first }
        }
        // El enlace directo tiene 0,9 s de ventaja; si no ha llegado, yt-dlp sale también y se usa el primero que acabe
        fun since(t: Long) = fmtSec(System.currentTimeMillis() - t)
        val direct0 = App.instance.scope.async {
            if (synchronized(noDirect) { v.id in noDirect }) Innertube.Direct(null, "no vale para este vídeo")
            else try { Innertube.streams(v, maxHeight) } catch (e: Exception) { Innertube.Direct(null, e.javaClass.simpleName) }
        }
        var d = kotlinx.coroutines.withTimeoutOrNull(900) { direct0.await() }
        var how = ""
        val t1 = System.currentTimeMillis()
        val st: Streams = d?.st ?: run {
            val refused = d?.refused ?: true
            val slow = App.instance.scope.async { runCatching { viaYtdlp(v, maxHeight, refused, kids = d?.why?.contains("UNPLAYABLE") == true) } }
            if (d == null) {
                val first = kotlinx.coroutines.selects.select<Any> { direct0.onAwait { it }; slow.onAwait { it } }
                if (first is Innertube.Direct) d = first
            }
            d?.st ?: slow.await().getOrElse { e -> if (d == null) d = direct0.await(); d?.st ?: throw e }
                .also { if (d?.st !== it) how = " → yt-dlp ${if (refused) "completo" else "rápido o completo"} ${since(t1)}" }
        }
        val direct = d?.st?.takeIf { it === st }
        how = if (direct != null) "directo ${d?.client} ${since(t0)}"
            else "directo " + (d?.let { "falló (${it.why.ifBlank { "?" }})" } ?: "no llegó a tiempo") + how + ", total ${since(t0)}"
        if (st.limited) how += " (solo el primer minuto: se piden otros)"
        synchronized(fromDirect) { if (direct != null) fromDirect += v.id else fromDirect -= v.id }
        remember(v, st)
        Diag.links = "enlaces: $how"; Diag.log("${v.id} enlaces: $how")
        st
    }

    /** Si YouTube ha rechazado la petición directa, el modo rápido (mismo tipo de cliente) fallaría igual: se salta. */
    private suspend fun viaYtdlp(v: Video, maxHeight: Int, refused: Boolean, kids: Boolean = false): Streams {
        waitReady()
        val fast = if (refused) null else try { extract(v, maxHeight, fast = true).takeIf { !it.first.limited } }
            catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { null }
        // Infantil: se le dice ya qué cliente vale, en vez de que lo descubra tras fallar con los demás
        return (fast ?: extract(v, maxHeight, fast = false, clients = if (kids) "ios_producer,visionos" else null)).first
    }

    /** Para el medidor: yt-dlp completo, sin usar ni guardar nada en memoria. */
    suspend fun measureYtdlp(v: Video): Streams { waitReady(); return extract(v, 1080, fast = false).first }

    /** ¿Wifi (o una red sin límite de datos)? */
    fun unmetered() = runCatching {
        !App.instance.getSystemService(android.net.ConnectivityManager::class.java).isActiveNetworkMetered
    }.getOrDefault(false)

    /** Precarga solo los enlaces (una petición pequeña por HTTP); nunca lanza yt-dlp ni descarga vídeo. */
    suspend fun prefetchLinks(v: Video) = withContext(Dispatchers.IO) {
        if (synchronized(streamsCache) { streamsCache[v.id] } != null) return@withContext
        if (synchronized(noDirect) { v.id in noDirect } || Innertube.directResting) return@withContext
        if (synchronized(inFlight) { inFlight[v.id]?.isActive == true }) return@withContext
        val st = runCatching { Innertube.streams(v, 1080).st }.getOrNull() ?: return@withContext
        synchronized(fromDirect) { fromDirect += v.id }
        remember(v, st, deep = false)
        Http.preconnect(st.video)
    }

    /** Datos del vídeo con yt-dlp (solo si la petición directa de datos falla). */
    suspend fun detailsFallback(v: Video): Details? = withContext(Dispatchers.IO) {
        runCatching { waitReady(); extract(v, 1080, fast = true).second }.getOrNull()
    }

    /** Relacionados a partir de la lista que da YouTube, con variedad y priorizando lo nuevo. */
    fun relatedFrom(list: List<Video>, v: Video): List<Video> =
        diversify(rankFresh(list.filter { it.id != v.id }.distinctBy { it.id }), max = 3)

    /**
     * Enlaces para reproducir + datos del vídeo, lo más rápido posible:
     * - En paralelo, los datos (descripción, fecha, canal…) se piden directamente a YouTube por HTTP (sin Python).
     * - Los enlaces se sacan con yt-dlp en modo RÁPIDO: un solo cliente (visionos) y sin manifiestos. Si falla, se hace la extracción completa normal (y, si hace falta, otros clientes).
     * Se guarda en memoria 3 h (los enlaces de YouTube caducan a las ~6 h): reabrir un vídeo es instantáneo.
     */
    suspend fun info(v: Video, maxHeight: Int = 1080): Pair<Streams, Details> = withContext(Dispatchers.IO) {
        synchronized(infoCache) { infoCache[v.id] }?.let { (t, r) ->
            if (System.currentTimeMillis() - t < 3 * 3600_000L) return@withContext r
        }
        waitReady()
        val det = async { runCatching { Innertube.details(v) }.getOrNull() }
        val ext = try { extract(v, maxHeight, fast = true) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { null } ?: extract(v, maxHeight, fast = false)
        val r = ext.first to merge(det.await(), ext.second)
        synchronized(infoCache) { infoCache[v.id] = System.currentTimeMillis() to r }
        r
    }

    /**
     * Extracción completa (todos los clientes de YouTube): se usa en segundo plano cuando el modo rápido
     * solo dio la calidad básica (360p), para subir de calidad sin cortar.
     */
    suspend fun upgrade(v: Video, maxHeight: Int = 1080): Streams? = withContext(Dispatchers.IO) {
        val st = runCatching { extract(v, maxHeight, fast = false).first }.getOrNull() ?: return@withContext null
        if (st.audio == null) return@withContext null
        synchronized(infoCache) { infoCache[v.id]?.let { (t, r) -> infoCache[v.id] = t to (st to r.second) } }
        remember(v, st)
        st
    }

    /** Une los datos de la web (más completos) con los de yt-dlp (respaldo). */
    private fun merge(web: Details?, yt: Details): Details {
        if (web == null) return yt
        return web.copy(
            description = web.description.ifBlank { yt.description },
            likes = web.likes ?: yt.likes, date = web.date ?: yt.date,
            channelUrl = web.channelUrl ?: yt.channelUrl, followers = web.followers ?: yt.followers,
            commentCount = web.commentCount ?: yt.commentCount, channelId = web.channelId ?: yt.channelId,
            timestamp = web.timestamp ?: yt.timestamp, views = web.views ?: yt.views,
            channel = web.channel.ifBlank { yt.channel },
        )
    }

    private suspend fun extract(v: Video, maxHeight: Int, fast: Boolean, fmt: String? = null, clients: String? = null): Pair<Streams, Details> {
        val req = YoutubeDLRequest(v.url).apply {
            addOption("-J")
            // H.264 (avc1) primero: todos los móviles lo decodifican por hardware. AV1/VP9 en muchos
            // móviles se decodifican por software y gastan muchísima más batería.
            addOption("-f", fmt ?: ("bv*[height<=$maxHeight][vcodec^=avc1]+ba[ext=m4a]/bv*[height<=$maxHeight][ext=mp4]+ba[ext=m4a]/" +
                "bv*[height<=$maxHeight][vcodec^=avc1]+ba/b[height<=$maxHeight]/b"))
            addOption("--no-playlist")
        }
        val yt = if (fast) "player_client=visionos;skip=translated_subs,hls,dash"
            else (clients?.let { "player_client=$it;" } ?: "") + "skip=translated_subs,hls,dash"   // solo usamos los enlaces https: sin descargar los manifiestos HLS/DASH
        val j = JSONObject(exec(req, yt = yt, timeoutMs = if (fast) 25_000 else 45_000).out)
        val rf = j.optJSONArray("requested_formats")
        // Todas las calidades H.264 de solo vídeo (144p…1080p) para adaptar la calidad al tamaño
        val all = j.optJSONArray("formats")
        val videos = (0 until (all?.length() ?: 0)).map { all!!.getJSONObject(it) }
            .filter { it.optString("vcodec").startsWith("avc1") && it.optString("acodec") == "none" &&
                it.optString("protocol").startsWith("http") && it.optInt("height") in 144..1080 && it.has("url") }
            .groupBy { it.optInt("height") }
            .map { (h, l) -> VFormat(h, l.maxBy { it.optDouble("tbr", 0.0) }.getString("url")) }
            .sortedBy { it.height }
        // Pistas de sonido en el idioma original y sin el volumen comprimido
        val sound = (0 until (all?.length() ?: 0)).map { all!!.getJSONObject(it) }
            .filter { it.optString("vcodec") == "none" && it.optString("protocol").startsWith("http") && it.has("url") && "drc" !in it.optString("format_id") }
        val lang = sound.maxOfOrNull { it.optInt("language_preference", -1) }
        val audios = sound.filter { it.optInt("language_preference", -1) == lang }.mapNotNull {
            val c = it.optString("acodec")
            val ext = if (c.startsWith("mp4a")) "m4a" else if (c.startsWith("opus")) "webm" else return@mapNotNull null
            AFormat(ext, it.optDouble("abr", 0.0).toInt(), it.getString("url"))
        }
        val st = if (rf != null && rf.length() > 0)
            Streams(rf.getJSONObject(0).getString("url"), rf.optJSONObject(1)?.optString("url"), v.title, videos, audios = audios)
        else Streams(j.getString("url"), null, v.title, audios = audios)
        return st to detailsFrom(j, v, emptyList())
    }

    /**
     * Solo el audio, para reintentar una canción que falló: extracción completa con yt-dlp pidiendo audio
     * (m4a, o el que haya) por HTTPS, sin depender del enlace directo ni del que estuviera guardado.
     */
    suspend fun audioStreams(v: Video): Streams = withContext(Dispatchers.IO) {
        invalidate(v.id); skipDirectFor(v.id)
        waitReady()
        val st = extract(v, 720, fast = false, fmt = "ba[ext=m4a][protocol^=http]/ba[protocol^=http]/b[protocol^=http]/ba/b").first
        remember(v, st)
        st
    }

    /** Olvida los enlaces guardados de un vídeo (caducados o que han dado error). */
    /**
     * Enlaces nuevos para la pantalla web cuando YouTube le ha rechazado los anteriores. Primero, los mismos pedidos
     * de cero; si también fallan, un solo fichero con imagen y sonido pedido como navegador (menos calidad, pero el
     * que menos pegas pone).
     */
    suspend fun webStreams(v: Video, attempt: Int): Streams = withContext(Dispatchers.IO) {
        Diag.log("${v.id} la web no pudo con el enlace: intento $attempt con yt-dlp")
        invalidate(v.id); skipDirectFor(v.id)
        waitReady()
        val st = if (attempt <= 1) extract(v, 1080, fast = false).first
            else extract(v, 720, fast = false, fmt = "b[ext=mp4][protocol^=http]/b[protocol^=http]", clients = "web_embedded,tv,web_safari,mweb").first
        synchronized(streamsCache) { streamsCache[v.id] = System.currentTimeMillis() to st }
        st
    }

    /** Los enlaces de YouTube van atados a la conexión con la que se pidieron: al cambiar de red ya no sirven. */
    fun forgetLinks() {
        synchronized(infoCache) { infoCache.clear() }
        synchronized(streamsCache) { streamsCache.clear() }
        Innertube.networkChanged()
        App.instance.scope.launch { delay(1500); YtVisit.get() }   // la visita nueva, ya lista para el próximo vídeo
    }

    fun invalidate(id: String) {
        synchronized(infoCache) { infoCache.remove(id) }
        synchronized(streamsCache) { streamsCache.remove(id) }
    }

    suspend fun streams(v: Video, maxHeight: Int = 720): Streams = info(v, maxHeight).first

    /**
     * URL para la tele: un único stream con vídeo y audio juntos (Chromecast no puede unir
     * pistas separadas). Prioriza HLS hasta 1080p; si no, el mp4 de 360p.
     */
    suspend fun castUrl(v: Video): String = withContext(Dispatchers.IO) {
        waitReady()
        val req = YoutubeDLRequest(v.url).apply {
            addOption("-f", "b[protocol^=m3u8][height<=1080]/18/b[acodec!=none][vcodec!=none]")
            addOption("-g"); addOption("--no-playlist"); addOption("--no-warnings")
        }
        exec(req).out.lines().first { it.startsWith("http") }
    }

    /** Para descargar: enlaces directos pedidos de nuevo, sin usar los guardados. null si YouTube no los da. */
    suspend fun directAgain(v: Video): Streams? = withContext(Dispatchers.IO) { Innertube.streams(v, 1080).st?.takeIf { !it.limited } }

    /** Para descargar, si los directos no valen: extracción completa con yt-dlp (con sus reintentos). */
    suspend fun fullStreams(v: Video): Streams = withContext(Dispatchers.IO) { waitReady(); extract(v, 1080, fast = false).first }

    /**
     * yt-dlp bajando un fichero. Puede durar muchos minutos, así que no lleva tiempo límite ni retiene el permiso
     * de [App.gate]: si lo hiciera, una actualización de yt-dlp dejaría esperando a los vídeos. A cambio, mientras
     * [Downloads.fetching] está activo no se actualiza.
     */
    suspend fun fetchFile(req: YoutubeDLRequest, pid: String, onLine: (String) -> Unit) = withContext(Dispatchers.IO) {
        waitReady()
        req.addOption("--cache-dir", File(App.instance.cacheDir, "yt-dlp").absolutePath)
        req.addOption("--no-warnings"); req.addOption("--socket-timeout", "20")
        App.gate.acquire(); Downloads.fetching = true; App.gate.release()
        val cb: (Float, Long, String) -> Unit = { _, _, line -> onLine(line) }
        try { YoutubeDL.getInstance().execute(req, pid, cb) }
        catch (e: Exception) { throw Exception(friendly(e.message ?: "descarga interrumpida"), e) }
        finally { Downloads.fetching = false }
    }

    /** Extrae el id de un enlace compartido (youtu.be, watch?v=, shorts/). */
    fun idFromLink(text: String): String? =
        Regex("""(?:v=|youtu\.be/|shorts/|embed/)([\w-]{11})""").find(text)?.groupValues?.get(1)
}

fun fmtSec(ms: Long) = "%.1f s".format(ms / 1000.0)
