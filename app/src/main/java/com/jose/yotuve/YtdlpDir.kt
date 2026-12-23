package com.jose.yotuve

import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.io.InputStream
import java.io.PushbackInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream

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

    /**
     * Recorre el .zip de yt-dlp. Empieza por una línea «#!/usr/bin/env python3» y los Android recientes se niegan a
     * abrir con ZipFile un zip con algo delante: aquí se salta esa línea y se lee de corrido. [f] devuelve false para parar.
     */
    fun eachEntry(input: InputStream, f: (ZipEntry, InputStream) -> Boolean) {
        PushbackInputStream(input.buffered(), 2).use { p ->
            val a = p.read(); val b = p.read()
            if (a == '#'.code && b == '!'.code) { while (true) { val c = p.read(); if (c == -1 || c == '\n'.code) break } }
            else { if (b != -1) p.unread(b); if (a != -1) p.unread(a) }
            val z = ZipInputStream(p)
            while (true) { val e = z.nextEntry ?: break; if (!f(e, z)) break }
        }
    }

    fun unzipTo(input: InputStream, dest: File) {
        val base = dest.canonicalPath + File.separator
        eachEntry(input) { e, z ->
            val out = File(dest, e.name)
            if (out.canonicalPath.startsWith(base)) {    // ruta sospechosa: se ignora
                if (e.isDirectory) out.mkdirs() else { out.parentFile?.mkdirs(); out.outputStream().use { o -> z.copyTo(o) } }
            }
            true
        }
    }

    /** Un fichero de texto de yt-dlp, esté en carpeta o en .zip (null si no se puede leer). */
    fun read(path: String): String? = runCatching {
        unpackedRoot()?.let { return@runCatching File(it, path).takeIf { f -> f.isFile }?.readText() }
        var text: String? = null
        eachEntry(main().inputStream()) { e, z -> if (e.name == path) { text = z.readBytes().decodeToString(); false } else true }
        text
    }.getOrNull()

    /** Descomprime yt-dlp si hace falta. Bloquea: llamar desde un hilo de fondo y con el acceso exclusivo. */
    /** Por qué sigue en .zip (para el medidor); null si no ha habido problemas. */
    @Volatile var problem: String? = null; private set

    /** true si acaba de descomprimirse (conviene llamar luego a [warmYoutube]). */
    fun prepare(): Boolean {
        val f = main()
        if (!f.isFile) return false                 // ya es una carpeta (o no existe todavía)
        // Si con esta misma versión ya falló, no se repite el trabajo en cada arranque: como mucho una vez al día
        val prefs = App.instance.getSharedPreferences("ajustes", android.content.Context.MODE_PRIVATE)
        val mark = "b${f.length()}"   // la letra cambia si cambia la forma de descomprimir: entonces sí se reintenta
        if (prefs.getString("zip_fallo", null) == mark && System.currentTimeMillis() - prefs.getLong("zip_fallo_t", 0) < 86_400_000L) {
            problem = prefs.getString("zip_motivo", "?"); return false
        }
        fun failed(why: String) {
            problem = why; Diag.log("yt-dlp sigue en zip: $why")
            prefs.edit().putString("zip_fallo", mark).putLong("zip_fallo_t", System.currentTimeMillis()).putString("zip_motivo", why).apply()
        }
        val t0 = System.currentTimeMillis()
        val tmp = File(dir(), "unpack_tmp")
        val bak = File(dir(), "yt-dlp.zip.bak")
        try {
            App.setStatus("Optimizando yt-dlp…")
            tmp.deleteRecursively(); bak.delete()
            unzipTo(f.inputStream(), tmp)
            check(File(tmp, "__main__.py").isFile && File(tmp, "yt_dlp").isDirectory) { "zip de yt-dlp inesperado" }
            check(f.renameTo(bak)) { "no se pudo apartar el zip" }
            if (!tmp.renameTo(f)) { bak.renameTo(f); error("no se pudo colocar la carpeta") }
            // Primera ejecución: Python compila y guarda el código. Si no arranca, se vuelve al .zip.
            var why = "no contesta"
            val ok = try {
                val r = YoutubeDL.getInstance().execute(YoutubeDLRequest(emptyList<String>()).apply {
                    addOption("--version") })
                r.out.trim().isNotEmpty()
            } catch (e: Throwable) { why = "no arranca: ${(e.message ?: e.javaClass.simpleName).takeLast(160).replace('\n', ' ')}"; false }
            if (!ok) {
                f.deleteRecursively(); bak.renameTo(f)
                failed(why); return false
            }
            bak.delete(); problem = null
            Diag.log("yt-dlp descomprimido en ${fmtSec(System.currentTimeMillis() - t0)}")
            return true
        } catch (e: Throwable) {
            failed("al descomprimir: ${e.javaClass.simpleName} ${(e.message ?: "").take(120)}")
            tmp.deleteRecursively()
            if (!main().exists() && bak.exists()) bak.renameTo(main())     // el .zip original, intacto
            return false
        } finally { App.setStatus(null) }
    }

    /** Una extracción de prueba para que Python compile también el extractor de YouTube (se ignora el resultado). */
    fun warmYoutube() {
        runCatching {
            YoutubeDL.getInstance().execute(YoutubeDLRequest("https://www.youtube.com/watch?v=jNQXAC9IVRw").apply {
                addOption("--skip-download"); addOption("-J"); addOption("--no-playlist"); addOption("--no-warnings")
                addOption("--socket-timeout", "15")
                addOption("--cache-dir", File(App.instance.cacheDir, "yt-dlp").absolutePath)
            })
        }
    }
}
