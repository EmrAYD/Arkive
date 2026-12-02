package com.eayd.arkive.doc.pptx

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.DocTestPages
import com.eayd.arkive.doc.DocumentLoader
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PptxReaderTest {

    private fun res(path: String): ByteArray = javaClass.getResourceAsStream(path)!!.use { it.readBytes() }

    private fun shapes(page: Page): List<ShapeOp> {
        val out = ArrayList<ShapeOp>()
        fun walk(op: Op) {
            when (op) {
                is Group -> op.children.forEach { walk(it) }
                is ShapeOp -> out.add(op)
                else -> Unit
            }
        }
        walk(page.content)
        return out
    }

    @Test
    fun slidesTextTablesChartsAndPictures() {
        val doc = DocumentLoader.load(res("/doc/slides/sunum.pptx"))
        assertEquals("pptx", doc.format)
        assertFalse(doc.incomplete)
        val pages = doc.pages
        assertEquals(5, pages.size)
        assertEquals(720f, pages[0].width, 0.5f)
        assertEquals(540f, pages[0].height, 0.5f)
        val first = DocTestPages.allText(pages.subList(0, 1))
        assertTrue(first.contains("Arkive sunum testi"))
        assertTrue(first.contains("Birinci madde"))
        assertTrue(first.contains("İkinci madde"))
        val table = DocTestPages.allText(pages.subList(1, 2))
        for (r in 0..2) for (c in 0..2) assertTrue(table.contains("H$r$c"))
        val chart = DocTestPages.allText(pages.subList(2, 3))
        for (s in listOf("Aylık özet", "Ocak", "Şubat", "Mart", "Gelir", "Gider", "30")) assertTrue(s, chart.contains(s))
        val accent1 = 0xFF4F81BD.toInt()
        val bars = shapes(pages[2]).count { (it.fill as? SolidFill)?.color == accent1 }
        assertTrue("sütunlar ve gösterge: $bars", bars >= 4)
        val pie = DocTestPages.allText(pages.subList(3, 4))
        for (s in listOf("50%", "30%", "20%")) assertTrue(s, pie.contains(s))
        assertTrue(DocTestPages.allText(pages.subList(4, 5)).contains("Yeşil kutu"))
        assertEquals(1, DocTestPages.images(pages[4]).size)
        assertTrue(shapes(pages[4]).any { (it.fill as? SolidFill)?.color == 0xFFC02020.toInt() })
    }

    @Test
    fun encryptedPresentationAsksForPassword() {
        val bytes = res("/doc/slides/parolali.pptx")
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
        assertEquals(5, DocumentLoader.load(bytes, "parola123").pages.size)
    }

    @Test
    fun wordChartIsDrawn() {
        val doc = DocumentLoader.load(res("/doc/flow/grafik.docx"))
        assertFalse(doc.incomplete)
        val text = DocTestPages.allText(doc.pages)
        for (s in listOf("Grafik aşağıda:", "Aylık özet", "Ocak", "Gider", "Grafikten sonra metin.")) assertTrue(s, text.contains(s))
    }
}
