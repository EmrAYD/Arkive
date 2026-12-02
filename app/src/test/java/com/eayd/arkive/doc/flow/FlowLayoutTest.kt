package com.eayd.arkive.doc.flow

import com.eayd.arkive.doc.DocTestPages
import com.eayd.arkive.doc.TestFonts
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.page.Page
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

class FlowLayoutTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun fonts() = TestFonts.install()
    }

    private val run get() = RunStyle(FontBook.current.resolve("Calibri"), 11f)

    private fun para(text: String, style: ParaStyle = ParaStyle(), frame: FrameSpec? = null) =
        Paragraph(listOf(TextInline(text, run)), style, run, frame = frame)

    private fun layout(vararg blocks: Block, setup: PageSetup = PageSetup()): List<Page> =
        Paginator(FlowDoc(listOf(Section(setup, blocks.toList())))).layout()

    private val words = List(2500) { i -> listOf("kelime", "satır", "paragraf", "uzun", "metin")[i % 5] }.joinToString(" ")

    @Test
    fun longParagraphFlowsOverPagesInsideMargins() {
        val pages = layout(para(words, ParaStyle(align = Align.Justify)))
        assertTrue(pages.size >= 3)
        for (p in pages) {
            for (t in DocTestPages.texts(p)) {
                assertTrue(t.left >= 72f - 0.5f)
                assertTrue(t.right <= 595.3f - 72f + 0.5f)
                assertTrue(t.baseline in 72f..841.9f - 72f + 1f)
            }
        }
        val all = pages.flatMap { DocTestPages.texts(it) }.joinToString(" ") { it.text }
        assertEquals(words.split(' ').size, all.split(' ').filter { it.isNotEmpty() }.size)
    }

    @Test
    fun justifiedLinesExceptTheLastFillTheWidth() {
        val pages = layout(para(words.take(2000), ParaStyle(align = Align.Justify)))
        val lines = DocTestPages.texts(pages[0])
        for (l in lines.dropLast(1)) assertEquals(595.3f - 72f, l.right, 0.6f)
        assertTrue(lines.last().right < 595.3f - 72f - 5f || lines.size == 1)
        assertEquals(0f, lines.last().op.wordSpacing, 0f)
    }

    @Test
    fun centeredAndRightAlignedParagraphs() {
        val pages = layout(para("Orta", ParaStyle(align = Align.Center)), para("Sağ", ParaStyle(align = Align.Right)))
        val texts = DocTestPages.texts(pages[0])
        assertEquals(595.3f / 2f, texts.first { it.text == "Orta" }.center, 0.6f)
        assertEquals(595.3f - 72f, texts.first { it.text == "Sağ" }.right, 0.6f)
    }

    @Test
    fun tableRowsSplitAcrossPages() {
        val cellText = List(400) { "hücre" }.joinToString(" ")
        val row = Row(listOf(Cell(listOf(para(cellText))), Cell(listOf(para("kısa")))))
        val table = Table(List(6) { row }, floatArrayOf(300f, 150f))
        val pages = layout(table)
        assertTrue(pages.size >= 2)
        val count = pages.sumOf { p -> DocTestPages.texts(p).sumOf { t -> t.text.split(' ').count { it == "hücre" } } }
        assertEquals(6 * 400, count)
    }

    @Test
    fun pageBreakAndManyPagesStayBounded() {
        val blocks = List(50) { para("Bölüm $it", ParaStyle(pageBreakBefore = it > 0)) }
        val pages = layout(*blocks.toTypedArray())
        assertEquals(50, pages.size)
        assertEquals("Bölüm 49", DocTestPages.texts(pages[49]).single().text)
    }

    @Test
    fun framedParagraphIsPlacedAtItsPosition() {
        val frame = FrameSpec(HRel.Page, PosAlign.None, 400f, VRel.Page, PosAlign.None, 700f, 120f, 0f, false, Wrap.Square, 0f, 0f)
        val blocks = Frames.apply(listOf(para("Çerçeve", frame = frame), para("Gövde")), 595.3f - 144f)
        val pages = layout(*blocks.toTypedArray())
        val texts = DocTestPages.texts(pages[0])
        val framed = texts.first { it.text == "Çerçeve" }
        val body = texts.first { it.text == "Gövde" }
        assertEquals(400f, framed.left, 1f)
        assertTrue(framed.baseline > 700f)
        assertEquals(72f, body.left, 0.6f)
        assertTrue(body.baseline < 120f)
    }
}
