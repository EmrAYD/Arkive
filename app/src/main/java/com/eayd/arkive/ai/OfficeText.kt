package com.eayd.arkive.ai

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.DocumentLoader
import com.eayd.arkive.doc.ZipLimits
import com.eayd.arkive.doc.flow.AnchorInline
import com.eayd.arkive.doc.flow.Block
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.FieldInline
import com.eayd.arkive.doc.flow.FlowDoc
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.TabInline
import com.eayd.arkive.doc.flow.Table
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.VMerge
import com.eayd.arkive.doc.ole.OleFile
import com.eayd.arkive.doc.ooxml.DocTooBigException
import com.eayd.arkive.doc.ooxml.OfficeCrypto
import com.eayd.arkive.doc.ooxml.OfficeCryptoException
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.ooxml.WrongPasswordException
import com.eayd.arkive.doc.sheet.CellError
import com.eayd.arkive.doc.sheet.RichText
import com.eayd.arkive.doc.sheet.Workbook
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.XmlNode
import java.math.BigDecimal
import java.math.MathContext
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.util.Calendar
import java.util.GregorianCalendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.roundToLong

/** Belge okunamadı. [tooBig] dosyanın açılınca sınırı aştığını söyler; [message] varsa nedeni anlatır. */
internal class OfficeTextException(
    val tooBig: Boolean = false,
    message: String? = null,
    cause: Throwable? = null,
) : Exception(message, cause)

/**
 * Word, Excel ve PowerPoint dosyalarından özetlenecek düz metni çıkarır; ön izlemenin okuyucularını kullanır. Excel ve
 * PowerPoint metni sunucudaki openpyxl ve python-pptx okumasıyla aynı biçimdedir. Parolalı dosyada parola yoksa ya da
 * yanlışsa [PasswordException] atar. Android'e bağlı değil, testlerle denenir.
 */
internal object OfficeText {

    private val FORMAT_NOISE = Regex("\\[(?!h{1,2}\\]|m{1,2}\\]|s{1,2}\\])[^\\]]*\\]|\\\\.|\"[^\"]*\"")
    private val DATE_LETTERS = Regex("[dmyhs]", RegexOption.IGNORE_CASE)
    private val WHITESPACE = Regex("\\s+")
    private val BLANK_LINES = Regex("\n{3,}")

    private val MARKUP_DROP = Regex(
        "<(script|style|head)\\b.*?</\\1\\s*>|<!--.*?-->",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL),
    )
    private val MARKUP_ROW_END = Regex("</(tr|row)\\s*>", RegexOption.IGNORE_CASE)
    private val MARKUP_CELL_END = Regex("</(td|th|cell)\\s*>", RegexOption.IGNORE_CASE)
    private val MARKUP_TAG = Regex("<[^>]*>")
    private val ENTITY = Regex("&(#[xX][0-9a-fA-F]+|#[0-9]+|amp|lt|gt|quot|apos|nbsp);")

    private val SLIDE_FILE = Regex("ppt/slides/slide(\\d+)\\.xml")

    /** Word belgesi (ve RTF, web sayfası olarak kaydedilmiş belge): her paragraf bir satır, tablolar hücre hücre. */
    fun word(bytes: ByteArray, password: String?): FlowDoc = readable { DocumentLoader.read(bytes, password, ZipLimits.SUMMARY) }

    /**
     * Belgenin özet metni: her paragraf bir satır, tablo satırları hücreleri " | " ile ayrılmış tek satır (belgedeki
     * yerinde), metin kutuları paragraflarından sonra, dipnot ve son notlar en sonda. Satırlar kırpılır, art arda boş
     * satırlar ikiye iner.
     */
    fun wordText(doc: FlowDoc): String {
        val lines = ArrayList<String>()
        for (section in doc.sections) flowLines(section.blocks, lines)
        for (note in doc.footnotes.values) flowLines(note, lines)
        for (note in doc.endnotes.values) flowLines(note, lines)
        return lines.joinToString("\n") { it.trim() }.replace(BLANK_LINES, "\n\n").trim()
    }

    private fun flowLines(blocks: List<Block>, out: MutableList<String>) {
        for (block in blocks) when (block) {
            is Paragraph -> {
                val boxes = ArrayList<List<Block>>()
                val sb = StringBuilder()
                for (inline in block.inlines) when (inline) {
                    is TextInline -> sb.append(inline.text)
                    is TabInline -> sb.append(' ')
                    is BreakInline -> sb.append('\n')
                    is FieldInline -> sb.append(inline.fallback)
                    is AnchorInline -> inline.obj.text?.let { boxes += it.blocks }
                    else -> Unit
                }
                out += sb.toString().lines().joinToString("\n") { it.trim() }
                for (box in boxes) flowLines(box, out)
            }
            is Table -> for (row in block.rows) {
                val cells = row.cells.filter { it.vMerge != VMerge.Continue }.map { cell ->
                    val inner = ArrayList<String>()
                    flowLines(cell.blocks, inner)
                    collapse(inner.joinToString(" "))
                }
                if (cells.any { it.isNotEmpty() }) out += cells.joinToString(" | ")
            }
        }
    }

    /** Excel sayfaları: her sayfa "# Sayfa adı" başlığıyla, her satır hücreleri " | " ile ayrılmış tek satır. */
    fun excel(bytes: ByteArray, password: String? = null): String =
        readable { summary(DocumentLoader.workbook(bytes, password, ZipLimits.SUMMARY)) }

    /** Çalışma kitabının özet metni; grafik sayfaları atlanır. */
    fun summary(book: Workbook): String {
        val lines = ArrayList<String>()
        for (sheet in book.sheets) {
            if (sheet.chart != null) continue
            lines += "# ${sheet.name}"
            for (row in sheet.rows) {
                val cells = ArrayList<String>()
                for (cell in row.cells) {
                    val value = cell.value ?: continue
                    val text = when (value) {
                        is Double -> number(value, isDateFormat(book.style(cell.style).format ?: "General"), book.date1904)
                        is Boolean -> if (value) "TRUE" else "FALSE"
                        is RichText -> collapse(value.text)
                        is CellError -> collapse(value.code)
                        else -> collapse(value.toString())
                    }
                    while (cells.size <= cell.col) cells += ""
                    cells[cell.col] = text
                }
                while (cells.isNotEmpty() && cells.last().isEmpty()) cells.removeAt(cells.lastIndex)
                if (cells.isNotEmpty()) lines += cells.joinToString(" | ")
            }
        }
        return lines.joinToString("\n")
    }

    /**
     * Sunu: slayt sırasıyla "# Slayt N" başlığı, metin kutuları, tablolar (hücreler " | " ile) ve konuşmacı notları.
     * Eski .ppt sunuları [LegacyPpt] ile okunur.
     *
     * [english] özet İngilizce yazılacaksa başlıklar da İngilizce olur ("# Slide N", "Speaker notes").
     */
    fun powerPoint(bytes: ByteArray, english: Boolean, password: String? = null): String = readable {
        var data = bytes
        if (OleFile.isOle(data)) {
            val ole = OleFile(data)
            if (!ole.hasStream("EncryptedPackage")) return@readable LegacyPpt.text(ole, english, password)
            data = decrypt(data, password)
        }
        presentation(data, english)
    }

    private fun presentation(bytes: ByteArray, english: Boolean): String {
        if (!OpcPackage.isZip(bytes)) throw OfficeTextException()
        val limits = ZipLimits.SUMMARY
        val pkg = OpcPackage.open(bytes, limits.maxPart, limits.maxTotal) { it.startsWith("ppt/") && (it.endsWith(".xml") || it.endsWith(".rels")) }
        val slideWord = if (english) "Slide" else "Slayt"
        val notesWord = if (english) "Speaker notes" else "Konuşmacı notu"
        val lines = ArrayList<String>()
        slideOrder(pkg).forEachIndexed { index, path ->
            lines += "# $slideWord ${index + 1}"
            val slide = pkg.xml(path, keepWhitespace = true) ?: return@forEachIndexed
            collectSlideLines(slide, lines)
            val notes = pkg.targetOfType(path, "/notesSlide")?.let { pkg.xml(it, keepWhitespace = true) }?.let(::notesText).orEmpty()
            if (notes.isNotEmpty()) lines += "$notesWord: $notes"
        }
        if (lines.isEmpty()) throw OfficeTextException()
        return lines.joinToString("\n")
    }

    /** Parolalı .docx, .xlsx ya da .pptx paketini çözer; parola verilmemişse Office'in varsayılan parolası denenir. */
    private fun decrypt(bytes: ByteArray, password: String?): ByteArray = try {
        OfficeCrypto.decrypt(bytes, password?.takeIf { it.isNotEmpty() } ?: "VelvetSweatshop")
    } catch (e: WrongPasswordException) {
        throw PasswordException(wrong = !password.isNullOrEmpty())
    } catch (e: OfficeCryptoException) {
        throw OfficeTextException(message = e.message, cause = e)
    }

    /**
     * .xls adıyla kaydedilmiş HTML ya da XML (Excel 2003 XML) tablo: her satır hücreleri " | " ile ayrılmış. Bankaların ve
     * resmi sitelerin "Excel'e aktar" dosyaları çoğu zaman böyledir. İşaretleme değilse null.
     */
    fun markupTable(bytes: ByteArray): String? {
        var start = if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) 3 else 0
        while (start < minOf(bytes.size, 1024) && (bytes[start].toInt() and 0xFF).toChar().isWhitespace()) start++
        if (start >= bytes.size || bytes[start] != '<'.code.toByte()) return null
        var text = MARKUP_DROP.replace(decode(bytes), " ")
        text = MARKUP_CELL_END.replace(MARKUP_ROW_END.replace(text, "\n"), " | ")
        text = unescape(MARKUP_TAG.replace(text, " "))
        val lines = ArrayList<String>()
        for (line in text.split('\n')) {
            val cells = line.split(" | ").map(::collapse).toMutableList()
            while (cells.isNotEmpty() && cells.last().isEmpty()) cells.removeAt(cells.lastIndex)
            if (cells.isNotEmpty()) lines += cells.joinToString(" | ")
        }
        return lines.joinToString("\n")
    }

    /** UTF-8 değilse Windows-1254 (Türkçe) olarak okur. */
    fun decode(bytes: ByteArray): String {
        val strict = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            strict.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("﻿")
        } catch (e: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1254"))
        }
    }

    private fun unescape(text: String): String = ENTITY.replace(text) { match ->
        when (val name = match.groupValues[1]) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            "nbsp" -> " "
            else -> {
                val code = if (name[1] == 'x' || name[1] == 'X') name.substring(2).toIntOrNull(16) else name.substring(1).toIntOrNull()
                if (code != null && Character.isValidCodePoint(code)) String(Character.toChars(code)) else match.value
            }
        }
    }

    /** Okuyucu hatalarını özetin hatalarına çevirir: parola, aşırı büyük ya da okunamayan dosya. */
    private inline fun <T> readable(block: () -> T): T = try {
        block()
    } catch (e: DocPasswordException) {
        throw PasswordException(e.wrong)
    } catch (e: DocTooBigException) {
        throw OfficeTextException(tooBig = true, cause = e)
    } catch (e: DocFormatException) {
        if (e.cause is DocTooBigException) throw OfficeTextException(tooBig = true, cause = e)
        throw OfficeTextException(message = e.message, cause = e)
    } catch (e: OutOfMemoryError) {
        throw OfficeTextException(tooBig = true)
    } catch (e: StackOverflowError) {
        throw OfficeTextException(tooBig = true)
    } catch (e: RuntimeException) {
        throw OfficeTextException(cause = e)
    }

    /** Boşlukları teke indirir; satır sonları da boşluk olur. */
    fun collapse(text: String): String = text.trim().split(WHITESPACE).filter { it.isNotEmpty() }.joinToString(" ")

    /** Hücredeki sayının yazısı: tarih biçimliyse "2026-11-28", değilse 10 anlamlı basamak ("0.3", "12.5"). */
    fun number(value: Double, isDate: Boolean, date1904: Boolean): String {
        if (value.isNaN() || value.isInfinite()) return value.toString()
        if (isDate && value >= 0) return excelDate(value, date1904)
        if (value == floor(value) && abs(value) < 1e15) return value.toLong().toString()
        return BigDecimal(value).round(MathContext(10)).stripTrailingZeros().toPlainString()
    }

    /** Excel'in gün sayısını "2026-11-28" ya da "2026-11-28 14:30" yapar; 1 günden kısası yalnızca saattir. */
    private fun excelDate(serial: Double, date1904: Boolean): String {
        var days = floor(serial).toLong()
        var seconds = ((serial - days) * 86_400).roundToLong()
        if (seconds >= 86_400) {
            days++
            seconds -= 86_400
        }
        val time = String.format(Locale.ROOT, "%02d:%02d", seconds / 3600, seconds % 3600 / 60)
        if (days == 0L) return time
        val calendar = GregorianCalendar(TimeZone.getTimeZone("UTC"))
        calendar.clear()
        when {
            date1904 -> calendar.set(1904, Calendar.JANUARY, 1)
            days < 61 -> calendar.set(1899, Calendar.DECEMBER, 31)
            else -> calendar.set(1899, Calendar.DECEMBER, 30)
        }
        calendar.add(Calendar.DAY_OF_MONTH, days.coerceAtMost(3_000_000).toInt())
        val date = String.format(
            Locale.ROOT,
            "%04d-%02d-%02d",
            calendar.get(Calendar.YEAR),
            calendar.get(Calendar.MONTH) + 1,
            calendar.get(Calendar.DAY_OF_MONTH),
        )
        return if (seconds == 0L) date else "$date $time"
    }

    /** Sayı biçimi tarih ya da saat mi ("dd.mm.yyyy", "h:mm"); tırnaklı yazılar ve renkler sayılmaz. */
    fun isDateFormat(code: String): Boolean {
        if (code.equals("General", ignoreCase = true)) return false
        return DATE_LETTERS.containsMatchIn(FORMAT_NOISE.replace(code, ""))
    }

    /** Slaytların sunudaki sırası; okunamazsa dosya numarasına göre. */
    private fun slideOrder(pkg: OpcPackage): List<String> {
        val numbered = pkg.names.mapNotNull { name ->
            SLIDE_FILE.matchEntire(name)?.groupValues?.get(1)?.toIntOrNull()?.let { it to name }
        }.sortedBy { it.first }.map { it.second }
        val presentation = pkg.xml("ppt/presentation.xml") ?: return numbered
        val targets = pkg.rels("ppt/presentation.xml").values.filter { !it.external && it.type.endsWith("/slide") }.associate { it.id to it.target }
        val ordered = presentation.child("p:sldIdLst")?.children("p:sldId").orEmpty().map { targets[it["r:id"] ?: it["id"]] }
        return if (ordered.isNotEmpty() && ordered.all { it != null && it in pkg.names }) ordered.filterNotNull() else numbered
    }

    /** Slayttaki paragraflar ve tablolar, belgedeki sırayla. */
    private fun collectSlideLines(node: XmlNode, out: MutableList<String>) {
        when {
            node.name == "a:tbl" -> {
                for (row in node.children("a:tr")) {
                    val cells = row.children("a:tc").map { cell -> collapse(paragraphs(cell).joinToString(" ")) }
                    if (cells.any { it.isNotEmpty() }) out += cells.joinToString(" | ")
                }
                return
            }
            node.localName == "txBody" -> {
                val text = paragraphs(node).joinToString("\n").trim()
                if (text.isNotEmpty()) out += text
                return
            }
        }
        for (kid in node.kids) collectSlideLines(kid, out)
    }

    /** Metin gövdesindeki paragrafların yazıları; satır sonları korunur. */
    private fun paragraphs(body: XmlNode): List<String> {
        val out = ArrayList<String>()
        fun walk(n: XmlNode) {
            if (n.name == "a:p") {
                val sb = StringBuilder()
                for (kid in n.kids) {
                    when (kid.name) {
                        "a:r", "a:fld" -> sb.append(kid.child("a:t")?.text.orEmpty())
                        "a:br" -> sb.append('\n')
                    }
                }
                out += sb.toString()
                return
            }
            for (kid in n.kids) walk(kid)
        }
        walk(body)
        return out
    }

    /** Not sayfasındaki asıl not alanının yazısı; slayt resmi ve sayfa numarası alanları atlanır. */
    private fun notesText(notes: XmlNode): String {
        val out = ArrayList<String>()
        fun walk(n: XmlNode) {
            if (n.localName == "sp") {
                val placeholder = n.child("p:nvSpPr")?.child("p:nvPr")?.child("p:ph")
                if (placeholder?.get("type") == "body") {
                    n.child("p:txBody")?.let { out += paragraphs(it).joinToString("\n").trim() }
                }
                return
            }
            for (kid in n.kids) walk(kid)
        }
        walk(notes)
        return out.filter { it.isNotEmpty() }.joinToString("\n")
    }
}
