package com.jose.yotuve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsTest {
    private fun hit(t: String, a: String, s: Double, sy: String? = null, pl: String? = "texto") = Lyrics.Hit(t, a, s, sy, pl, false)
    private val lrc = "[ar:Alguien]\n[00:10.50] uno\n[01:02.00][00:20.00] dos\n[00:30.00]"

    @Test fun titulos() {
        assertEquals("Canción" to "Grupo", Lyrics.guesses("Grupo - Canción (Videoclip Oficial) [HD]", "GrupoVEVO").first())
        assertEquals("Canción" to "Grupo", Lyrics.guesses("Canción - Grupo", "Grupo - Topic").single())
        assertEquals("Canción" to "Grupo", Lyrics.guesses("Canción (feat. Otro)", "Grupo - Topic").single())
    }

    @Test fun tiempos() {
        val l = Lyrics.parse(lrc)
        assertEquals(listOf(10.5, 20.0, 30.0, 62.0), l.map { it.at }); assertEquals(listOf("uno", "dos", "", "dos"), l.map { it.text })
    }

    @Test fun eligeLaMismaGrabacion() {
        val r = Lyrics.pick(listOf(hit("Canción", "Grupo", 300.0, lrc), hit("Cancion", "Grupo", 181.0, "[00:01.00] buena"), hit("Canción", "Otra gente", 180.0, lrc)), "Canción", "Grupo", 180.0)
        assertEquals("buena", r!!.lines.single().text)
    }

    @Test fun otraDuracionSinTiempos() {
        val r = Lyrics.pick(listOf(hit("Canción", "Grupo", 300.0, lrc)), "Canción", "Grupo", 180.0)!!
        assertTrue(r.lines.isEmpty()); assertEquals("texto", r.plain)
    }

    @Test fun otraCancionNo() = assertNull(Lyrics.pick(listOf(hit("Distinta", "Grupo", 180.0, lrc)), "Canción", "Grupo", 180.0))
}
