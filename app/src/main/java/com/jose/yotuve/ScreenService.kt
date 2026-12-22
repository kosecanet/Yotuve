package com.jose.yotuve

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/**
 * Mantiene la app despierta mientras hay una pantalla web vinculada: sin esto, Android la congela a los pocos
 * segundos de apagar la pantalla y la web se queda esperando. Se apaga solo si la web lleva 3 horas sin usarse
 * (vuelve al abrir la app).
 */
class ScreenService : Service() {
    private val handler = Handler(Looper.getMainLooper())
    private var started = 0L
    private val check = object : Runnable {
        override fun run() {
            if (!Screen.on || SystemClock.elapsedRealtime() - maxOf(Screen.lastWeb, started) > IDLE_MS) stopSelf()
            else handler.postDelayed(this, 10 * 60_000L)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        started = SystemClock.elapsedRealtime()
        val shown = runCatching {
            ServiceCompat.startForeground(this, 71, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        }.isSuccess
        if (intent?.action == UNLINK) { Screen.unlink(); stopSelf(); return START_NOT_STICKY }
        if (!shown || !Screen.on) { stopSelf(); return START_NOT_STICKY }
        handler.removeCallbacks(check); handler.postDelayed(check, 10 * 60_000L)
        return START_STICKY
    }

    override fun onDestroy() { handler.removeCallbacks(check); super.onDestroy() }

    private fun notification() = run {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Pantalla web vinculada", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val unlink = PendingIntent.getService(this, 2, Intent(this, ScreenService::class.java).setAction(UNLINK), PendingIntent.FLAG_IMMUTABLE)
        NotificationCompat.Builder(this, CHANNEL).setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Pantalla web vinculada").setContentText("yotuve atiende a la pantalla aunque bloquees el móvil")
            .setContentIntent(open).setOngoing(true).setShowWhen(false).addAction(0, "Desvincular", unlink).build()
    }

    companion object {
        private const val CHANNEL = "pantalla"
        private const val UNLINK = "desvincular"
        private const val IDLE_MS = 3 * 3600_000L

        /** Solo funciona con la app abierta (Android no deja arrancarlo desde segundo plano). */
        fun start(ctx: Context) { runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, ScreenService::class.java)) } }
        fun stop(ctx: Context) { runCatching { ctx.stopService(Intent(ctx, ScreenService::class.java)) } }

        /** ¿Está la app libre del ahorro de batería? */
        fun unrestricted(ctx: Context) = ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

        /** Pide a Android que no la restrinja (sale su propio aviso; decide el usuario). */
        fun askUnrestricted(ctx: Context) {
            if (unrestricted(ctx)) return
            runCatching {
                ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }
}
