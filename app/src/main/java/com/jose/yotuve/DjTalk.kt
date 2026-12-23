package com.jose.yotuve

/** Lo que se sabe de una canción. Sale de Wikipedia y de YouTube; si no hay nada, no se dice nada: no se inventa. */
data class SongFacts(
    val year: Int? = null, val views: Long? = null,
    /** Frases sobre la canción y sobre el artista, de más a menos interesantes. */
    val song: List<String> = emptyList(), val artist: List<String> = emptyList(),
)

/**
 * Lo que dice DJ Opus. Sin red ni Android, para poder probarlo (ver app/src/test). No repite muletillas seguidas ni
 * vuelve a contar el mismo dato.
 */
class DjTalk(private val random: () -> Double = Math::random) {
    class Said(val title: String, val artist: String, val liked: Boolean = false)
    /** [wiki]: lleva una frase de Wikipedia (se indica en pantalla). */
    class Line(val text: String, val wiki: Boolean = false)

    private val used = ArrayDeque<String>()
    private val told = HashSet<String>()

    /** Una frase de la lista que no se haya usado hace poco; si se han usado todas, la que hace más tiempo. */
    private fun one(vararg l: String): String {
        val fresh = l.filter { bare(it) !in used }
        val x = if (fresh.isEmpty()) l.minBy { used.lastIndexOf(bare(it)) } else fresh[(random() * fresh.size).toInt().coerceIn(0, fresh.size - 1)]
        used += bare(x); while (used.size > 24) used.removeFirst()
        return x
    }
    /** La frase sin los nombres de esta vez: es la muletilla lo que no debe repetirse. */
    private var names: List<String> = emptyList()
    private fun bare(x: String) = names.fold(x) { a, n -> if (n.isBlank()) a else a.replace(n, "#") }

    fun hello(hour: Int, vibe: String, next: Said?): Line {
        val hi = when (hour) { in 6..13 -> "Buenos días"; in 14..20 -> "Buenas tardes"; else -> "Buenas noches" }
        val what = vibe(vibe); names = listOfNotNull(next?.let { name(it) }, what)
        val a = one("$hi, soy DJ Opus.", "$hi. Aquí DJ Opus, a los mandos.", "Hola, hola. Soy DJ Opus.", "$hi. Se pone a los platos DJ Opus.")
        val b = if (what != null) one("Hoy, $what.", "Vamos con $what.", "Esta sesión va de $what.") else one("Yo me encargo de la música.", "Tú relájate, que de mezclar me ocupo yo.", "Vamos a pasarlo bien con tu lista.")
        val c = next?.let { val n = name(it); one("Empezamos con $n.", "Y arrancamos con $n.", "Para abrir, $n.") }
        return Line(listOfNotNull(a, b, c).joinToString(" "))
    }

    fun newVibe(vibe: String, next: Said): Line {
        val w = vibe(vibe) ?: "tu lista"; val n = name(next); names = listOf(n, w)
        return Line(one("Cambio de ambiente: ahora, $w. Y empezamos con $n.", "Giro de timón: nos vamos a $w, con $n.", "Venga, $w. Suena $n."))
    }

    /** Paso de una canción a otra. Con un dato si lo hay (y [facts] manda sobre las frases hechas). */
    fun bridge(prev: Said?, next: Said, f: SongFacts, vibe: String, wantFact: Boolean): Line {
        val n = name(next); val p = prev?.let { name(it) }
        names = listOf(n, p ?: "", title(next.title), artist(next.artist), vibe(vibe) ?: "", f.year?.toString() ?: "", f.views?.let { millions(it) } ?: "")
        if (wantFact) {
            val s = (f.song + f.artist).firstOrNull { it !in told }
            if (s != null) {
                told += s
                val aboutSong = s in f.song
                val lead = if (aboutSong) one("Ahora suena $n.", "Escucha esto: $n.", "Llega $n.", "Seguimos con $n.") else one("Ahora, $n.", "Turno para $n.", "Seguimos con $n.")
                val tag = if (aboutSong) one("Un dato:", "¿Lo sabías?", "Una curiosidad:", "Para los curiosos:") else one("Sobre ${artist(next.artist)}:", "Un apunte sobre el artista:", "Por si no lo sabías:")
                val t = "$lead $tag $s"
                if (t.length <= MAX) return Line(t, true)
                if (s.length <= MAX - 40) return Line("$n. $s", true)
            }
        }
        val year = f.year; val views = f.views
        return Line(when {
            next.liked && random() < 0.6 -> one("Esta sé que te gusta: $n.", "Una de las tuyas: $n.", "Te guardaba esta: $n.")
            year != null && random() < 0.6 -> one("Nos vamos a $year: $n.", "Corría el año $year cuando salió esto: $n.", "De $year, $n.")
            views != null && views >= 100_000_000 && random() < 0.6 -> one("${millions(views)} de reproducciones en YouTube, y contando: $n.", "Un fenómeno en YouTube, con más de ${millions(views)} de reproducciones: $n.")
            prev != null && VibePlan.artistKey(prev.artist) == VibePlan.artistKey(next.artist) -> one("Más de ${artist(next.artist)}: ${title(next.title)}.", "Repetimos con ${artist(next.artist)}. ${title(next.title)}.")
            p != null && random() < 0.45 -> one("Eso ha sido $p. Y ahora, $n.", "Acabas de escuchar $p. Seguimos con $n.", "Dejamos atrás $p, y entra $n.")
            vibe(vibe) != null && random() < 0.3 -> one("Sigues con DJ Opus y ${vibe(vibe)}. Ahora, $n.", "Más de ${vibe(vibe)}: $n.")
            else -> one("Ahora, $n.", "Y ahora, $n.", "Entra $n.", "Seguimos con $n.", "Que no pare la música: $n.", "Sube el volumen, que llega $n.", "Esto es $n.", "Y para seguir, $n.")
        })
    }

    companion object {
        /** Más largo tapa demasiada canción (son unos 15 segundos). */
        const val MAX = 250

        fun title(t: String) = t.replace(Regex("\\s*[(\\[][^)\\]]*[)\\]]"), "").replace(Regex("\\s[-–—]\\s.*(remaster|version|versión|mono|stereo|edit|mix|live|directo).*$", RegexOption.IGNORE_CASE), "")
            .replace(Regex("\\s+(feat\\.?|ft\\.?)\\s.*$", RegexOption.IGNORE_CASE), "").replace("&", "y").replace(Regex("[\"«»“”|/]"), " ").replace(Regex("\\s+"), " ").trim().ifBlank { t }
        fun artist(a: String): String {
            val l = a.removeSuffix(" - Topic").replace(Regex("VEVO$"), "").replace("&", " y ").replace(Regex("\\s+(feat\\.?|ft\\.?)\\s+", RegexOption.IGNORE_CASE), ", ")
                .replace(Regex("\\s+"), " ").trim().split(Regex("\\s*,\\s*")).filter { it.isNotBlank() }
            return if (l.size > 1 && " y " !in l[1]) "${l[0]} y ${l[1]}" else l.firstOrNull() ?: ""
        }
        fun name(s: Said): String { val a = artist(s.artist); val t = title(s.title)
            // «Queen - Bohemian Rhapsody» ya lleva el artista
            return if (a.isBlank() || VibePlan.plain(t).startsWith(VibePlan.plain(a))) t.replace(Regex("\\s[-–—]\\s"), ", ") else "$t, de $a" }

        /** «para correr» → «música para correr»; «80s» → «los años 80». */
        fun vibe(v: String): String? {
            val t = v.trim(); if (t.isBlank()) return null
            val p = VibePlan.parse(t)
            if (p.years != null && p.words.isEmpty()) return if (p.years.first >= 2000) "los años ${p.years.first}" else "los años ${p.years.first % 100}"
            val low = VibePlan.plain(t)
            return if (low.startsWith("para ") || (p.words.size == 1 && ADJ.any { low.startsWith(it) })) "música $t" else t
        }
        private val ADJ = listOf("alegr", "feliz", "triste", "tranquil", "relaj", "animad", "romantic", "electronic", "clasic", "infantil", "latin", "espanol", "melancolic")
        private fun millions(v: Long) = "${v / 1_000_000} millones"

        // ---------- Sacar datos de la introducción de un artículo de Wikipedia
        private val GOOD = listOf("numero uno" to 3.0, "primer puesto" to 3.0, "listas" to 1.5, "premio" to 2.5, "grammy" to 3.0, "oscar" to 2.0, "eurovision" to 3.0, "record" to 2.0,
            "millones" to 2.5, "mas vendid" to 3.0, "platino" to 2.0, "pelicula" to 2.5, "serie de television" to 2.0, "banda sonora" to 2.0, "anuncio" to 2.0, "inspira" to 3.0, "dedica" to 2.5,
            "trata de" to 2.5, "habla de" to 2.5, "letra" to 1.5, "escrit" to 1.8, "compuest" to 1.8, "compuso" to 1.8, "grab" to 1.2, "version" to 1.5, "himno" to 2.0, "mejores canciones" to 3.0,
            "origina" to 1.0, "formad" to 1.8, "fundad" to 1.8, "nacid" to 0.8, "debut" to 1.2, "exito" to 1.2, "critic" to 0.8, "publicad" to 0.8, "lanzad" to 0.8)
        /** Empiezan apoyándose en la frase anterior: sueltas no se entienden. */
        private val LOOSE = Regex("^(ademas|sin embargo|tambien|asimismo|por otro lado|por ello|por eso|no obstante|esto|ello|este|estos|estas|aquel|dicho|dicha|en ella|en el(?!\\s+(ano|disco|album))|segun|aunque|pero|entonces|luego|despues|posteriormente|ambos|ambas)\\b")

        fun sentences(text: String): List<String> {
            var t = text
            repeat(3) { t = t.replace(Regex("\\s*[(\\[][^()\\[\\]]*[)\\]]"), "") }   // paréntesis, uno dentro de otro
            t = t.replace(Regex("\\s+([,.;:])"), "$1").replace(Regex("\\s+"), " ").trim()
            val out = ArrayList<String>(); var from = 0
            for (m in Regex("[.!?]»?\\s+(?=[«\"¿¡]?[\\p{Lu}\\d])").findAll(t)) {
                val before = t.substring(from, m.range.first + 1)
                // «EE. UU.», «S. A.», «J. Lennon», «n.º 1», «Dr. Dre»: ese punto no acaba la frase
                if (Regex("(\\b\\p{Lu}|\\bEE|\\bUU|\\bDr|\\bSr|\\bSra|\\bSt|\\bJr|\\bMr|\\bMrs|\\bvs|\\bfeat|\\bft|\\bn|\\bnúm|\\bp|\\baprox)\\.$").containsMatchIn(before)) continue
                out += t.substring(from, m.range.last + 1).trim(); from = m.range.last + 1
            }
            if (from < t.length) out += t.substring(from).trim()
            return out
        }

        /** Las frases que merece la pena contar, la mejor primero. */
        fun notes(intro: String): List<String> = sentences(intro.lineSequence().filter { it.isNotBlank() }.joinToString(" ")).mapIndexedNotNull { i, s ->
            val p = VibePlan.plain(s)
            if (s.length !in 40..190 || LOOSE.containsMatchIn(p) || !s.endsWith(".") || s.count { it == ',' } > 5 || Regex("[/={}<>\\\\]|https?").containsMatchIn(s)) return@mapIndexedNotNull null
            if (s.count { it == '«' } != s.count { it == '»' }) return@mapIndexedNotNull null
            var sc = GOOD.sumOf { (k, v) -> if (k in p) v else 0.0 } - i * 0.15
            if (s.length > 150) sc -= 0.8
            s to sc
        }.filter { it.second >= 1.0 }.sortedByDescending { it.second }.map { it.first.replace(Regex("[«»\"“”]"), "") }.take(4)

        /** Año de la canción según el principio del artículo («…publicada en 1982 como sencillo…»). */
        fun year(intro: String): Int? = sentences(intro).take(3).firstNotNullOfOrNull { s ->
            Regex("(?:publicad|lanzad|editad|estrenad|sencillo|single|cancion|álbum|album|disco)[^.]{0,110}?\\b(19[2-9]\\d|20[0-4]\\d)\\b", RegexOption.IGNORE_CASE).find(VibePlan.plain(s))?.groupValues?.get(1)?.toInt() }

        private val SONG = Regex("\\b(cancion|sencillo|single|tema|balada|himno|pieza|composicion|pasodoble|rumba|bolero)\\b")
        private val ARTIST = Regex("\\b(banda|grupo|cantante|cantautora?|musico|musica|duo|trio|cuarteto|compositora?|rapero|rapera|disc jockey|dj|productor|artista|solista|orquesta|conjunto|agrupacion|cantaora?|guitarrista)\\b")
        private fun same(page: String, name: String) = VibePlan.plain(page.replace(Regex("\\s*\\([^)]*\\)"), "")).replace(Regex("[^\\p{L}\\p{N}]"), "") == VibePlan.plain(name).replace(Regex("[^\\p{L}\\p{N}]"), "")

        /** ¿Es el artículo de esta canción? Mismo título, dice que es una canción y nombra al artista. */
        fun isSong(page: String, intro: String, s: Said): Boolean {
            val i = VibePlan.plain(intro); val first = VibePlan.plain(sentences(intro).firstOrNull() ?: ""); val a = VibePlan.plain(artist(s.artist).split(" y ").first())
            return same(page, title(s.title)) && SONG.containsMatchIn(first) && a.length > 1 && a in i
        }
        fun isArtist(page: String, intro: String, s: Said) = same(page, artist(s.artist).split(" y ").first()) && ARTIST.containsMatchIn(VibePlan.plain(sentences(intro).firstOrNull() ?: ""))
    }
}
