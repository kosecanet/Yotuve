package com.jose.yotuve

/** Una calidad que se puede elegir al descargar. [size]: bytes aproximados (null si no se sabe). */
data class DlChoice(val key: String, val label: String, val note: String, val size: Long?)

/**
 * Qué calidades se ofrecen al descargar y qué hay que pedir para cada una (sin tocar red ni ficheros).
 * Claves: "v1080", "v720"… para vídeo; "m4a", "opus", "mp3-320", "mp3-192" y "m4a-low" para solo sonido.
 */
object DlPlan {
    /** Qué pistas bajar (sin ninguna: el fichero único con imagen y sonido), en qué acaba y con qué opciones de yt-dlp. */
    data class Pick(val video: VFormat?, val audio: AFormat?, val ext: String, val args: List<String>)

    fun isVideo(key: String) = key.matches(Regex("v\\d{3,4}"))
    fun isAudio(key: String) = key in setOf("m4a", "opus", "mp3-320", "mp3-192", "m4a-low")
    fun valid(key: String) = isVideo(key) || isAudio(key)

    private fun param(url: String, k: String) = Regex("[?&/]$k[=/]([^&/]+)").find(url)?.groupValues?.get(1)
    private fun bytes(url: String?) = url?.let { param(it, "clen")?.toLongOrNull() }
    private fun seconds(url: String?) = url?.let { param(it, "dur")?.toDoubleOrNull() }

    private fun m4a(st: Streams?) = st?.audios?.filter { it.ext == "m4a" }?.maxByOrNull { it.kbps }
    private fun opus(st: Streams?) = st?.audios?.filter { it.ext == "webm" }?.maxByOrNull { it.kbps }
    private fun low(st: Streams?): AFormat? {
        val all = st?.audios?.filter { it.ext == "m4a" } ?: return null
        val l = all.minByOrNull { it.kbps } ?: return null
        return l.takeIf { it.kbps * 10 < (all.maxOf { a -> a.kbps }) * 7 }   // solo si de verdad es más pequeña
    }

    /** Solo sonido. [st] null: aún no se sabe qué hay (una lista entera, o una canción sin buscar todavía). */
    fun audio(st: Streams?, duration: Long?): List<DlChoice> {
        val best = m4a(st); val op = opus(st); val lo = low(st)
        val secs = duration?.toDouble() ?: seconds(best?.url) ?: seconds(op?.url)
        fun est(kbps: Int) = secs?.let { (it * kbps * 125).toLong() }
        fun kb(a: AFormat?, def: Int) = a?.kbps?.takeIf { it > 0 } ?: def
        val known = st != null && st.audios.isNotEmpty()
        return listOfNotNull(
            DlChoice("m4a", "Original (M4A)", "${kb(best, 128)} kbps · recomendada", bytes(best?.url) ?: est(kb(best, 128))),
            if (!known || op != null) DlChoice("opus", "Máxima (Opus)", "${kb(op, 150)} kbps · la que mejor suena; algún coche no la lee",
                bytes(op?.url) ?: est(kb(op, 150))) else null,
            DlChoice("mp3-320", "MP3 a 320", "Para coches y USB antiguos · ocupa más, no suena mejor", est(320)),
            DlChoice("mp3-192", "MP3 a 192", "Para coches y USB antiguos", est(192)),
            if (!known || lo != null) DlChoice("m4a-low", "Ligera (M4A)", "${kb(lo, 48)} kbps · la más pequeña", bytes(lo?.url) ?: est(kb(lo, 48))) else null)
    }

    /** Vídeo con sonido, de mayor a menor. Sin formatos separados solo hay una calidad (360p). */
    fun video(st: Streams): List<DlChoice> {
        val snd = bytes(m4a(st)?.url) ?: 0
        val name = mapOf(1080 to "Full HD", 720 to "HD · recomendada", 480 to "Normal", 360 to "Pequeña")
        return st.videos.filter { it.height >= 240 }.sortedByDescending { it.height }
            .map { DlChoice("v${it.height}", "${it.height}p", name[it.height] ?: if (it.height < 360) "Muy pequeña" else "", bytes(it.url)?.plus(snd)) }
            .ifEmpty { listOf(DlChoice("v360", "360p", "La única disponible", bytes(st.video))) }
    }

    /**
     * Qué bajar para la calidad [key]. null: estos enlaces no la tienen (habrá que pedir otros). Con [any] se
     * acepta lo que haya, aunque sea peor.
     */
    fun pick(key: String, st: Streams, any: Boolean = false): Pick? {
        if (isVideo(key)) {
            val want = key.drop(1).toInt()
            val v = st.videos.filter { it.height <= want }.maxByOrNull { it.height } ?: st.videos.minByOrNull { it.height }
            val a = m4a(st) ?: opus(st)
            if (v != null && a != null && (any || v.height >= minOf(want, 360))) return Pick(v, a, "mp4", listOf("--merge-output-format", "mp4"))
            return if (any || want <= 360) Pick(null, null, "mp4", listOf("--remux-video", "mp4")) else null
        }
        val m = m4a(st); val o = opus(st)
        fun conv(fmt: String, q: String? = null) = listOf("-x", "--audio-format", fmt) + (q?.let { listOf("--audio-quality", it) } ?: emptyList())
        val p = when (key) {
            "opus" -> if (o != null) Pick(null, o, "opus", conv("opus")) else m?.let { Pick(null, it, "m4a", conv("m4a")) }
            "mp3-320", "mp3-192" -> (listOfNotNull(o, m).maxByOrNull { it.kbps })?.let { Pick(null, it, "mp3", conv("mp3", key.drop(4) + "K")) }
            "m4a-low" -> (low(st) ?: m)?.let { Pick(null, it, "m4a", conv("m4a")) }
            else -> (m ?: o)?.let { Pick(null, it, "m4a", conv("m4a")) }
        }
        if (p != null || !any) return p
        val fmt = if (key.startsWith("mp3")) "mp3" else "m4a"   // un solo fichero con imagen y sonido: se queda el sonido
        return Pick(null, null, fmt, conv(fmt, if (fmt == "mp3") key.drop(4) + "K" else null))
    }

    /** Nombre del fichero: "Artista - Título.mp3", sin caracteres que el móvil o Windows no admiten. */
    fun fileName(title: String, artist: String, key: String, ext: String): String {
        fun clean(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ").replace(Regex("\\s+"), " ").trim().trim('.').trim()
        val t = clean(title).ifBlank { "yotuve" }; val a = clean(artist.removeSuffix(" - Topic"))
        val base = if (isVideo(key)) "$t (${key.drop(1)}p)" else if (a.isBlank() || t.startsWith(a, ignoreCase = true)) t else "$a - $t"
        // El límite de Android es de 255 bytes, no letras: una tilde ocupa dos
        var b = base; while (b.toByteArray().size > 180) b = b.dropLast(if (b.length > 1 && b.last().isLowSurrogate()) 2 else 1)
        return b.trim() + "." + ext
    }

    /** Avance total (0..1) a partir de lo que escribe yt-dlp; el vídeo son dos ficheros: imagen y sonido. */
    class Progress(private val parts: Int) {
        private var part = 0; private var last = 0f
        var making = false; private set
        fun line(l: String): Float {
            if ("[download] Destination" in l) part++
            if (l.startsWith("[ExtractAudio]") || l.startsWith("[Merger]") || l.startsWith("[Metadata]") || l.startsWith("[Fixup") || l.startsWith("[EmbedThumbnail]")) { making = true; last = 1f }
            Regex("""\[download]\s+([\d.]+)%""").find(l)?.groupValues?.get(1)?.toFloatOrNull()?.let { p ->
                val f = (p / 100f).coerceIn(0f, 1f)
                val total = if (parts < 2) f else if (part <= 1) f * 0.9f else 0.9f + f * 0.1f
                if (!making && total > last) last = total
            }
            return last
        }
    }
}

/** "3,4 MB" */
fun fmtSize(b: Long?): String? = b?.let {
    if (it >= 1_000_000_000) "%.1f GB".format(java.util.Locale("es"), it / 1e9)
    else if (it >= 9_950_000) "${Math.round(it / 1e6)} MB" else "%.1f MB".format(java.util.Locale("es"), it / 1e6)
}
