package com.eayd.arkive.doc.sheet

import com.eayd.arkive.i18n.AppLanguage
import com.eayd.arkive.i18n.Lang
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class NumberFormatTest {

    @After
    fun restore() {
        Lang.app = AppLanguage.Turkish
    }

    private fun f(v: Double, code: String?, date1904: Boolean = false) = NumberFormat.format(v, code, date1904).text

    @Test
    fun general() {
        assertEquals("1234,5", f(1234.5, "General"))
        assertEquals("0,3", f(0.1 + 0.2, null))
        assertEquals("1E+12", f(1e12, "General"))
        assertEquals("-7", f(-7.0, ""))
        assertEquals("12 kg", f(12.0, "General\" kg\""))
    }

    @Test
    fun numbers() {
        assertEquals("3,14", f(3.14159, "0.00"))
        assertEquals("1.234.567", f(1234567.0, "#,##0"))
        assertEquals("26%", f(0.256, "0%"))
        assertEquals("1,23E+04", f(12345.0, "0.00E+00"))
        assertEquals("1.234,6", f(1234567.0, "#,##0.0,"))
        assertEquals("-2,3", f(-2.25, "0.0"))
        assertEquals("(1.234)", f(-1234.0, "#,##0;(#,##0)"))
        assertEquals("-", f(0.0, "0;-0;\"-\""))
        assertEquals("1.234,50 ₺", f(1234.5, "#,##0.00 [$₺-41F]"))
        assertEquals("007", f(7.0, "000"))
        assertEquals(",5", f(0.5, "#.#"))
    }

    @Test
    fun fractions() {
        assertEquals("1 1/2", f(1.5, "# ?/?"))
        assertEquals("3/4", f(0.75, "?/?"))
        assertEquals("3/2", f(1.5, "?/?"))
        assertEquals("2 3/8", f(2.375, "# ?/8"))
        assertEquals("1 25/100", f(1.25, "# ??/100"))
        assertEquals("-1 1/20", f(-1.05, "# ?/??"))
        assertEquals("(3/4)", f(-0.75, "?/?;(?/?)"))
    }

    @Test
    fun conditionsAndColors() {
        assertEquals("büyük", f(150.0, "[>=100]\"büyük\";\"küçük\""))
        assertEquals("küçük", f(5.0, "[>=100]\"büyük\";\"küçük\""))
        assertEquals(0xFFFF0000.toInt(), NumberFormat.format(-3.0, "0;[Red]0").color)
        assertEquals("3", f(-3.0, "0;[Red]0"))
    }

    @Test
    fun dates() {
        assertEquals("15.03.2023", f(45000.0, "dd.mm.yyyy"))
        assertEquals("15.03.2023", f(45000.0, NumberFormat.builtin(14)))
        assertEquals("36:00", f(1.5, "[h]:mm"))
        assertEquals("12:30:15", f(0.5210069444, "hh:mm:ss"))
        assertEquals("1904-01-01", f(0.0, "yyyy-mm-dd", date1904 = true))
        assertEquals("29.02.1900", f(60.0, "dd.mm.yyyy"))
        assertEquals("01.03.1900", f(61.0, "dd.mm.yyyy"))
        assertEquals("01.01.1900", f(1.0, "dd.mm.yyyy"))
        assertEquals("00:01:30,5", f(90.5 / 86400, "hh:mm:ss.0"))
        assertEquals("Mart", f(45000.0, "mmmm"))
        assertArrayEquals(intArrayOf(2023, 3, 15, 3), NumberFormat.civil(45000, false))
        assertEquals(true, NumberFormat.isDate("d-mmm-yy"))
        assertEquals(false, NumberFormat.isDate("#,##0"))
    }

    @Test
    fun englishAndLocaleCodes() {
        Lang.app = AppLanguage.English
        assertEquals("1,234.50", f(1234.5, "#,##0.00"))
        assertEquals("15 Mar 2023", f(45000.0, "d mmm yyyy"))
        assertEquals("6:00 PM", f(0.75, "h:mm AM/PM"))
        assertEquals("3/15/2023", f(45000.0, NumberFormat.builtin(14)))
        Lang.app = AppLanguage.Turkish
        assertEquals("15 March 2023", f(45000.0, "[$-409]d mmmm yyyy"))
    }

    @Test
    fun text() {
        assertEquals("xabc", NumberFormat.formatText("abc", "\"x\"@").text)
        assertEquals("abc", NumberFormat.formatText("abc", "0.00").text)
        assertEquals("[abc]", NumberFormat.formatText("abc", "0;0;0;\"[\"@\"]\"").text)
    }
}
