package com.eayd.arkive.doc.html

import com.eayd.arkive.doc.flow.FlowDoc
import com.eayd.arkive.doc.flow.PageSetup
import com.eayd.arkive.doc.flow.Section
import com.eayd.arkive.doc.flow.SectionStart
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import java.nio.charset.Charset

/**
 * Tek HTML ya da MHT (tek dosya web sayfası) belgesi. Word'ün web sayfası olarak kaydettiği ve çoğu kez .doc
 * uzantısıyla dolaşan dosyalar da budur. Sayfa boyutu ve kenar boşlukları CSS @page kuralından, yoksa A4.
 */
object HtmlReader {

    /** Baytlar HTML gibi mi başlıyor (BOM ve boşluklar atlanarak). */
    fun isHtml(bytes: ByteArray): Boolean {
        val head = headText(bytes).trimStart().lowercase()
        if (!head.startsWith("<")) return false
        return "<html" in head || "<!doctype html" in head || "<body" in head || "<head" in head ||
            (head.startsWith("<?xml") && "xhtml" in head)
    }

    /** MIME çok parçalı web arşivi mi. */
    fun isMht(bytes: ByteArray): Boolean {
        val head = headText(bytes).trimStart().lowercase()
        if (!RX_HTMLREADER_1.containsMatchIn(head)) return false
        return "multipart/related" in head || "mime-version:" in head
    }

    private fun headText(bytes: ByteArray): String {
        var start = 0
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) start = 3
        if (bytes.size >= 2 && (bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte())) {
            return String(bytes, 2, minOf(bytes.size - 2, 2048), Charsets.UTF_16LE)
        }
        return String(bytes, start, minOf(bytes.size - start, 2048).coerceAtLeast(0), Charsets.ISO_8859_1)
    }

    fun read(bytes: ByteArray): FlowDoc {
        if (isMht(bytes)) {
            val mht = Mht.parse(bytes)
            if (mht != null) return convert(HtmlParser.parse(mht.html, mht.charset), "mht", mht::find)
        }
        return convert(HtmlParser.parse(bytes), "html") { null }
    }

    private fun convert(root: XmlNode, format: String, image: (String) -> ImageRef?): FlowDoc {
        val sheet = CssSheet()
        collectCss(root, sheet)
        val setup = pageSetup(sheet.page)
        val contentWidth = setup.width - setup.marginLeft - setup.marginRight
        val flow = HtmlFlow(sheet, contentWidth, image, baseSize = 12f)
        val blocks = flow.convert(root)
        return FlowDoc(listOf(Section(setup, blocks, start = SectionStart.NextPage)), format = format, imageCount = flow.images)
    }

    private fun collectCss(n: XmlNode, sheet: CssSheet) {
        val local = n.name.substringAfter(':').lowercase()
        if (local == "style") sheet.add(n.deepText())
        if (local == "body") return
        for (k in n.kids) collectCss(k, sheet)
    }

    /** @page bildirimlerinden sayfa; tanınmayan değerlerde A4 ve 2 cm kenar. */
    internal fun pageSetup(page: Map<String, String>): PageSetup {
        var width = 595.3f
        var height = 841.9f
        page["size"]?.lowercase()?.split(RX_HTMLREADER_2)?.filter { it.isNotEmpty() }?.let { parts ->
            val lengths = parts.mapNotNull { length(it) }
            when {
                lengths.size >= 2 -> { width = lengths[0]; height = lengths[1] }
                "letter" in parts -> { width = 612f; height = 792f }
                "legal" in parts -> { width = 612f; height = 1008f }
                "a5" in parts -> { width = 419.5f; height = 595.3f }
                "a3" in parts -> { width = 841.9f; height = 1190.6f }
            }
            if ("landscape" in parts && width < height) { val t = width; width = height; height = t }
        }
        width = width.coerceIn(144f, 3000f)
        height = height.coerceIn(144f, 3000f)
        val m = FloatArray(4) { 56.7f }
        page["margin"]?.split(RX_HTMLREADER_2)?.mapNotNull { length(it) }?.let { v ->
            when (v.size) {
                1 -> m.fill(v[0])
                2 -> { m[0] = v[0]; m[2] = v[0]; m[1] = v[1]; m[3] = v[1] }
                3 -> { m[0] = v[0]; m[1] = v[1]; m[3] = v[1]; m[2] = v[2] }
                4 -> for (k in 0..3) m[k] = v[k]
            }
        }
        listOf("margin-top", "margin-right", "margin-bottom", "margin-left").forEachIndexed { k, key -> page[key]?.let { length(it) }?.let { m[k] = it } }
        for (k in 0..3) m[k] = m[k].coerceIn(0f, (if (k % 2 == 0) height else width) / 3f)
        val header = page["mso-header-margin"]?.let { length(it) } ?: 36f
        val footer = page["mso-footer-margin"]?.let { length(it) } ?: 36f
        return PageSetup(width, height, m[0], m[2], m[3], m[1], header, footer)
    }

    private fun length(v: String): Float? {
        val s = v.trim().lowercase()
        if (s == "0") return 0f
        val m = RX_HTMLREADER_3.find(s) ?: return null
        val x = m.groupValues[1].parseFloatOrNull() ?: return null
        return when (m.groupValues[2]) {
            "pt" -> x
            "px" -> x * 0.75f
            "in" -> x * 72f
            "cm" -> x * 72f / 2.54f
            "mm" -> x * 72f / 25.4f
            else -> x * 12f
        }
    }
}

/** MHT arşivi: ilk HTML parçası belge, diğer parçalar konum ya da kimlikleriyle. */
internal class Mht(val html: ByteArray, val charset: Charset?, private val base: String, private val parts: Map<String, ByteArray>) {
    private val images = HashMap<String, ImageRef?>()

    /** Belgedeki [src] başvurusunun gösterdiği resim. */
    fun find(src: String): ImageRef? = images.getOrPut(src) {
        val s = src.trim()
        val bytes = parts[s] ?: parts[s.removePrefix("cid:")] ?: parts[resolve(s)]
            ?: s.substringAfterLast('/').substringAfterLast('\\').takeIf { it.isNotEmpty() }?.let { name ->
                parts.entries.firstOrNull { it.key.substringAfterLast('/').substringAfterLast('\\').equals(name, ignoreCase = true) }?.value
            }
        bytes?.takeIf { it.isNotEmpty() }?.let { ImageRef(it) }
    }

    private fun resolve(src: String): String =
        if (base.isEmpty() || "://" in src) src else base.substringBeforeLast('/') + "/" + src

    companion object {
        private const val MAX_PARTS = 2000

        fun parse(bytes: ByteArray): Mht? {
            val headerEnd = headerEnd(bytes, 0) ?: return null
            val headers = headers(String(bytes, 0, headerEnd.first, Charsets.ISO_8859_1))
            val type = headers["content-type"].orEmpty()
            val boundary = param(type, "boundary") ?: return single(bytes, headerEnd.second, headers)
            val marker = ("--$boundary").toByteArray(Charsets.ISO_8859_1)
            var pos = indexOf(bytes, marker, headerEnd.second)
            val parts = HashMap<String, ByteArray>()
            var html: ByteArray? = null
            var charset: Charset? = null
            var base = ""
            var count = 0
            while (pos >= 0 && count++ < MAX_PARTS) {
                var start = pos + marker.size
                if (start + 1 < bytes.size && bytes[start] == '-'.code.toByte() && bytes[start + 1] == '-'.code.toByte()) break
                while (start < bytes.size && (bytes[start] == '\r'.code.toByte() || bytes[start] == '\n'.code.toByte())) start++
                val next = indexOf(bytes, marker, start)
                val end = if (next < 0) bytes.size else next
                val he = headerEnd(bytes, start)
                if (he != null && he.second <= end) {
                    val h = headers(String(bytes, start, he.first - start, Charsets.ISO_8859_1))
                    val body = decodeBody(bytes, he.second, trimEnd(bytes, he.second, end), h["content-transfer-encoding"])
                    val ct = h["content-type"].orEmpty().lowercase()
                    val location = h["content-location"]?.trim()
                    if (html == null && ct.startsWith("text/html")) {
                        html = body
                        charset = param(h["content-type"].orEmpty(), "charset")?.let { HtmlParser.charsetOf(it) }
                        base = location.orEmpty()
                    } else {
                        location?.let { parts[it] = body }
                        h["content-id"]?.trim()?.removePrefix("<")?.removeSuffix(">")?.let { parts[it] = body }
                    }
                }
                pos = next
            }
            val doc = html ?: return null
            return Mht(doc, charset, base, parts)
        }

        private fun single(bytes: ByteArray, bodyStart: Int, headers: Map<String, String>): Mht? {
            val ct = headers["content-type"].orEmpty()
            if (!ct.lowercase().startsWith("text/html")) return null
            val body = decodeBody(bytes, bodyStart, bytes.size, headers["content-transfer-encoding"])
            return Mht(body, param(ct, "charset")?.let { HtmlParser.charsetOf(it) }, "", emptyMap())
        }

        private fun trimEnd(bytes: ByteArray, start: Int, end: Int): Int {
            var e = end
            while (e > start && (bytes[e - 1] == '\r'.code.toByte() || bytes[e - 1] == '\n'.code.toByte())) e--
            return e
        }

        /** Başlıkların sonu: (başlık bitişi, gövde başlangıcı); boş satır yoksa null. */
        private fun headerEnd(bytes: ByteArray, from: Int): Pair<Int, Int>? {
            var i = from
            val limit = minOf(bytes.size, from + 64 * 1024)
            while (i < limit) {
                if (bytes[i] == '\n'.code.toByte()) {
                    if (i + 1 < bytes.size && bytes[i + 1] == '\n'.code.toByte()) return i to i + 2
                    if (i + 2 < bytes.size && bytes[i + 1] == '\r'.code.toByte() && bytes[i + 2] == '\n'.code.toByte()) return i to i + 3
                }
                i++
            }
            return null
        }

        private fun headers(text: String): Map<String, String> {
            val out = HashMap<String, String>()
            var last: String? = null
            for (line in text.split('\n')) {
                val l = line.trimEnd('\r')
                if (l.isEmpty()) continue
                if ((l[0] == ' ' || l[0] == '\t') && last != null) {
                    out[last] = out[last] + " " + l.trim()
                    continue
                }
                val c = l.indexOf(':')
                if (c <= 0) continue
                last = l.substring(0, c).trim().lowercase()
                out[last] = l.substring(c + 1).trim()
            }
            return out
        }

        private fun param(header: String, name: String): String? {
            val m = Regex("(?i)\\b$name\\s*=\\s*(\"([^\"]*)\"|([^;\\s]+))").find(header) ?: return null
            return m.groupValues[2].ifEmpty { m.groupValues[3] }.takeIf { it.isNotEmpty() }
        }

        private fun decodeBody(bytes: ByteArray, start: Int, end: Int, encoding: String?): ByteArray {
            val raw = bytes.copyOfRange(start, maxOf(start, end))
            return when (encoding?.trim()?.lowercase()) {
                "base64" -> com.eayd.arkive.doc.xml.Base64.decode(String(raw, Charsets.ISO_8859_1)) ?: ByteArray(0)
                "quoted-printable" -> quotedPrintable(raw)
                else -> raw
            }
        }

        private fun quotedPrintable(raw: ByteArray): ByteArray {
            val out = java.io.ByteArrayOutputStream(raw.size)
            var i = 0
            while (i < raw.size) {
                val b = raw[i]
                if (b == '='.code.toByte()) {
                    if (i + 1 < raw.size && raw[i + 1] == '\n'.code.toByte()) { i += 2; continue }
                    if (i + 2 < raw.size && raw[i + 1] == '\r'.code.toByte() && raw[i + 2] == '\n'.code.toByte()) { i += 3; continue }
                    if (i + 2 < raw.size) {
                        val hi = Character.digit(raw[i + 1].toInt().toChar(), 16)
                        val lo = Character.digit(raw[i + 2].toInt().toChar(), 16)
                        if (hi >= 0 && lo >= 0) {
                            out.write(hi * 16 + lo)
                            i += 3
                            continue
                        }
                    }
                }
                out.write(b.toInt())
                i++
            }
            return out.toByteArray()
        }

        private fun indexOf(bytes: ByteArray, what: ByteArray, from: Int): Int {
            if (what.isEmpty()) return -1
            var i = maxOf(0, from)
            val first = what[0]
            val last = bytes.size - what.size
            while (i <= last) {
                if (bytes[i] == first) {
                    var k = 1
                    while (k < what.size && bytes[i + k] == what[k]) k++
                    if (k == what.size) return i
                }
                i++
            }
            return -1
        }
    }
}

private val RX_HTMLREADER_1 = Regex("^[a-z][a-z0-9\\-]*:")
private val RX_HTMLREADER_2 = Regex("\\s+")
private val RX_HTMLREADER_3 = Regex("^(-?[0-9]*\\.?[0-9]+)(pt|px|in|cm|mm|pc)$")
