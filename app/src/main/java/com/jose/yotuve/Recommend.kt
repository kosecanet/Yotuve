package com.jose.yotuve

import java.text.Normalizer
import kotlin.math.exp
import kotlin.math.ln

/**
 * Elige los recomendados del inicio. Sin red ni Android: recibe lo que has visto y buscado y los candidatos, y los
 * ordena (así se puede probar, ver app/src/test).
 *
 * Reglas: lo reciente pesa más que lo antiguo; los minutos cuentan, pero con tope (dejar un vídeo largo puesto no
 * manda sobre todo lo demás); y solo se propone lo que tiene que ver contigo: canal que ves o temas de verdad en
 * común. Una palabra corriente suelta («años», «cuenta»…) no es un tema en común.
 */
object Recommend {
    class Seen(val video: Video, val seconds: Int, val daysAgo: Double?)
    /** Una lista de candidatos y de dónde sale: [why] se enseña en la web al pasar el ratón. */
    class Source(val why: String, val seed: String, val items: List<Video>)
    class Pick(val video: Video, val why: String, val score: Double)
    class Profile(val channels: Map<String, Double>, val words: Map<String, Double>, val strong: Set<String>, val seeds: List<Video>)

    private val STOP = ("para como este esta esto estos estas pero sobre desde hasta entre todo todos toda todas video videos oficial " +
        "official parte capitulo episodio nuevo nueva nuevos nuevas mejor mejores peor peores cuando donde porque quien quienes cual " +
        "aqui alli ahora hoy ayer siempre nunca jamas tiene tienen tener tengo hace hacen hacer hago hizo hecho cosa cosas full completo completa " +
        "live directo shorts short sin con los las una uno unos unas del que por mas muy ver veo visto mira mirad año anos ano dia dias semana " +
        "semanas mes meses hora horas minutos vez veces cada otro otra otros otras mismo misma algo alguien nada nadie gente mundo vida casa " +
        "cuenta cuentan contar cuento dice dicen decir digo dijo habla hablan hablar pide piden pidieron repetir puede pueden poder puedo quiere quiero " +
        "sabe saber saben sabia sabias creo creia sido estar estan estaba eres somos seria sera fueron vamos viene vivir viviendo vive primero primera " +
        "ultimo ultima ultimos ultimas segundo tres cuatro cinco seis siete ocho nueve diez cien gran grande grandes solo sola tambien antes " +
        "despues mientras menos mucho mucha muchos muchas poco tanto tan asi bien malo mala bueno buena increible brutal espectacular " +
        "locura real verdad noticias noticia podcast entrevista programa temporada conexion especial resumen reaccion prueba pruebas review analisis tutorial " +
        "with from that this the and your what when have will they about more best first how why you are not all new top").split(' ').toSet()

    private val SHORT_STOP = ("no me lo la el de en un es se si ya yo tu su al le ni mi te os va da fue son hay era ser oh ok tv hd uk eu usa vs ft con sin " +
        "por que los las una del muy mas ver eso esa ese hoy dia fin tan asi dos uno").split(' ').toSet()

    private val NOISE = Regex("""#\S+|\[.*?]|\(.*?\)""")
    private val SPLIT = Regex("""[^\p{L}\p{N}]+""")
    private val MARKS = Regex("""\p{Mn}+""")

    private fun plain(s: String) = Normalizer.normalize(s.lowercase(), Normalizer.Form.NFD).replace(MARKS, "")

    /** Palabras con contenido de un título: sin las corrientes, sin acentos y contando siglas (IA, GPT, UCI…). */
    fun words(title: String): Set<String> {
        val raw = title.replace(NOISE, " ").split(SPLIT).filter { it.isNotEmpty() }
        val shouting = title.count { it.isUpperCase() } > title.count { it.isLowerCase() }   // TODO EN MAYÚSCULAS: ahí no se distinguen siglas
        return raw.mapNotNull { w ->
            val p = plain(w)
            when {
                p.all(Char::isDigit) -> null
                p.length > 3 -> p.takeIf { it !in STOP }
                p.length >= 2 && !shouting && w.all { it.isUpperCase() || it.isDigit() } -> p.takeIf { it !in SHORT_STOP && it !in STOP }
                else -> null
            }
        }.toSet()
    }

    fun channelKey(c: String) = plain(c).removeSuffix(" - topic").trim()

    /** [seen]: del más reciente al más antiguo, solo lo visto de verdad. [searches]: búsquedas recientes. */
    fun profile(seen: List<Seen>, searches: List<String>): Profile {
        fun weight(i: Int, s: Seen) = ln(1 + minOf(s.seconds, 1800) / 30.0) * (s.daysAgo?.let { exp(-it / 10) } ?: exp(-i / 12.0))
        val w = seen.mapIndexed { i, s -> s to weight(i, s) }
        val channels = HashMap<String, Double>(); val words = HashMap<String, Double>(); val count = HashMap<String, Int>()
        for ((s, x) in w) {
            channelKey(s.video.channel).takeIf { it.isNotBlank() }?.let { channels[it] = (channels[it] ?: 0.0) + x }
            for (t in words(s.video.title)) { words[t] = (words[t] ?: 0.0) + x; count[t] = (count[t] ?: 0) + 1 }
        }
        val top = w.maxOfOrNull { it.second } ?: 1.0
        // Lo que buscas tú cuenta como un tema claro, aunque aún no hayas visto nada
        for (q in searches) for (t in words(q)) { words[t] = (words[t] ?: 0.0) + top; count[t] = (count[t] ?: 0) + 2 }
        val per = HashMap<String, Int>()
        val seeds = w.sortedByDescending { it.second }.map { it.first.video }.filter { v ->
            val c = channelKey(v.channel).ifBlank { v.id }; val n = per[c] ?: 0; per[c] = n + 1; n < 2 }.take(6)
        return Profile(channels, words, count.filter { it.value >= 2 }.keys, seeds)
    }

    /** ¿Tiene que ver contigo? Canal que ves, un tema que se repite en lo tuyo, o dos palabras en común. */
    fun matches(p: Profile, v: Video): Boolean {
        if (channelKey(v.channel) in p.channels) return true
        val hit = words(v.title).filter { it in p.words }
        return hit.size >= 2 || hit.any { it in p.strong }
    }

    fun rank(p: Profile, sources: List<Source>, seenIds: Set<String>, nowSec: Long, n: Int = 10): List<Pick> {
        val maxC = p.channels.values.maxOrNull() ?: 1.0; val maxW = p.words.values.maxOrNull() ?: 1.0
        class C(val v: Video, val why: String, val seed: Set<String>, val pos: Int) { var votes = 0 }
        val cands = LinkedHashMap<String, C>()
        for (s in sources) {
            val sw = words(s.seed)
            s.items.distinctBy { it.id }.forEachIndexed { i, v ->
                if (v.id in seenIds || (v.duration ?: 999) <= 60) return@forEachIndexed
                cands.getOrPut(v.id) { C(v, s.why, sw, i) }.votes++
            }
        }
        fun score(c: C): Double {
            val v = c.v; val ws = words(v.title)
            val ch = (p.channels[channelKey(v.channel)] ?: 0.0) / maxC
            val topic = minOf(1.0, ws.sumOf { p.words[it] ?: 0.0 } / (maxW * 1.5))
            val days = v.timestamp?.let { ((nowSec - it) / 86400.0).coerceAtLeast(0.0) }
            val fresh = when { days == null -> 0.0; days <= 7 -> 0.6; days <= 30 -> 0.3; days > 365 -> -0.8; else -> 0.0 }
            val pop = ln((v.views ?: 20_000L).toDouble() + 1) / ln(1e7) * 0.4
            return 2.5 * ch + 3.0 * topic + 0.4 * minOf(3, ws.count { it in c.seed }) + 0.7 * (c.votes - 1) - 0.05 * c.pos + fresh + pop
        }
        val scored = cands.values.map { Pick(it.v, it.why, score(it)) }.sortedByDescending { it.score }
        // Poco visto: fuera, salvo que sea de un canal que sigues
        val (rel, other) = scored.filter { (it.video.views ?: 20_000L) >= 5_000 || channelKey(it.video.channel) in p.channels }
            .partition { matches(p, it.video) }
        val out = ArrayList<Pick>(); val perCh = HashMap<String, Int>(); val perSeed = HashMap<String, Int>()
        fun take(list: List<Pick>, max: Int, seedCap: Int) {
            for (x in list) {
                if (out.size >= max) return
                if (out.any { it.video.id == x.video.id }) continue
                val c = channelKey(x.video.channel).ifBlank { x.video.id }
                if ((perCh[c] ?: 0) >= 2 || (perSeed[x.why] ?: 0) >= seedCap) continue
                out += x; perCh[c] = (perCh[c] ?: 0) + 1; perSeed[x.why] = (perSeed[x.why] ?: 0) + 1
            }
        }
        take(rel, n, 3); take(rel, n, 99)
        // Solo si casi no hay nada tuyo que enseñar se rellena con otras cosas, y al final
        if (out.size < 4) take(other, 4, 99)
        // Dos del mismo canal, no seguidos
        val res = ArrayList<Pick>(); val pool = out.toMutableList()
        while (pool.isNotEmpty()) {
            val last = res.lastOrNull()?.video?.channel
            res += pool.removeAt(pool.indexOfFirst { it.video.channel != last || it.video.channel.isBlank() }.coerceAtLeast(0))
        }
        return res
    }
}
