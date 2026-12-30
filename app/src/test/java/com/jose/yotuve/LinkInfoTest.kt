package com.jose.yotuve

import org.junit.Assert.*
import org.junit.Test

class LinkInfoTest {
    private fun u(itag: Int, c: String, fexp: String, clen: Long = 1000, more: String = "") =
        "https://rr1---sn-x.googlevideo.com/videoplayback?expire=1&itag=$itag&c=$c&fexp=$fexp&clen=$clen&dur=60.1&sig=a%3D$more"

    @Test fun reconoceLaVisitaLimitada() {
        assertTrue(LinkInfo.limited(u(137, "VISIONOS", "51552689%2C52227522%2C51565116")))
        assertTrue(LinkInfo.limited(u(137, "VISIONOS", "52227522")))
        assertFalse(LinkInfo.limited(u(137, "VISIONOS", "51552689%2C51565116")))
        assertFalse(LinkInfo.limited(u(137, "VISIONOS", "152227522%2C522275221")))   // otro número que lo contiene
        assertFalse(LinkInfo.limited(u(137, "TVHTML5", "52227522")))
        assertTrue(LinkInfo.limited(u(137, "ANDROID_VR", "")))
        assertFalse(LinkInfo.limited("https://example.com/v.mp4"))
    }

    @Test fun mismoFicheroConOtroEnlace() {
        assertEquals(LinkInfo.file(u(137, "VISIONOS", "1")), LinkInfo.file(u(137, "TVHTML5", "2", more = "&n=zz")))
        assertNotEquals(LinkInfo.file(u(137, "VISIONOS", "1")), LinkInfo.file(u(137, "VISIONOS", "1", clen = 1001)))
        assertNull(LinkInfo.file("https://x/videoplayback?itag=18"))
    }

    @Test fun recogeTodosLosEnlaces() {
        val v = u(137, "VISIONOS", "1"); val a = u(140, "VISIONOS", "1", 50); val d = u(160, "VISIONOS", "1", 70)
        val st = Streams(v, a, "t", listOf(VFormat(1080, v)), dash = "<BaseURL>${d.replace("&", "&amp;")}</BaseURL>", audios = listOf(AFormat("m4a", 128, a)))
        assertEquals(setOf(v, a, d), LinkInfo.files(st).values.toSet())
        assertFalse(st.limited); assertTrue(st.copy(audio = u(140, "VISIONOS", "52227522")).limited)
    }
}
