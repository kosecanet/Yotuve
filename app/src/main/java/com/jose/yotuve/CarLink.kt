package com.jose.yotuve

import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException

/** ¿Está el móvil conectado a Android Auto? Lo dice la propia app de Android Auto (y avisa cuando cambia). */
object CarLink {
    const val AUTO = "com.google.android.projection.gearhead"
    private const val STATE = "CarConnectionState"
    private val source = Uri.parse("content://androidx.car.app.connection")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    @Volatile var on = false; private set
    private var tell: (() -> Unit)? = null
    private val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = check() }

    fun start(ctx: Context, onChange: () -> Unit) {
        tell = onChange
        runCatching { ContextCompat.registerReceiver(ctx, receiver, IntentFilter("androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"), ContextCompat.RECEIVER_EXPORTED) }
        check()
    }
    fun stop(ctx: Context) { tell = null; runCatching { ctx.unregisterReceiver(receiver) } }

    fun check() {
        scope.launch {
            val now = withContext(Dispatchers.IO) {
                runCatching {
                    App.instance.contentResolver.query(source, arrayOf(STATE), null, null, null)?.use { c ->
                        c.moveToNext() && c.getColumnIndex(STATE).let { it >= 0 && c.getInt(it) != 0 } } ?: false
                }.getOrDefault(false)
            }
            if (now != on) { on = now; tell?.invoke() }
        }
    }
}

/**
 * Carátulas para el coche: Android Auto no abre imágenes de internet, solo las que le da una app del móvil. Sirve
 * nada más miniaturas de vídeos de YouTube (por su identificador), recortadas en cuadrado y guardadas en la caché.
 */
class ArtProvider : ContentProvider() {
    override fun onCreate() = true
    override fun getType(uri: Uri) = "image/jpeg"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val id = uri.lastPathSegment ?: ""
        if (mode != "r" || !Safe.videoId(id)) throw FileNotFoundException()
        val dir = File(context!!.cacheDir, "caratulas").apply { mkdirs() }
        val f = File(dir, "$id.jpg")
        if (f.length() == 0L) {
            val jpg = Downloads.cover(id, 400) ?: throw FileNotFoundException()
            val tmp = File.createTempFile("caratula", null, dir); tmp.writeBytes(jpg); tmp.renameTo(f)
            dir.listFiles()?.takeIf { it.size > 400 }?.sortedBy { it.lastModified() }?.take(100)?.forEach { it.delete() }
        }
        return ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
    }

    override fun query(uri: Uri, p: Array<out String>?, s: String?, a: Array<out String>?, o: String?): Cursor? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, s: String?, a: Array<out String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, s: String?, a: Array<out String>?) = 0

    companion object { fun uri(id: String): Uri = Uri.parse("content://${App.instance.packageName}.caratulas/$id") }
}
