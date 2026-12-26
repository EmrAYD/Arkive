package com.eayd.arkive.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ShortNameTest {

    @Test
    fun kisaAdDegismez() {
        assertEquals("“rapor.pdf”", shortenMiddle("“rapor.pdf”"))
        assertEquals("a".repeat(40), shortenMiddle("a".repeat(40)))
    }

    @Test
    fun uzunAdinBasiVeUzantisiKalir() {
        val short = shortenMiddle("“2026 yılı bitirme projesi son teslim raporu düzeltilmiş.docx”")
        assertEquals(40, short.length)
        assertTrue(short.startsWith("“2026 yılı bitirme"))
        assertTrue(short.endsWith("düzeltilmiş.docx”"))
    }

    @Test
    fun emojiOrtadanBolunmez() {
        for (max in 5..12) {
            val short = shortenMiddle("😀".repeat(20), max)
            assertTrue(short.length <= max)
            short.forEachIndexed { i, c ->
                if (c.isHighSurrogate()) assertTrue(short[i + 1].isLowSurrogate())
                if (c.isLowSurrogate()) assertTrue(short[i - 1].isHighSurrogate())
            }
            assertFalse(short.isEmpty())
        }
    }
}
