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

    private suspend fun load(p: VibePlan.Parsed): List<VibePlan.Cand> = coroutineScope {
        if (p.lists.isEmpty()) return@coroutineScope emptyList()
        val found = p.lists.flatMap { q -> listOf(true, false).map { f -> async { safe { Innertube.musicLists(q, f) }.take(6) } } }.each()
        // Las que mejor encajan por su nombre, y a igualdad, las primeras de cada búsqueda. Con 7 hay de sobra para comparar
        val best = found.flatMap { l -> l.mapIndexed { i, x -> Triple(x, VibePlan.trust(x.title, p), i) } }.filter { it.second > 0 }
            .groupBy { it.first.id }.values.map { g -> g.maxBy { it.second } }.sortedByDescending { it.second - it.third * 0.06 }.take(7)
        val songs = best.map { (l, _, _) -> async { safe { Innertube.musicList(l.id) } } }.each()
        val pool = VibePlan.merge(best.mapIndexed { i, b -> b.second to songs[i].filter(::ok).map(::song) })
        Diag.log("ambiente «${p.text}»: " + best.mapIndexed { i, b -> "${b.first.title.take(28)} (${songs[i].size})" }.joinToString(", ").ifEmpty { "sin listas" } + " → ${pool.size} canciones")
        if (pool.size >= 15) return@coroutineScope pool
        // Pocas listas: se completa con lo que salga de buscar canciones, con poco peso
        val more = p.lists.map { q -> async { safe { Innertube.musicSearch(q) }.filter(::ok).map(::song) } }.each()
        VibePlan.merge(best.mapIndexed { i, b -> b.second to songs[i].filter(::ok).map(::song) } + more.map { 0.35 to it })
    }
}
