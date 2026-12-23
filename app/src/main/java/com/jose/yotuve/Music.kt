package com.jose.yotuve

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Una canción de la lista. [id] = vídeo de YouTube (null hasta encontrarla, p. ej. si viene de Spotify). */
data class Track(
    val id: String?, val title: String, val artist: String, val duration: Long?,
    val thumb: String? = id?.let { "https://i.ytimg.com/vi/$it/hqdefault.jpg" },
    val auto: Boolean = false,   // añadida sola al terminar la lista (relacionada con lo que te gusta)
)

/** Valoración guardada de una canción: 1 me gusta, -1 no me gusta. */
data class Rating(val id: String, val r: Int, val title: String, val artist: String)

/** Estado que pinta la pantalla y del que también se avisa al coche y a la notificación, que no ven Compose. */
internal class Shared<T>(v: T) : kotlin.properties.ReadWriteProperty<Any?, T> {
    private var s by mutableStateOf(v)
    override fun getValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>) = s
    override fun setValue(thisRef: Any?, property: kotlin.reflect.KProperty<*>, value: T) { if (s != value) { s = value; Music.touched() } }
}

/**
 * Modo música: solo sonido, con una lista (cola) que se puede importar de Spotify o YouTube, ampliar y reordenar.
 * Usa el mismo reproductor que los vídeos (así sigue sonando con la pantalla bloqueada y con controles en la
 * notificación). Entre canciones hace fundido: la que acaba baja el volumen y la siguiente entra subiéndolo; con
 * DJ Opus se cruzan de verdad (ver [Dj]).
 */
@OptIn(UnstableApi::class)
object Music {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var queue: List<Track> by Shared(emptyList())
    var index: Int by Shared(-1)
    var active: Boolean by Shared(false)      // el reproductor está en modo música
    var shuffle: Boolean by Shared(false)
    var repeat: Int by Shared(0)              // 0 no, 1 toda la lista, 2 una canción
    var status by mutableStateOf<String?>(null)
    var loading: Boolean by Shared(false)
    /** Frase de referencia para las canciones auto (p. ej. "años 80", "alegre"). */
    var vibe by mutableStateOf("")

    val current get() = queue.getOrNull(index)
    /** Lo pone la app: al empezar la música se cierra el vídeo que hubiera. */
    var onStart: (() -> Unit)? = null
    private const val FADE_MS = 3000L

    // ---------- Guardar / cargar la lista
    private fun prefs() = App.instance.getSharedPreferences("musica", Context.MODE_PRIVATE)

    private var loaded = false

    /** Lee la lista guardada (una sola vez: después manda la que está en memoria). */
    fun load() {
        if (loaded) return
        loaded = true
        runCatching {
            val a = JSONArray(prefs().getString("cola", "[]"))
            queue = List(a.length()) { i ->
                val o = a.getJSONObject(i)
                Track(o.optString("id").ifBlank { null }, o.optString("t"), o.optString("a"),
                    o.optLong("d").takeIf { it > 0 }, auto = o.optBoolean("auto"))
            }
            index = prefs().getInt("i", if (queue.isEmpty()) -1 else 0).coerceIn(-1, queue.size - 1)
            shuffle = prefs().getBoolean("shuffle", false); repeat = prefs().getInt("repeat", 0)
            vibe = prefs().getString("ambiente", "") ?: ""
            val r = JSONArray(prefs().getString("valoraciones", "[]"))
            ratings = (0 until r.length()).map { r.getJSONObject(it) }
                .associate { it.getString("id") to Rating(it.getString("id"), it.getInt("r"), it.optString("t"), it.optString("a")) }
        }
    }

    private fun save() {
        val a = JSONArray()
        queue.forEach { a.put(JSONObject().put("id", it.id ?: "").put("t", it.title).put("a", it.artist)
            .put("d", it.duration ?: 0).put("auto", it.auto)) }
        val r = JSONArray()
        ratings.values.forEach { r.put(JSONObject().put("id", it.id).put("r", it.r).put("t", it.title).put("a", it.artist)) }
        prefs().edit().putString("valoraciones", r.toString()).apply()
        prefs().edit().putString("cola", a.toString()).putInt("i", index).putString("ambiente", vibe)
            .putBoolean("shuffle", shuffle).putInt("repeat", repeat).apply()
        Screen.musicChanged()   // la web enseña la misma lista
    }

    // ---------- Me gusta / No me gusta (registro guardado en el móvil)
    var ratings: Map<String, Rating> by Shared(emptyMap())

    fun ratingOf(t: Track?) = t?.id?.let { ratings[it]?.r } ?: 0

    /** Me gusta (o lo quita si ya estaba). */
    fun like() = rate(1)

    /** No me gusta: se salta ya y no volverá a sonar ni a añadirse sola. */
    fun dislike() { rate(-1); if (ratingOf(current) == -1 && active) next() }

    private fun rate(r: Int) {
        val t = current ?: return
        val id = t.id ?: return
        val m = ratings.toMutableMap()
        if (m[id]?.r == r) m.remove(id) else m[id] = Rating(id, r, t.title, t.artist)
        ratings = m; save()
    }

    /** Lo pone el servicio de reproducción: se le avisa de cualquier cambio (lista, canción, valoración, aleatorio…). */
    var onChanged: (() -> Unit)? = null
    private val ui = android.os.Handler(android.os.Looper.getMainLooper())
    private val tell = Runnable { onChanged?.invoke() }
    /** Varios cambios seguidos (índice, «cargando», lista) son un solo aviso. */
    fun touched() { if (onChanged != null) { ui.removeCallbacks(tell); ui.post(tell) } }

    /** Cambia la frase de ambiente; las canciones auto que aún no han sonado se rehacen con ella. */
    fun updateVibe(v: String) {
        vibe = v.trim()
        val keep = queue.withIndex().filter { (i, t) -> !(t.auto && i > index) }.map { it.value }
        if (keep.size != queue.size) { queue = keep; preloaded = null }
        save()
        if (vibe.isNotBlank()) scope.launch {
            val asked = vibe
            if (VibePool.get(asked).isEmpty() && vibe == asked) { status = "No encuentro listas de «$asked»: sigo con canciones parecidas a las tuyas"; Screen.musicChanged() }
        }
        if (Dj.on && active && vibe.isNotBlank()) djNow(hello = false) else if (active) { ensureNext(); preloadNext() }
    }

    // ---------- Editar la lista
    fun add(t: Track) { queue = queue + t; if (index < 0) index = 0; save() }
    fun addAll(list: List<Track>) { queue = queue + list; if (index < 0 && queue.isNotEmpty()) index = 0; save() }
    /** Justo detrás de la que suena. */
    private fun insertNext(t: Track) {
        queue = queue.toMutableList().also { it.add((index + 1).coerceIn(0, it.size), t) }
        if (index < 0) index = 0
        preloaded = null; save()
    }
    fun clear() { stop(); queue = emptyList(); index = -1; preloaded = null; heard.clear(); save() }
    fun remove(i: Int) {
        if (i !in queue.indices) return
        val wasCurrent = i == index
        queue = queue.toMutableList().also { it.removeAt(i) }
        preloaded = null   // las posiciones cambian: lo preparado podría ser la canción quitada
        if (i < index) index-- else if (wasCurrent) { index = index.coerceAtMost(queue.size - 1); if (active) { if (index >= 0) playAt(index) else stop() } }
        save()
        if (active && !wasCurrent) { ensureNext(); preloadNext() }
    }
    fun move(from: Int, to: Int) {
        if (from !in queue.indices || to !in queue.indices) return
        val l = queue.toMutableList(); val t = l.removeAt(from); l.add(to, t); queue = l
        index = when (index) { from -> to; in minOf(from, to)..maxOf(from, to) -> if (from < to) index - 1 else index + 1; else -> index }
        preloaded = null
        save(); if (active) { ensureNext(); preloadNext() }
    }

    // ---------- Reproducción
    private var watcher: Job? = null
    private var listened: ExoPlayer? = null   // reproductor al que ya se escucha (el servicio puede crear otro)
    private var fadingOut = false
    private var preloaded: Pair<Int, androidx.media3.exoplayer.source.MediaSource>? = null

    private fun player(): ExoPlayer = PlayerHolder.get(App.instance)

    private suspend fun resolve(i: Int): Track? {
        val t = queue.getOrNull(i) ?: return null
        if (t.id != null) return t
        val r = lookup(t) ?: return null
        if (queue.getOrNull(i) == t) { queue = queue.toMutableList().also { it[i] = r }; save() }
        return r
    }

    /** Busca en YouTube una canción de la que solo se sabe el nombre (p. ej. viene de Spotify). */
    suspend fun lookup(t: Track): Track? {
        val found = runCatching { Innertube.musicSearch("${t.artist} ${t.title}").map { it.video } }.getOrDefault(emptyList())
            .ifEmpty { runCatching { Innertube.search("${t.artist} ${t.title} audio") }.getOrDefault(emptyList()) }
        val best = found.firstOrNull { v -> t.duration == null || v.duration == null || kotlin.math.abs(v.duration - t.duration) <= 20 }
            ?: found.firstOrNull() ?: return null
        return t.copy(id = best.id, thumb = best.thumb, duration = t.duration ?: best.duration)
    }

    /** Solo el audio de la canción (menos datos y batería que el vídeo). */
    private suspend fun source(i: Int, retry: Boolean = false): androidx.media3.exoplayer.source.MediaSource? {
        val t = resolve(i) ?: return null
        fun keep(make: () -> androidx.media3.exoplayer.source.MediaSource) = make().also { makers[t.id!!] = make }
        val meta = MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist)
            .setArtworkUri(t.thumb?.let { android.net.Uri.parse(it) }).build()
        // Descargada: suena desde el móvil, sin gastar datos ni esperar (la web no puede leerla: a ella, el enlace)
        if (!retry && !Screen.on) Downloads.localAudio(t.id)?.let { uri ->
            return keep { PlayerCache.localSource(App.instance, uri, MediaItem.Builder().setUri(uri).setMediaId("music-${t.id}").setMediaMetadata(meta).build()) }
        }
        val v = Video(t.id!!, t.title, t.artist, t.duration, null, t.thumb ?: "")
        val st = (if (retry) runCatching { Repo.audioStreams(v) } else runCatching { Repo.fastStreams(v) })
            .onFailure { lastFail = it.message?.lineSequence()?.firstOrNull { l -> l.isNotBlank() }?.take(90) }
            .getOrNull() ?: return null
        val url = st.audio ?: st.video
        urls[t.id!!] = url
        return keep { PlayerCache.audioSource(App.instance, "music-${t.id}", url, st.ua,
            MediaItem.Builder().setUri(url).setMediaId("music-${t.id}").setMediaMetadata(meta)) }
    }

    /** Motivo del último fallo al obtener el audio, para mostrarlo al saltar una canción. */
    private var lastFail: String? = null
    /** Canciones que ya se han reintentado una vez con otro método (para no entrar en bucle). */
    private val retried = HashSet<String>()

    /** Cómo volver a abrir una canción ya preparada: el DJ la termina con otro reproductor mientras entra la siguiente. */
    private val makers = Lru<String, () -> androidx.media3.exoplayer.source.MediaSource>(12)

    /** Enlace de audio de cada canción preparada (para mandarlo a la pantalla web vinculada). */
    private val urls = Lru<String, String>(100)

    /** Lo que ya ha sonado desde que se puso la música: en aleatorio no se repite nada hasta que suenan todas. */
    private val heard = HashSet<String>()
    private fun heardKey(t: Track) = "${t.title}|${t.artist}"   // sin el id: puede llegar más tarde

    private fun nextIndex(from: Int = index): Int? {
        if (queue.isEmpty()) return null
        if (djVibe()) queue.getOrNull(from + 1)?.let { if (it.auto && heardKey(it) !in heard && ratingOf(it) != -1) return from + 1 }
        val ok = queue.indices.filter { ratingOf(queue[it]) != -1 }
        if (shuffle && ok.size > 1) {
            var left = ok.filter { it != from && heardKey(queue[it]) !in heard }
            if (left.isEmpty() && repeat == 1) { heard.clear(); left = ok - from }
            return preloaded?.first?.takeIf { it in left } ?: left.randomOrNull()   // la que ya está preparada, si vale
        }
        ok.firstOrNull { it > from }?.let { return it }
        return if (repeat == 1) ok.firstOrNull() else null
    }

    // ---------- Al acabarse la lista: canciones relacionadas, una tras otra, sin repetir
    private var autoBusy = false

    /**
     * Si la canción actual es la última, añade ya una relacionada (así la siguiente está precargada).
     * Se elige a partir de la canción actual y de algunas que te gustan; nunca repite ni añade las que no te gustan,
     * y da prioridad a artistas que te gustan.
     */
    private fun ensureNext() {
        if (djVibe()) {
            // Con ambiente, el DJ pone lo suyo justo detrás de la que suena; tu lista espera a que se quite
            if (autoBusy || queue.getOrNull(index + 1)?.let { it.auto && heardKey(it) !in heard } == true) return
            autoBusy = true
            scope.launch { try { val v = vibe; pickSafe()?.let { if (active && djVibe() && v == vibe) { insertNext(it); preloadNext() } } } finally { autoBusy = false } }
            return
        }
        if (repeat != 0 || nextIndex() != null || autoBusy) return
        autoBusy = true
        scope.launch {
            try { pickSafe()?.let { if (active) { add(it); preloadNext() } } } finally { autoBusy = false }
        }
    }

    /**
     * Elige la siguiente canción "como un DJ":
     * - con ambiente: de las canciones que están en listas de reproducción de ese ambiente (ver [VibePlan])
     * - parecida en estilo: sale de las recomendaciones de YouTube para la canción actual y para las que te gustan
     * - variando: penaliza el mismo artista que las últimas canciones (no tiene por qué ser del mismo autor)
     * - popular: puntúa por visualizaciones (lo que más gusta suele ser lo más visto)
     * - bien grabada: fuera directos, conciertos, karaoke, versiones aceleradas…; premia audio oficial y
     *   los canales «- Topic» de YouTube (grabaciones de estudio)
     * - nunca repite ni añade nada que no te guste
     */
    private suspend fun pickSafe(): Track? =
        try { pickVibe() ?: pickRelated() ?: sameArtist() } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (_: Exception) { runCatching { sameArtist() }.getOrNull() }

    /** Último recurso, para no quedarse en silencio: otra canción del mismo artista. */
    private suspend fun sameArtist(): Track? {
        val t = current ?: return null
        val used = queue.mapNotNull { it.id }.toSet() + ratings.values.filter { it.r == -1 }.map { it.id }
        val v = Innertube.musicSearch(t.artist.ifBlank { t.title }).map { it.video }
            .firstOrNull { it.id !in used && (it.duration == null || it.duration in 90..480) && !VibePool.BAD.containsMatchIn(it.title) } ?: return null
        return Track(v.id, cleanTitle(v.title), v.channel, v.duration, auto = true)
    }

    private suspend fun pickVibe(text: String = vibe): Track? {
        if (text.isBlank()) return null
        val pool = VibePool.get(text).ifEmpty { return null }
        val near = current?.id?.let { id -> runCatching { Innertube.musicRadio(id) }.getOrDefault(emptyList()).map { VibePlan.songKey(it.video.title, it.video.channel) } }
        val liked = ratings.values.filter { it.r == 1 }; val bad = ratings.values.filter { it.r == -1 }
        val s = VibePlan.pick(pool, VibePlan.Taste(
            liked = liked.map { VibePlan.songKey(it.title, it.artist) }.toSet(), likedArtists = liked.map { VibePlan.artistKey(it.artist) }.toSet(),
            badArtists = bad.map { VibePlan.artistKey(it.artist) }.toSet(), used = usedKeys() + bad.map { VibePlan.songKey(it.title, it.artist) },
            lastArtists = queue.take(index + 1).takeLast(6).map { VibePlan.artistKey(it.artist) }, recent = history.keys.toSet(), near = near ?: emptyList())) ?: return null
        return Track(s.id, cleanTitle(s.title), s.artist, s.duration, auto = true)
    }
    /** Lo que ya está en la lista, aunque sea otra subida o edición de la misma canción. */
    private fun usedKeys() = (queue.map { VibePlan.songKey(it.title, it.artist) } + heard.map { VibePlan.songKey(it.substringBeforeLast('|'), it.substringAfterLast('|')) }).toSet()

    /** Lo que ha sonado estos tres días: al elegir canciones solas, eso tiene menos papeletas. */
    private val history: LinkedHashMap<String, Long> by lazy {
        LinkedHashMap<String, Long>().also { m -> runCatching { val o = JSONObject(prefs().getString("sonadas", "{}") ?: "{}")
            o.keys().asSequence().map { it to o.getLong(it) }.filter { System.currentTimeMillis() - it.second < 3 * 864e5 }.sortedBy { it.second }.forEach { m[it.first] = it.second } } }
    }
    private var remembered = ""
    private fun remember(t: Track) {
        val k = VibePlan.songKey(t.title, t.artist); if (k == remembered) return
        remembered = k; history.remove(k); history[k] = System.currentTimeMillis()
        while (history.size > 200) history.remove(history.keys.first())
        prefs().edit().putString("sonadas", JSONObject(history as Map<*, *>).toString()).apply()
    }

    private suspend fun pickRelated(): Track? {
        val liked = ratings.values.filter { it.r == 1 }
        val disliked = ratings.values.filter { it.r == -1 }
        val likedArtists = liked.map { artistKey(it.artist) }.toSet()
        val badArtists = disliked.map { artistKey(it.artist) }.toSet()
        val used = queue.mapNotNull { it.id }.toSet() + disliked.map { it.id }
        val recentArtists = queue.take(index + 1).takeLast(4).map { artistKey(it.artist) }
        // Semillas: la canción actual (si es una canción de verdad) y un par de las que te gustan
        val seeds = (listOfNotNull(current?.id) + liked.shuffled().take(2).map { it.id }).distinct()
        val radio = kotlinx.coroutines.coroutineScope {
            seeds.mapIndexed { si, id -> async {
                runCatching { Innertube.musicRadio(id) }.getOrDefault(emptyList()).mapIndexed { i, s -> Triple(s, si, i) }
            } }.flatMap { it.await() }
        }
        val have = usedKeys()
        // Solo canciones: estudio (ATV) o videoclip oficial (OMV); nada subido por usuarios, podcasts ni directos
        val cands = radio.filter { (s, _, _) -> VibePool.ok(s) && s.video.id !in used && VibePlan.songKey(s.video.title, s.video.channel) !in have }.distinctBy { it.first.video.id }
        if (cands.isEmpty()) return pickRelatedYoutube(used, recentArtists, likedArtists, badArtists)
        fun score(c: Triple<Innertube.Song, Int, Int>): Double {
            val (s, si, i) = c
            val a = artistKey(s.video.channel)
            var sc = if (s.type == "ATV") 2.0 else 1.0                       // grabación de estudio primero
            if (VibePlan.songKey(s.video.title, s.video.channel) in history) sc -= 1.5   // sonó hace poco
            if (a in likedArtists) sc += 1.0
            if (a in badArtists) sc -= 6.0
            sc -= recentArtists.count { it == a } * 3.5                       // variar de artista, como un DJ
            sc -= i * 0.12 + si * 0.4                                         // la radio ya viene por parecido
            return sc + Math.random() * 1.2
        }
        val best = cands.maxBy(::score).first.video
        return Track(best.id, cleanTitle(best.title), best.channel, best.duration, auto = true)
    }

    /** Respaldo si YouTube Music no responde: recomendaciones normales de YouTube, filtradas. */
    private suspend fun pickRelatedYoutube(used: Set<String>, recent: List<String>, liked: Set<String>, bad: Set<String>): Track? {
        val id = current?.id ?: return null
        val c = runCatching { Innertube.related(id) }.getOrDefault(emptyList())
            .filter { it.id !in used && (it.duration == null || it.duration in 90..480) && !VibePool.BAD.containsMatchIn(it.title) &&
                (it.views ?: 0) >= 100_000 }
        val best = c.maxByOrNull { v ->
            val a = artistKey(v.channel)
            kotlin.math.ln((v.views ?: 1L).toDouble()) * 0.5 + (if (v.channel.endsWith("- Topic")) 2.0 else 0.0) +
                (if (a in liked) 1.0 else 0.0) - (if (a in bad) 6.0 else 0.0) - recent.count { it == a } * 3.5
        } ?: return null
        return Track(best.id, cleanTitle(best.title), best.channel.removeSuffix(" - Topic"), best.duration, auto = true)
    }

    /** Clave del artista (sin "- Topic", "VEVO", mayúsculas…) para comparar. */
    private fun artistKey(a: String) = a.lowercase().removeSuffix(" - topic").replace("vevo", "").trim()

    /** Quita del título lo que sobra: "(Official Video)", "[HD]"… */
    private fun cleanTitle(t: String) = t.replace(Regex("""\s*[\(\[][^\)\]]*(official|oficial|video|audio|lyric|letra|hd|4k)[^\)\]]*[\)\]]""",
        RegexOption.IGNORE_CASE), "").trim().ifBlank { t }


    /** Empieza a sonar la canción [i] (con fundido de entrada). */
    fun playAt(i: Int) {
        if (i !in queue.indices) return
        mixJob?.cancel(); if (active) Dj.hush()
        if (!active) heard.clear()
        heard += heardKey(queue[i])
        index = i; save()
        if (!active) onStart?.invoke()
        active = true; loading = true
        if (status?.startsWith("Error") != true && status?.startsWith("No se pudo") != true) status = null
        scope.launch {
            val p = player()
            ensureListener(p)
            if (p.isPlaying) fade(p, 0f, 400)
            // Con la web vinculada hace falta el enlace: lo preparado desde un fichero descargado no lo tiene
            val src = preloaded?.takeIf { it.first == i && (!Screen.on || queue.getOrNull(i)?.id?.let { id -> urls[id] } != null) }?.second ?: source(i)
            preloaded = null
            loading = false
            if (index != i || !active) return@launch   // se ha cambiado, parado o vaciado mientras cargaba
            if (src == null) {
                val t = queue.getOrNull(i)
                // Un reintento con otro método antes de rendirse
                val again = if (t?.id != null && retried.add(t.id)) { status = "Reintentando \"${t.title}\"…"; loading = true; source(i, retry = true).also { loading = false } } else null
                if (index != i || !active) return@launch
                if (again == null) { status = "No se pudo \"${t?.title}\"${lastFail?.let { " ($it)" } ?: ""}, paso a la siguiente"; skipFailed(); return@launch }
                status = null
                startSource(p, again, i); return@launch
            }
            startSource(p, src, i)
        }
    }

    private suspend fun startSource(p: ExoPlayer, src: androidx.media3.exoplayer.source.MediaSource, i: Int) {
        mixJob?.cancel(); Dj.done(null)
        // Pantalla web vinculada: la canción suena allí y el móvil solo hace de mando
        val tr = queue.getOrNull(i); val u = tr?.id?.let { urls[it] }
        if (Screen.on && tr != null && u != null) {
            PlayerHolder.loadedId = "music"; PlayerHolder.loadedUrl = null
            status = null; p.stop(); p.volume = 1f; fadingOut = false
            Screen.playMusic(tr, u)
            watcher?.cancel()   // aquí no suena nada: no hay final que vigilar
            ensureNext(); preloadNext()
            return
        }
        PlayerHolder.loadedId = "music"; PlayerHolder.loadedUrl = null
        status = null
        Quality.videoEnabled(false)
        p.repeatMode = if (repeat == 2) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        p.volume = 0f
        p.setMediaSource(src); p.prepare(); p.play()
        fadingOut = false
        fade(p, Dj.ceiling, 1200)
        startWatcher(); ensureNext(); preloadNext()
    }

    // ---------- DJ Opus (ver [Dj])
    private var mixJob: Job? = null
    /** Con el DJ y un ambiente puesto, las canciones las elige él. */
    private fun djVibe() = Dj.on && vibe.isNotBlank() && repeat != 2

    /** Volumen de la música mientras el DJ habla por encima. */
    fun volume(to: Float, ms: Long) { if (active && !Screen.on && mixJob?.isActive != true) scope.launch { fade(player(), to, ms) } }

    fun djBegin() {
        if (repeat == 2) changeRepeat(0)
        if (active) { if (vibe.isNotBlank()) djNow(hello = true) else { Dj.announce(null); preloaded?.let { (n, _) -> Dj.prepare(current, queue[n]) } ?: preloadNext() }; return }
        scope.launch {
            status = "DJ Opus está preparando la sesión…"; loading = true
            val i = if (vibe.isBlank() && queue.isNotEmpty()) index.coerceAtLeast(0)
                else (pickSafe() ?: pickVibe("éxitos"))?.let { insertNext(it); if (queue.size == 1) 0 else index + 1 } ?: index.takeIf { it >= 0 }
            loading = false; status = null
            if (active || !Dj.on) return@launch
            if (i == null) { status = "No he podido preparar la sesión: comprueba la conexión"; Dj.set(false); return@launch }
            playAt(i); Dj.announce(queue.getOrNull(i))
        }
    }
    fun djEnd() { mixJob?.cancel(); if (active && !Screen.on) { scope.launch { fade(player(), 1f, 600) }; startWatcher() }; preloaded = null; if (active) { ensureNext(); preloadNext() } }
    /** Ha cambiado cuánto habla: se vuelve a pensar el próximo paso. */
    fun replan() { if (Dj.on && active) { Dj.done(null); preloaded?.let { (n, _) -> queue.getOrNull(n)?.let { Dj.prepare(current, it) } } } }

    /** Pasa ya a la primera canción del ambiente, presentándola, sin esperar a que acabe la que suena. */
    private fun djNow(hello: Boolean) {
        mixJob?.cancel(); val v = vibe
        mixJob = scope.launch {
            fun still() = active && Dj.on && vibe == v
            status = "DJ Opus busca ${DjTalk.vibe(v) ?: "canciones"}…"; Screen.musicChanged()
            fun got() = queue.getOrNull(index + 1)?.let { it.auto && heardKey(it) !in heard } == true
            var w = 0; var tries = 0
            while (still() && !got() && w < 25_000) { if (!autoBusy) { if (tries++ == 3) break; ensureNext() }; delay(150); w += 150 }
            val n = nextIndex(); val from = current
            if (!still() || n == null || !got()) { status = null; if (still()) { if (hello) Dj.announce(null); preloadNext() }; return@launch }
            val to = queue[n]; val plan = if (hello) Dj.helloPlan(to) else Dj.vibePlan(to)
            w = 0; while (still() && preloaded?.first != n && w < 15_000) { if (w % 3000 == 0) preloadNext(); delay(150); w += 150 }
            status = null
            if (!still() || current !== from) return@launch
            val src = preloaded?.takeIf { it.first == n }?.second ?: run { playAt(n); return@launch }
            if (Screen.on) { webMix(n, plan.text)?.let { Screen.mix(it.put("now", true)) }; return@launch }
            val p = player(); if (!p.isPlaying) { playAt(n); return@launch }
            cross(p, n, src, plan, p.currentPosition + Dj.over(plan) + 1500)
        }
    }

    /** Cruza la que suena con la número [n] cuando llegue a la posición [at], y vuelve a vigilar el final. */
    private suspend fun cross(p: ExoPlayer, n: Int, src: androidx.media3.exoplayer.source.MediaSource, plan: Dj.Plan?, at: Long) {
        val to = queue.getOrNull(n) ?: return; val from = index; var swapped = false
        watcher?.cancel(); fadeJob?.cancel()
        val out = current?.id?.let { makers[it] }?.invoke()
        val end = p.duration
        val done = try {
            Dj.mix(p, out, plan, if (end > 0) minOf(at, end - 1500) else at,
                valid = { active && Dj.on && !Screen.on && if (swapped) current == to else index == from && queue.getOrNull(n) === to && preloaded?.second === src }) {
                swapped = true; fadeJob?.cancel()
                heard += heardKey(to); index = n; preloaded = null; status = null; save(); Dj.done(plan)
                PlayerHolder.loadedId = "music"; PlayerHolder.loadedUrl = null
                p.repeatMode = Player.REPEAT_MODE_OFF; p.volume = 0f
                p.setMediaSource(src); p.prepare(); p.play(); fadingOut = false
                ensureNext(); preloadNext()
            }; true
        } catch (_: kotlinx.coroutines.CancellationException) { kotlin.coroutines.coroutineContext.ensureActive(); false }
        if (active && !Screen.on) { if (!done && !swapped) { fade(p, 1f, 500) } else if (p.volume < 1f) fade(p, 1f, 800); startWatcher() }
    }

    /** Lo que necesita la web para hacer ella la mezcla con la canción [n]. */
    private fun webMix(n: Int, say: String?): JSONObject? {
        val t = queue.getOrNull(n) ?: return null; val u = t.id?.let { urls[it] } ?: return null
        return JSONObject().put("id", t.id).put("title", t.title).put("ch", t.artist).put("thumb", t.thumb ?: "").put("a", u).put("n", n).put("say", say ?: "")
    }
    /** La web pregunta, poco antes del final, qué viene. Vacío si aún no está preparado: entonces, el cambio normal. */
    fun webNext(id: String): JSONObject {
        val n = preloaded?.first
        if (!Dj.on || !active || !Screen.on || repeat == 2 || current?.id != id || n == null) return JSONObject()
        return webMix(n, queue.getOrNull(n)?.let { Dj.planFor(it)?.text }) ?: JSONObject()
    }
    /** La web ya ha pasado a esa canción. */
    fun webWent(id: String, n: Int) {
        if (!active || !Screen.on || current?.id == id) return
        val i = if (queue.getOrNull(n)?.id == id) n else queue.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: return
        val plan = Dj.planFor(queue[i]); played()
        heard += heardKey(queue[i]); index = i; preloaded = null; status = null; save(); Screen.went(queue[i]); Dj.done(plan)
        ensureNext(); preloadNext()
    }

    /** Prepara la siguiente canción mientras suena la actual: el cambio es inmediato. */
    private fun preloadNext() {
        val n = nextIndex() ?: return
        if (preloaded?.first == n) return
        val t = queue[n]
        scope.launch { source(n)?.let {
            val now = queue.getOrNull(n)   // la lista ha podido cambiar mientras tanto
            if (now != null && now.title == t.title && now.artist == t.artist && (shuffle || nextIndex() == n)) { preloaded = n to it; Dj.prepare(current, now) }
        } }
    }

    fun toggle() {
        if (!active) { if (index < 0 && queue.isNotEmpty()) index = 0; playAt(index); return }
        if (Screen.on) { Screen.cmd("toggle"); return }
        val p = player()
        if (p.isPlaying) scope.launch { fade(p, 0f, 300); p.pause() } else { p.play(); scope.launch { fade(p, 1f, 400) } }
    }

    /** Desde fuera de la app (coche, volante, notificación, auriculares): dice qué quiere, no «lo contrario». */
    fun setPlaying(on: Boolean) {
        if (!active) { if (on) toggle(); return }
        if (Screen.on) { if (Screen.paused == on) Screen.cmd(if (on) "play" else "pause"); return }
        if (loading) return   // está a punto de empezar sola
        val p = player()
        if (on && !p.playWhenReady) { p.play(); scope.launch { fade(p, 1f, 400) } }
        else if (!on && p.playWhenReady) scope.launch { fade(p, 0f, 300); p.pause() }
    }

    /** La lista entera en aleatorio, empezando por cualquiera. */
    fun shuffleAll() {
        if (queue.isEmpty()) return
        if (!shuffle) toggleShuffle()
        playAt(queue.indices.filter { ratingOf(queue[it]) != -1 }.randomOrNull() ?: queue.indices.random())
    }

    fun next() {
        nextIndex()?.let { playAt(it); return }
        // Fin de la lista: buscar una relacionada y seguir
        if (repeat != 0) { stop(); return }
        scope.launch {
            loading = true; status = "Buscando una canción parecida…"; Screen.musicChanged()
            // Si ya se estaba buscando, se espera a esa en vez de añadir dos
            var waited = 0; while (autoBusy && waited < 15_000) { delay(200); waited += 200 }
            val ready = nextIndex()
            val t = if (ready != null) null else (pickSafe() ?: run { delay(2000); pickSafe() })
            loading = false; status = null
            if (!active) return@launch
            if (ready != null) playAt(ready)
            else if (t != null) { add(t); playAt(queue.lastIndex) }
            else { stop(); status = "No he encontrado más canciones parecidas"; Screen.musicChanged() }
        }
    }

    /** La web no pudo con el enlace de la canción actual: se pide otro, una sola vez. false si ya se intentó. */
    fun retryCurrent(): Boolean {
        val i = index; val t = current ?: return false
        if (t.id == null || !retried.add(t.id)) return false
        urls.remove(t.id)
        scope.launch {
            val src = source(i, retry = true)
            if (index != i || !active) return@launch
            if (src != null) startSource(player(), src, i) else { status = "No se pudo \"${t.title}\", paso a la siguiente"; skipFailed() }
        }
        return true
    }

    /** Al cambiar de red, los enlaces preparados ya no valen. */
    fun forgetLinks() { scope.launch { urls.clear(); preloaded = null; if (active) preloadNext() } }

    private var failsInRow = 0
    /** Una canción ha sonado bien: se olvidan los fallos anteriores. */
    fun played() { failsInRow = 0; current?.let { remember(it); it.id?.let { id -> retried.remove(id) } } }

    /** La canción actual falló: a la siguiente. Tras 4 fallos seguidos (sin conexión, YouTube caído…) se para. */
    fun skipFailed() {
        if (++failsInRow < 4) { next(); return }
        failsInRow = 0; stop()
        status = "Varias canciones seguidas han fallado: comprueba la conexión e inténtalo de nuevo"
    }

    fun prev() {
        val p = player()
        if (active && p.currentPosition > 4000) { p.seekTo(0); return }
        val i = if (index > 0) index - 1 else if (repeat == 1) queue.size - 1 else 0
        playAt(i)
    }

    fun seek(ms: Long) { if (active) { if (Screen.on) Screen.cmd("seekto", ms / 1000.0) else player().seekTo(ms) } }

    fun toggleShuffle() { shuffle = !shuffle; preloaded = null; heard.clear(); current?.let { heard += heardKey(it) }; save(); if (active) { ensureNext(); preloadNext() } }

    fun cycleRepeat() = changeRepeat((repeat + 1) % 3)

    /** 0: no repetir (al acabar se añaden canciones parecidas), 1: la lista, 2: la canción. */
    fun changeRepeat(r: Int) {
        repeat = r.coerceIn(0, 2); save()
        if (active) player().repeatMode = if (repeat == 2) Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF
        preloaded = null; if (active) { ensureNext(); preloadNext() }
    }

    /** Sale del modo música (por ejemplo, al abrir un vídeo). */
    fun stop() {
        if (!active) return
        active = false; watcher?.cancel(); mixJob?.cancel(); Dj.hush()
        if (Screen.on) Screen.cmd("stop")
        val p = player(); p.stop(); p.clearMediaItems(); p.volume = 1f
        p.repeatMode = Player.REPEAT_MODE_OFF
        Quality.videoEnabled(true)
        if (PlayerHolder.loadedId == "music") PlayerHolder.loadedId = null
    }

    private fun ensureListener(p: ExoPlayer) {
        if (listened === p) return
        listened = p
        p.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(state: Int) {
                if (active && state == Player.STATE_ENDED) next()
            }
            override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
                if (!active) return
                val t = current
                val why = (error.cause?.message ?: error.errorCodeName).lineSequence().first().take(80)
                // Primero un reintento con enlace nuevo (el guardado puede haber caducado o ser rechazado)
                if (t?.id != null && retried.add(t.id)) {
                    val i = index; status = "Reintentando \"${t.title}\"…"
                    scope.launch {
                        val src = source(i, retry = true)
                        if (index != i || !active) return@launch
                        if (src == null) { status = "Error con \"${t.title}\" ($why), paso a la siguiente"; skipFailed() }
                        else { status = null; startSource(player(), src, i) }
                    }
                } else { status = "Error con \"${t?.title}\" ($why), paso a la siguiente"; skipFailed() }
            }
        })
    }

    /** Vigila el final de cada canción para bajar el volumen los últimos segundos (fundido de salida). */
    private fun startWatcher() {
        watcher?.cancel()
        watcher = scope.launch {
            while (active) {
                val p = player()
                val dur = p.duration; val pos = p.currentPosition
                if (pos > 15_000) { played(); current?.id?.let { retried.remove(it) } }   // suena bien: si vuelve a fallar otro día, se reintenta
                // El DJ necesita unos segundos de margen: preparar el relevo y, si toca, hablar sobre el final
                val next = preloaded
                if (Dj.on && repeat != 2 && dur > 40_000 && p.isPlaying && next != null && !loading) {
                    val plan = queue.getOrNull(next.first)?.let { Dj.planFor(it) }
                    val at = dur - Dj.tailMs(plan) - 400
                    if (pos >= at - Dj.over(plan) - 6_000) {
                        mixJob?.cancel(); mixJob = scope.launch { cross(p, next.first, next.second, plan, at) }
                        return@launch
                    }
                } else if (repeat != 2 && dur > 0 && p.isPlaying && !fadingOut && dur - pos in 1..FADE_MS) {
                    fadingOut = true; fade(p, 0f, dur - pos)
                }
                delay(250)
            }
        }
    }

    private var fadeJob: Job? = null
    private suspend fun fade(p: ExoPlayer, to: Float, ms: Long) {
        fadeJob?.cancel()
        val job = scope.launch {
            val from = p.volume; val steps = (ms / 40).coerceAtLeast(1)
            for (s in 1..steps) { p.volume = from + (to - from) * s / steps; delay(40) }
            p.volume = to
        }
        fadeJob = job
        if (to == 0f && ms <= 600) job.join()
    }

    // ---------- Importar listas
    /**
     * Importa un enlace: lista/álbum/canción de Spotify (solo se leen los nombres; el sonido sale de YouTube)
     * o lista/vídeo de YouTube. Devuelve cuántas canciones se añadieron.
     */
    suspend fun importLink(link: String): Int {
        val l = link.trim()
        val tracks = when {
            "spotify.com" in l || l.startsWith("spotify:") -> spotify(l)
            "list=" in l -> Repo.playlist(l).map { Track(it.id, it.title, it.channel, it.duration) }
            else -> Repo.idFromLink(l)?.let { id ->
                val (title, author) = oembed(id)
                listOf(Track(id, title, author, null))
            } ?: emptyList()
        }
        if (tracks.isNotEmpty()) addAll(tracks)
        return tracks.size
    }

    /** Título y autor de un vídeo de YouTube (petición ligera). */
    private suspend fun oembed(id: String): Pair<String, String> = withContext(Dispatchers.IO) {
        runCatching {
            val c = URL("https://www.youtube.com/oembed?format=json&url=https://www.youtube.com/watch?v=$id").openConnection() as HttpURLConnection
            val j = JSONObject(c.inputStream.bufferedReader().use { it.readText() })
            j.optString("title", "Canción") to j.optString("author_name")
        }.getOrDefault("Canción" to "")
    }

    /** Lee los nombres de las canciones de un enlace de Spotify (página pública de inserción, sin cuenta). */
    private suspend fun spotify(link: String): List<Track> = withContext(Dispatchers.IO) {
        val m = Regex("""(playlist|album|track)[/:]([A-Za-z0-9]+)""").find(link) ?: return@withContext emptyList()
        val (type, id) = m.destructured
        val c = (URL("https://open.spotify.com/embed/$type/$id").openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 Chrome/130 Mobile Safari/537.36")
            setRequestProperty("Accept-Language", "es-ES,es;q=0.9")
            connectTimeout = 8000; readTimeout = 10000
        }
        val html = c.inputStream.bufferedReader().use { it.readText() }
        val json = Regex("""<script id="__NEXT_DATA__" type="application/json">(.*?)</script>""", RegexOption.DOT_MATCHES_ALL)
            .find(html)?.groupValues?.get(1) ?: return@withContext emptyList()
        val out = ArrayList<Track>()
        fun walk(o: Any?) {
            when (o) {
                is JSONObject -> {
                    o.optJSONArray("trackList")?.let { a ->
                        for (i in 0 until a.length()) a.optJSONObject(i)?.let { t ->
                            val title = t.optString("title")
                            if (title.isNotBlank()) out += Track(null, title, t.optString("subtitle"),
                                t.optLong("duration").takeIf { it > 0 }?.let { it / 1000 })
                        }
                    }
                    o.keys().forEach { walk(o.opt(it)) }
                }
                is JSONArray -> for (i in 0 until o.length()) walk(o.opt(i))
            }
        }
        walk(JSONObject(json))
        // Una sola canción: la página de "track" trae su nombre en otro sitio
        if (out.isEmpty() && type == "track") Regex(""""name":"([^"]+)"""").find(json)?.groupValues?.get(1)?.let {
            out += Track(null, it, Regex(""""artists":\[\{[^}]*"name":"([^"]+)"""").find(json)?.groupValues?.get(1) ?: "", null)
        }
        out.distinctBy { it.title + it.artist }
    }
}
