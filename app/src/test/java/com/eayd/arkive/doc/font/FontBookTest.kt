package com.eayd.arkive.doc.font

import com.eayd.arkive.doc.TestFonts
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class FontBookTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun fonts() = TestFonts.install()
    }

    private val book get() = FontBook.current

    @Test
    fun officeFontsMapToMetricCompatibleFaces() {
        assertEquals("Carlito-Regular", book.resolve("Calibri").id)
        assertEquals("Caladea-Bold", book.resolve("Cambria", bold = true).id)
        assertEquals("LiberationSans-Italic", book.resolve("Arial Tur", italic = true).id)
        assertEquals("LiberationSerif-BoldItalic", book.resolve("Times New Roman", bold = true, italic = true).id)
        assertEquals("LiberationMono-Regular", book.resolve("Courier New").id)
        assertEquals("LiberationSans-Regular", book.resolve("ArialMT").id)
        assertEquals("LiberationSerif-Regular", book.resolve("Georgia").id)
        assertEquals("LiberationSerif-Regular", book.resolve("Bilinmeyen Serif").id)
        assertEquals("LiberationMono-Regular", book.resolve("Fira Code").id)
        assertEquals("LiberationSans-Regular", book.resolve(null).id)
        assertEquals(1.13f, book.resolve("Verdana").widthScale)
        assertEquals("LiberationSans-Bold", book.resolve("Arial Black").id)
    }

    @Test
    fun lineHeightsMatchWord() {
        assertEquals(1.2207f, book.resolve("Calibri").lineHeight, 0.001f)
        assertEquals(1.1499f, book.resolve("Times New Roman").lineHeight, 0.001f)
        assertEquals(1.1499f, book.resolve("Arial").lineHeight, 0.001f)
        assertEquals(1.1328f, book.resolve("Courier New").lineHeight, 0.001f)
    }

    @Test
    fun advancesComeFromTheFont() {
        val arial = book.resolve("Arial")
        assertEquals(1366f / 2048f, arial.advance('A'.code), 1e-4f)
        assertEquals(569f / 2048f, arial.advance(' '.code), 1e-4f)
        val mono = book.resolve("Courier New")
        assertEquals(mono.advance('i'.code), mono.advance('W'.code), 1e-6f)
        assertTrue(arial.hasGlyph('ğ'.code) && arial.hasGlyph('İ'.code) && arial.hasGlyph('ş'.code))
        assertFalse(arial.hasGlyph(0x4E2D))
        assertEquals(1f, arial.advance(0x4E2D), 1e-6f)
        assertEquals(0f, arial.advance(0x200B), 1e-6f)
        val verdana = book.resolve("Verdana")
        assertEquals(arial.measure("Merhaba") * 1.13f, verdana.measure("Merhaba"), 1e-4f)
    }

    @Test
    fun symbolFontsBecomeUnicode() {
        assertEquals("•", SymbolFonts.map("Symbol", ""))
        assertEquals("§", SymbolFonts.map("Arial", "§"))
        assertEquals("▪", SymbolFonts.map("Wingdings", ""))
        assertEquals("✓", SymbolFonts.map("Wingdings", "ü"))
        assertEquals("➢", SymbolFonts.map("Wingdings", ""))
        assertEquals("αβγ", SymbolFonts.map("Symbol", "abg"))
    }
}
