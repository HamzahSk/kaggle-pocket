package dev.kaggle.rocky.util

import java.time.Instant
import java.time.temporal.ChronoUnit
import org.junit.Assert.assertEquals
import org.junit.Test

class FormatTest {

    @Test
    fun `relative time handles recent and old timestamps`() {
        val now = Instant.now()
        assertEquals("baru saja", relativeTime(now.minus(10, ChronoUnit.SECONDS).toString()))
        assertEquals("5 menit lalu", relativeTime(now.minus(5, ChronoUnit.MINUTES).toString()))
        assertEquals("2 jam lalu", relativeTime(now.minus(2, ChronoUnit.HOURS).toString()))
        assertEquals("3 hari lalu", relativeTime(now.minus(3, ChronoUnit.DAYS).toString()))
        assertEquals("—", relativeTime(null))
        assertEquals("—", relativeTime("bukan tanggal"))
    }

    @Test
    fun `relative time also accepts kaggle style timestamps without zone`() {
        val formatted = relativeTime("2020-01-01 10:00:00.000000")
        assertEquals("tahun lalu", formatted.substringAfter(' '))
    }

    @Test
    fun `formats bytes and counts`() {
        assertEquals("0 B", formatBytes(0))
        assertEquals("512 B", formatBytes(512))
        assertEquals("1.5 KB", formatBytes(1536))
        assertEquals("2.0 MB", formatBytes(2L * 1024 * 1024))
        assertEquals("42", formatCount(42))
        assertEquals("1.2k", formatCount(1234))
        assertEquals("2.5M", formatCount(2_500_000))
    }

    @Test
    fun `human readable language and kernel type`() {
        assertEquals("Python", humanLanguage("python"))
        assertEquals("R", humanLanguage("r"))
        assertEquals("Notebook", humanKernelType("notebook"))
        assertEquals("Script", humanKernelType("script"))
    }
}
