package com.jose.yotuve

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class YtVisitTest {
    @Test fun identificador() {
        assertEquals("CgtABCDEFGH%3D%3D", YtVisit.parseId("""x({"A":1,"VISITOR_DATA":"CgtABCDEFGH%3D%3D","B":2})"""))
        assertEquals("CgtABCDEFGH==", YtVisit.parseId("""{"visitorData":"CgtABCDEFGH\u003d\u003d"}""".replace("==", "\\u003d\\u003d")))
        assertNull(YtVisit.parseId("<html></html>"))
    }

    @Test fun cookies() = assertEquals("YSC=abc; VISITOR_INFO1_LIVE=x_y", YtVisit.parseCookies(listOf(
        "YSC=abc; Domain=.youtube.com; Path=/; Secure", "VISITOR_INFO1_LIVE=x_y; Expires=Sun, 01 Jan 2028 00:00:00 GMT",
        "VIEJA=1; Max-Age=0; Path=/", "VACIA=; Path=/", "SOCS=CAA; Path=/")))
}
