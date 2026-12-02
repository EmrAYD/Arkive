package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.DocTestPages
import com.eayd.arkive.doc.DocumentLoader
import com.eayd.arkive.doc.TestFonts
import com.eayd.arkive.doc.odf.OdfCrypto
import com.eayd.arkive.doc.odf.OdsReader
import com.eayd.arkive.doc.ole.OleFile
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test

class SheetReadersTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun fonts() = TestFonts.install()
    }

    private fun res(path: String): ByteArray = javaClass.getResourceAsStream(path)!!.use { it.readBytes() }

    private fun text(cell: Cell?): String? = when (val v = cell?.value) {
        is String -> v
        is RichText -> v.text
        else -> null
    }

    private fun number(cell: Cell?): Double = (cell?.value as Number).toDouble()

    /** Aynı kitabın tüm biçimlerde ortak içeriği: sayfa adları, değerler, biçimler, birleştirme ve not. */
    private fun assertBudget(book: Workbook, objects: Int) {
        assertEquals(listOf("Bütçe", "Notlar"), book.sheets.map { it.name })
        val sheet = book.sheets[0]
        assertEquals("Kalem", text(sheet.cell(0, 0)))
        assertEquals("Ulaşım", text(sheet.cell(3, 0)))
        assertEquals(12500.5, number(sheet.cell(1, 1)), 1e-9)
        assertEquals(23771.25, number(sheet.cell(5, 1)), 1e-9)
        val header = book.style(sheet.cell(0, 0)!!.style)
        assertTrue(header.font.bold)
        assertEquals(0xFFFFFF, header.font.color!! and 0xFFFFFF)
        assertEquals(0x1F4E79, (header.fill as CellFill.Solid).color and 0xFFFFFF)
        assertTrue(book.style(sheet.cell(2, 5)!!.style).font.italic)
        val rate = sheet.cell(1, 2)!!
        assertTrue(book.style(rate.style).format?.contains("%") == true || rate.text == "42.0%")
        assertTrue(sheet.merges.any { it.r1 == 7 && it.c1 == 0 && it.r2 == 7 && it.c2 == 3 })
        assertTrue(CellRange.key(1, 1) in sheet.comments)
        assertTrue("grafik ve resim", sheet.objects.size >= objects)
        assertEquals("İkinci sayfa", text(book.sheets[1].cell(0, 0)))
    }

    @Test
    fun xlsxReadsValuesStylesAndObjects() {
        val book = XlsxReader.read(OpcPackage.open(res("/doc/sheet/tablo.xlsx")))
        assertEquals("xlsx", book.format)
        assertBudget(book, objects = 2)
    }

    @Test
    fun xlsReadsValuesStylesAndObjects() {
        val book = XlsReader.read(OleFile(res("/doc/sheet/tablo.xls")), null)
        assertEquals("xls", book.format)
        assertBudget(book, objects = 2)
    }

    @Test
    fun odsReadsValuesStylesAndObjects() {
        val book = OdsReader.read(OpcPackage.open(res("/doc/sheet/tablo.ods")))
        assertEquals("ods", book.format)
        assertBudget(book, objects = 2)
        assertEquals("12,500.50", book.sheets[0].cell(1, 1)!!.text)
    }

    @Test
    fun spreadsheetMl2003IsRead() {
        val bytes = res("/doc/sheet/tablo.xml")
        assertTrue(XmlSpreadsheetReader.isXmlSpreadsheet(bytes))
        val book = XmlSpreadsheetReader.read(bytes)
        assertEquals(listOf("Bütçe", "Notlar"), book.sheets.map { it.name })
        val sheet = book.sheets[0]
        assertEquals(18900.5, number(sheet.cell(3, 1)), 1e-9)
        assertTrue(book.style(sheet.cell(0, 0)!!.style).font.bold)
        assertTrue(sheet.merges.any { it.r1 == 5 && it.c1 == 0 && it.r2 == 5 && it.c2 == 3 })
        assertTrue(CellRange.key(1, 1) in sheet.comments)
        assertEquals(90f, sheet.columns.first { 0 in it.first..it.last }.width!!, 1f)
    }

    @Test
    fun allFormatsBecomeContinuousSheetPages() {
        for (name in listOf("tablo.xlsx", "tablo.xls", "tablo.ods", "tablo.xml")) {
            val doc = DocumentLoader.load(res("/doc/sheet/$name"))
            assertTrue(name, doc.sheet)
            assertFalse(name, doc.incomplete)
            assertTrue(name, doc.pages.size >= 2)
            val all = DocTestPages.allText(doc.pages)
            for (s in listOf("Bütçe", "Kalem", "Kira", "Birleştirilmiş başlık", "Notlar", "İkinci sayfa")) {
                assertTrue("$name: $s", all.contains(s))
            }
            val first = DocTestPages.find(doc.pages, "Kalem")!!
            val last = DocTestPages.find(doc.pages, "İkinci sayfa")!!
            assertTrue(name, last.first >= first.first)
        }
    }

    @Test
    fun chartsAreDrawnFromTheirData() {
        for (name in listOf("tablo.xlsx", "tablo.xls")) {
            val all = DocTestPages.allText(DocumentLoader.load(res("/doc/sheet/$name")).pages)
            for (s in listOf("Harcamalar", "Market", "Fatura")) assertTrue("$name: $s", all.contains(s))
        }
        val ods = DocumentLoader.load(res("/doc/sheet/tablo.ods")).pages
        assertTrue("OpenDocument grafiği yedek resmiyle çizilir", ods.sumOf { DocTestPages.images(it).size } >= 2)
    }

    @Test
    fun encryptedWorkbooksAskForPassword() {
        for (name in listOf("parolali.xlsx", "parolali.xls", "parolali.ods")) {
            val bytes = res("/doc/sheet/$name")
            try {
                DocumentLoader.load(bytes)
                fail("$name: parola sorulmalı")
            } catch (e: DocPasswordException) {
                assertFalse(name, e.wrong)
            }
            try {
                DocumentLoader.load(bytes, "yanlis")
                fail("$name: yanlış parola kabul edilmemeli")
            } catch (e: DocPasswordException) {
                assertTrue(name, e.wrong)
            }
            val doc = DocumentLoader.load(bytes, "parola123")
            assertTrue(name, doc.sheet)
            assertTrue(name, DocTestPages.allText(doc.pages).contains("Birleştirilmiş başlık"))
        }
        assertTrue(OdfCrypto.isEncrypted(OpcPackage.open(res("/doc/sheet/parolali.ods"))))
    }

    @Test
    fun binaryWorkbooksSayTheyCannotBePreviewed() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            zip.putNextEntry(ZipEntry("[Content_Types].xml"))
            zip.write("<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"/>".toByteArray())
            zip.putNextEntry(ZipEntry("xl/workbook.bin"))
            zip.write(ByteArray(16))
        }
        try {
            DocumentLoader.load(out.toByteArray())
            fail("xlsb açılmamalı")
        } catch (e: DocFormatException) {
            assertEquals(Txt.docs.binaryExcel, e.message)
        }
    }

    @Test
    fun excel2WorksheetWithoutContainerIsRead() {
        val buf = ByteBuffer.allocate(256).order(ByteOrder.LITTLE_ENDIAN)
        fun record(type: Int, body: ByteBuffer.() -> Unit) {
            val start = buf.position()
            buf.putShort(type.toShort()).putShort(0)
            buf.body()
            buf.putShort(start + 2, (buf.position() - start - 4).toShort())
        }
        record(0x0009) { putShort(2).putShort(0x10) }
        record(0x0004) {
            putShort(0).putShort(0).put(byteArrayOf(0, 0, 0))
            put(5).put("Merhaba".toByteArray(), 0, 5)
        }
        record(0x0003) { putShort(1).putShort(1).put(byteArrayOf(0, 0, 0)).putDouble(42.5) }
        record(0x000A) { }
        val bytes = buf.array().copyOf(buf.position())
        assertTrue(XlsReader.isRawBiff(bytes))
        val book = XlsReader.readRaw(bytes, null)
        assertEquals("Merha", text(book.sheets[0].cell(0, 0)))
        assertEquals(42.5, number(book.sheets[0].cell(1, 1)), 1e-9)
        val doc = DocumentLoader.load(bytes)
        assertTrue(doc.sheet)
        assertNotNull(DocTestPages.find(doc.pages, "Merha"))
    }
}
