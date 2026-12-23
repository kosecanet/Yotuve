package com.jose.yotuve

import org.junit.Assert.*
import org.junit.Test

class DjTalkTest {
    // Texto propio, con la forma de una introducción de Wikipedia
    private val intro = "«Mar abierto» (en inglés: Open Sea) es una canción de la banda ficticia Los Faros, publicada en 1984 como primer sencillo de su álbum Puerto [nota 1]. " +
        "Fue compuesta por J. Rivas y A. Soler en una sola noche. Además, tuvo un vídeo. Alcanzó el número uno en EE. UU. y en otros cinco países. " +
        "El videoclip se rodó en blanco y negro, con cientos de extras vestidos de época, en una playa que los vecinos cerraron durante tres días enteros para que nadie molestara al equipo de rodaje ni a los músicos."
    private val s = DjTalk.Said("Mar Abierto (Remastered 2009)", "Los Faros - Topic")

    @Test fun parte_bien_las_frases() {
        val l = DjTalk.sentences(intro)
        assertEquals(5, l.size)
        assertEquals("«Mar abierto» es una canción de la banda ficticia Los Faros, publicada en 1984 como primer sencillo de su álbum Puerto.", l[0])
        assertEquals("Fue compuesta por J. Rivas y A. Soler en una sola noche.", l[1])
        assertEquals("Alcanzó el número uno en EE. UU. y en otros cinco países.", l[3])
    }

    @Test fun cuenta_lo_interesante_y_descarta_lo_suelto() {
        val n = DjTalk.notes(intro)
        assertEquals("Alcanzó el número uno en EE. UU. y en otros cinco países.", n[0])
        assertTrue(n.none { it.startsWith("Además") || it.length > 190 || '«' in it }); assertEquals(1984, DjTalk.year(intro))
        assertTrue(DjTalk.notes("").isEmpty()); assertNull(DjTalk.year("Una canción sin fecha."))
    }

    @Test fun solo_vale_el_articulo_de_esa_cancion() {
        assertTrue(DjTalk.isSong("Mar abierto (canción)", intro, s))
        assertFalse("otro artista", DjTalk.isSong("Mar abierto", intro, DjTalk.Said("Mar abierto", "Otra Gente")))
        assertFalse("otro título", DjTalk.isSong("Mar cerrado", intro, s))
        assertFalse("no es una canción", DjTalk.isSong("Mar abierto", "Mar abierto es una película española de Los Faros.", s))
        assertTrue(DjTalk.isArtist("Los Faros (banda)", "Los Faros es una banda de rock formada en 1979.", s))
        assertFalse(DjTalk.isArtist("Los Faros", "Los Faros es un municipio de la costa.", s))
    }

    @Test fun nombres_para_decir_en_voz_alta() {
        assertEquals("Mar Abierto, de Los Faros", DjTalk.name(s))
        assertEquals("Bailando, de Enrique Iglesias y Descemer Bueno", DjTalk.name(DjTalk.Said("Bailando (Spanish Version)", "Enrique Iglesias, Descemer Bueno, Gente De Zona")))
        assertEquals("Queen, Under Pressure", DjTalk.name(DjTalk.Said("Queen - Under Pressure", "Queen")))
        assertEquals("Take On Me, de a-ha", DjTalk.name(DjTalk.Said("Take On Me - 2015 Remastered", "a-ha")))
        assertEquals("los años 80", DjTalk.vibe("80s")); assertEquals("música para correr", DjTalk.vibe("para correr")); assertEquals("música alegre", DjTalk.vibe("alegre"))
        assertEquals("rock español", DjTalk.vibe("rock español")); assertNull(DjTalk.vibe(" "))
    }

    @Test fun el_dato_se_cuenta_una_sola_vez() {
        val t = DjTalk(); val f = SongFacts(song = listOf("Fue compuesta en una sola noche por dos amigos."))
        t.bridge(null, s, f, "", true).let { assertTrue(it.wiki); assertTrue("una sola noche" in it.text) }
        t.bridge(null, s, f, "", true).let { assertFalse(it.wiki); assertFalse("una sola noche" in it.text) }
    }

    @Test fun ni_repite_muletilla_ni_se_enrolla() {
        val r = java.util.Random(7); val t = DjTalk(r::nextDouble); var last = ""
        repeat(300) { i ->
            val x = t.bridge(s, DjTalk.Said("Tema $i", "Grupo $i", i % 5 == 0), SongFacts(if (i % 3 == 0) 1984 else null, if (i % 7 == 0) 340_000_000 else null), if (i % 2 == 0) "años 80" else "", false).text
            assertTrue(x, "Tema $i" in x); assertTrue(x.length <= DjTalk.MAX); assertFalse(x, "null" in x || "  " in x)
            assertNotEquals(last, x.replace(Regex("\\d+"), "#")); last = x.replace(Regex("\\d+"), "#")
        }
        for (h in 0..23) t.hello(h, "", s).text.let { assertTrue("DJ Opus" in it && "Mar Abierto" in it) }
        assertTrue(t.hello(9, "años 80", null).text.contains("los años 80"))
    }
}
