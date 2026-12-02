package com.eayd.arkive.doc.xml

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NumbersTest {

    @Test
    fun parsesLikeKotlinWithoutRegex() {
        val samples = listOf(
            "0", "12", "-3.5", "+4", ".25", "1e3", "1.5E-2", " 7 ", "\t8\n", "NaN", "Infinity", "-Infinity",
            "", " ", "abc", "1,5", "12px", "--1", "e5", "0x1p3", "1.", "+.5",
        )
        for (s in samples) {
            assertEquals(s, s.toDoubleOrNull(), s.parseDoubleOrNull())
            assertEquals(s, s.toFloatOrNull(), s.parseFloatOrNull())
        }
    }

    @Test
    fun wordsAreRejectedWithoutTrying() {
        assertNull("auto".parseDoubleOrNull())
        assertNull("General".parseFloatOrNull())
    }
}
