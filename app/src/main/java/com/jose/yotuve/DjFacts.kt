package com.jose.yotuve

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONObject

/** Datos para que el DJ los cuente: la introducción de Wikipedia en español (canción y artista) y las visitas de YouTube. */
object DjFacts {
    private val cache = Lru<String, SongFacts>(60)

    suspend fun of(t: Track): SongFacts {
        val k = VibePlan.songKey(t.title, t.artist)
        synchronized(cache) { cache[k] }?.let { return it }
        val s = DjTalk.Said(t.title, t.artist)
        val f = withTimeoutOrNull(9_000) {
            coroutineScope {
                val song = async { page("${DjTalk.title(t.title)} ${DjTalk.artist(t.artist)} canción") { p, i -> DjTalk.isSong(p, i, s) } }
                val artist = async { page(DjTalk.artist(t.artist).split(" y ").first()) { p, i -> DjTalk.isArtist(p, i, s) } }
                val views = async { t.id?.let { runCatching { Innertube.meta(it)?.views }.getOrNull() } }
                val x = song.await()
                SongFacts(x?.let { DjTalk.year(it) }, views.await(), x?.let { DjTalk.notes(it) } ?: emptyList(), artist.await()?.let { DjTalk.notes(it) } ?: emptyList())
            }
        } ?: return SongFacts()
        synchronized(cache) { cache[k] = f }
        return f
    }

    /** La introducción del primer artículo que pasa la comprobación [ok]. A Wikipedia solo le llegan título y artista. */
    private suspend fun page(q: String, ok: (String, String) -> Boolean): String? = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://es.wikipedia.org/w/api.php".toHttpUrl().newBuilder().apply {
                mapOf("action" to "query", "format" to "json", "formatversion" to "2", "redirects" to "1", "prop" to "extracts", "exintro" to "1", "explaintext" to "1",
                    "exlimit" to "5", "generator" to "search", "gsrlimit" to "5", "gsrsearch" to q.take(200)).forEach { (k, v) -> addQueryParameter(k, v) }
            }.build()
            val req = Request.Builder().url(url).header("User-Agent", "yotuve (https://github.com/kosecanet/Yotuve)").build()
            val j = Http.client.newCall(req).execute().use { r -> if (r.isSuccessful) JSONObject(r.body?.string() ?: "{}") else return@runCatching null }
            val a = j.optJSONObject("query")?.optJSONArray("pages") ?: return@runCatching null
            (0 until a.length()).map { a.getJSONObject(it) }.sortedBy { it.optInt("index", 99) }
                .firstOrNull { ok(it.optString("title"), it.optString("extract")) }?.optString("extract")
        }.getOrNull()
    }
}
