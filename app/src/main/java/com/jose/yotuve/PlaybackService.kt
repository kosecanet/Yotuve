package com.jose.yotuve

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Un único reproductor para toda la app: lo usan la pantalla y el servicio de segundo plano. */
object PlayerHolder {
    private var player: ExoPlayer? = null
    var loadedId: String? = null
    var loadedUrl: String? = null   // calidad de vídeo cargada ahora mismo
    fun get(ctx: Context): ExoPlayer = player ?: PlayerCache.newPlayer(ctx.applicationContext).also { player = it }
    fun current(): ExoPlayer? = player
    fun clear() { player = null; loadedId = null }
}

/**
 * El reproductor real sigue diciendo «cargando» un instante después de pararse o de fallar un enlace. [ForwardingSimpleBasePlayer]
 * no admite esa mezcla: lanza un error y la app se cierra. Parado o terminado, aquí nunca está cargando.
 */
@OptIn(UnstableApi::class)
class CalmPlayer(p: Player) : ForwardingPlayer(p) {
    override fun isLoading() = super.isLoading() && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED
}

/**
 * Reproductor que ven el sistema y el coche (notificación, pantalla de bloqueo, volante, Android Auto).
 * El reproductor real solo tiene cargada una canción cada vez; aquí se presenta la lista entera de la app como
 * cola, así que en el coche se ve qué viene después y se puede tocar cualquiera. Todo lo que se pide desde fuera
 * (siguiente, elegir de la cola, aleatorio…) se pasa a [Music]. Con un vídeo, se comporta como el reproductor real.
 */
@OptIn(UnstableApi::class)
class CarPlayer(private val p: ExoPlayer) : ForwardingSimpleBasePlayer(CalmPlayer(p)) {
    private var shown: List<Track>? = null
    private var list: List<MediaItemData> = emptyList()
    private var live: List<MediaItemData> = emptyList(); private var liveKey: List<Any?> = emptyList()
    private val done: ListenableFuture<*> get() = Futures.immediateVoidFuture()

    /** En el coche, sin nada puesto: la lista aparece en pausa, lista para darle a reproducir. */
    private val waiting get() = CarLink.on && !Music.active && p.mediaItemCount == 0
    private val music get() = !Screen.on && Music.queue.isNotEmpty() && (Music.active || waiting)

    fun changed() = invalidateState()

    private var last: State? = null

    /** Lo que se enseña fuera nunca debe cerrar la app: ante una mezcla de datos no admitida, sigue lo último bueno. */
    override fun getState(): State {
        val s = try { super.getState() } catch (e: RuntimeException) {
            Diag.log("coche: ${e.message?.take(80)}"); return last ?: State.Builder().setAvailableCommands(p.availableCommands).build() }
        return shape(s).also { last = it }
    }

    private fun shape(s: State): State {
        if (!music) return s
        return try { musicState(s) } catch (e: Exception) { Diag.log("coche: ${e.message?.take(80)}"); s }
    }

    private fun musicState(s: State): State {
        val i = Music.index.coerceIn(0, Music.queue.size - 1)
        val loaded = Music.active && !Music.loading && p.mediaItemCount > 0 && PlayerHolder.loadedId == "music"
        val b = s.buildUpon()
            .setAvailableCommands(s.availableCommands.buildUpon().addAll(
                Player.COMMAND_PLAY_PAUSE, Player.COMMAND_PREPARE, Player.COMMAND_STOP, Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
                Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_MEDIA_ITEM, Player.COMMAND_SEEK_TO_NEXT,
                Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                Player.COMMAND_SET_SHUFFLE_MODE, Player.COMMAND_SET_REPEAT_MODE, Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                Player.COMMAND_GET_TIMELINE, Player.COMMAND_GET_METADATA, Player.COMMAND_SET_MEDIA_ITEM, Player.COMMAND_CHANGE_MEDIA_ITEMS).build())
            .setPlaylist(window(i, loaded)).setCurrentMediaItemIndex(i)
            .setPlaylistMetadata(MediaMetadata.Builder().setTitle("Tu lista").build())
            .setShuffleModeEnabled(Music.shuffle)
            .setRepeatMode(when (Music.repeat) { 1 -> Player.REPEAT_MODE_ALL; 2 -> Player.REPEAT_MODE_ONE; else -> Player.REPEAT_MODE_OFF })
            .setPlayerError(null)
        if (loaded) {
            // Entre canción y canción el reproductor real se queda un momento sin nada: para el coche, está cargando
            if (s.playbackState == Player.STATE_IDLE || s.playbackState == Player.STATE_ENDED) b.setPlaybackState(Player.STATE_BUFFERING)
        } else b.setPlaybackState(if (waiting) Player.STATE_READY else Player.STATE_BUFFERING)
            .setPlayWhenReady(!waiting, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs(0L).setContentBufferedPositionMs(PositionSupplier.ZERO).setTotalBufferedDurationMs(PositionSupplier.ZERO)
        return b.build()
    }

    /** La lista como cola. Solo se rehace si ha cambiado; de la que suena se sabe además la duración exacta. */
    private fun window(i: Int, loaded: Boolean): List<MediaItemData> {
        val q = Music.queue
        if (q !== shown) {
            val times = HashMap<String, Int>()   // la misma canción puede estar dos veces, y cada fila necesita su clave
            list = q.mapIndexed { k, t ->
                val name = "${t.title}|${t.artist}"; val n = (times[name] ?: 0) + 1; times[name] = n
                MediaItemData.Builder("$name|$n").setMediaItem(AutoLibrary.song("q:$k", t)).setIsSeekable(true)
                    .setDurationUs(t.duration?.takeIf { it > 0 }?.let { it * 1_000_000 } ?: C.TIME_UNSET).build()
            }
            shown = q
        }
        if (!loaded) return list
        val ms = p.duration; val key = listOf(q.size, i, ms, p.currentTracks, System.identityHashCode(q))
        if (key != liveKey) {   // con los fundidos esto se pide muchas veces por segundo: no se copia si no hace falta
            live = list.toMutableList().also {
                val b = it[i].buildUpon().setTracks(p.currentTracks)
                if (ms != C.TIME_UNSET && ms > 0) b.setDurationUs(ms * 1000)
                it[i] = b.build()
            }
            liveKey = key
        }
        return live
    }

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        if (AutoLibrary.choosing) return done   // se está buscando lo que se ha pedido: empezará solo
        if (music || (playWhenReady && p.mediaItemCount == 0 && !Screen.on && Music.queue.isNotEmpty())) { Music.setPlaying(playWhenReady); return done }
        return super.handleSetPlayWhenReady(playWhenReady)
    }
    override fun handlePrepare(): ListenableFuture<*> = if (music || p.mediaItemCount == 0) done else super.handlePrepare()
    override fun handleStop(): ListenableFuture<*> { if (!music) return super.handleStop(); Music.setPlaying(false); return done }

    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        if (!music) return super.handleSeek(mediaItemIndex, positionMs, seekCommand)
        when (seekCommand) {
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> if (Music.active) Music.next() else Music.playAt(Music.index)
            Player.COMMAND_SEEK_TO_PREVIOUS, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM -> Music.prev()
            Player.COMMAND_SEEK_TO_MEDIA_ITEM -> if (mediaItemIndex in Music.queue.indices) {
                if (mediaItemIndex == Music.index && Music.active && positionMs != C.TIME_UNSET) Music.seek(positionMs) else Music.playAt(mediaItemIndex)
            }
            Player.COMMAND_SEEK_BACK -> Music.seek((p.currentPosition - 10_000).coerceAtLeast(0))
            Player.COMMAND_SEEK_FORWARD -> Music.seek(p.currentPosition + 10_000)
            else -> Music.seek(if (positionMs == C.TIME_UNSET) 0 else positionMs)
        }
        return done
    }

    override fun handleSetShuffleModeEnabled(shuffleModeEnabled: Boolean): ListenableFuture<*> {
        if (!music) return super.handleSetShuffleModeEnabled(shuffleModeEnabled)
        if (Music.shuffle != shuffleModeEnabled) Music.toggleShuffle()
        return done
    }
    override fun handleSetRepeatMode(repeatMode: Int): ListenableFuture<*> {
        if (!music) return super.handleSetRepeatMode(repeatMode)
        Music.changeRepeat(when (repeatMode) { Player.REPEAT_MODE_ALL -> 1; Player.REPEAT_MODE_ONE -> 2; else -> 0 })
        return done
    }

    // Lo que se elige en el coche no trae enlace de audio: lo resuelve la app
    override fun handleSetMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long): ListenableFuture<*> =
        if (AutoLibrary.route(mediaItems, startIndex)) done else super.handleSetMediaItems(mediaItems, startIndex, startPositionMs)
    override fun handleAddMediaItems(index: Int, mediaItems: MutableList<MediaItem>): ListenableFuture<*> =
        if (AutoLibrary.route(mediaItems, 0)) done else super.handleAddMediaItems(index, mediaItems)
    override fun handleRemoveMediaItems(fromIndex: Int, toIndex: Int): ListenableFuture<*> = if (music) done else super.handleRemoveMediaItems(fromIndex, toIndex)
    override fun handleMoveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int): ListenableFuture<*> = if (music) done else super.handleMoveMediaItems(fromIndex, toIndex, newIndex)
}

/**
 * Servicio de reproducción: mantiene el audio con la pantalla bloqueada o la app en segundo plano,
 * muestra los controles en la notificación y en la pantalla de bloqueo, y es el punto de conexión de
 * Android Auto (explorar la música, controlarla y buscar por voz).
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaLibraryService() {
    private var session: MediaLibrarySession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        setMediaNotificationProvider(androidx.media3.session.DefaultMediaNotificationProvider.Builder(this).build().apply { setSmallIcon(R.drawable.ic_mark) })
        val player = CarPlayer(PlayerHolder.get(this))
        session = MediaLibrarySession.Builder(this, player, AutoLibrary.callback)
            .setSessionActivity(open).setCustomLayout(AutoLibrary.layout()).build()
        AutoLibrary.session = session
        // Botones de "me gusta" del coche: se refrescan al cambiar de canción o de valoración
        PlayerHolder.get(this).addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { AutoLibrary.refreshLayout() }
        })
        // Lista, canción, aleatorio, valoraciones, conexión con el coche…: se refresca lo que se ve fuera de la app
        Music.onChanged = { player.changed(); AutoLibrary.refreshLayout(); AutoLibrary.refreshTabs() }
        CarLink.start(this) { player.changed(); AutoLibrary.refreshLayout() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    /** Si cierras la app desde recientes, se para la música (salvo que estés usando Android Auto). */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (CarLink.on) return
        if (!Screen.on) { Dj.set(false); Music.stop() }
        PlayerHolder.current()?.let { it.stop(); it.clearMediaItems() }
        stopSelf()
    }

    override fun onDestroy() {
        Music.onChanged = null; AutoLibrary.session = null; CarLink.stop(this)
        session?.run { player.release(); release() }
        session = null
        PlayerHolder.clear()
        super.onDestroy()
    }
}
