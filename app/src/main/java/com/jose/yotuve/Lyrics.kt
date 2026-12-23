package com.jose.yotuve

import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Letra de las canciones, de LRCLIB (https://lrclib.net): libre, sin cuenta. Muchas vienen con el tiempo de cada verso.
 * Al servicio solo le llegan el título y el artista.
 */
object Lyrics {
    /** Una de las letras que ofrece el servicio. */
    class Hit(val title: String, val artist: String, val seconds: Double, val synced: String?, val plain: String?, val instrumental: Boolean)
    class Line(val at: Double, val text: String)
    /** [lines]: con tiempos; si no, [plain]: texto seguido. */
    class Result(val lines: List<Line>, val plain: String?, val instrumental: Boolean)

    private val BRACKETS = Regex("""[(\[【][^)\]】]*[)\]】]""")
    private val FEAT = Regex("""\s+(feat\.?|ft\.?|con la colaboraci[oó]n de)\s.*$""", RegexOption.IGNORE_CASE)
    private val TAIL = Regex("""\s*(\||//).*$""")
    private val EXTRA = Regex("""\b(official|oficial|video\s?clip|videoclip|lyrics?|letra|audio|en directo|remaster(ed|izado)?|hd|4k)\b""", RegexOption.IGNORE_CASE)
    private val TIME = Regex("""\[(\d{1,3}):(\d{1,2}(?:[.:]\d{1,3})?)]""")

    private fun tidy(s: String) = s.replace(BRACKETS, " ").replace(TAIL, "").replace(FEAT, "").replace(EXTRA, " ")
        .replace(Regex("""\s+"""), " ").trim(' ', '-', '–', '"', '\'', '.', ',')
    private fun artistOf(s: String) = tidy(s.removeSuffix(" - Topic").replace(Regex("""VEVO$"""), ""))

    /** Título y artista con los que buscar. «Artista - Canción» manda sobre el nombre del canal. */
    fun guesses(title: String, channel: String): List<Pair<String, String>> {
        val ch = artistOf(channel); val parts = title.split(Regex("""\s+[-–—]\s+"""), limit = 2).map(::tidy)
        val out = ArrayList<Pair<String, String>>()
        if (parts.size == 2 && parts.all { it.isNotBlank() }) {
            // A veces va al revés: «Canción - Artista»
            if (key(parts[1]) == key(ch)) out += parts[0] to parts[1] else { out += parts[1] to parts[0]; out += parts[0] to parts[1] }
        }
        if (parts.size < 2) out += tidy(title) to ch
        return out.filter { it.first.isNotBlank() }.distinct()
    }

    private fun key(s: String) = java.text.Normalizer.normalize(s.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("""[^\p{L}\p{N}]"""), "")
    private fun like(a: String, b: String): Boolean { val x = key(a); val y = key(b); return x.isNotEmpty() && y.isNotEmpty() && (x == y || (minOf(x.length, y.length) >= 4 && (x in y || y in x))) }

    /** La mejor de la lista: mismo título y artista; entre ellas, la que dura lo mismo y trae tiempos. */
    fun pick(hits: List<Hit>, title: String, artist: String, seconds: Double?): Result? {
        val same = hits.filter { like(tidy(it.title), title) && (artist.isBlank() || like(it.artist, artist)) }
        fun off(h: Hit) = if (seconds == null || seconds <= 0 || h.seconds <= 0) 5.0 else Math.abs(h.seconds - seconds)
        val exact = { h: Hit -> if (key(tidy(h.title)) == key(title)) 0 else 20 }
        // Los tiempos solo valen si es la misma grabación (dura casi igual); si no, texto seguido
        same.filter { it.synced != null && off(it) <= 8 }.minByOrNull { off(it) + exact(it) }?.let { h ->
            val l = parse(h.synced!!); if (l.isNotEmpty()) return Result(l, null, false) }
        val best = same.filter { it.plain != null || it.synced != null }.minByOrNull { off(it) + exact(it) }
        if (best != null) return Result(emptyList(), best.plain ?: parse(best.synced!!).joinToString("\n") { it.text }, false)
        return if (same.any { it.instrumental }) Result(emptyList(), null, true) else null
    }

    /** Formato LRC: «[mm:ss.cc] verso», con uno o varios tiempos por línea. */
    fun parse(lrc: String): List<Line> = lrc.lineSequence().flatMap { raw ->
        val text = raw.replace(TIME, "").trim()
        TIME.findAll(raw).map { m -> Line(m.groupValues[1].toInt() * 60 + m.groupValues[2].replace(':', '.').toDouble(), text) }
    }.sortedBy { it.at }.toList()

    private val cache = Lru<String, JSONObject>(40)

    private fun search(vararg q: Pair<String, String>): List<Hit> {
        val url = "https://lrclib.net/api/search".toHttpUrl().newBuilder().apply { q.forEach { (k, v) -> addQueryParameter(k, v) } }.build()
        val req = Request.Builder().url(url).header("User-Agent", "yotuve (https://github.com/kosecanet/Yotuve)").build()
        val body = Http.client.newCall(req).execute().use { r ->
            if (r.code == 404) return emptyList()
            if (!r.isSuccessful) error("el servicio de letras respondió ${r.code}")
            r.body?.string() ?: ""
        }
        val a = JSONArray(body)
        fun JSONObject.str(k: String) = if (isNull(k)) null else optString(k).ifBlank { null }
        return (0 until minOf(a.length(), 40)).mapNotNull { a.optJSONObject(it) }.map { o ->
            Hit(o.str("trackName") ?: "", o.str("artistName") ?: "", o.optDouble("duration", 0.0), o.str("syncedLyrics"), o.str("plainLyrics"), o.optBoolean("instrumental"))
        }
    }

    /** Para la web: {sy:[[segundos,verso]…]} con tiempos, {tx:texto} sin ellos, {in:true} instrumental o {} si no hay. Lanza error si falla la red. */
    fun find(t: Track, seconds: Double?): JSONObject {
        val k = t.id ?: "${t.title}|${t.artist}"
        synchronized(cache) { cache[k] }?.let { return it }
        var best: Result? = null
        for ((title, artist) in guesses(t.title, t.artist)) {
            val r = pick(search("track_name" to title, "artist_name" to artist), title, artist, seconds)
                ?: pick(search("q" to "$artist $title".trim()), title, artist, seconds) ?: continue
            if (best == null || (best.lines.isEmpty() && r.lines.isNotEmpty())) best = r
            if (best.lines.isNotEmpty()) break
        }
        val o = JSONObject()
        best?.let { r ->
            if (r.lines.isNotEmpty()) o.put("sy", JSONArray().apply { r.lines.take(400).forEach { put(JSONArray().put(it.at).put(it.text.take(200))) } })
            else if (r.plain != null) o.put("tx", r.plain.take(8000)) else o.put("in", true)
        }
        synchronized(cache) { cache[k] = o }
        return o
    }
}
