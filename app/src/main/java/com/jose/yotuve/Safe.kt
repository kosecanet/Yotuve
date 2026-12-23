package com.jose.yotuve

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Comprobaciones de lo que llega de fuera (pantalla web, enlaces pegados o compartidos) antes de pasárselo a yt-dlp
 * o guardarlo. yt-dlp abre cualquier dirección y trata como opción todo lo que empiece por "-": solo se le dan
 * direcciones de YouTube montadas o revisadas aquí.
 */
object Safe {
    private val VIDEO_ID = Regex("""[\w-]{11}""")
    private val LIST = Regex("""[?&]list=([\w-]{2,80})""")

    fun videoId(s: String?): Boolean = s != null && VIDEO_ID.matches(s)

    /** La dirección, normalizada, si es https y de YouTube; si no, null. */
    fun youtubeUrl(s: String): String? {
        val u = s.trim().toHttpUrlOrNull() ?: return null
        val ok = u.host == "youtube.com" || u.host.endsWith(".youtube.com")
        return if (ok && u.isHttps && u.port == 443 && u.username.isEmpty() && u.password.isEmpty()) u.toString() else null
    }

    /** Dirección de una lista de YouTube a partir de un enlace pegado (se queda solo con los identificadores). */
    fun playlistUrl(s: String): String? {
        val list = LIST.find(s)?.groupValues?.get(1) ?: return null
        val v = Repo.idFromLink(s)
        return if (v != null) "https://www.youtube.com/watch?v=$v&list=$list" else "https://www.youtube.com/playlist?list=$list"
    }
}

/** Caché en memoria con tope: al pasarse, olvida lo que hace más que no se usa. No es segura entre hilos: usar con synchronized. */
class Lru<K, V>(private val max: Int) : LinkedHashMap<K, V>(16, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean = size > max
}
