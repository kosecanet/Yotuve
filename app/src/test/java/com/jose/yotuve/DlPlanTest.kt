package com.jose.yotuve

import org.junit.Assert.*
import org.junit.Test

class DlPlanTest {
    private fun u(itag: Int, clen: Long) = "https://rr1---sn.googlevideo.com/videoplayback?itag=$itag&clen=$clen&dur=200.5&n=1"
    private val full = Streams("v", "a", "t", listOf(VFormat(144, u(160, 1)), VFormat(360, u(134, 5_000_000)), VFormat(720, u(136, 20_000_000)), VFormat(1080, u(137, 40_000_000))),
        audios = listOf(AFormat("m4a", 49, u(139, 1_200_000)), AFormat("m4a", 129, u(140, 3_200_000)), AFormat("webm", 58, u(249, 1)), AFormat("webm", 141, u(251, 3_500_000))))
    private val basic = Streams("https://x/videoplayback?itag=18&clen=9000000", null, "t")

    @Test fun ofrece_calidades_con_su_tamano() {
        val a = DlPlan.audio(full, 200)
        assertEquals(listOf("m4a", "opus", "mp3-320", "mp3-192", "m4a-low"), a.map { it.key })
        assertEquals(3_200_000L, a[0].size); assertEquals(3_500_000L, a[1].size); assertEquals(8_000_000L, a[2].size)
        val v = DlPlan.video(full)
        assertEquals(listOf("v1080", "v720", "v360"), v.map { it.key }); assertEquals(23_200_000L, v[1].size)
        assertEquals(listOf("v360"), DlPlan.video(basic).map { it.key })
        assertTrue(DlPlan.audio(null, null).all { it.size == null })
    }

    @Test fun elige_la_pista_que_toca() {
        assertEquals(129, DlPlan.pick("m4a", full)!!.audio!!.kbps)
        assertEquals("opus", DlPlan.pick("opus", full)!!.ext)
        DlPlan.pick("mp3-320", full)!!.let { assertEquals("webm", it.audio!!.ext); assertEquals(listOf("-x", "--audio-format", "mp3", "--audio-quality", "320K"), it.args) }
        assertEquals(49, DlPlan.pick("m4a-low", full)!!.audio!!.kbps)
        assertEquals(720, DlPlan.pick("v720", full)!!.video!!.height)
        assertEquals("solo hay hasta 1080", 1080, DlPlan.pick("v2160", full)!!.video!!.height)
    }

    @Test fun sin_pistas_separadas_pide_otros_enlaces_y_al_final_vale_lo_que_haya() {
        assertNull(DlPlan.pick("m4a", basic)); assertNull(DlPlan.pick("v720", basic))
        DlPlan.pick("mp3-192", basic, any = true)!!.let { assertNull(it.audio); assertEquals("mp3", it.ext) }
        assertEquals("mp4", DlPlan.pick("v720", basic, any = true)!!.ext)
        // Sin Opus, no se recomprime: se guarda la original
        assertEquals("m4a", DlPlan.pick("opus", full.copy(audios = full.audios.filter { it.ext == "m4a" }))!!.ext)
    }

    @Test fun nombres_de_fichero() {
        assertEquals("AC DC - Back in Black.m4a", DlPlan.fileName("Back in Black", "AC/DC", "m4a", "m4a"))
        assertEquals("Queen - Bohemian Rhapsody.mp3", DlPlan.fileName("Queen - Bohemian Rhapsody", "Queen", "mp3-320", "mp3"))
        assertEquals("¿Qué es Sí.mp3", DlPlan.fileName("¿Qué es: \"Sí\"?", "", "mp3-192", "mp3"))
        assertEquals("Un vídeo (720p).mp4", DlPlan.fileName("Un vídeo", "Canal", "v720", "mp4"))
        assertEquals("yotuve.m4a", DlPlan.fileName("...", " - Topic", "m4a", "m4a"))
        assertTrue(DlPlan.fileName("ñ".repeat(400), "a", "m4a", "m4a").toByteArray().size <= 200)
        DlPlan.fileName("😀".repeat(200), "", "m4a", "m4a").let { assertFalse(it.contains('?')); assertTrue(it.toByteArray().toString(Charsets.UTF_8) == it) }
    }

    @Test fun solo_acepta_calidades_conocidas() {
        assertTrue(DlPlan.valid("v720") && DlPlan.valid("mp3-320"))
        assertFalse(DlPlan.valid("v") || DlPlan.valid("mp3-320 --exec x") || DlPlan.valid("v72000") || DlPlan.valid(""))
    }

    @Test fun avance_con_dos_ficheros() {
        val p = DlPlan.Progress(2)
        p.line("[download] Destination: x.mp4"); assertEquals(0.45f, p.line("[download]  50.0% of 10.00MiB at 1MiB/s ETA 00:05"), 0.001f)
        p.line("[download] 100% of 10MiB"); p.line("[download] Destination: x.m4a")
        assertEquals(0.95f, p.line("[download]  50.0% of 1.00MiB"), 0.001f); assertFalse(p.making)
        p.line("[Merger] Merging formats"); assertTrue(p.making)
    }
}
