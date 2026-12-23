package com.jose.yotuve

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Las canciones de cada «ambiente», sacadas de listas de YouTube Music. El criterio está en [VibePlan]. */
object VibePool {
    /** Versiones que no queremos: directos, conciertos, karaoke, versiones aceleradas… */
    val BAD = Regex("""\b(live|en vivo|en directo|directo|concierto|concert|tour|festival|session|sesi[oó]n|""" +
        """karaoke|cover|reacci[oó]n|reaction|tutorial|8d|slowed|reverb|sped ?up|nightcore|instrumental|""" +
        """full album|álbum completo|album completo|mix \d{4}|1 hora|1 hour|loop)\b""", RegexOption.IGNORE_CASE)

    private class Saved(val at: Long, val cands: List<VibePlan.Cand>)
    private val cache = Lru<String, Saved>(12)

    fun ok(s: Innertube.Song) = s.type in setOf("ATV", "OMV") && (s.video.duration == null || s.video.duration in 90..480) && !BAD.containsMatchIn(s.video.title)
    fun song(s: Innertube.Song) = VibePlan.Song(s.video.id, s.video.title, s.video.channel.removeSuffix(" - Topic"), s.video.duration, s.type == "ATV")

    /** Todas las candidatas de un ambiente (se guardan 6 horas). Vacío si YouTube no responde. */
    suspend fun get(text: String): List<VibePlan.Cand> = one.withLock {   // si se pide dos veces a la vez, la segunda aprovecha la primera
        val k = VibePlan.plain(text.trim())
        synchronized(cache) { cache[k] }?.let { if (System.currentTimeMillis() - it.at < 6 * 3600_000L) return@withLock it.cands }
        val c = load(VibePlan.parse(text))
        if (c.size >= 10) synchronized(cache) { cache[k] = Saved(System.currentTimeMillis(), c) }
        c
    }
    private val one = Mutex()

    private suspend fun <T> List<Deferred<List<T>>>.each() = awaitAll()
    private suspend fun <T> safe(f: suspend () -> List<T>): List<T> = try { f() } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }

    private var shelves: Pair<Long, List<Innertube.Shelf>>? = null
    /** Las listas de las secciones de YouTube Music que encajan con la frase, con su peso. */
    private suspend fun official(p: VibePlan.Parsed): List<Pair<Innertube.MusicList, Double>> = coroutineScope {
        val all = shelves?.takeIf { System.currentTimeMillis() - it.first < 24 * 3600_000L }?.second
            ?: safe { Innertube.musicShelves() }.also { if (it.isNotEmpty()) shelves = System.currentTimeMillis() to it }
        val use = VibePlan.shelves(all.map { it.title }, p)
        use.map { s -> async { safe { Innertube.shelfLists(all.first { it.title == s.name }) }.map { it to VibePlan.official(it.title, p, s) } } }.each()
            .flatten().filter { it.second > 0 }.distinctBy { it.first.id }.sortedByDescending { it.second }.take(5)   // a igualdad, en el orden de YouTube Music
    }

    private suspend fun load(p: VibePlan.Parsed): List<VibePlan.Cand> = coroutineScope {
        if (p.lists.isEmpty()) return@coroutineScope emptyList()
        val own = official(p)
        // Con buenas listas de su sección, de buscar solo se añaden las de YouTube Music; si no hay, también las de la gente
        val found = (if (own.size >= 4) listOf(p.lists.first() to true) else p.lists.flatMap { listOf(it to true, it to false) })
            .map { (q, f) -> async { safe { Innertube.musicLists(q, f) }.take(6).mapIndexed { i, l -> Triple(l, VibePlan.trust(l.title, p) * if (f) VibePlan.FEATURED else 1.0, i) } } }.each().flatten()
            .filter { it.second > 0 && own.none { o -> o.first.id == it.first.id } }
            .groupBy { it.first.id }.values.map { g -> g.maxBy { it.second } }.sortedByDescending { it.second - it.third * 0.06 }.map { it.first to it.second }
        val best = own + found.take(if (own.size >= 4) 3 else 8 - own.size)
        val songs = best.map { (l, _) -> async { safe { Innertube.musicList(l.id) } } }.each()
        val lists = best.mapIndexed { i, b -> b.second to songs[i].filter(::ok).map(::song) }
        val pool = VibePlan.merge(lists)
        Diag.log("ambiente «${p.text}»: " + best.mapIndexed { i, b -> (if (i < own.size) "★" else "") + "${b.first.title.take(28)} (${songs[i].size})" }.joinToString(", ").ifEmpty { "sin listas" } + " → ${pool.size} canciones")
        if (pool.size >= 15) return@coroutineScope pool
        // Pocas listas: se completa con lo que salga de buscar canciones, con poco peso
        val more = p.lists.map { q -> async { safe { Innertube.musicSearch(q) }.filter(::ok).map(::song) } }.each()
        VibePlan.merge(lists + more.map { 0.35 to it })
    }
}
