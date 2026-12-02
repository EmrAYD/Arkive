package com.eayd.arkive.doc.ppt

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.DocTestPages
import com.eayd.arkive.doc.DocumentLoader
import com.eayd.arkive.doc.TestFonts
import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test

class PptReaderTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun fonts() = TestFonts.install()
    }

    private fun res(path: String): ByteArray = javaClass.getResourceAsStream(path)!!.use { it.readBytes() }

    @Test
    fun slidesTextTablesAndPictures() {
        val doc = DocumentLoader.load(res("/doc/slides/sunum.ppt"))
        assertEquals("ppt", doc.format)
        val pages = doc.pages
        assertEquals(5, pages.size)
        assertEquals(720f, pages[0].width, 0.5f)
        assertEquals(540f, pages[0].height, 0.5f)
        val first = DocTestPages.allText(pages.subList(0, 1))
        for (s in listOf("Arkive sunum testi", "Birinci madde", "İkinci madde")) assertTrue(s, first.contains(s))
        val table = DocTestPages.allText(pages.subList(1, 2))
        for (r in 0..2) for (c in 0..2) assertTrue(table.contains("H$r$c"))
        assertTrue(DocTestPages.allText(pages.subList(2, 3)).contains("Sütun grafiği"))
        assertTrue(DocTestPages.images(pages[2]).isNotEmpty())
        assertTrue(DocTestPages.images(pages[4]).isNotEmpty())
    }

    @Test
    fun encryptedPresentationAsksForPassword() {
        val bytes = res("/doc/slides/parolali.ppt")
        try {
            DocumentLoader.load(bytes)
            fail("parola sorulmalı")
        } catch (e: DocPasswordException) {
            assertFalse(e.wrong)
        }
        try {
            DocumentLoader.load(bytes, "yanlis")
            fail("yanlış parola kabul edilmemeli")
        } catch (e: DocPasswordException) {
            assertTrue(e.wrong)
        }
        val pages = DocumentLoader.load(bytes, "parola123").pages
        assertEquals(5, pages.size)
        assertTrue(DocTestPages.allText(pages).contains("Arkive sunum testi"))
        assertTrue(DocTestPages.images(pages[4]).isNotEmpty())
    }

    /** StyleTextProp9Atom: resimli madde imi ve numara; TextCFException9'un 4 baytlık pp10 alanı atlanır. */
    @Test
    fun pp9EntriesWithPictureBulletsAndNumbers() {
        val out = ByteArrayOutputStream()
        fun i32(v: Int) = repeat(4) { out.write((v ushr (8 * it)) and 0xFF) }
        fun i16(v: Int) = repeat(2) { out.write((v ushr (8 * it)) and 0xFF) }
        i32((1 shl 23) or (1 shl 25)); i16(0); i16(0)
        i32(1 shl 20); i32(0)
        i32(0)
        i32((1 shl 23) or (1 shl 25)); i16(2); i16(0)
        i32(1 shl 20); i32(1)
        i32(0)
        i32((1 shl 25) or (1 shl 24)); i16(1); i16(3); i16(5)
        i32(0)
        i32(0)
        val bytes = out.toByteArray()
        val list = TextBlock.numbering(PRecord(bytes, 0, 0, 0x0FAC, 0, bytes.size))
        assertEquals(3, list.size)
        assertEquals(0, list[0].picture)
        assertNull(list[0].number)
        assertEquals(2, list[1].picture)
        assertEquals(3 to 5, list[2].number)
        assertNull(list[2].picture)
    }
}
