package com.eayd.arkive.doc

import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.xml.DocFormatException
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import java.util.zip.GZIPInputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.BeforeClass
import org.junit.Test

class DocumentLoaderTest {

    companion object {
        @BeforeClass
        @JvmStatic
        fun prepare() {
            TestFonts.install()
            // Java 25'in XML okuyucusu 100 kattan derin yapıyı reddeder. Android kendi okuyucusunu kullanır, onda bu sınır yoktur.
            System.setProperty("jdk.xml.maxElementDepth", "0")
        }
    }

    private fun res(path: String): ByteArray = javaClass.getResourceAsStream(path)!!.use { it.readBytes() }

    private fun gunzip(bytes: ByteArray): ByteArray = GZIPInputStream(bytes.inputStream()).use { it.readBytes() }

    private fun pages(bytes: ByteArray, password: String? = null): List<Page> = DocumentLoader.layout(DocumentLoader.read(bytes, password))

    /** Hizalama örneğinde sola, ortaya, sağa ve iki yana yaslı paragraflar yerinde mi. */
    private fun assertAlignment(pages: List<Page>) {
        val left = DocTestPages.find(pages, "Sola yaslı")!!.second
        val justified = DocTestPages.find(pages, "İki yana yaslı")!!.second
        val centered = DocTestPages.find(pages, "Ortalanmış paragraf")!!.second
        val right = DocTestPages.find(pages, "Sağa yaslı paragraf")!!.second
        val margin = left.left
        val edge = justified.right
        assertEquals(margin, justified.left, 1.5f)
        assertTrue("iki yana yaslı satır tüm genişliği kaplamalı", edge - margin > 300f)
        assertEquals((margin + edge) / 2f, centered.center, 3f)
        assertEquals(edge, right.right, 3f)
        assertTrue(centered.left > margin + 50f)
    }

    @Test
    fun docxAlignmentIsKept() {
        val doc = DocumentLoader.read(res("/word/hizalama.docx"))
        assertEquals("docx", doc.format)
        val pages = DocumentLoader.layout(doc)
        assertAlignment(pages)
        val styled = DocTestPages.find(pages, "Stilden ortalı")!!.second
        val left = DocTestPages.find(pages, "Sola yaslı")!!.second
        assertTrue("stilden gelen ortalama", styled.left > left.left + 100f)
    }

    @Test
    fun docAlignmentIsKept() {
        val doc = DocumentLoader.read(gunzip(res("/word/hizalama.doc.gz")))
        assertEquals("doc", doc.format)
        assertAlignment(DocumentLoader.layout(doc))
    }

    @Test
    fun odtAndRtfAlignmentIsKept() {
        val odt = DocumentLoader.read(res("/doc/flow/hizalama.odt"))
        assertEquals("odt", odt.format)
        assertAlignment(DocumentLoader.layout(odt))
        val rtf = DocumentLoader.read(res("/doc/flow/hizalama.rtf"))
        assertEquals("rtf", rtf.format)
        assertAlignment(DocumentLoader.layout(rtf))
    }

    @Test
    fun justifiedLinesAreOneCommandWithWordSpacing() {
        val pages = pages(res("/word/hizalama.docx"))
        val line = DocTestPages.find(pages, "İki yana yaslı")!!.second
        assertTrue("kelime aralığı eklenmeli", line.op.wordSpacing > 0f)
        val words = line.op.words()
        assertTrue(words.size >= 6)
        assertEquals(line.op.x, words.first().x, 0.01f)
        assertEquals(line.op.x + line.op.width, words.last().x + words.last().width, 0.05f)
        for (k in 1 until words.size) assertTrue(words[k].x > words[k - 1].x + words[k - 1].width)
    }

    private fun assertPasswordFlow(bytes: ByteArray, password: String = "parola123", expected: String = "Ortalanmış paragraf") {
        try {
            DocumentLoader.read(bytes)
            fail("parola istenmeliydi")
        } catch (e: DocPasswordException) {
            assertFalse(e.wrong)
        }
        try {
            DocumentLoader.read(bytes, "yanlis")
            fail("yanlış parola kabul edilmemeli")
        } catch (e: DocPasswordException) {
            assertTrue(e.wrong)
        }
        val pages = pages(bytes, password)
        assertNotNull(DocTestPages.find(pages, expected))
    }

    @Test
    fun encryptedDocxAsksForPassword() = assertPasswordFlow(res("/doc/flow/parolali.docx"))

    @Test
    fun encryptedDocAsksForPassword() = assertPasswordFlow(res("/doc/flow/parolali.doc"))

    @Test
    fun encryptedOdtAsksForPassword() = assertPasswordFlow(res("/doc/flow/parolali.odt"))

    @Test
    fun wholesomeEncryptedOdtAsksForPassword() = assertPasswordFlow(res("/doc/flow/parolali_argon2.odt"))

    @Test
    fun xorObfuscatedDocAsksForPassword() = assertPasswordFlow(res("/doc/flow/parolali_xor.doc"), "parola")

    @Test
    fun xorObfuscatedWord95AsksForPassword() = assertPasswordFlow(res("/doc/flow/parolali_word95.doc"), "parola", "The quick brown fox")

    private fun docx(body: String): ByteArray = zip(
        listOf(
            "[Content_Types].xml" to """<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""",
            "word/document.xml" to """<?xml version="1.0"?><w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body>$body</w:body></w:document>""",
        ),
    )

    @Test
    fun veryDeeplyNestedTablesStillOpen() {
        val depth = 400
        val sb = StringBuilder()
        repeat(depth) { i -> sb.append("<w:tbl><w:tr><w:tc><w:p><w:r><w:t>Düzey $i</w:t></w:r></w:p>") }
        repeat(depth) { sb.append("<w:p/></w:tc></w:tr></w:tbl>") }
        val pages = pages(docx(sb.toString() + "<w:p><w:r><w:t>Son</w:t></w:r></w:p>"))
        val text = DocTestPages.allText(pages)
        assertTrue("Düzey 0" in text && "Düzey ${depth - 1}" in text && "Son" in text)
    }

    @Test
    fun floatingTextBoxInsideTableCellIsDrawn() {
        val anchor = """<w:r><w:drawing><wp:anchor xmlns:wp="http://schemas.openxmlformats.org/drawingml/2006/wordprocessingDrawing" behindDoc="0" simplePos="0" relativeHeight="1" locked="0" layoutInCell="1" allowOverlap="1"><wp:simplePos x="0" y="0"/><wp:positionH relativeFrom="column"><wp:posOffset>0</wp:posOffset></wp:positionH><wp:positionV relativeFrom="paragraph"><wp:posOffset>0</wp:posOffset></wp:positionV><wp:extent cx="1800000" cy="600000"/><wp:wrapNone/><wp:docPr id="1" name="k"/><a:graphic xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"><a:graphicData uri="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"><wps:wsp xmlns:wps="http://schemas.microsoft.com/office/word/2010/wordprocessingShape"><wps:spPr><a:prstGeom prst="rect"/></wps:spPr><wps:txbx><w:txbxContent><w:p><w:r><w:t>Kutudaki yazı</w:t></w:r></w:p></w:txbxContent></wps:txbx><wps:bodyPr/></wps:wsp></a:graphicData></a:graphic></wp:anchor></w:drawing></w:r>"""
        val pages = pages(docx("<w:tbl><w:tr><w:tc><w:p>$anchor<w:r><w:t>Hücre</w:t></w:r></w:p></w:tc></w:tr></w:tbl>"))
        assertNotNull(DocTestPages.find(pages, "Kutudaki yazı"))
    }

    @Test
    fun wordWebPageSavedAsDocOpens() {
        val doc = DocumentLoader.read(res("/doc/flow/word_web.doc"))
        assertEquals("html", doc.format)
        val pages = DocumentLoader.layout(doc)
        val text = DocTestPages.allText(pages)
        assertTrue(text, "Toplantı Tutanağı" in text)
        assertTrue(text, "Çağrı, ğüşıöç İĞÜŞÖÇ." in text)
        assertTrue(text, "Ayşe" in text && "Başkan" in text)
        assertFalse("koşullu yorumlar görünmemeli", "WordDocument" in text || "mso" in text)
        val title = DocTestPages.find(pages, "Şirket İçi")!!.second
        val body = DocTestPages.find(pages, "Bu belge Word")!!.second
        assertEquals(70.85f, body.left, 1f)
        assertTrue("ortalanmış başlık", title.left > body.left + 100f)
    }

    @Test
    fun mhtWithImageOpens() {
        val png = java.util.Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==",
        )
        val mht = """
            |MIME-Version: 1.0
            |Content-Type: multipart/related; boundary="----=_NextPart_01"
            |
            |------=_NextPart_01
            |Content-Location: file:///C:/belgeler/rapor.htm
            |Content-Transfer-Encoding: quoted-printable
            |Content-Type: text/html; charset="utf-8"
            |
            |<html><body><p>Merhaba d=C3=BCnya, uzun bir sat=
            |=C4=B1r</p><img src=3D"rapor_files/image001.png" width=3D"80" height=3D"40"></body></html>
            |
            |------=_NextPart_01
            |Content-Location: file:///C:/belgeler/rapor_files/image001.png
            |Content-Transfer-Encoding: base64
            |Content-Type: image/png
            |
            |${java.util.Base64.getMimeEncoder().encodeToString(png)}
            |
            |------=_NextPart_01--
        """.trimMargin().replace("\n", "\r\n")
        val doc = DocumentLoader.read(mht.toByteArray(Charsets.ISO_8859_1))
        assertEquals("mht", doc.format)
        val pages = DocumentLoader.layout(doc)
        assertTrue(DocTestPages.allText(pages), "Merhaba dünya, uzun bir satır" in DocTestPages.allText(pages))
        val images = pages.flatMap { DocTestPages.images(it) }
        assertEquals(1, images.size)
        assertTrue(images[0].image.bytes.contentEquals(png))
    }

    private fun zip(entries: List<Pair<String, String>>): ByteArray {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { z ->
            for ((name, text) in entries) {
                val data = text.toByteArray(Charsets.UTF_8)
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

    @Test
    fun epubChaptersStartOnNewPagesAndSloppyHtmlIsRead() {
        val epub = zip(
            listOf(
                "mimetype" to "application/epub+zip",
                "META-INF/container.xml" to """<?xml version="1.0"?><container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
                "OEBPS/content.opf" to """<?xml version="1.0"?><package xmlns="http://www.idpf.org/2007/opf" version="3.0"><manifest><item id="c1" href="bolum1.xhtml" media-type="application/xhtml+xml"/><item id="c2" href="bolum%202.html" media-type="application/xhtml+xml"/><item id="css" href="stil.css" media-type="text/css"/></manifest><spine><itemref idref="c1"/><itemref idref="c2"/></spine></package>""",
                "OEBPS/stil.css" to "@charset \"utf-8\"; h1 { text-align: center; } p.not { font-style: italic; }",
                "OEBPS/bolum1.xhtml" to """<?xml version="1.0" encoding="utf-8"?><html xmlns="http://www.w3.org/1999/xhtml"><head><link rel="stylesheet" href="stil.css"/></head><body><h1>Birinci bölüm</h1><p>Kısa bir paragraf.</p></body></html>""",
                "OEBPS/bolum 2.html" to """<html><head><link rel=stylesheet href=stil.css></head><body><h1>İkinci bölüm</h1><p class=not>Kapanmayan paragraf<br>yeni satır &amp; &nbsp;işaret<p>Üçüncü paragraf</body></html>""",
            ),
        )
        val doc = DocumentLoader.read(epub)
        assertEquals("epub", doc.format)
        val pages = DocumentLoader.layout(doc)
        val first = DocTestPages.find(pages, "Birinci bölüm")!!
        val second = DocTestPages.find(pages, "İkinci bölüm")!!
        assertEquals(0, first.first)
        assertEquals(1, second.first)
        val text = DocTestPages.allText(pages)
        assertTrue(text, "Kapanmayan paragraf" in text && "yeni satır &" in text && "Üçüncü paragraf" in text)
        val para = DocTestPages.find(pages, "Kapanmayan")!!.second
        val next = DocTestPages.find(pages, "Üçüncü")!!.second
        assertTrue("örtük kapanan paragraf ayrı satırda", next.baseline > para.baseline + 10f)
        assertTrue("CSS ile ortalanmış başlık", second.second.left > 60f)
    }

    @Test
    fun plainTextWithWrongExtensionOpens() {
        val pages = pages("Merhaba\nDünya, düz metin.".toByteArray(Charsets.UTF_8))
        assertTrue("Dünya, düz metin." in DocTestPages.allText(pages))
    }

    @Test
    fun unknownAndBrokenFilesGiveReadableErrors() {
        val binary = ByteArray(4096) { (it * 31 % 7).toByte() }
        val brokenZip = byteArrayOf(0x50, 0x4B, 0x03, 0x04) + ByteArray(200) { 0x41 }
        val brokenOle = byteArrayOf(0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()) + ByteArray(600)
        for (bytes in listOf(binary, brokenZip, brokenOle, ByteArray(0))) {
            try {
                DocumentLoader.read(bytes)
                fail("okunamamalıydı")
            } catch (e: DocFormatException) {
                assertTrue(!e.message.isNullOrBlank())
            }
        }
    }
}
