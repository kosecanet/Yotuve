package com.jose.yotuve

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Base64
import android.webkit.MimeTypeMap
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.TimeUnit

/** Una descarga. [send]: no se guarda en el móvil, se envía a la pantalla web con esa clave de un solo uso. */
data class Dl(
    val key: String, val id: String?, val title: String, val artist: String, val duration: Long?, val q: String,
    val state: State = State.WAIT, val progress: Float = 0f, val note: String = "",
    val share: Boolean = false, val send: String? = null, val uri: String? = null, val name: String = "",
) {
    enum class State { WAIT, LINKS, DOWN, MAKE, SEND, DONE, ERROR }
    val active get() = state != State.DONE && state != State.ERROR
    val video get() = DlPlan.isVideo(q)
    val label get() = when (state) {
        State.WAIT -> "En cola"
        State.LINKS -> "Preparando…"
        State.DOWN -> "Descargando… ${(progress * 100).toInt()} %"
        State.MAKE -> "Terminando…"
        State.SEND -> "Enviando a la pantalla… ${(progress * 100).toInt()} %"
        State.DONE -> if (send != null) "Enviada a la pantalla" else "Guardada en " + (if (video) "Descargas/yotuve" else "Música/yotuve")
        State.ERROR -> note.ifBlank { "No se pudo descargar" }
    }
}

/**
 * Descargas de vídeo y de música, de una en una y también con el móvil bloqueado (ver [DownloadService]).
 * Los enlaces se consiguen igual que para reproducir (directos) y yt-dlp solo baja, une o convierte y pone el
 * título y la carátula: así no tiene que buscarlos él, que es lo que tarda. Si esos enlaces fallan, se piden otros.
 */
object Downloads {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var items by mutableStateOf<List<Dl>>(emptyList()); private set
    /** Lo ya guardado en el móvil: "id|calidad" → dirección del fichero. */
    var saved by mutableStateOf<Map<String, String>>(emptyMap()); private set
    /** Terminada y pendiente de compartir (lo hace la pantalla, que es quien puede abrir el menú). */
    var toShare by mutableStateOf<Dl?>(null)
    /** Pendiente de elegir calidad: la ventana la enseña [DownloadHost]. */
    var ask by mutableStateOf<DlAsk?>(null)
    /** yt-dlp está bajando un fichero: no se puede actualizar ahora. */
    @Volatile var fetching = false

    private val cancelled = java.util.Collections.synchronizedSet(HashSet<String>())
    private var worker: Job? = null
    @Volatile private var upload: okhttp3.Call? = null
    private var seq = 0

    val current get() = items.firstOrNull { it.active && it.state != Dl.State.WAIT }
    val busy get() = items.any { it.active }

    // ---------- Lo ya descargado
    private fun prefs() = App.instance.getSharedPreferences("descargas", Context.MODE_PRIVATE)
    private var loaded = false
    fun load() {
        if (loaded) return
        loaded = true
        saved = runCatching {
            val o = JSONObject(prefs().getString("guardadas", "{}") ?: "{}")
            o.keys().asSequence().associateWith { o.getString(it) }
        }.getOrDefault(emptyMap())
        // Lo que se haya borrado desde otra app deja de contar como descargado
        scope.launch {
            val gone = withContext(Dispatchers.IO) { saved.filterValues { !exists(it) }.keys }
            if (gone.isNotEmpty()) { saved = saved - gone; store() }
        }
    }
    private fun store() { prefs().edit().putString("guardadas", JSONObject(saved).toString()).apply() }
    private fun exists(uri: String) = try {
        App.instance.contentResolver.openFileDescriptor(Uri.parse(uri), "r")?.use { true } ?: false
    } catch (_: Exception) { false }

    fun has(id: String?, q: String) = id != null && "$id|$q" in saved
    /** ¿Está guardado el sonido de esta canción, en la calidad que sea? */
    fun hasAudio(id: String?) = id != null && saved.keys.any { it.startsWith("$id|") && DlPlan.isAudio(it.substringAfter('|')) }

    /** La canción guardada en el móvil, en la mejor calidad que haya, para oírla sin conexión. */
    suspend fun localAudio(id: String?): Uri? {
        if (id == null || !hasAudio(id)) return null
        return listOf("opus", "m4a", "mp3-320", "mp3-192", "m4a-low").firstNotNullOfOrNull { savedUri(id, it) }
    }

    /** El fichero guardado en esa calidad, si sigue ahí. */
    suspend fun savedUri(id: String?, q: String): Uri? {
        val u = saved["$id|$q"] ?: return null
        if (withContext(Dispatchers.IO) { exists(u) }) return Uri.parse(u)
        saved = saved - "$id|$q"; store()   // la han borrado desde otra app
        return null
    }

    /** Última calidad elegida: la próxima vez sale marcada. */
    fun lastChoice(video: Boolean) = prefs().getString(if (video) "ultima_v" else "ultima_a", null) ?: if (video) "v720" else "m4a"

    // ---------- Cola
    fun of(t: Track) = items.lastOrNull { !it.video && it.send == null && if (t.id != null && it.id != null) it.id == t.id else it.title == t.title && it.artist == t.artist }

    /** Pone una descarga en la cola. Devuelve su clave, o la de la que ya estaba en marcha si es la misma. */
    fun add(v: Video, q: String, share: Boolean = false, send: String? = null) = add(v.id, v.title, v.channel, v.duration, q, share, send)
    fun add(t: Track, q: String, share: Boolean = false, send: String? = null) = add(t.id, t.title, t.artist, t.duration, q, share, send)

    private fun add(id: String?, title: String, artist: String, duration: Long?, q: String, share: Boolean, send: String?): String {
        require(DlPlan.valid(q)) { "calidad no válida" }
        load()
        prefs().edit().putString(if (DlPlan.isVideo(q)) "ultima_v" else "ultima_a", q).apply()
        items.firstOrNull { it.active && it.q == q && it.id == id && it.title == title && it.send == null && send == null }?.let { return it.key }
        if (!busy) items = items.takeLast(20)
        val d = Dl("d${++seq}", id, title, artist, duration, q, share = share, send = send)
        items = items.filterNot { !it.active && it.id == id && it.q == q && it.title == title } + d
        kick()
        return d.key
    }

    /** La lista entera; lo que ya está guardado en esa calidad se salta. Devuelve cuántas quedan por bajar. */
    fun addAll(list: List<Track>, q: String): Int {
        load()
        val todo = list.distinctBy { it.id ?: (it.title + "|" + it.artist) }.filterNot { has(it.id, q) }
        todo.forEach { add(it, q) }
        return todo.size
    }

    fun cancel(key: String) {
        val d = items.firstOrNull { it.key == key } ?: return
        if (!d.active || d.state == Dl.State.WAIT) { items = items.filterNot { it.key == key }; changed(); return }
        cancelled += key
        scope.launch(Dispatchers.IO) { runCatching { YoutubeDL.getInstance().destroyProcessById(key) }; upload?.cancel() }
    }
    fun cancelAll() { items.filter { it.active }.map { it.key }.reversed().forEach { cancel(it) } }
    fun retryFailed() {
        items = items.map { if (it.state == Dl.State.ERROR && it.send == null) it.copy(state = Dl.State.WAIT, note = "", progress = 0f) else it }
        if (busy) kick()
    }
    fun clearDone() { items = items.filter { it.active }; changed() }

    private fun set(key: String, f: Dl.() -> Dl) { items = items.map { if (it.key == key) it.f() else it }; changed() }
    /** Lo pone el servicio, para refrescar la notificación. */
    var onChanged: (() -> Unit)? = null
    private fun changed() { onChanged?.invoke() }

    private fun kick() {
        changed()
        if (worker?.isActive == true) return
        worker = scope.launch {
            DownloadService.start(App.instance)
            val lock = App.instance.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "yotuve:descargas")
            lock.setReferenceCounted(false)
            var ok = 0; var bad = 0; var lastOk: Dl? = null
            try {
                while (true) {
                    val d = items.firstOrNull { it.state == Dl.State.WAIT } ?: break
                    lock.acquire(30 * 60_000L)
                    process(d)
                    items.firstOrNull { it.key == d.key }?.let { if (it.state == Dl.State.DONE) { ok++; lastOk = it } else if (it.state == Dl.State.ERROR) bad++ }
                }
            } finally { if (lock.isHeld) lock.release(); DownloadService.stop() }
            if (ok + bad > 0 && lastOk?.send == null) DownloadService.finished(App.instance, ok, bad, lastOk)
        }
    }

    private suspend fun process(d0: Dl) {
        val key = d0.key
        val dir = File(App.instance.externalCacheDir ?: App.instance.cacheDir, "descargas/$key")
        set(key) { copy(state = Dl.State.LINKS) }
        try {
            // Una canción importada por su nombre: primero hay que encontrarla
            val d = if (d0.id != null) d0 else (Music.lookup(Track(null, d0.title, d0.artist, d0.duration)) ?: error("No la encuentro en YouTube"))
                .let { t -> set(key) { copy(id = t.id) }; d0.copy(id = t.id, duration = t.duration) }
            stop(key)
            val f = withContext(Dispatchers.IO) { dir.deleteRecursively(); dir.mkdirs(); build(d, dir) }
            stop(key)
            val name = DlPlan.fileName(d.title, d.artist, d.q, f.extension)
            if (d.send != null) {
                set(key) { copy(state = Dl.State.SEND, progress = 0f, name = name) }
                withContext(Dispatchers.IO) { sendToWeb(d.send, f, name, key) }
                set(key) { copy(state = Dl.State.DONE, progress = 1f) }
            } else {
                val uri = withContext(Dispatchers.IO) { publish(f, name, d.video) }.toString()
                saved = saved + ("${d.id}|${d.q}" to uri); store()
                set(key) { copy(state = Dl.State.DONE, progress = 1f, uri = uri, name = name) }
                if (d.share) toShare = items.firstOrNull { it.key == key }
            }
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            if (key in cancelled) items = items.filterNot { it.key == key }
            else set(key) { copy(state = Dl.State.ERROR, note = (e.message ?: e.javaClass.simpleName).lineSequence().first().take(160)) }
        } finally {
            cancelled -= key; changed()
            withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
        }
    }
    private fun stop(key: String) { if (key in cancelled) error("cancelada") }

    // ---------- Bajar y convertir
    /** Hasta tres intentos: con los enlaces que ya hay, pidiéndolos de nuevo y, al final, con yt-dlp completo. */
    private suspend fun build(d: Dl, dir: File): File {
        val v = Video(d.id!!, d.title, d.artist, d.duration, null, "")
        var last: Exception? = null
        for (n in 0..2) {
            stop(d.key)
            try {
                val st = when (n) { 0 -> Repo.whole(v, Repo.fastStreams(v)); 1 -> Repo.directAgain(v); else -> Repo.fullStreams(v) } ?: continue
                val pick = DlPlan.pick(d.q, st, any = n == 2) ?: continue
                return fetch(d, st, pick, dir)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                last = e
                if (d.key in cancelled || "espacio" in (e.message ?: "")) throw e
                Diag.log("${d.id} descarga ${d.q}, intento ${n + 1}: ${(e.message ?: "?").take(90)}")
                delay(800)
            }
        }
        throw last ?: Exception("YouTube no da esta calidad")
    }

    private suspend fun fetch(d: Dl, st: Streams, p: DlPlan.Pick, dir: File): File {
        dir.listFiles()?.forEach { it.delete() }
        fun len(u: String?) = u?.let { Uri.parse(it).getQueryParameter("clen")?.toLongOrNull() } ?: 0
        val need = (len(p.video?.url) + len(p.audio?.url)) * 3 + 20_000_000
        if (dir.usableSpace in 1 until need) error("No hay espacio en el móvil: hacen falta unos ${fmtSize(need)}")

        fun fmt(id: String, url: String, ext: String, f: JSONObject.() -> Unit) = JSONObject().put("format_id", id).put("url", url).put("ext", ext)
            .put("protocol", "https").put("downloader_options", JSONObject().put("http_chunk_size", 10_485_760)).apply(f)
            .apply { st.ua?.let { put("http_headers", JSONObject().put("User-Agent", it)) } }
        val formats = JSONArray(); val sel = ArrayList<String>()
        p.video?.let { formats.put(fmt("v0", it.url, "mp4") { put("vcodec", "avc1").put("acodec", "none").put("height", it.height).put("container", "mp4_dash") }); sel += "v0" }
        p.audio?.let { a -> formats.put(fmt("a0", a.url, a.ext) {
            put("vcodec", "none").put("acodec", if (a.ext == "m4a") "mp4a.40.2" else "opus").put("abr", a.kbps).put("container", if (a.ext == "m4a") "m4a_dash" else "webm_dash") }); sel += "a0" }
        if (sel.isEmpty()) { formats.put(fmt("b0", st.video, "mp4") { put("vcodec", "avc1").put("acodec", "mp4a.40.2") }); sel += "b0" }

        val url = "https://www.youtube.com/watch?v=${d.id}"
        val artist = d.artist.removeSuffix(" - Topic")
        val info = JSONObject().put("id", d.id).put("title", d.title).put("extractor", "youtube").put("extractor_key", "Youtube")
            .put("webpage_url", url).put("original_url", url).put("formats", formats)
        d.duration?.takeIf { it > 0 }?.let { info.put("duration", it) }
        if (d.video) info.put("uploader", artist) else info.put("track", d.title).put("artist", artist)

        val req = YoutubeDLRequest(emptyList<String>())
        req.addOption("-f", sel.joinToString("+"))
        // -x --audio-format m4a → pares "opción, valor"; -x va sola
        var i = 0
        while (i < p.args.size) { val o = p.args[i]; val a = p.args.getOrNull(i + 1)?.takeIf { !it.startsWith("-") }
            if (a != null) { req.addOption(o, a); i += 2 } else { req.addOption(o); i++ } }
        req.addOption("--embed-metadata"); req.addOption("--no-mtime"); req.addOption("--no-playlist")
        req.addOption("--retries", "5")
        if (!d.video) cover(d.id!!, if (p.ext == "opus") 400 else 500)?.let { jpg ->
            if (p.ext == "opus") info.put("meta_METADATA_BLOCK_PICTURE", oggPicture(jpg))   // ffmpeg no sabe ponerla de otra forma
            else {
                val c = File(dir, "caratula.jpg").apply { writeBytes(jpg) }
                info.put("thumbnails", JSONArray().put(JSONObject().put("id", "0").put("url", "file://${c.absolutePath}").put("ext", "jpg")))
                req.addOption("--embed-thumbnail"); req.addOption("--enable-file-urls")
            }
        }
        val json = File(dir, "info.json").apply { writeText(info.toString()) }
        req.addOption("--load-info-json", json.absolutePath)
        req.addOption("-o", "${dir.absolutePath}/salida.%(ext)s")

        withContext(Dispatchers.Main) { set(d.key) { copy(state = Dl.State.DOWN, progress = 0f) } }
        val prog = DlPlan.Progress(sel.size)
        var heard = SystemClock.elapsedRealtime(); var shown = -1
        // Si deja de escribir durante minutos, está colgado (convertir una pieza de horas sí puede tardar callado)
        val dog = scope.launch { while (true) { delay(10_000)
            if (SystemClock.elapsedRealtime() - heard > (if (prog.making) 30 else 3) * 60_000L) { withContext(Dispatchers.IO) { runCatching { YoutubeDL.getInstance().destroyProcessById(d.key) } }; break } } }
        try {
            Repo.fetchFile(req, d.key) { l ->
                heard = SystemClock.elapsedRealtime()
                val x = prog.line(l); val pct = if (prog.making) 101 else (x * 100).toInt()
                if (pct != shown) { shown = pct
                    scope.launch { set(d.key) { if (!active || state == Dl.State.SEND) this else copy(state = if (pct > 100) Dl.State.MAKE else Dl.State.DOWN, progress = x) } } }
            }
        } catch (e: Exception) {
            // Lo único que falló fue la carátula: la canción está entera
            val m = e.message ?: ""
            if (d.key in cancelled || !("humbnail" in m || "mutagen" in m || "to embed" in m)) throw e
        } finally { dog.cancel() }
        return File(dir, "salida.${p.ext}").takeIf { it.length() > 0 }
            ?: dir.listFiles()?.filter { it.name.startsWith("salida.") && it.extension in setOf("mp4", "m4a", "mp3", "opus") }?.maxByOrNull { it.length() }?.takeIf { it.length() > 0 }
            ?: error("La descarga ha terminado sin fichero")
    }

    // ---------- Carátula cuadrada
    fun cover(id: String, side: Int = 500): ByteArray? {
        for (n in listOf("hq720", "hqdefault")) {
            val b = runCatching {
                Http.client.newCall(Request.Builder().url("https://i.ytimg.com/vi/$id/$n.jpg").build()).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
            }.getOrNull() ?: continue
            val img = BitmapFactory.decodeByteArray(b, 0, b.size) ?: continue
            // Las de 4:3 llevan franjas negras arriba y abajo: solo cuenta la parte de 16:9
            val seen = if (img.height * 10 > img.width * 7) img.width * 9 / 16 else img.height
            val s = minOf(img.width, seen)
            val sq = Bitmap.createBitmap(img, (img.width - s) / 2, (img.height - s) / 2, s, s)
            val out = if (s > side) Bitmap.createScaledBitmap(sq, side, side, true) else sq
            return ByteArrayOutputStream().also { out.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        }
        return null
    }

    /** Bloque de imagen de los ficheros Ogg/Opus (el mismo de FLAC), en base64. */
    private fun oggPicture(jpg: ByteArray): String {
        val mime = "image/jpeg".toByteArray()
        val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(jpg, 0, jpg.size, o)
        val b = ByteBuffer.allocate(32 + mime.size + jpg.size).putInt(3).putInt(mime.size).put(mime).putInt(0)
            .putInt(o.outWidth).putInt(o.outHeight).putInt(24).putInt(0).putInt(jpg.size).put(jpg)
        return Base64.encodeToString(b.array(), Base64.NO_WRAP)
    }

    // ---------- Guardar donde lo vean las demás apps
    private fun publish(f: File, name: String, video: Boolean): Uri {
        val ctx = App.instance; val cr = ctx.contentResolver
        val folder = if (video) Environment.DIRECTORY_DOWNLOADS else Environment.DIRECTORY_MUSIC
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension) ?: when (f.extension) { "mp3" -> "audio/mpeg"; "opus" -> "audio/ogg"; "m4a" -> "audio/mp4"; else -> "video/mp4" }
        if (Build.VERSION.SDK_INT >= 29) {
            fun put(col: Uri, dir: String): Uri {
                val u = cr.insert(col, ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name); put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH, "$dir/yotuve"); put(MediaStore.MediaColumns.IS_PENDING, 1)
                }) ?: error("El móvil no deja guardar el fichero")
                try {
                    (cr.openOutputStream(u) ?: error("El móvil no deja escribir el fichero")).use { o -> f.inputStream().use { it.copyTo(o, 1 shl 16) } }
                    cr.update(u, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
                } catch (e: Exception) { runCatching { cr.delete(u, null, null) }; throw e }
                return u
            }
            if (!video) try { return put(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, folder) }
                catch (_: IllegalArgumentException) { }   // el móvil no reconoce ese tipo como música: a Descargas
            return put(MediaStore.Downloads.EXTERNAL_CONTENT_URI, Environment.DIRECTORY_DOWNLOADS)
        }
        // Android 8 y 9: carpeta pública si hay permiso; si no, la de la app
        @Suppress("DEPRECATION") val pub = File(Environment.getExternalStoragePublicDirectory(folder), "yotuve")
        val out = try { pub.mkdirs(); f.copyTo(File(pub, name), overwrite = true) }
            catch (_: Exception) { f.copyTo(File(ctx.getExternalFilesDir(folder), name), overwrite = true) }
        android.media.MediaScannerConnection.scanFile(ctx, arrayOf(out.absolutePath), arrayOf(mime), null)
        return androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", out)
    }

    // ---------- Enviar a la pantalla web
    /** El fichero pasa por el puente sin guardarse en él: el navegador lo va recibiendo mientras el móvil lo sube. */
    private fun sendToWeb(k: String, f: File, name: String, key: String) {
        val http = Http.client.newBuilder().readTimeout(150, TimeUnit.SECONDS).writeTimeout(150, TimeUnit.SECONDS).retryOnConnectionFailure(false).build()
        val total = f.length()
        val body = object : RequestBody() {
            override fun contentType(): MediaType = "application/octet-stream".toMediaType()
            override fun contentLength() = total
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) {
                val buf = ByteArray(1 shl 16); var sent = 0L; var shown = -1
                f.inputStream().use { s ->
                    while (true) {
                        val n = s.read(buf); if (n < 0) break
                        sink.write(buf, 0, n); sent += n
                        val pct = (sent * 100 / total).toInt()
                        if (pct != shown) { shown = pct; val x = sent.toFloat() / total; scope.launch { set(key) { if (state == Dl.State.SEND) copy(progress = x) else this } } }
                    }
                }
            }
        }
        val call = http.newCall(Request.Builder().url("${Screen.SRV}/f/$k").header("X-Nombre", Uri.encode(name)).post(body).build())
        upload = call
        try {
            val code = call.execute().use { it.code }
            if (code != 200) error(when (code) {
                404 -> "El puente es antiguo y no admite enviar ficheros: hay que actualizarlo"
                408 -> "La pantalla no recogió el fichero"
                413 -> "El fichero es demasiado grande para el puente"
                429, 503 -> "El puente está ocupado con otros envíos: inténtalo en un momento"
                else -> "El envío se cortó ($code)"
            })
        } catch (e: java.io.IOException) { throw Exception("El envío a la pantalla se cortó", e) }
        finally { upload = null }
    }
}
