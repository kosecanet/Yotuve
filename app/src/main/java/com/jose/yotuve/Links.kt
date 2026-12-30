package com.jose.yotuve

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import java.io.InterruptedIOException
import java.net.URLDecoder

/** Lo que se sabe de un enlace de YouTube con solo leerlo. */
object LinkInfo {
    /** La prueba de YouTube que corta a la visita que le toca: el enlace da el primer minuto y luego responde 403. */
    private const val CUT = "52227522"
    /** Clientes a los que YouTube ya no da más que el primer minuto si no llevan su código de autenticidad. */
    private val cutClients = setOf("ANDROID_VR", "ANDROID", "IOS")

    private fun param(u: String, k: String) = Regex("[?&]$k=([^&]*)").find(u)?.groupValues?.get(1)?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrNull() }

    /** ¿Este enlace solo va a dar el primer minuto? (Al cliente de tele la prueba no le afecta.) */
    fun limited(u: String): Boolean {
        val c = param(u, "c") ?: ""
        return c in cutClients || (!c.startsWith("TVHTML5") && CUT in (param(u, "fexp") ?: "").split(Regex("\\D+")))
    }

    /** Qué fichero es (formato, tamaño y duración): con el mismo, los trozos de un enlace y de otro encajan. */
    fun file(u: String): String? {
        val itag = param(u, "itag") ?: return null; val clen = param(u, "clen") ?: return null
        return "$itag-$clen-${param(u, "dur") ?: ""}"
    }

    /** Todos los enlaces de un vídeo, por fichero. */
    fun files(st: Streams): Map<String, String> {
        val dash = st.dash?.let { x -> Regex("<BaseURL>(.*?)</BaseURL>").findAll(x).map {
            it.groupValues[1].replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&amp;", "&") }.toList() } ?: emptyList()
        return (st.videos.map { it.url } + st.audios.map { it.url } + dash + listOfNotNull(st.video, st.audio))
            .mapNotNull { u -> file(u)?.let { it to u } }.toMap()
    }
}

/**
 * Enlaces en vigor de cada vídeo. YouTube a veces rechaza un enlace a mitad de la reproducción: aquí se piden otros y
 * quien esté leyendo (imagen, sonido, música, DJ…) sigue por el mismo punto con el nuevo, sin que se note.
 */
object Links {
    class Now(val url: String, val ua: String?)
    private class Entry(val v: Video, val st: Streams, val files: Map<String, String>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val entries = Lru<String, Entry>(200)
    private val owner = Lru<String, String>(4000)          // fichero → vídeo
    private val tries = Lru<String, List<Long>>(200)
    private val running = HashMap<String, Deferred<Boolean>>()

    /** Cómo se consiguen enlaces nuevos (se cambia en las pruebas). */
    internal var source: suspend (v: Video, old: Streams, n: Int, deep: Boolean) -> Streams? = { v, old, n, deep -> Repo.renewed(v, old, n, deep) }

    @Synchronized fun put(v: Video, st: Streams) {
        val files = LinkInfo.files(st)
        entries[v.id] = Entry(v, st, files); files.keys.forEach { owner[it] = v.id }
    }
    @Synchronized fun streams(id: String): Streams? = entries[id]?.st

    /** El enlace que hay que usar ahora para el fichero de [url]. */
    @Synchronized fun now(url: String): Now? {
        val f = LinkInfo.file(url) ?: return null
        val e = entries[owner[f] ?: return null] ?: return null
        return e.files[f]?.let { Now(it, e.st.ua) }
    }

    /**
     * Pide enlaces nuevos para un vídeo. Una sola petición aunque la necesiten a la vez la imagen y el sonido.
     * [deep]: se está viendo, así que si hace falta se recurre a yt-dlp (hasta 3 veces cada 10 minutos).
     */
    suspend fun renew(id: String, deep: Boolean): Boolean {
        val job = synchronized(this) {
            val e = entries[id] ?: return false; val key = "$id|$deep"
            running[key]?.takeIf { it.isActive } ?: run {
                val t = System.currentTimeMillis()
                val past = (tries[id] ?: emptyList()).filter { t - it < 600_000 }
                if (deep) { if (past.size >= 3) return false; tries[id] = past + t }
                scope.async {
                    val st = runCatching { source(e.v, e.st, past.size + 1, deep) }.getOrNull() ?: return@async false
                    put(e.v, st)
                    Diag.log("$id enlaces renovados en ${fmtSec(System.currentTimeMillis() - t)}${if (st.visit != null) " (otra visita)" else " (yt-dlp)"}"); true
                }.also { running[key] = it }
            }
        }
        return job.await()
    }

    /** Si los enlaces de un vídeo solo valen para el primer minuto, va pidiendo otros sin hacer esperar a nadie. */
    fun heal(id: String, deep: Boolean) { scope.launch { if (streams(id)?.limited == true) renew(id, deep) } }

    /** YouTube ha rechazado [used] para el fichero de [url]: el siguiente que probar, o null. Espera a tenerlo. */
    fun after(url: String, used: String): Now? {
        now(url)?.takeIf { it.url != used }?.let { return it }   // ya se había cambiado
        val id = synchronized(this) { LinkInfo.file(url)?.let { owner[it] } } ?: return null
        Diag.log("$id YouTube corta el enlace a mitad${if (LinkInfo.limited(used)) " (visita limitada)" else ""}")
        val ok = try { runBlocking { withTimeoutOrNull(30_000) { renew(id, true) } } }
            catch (e: InterruptedException) { throw InterruptedIOException() }   // el reproductor ya no lo necesita
        return if (ok == true) now(url)?.takeIf { it.url != used } else null
    }
}

/** Lee de YouTube con el enlace en vigor y, si lo rechaza, espera a tener otro y sigue por el mismo punto. */
@OptIn(UnstableApi::class)
class FreshDataSource(private val up: HttpDataSource, private val ua: String, private val plainUa: String) : DataSource {
    private var uri: Uri? = null

    override fun open(spec: DataSpec): Long {
        uri = spec.uri
        val url = spec.uri.toString(); var link = Links.now(url); var left = 3
        while (true) {
            val used = link?.url ?: url; val agent = if (link == null) ua else link.ua ?: plainUa
            try {
                return up.open(spec.buildUpon().setUri(used).setHttpRequestHeaders(spec.httpRequestHeaders + ("User-Agent" to agent)).build())
            } catch (e: HttpDataSource.InvalidResponseCodeException) {
                if ((e.responseCode != 403 && e.responseCode != 410) || left-- == 0) throw e
                link = Links.after(url, used) ?: throw e
                up.close()
            }
        }
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int) = up.read(buffer, offset, length)
    override fun getUri() = uri
    override fun getResponseHeaders(): Map<String, List<String>> = up.responseHeaders
    override fun addTransferListener(l: TransferListener) = up.addTransferListener(l)
    override fun close() { uri = null; up.close() }
}
