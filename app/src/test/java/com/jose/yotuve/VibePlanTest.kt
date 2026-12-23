package com.jose.yotuve

import org.junit.Assert.*
import org.junit.Test

class VibePlanTest {
    private fun s(t: String, a: String, studio: Boolean = true) = VibePlan.Song("$t$a".hashCode().toString(), t, a, 200, studio)

    @Test fun entiende_decadas() {
        listOf("años 80", "los 80", "80s", "80's", "ochenta", "1985", "música de los años ochenta", "80").forEach { assertEquals(it, 1980..1989, VibePlan.parse(it).years) }
        assertEquals(2000..2009, VibePlan.parse("años 2000").years); assertEquals(2010..2019, VibePlan.parse("2010s").years)
        listOf("para correr 10 km", "alegre", "90 minutos de calma", "rock").forEach { assertNull(it, VibePlan.parse(it).years) }
        assertEquals(listOf(1980, 1990), VibePlan.decades("Lo mejor de los 80 y 90"))
    }

    @Test fun busca_listas_y_no_titulos() {
        assertEquals(listOf("éxitos años 80", "80s hits"), VibePlan.parse("años 80").lists)
        assertEquals(listOf("música alegre", "alegre", "feel good music"), VibePlan.parse("alegre").lists)
        assertEquals(listOf("música para correr", "para correr", "running music"), VibePlan.parse("para correr").lists)
        // Música de aquí: nada en inglés
        assertTrue(VibePlan.parse("rock español años 80").lists.none { "80s" in it || "hits" in it })
        assertEquals(setOf("rock", "espanol"), VibePlan.parse("rock español años 80").words)
        assertTrue(VibePlan.parse("  ").lists.isEmpty())
    }

    @Test fun se_fia_de_las_listas_que_encajan() {
        val p = VibePlan.parse("años 80")
        assertEquals(1.0, VibePlan.trust("Éxitos de los 80", p), 0.01); assertEquals(1.0, VibePlan.trust("80s Hits", p), 0.01)
        assertEquals(0.0, VibePlan.trust("Los 90 en español", p), 0.0)
        assertEquals(0.0, VibePlan.trust("Karaoke años 80", p), 0.0); assertEquals(0.0, VibePlan.trust("Infantiles años 80", p), 0.0)
        assertTrue(VibePlan.trust("70s 80s 90s", p) < 0.7); assertTrue(VibePlan.trust("Mi lista", p) < 0.5)
        assertTrue(VibePlan.trust("Canciones infantiles", VibePlan.parse("infantil")) > 0.9)
        assertTrue(VibePlan.trust("Running Motivation", VibePlan.parse("para correr")) > 0.9)
    }

    @Test fun la_misma_cancion_en_dos_discos_es_una() {
        assertEquals(VibePlan.songKey("Africa", "TOTO"), VibePlan.songKey("Africa (Remastered 2018)", "Toto"))
        assertEquals(VibePlan.songKey("Take on Me", "a-ha"), VibePlan.songKey("Take On Me - 2015 Remastered", "A-Ha"))
        assertEquals(VibePlan.songKey("Bailando", "Enrique Iglesias"), VibePlan.songKey("Bailando (feat. Gente De Zona)", "Enrique Iglesias, Descemer Bueno"))
        assertNotEquals(VibePlan.songKey("Hello", "Adele"), VibePlan.songKey("Hello", "Lionel Richie"))
    }

    @Test fun manda_lo_que_esta_en_varias_listas() {
        val c = VibePlan.merge(listOf(1.0 to listOf(s("Rara", "X"), s("Africa", "Toto", false)), 1.0 to listOf(s("Africa (Remastered)", "TOTO"), s("Otra", "Y")), 0.0 to listOf(s("Karaoke", "Z"))))
        assertEquals(3, c.size); val a = c.first { "Africa" in it.song.title }
        assertEquals(2.0, a.votes, 0.001); assertTrue("se queda la de estudio", a.song.studio)
        assertEquals("Africa", c.maxBy { VibePlan.score(it, VibePlan.Taste()) }.song.title.take(6))
    }

    @Test fun varia_de_artista_y_no_repite() {
        val pool = VibePlan.merge(listOf(1.0 to (1..6).map { s("Q$it", "Queen") } + (1..6).map { s("M$it", "Madonna") } + (1..6).map { s("P$it", "Prince") }))
        val used = HashSet<String>(); val last = ArrayList<String>(); val r = java.util.Random(3)
        repeat(18) {
            val x = VibePlan.pick(pool, VibePlan.Taste(used = used, lastArtists = last.takeLast(5)), r::nextDouble)!!
            assertTrue(used.add(VibePlan.key(x))); last += VibePlan.artistKey(x.artist)
        }
        assertNull(VibePlan.pick(pool, VibePlan.Taste(used = used)))
        assertTrue("$last", last.take(12).zipWithNext().count { (a, b) -> a == b } <= 1)
    }

    @Test fun lo_que_no_gusta_y_lo_de_ayer_salen_menos() {
        val pool = VibePlan.merge(listOf(1.0 to listOf(s("A", "Malo"), s("B", "Bueno"), s("C", "Nuevo"))))
        val t = VibePlan.Taste(badArtists = setOf("malo"), recent = setOf(VibePlan.songKey("B", "Bueno")))
        assertEquals("C", pool.maxBy { VibePlan.score(it, t) }.song.title); assertEquals("A", pool.minBy { VibePlan.score(it, t) }.song.title)
    }

    private val names = listOf("1980s", "1990s", "Feel Good", "Chill", "Commute", "Energize", "Focus", "Party", "Romance", "Sad", "Sleep", "Workout", "Classical", "Dance & Electronic", "Decades",
        "Family", "Folk & Acoustic", "Hip-Hop", "Indie & Alternative", "Jazz", "Latin", "Metal", "Pop", "K-Pop", "R&B & Soul", "Reggae & Caribbean", "Rock")
    private fun sh(t: String) = VibePlan.shelves(names, VibePlan.parse(t)).map { it.name to it.whole }

    @Test fun reconoce_las_secciones_de_youtube_music() {
        assertEquals(listOf("1980s" to true, "Decades" to false), sh("años 80")); assertEquals(listOf("Feel Good" to true), sh("alegre"))
        assertEquals(listOf("Workout" to true), sh("para correr")); assertEquals(listOf("Workout" to true), sh("para salir a correr"))
        assertEquals(listOf("Rock" to true), sh("rock")); assertEquals(listOf("Pop" to true), sh("pop")); assertEquals(listOf("Dance & Electronic" to true), sh("electrónica"))
        assertEquals("el reggaeton no es reggae", listOf("Latin" to false), sh("reggaeton")); assertEquals(listOf("Family" to true), sh("infantil"))
        assertEquals(setOf("1980s" to false, "Decades" to false, "Rock" to false), sh("rock español años 80").toSet())
        assertTrue(sh("la movida madrileña").isEmpty()); assertTrue(VibePlan.shelves(emptyList(), VibePlan.parse("rock")).isEmpty())
    }

    @Test fun de_una_seccion_solo_valen_las_listas_que_encajan() {
        val p80 = VibePlan.parse("años 80"); val s80 = VibePlan.Shelf("1980s", true)
        assertTrue(VibePlan.official("'80s Party", p80, s80) >= 1.2); assertEquals("de otra década", 0.0, VibePlan.official("90s Rock", p80, s80), 0.0)
        assertTrue("más que una de la gente", VibePlan.official("80s Hits", p80, s80) > VibePlan.trust("80s Hits", p80))
        val pr = VibePlan.parse("rock español años 80"); val part = VibePlan.Shelf("1980s", false)
        assertEquals(0.0, VibePlan.official("80s Rock Anthems", pr, part), 0.0); assertTrue(VibePlan.official("Rock español de los 80", pr, part) > 1.4)
        val sa = VibePlan.parse("salsa"); assertEquals(0.0, VibePlan.official("Reggaeton Hits", sa, VibePlan.Shelf("Latin", false)), 0.0); assertTrue(VibePlan.official("Salsa Clásica", sa, VibePlan.Shelf("Latin", false)) > 1.4)
        // Para correr, primero las que lo dicen
        val pc = VibePlan.parse("para correr"); val w = VibePlan.Shelf("Workout", true)
        assertTrue(VibePlan.official("Running Motivation", pc, w) > VibePlan.official("Gym Beast Mode", pc, w)); assertTrue(VibePlan.official("Gym Beast Mode", pc, w) > 1.0)
        assertTrue("pop inglés para «pop español»", VibePlan.trust("80s Pop", VibePlan.parse("pop español años 80")) < 0.4)
        assertTrue(VibePlan.trust("Spanish Pop 80s", VibePlan.parse("pop español años 80")) > 0.9)
        assertTrue(VibePlan.official("Kids Party", VibePlan.parse("infantil"), VibePlan.Shelf("Family", true)) > 1.0)
        assertTrue(VibePlan.official("Christmas Classics", VibePlan.parse("navidad"), VibePlan.Shelf("Christmas", true)) > 1.0)
    }
}
