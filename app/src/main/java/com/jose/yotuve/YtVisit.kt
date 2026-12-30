package com.jose.yotuve

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * La «visita» anónima que YouTube da a cualquiera que abre su página: un identificador y unas cookies, sin cuenta.
 * Sin ella rechaza las peticiones directas de enlaces («inicia sesión»), que es por lo que todo pasaba por yt-dlp
 * (él abre la página en cada vídeo). Aquí se abre una vez y sirve para todos los vídeos durante unas horas.
 * Solo vive en memoria: al cerrar la app se olvida.
 */
object YtVisit {
    class Visit(val id: String, val cookies: String, val at: Long) {
        val age get() = System.currentTimeMillis() - at
        /** Para el medidor: qué ha dado YouTube, sin enseñar los valores. */
        fun describe() = "OK, identificador de ${id.length} letras, cookies " + cookies.split("; ").map { it.substringBefore('=') }.joinToString(",")
    }

    @Volatile private var current: Visit? = null
    private val lock = Mutex()
    private const val MAX_AGE = 5 * 3600_000L
    private const val BASE_COOKIES = "SOCS=CAI; PREF=hl=es&tz=UTC"
    private const val UA = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/15.5 Safari/605.1.15,gzip(gfe)"

    private val ID = Regex(""""(?:VISITOR_DATA|visitorData)"\s*:\s*"([^"]{10,600})"""")

    fun parseId(html: String): String? = ID.find(html)?.groupValues?.get(1)
        ?.replace("\\u003d", "=")?.replace("\\u003D", "=")?.replace("\\u0026", "&")?.takeIf { v -> v.all { it.code in 33..126 } && '\\' !in v }

    /** De las cabeceras Set-Cookie a lo que se manda de vuelta («a=1; b=2»), sin las que vienen para borrarse. */
    fun parseCookies(setCookie: List<String>): String = setCookie.mapNotNull { line ->
        val kv = line.substringBefore(';').trim(); val name = kv.substringBefore('='); val value = kv.substringAfter('=', "")
        if (name.isBlank() || value.isBlank() || Regex("""(?i);\s*max-age=0\b""").containsMatchIn(line) || name in setOf("SOCS", "PREF", "CONSENT")) null else name to value
    }.toMap().entries.joinToString("; ") { "${it.key}=${it.value}" }

    /** La visita en vigor; si no hay o es vieja ([maxAge]), abre la página. null si no se pudo. */
    suspend fun get(maxAge: Long = MAX_AGE): Visit? {
        current?.takeIf { it.age < maxAge }?.let { return it }
        return lock.withLock {
            current?.takeIf { it.age < maxAge } ?: withContext(Dispatchers.IO) { runCatching { open() }.getOrNull() }?.also { current = it }
        }
    }

    /** Una visita distinta de [bad]: YouTube corta los vídeos al minuto a algunas, y durante horas. */
    suspend fun other(bad: Visit?): Visit? {
        fun good() = current?.takeIf { it !== bad && it.age < MAX_AGE }
        return good() ?: lock.withLock { good() ?: withContext(Dispatchers.IO) { runCatching { open() }.getOrNull() }?.also { current = it } }
    }

    /** Al cambiar de red: YouTube la asocia a la conexión. */
    fun forget() { current = null }
    /** Los enlaces pedidos con esta visita han fallado: no se usa más. */
    fun forget(bad: Visit?) { if (bad != null && current === bad) current = null }

    private fun open(): Visit? {
        val req = Request.Builder().url("https://www.youtube.com/watch?v=jNQXAC9IVRw&bpctr=9999999999&has_verified=1")
            .header("User-Agent", UA).header("Cookie", BASE_COOKIES).header("Accept-Language", "es-ES,es;q=0.9").build()
        Http.client.newCall(req).execute().use { r ->
            if (!r.isSuccessful) return null
            val id = parseId(r.body?.string() ?: return null) ?: return null
            return Visit(id, listOf(BASE_COOKIES, parseCookies(r.headers("Set-Cookie"))).filter { it.isNotBlank() }.joinToString("; "), System.currentTimeMillis())
        }
    }
}
