package com.jose.yotuve

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession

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
 * Reproductor que ve el sistema (notificación, pantalla de bloqueo, Android Auto).
 * En modo música, "siguiente" y "anterior" usan la lista de música de la app (el reproductor solo tiene
 * una canción cargada cada vez), y lo que se elige en la pantalla del coche se pasa a la app en vez de
 * cargarse tal cual (esos elementos no llevan enlace de audio: lo resuelve la app).
 */
@OptIn(UnstableApi::class)
private class CarPlayer(p: Player) : ForwardingPlayer(p) {
    private val skipCommands = intArrayOf(Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
        Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)

    override fun getAvailableCommands(): Player.Commands {
        val c = super.getAvailableCommands()
        return if (Music.active) c.buildUpon().addAll(*skipCommands).build() else c
    }
    override fun isCommandAvailable(command: Int) = availableCommands.contains(command)
    override fun hasNextMediaItem() = Music.active || super.hasNextMediaItem()
    override fun hasPreviousMediaItem() = Music.active || super.hasPreviousMediaItem()
    override fun seekToNext() { if (Music.active) Music.next() else super.seekToNext() }
    override fun seekToNextMediaItem() { if (Music.active) Music.next() else super.seekToNextMediaItem() }
    override fun seekToPrevious() { if (Music.active) Music.prev() else super.seekToPrevious() }
    override fun seekToPreviousMediaItem() { if (Music.active) Music.prev() else super.seekToPreviousMediaItem() }

    override fun setMediaItem(mediaItem: MediaItem) { if (!AutoLibrary.route(listOf(mediaItem), 0)) super.setMediaItem(mediaItem) }
    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) { if (!AutoLibrary.route(listOf(mediaItem), 0)) super.setMediaItem(mediaItem, startPositionMs) }
    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) { if (!AutoLibrary.route(listOf(mediaItem), 0)) super.setMediaItem(mediaItem, resetPosition) }
    override fun setMediaItems(mediaItems: MutableList<MediaItem>) { if (!AutoLibrary.route(mediaItems, 0)) super.setMediaItems(mediaItems) }
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, resetPosition: Boolean) { if (!AutoLibrary.route(mediaItems, 0)) super.setMediaItems(mediaItems, resetPosition) }
    override fun setMediaItems(mediaItems: MutableList<MediaItem>, startIndex: Int, startPositionMs: Long) { if (!AutoLibrary.route(mediaItems, startIndex)) super.setMediaItems(mediaItems, startIndex, startPositionMs) }
    override fun addMediaItem(mediaItem: MediaItem) { if (!AutoLibrary.route(listOf(mediaItem), 0)) super.addMediaItem(mediaItem) }
    override fun addMediaItems(mediaItems: MutableList<MediaItem>) { if (!AutoLibrary.route(mediaItems, 0)) super.addMediaItems(mediaItems) }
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
        session = MediaLibrarySession.Builder(this, CarPlayer(PlayerHolder.get(this)), AutoLibrary.callback)
            .setSessionActivity(open).setCustomLayout(AutoLibrary.layout()).build()
        AutoLibrary.session = session
        // Botones de "me gusta" del coche: se refrescan al cambiar de canción o de valoración
        PlayerHolder.get(this).addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) { AutoLibrary.refreshLayout() }
        })
        Music.onChanged = { AutoLibrary.refreshLayout() }
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    /** Si cierras la app desde recientes, se para la música (salvo que estés usando Android Auto). */
    override fun onTaskRemoved(rootIntent: Intent?) {
        val inCar = session?.connectedControllers?.any { it.packageName == "com.google.android.projection.gearhead" } == true
        if (inCar) return
        session?.player?.let { it.stop(); it.clearMediaItems() }
        stopSelf()
    }

    override fun onDestroy() {
        Music.onChanged = null; AutoLibrary.session = null
        session?.run { player.release(); release() }
        session = null
        PlayerHolder.clear()
        super.onDestroy()
    }
}
