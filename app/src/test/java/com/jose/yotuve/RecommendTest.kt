package com.jose.yotuve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RecommendTest {
    private var n = 0
    private fun v(t: String, c: String, views: Long? = 50_000) = Video("v%010d".format(n++), t, c, 600, views, "")
    private fun seen(v: Video, s: Int = 300, days: Double? = null) = Recommend.Seen(v, s, days)

    private val history = listOf(
        v("La filtración de Anthropic Opus 5.6 revela un nivel de riesgo", "AI Revolution"), v("FILTRADO: Claude OPERA, ¿el nuevo Opus 5.6?", "IA Innova"),
        v("NOTICIAS IA: Model 7 de Anthropic", "Inteligencia Artificial"), v("El Pinganillo #35: RICHARD CARAPAZ", "Javier Ares"),
        v("80 años de historia, nos cuenta un ciclista", "Bici"))

    @Test fun losChistesNoEntranPorPalabrasCorrientes() {
        val p = Recommend.profile(history.mapIndexed { i, x -> seen(x, if (i == 3) 9000 else 300) }, emptyList())
        val jokes = listOf(v("LEO HARLEM cuenta el chiste que le pidieron repetir cuatro veces", "Torreznos Podcast", null),
            v("Álex Clavero y Quique Matilla: 25 años viviendo del humo", "Torreznos Podcast", null), v("Los mejores chistes", "Humor", 9_000_000))
        val good = listOf(v("Claude Opus 5.6 rompió la tabla", "Benjamín"), v("El nuevo Opus 5.6 es un salto", "Xavier"),
            v("Gemini, el nuevo modelo", "Inteligencia Artificial"), v("Carapaz ataca: Richard gana la etapa", "GCN"))
        val r = Recommend.rank(p, listOf(Recommend.Source("a", history[3].title, jokes + good.takeLast(1)), Recommend.Source("b", history[0].title, good.take(3))), emptySet(), 0)
        assertEquals(good.map { it.id }.toSet(), r.map { it.video.id }.toSet())
    }

    @Test fun loRecientePesaMasQueUnVideoLargoAntiguo() {
        val p = Recommend.profile(listOf(seen(history[0], 300, 1.0), seen(history[3], 9000, 60.0)), emptyList())
        assertEquals(history[0].id, p.seeds.first().id)
    }

    @Test fun siglasSiMayusculasNo() {
        assertTrue("ia" in Recommend.words("Noticias IA de hoy")); assertFalse("yo" in Recommend.words("¿YO? ¡NO ME LO CREO!"))
    }

    @Test fun sinNadaTuyoSoloUnPocoDeRelleno() {
        val p = Recommend.profile(listOf(seen(history[0])), emptyList())
        assertEquals(4, Recommend.rank(p, listOf(Recommend.Source("a", "", List(9) { v("Cosa $it", "Canal $it") })), emptySet(), 0).size)
    }
}
