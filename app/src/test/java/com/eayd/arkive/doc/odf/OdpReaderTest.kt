package com.eayd.arkive.doc.odf

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.DocTestPages
import com.eayd.arkive.doc.DocumentLoader
import com.eayd.arkive.doc.TestFonts
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test

class OdpReaderTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun fonts() = TestFonts.install()

        private const val NS = "xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\" " +
            "xmlns:style=\"urn:oasis:names:tc:opendocument:xmlns:style:1.0\" " +
            "xmlns:text=\"urn:oasis:names:tc:opendocument:xmlns:text:1.0\" " +
            "xmlns:draw=\"urn:oasis:names:tc:opendocument:xmlns:drawing:1.0\" " +
            "xmlns:fo=\"urn:oasis:names:tc:opendocument:xmlns:xsl-fo-compatible:1.0\" " +
            "xmlns:xlink=\"http://www.w3.org/1999/xlink\" " +
            "xmlns:svg=\"urn:oasis:names:tc:opendocument:xmlns:svg-compatible:1.0\" " +
            "xmlns:presentation=\"urn:oasis:names:tc:opendocument:xmlns:presentation:1.0\""
    }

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
    fun slidesTextTablesChartsAndShapes() {
        val doc = DocumentLoader.load(res("/doc/slides/sunum.odp"))
        assertEquals("odp", doc.format)
        assertFalse(doc.incomplete)
        val pages = doc.pages
        assertEquals(5, pages.size)
        assertEquals(720f, pages[0].width, 1f)
        assertEquals(540f, pages[0].height, 1f)
        val first = DocTestPages.allText(pages.subList(0, 1))
        for (s in listOf("Arkive sunum testi", "Birinci madde", "İkinci madde")) assertTrue(s, first.contains(s))
        val table = DocTestPages.allText(pages.subList(1, 2))
        for (r in 0..2) for (c in 0..2) assertTrue(table.contains("H$r$c"))
        assertTrue(DocTestPages.allText(pages.subList(2, 3)).contains("Sütun grafiği"))
        assertTrue(DocTestPages.images(pages[2]).isNotEmpty())
        assertTrue(DocTestPages.images(pages[3]).isNotEmpty())
        assertTrue(DocTestPages.allText(pages.subList(4, 5)).contains("Yeşil kutu"))
        assertEquals(1, DocTestPages.images(pages[4]).size)
        assertTrue(shapes(pages[4]).any { (it.fill as? SolidFill)?.color == 0xFFC02020.toInt() })
    }

    @Test
    fun encryptedPresentationAsksForPassword() {
        val bytes = res("/doc/slides/parolali.odp")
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

    /**
     * Resimli madde imleri satırın ortasında çizilir; ilk paragrafın üst boşluğu LibreOffice gibi yok sayılır;
     * özel şeklin geometrisi ve dolgusu okunur.
     */
    @Test
    fun pictureBulletsSpacingAndCustomShape() {
        val content = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-content $NS office:version="1.3">
<office:automatic-styles>
<style:style style:name="gr1" style:family="graphic"><style:graphic-properties draw:fill="solid" draw:fill-color="#c02020" draw:stroke="none"/></style:style>
<style:style style:name="gr2" style:family="graphic"><style:graphic-properties draw:fill="none" draw:stroke="none" fo:padding-top="0cm" fo:padding-left="0cm"/></style:style>
<style:style style:name="P1" style:family="paragraph"><style:paragraph-properties fo:margin-top="1cm"/><style:text-properties fo:font-size="18pt"/></style:style>
<text:list-style style:name="L1"><text:list-level-style-image text:level="1" xlink:href="Pictures/b.png"><style:list-level-properties text:min-label-width="0.6cm" fo:width="0.4cm" fo:height="0.4cm"/></text:list-level-style-image></text:list-style>
</office:automatic-styles>
<office:body><office:presentation><draw:page draw:name="page1" draw:master-page-name="Default">
<draw:frame draw:style-name="gr2" svg:x="2cm" svg:y="2cm" svg:width="20cm" svg:height="8cm"><draw:text-box>
<text:list text:style-name="L1"><text:list-item><text:p text:style-name="P1">Bir</text:p></text:list-item><text:list-item><text:p text:style-name="P1">İki</text:p></text:list-item></text:list>
</draw:text-box></draw:frame>
<draw:custom-shape draw:style-name="gr1" svg:x="2cm" svg:y="12cm" svg:width="4cm" svg:height="2cm"><draw:enhanced-geometry svg:viewBox="0 0 21600 21600" draw:type="ellipse" draw:enhanced-path="U 10800 10800 10800 10800 0 360 Z N"/></draw:custom-shape>
</draw:page></office:presentation></office:body></office:document-content>"""
        val styles = """<?xml version="1.0" encoding="UTF-8"?>
<office:document-styles $NS office:version="1.3">
<office:automatic-styles><style:page-layout style:name="PM1"><style:page-layout-properties fo:page-width="28cm" fo:page-height="15.75cm"/></style:page-layout></office:automatic-styles>
<office:master-styles><style:master-page style:name="Default" style:page-layout-name="PM1"/></office:master-styles>
</office:document-styles>"""
        val image = BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB)
        val png = ByteArrayOutputStream().also { ImageIO.write(image, "png", it) }.toByteArray()
        val doc = DocumentLoader.load(
            zip(
                listOf(
                    "mimetype" to "application/vnd.oasis.opendocument.presentation".toByteArray(),
                    "content.xml" to content.toByteArray(),
                    "styles.xml" to styles.toByteArray(),
                    "Pictures/b.png" to png,
                ),
            ),
        )
        assertEquals("odp", doc.format)
        val page = doc.pages.single()
        assertEquals(28f / 2.54f * 72f, page.width, 1f)
        val bullets = DocTestPages.images(page)
        assertEquals(2, bullets.size)
        assertEquals(0.4f / 2.54f * 72f, bullets[0].rect.height, 0.5f)
        val texts = DocTestPages.texts(page)
        val bir = texts.first { it.text.startsWith("Bir") }
        val iki = texts.first { it.text.startsWith("İki") }
        val frameTop = 2f / 2.54f * 72f
        assertTrue("ilk paragrafın üst boşluğu: ${bir.baseline - frameTop}", bir.baseline - frameTop < 24f)
        assertTrue("paragraf arası: ${iki.baseline - bir.baseline}", iki.baseline - bir.baseline > 28f + 18f)
        assertTrue(shapes(page).any { (it.fill as? SolidFill)?.color == 0xFFC02020.toInt() })
    }

    private fun zip(entries: List<Pair<String, ByteArray>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, data) in entries) {
                val e = ZipEntry(name)
                if (name == "mimetype") {
                    e.method = ZipEntry.STORED
                    e.size = data.size.toLong()
                    e.compressedSize = data.size.toLong()
                    e.crc = CRC32().apply { update(data) }.value
                }
                z.putNextEntry(e)
                z.write(data)
                z.closeEntry()
            }
        }
        return out.toByteArray()
    }
}
