package com.eayd.arkive.doc.flow

import org.junit.Assert.assertEquals
import org.junit.Test

class NumberFormatsTest {

    @Test
    fun wordFormats() {
        assertEquals("XIV", NumberFormats.word(14, "upperRoman"))
        assertEquals("cc", NumberFormats.word(29, "lowerLetter"))
        assertEquals("03", NumberFormats.word(3, "decimalZero"))
        assertEquals("⑤", NumberFormats.word(5, "decimalEnclosedCircle"))
        assertEquals("- 7 -", NumberFormats.word(7, "numberInDash"))
        assertEquals("21st", NumberFormats.word(21, "ordinal"))
        assertEquals("Twenty-three", NumberFormats.word(23, "cardinalText"))
        assertEquals("Twelfth", NumberFormats.word(12, "ordinalText"))
        assertEquals("‡", NumberFormats.word(3, "chicago"))
        assertEquals("**", NumberFormats.word(5, "chicago"))
        assertEquals("二十三", NumberFormats.word(23, "japaneseCounting"))
        assertEquals("טו", NumberFormats.word(15, "hebrew1"))
        assertEquals("в", NumberFormats.word(3, "russianLower"))
        assertEquals("", NumberFormats.word(3, "none"))
    }

    @Test
    fun rtfAndDocCodes() {
        assertEquals("upperRoman", NumberFormats.nfcName(1))
        assertEquals("decimalEnclosedCircle", NumberFormats.nfcName(18))
        assertEquals("numberInDash", NumberFormats.nfcName(48))
        assertEquals("none", NumberFormats.nfcName(255))
    }

    @Test
    fun odfFormats() {
        assertEquals("ab", NumberFormats.odf(28, "a"))
        assertEquals("BB", NumberFormats.odf(28, "A", letterSync = true))
        assertEquals("iv", NumberFormats.odf(4, "i"))
        assertEquals("③", NumberFormats.odf(3, "①, ②, ③, ..."))
        assertEquals("１２", NumberFormats.odf(12, "１, ２, ３, ..."))
        assertEquals("007", NumberFormats.odf(7, "001, 002, 003, ..."))
        assertEquals("𐳻𐳺", NumberFormats.odf(6, "𐳺, 𐳺𐳺, ..."))
        assertEquals("Аб", NumberFormats.odf(34, "А, Б, .., Аа, Аб, ... (ru)"))
        assertEquals("Бб", NumberFormats.odf(34, "А, Б, .., Аа, Бб, ... (ru)"))
        assertEquals("γ", NumberFormats.odf(3, "α, β, γ, ..."))
        assertEquals("٣", NumberFormats.odf(3, "١, ٢, ٣, ..."))
    }
}
