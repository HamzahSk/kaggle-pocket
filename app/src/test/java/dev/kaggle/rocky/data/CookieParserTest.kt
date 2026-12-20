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
}
