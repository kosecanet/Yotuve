package com.jose.yotuve

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService.LibraryParams
import androidx.media3.session.MediaLibraryService.MediaLibrarySession
import androidx.media3.session.CommandButton
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Lo que Android Auto (y Google Assistant) ven de la app: "Mi música" (la lista del modo música), con
 * búsqueda de canciones por voz o por texto. El audio sale de la propia app; el coche solo explora y manda.
 * El vídeo en la pantalla del coche no está disponible para apps propias (ver README).
 */
@OptIn(UnstableApi::class)
object AutoLibrary {
    private const val ROOT = "root"
    private const val MUSIC = "music"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** Resultados de búsqueda recientes: así se pueden reproducir al elegirlos (id de vídeo → canción). */
    private val found = LinkedHashMap<String, Track>()
    private val searches = HashMap<String, List<Track>>()

    /** Al conectar el coche con la app cerrada, la lista de música aún no se ha cargado. */
    private fun ensureLoaded() { if (Music.queue.isEmpty()) Music.load() }

    private fun meta(title: String, artist: String?, art: String?, playable: Boolean, type: Int) =
        MediaMetadata.Builder().setTitle(title).setArtist(artist)
            .setArtworkUri(art?.let { Uri.parse(it) })
            .setIsPlayable(playable).setIsBrowsable(!playable).setMediaType(type).build()

    private fun folder(id: String, title: String) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(meta(title, null, null, false, MediaMetadata.MEDIA_TYPE_FOLDER_MIXED)).build()

    private fun song(id: String, t: Track) = MediaItem.Builder().setMediaId(id)
        .setMediaMetadata(meta(t.title, t.artist, t.thumb, true, MediaMetadata.MEDIA_TYPE_MUSIC)).build()

    private fun toTrack(v: Video) = Track(v.id, v.title, v.channel.removeSuffix(" - Topic"), v.duration, v.thumb.ifBlank { null })

    private fun <T> done(r: LibraryResult<T>): ListenableFuture<LibraryResult<T>> = Futures.immediateFuture(r)

    private fun page(all: List<MediaItem>, page: Int, size: Int): ImmutableList<MediaItem> {
        val from = (page.toLong() * size).coerceAtMost(all.size.toLong()).toInt()
        return ImmutableList.copyOf(all.subList(from, (from + size).coerceAtMost(all.size)))
    }

    /** Busca canciones en YouTube Music y las deja listas para reproducir. */
    private suspend fun search(q: String): List<Track> {
        searches[q]?.let { return it }
        val tracks = runCatching { Innertube.musicSearch(q) }.getOrDefault(emptyList()).map { toTrack(it.video) }.take(20)
        tracks.forEach { t -> t.id?.let { found[it] = t } }
        while (found.size > 200) found.remove(found.keys.first())
        searches[q] = tracks
        return tracks
    }

    /**
     * Desde el coche las canciones se añaden SIEMPRE al final de la lista, sin cortar la que suena. Solo si
     * no suena música, empieza la elegida. Si ya estaba en la lista, no se duplica.
     */
    private fun playTrack(t: Track) {
        val i = Music.queue.indexOfFirst { it.id == t.id }
        if (i < 0) Music.add(t)
        if (!Music.active) Music.playAt(if (i >= 0) i else Music.queue.lastIndex)
    }

    /**
     * Lo que se elige en el coche llega aquí en vez de cargarse en el reproductor (no trae enlace de audio).
     * true = ya lo hemos gestionado nosotros.
     */
    fun route(items: List<MediaItem>, start: Int): Boolean {
        val item = items.getOrNull(start) ?: items.firstOrNull() ?: return false
        val id = item.mediaId
        when {
            id.startsWith("q:") -> { ensureLoaded(); id.substring(2).toIntOrNull()?.let { Music.playAt(it) } }
            id.startsWith("s:") -> found[id.substring(2)]?.let { playTrack(it) }
            item.localConfiguration != null -> return false          // un enlace normal: lo carga el reproductor
            else -> {
                // "Pon X" por voz: sin id, con la búsqueda en requestMetadata
                val q = item.requestMetadata.searchQuery ?: item.mediaMetadata.title?.toString()
                if (!q.isNullOrBlank()) scope.launch { search(q).firstOrNull()?.let { playTrack(it) } }
            }
        }
        return true
    }

    // ---------- Botones "me gusta" / "no me gusta" en la pantalla de reproducción del coche
    private val LIKE = SessionCommand("yotuve.like", android.os.Bundle.EMPTY)
    private val DISLIKE = SessionCommand("yotuve.dislike", android.os.Bundle.EMPTY)
    private var lastKey = ""
    var session: MediaLibrarySession? = null

    /** Solo en modo música; el botón activo se ve relleno. */
    fun layout(): ImmutableList<CommandButton> {
        if (!Music.active) return ImmutableList.of()
        val r = Music.ratingOf(Music.current)
        return ImmutableList.of(
            CommandButton.Builder().setDisplayName("No me gusta").setSessionCommand(DISLIKE)
                .setIconResId(if (r == -1) R.drawable.ic_thumb_down_on else R.drawable.ic_thumb_down).build(),
            CommandButton.Builder().setDisplayName("Me gusta").setSessionCommand(LIKE)
                .setIconResId(if (r == 1) R.drawable.ic_thumb_up_on else R.drawable.ic_thumb_up).build())
    }

    /** Actualiza los botones del coche si ha cambiado algo (canción, valoración o modo música). */
    fun refreshLayout() {
        val key = "${Music.active}|${Music.current?.id}|${Music.ratingOf(Music.current)}"
        if (key == lastKey) return
        lastKey = key
        session?.setCustomLayout(layout())
    }

    val callback = object : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult {
            val cmds = MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(LIKE).add(DISLIKE).build()
            return MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(cmds).setCustomLayout(layout()).build()
        }

        override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
                                     customCommand: SessionCommand, args: android.os.Bundle): ListenableFuture<SessionResult> {
            when (customCommand.customAction) {
                "yotuve.like" -> Music.like()
                "yotuve.dislike" -> Music.dislike()
            }
            refreshLayout()
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS))
        }

        override fun onGetLibraryRoot(session: MediaLibrarySession, browser: MediaSession.ControllerInfo,
                                      params: LibraryParams?) = done(LibraryResult.ofItem(folder(ROOT, "yotuve"), params))

        override fun onGetItem(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String): ListenableFuture<LibraryResult<MediaItem>> {
            ensureLoaded()
            val item = when {
                mediaId == ROOT -> folder(ROOT, "yotuve")
                mediaId == MUSIC -> folder(MUSIC, "Mi música")
                mediaId.startsWith("q:") -> mediaId.substring(2).toIntOrNull()?.let { i -> Music.queue.getOrNull(i)?.let { song(mediaId, it) } }
                mediaId.startsWith("s:") -> found[mediaId.substring(2)]?.let { song(mediaId, it) }
                else -> null
            }
            return done(if (item != null) LibraryResult.ofItem(item, null) else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE))
        }

        override fun onGetChildren(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
                                   page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            ensureLoaded()
            val all = when (parentId) {
                ROOT -> listOf(folder(MUSIC, "Mi música"))
                MUSIC -> Music.queue.mapIndexed { i, t -> song("q:$i", t) }
                else -> emptyList()
            }
            return done(LibraryResult.ofItemList(page(all, page, pageSize), params))
        }

        override fun onSearch(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
                              params: LibraryParams?): ListenableFuture<LibraryResult<Void>> {
            scope.launch { session.notifySearchResultChanged(browser, query, search(query).size, params) }
            return done(LibraryResult.ofVoid())
        }

        override fun onGetSearchResult(session: MediaLibrarySession, browser: MediaSession.ControllerInfo, query: String,
                                       page: Int, pageSize: Int, params: LibraryParams?): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> {
            // Las que ya están en la lista salen con ✓ (se añaden siempre al final al elegirlas)
            val inList = Music.queue.mapNotNull { it.id }.toSet()
            val all = (searches[query] ?: emptyList()).mapNotNull { t -> t.id?.let {
                song("s:$it", if (it in inList) t.copy(title = "✓ ${t.title}") else t) } }
            return done(LibraryResult.ofItemList(page(all, page, pageSize), params))
        }

        /** Los elementos elegidos en el coche no llevan enlace: se dejan tal cual y los gestiona [route]. */
        override fun onAddMediaItems(mediaSession: MediaSession, controller: MediaSession.ControllerInfo,
                                     mediaItems: MutableList<MediaItem>): ListenableFuture<MutableList<MediaItem>> =
            Futures.immediateFuture(mediaItems)
    }
}
