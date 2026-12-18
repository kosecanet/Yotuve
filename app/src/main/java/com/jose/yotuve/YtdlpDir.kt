package com.jose.yotuve

import android.util.Log
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.util.zip.ZipFile

/**
 * yt-dlp se distribuye como un .zip, y Python no puede guardar dentro de un zip el código ya compilado:
 * lo recompila entero (cientos de módulos) en CADA ejecución. Aquí se descomprime en una carpeta: Python la
 * ejecuta igual (`python carpeta/`) y guarda el código compilado (__pycache__) la primera vez, así que las
 * siguientes ejecuciones arrancan mucho antes.
 *
 * La librería, al actualizar yt-dlp, borra la carpeta y vuelve a dejar un .zip: por eso [prepare] se llama
 * al iniciar la app y después de cada actualización. Siempre dentro de App.exclusive (nadie usa yt-dlp
 * mientras se cambia). Si algo sale mal se vuelve al .zip original, que sigue funcionando como antes.
 */
object YtdlpDir {
    private fun dir() = File(App.instance.noBackupFilesDir, "youtubedl-android/yt-dlp")
    private fun main() = File(dir(), "yt-dlp")

    /** Carpeta de yt-dlp ya descomprimida (o null si todavía es un .zip). */
    fun unpackedRoot(): File? = main().takeIf { it.isDirectory }

    /** Descomprime yt-dlp si hace falta. Bloquea: llamar desde un hilo de fondo y con el acceso exclusivo. */
    fun prepare() {
        val f = main()
        if (!f.isFile) return                       // ya es una carpeta (o no existe todavía)
        val t0 = System.currentTimeMillis()
        val tmp = File(dir(), "unpack_tmp")
        val bak = File(dir(), "yt-dlp.zip.bak")
        try {
            App.setStatus("Optimizando yt-dlp…")
            tmp.deleteRecursively(); bak.delete()
            val base = tmp.canonicalPath + File.separator
            ZipFile(f).use { z ->
                for (e in z.entries()) {
                    val out = File(tmp, e.name)
                    if (!out.canonicalPath.startsWith(base)) continue    // ruta sospechosa: se ignora
                    if (e.isDirectory) out.mkdirs()
                    else { out.parentFile?.mkdirs(); z.getInputStream(e).use { i -> out.outputStream().use { o -> i.copyTo(o) } } }
                }
            }
            check(File(tmp, "__main__.py").isFile && File(tmp, "yt_dlp").isDirectory) { "zip de yt-dlp inesperado" }
            check(f.renameTo(bak)) { "no se pudo apartar el zip" }
            if (!tmp.renameTo(f)) { bak.renameTo(f); error("no se pudo colocar la carpeta") }
            // Primera ejecución: Python compila y guarda el código. Si no arranca, se vuelve al .zip.
            val ok = try {
                val r = YoutubeDL.getInstance().execute(YoutubeDLRequest(emptyList<String>()).apply {
                    addOption("--version") })
                r.out.trim().isNotEmpty()
            } catch (e: Throwable) { Log.w("yotuve", "yt-dlp en carpeta: ${e.message}"); false }
            if (!ok) {
                f.deleteRecursively(); bak.renameTo(f)
                Log.w("yotuve", "yt-dlp en carpeta no arranca: se mantiene el .zip"); return
            }
            bak.delete()
            warmYoutube()
            Log.i("yotuve", "yt-dlp descomprimido en ${System.currentTimeMillis() - t0} ms")
        } catch (e: Throwable) {
            Log.w("yotuve", "descomprimir yt-dlp: ${e.message}")
            tmp.deleteRecursively()
            if (!main().exists() && bak.exists()) bak.renameTo(main())     // el .zip original, intacto
        } finally { App.setStatus(null) }
    }

    /** Una extracción de prueba para que Python compile también el extractor de YouTube (se ignora el resultado). */
    private fun warmYoutube() {
        runCatching {
            YoutubeDL.getInstance().execute(YoutubeDLRequest("https://www.youtube.com/watch?v=jNQXAC9IVRw").apply {
                addOption("--skip-download"); addOption("-J"); addOption("--no-playlist"); addOption("--no-warnings")
                addOption("--socket-timeout", "15")
                addOption("--cache-dir", File(App.instance.cacheDir, "yt-dlp").absolutePath)
            })
        }
    }
}
