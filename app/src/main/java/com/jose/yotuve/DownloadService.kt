package com.jose.yotuve

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Mantiene la app en marcha mientras descarga (con el móvil bloqueado o en otra app) y enseña el avance. */
class DownloadService : Service() {
    private var last = 0L; private var lastText = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        runCatching { ServiceCompat.startForeground(this, ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) }
        running = this
        if (intent?.action == CANCEL) Downloads.cancelAll()
        if (!Downloads.busy) { stopSelf(); return START_NOT_STICKY }
        Downloads.onChanged = { refresh() }
        return START_NOT_STICKY
    }

    /** Como mucho una actualización por segundo: Android descarta las que llegan demasiado seguidas. */
    private fun refresh() {
        val d = Downloads.current; val text = "${d?.key}|${d?.state}"; val now = SystemClock.elapsedRealtime()
        if (text == lastText && now - last < 1000) return
        last = now; lastText = text
        runCatching { getSystemService(NotificationManager::class.java).notify(ID, notification()) }
    }

    /** Android 15 limita a unas horas al día este tipo de servicio: se deja de mostrar, y lo que falte sigue mientras pueda. */
    override fun onTimeout(startId: Int, fgsType: Int) { stopSelf() }

    override fun onDestroy() { Downloads.onChanged = null; if (running === this) running = null; super.onDestroy() }

    private fun notification() = run {
        channel(this)
        val d = Downloads.current; val left = Downloads.items.count { it.active }
        val cancel = PendingIntent.getService(this, 4, Intent(this, DownloadService::class.java).setAction(CANCEL), PendingIntent.FLAG_IMMUTABLE)
        NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(d?.title ?: "Descargas de yotuve")
            .setContentText((d?.label ?: "Preparando…") + if (left > 1) " · quedan $left" else "")
            .setProgress(100, ((d?.progress ?: 0f) * 100).toInt(), d == null || d.state == Dl.State.LINKS || d.state == Dl.State.MAKE)
            .setContentIntent(open(this)).setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false)
            .addAction(0, if (left > 1) "Cancelar todas" else "Cancelar", cancel).build()
    }

    companion object {
        private const val CHANNEL = "descargas"
        private const val CANCEL = "cancelar"
        private const val ID = 72

        private fun channel(ctx: Context) = ctx.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Descargas", NotificationManager.IMPORTANCE_LOW))
        private fun open(ctx: Context) = PendingIntent.getActivity(ctx, 3, Intent(ctx, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)

        /** Si Android no deja arrancarlo (app en segundo plano), se descarga igual mientras la app siga viva. */
        fun start(ctx: Context) { runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, DownloadService::class.java)) } }
        /** Se para él mismo: si aún no ha llegado a mostrarse, pararlo desde fuera haría que Android cerrase la app. */
        fun stop() { running?.stopSelf() }
        private var running: DownloadService? = null

        /** Aviso al terminar: si solo era una, al tocarlo se abre. */
        fun finished(ctx: Context, ok: Int, bad: Int, d: Dl?) {
            channel(ctx)
            val one = d?.uri?.takeIf { ok == 1 }?.let { Uri.parse(it) }
            val view = one?.let { Intent(Intent.ACTION_VIEW).setDataAndType(it, ctx.contentResolver.getType(it) ?: "*/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            val go = if (view != null) PendingIntent.getActivity(ctx, 5, view, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) else open(ctx)
            val n = NotificationCompat.Builder(ctx, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle(if (ok == 1) d?.title ?: "Descarga terminada" else if (ok > 1) "$ok descargas terminadas" else "No se pudo descargar")
                .setContentText(listOfNotNull(if (ok > 0) d?.label else null, if (bad > 0) (if (bad == 1) "1 no se pudo descargar" else "$bad no se pudieron descargar") else null).joinToString(" · "))
                .setContentIntent(go).setAutoCancel(true).build()
            runCatching { ctx.getSystemService(NotificationManager::class.java).notify(ID + 1, n) }
        }
    }
}
