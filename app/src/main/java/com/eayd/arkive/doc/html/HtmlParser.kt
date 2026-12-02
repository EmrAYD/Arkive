package com.eayd.arkive.doc.html

import com.eayd.arkive.doc.xml.HtmlEntities
import com.eayd.arkive.doc.xml.XmlNode
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/**
 * Hoşgörülü HTML ayrıştırıcı: kapanmayan etiketler, tek etiketler (br, img ...), tırnaksız öznitelikler, yorumlar ve
 * Office'in koşullu işaretleri. Ağaç [XmlNode] olarak döner. Önekli etiketler ("o:p") "o-p" adıyla tutulur ki HTML
 * etiketleriyle karışmasın.
 */
object HtmlParser {
    private const val MAX_DEPTH = 200

    private val VOID = setOf(
        "area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr",
        "basefont", "frame", "keygen", "isindex",
    )
    private val RAW = setOf("script", "style", "textarea", "title", "xmp", "xml")
    private val CLOSES_P = setOf(
        "address", "article", "aside", "blockquote", "center", "details", "dialog", "dir", "div", "dl", "fieldset",
        "figcaption", "figure", "footer", "form", "h1", "h2", "h3", "h4", "h5", "h6", "header", "hgroup", "hr", "li",
        "main", "menu", "nav", "ol", "p", "pre", "section", "table", "ul", "dd", "dt",
    )
    private val P_SCOPE = setOf("table", "td", "th", "button", "caption", "html", "body")
    private val TABLE_SECTIONS = setOf("thead", "tbody", "tfoot")

    fun parse(bytes: ByteArray, charset: Charset? = null): XmlNode = parse(charset?.let { String(bytes, it) } ?: decode(bytes))

    fun parse(text: String): XmlNode {
        val root = XmlNode("#document", emptyMap())
        val stack = arrayListOf(root)
        val sb = StringBuilder()
        val n = text.length
        var i = 0

        fun flush() {
            if (sb.isEmpty()) return
            stack[stack.size - 1].items.add(sb.toString())
            sb.setLength(0)
        }

        fun closeIfOpen(tag: String, boundaries: Set<String>) {
            for (k in stack.size - 1 downTo 1) {
                val name = stack[k].name
                if (name == tag) {
                    while (stack.size > k) stack.removeAt(stack.size - 1)
                    return
                }
                if (name in boundaries) return
            }
        }

        fun open(name: String, attrs: Map<String, String>, selfClosing: Boolean) {
            if (name in CLOSES_P) closeIfOpen("p", P_SCOPE)
            when (name) {
                "li" -> closeIfOpen("li", setOf("ul", "ol", "menu", "table"))
                "dt", "dd" -> { closeIfOpen("dt", setOf("dl", "table")); closeIfOpen("dd", setOf("dl", "table")) }
                "tr" -> closeIfOpen("tr", setOf("table") + TABLE_SECTIONS)
                "td", "th" -> { closeIfOpen("td", setOf("tr", "table")); closeIfOpen("th", setOf("tr", "table")) }
                "thead", "tbody", "tfoot" -> for (s in TABLE_SECTIONS) closeIfOpen(s, setOf("table"))
                "option" -> closeIfOpen("option", setOf("select"))
            }
            val node = XmlNode(name, attrs)
            stack[stack.size - 1].items.add(node)
            if (selfClosing || name in VOID || stack.size >= MAX_DEPTH) return
            stack.add(node)
        }

        while (i < n) {
            val c = text[i]
            if (c == '&') {
                i = entity(text, i, sb)
                continue
            }
            if (c != '<' || i + 1 >= n) {
                sb.append(c)
                i++
                continue
            }
            val next = text[i + 1]
            when {
                text.startsWith("<!--", i) -> {
                    val end = text.indexOf("-->", i + 4)
                    i = if (end < 0) n else end + 3
                }
                text.startsWith("<![CDATA[", i) -> {
                    val end = text.indexOf("]]>", i + 9)
                    sb.append(text, i + 9, if (end < 0) n else end)
                    i = if (end < 0) n else end + 3
                }
                next == '!' || next == '?' -> {
                    val end = text.indexOf('>', i)
                    i = if (end < 0) n else end + 1
                }
                next == '/' -> {
                    var j = i + 2
                    while (j < n && (text[j].isLetterOrDigit() || text[j] == ':' || text[j] == '-' || text[j] == '_')) j++
                    val name = tagName(text.substring(i + 2, j))
                    val end = text.indexOf('>', j)
                    i = if (end < 0) n else end + 1
                    flush()
                    if (name.isNotEmpty()) closeIfOpen(name, emptySet())
                }
                next.isLetter() -> {
                    var j = i + 1
                    while (j < n && (text[j].isLetterOrDigit() || text[j] == ':' || text[j] == '-' || text[j] == '_')) j++
                    val name = tagName(text.substring(i + 1, j))
                    val attrs = HashMap<String, String>()
                    var selfClosing = false
                    while (j < n) {
                        while (j < n && text[j].isWhitespace()) j++
                        if (j >= n) break
                        if (text[j] == '>') { j++; break }
                        if (text[j] == '/') {
                            if (j + 1 < n && text[j + 1] == '>') { selfClosing = true; j += 2; break }
                            j++
                            continue
                        }
                        val ks = j
                        while (j < n && !text[j].isWhitespace() && text[j] != '=' && text[j] != '>' && !(text[j] == '/' && j + 1 < n && text[j + 1] == '>')) j++
                        val key = text.substring(ks, j).lowercase()
                        while (j < n && text[j].isWhitespace()) j++
                        var value = ""
                        if (j < n && text[j] == '=') {
                            j++
                            while (j < n && text[j].isWhitespace()) j++
                            if (j < n && (text[j] == '"' || text[j] == '\'')) {
                                val q = text[j]
                                val end = text.indexOf(q, j + 1).let { if (it < 0) n else it }
                                value = text.substring(j + 1, end)
                                j = minOf(n, end + 1)
                            } else {
                                val vs = j
                                while (j < n && !text[j].isWhitespace() && text[j] != '>') j++
                                value = text.substring(vs, j)
                            }
                        }
                        if (key.isNotEmpty() && key !in attrs) attrs[key] = if ('&' in value) decodeEntities(value) else value
                    }
                    flush()
                    i = j
                    if (name in RAW && !selfClosing) {
                        val close = indexOfIgnoreCase(text, "</$name", i)
                        val body = text.substring(i, if (close < 0) n else close)
                        val node = XmlNode(name, attrs)
                        if (body.isNotEmpty()) node.items.add(if (name == "title" || name == "textarea") decodeEntities(body) else body)
                        stack[stack.size - 1].items.add(node)
                        i = if (close < 0) n else text.indexOf('>', close).let { if (it < 0) n else it + 1 }
                    } else {
                        open(name, attrs, selfClosing)
                    }
                }
                else -> {
                    sb.append(c)
                    i++
                }
            }
        }
        flush()
        return root
    }

    private fun tagName(raw: String): String = raw.lowercase().replace(':', '-')

    private fun indexOfIgnoreCase(text: String, what: String, from: Int): Int {
        var i = from
        while (true) {
            val k = text.indexOf('<', i)
            if (k < 0) return -1
            if (text.regionMatches(k, what, 0, what.length, ignoreCase = true)) return k
            i = k + 1
        }
    }

    /** [text] içindeki karakter adlarını çözer. */
    fun decodeEntities(text: String): String {
        val sb = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            if (text[i] == '&') i = entity(text, i, sb) else sb.append(text[i++])
        }
        return sb.toString()
    }

    /** [i]'deki "&..." dizisini çözüp [sb]'ye yazar; sonraki konumu döner. Tanınmayan dizi olduğu gibi kalır. */
    private fun entity(text: String, i: Int, sb: StringBuilder): Int {
        val n = text.length
        var j = i + 1
        if (j < n && text[j] == '#') {
            j++
            val hex = j < n && (text[j] == 'x' || text[j] == 'X')
            if (hex) j++
            val start = j
            while (j < n && j - start < 8 && (if (hex) text[j].isLetterOrDigit() else text[j].isDigit())) j++
            val code = text.substring(start, j).toIntOrNull(if (hex) 16 else 10)
            if (code == null) {
                sb.append('&')
                return i + 1
            }
            if (j < n && text[j] == ';') j++
            val cp = when {
                code == 0 || code > 0x10FFFF || code in 0xD800..0xDFFF -> 0xFFFD
                code in 0x80..0x9F -> WINDOWS_1252_C1[code - 0x80]
                else -> code
            }
            sb.appendCodePoint(cp)
            return j
        }
        val start = j
        while (j < n && j - start < 32 && text[j].isLetterOrDigit()) j++
        val name = text.substring(start, j)
        val value = when (name) {
            "amp" -> "&"
            "lt" -> "<"
            "gt" -> ">"
            "quot" -> "\""
            "apos" -> "'"
            else -> if (name.isEmpty()) null else HtmlEntities.lookup(name)
        }
        if (value == null) {
            sb.append('&')
            return i + 1
        }
        sb.append(value)
        return if (j < n && text[j] == ';') j + 1 else j
    }

    /** Karakter kümesi: BOM, belgede bildirilen küme, geçerli UTF-8; hiçbiri değilse Windows-1254 (Türkçe). */
    fun decode(bytes: ByteArray): String {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()) {
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8)
        }
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte()) return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE)
        declared(bytes)?.let { return String(bytes, it) }
        return try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString()
        } catch (e: CharacterCodingException) {
            String(bytes, fallbackCharset())
        }
    }

    /** Belgenin başında bildirilen karakter kümesi (meta charset ya da XML bildirimi). */
    fun declared(bytes: ByteArray): Charset? {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        val m = RX_HTMLPARSER_1.find(head) ?: return null
        return charsetOf(m.groupValues[1])
    }

    fun charsetOf(name: String): Charset? {
        val n = name.trim().lowercase()
        if (n.startsWith("utf-16") || n == "unicode") return null
        return try { Charset.forName(n) } catch (e: Exception) { null }
    }

    fun fallbackCharset(): Charset = try { Charset.forName("windows-1254") } catch (e: Exception) { Charsets.ISO_8859_1 }

    private val WINDOWS_1252_C1 = intArrayOf(
        0x20AC, 0x81, 0x201A, 0x0192, 0x201E, 0x2026, 0x2020, 0x2021, 0x02C6, 0x2030, 0x0160, 0x2039, 0x0152, 0x8D, 0x017D, 0x8F,
        0x90, 0x2018, 0x2019, 0x201C, 0x201D, 0x2022, 0x2013, 0x2014, 0x02DC, 0x2122, 0x0161, 0x203A, 0x0153, 0x9D, 0x017E, 0x0178,
    )
}

private val RX_HTMLPARSER_1 = Regex("(?:charset|encoding)\\s*=\\s*[\"']?([A-Za-z0-9_\\-:.]+)", RegexOption.IGNORE_CASE)
