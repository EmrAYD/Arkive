package com.eayd.arkive.doc

import com.eayd.arkive.doc.drawingml.OfficeGraphics
import com.eayd.arkive.doc.flow.FlowDoc
import com.eayd.arkive.doc.flow.Paginator
import com.eayd.arkive.doc.html.EpubReader
import com.eayd.arkive.doc.html.HtmlParser
import com.eayd.arkive.doc.html.HtmlReader
import com.eayd.arkive.doc.odf.OdfCrypto
import com.eayd.arkive.doc.odf.OdpReader
import com.eayd.arkive.doc.odf.OdsReader
import com.eayd.arkive.doc.odf.OdtReader
import com.eayd.arkive.doc.ole.OleFile
import com.eayd.arkive.doc.ooxml.DocTooBigException
import com.eayd.arkive.doc.ooxml.OfficeCrypto
import com.eayd.arkive.doc.ooxml.OfficeCryptoException
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.ooxml.WrongPasswordException
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.ppt.PptReader
import com.eayd.arkive.doc.pptx.PptxReader
import com.eayd.arkive.doc.pptx.SlideDeck
import com.eayd.arkive.doc.rtf.RtfReader
import com.eayd.arkive.doc.sheet.SheetPages
import com.eayd.arkive.doc.sheet.Workbook
import com.eayd.arkive.doc.sheet.XlsReader
import com.eayd.arkive.doc.sheet.XlsxReader
import com.eayd.arkive.doc.sheet.XmlSpreadsheetReader
import com.eayd.arkive.doc.wordbin.DocReader
import com.eayd.arkive.doc.wordml.DocxReader
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt

/**
 * Zip içindeki tek parçanın ve tüm parçaların açılmış en büyük boyutu (zip bombasına karşı). Ön izleme geniş, özet
 * için okuma dar sınır kullanır.
 */
class ZipLimits(val maxPart: Int, val maxTotal: Long) {
    companion object {
        val PREVIEW = ZipLimits(64 shl 20, 256L shl 20)
        val SUMMARY = ZipLimits(8 shl 20, 32L shl 20)
    }
}

/**
 * Belgelerin ortak girişi: Word (.docx, .docm, .dotx, .doc ve parolalıları), RTF, OpenDocument metin, tablo, sunu ve
 * çizim (.odt, .ott, .ods, .odp, .otp, .odg; parolalı dahil), EPUB, web sayfası olarak kaydedilmiş belgeler (HTML, MHT),
 * Excel kitapları (.xlsx, .xls, Excel 2003 XML ve parolalıları) ve PowerPoint sunuları (.pptx, .ppt ve parolalıları).
 * Tür uzantıdan değil içerikten anlaşılır; uzantısı yanlış dosyalar da açılır. Ağır iştir, arka planda çağrılmalı.
 */
object DocumentLoader {

    /**
     * Belgeyi açıp sayfalarını hazırlar: akan belgeler sayfalara dizilir, sunularda her slayt bir sayfadır.
     * Parola gerekiyorsa ya da yanlışsa [DocPasswordException], okunamazsa [DocFormatException].
     */
    fun load(bytes: ByteArray, password: String? = null): LoadedDocument = when (val content = guarded { readAny(bytes, password, nested = false, ZipLimits.PREVIEW) }) {
        is FlowDoc -> LoadedDocument(layout(content), content.format, content.incomplete)
        is SlideDeck -> LoadedDocument(content.pages, content.format, content.incomplete)
        is Workbook -> LoadedDocument(guarded { SheetPages(content) }, content.format, content.incomplete)
        else -> throw DocFormatException(Txt.docs.formatUnknown)
    }

    /** Akan belgeyi okur (sayfalamadan). Sunu ve tablolarda [DocFormatException]. */
    fun read(bytes: ByteArray, password: String? = null, limits: ZipLimits = ZipLimits.PREVIEW): FlowDoc =
        guarded { readAny(bytes, password, nested = false, limits) } as? FlowDoc ?: throw DocFormatException(Txt.docs.formatUnknown)

    /** Çalışma kitabını okur (çizmeden). Tablo değilse [DocFormatException]. */
    fun workbook(bytes: ByteArray, password: String? = null, limits: ZipLimits = ZipLimits.PREVIEW): Workbook =
        guarded { readAny(bytes, password, nested = false, limits) } as? Workbook ?: throw DocFormatException(Txt.docs.excelUnreadable)

    private inline fun <T> guarded(block: () -> T): T = try {
        block()
    } catch (e: DocPasswordException) {
        throw e
    } catch (e: DocFormatException) {
        throw e
    } catch (e: DocTooBigException) {
        throw DocFormatException(Txt.docs.tooBigForPreview, e)
    } catch (e: StackOverflowError) {
        throw DocFormatException(Txt.docs.tooBigForPreview)
    } catch (e: RuntimeException) {
        throw DocFormatException(Txt.docs.unreadableMaybeCorrupt, e)
    }

    /** Belgeyi sayfalara dizer. */
    fun layout(doc: FlowDoc): List<Page> = try {
        Paginator(doc).layout()
    } catch (e: StackOverflowError) {
        throw DocFormatException(Txt.docs.tooBigForPreview)
    } catch (e: RuntimeException) {
        throw DocFormatException(Txt.docs.unreadableMaybeCorrupt, e)
    }

    private fun readAny(bytes: ByteArray, password: String?, nested: Boolean, limits: ZipLimits): Any = when {
        OpcPackage.isZip(bytes) -> readZip(OpcPackage.open(bytes, limits.maxPart, limits.maxTotal), password)
        OleFile.isOle(bytes) && !nested -> readOle(bytes, password, limits)
        DocReader.isLegacy(bytes) -> DocReader.legacy(bytes)
        RtfReader.isRtf(skipBom(bytes)) -> RtfReader.read(skipBom(bytes))
        XmlSpreadsheetReader.isXmlSpreadsheet(bytes) -> XmlSpreadsheetReader.read(bytes)
        XlsReader.isRawBiff(bytes) -> XlsReader.readRaw(bytes, password)
        HtmlReader.isMht(bytes) || HtmlReader.isHtml(bytes) -> HtmlReader.read(bytes)
        looksLikeText(bytes) -> DocReader.plain(HtmlParser.decode(bytes), "txt", incomplete = false)
        else -> throw DocFormatException(Txt.docs.formatUnknown)
    }

    private enum class ZipKind { Docx, Pptx, Xlsx, Epub, Odt, Odp, Ods }

    private fun zipKind(pkg: OpcPackage): ZipKind? {
        val mimetype = pkg.bytes("mimetype")?.let { String(it, Charsets.US_ASCII).trim() }.orEmpty()
        val names = pkg.names
        val root = pkg.rootTarget("/officeDocument")
        return when {
            names.any { it.equals("word/document.xml", ignoreCase = true) } || root?.startsWith("word/") == true -> ZipKind.Docx
            names.any { it.equals("ppt/presentation.xml", ignoreCase = true) } || root?.startsWith("ppt/") == true -> ZipKind.Pptx
            names.any { it.equals("xl/workbook.bin", ignoreCase = true) } || root?.endsWith(".bin") == true ->
                throw DocFormatException(Txt.docs.binaryExcel)
            names.any { it.equals("xl/workbook.xml", ignoreCase = true) } || root?.startsWith("xl/") == true -> ZipKind.Xlsx
            mimetype == "application/epub+zip" || (mimetype.isEmpty() && pkg.bytes("META-INF/container.xml") != null && pkg.bytes("content.xml") == null) -> ZipKind.Epub
            mimetype.startsWith("application/vnd.oasis.opendocument.presentation") || mimetype.startsWith("application/vnd.oasis.opendocument.graphics") -> ZipKind.Odp
            mimetype.startsWith("application/vnd.oasis.opendocument.text") -> ZipKind.Odt
            mimetype.startsWith("application/vnd.oasis.opendocument.spreadsheet") -> ZipKind.Ods
            mimetype.isEmpty() && pkg.bytes("content.xml") != null -> when {
                odfBody(pkg, "office:presentation") || odfBody(pkg, "office:drawing") -> ZipKind.Odp
                odfBody(pkg, "office:spreadsheet") -> ZipKind.Ods
                else -> ZipKind.Odt
            }
            else -> null
        }
    }

    /** Şifresiz content.xml'in gövdesinde [name] var mı (mimetype yazılmamış paketler için). */
    private fun odfBody(pkg: OpcPackage, name: String): Boolean = try {
        pkg.xml("content.xml")?.child("office:body")?.child(name) != null
    } catch (e: Exception) {
        false
    }

    private fun readZip(opened: OpcPackage, password: String?): Any {
        var pkg = opened
        return when (val kind = zipKind(pkg)) {
            ZipKind.Docx -> DocxReader.read(pkg)
            ZipKind.Pptx -> PptxReader.read(pkg, OfficeGraphics(presentation = true))
            ZipKind.Xlsx -> XlsxReader.read(pkg)
            ZipKind.Epub -> EpubReader.read(pkg)
            ZipKind.Odt, ZipKind.Odp, ZipKind.Ods -> {
                if (OdfCrypto.isEncrypted(pkg)) {
                    if (password.isNullOrEmpty()) throw DocPasswordException(wrong = false)
                    pkg = OdfCrypto.decrypt(pkg, password)
                }
                when (kind) {
                    ZipKind.Odp -> OdpReader.read(pkg)
                    ZipKind.Ods -> OdsReader.read(pkg)
                    else -> OdtReader.read(pkg)
                }
            }
            null -> throw DocFormatException(Txt.docs.formatUnknown)
        }
    }

    private fun readOle(bytes: ByteArray, password: String?, limits: ZipLimits): Any {
        val ole = OleFile(bytes)
        if (ole.hasStream("EncryptedPackage")) {
            val zip = try {
                OfficeCrypto.decrypt(bytes, password?.takeIf { it.isNotEmpty() } ?: "VelvetSweatshop")
            } catch (e: WrongPasswordException) {
                throw DocPasswordException(wrong = !password.isNullOrEmpty())
            } catch (e: OfficeCryptoException) {
                throw DocFormatException(e.message ?: Txt.docs.encryptedOfficeUnreadable, e)
            }
            return readAny(zip, null, nested = true, limits)
        }
        if (ole.hasStream("WordDocument")) return DocReader.read(ole, password)
        if (ole.hasStream("Workbook") || ole.hasStream("Book")) return XlsReader.read(ole, password)
        if (PptReader.isPpt(ole)) return PptReader.read(ole, password)
        if (ole.hasStream("PP40")) throw DocFormatException(Txt.docs.oldPowerPoint)
        throw DocFormatException(Txt.docs.formatUnknown)
    }

    private fun skipBom(bytes: ByteArray): ByteArray =
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) bytes.copyOfRange(3, bytes.size)
        else bytes

    /** İlk 8 KB'de denetim karakteri yok denecek kadar azsa düz metindir. */
    private fun looksLikeText(bytes: ByteArray): Boolean {
        if (bytes.isEmpty()) return false
        val n = minOf(bytes.size, 8192)
        var bad = 0
        for (i in 0 until n) {
            val b = bytes[i].toInt() and 0xFF
            if (b == 0) return false
            if (b < 0x09 || (b in 0x0E..0x1F && b != 0x1B)) bad++
        }
        return bad * 100 <= n
    }
}

/**
 * Açılmış belge: sayfalar, biçim adı ve gösterilemeyen içerik olup olmadığı. [sheet] tablo sayfalarıdır (boşluksuz,
 * Excel ekranı gibi gösterilir).
 */
class LoadedDocument(val pages: List<Page>, val format: String, val incomplete: Boolean) {
    val sheet: Boolean get() = pages is SheetPages
}
