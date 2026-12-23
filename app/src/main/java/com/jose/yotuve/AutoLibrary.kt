package com.jose.yotuve

import android.net.Uri
import android.os.Bundle
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaConstants
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.SettableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Lo que Android Auto (y Google Assistant) ven de la app: cuatro pestañas (tu lista, para ti, me gusta y ambientes),
 * con carátulas, y búsqueda de canciones por voz o por texto. El audio sale de la propia app; el coche solo explora
 * y manda. El aspecto lo pone Android Auto, y el vídeo en la pantalla del coche no está disponible para apps propias.
 */
@OptIn(UnstableApi::class)
object AutoLibrary {
    private const val ROOT = "root"
    private const val LIST = "music"
    private const val FORYOU = "parati"
    private const val LIKES = "megusta"
    private const val MOODS = "ambientes"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val moods = listOf("Años 80", "Años 90", "Años 2000", "Alegre", "Tranquilo", "Fiesta", "Romántico", "Rock", "Pop", "Español", "Electrónica", "Infantil")

    /** Canciones enseñadas en el coche: así se pueden reproducir al elegirlas (id de vídeo → canción). */
    private val found = LinkedHashMap<String, Track>()
    private val searches = Lru<String, List<Track>>(30)
    private val moodSongs = Lru<String, List<Track>>(12)
    private var forYou: Triple<Long, String, List<Pair<String, List<Track>>>>? = null
    /** Se está buscando lo pedido por voz: el «reproducir» que llega con la petición no debe poner otra cosa. */
    @Volatile var choosing = false; private set

    /** Al conectar el coche con la app cerrada, la lista de música aún no se ha cargado. */
    private fun ensureLoaded() = Music.load()

    // ---------- Cómo se ve cada cosa
    private fun icon(res: Int): Uri = App.instance.resources.let { r ->
        Uri.parse("android.resource://${r.getResourcePackageName(res)}/${r.getResourceTypeName(res)}/${r.getResourceEntryName(res)}") }

    private fun folder(id: String, title: String, icon: Int? = null, browse: Int? = null, play: Int? = null) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsPlayable(false).setIsBrowsable(true)
            .setMediaType(MediaMetadata.MEDIA_TYPE_FOLDER_MIXED).setArtworkUri(icon?.let { icon(it) })
            .setExtras(Bundle().apply {
                browse?.let { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, it) }
                play?.let { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, it) }
            }).build()).build()

    /** Una canción. La carátula va como dirección local: el coche no abre las de internet. */
    fun song(id: String, t: Track, group: String? = null) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(t.title).setArtist(t.artist).setSubtitle(t.artist)
            .setArtworkUri(t.id?.let { ArtProvider.uri(it) }).setIsPlayable(true).setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC).setExtras(Bundle().apply {
                group?.let { putString(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_GROUP_TITLE, it) }
                if (Downloads.hasAudio(t.id)) putLong("android.media.extra.DOWNLOAD_STATUS", 2L)   // sale con la marca de descargada
            }).build()).build()

    private fun action(id: String, title: String, icon: Int) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(MediaMetadata.Builder().setTitle(title).setIsPlayable(true).setIsBrowsable(false)
            .setMediaType(MediaMetadata.MEDIA_TYPE_PLAYLIST).setArtworkUri(icon(icon))
            .setExtras(Bundle().apply { putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_SINGLE_ITEM, MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM) }).build()).build()

    private val GRID = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_GRID_ITEM
    private val ROWS = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_LIST_ITEM
    private fun tab(id: String): MediaItem? = when (id) {
        ROOT -> folder(ROOT, "yotuve", null, GRID, ROWS)
        LIST -> folder(LIST, "Tu lista", R.drawable.ic_car_list, play = ROWS)
        FORYOU -> folder(FORYOU, "Para ti", R.drawable.ic_car_star, play = GRID)
        LIKES -> folder(LIKES, "Me gusta", R.drawable.ic_car_heart, play = ROWS)
        MOODS -> folder(MOODS, "Ambientes", R.drawable.ic_car_mood, browse = MediaConstants.EXTRAS_VALUE_CONTENT_STYLE_CATEGORY_GRID_ITEM, play = ROWS)
        else -> if (id.startsWith("m:")) folder(id, id.substring(2), R.drawable.ic_car_mood, play = ROWS) else null
    }

    // ---------- Contenido
    private fun toTrack(v: Video) = Track(v.id, v.title, v.channel.removeSuffix(" - Topic"), v.duration, v.thumb.ifBlank { null })
    private fun remember(l: List<Track>): List<Track> {
        l.forEach { t -> t.id?.let { found.remove(it); found[it] = t } }
        while (found.size > 600) found.remove(found.keys.first())
        return l
    }
    private fun disliked() = Music.ratings.values.filter { it.r == -1 }.map { it.id }.toSet()
    private fun liked() = Music.ratings.values.filter { it.r == 1 }.reversed().map { Track(it.id, it.title, it.artist, null) }

    /** Busca canciones en YouTube Music y las deja listas para reproducir. */
    private suspend fun search(q: String): List<Track> = searches[q] ?: remember(
        runCatching { Innertube.musicSearch(q) }.getOrDefault(emptyList()).map { toTrack(it.video) }.take(20)).also { if (it.isNotEmpty()) searches[q] = it }

    /** Parecidas a lo que suena y a algunas de las que te gustan, en grupos. Vale media hora. */
    private suspend fun forYou(): List<Pair<String, List<Track>>> {
        val seeds = (listOfNotNull(Music.current?.takeIf { it.id != null }) + liked().shuffled().take(3)).distinctBy { it.id }.take(3)
        val key = Music.current?.id ?: ""
        forYou?.let { (at, k, l) -> if (k == key && System.currentTimeMillis() - at < 30 * 60_000) return l }
        val no = disliked() + Music.queue.mapNotNull { it.id }
        val seen = HashSet<String>()
        val r = coroutineScope { seeds.map { s -> async { s to runCatching { Innertube.musicRadio(s.id!!) }.getOrDefault(emptyList()) } }.map { it.await() } }
            .map { (s, l) -> "Parecidas a ${s.title}" to l.filter { it.type in setOf("ATV", "OMV") }.map { toTrack(it.video) }.filter { it.id !in no && seen.add(it.id!!) }.take(12) }
            .filter { it.second.isNotEmpty() }
            .ifEmpty { listOf("Para empezar" to search("éxitos del momento")) }
        r.forEach { remember(it.second) }
        if (r.any { it.second.isNotEmpty() }) forYou = Triple(System.currentTimeMillis(), key, r)
        return r
    }

    /** Canciones de un ambiente, de las mismas listas que usa el «Ambiente» de la app. */
    private suspend fun mood(name: String): List<Track> = moodSongs[name] ?: run {
        val no = disliked()
        remember(VibePool.get(name).sortedByDescending { VibePlan.score(it, VibePlan.Taste()) }.map { it.song }.filter { it.id !in no }.take(60).shuffled().take(40)
            .map { Track(it.id, it.title, it.artist, it.duration) }).also { if (it.isNotEmpty()) moodSongs[name] = it }
    }

    private suspend fun children(id: String): List<MediaItem> = when {
        id == ROOT -> listOf(LIST, FORYOU, LIKES, MOODS).map { tab(it)!! }
        id == LIST -> (if (Music.queue.size > 1) listOf(action("c:azar", "Reproducir en aleatorio", R.drawable.ic_car_shuffle)) else emptyList()) +
            Music.queue.mapIndexed { i, t -> song("q:$i", t) }
        id == FORYOU -> forYou().flatMap { (g, l) -> l.map { mark(it, g) } }
        id == LIKES -> liked().let { l -> remember(l); (if (l.size > 1) listOf(action("c:megusta", "Añadir todas a tu lista", R.drawable.ic_car_add)) else emptyList()) + l.map { mark(it) } }
        id == MOODS -> (listOfNotNull(Music.vibe.takeIf { it.isNotBlank() }) + moods).distinctBy { it.lowercase() }.map { tab("m:$it")!! }
        id.startsWith("m:") -> mood(id.substring(2)).let { l -> (if (l.isNotEmpty()) listOf(action("c:$id", "Añadir todas a tu lista", R.drawable.ic_car_add)) else emptyList()) + l.map { mark(it) } }
        else -> emptyList()
    }

    /** Las que ya están en la lista salen con ✓. */
    private fun mark(t: Track, group: String? = null) =
        song("s:${t.id}", if (Music.queue.any { it.id == t.id }) t.copy(title = "✓ ${t.title}") else t, group)

    private fun page(all: List<MediaItem>, page: Int, size: Int): ImmutableList<MediaItem> {
        val from = (page.toLong() * size).coerceAtMost(all.size.toLong()).toInt()
        return ImmutableList.copyOf(all.subList(from, (from.toLong() + size).coerceAtMost(all.size.toLong()).toInt()))
    }

    // ---------- Lo que se elige
    /**
     * Desde el coche las canciones se añaden SIEMPRE al final de la lista, sin cortar la que suena. Solo si
     * no suena música, empieza la elegida. Si ya estaba en la lista, no se duplica.
     */
    private fun playTrack(t: Track) {
        val i = Music.queue.indexOfFirst { it.id == t.id }
        if (i < 0) Music.add(t)
        if (!Music.active) Music.playAt(if (i >= 0) i else Music.queue.lastIndex)
    }

    private fun addAll(l: List<Track>) {
        val have = Music.queue.mapNotNull { it.id }.toSet(); val new = l.filter { it.id !in have }
        val first = Music.queue.size
        if (new.isNotEmpty()) Music.addAll(new)
        if (!Music.active && Music.queue.isNotEmpty()) Music.playAt(if (new.isNotEmpty()) first else Music.queue.indexOfFirst { it.id == l.firstOrNull()?.id }.coerceAtLeast(0))
    }

    private fun looking(f: suspend () -> Unit) { choosing = true; scope.launch { try { f() } finally { choosing = false } } }

    /**
     * Lo que se elige en el coche llega aquí en vez de cargarse en el reproductor (no trae enlace de audio).
     * true = ya lo hemos gestionado nosotros.
     */
    fun route(items: List<MediaItem>, start: Int): Boolean {
        val item = items.getOrNull(start) ?: items.firstOrNull() ?: return false
        val id = item.mediaId
        if (item.localConfiguration != null) return false          // un enlace normal: lo carga el reproductor
        ensureLoaded()
        when {
            id.startsWith("q:") -> id.substring(2).toIntOrNull()?.let { Music.playAt(it) }
            id.startsWith("s:") -> found[id.substring(2)]?.let { playTrack(it) }
            id == "c:azar" -> Music.shuffleAll()
            id == "c:megusta" -> addAll(liked())
            id.startsWith("c:m:") -> looking { addAll(mood(id.substring(4))) }
            else -> {
                // "Pon X" por voz: sin id, con la búsqueda en requestMetadata. Sin decir qué: la lista
                val q = item.requestMetadata.searchQuery ?: item.mediaMetadata.title?.toString()
                if (!q.isNullOrBlank()) looking { search(q).firstOrNull()?.let { playTrack(it) } }
                else if (!Music.active) Music.setPlaying(true)
            }
        }
        return true
    }

    // ---------- Botones de la pantalla de reproducción del coche
    private val LIKE = SessionCommand("yotuve.like", Bundle.EMPTY)
    private val DISLIKE = SessionCommand("yotuve.dislike", Bundle.EMPTY)
    private val SHUFFLE = SessionCommand("yotuve.shuffle", Bundle.EMPTY)
    private val REPEAT = SessionCommand("yotuve.repeat", Bundle.EMPTY)
    private val DJ = SessionCommand("yotuve.dj", Bundle.EMPTY)
    private var lastKey = ""
    var session: MediaLibrarySession? = null

    /** Solo en modo música (o en el coche, con la lista esperando); el botón activo se ve relleno. */
    fun layout(): ImmutableList<CommandButton> {
        if (!Music.active && !(CarLink.on && Music.queue.isNotEmpty())) return ImmutableList.of()
        val r = Music.ratingOf(Music.current)
        fun b(name: String, c: SessionCommand, icon: Int, res: Int? = null) = CommandButton.Builder(icon).setDisplayName(name).setSessionCommand(c)
            .apply { res?.let { setCustomIconResId(it) } }.build()
        return ImmutableList.of(
            b("No me gusta", DISLIKE, if (r == -1) CommandButton.ICON_THUMB_DOWN_FILLED else CommandButton.ICON_THUMB_DOWN_UNFILLED, if (r == -1) R.drawable.ic_thumb_down_on else R.drawable.ic_thumb_down),
            b("Me gusta", LIKE, if (r == 1) CommandButton.ICON_THUMB_UP_FILLED else CommandButton.ICON_THUMB_UP_UNFILLED, if (r == 1) R.drawable.ic_thumb_up_on else R.drawable.ic_thumb_up),
            b(if (Dj.on) "Quitar DJ Opus" else "DJ Opus", DJ, CommandButton.ICON_UNDEFINED, if (Dj.on) R.drawable.ic_car_dj_on else R.drawable.ic_car_dj),
            b(if (Music.shuffle) "Aleatorio: sí" else "Aleatorio: no", SHUFFLE, if (Music.shuffle) CommandButton.ICON_SHUFFLE_ON else CommandButton.ICON_SHUFFLE_OFF),
            b(listOf("No repetir", "Repetir la lista", "Repetir esta")[Music.repeat], REPEAT,
                listOf(CommandButton.ICON_REPEAT_OFF, CommandButton.ICON_REPEAT_ALL, CommandButton.ICON_REPEAT_ONE)[Music.repeat]))
    }

    /** Actualiza los botones del coche si ha cambiado algo (canción, valoración, aleatorio…). */
    fun refreshLayout() {
        val key = "${Music.active}|${CarLink.on}|${Music.current?.id}|${Music.ratingOf(Music.current)}|${Music.shuffle}|${Music.repeat}|${Dj.on}|${Music.queue.isEmpty()}"
        if (key == lastKey) return
        lastKey = key
        session?.setCustomLayout(layout())
    }

    private var shownList: List<Track>? = null; private var shownRatings: Map<String, Rating>? = null
    private var tabsJob: Job? = null
    /** La lista o las valoraciones han cambiado: el coche vuelve a pedir esas pestañas. */
    fun refreshTabs() {
        if (Music.queue === shownList && Music.ratings === shownRatings) return
        tabsJob?.cancel()
        tabsJob = scope.launch {
            delay(600)
            val s = session ?: return@launch
            if (Music.queue !== shownList) { shownList = Music.queue; s.notifyChildrenChanged(LIST, Int.MAX_VALUE, null) }
            if (Music.ratings !== shownRatings) { shownRatings = Music.ratings; s.notifyChildrenChanged(LIKES, Int.MAX_VALUE, null) }
        }
    }

    // ---------- Respuestas al coche
    private fun <T> done(r: LibraryResult<T>): ListenableFuture<LibraryResult<T>> = Futures.immediateFuture(r)
    private fun <T : Any> later(f: suspend () -> LibraryResult<T>): ListenableFuture<LibraryResult<T>> {
        val r = SettableFuture.create<LibraryResult<T>>()
        scope.launch { val x: LibraryResult<T> = try { f() } catch (e: Exception) { LibraryResult.ofError<T>(LibraryResult.RESULT_ERROR_IO) }; r.set(x) }
        return r
    }

    val callback = object : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            ensureLoaded()
            if (controller.packageName == CarLink.AUTO) CarLink.check()
            val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon()
                .add(LIKE).add(DISLIKE).add(SHUFFLE).add(REPEAT).add(DJ).build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(cmds).setCustomLayout(layout()).build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                                     customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                "yotuve.like" -> Music.like()
                "yotuve.dislike" -> Music.dislike()
                "yotuve.shuffle" -> Music.toggleShuffle()
                "yotuve.repeat" -> Music.cycleRepeat()
                "yotuve.dj" -> Dj.toggle()
            }
            refreshLayout()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        /** «Reproducir» sin nada cargado (auriculares, volante): sigue la lista donde se quedó. */
        override fun onPlaybackResumption(mediaSession: MediaSession, controller: MediaSession.ControllerInfo): ListenableFuture<MediaSession.MediaItemsWithStartPosition> {
            ensureLoaded()
            val t = Music.current ?: return Futures.immediateFailedFuture(UnsupportedOperationException("lista vacía"))
            return Futures.immediateFuture(MediaSession.MediaItemsWithStartPosition(ImmutableList.of(song("q:${Music.index}", t)), 0, C.TIME_UNSET))
        }

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                                      params: LibraryParams?): ListenableFuture<LibraryResult<MediaItem>> {
            if (browser.packageName == CarLink.AUTO) CarSeen.library()
            val look = Bundle(params?.extras ?: Bundle.EMPTY).apply {
                putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_BROWSABLE, GRID); putInt(MediaConstants.EXTRAS_KEY_CONTENT_STYLE_PLAYABLE, ROWS) }
            return done(LibraryResult.ofItem(tab(ROOT)!!, LibraryParams.Builder().setExtras(look).build()))
        }

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> {
            ensureLoaded()
            val item = when {
                mediaId.startsWith("q:") -> mediaId.substring(2).toIntOrNull()?.let { i -> Music.queue.getOrNull(i)?.let { song(mediaId, it) } }
                mediaId.startsWith("s:") -> found[mediaId.substring(2)]?.let { song(mediaId, it) }
                else -> tab(mediaId)
            }
            return done(if (item != null) LibraryResult.ofItem(item, null) else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
        }

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
                                   page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            ensureLoaded()
            return later { LibraryResult.ofItemList(page(children(parentId), page, pageSize), params) }
        }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
                              params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            scope.launch { session.notifySearchResultChanged(browser, query, search(query).size, params) }
            return done(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
                                       page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> =
            later { LibraryResult.ofItemList(page(search(query).map { mark(it) }, page, pageSize), params) }

        /** Los elementos elegidos en el coche no llevan enlace: se dejan tal cual y los gestiona [route]. */
        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                                     mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems)
    }
}
