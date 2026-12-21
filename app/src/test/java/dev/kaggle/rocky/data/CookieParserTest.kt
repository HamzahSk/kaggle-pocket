package dev.kaggle.rocky.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CookieParserTest {

    @Test
    fun `strips capitalized Cookie prefix and decodes xsrf token`() {
        val parsed = CookieParser.parse(
            "Cookie: __Host-KAGGLEID=abc123; XSRF-TOKEN=tok%2Bval%3D%3D; GCLB=xyz"
        )
        assertNotNull(parsed)
        assertEquals("__Host-KAGGLEID=abc123; XSRF-TOKEN=tok%2Bval%3D%3D; GCLB=xyz", parsed!!.cookieHeader)
        assertEquals("tok+val==", parsed.xsrfToken)
    }

    @Test
    fun `handles multiline input and trailing semicolons without control chars`() {
        val parsed = CookieParser.parse(
            "cookie: __Host-KAGGLEID=abc;\r\n  XSRF-TOKEN=rawtoken;\t\n\nempty=;"
        )
        assertNotNull(parsed)
        assertEquals("__Host-KAGGLEID=abc; XSRF-TOKEN=rawtoken", parsed!!.cookieHeader)
        assertEquals("rawtoken", parsed.xsrfToken)
    }

    @Test
    fun `rejects input missing __Host-KAGGLEID`() {
        assertNull(CookieParser.parse("XSRF-TOKEN=abc; GCLB=xyz"))
        assertNull(CookieParser.parse("   "))
    }

    @Test
    fun `decodeXsrf leaves plain or malformed percent values intact`() {
        assertEquals("plain-token", CookieParser.decodeXsrf("plain-token"))
        assertEquals("bad%ZZvalue", CookieParser.decodeXsrf("bad%ZZvalue"))
    }

    @Test
    fun `extracts only cookie lines from pasted HTTP2 request headers`() {
        val pasted = """
            :method: POST
            :authority: www.kaggle.com
            sec-ch-ua: "Not=A?Brand";v="99", "Chromium";v="151"
            x-xsrf-token: ignored
            cookie: ka_sessionid=sess123
            cookie: __Host-KAGGLEID=kid456
            cookie: XSRF-TOKEN=tok%3D%3D
            priority: u=1, i
        """.trimIndent()
        val parsed = CookieParser.parse(pasted)
        assertNotNull(parsed)
        assertEquals(
            "ka_sessionid=sess123; __Host-KAGGLEID=kid456; XSRF-TOKEN=tok%3D%3D",
            parsed!!.cookieHeader,
        )
        assertEquals("tok==", parsed.xsrfToken)
    }
}
