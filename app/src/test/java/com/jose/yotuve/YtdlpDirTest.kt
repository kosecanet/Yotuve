package com.jose.yotuve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class YtdlpDirTest {
    private fun zip(prefix: String): ByteArray {
        val b = ByteArrayOutputStream(); b.write(prefix.toByteArray())
        ZipOutputStream(b).use { z -> for ((n, t) in listOf("yt_dlp/a.py" to "hola", "../fuera.py" to "no", "__main__.py" to "main")) { z.putNextEntry(ZipEntry(n)); z.write(t.toByteArray()); z.closeEntry() } }
        return b.toByteArray()
    }

    @Test fun conYSinLineaDelante() {
        for (p in listOf("#!/usr/bin/env python3\n", "")) {
            val root = File.createTempFile("ytdlp", "").also { it.delete(); it.mkdirs() }; val d = File(root, "x")
            YtdlpDir.unzipTo(zip(p).inputStream(), d)
            assertEquals("main", File(d, "__main__.py").readText()); assertEquals("hola", File(d, "yt_dlp/a.py").readText())
            assertFalse(File(root, "fuera.py").exists()); root.deleteRecursively()
        }
    }
}
