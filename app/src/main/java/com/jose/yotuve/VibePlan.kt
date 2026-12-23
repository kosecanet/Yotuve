package com.jose.yotuve

import java.text.Normalizer
import kotlin.math.exp
import kotlin.math.ln

/**
 * «Ambiente»: de una frase ("años 80", "rock español", "para correr") a canciones que de verdad lo son. Sin red ni
 * Android, para poder probarlo (ver app/src/test).
 *
 * Buscar la frase entre canciones no sirve: salen las que *se titulan* así. Lo que sí sabe qué es «para correr» son las
 * listas de reproducción: primero las que YouTube Music tiene ordenadas por ambientes y géneros, hechas por ellos, y
 * luego las que salen al buscar. Se juntan sus canciones y cuenta más la que está en varias.
 */
object VibePlan {
    /** [lists]: con qué buscar listas; [words]: lo que pide la frase, sin relleno. */
    data class Parsed(val text: String, val years: IntRange?, val words: Set<String>, val lists: List<String>)
    data class Song(val id: String, val title: String, val artist: String, val duration: Long?, val studio: Boolean = true)
    /** [votes]: en cuántas listas está (las que encajan peor cuentan menos); [pos]: 1 = de las primeras, 0 = de las últimas. */
    data class Cand(val song: Song, val votes: Double, val pos: Double)
    /** Lo que se sabe del oyente en este momento. */
    class Taste(val liked: Set<String> = emptySet(), val likedArtists: Set<String> = emptySet(), val badArtists: Set<String> = emptySet(),
                /** Claves de lo que no puede salir: lo de la lista y lo que no gusta. */ val used: Set<String> = emptySet(),
                /** Artistas de las últimas canciones, la más reciente al final. */ val lastArtists: List<String> = emptyList(),
                /** Lo que ya sonó estos días. */ val recent: Set<String> = emptySet(),
                /** Parecidas a la que suena ahora (su radio), de más a menos. */ val near: List<String> = emptyList())

    fun plain(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")

    private val STOP = ("para con sin los las del una unos unas que por the and for of de la el en y a o musica music cancion canciones song songs tema temas " +
        "exito exitos hits hit mejor mejores best salir hacer escuchar estar mientras cuando anos ano decada decadas epoca estilo tipo como algo mas muy poner pon ponme quiero lista playlist mix").split(" ").toSet()

    /** Cómo se llaman en inglés las listas de cada cosa (las hay muchas más y mejores). La clave es el principio de la palabra. */
    private val EN = listOf("alegr" to "feel good", "feliz" to "feel good", "animad" to "feel good", "trist" to "sad songs", "melancol" to "sad songs",
        "tranquil" to "chill", "relaj" to "chill", "relax" to "chill", "calma" to "chill", "fiesta" to "party", "bail" to "dance party", "correr" to "running",
        "gimnasio" to "workout", "gym" to "workout", "entren" to "workout", "deporte" to "workout", "romantic" to "love songs", "amor" to "love songs",
        "estudi" to "focus", "concentra" to "focus", "trabaj" to "focus", "dormir" to "sleep", "conducir" to "road trip", "coche" to "road trip",
        "viaj" to "road trip", "carretera" to "road trip", "verano" to "summer hits", "playa" to "beach", "cocinar" to "cooking", "cena" to "dinner jazz",
        "electronic" to "electronic", "clasica" to "classical", "espan" to "spanish", "infantil" to "kids", "navid" to "christmas", "villancico" to "christmas")
    /** Con esto en la frase no se busca en inglés: se quiere música de aquí. */
    private val LOCAL = listOf("espan", "castellan", "latin", "flamenc", "rumba", "copla", "verbena", "pasodoble", "cumbia", "salsa", "bachata", "ranchera", "infantil", "nino", "villancico", "catal", "valencia", "gallego", "euskera", "vasco")
    private val WORDS_DEC = listOf("cincuenta" to 1950, "sesenta" to 1960, "setenta" to 1970, "ochenta" to 1980, "noventa" to 1990, "dos mil" to 2000)

    fun parse(text: String): Parsed {
        val t = text.trim().replace(Regex("\\s+"), " "); val p = plain(t)
        if (p.isBlank()) return Parsed("", null, emptySet(), emptyList())
        val years = decades(p).firstOrNull()?.let { it..(it + 9) }
        val words = p.split(Regex("[^\\p{L}\\p{N}]+")).filter { w -> w.length > 2 && w !in STOP && !w[0].isDigit() && WORDS_DEC.none { it.first == w } }.toSet()
        val local = LOCAL.any { it in p }
        val english = words.map { w -> EN.firstOrNull { w.startsWith(it.first) }?.second ?: w }
        val lists = LinkedHashSet<String>()
        if (years != null) {
            val d = years.first % 100; val es = if (years.first >= 2000) "${years.first}" else "$d"
            val extra = words.joinToString(" ")
            lists += if (words.isEmpty()) "éxitos años $es" else t
            if (extra.isNotEmpty()) lists += "$extra años $es"
            if (!local) lists += (if (words.isEmpty()) "" else english.joinToString(" ") + " ") + (if (years.first >= 2000) "${years.first}s" else "${d}s") + " hits"
            else lists += "éxitos $extra años $es"
        } else {
            // Un adjetivo suelto («alegre») es ambiguo como búsqueda; con «música» delante, no
            val said = Regex("\\b(musica|cancion|canciones|exitos|temas|hits)\\b").containsMatchIn(p)
            lists += if (said || words.size > 2) t else "música $t"
            lists += t
            if (!local && english.toSet() != words) lists += english.joinToString(" ") + if ("song" in english.joinToString() || "hits" in english.joinToString()) "" else " music"
        }
        return Parsed(t, years, words, lists.map { it.trim() }.filter { it.isNotBlank() }.distinct().take(3))
    }

    /** Décadas que nombra un texto: «años 80», «los 90», «80s», «1985», «ochenta»… «10 km» no es una década. */
    fun decades(text: String): List<Int> {
        val p = plain(text); val out = LinkedHashSet<Int>()
        fun two(n: Int) = if (n >= 30) 1900 + n else 2000 + n
        Regex("\\b(19[3-9]\\d|20[0-3]\\d)(?:s|'s)?\\b").findAll(p).forEach { val y = it.groupValues[1].toInt(); out += y - y % 10 }
        Regex("(?:anos|decadas?(?: de)?(?: los)?|los|y)\\s+'?([0-9]0)\\b(?!\\s*(?:km|min|k\\b))").findAll(p).forEach { out += two(it.groupValues[1].toInt()) }
        Regex("(?<!\\d)'?([0-9]0)\\s?'?s\\b").findAll(p).forEach { out += two(it.groupValues[1].toInt()) }
        if (Regex("'?[3-9]0").matches(p.trim())) out += two(p.trim().trim('\'').toInt())
        WORDS_DEC.forEach { (w, y) -> if (Regex("\\b$w\\b").containsMatchIn(p)) out += y }
        return out.toList()
    }

    private val NOT_LIST = listOf("karaoke", "instrumental", "cover", "covers", "tribut", "megamix", "enganchad", "sesion", "8d", "slowed", "nightcore", "sped up", "podcast", "ringtone")
    private val SPECIAL = listOf("infantil", "ninos", "kids", "cantajuego", "disney", "navidad", "christmas", "villancico", "cristian", "worship")

    /** Cuánto fiarse de una lista por su nombre: 0, nada (otra década, karaoke, infantil sin pedirlo…); 1, encaja. */
    fun trust(name: String, p: Parsed): Double {
        val n = plain(name); val asked = plain(p.text)
        if (NOT_LIST.any { it in n && it !in asked } || SPECIAL.any { it in n && it !in asked && !(it in KIDS && ("infantil" in asked || "nino" in asked)) && !(it in XMAS && XMAS.any { x -> x in asked }) }) return 0.0
        var w = 1.0
        val d = decades(n)
        if (p.years != null) {
            if (d.isNotEmpty() && p.years.first !in d) return 0.0
            if (d.size > 1) w *= 0.6            // «70s, 80s y 90s»: en parte
            if (d.isEmpty()) w *= 0.4           // no dice de cuándo es
        }
        if (p.words.isNotEmpty()) {
            val hit = p.words.count { says(n, it) }
            w *= if (hit == 0) 0.45 else 0.7 + 0.3 * hit / p.words.size
            if (p.words.any { x -> LOCAL.any { x.startsWith(it) } && !says(n, x) }) w *= 0.35   // «pop español» no es cualquier pop
        }
        return w
    }

    private val KIDS = setOf("ninos", "kids", "disney", "cantajuego"); private val XMAS = setOf("navidad", "christmas", "villancico")
    /** ¿Nombra la lista [n] (ya sin tildes) lo que dice la palabra [x], en español o en inglés? */
    private fun says(n: String, x: String) = x.take(5) in n || EN.firstOrNull { x.startsWith(it.first) }?.second?.split(" ")?.any { it.length > 3 && it in n } == true

    // ---------- Las secciones «ambientes y géneros» de YouTube Music
    /** [whole]: la sección entera es lo que se pide («Feel Good» para «alegre»); si no, solo sus listas que lo nombren todo. */
    data class Shelf(val name: String, val whole: Boolean)
    /** Principio de la palabra → sección (se piden con sus nombres en inglés, que no cambian) y si la sección entera vale. */
    private val SHELF = listOf("alegr" to ("feel good" to true), "feliz" to ("feel good" to true), "animad" to ("energize" to true), "energi" to ("energize" to true),
        "trist" to ("sad" to true), "melancol" to ("sad" to true), "tranquil" to ("chill" to true), "relaj" to ("chill" to true), "relax" to ("chill" to true), "calma" to ("chill" to true),
        "fiesta" to ("party" to true), "bail" to ("party" to true), "correr" to ("workout" to true), "gimnasio" to ("workout" to true), "gym" to ("workout" to true), "entren" to ("workout" to true),
        "deporte" to ("workout" to true), "romantic" to ("romance" to true), "amor" to ("romance" to true), "estudi" to ("focus" to true), "concentra" to ("focus" to true), "trabaj" to ("focus" to true),
        "dormir" to ("sleep" to true), "conducir" to ("commute" to true), "coche" to ("commute" to true), "viaj" to ("commute" to true), "carretera" to ("commute" to true),
        "infantil" to ("family" to true), "nino" to ("family" to true), "navid" to ("christmas" to true), "villancico" to ("christmas" to true), "clasica" to ("classical" to true),
        "electronic" to ("electronic" to true), "techno" to ("electronic" to false), "house" to ("electronic" to false), "rap" to ("hip-hop" to true), "trap" to ("hip-hop" to false),
        "latin" to ("latin" to true), "reggaeton" to ("latin" to false), "salsa" to ("latin" to false), "bachata" to ("latin" to false), "cumbia" to ("latin" to false), "merengue" to ("latin" to false),
        "acustic" to ("acoustic" to true), "alternativ" to ("alternative" to true), "heavy" to ("metal" to true), "funk" to ("soul" to false), "disco" to ("soul" to false))

    /** Secciones que sirven para la frase, de las que hay ([names]). Con más de una idea («rock años 80») ninguna vale entera. */
    fun shelves(names: List<String>, p: Parsed): List<Shelf> {
        val one = p.words.size + (if (p.years != null) 1 else 0) == 1
        val out = LinkedHashMap<String, Boolean>()
        for (name in names) {
            val n = plain(name); val tokens = n.split(Regex("[^\\p{L}\\p{N}-]+"))
            if (p.years != null && decades(n) == listOf(p.years.first)) out[name] = one
            else if (p.years != null && n in setOf("decades", "decadas")) out[name] = false
            for (w in p.words) {
                val m = SHELF.firstOrNull { w.startsWith(it.first) }?.second
                if (w in tokens) out[name] = one
                else if (m != null && Regex("(^|[^\\p{L}])${m.first}([^\\p{L}]|$)").containsMatchIn(n)) out[name] = one && m.second
            }
        }
        return out.map { Shelf(it.key, it.value) }.sortedByDescending { it.whole }.take(3)
    }

    /** Cuánto cuenta una lista de esa sección. Las elige YouTube Music, así que valen más que una de la gente. */
    fun official(name: String, p: Parsed, shelf: Shelf): Double {
        val t = trust(name, p); val n = plain(name)
        if (t == 0.0) return 0.0
        if (shelf.whole) return OFFICIAL * maxOf(0.8, t)
        return if (p.words.all { says(n, it) } && (p.years == null || p.years.first in decades(n))) OFFICIAL * t else 0.0
    }
    const val OFFICIAL = 1.6
    /** Una lista de YouTube Music que sale al buscar (no por su sección). */
    const val FEATURED = 1.3

    private val TAIL = Regex("\\s[-–—]\\s.*(remaster|remasteri|version|mono|stereo|single|radio edit|live|directo|mix|edit|from|banda sonora).*$", RegexOption.IGNORE_CASE)
    private val FEAT = Regex("\\s+(feat\\.?|ft\\.?)\\s.*$", RegexOption.IGNORE_CASE)
    fun artistKey(a: String) = plain(a).removeSuffix(" - topic").replace("vevo", "").split(Regex("\\s*(,|&| y | feat\\.? | ft\\.? | x )\\s*")).first().replace(Regex("[^\\p{L}\\p{N}]"), "")
    /** La misma canción en dos discos o subida dos veces tiene la misma clave. */
    fun songKey(title: String, artist: String) = plain(title.replace(Regex("[(\\[][^)\\]]*[)\\]]"), "").replace(TAIL, "").replace(FEAT, ""))
        .replace(Regex("[^\\p{L}\\p{N}]"), "").ifEmpty { plain(title) } + "|" + artistKey(artist)
    fun key(s: Song) = songKey(s.title, s.artist)

    /** Junta las listas (con la confianza de cada una) en candidatas sin repetir. */
    fun merge(lists: List<Pair<Double, List<Song>>>): List<Cand> {
        class Acc(var song: Song, var votes: Double, var pos: Double)
        val all = LinkedHashMap<String, Acc>()
        for ((trust, songs) in lists) {
            if (trust <= 0) continue
            songs.distinctBy(::key).forEachIndexed { i, s ->
                val pos = 1.0 - i.toDouble() / songs.size
                val a = all[key(s)]
                if (a == null) all[key(s)] = Acc(s, trust, pos)
                else { a.votes += trust; a.pos = maxOf(a.pos, pos); if (s.studio && !a.song.studio) a.song = s }   // la grabación de estudio, si está
            }
        }
        return all.values.map { Cand(it.song, it.votes, it.pos) }
    }

    fun score(c: Cand, t: Taste): Double {
        val k = key(c.song); val a = artistKey(c.song.artist)
        var s = 2.4 * ln(1 + c.votes) + 0.8 * c.pos + if (c.song.studio) 0.4 else 0.0
        if (k in t.liked) s += 1.2
        if (a in t.likedArtists) s += 0.9
        if (a in t.badArtists) s -= 6.0
        t.near.indexOf(k).let { if (it >= 0) s += 1.4 - it * 0.02 }          // enlaza bien con la que suena
        t.lastArtists.asReversed().forEachIndexed { i, x -> if (x == a) s -= 4.0 / (i + 1) + 1 }   // variar de artista
        if (k in t.recent) s -= 1.8                                          // que cada sesión sea distinta
        return s
    }

    /** La siguiente. No siempre la mejor: se sortea entre las mejores, y las de más puntos tienen más papeletas. */
    fun pick(cands: List<Cand>, t: Taste, random: () -> Double = Math::random): Song? {
        val top = cands.filter { key(it.song) !in t.used }.map { it.song to score(it, t) }.sortedByDescending { it.second }.take(14)
        if (top.isEmpty()) return null
        val best = top[0].second; val w = top.map { exp((it.second - best) * 1.3) }
        var r = random() * w.sum()
        top.forEachIndexed { i, (s, _) -> r -= w[i]; if (r <= 0) return s }
        return top.last().first
    }
}
