package com.eayd.arkive.doc.xml

import com.eayd.arkive.i18n.Txt
import java.io.ByteArrayInputStream
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.SAXException
import org.xml.sax.helpers.DefaultHandler

/** Belge biçimi bozuk ya da desteklenmiyor; ileti kullanıcıya gösterilebilir. */
class DocFormatException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Küçük XML ağacı. Eleman adları bilinen ad alanları için kısa önekle tutulur ("w:p", "a:t", "text:span"); SVG ve
 * XHTML öneksizdir. [items] alt elemanları ve metinleri sırasıyla tutar.
 */
class XmlNode(val name: String, val attrs: Map<String, String>) {
    internal val items = ArrayList<Any>(2)
    private var kidsCache: List<XmlNode>? = null

    /** Alt elemanlar (ilk istekte hesaplanır; ağaç kurulduktan sonra çağrılmalı). */
    val kids: List<XmlNode>
        get() = kidsCache ?: (if (items.any { it is XmlNode }) items.filterIsInstance<XmlNode>() else emptyList()).also { kidsCache = it }

    /** Doğrudan içindeki metin. */
    val text: String
        get() {
            var single: String? = null
            var sb: StringBuilder? = null
            for (i in items) if (i is String) {
                if (single == null) single = i
                else (sb ?: StringBuilder(single).also { sb = it }).append(i)
            }
            return sb?.toString() ?: single ?: ""
        }

    /** Tüm alt ağaçtaki metin. */
    fun deepText(): String {
        val sb = StringBuilder()
        fun walk(n: XmlNode) {
            for (i in n.items) if (i is String) sb.append(i) else walk(i as XmlNode)
        }
        walk(this)
        return sb.toString()
    }

    /** Sıralı içerik: [XmlNode] ya da [String]. */
    val content: List<Any> get() = items

    operator fun get(key: String): String? = attrs[key]

    fun attr(key: String): String? = attrs[key]

    fun child(name: String): XmlNode? {
        for (i in items) if (i is XmlNode && i.name == name) return i
        return null
    }

    fun children(name: String): List<XmlNode> = kids.filter { it.name == name }

    /** Yol boyunca ilk eşleşen: path("a:graphic", "a:graphicData"). */
    fun path(vararg names: String): XmlNode? {
        var n: XmlNode = this
        for (name in names) n = n.child(name) ?: return null
        return n
    }

    /** Alt ağaçta ilk eşleşen eleman. */
    fun find(name: String): XmlNode? {
        for (k in kids) {
            if (k.name == name) return k
            k.find(name)?.let { return it }
        }
        return null
    }

    /** Alt ağaçtaki tüm eşleşenler (iç içe olanlar dahil). */
    fun findAll(name: String, out: MutableList<XmlNode> = ArrayList()): List<XmlNode> {
        for (k in kids) {
            if (k.name == name) out.add(k)
            k.findAll(name, out)
        }
        return out
    }

    /** "w:b" gibi açık/kapalı öğe: yoksa null, val yok ya da true/1/on ise true. */
    fun isOn(key: String = "val"): Boolean = when (attrs[key]?.lowercase()) {
        null, "1", "true", "on" -> true
        else -> false
    }

    val localName: String get() = name.substringAfter(':')

    override fun toString(): String = "<$name ${attrs.entries.joinToString(" ") { "${it.key}=\"${it.value}\"" }}>"
}

object Xml {
    private const val MAX_DEPTH = 256

    private val PREFIXES: Map<String, String> = buildMap {
        val ooxml = "http://schemas.openxmlformats.org/"
        put(ooxml + "wordprocessingml/2006/main", "w")
        put("http://purl.oclc.org/ooxml/wordprocessingml/main", "w")
        put(ooxml + "drawingml/2006/main", "a")
        put("http://purl.oclc.org/ooxml/drawingml/main", "a")
        put(ooxml + "drawingml/2006/wordprocessingDrawing", "wp")
        put("http://purl.oclc.org/ooxml/drawingml/wordprocessingDrawing", "wp")
        put(ooxml + "drawingml/2006/picture", "pic")
        put("http://purl.oclc.org/ooxml/drawingml/picture", "pic")
        put(ooxml + "drawingml/2006/chart", "c")
        put("http://purl.oclc.org/ooxml/drawingml/chart", "c")
        put(ooxml + "drawingml/2006/chartDrawing", "cdr")
        put(ooxml + "drawingml/2006/diagram", "dgm")
        put(ooxml + "drawingml/2006/spreadsheetDrawing", "xdr")
        put("http://purl.oclc.org/ooxml/drawingml/spreadsheetDrawing", "xdr")
        put(ooxml + "presentationml/2006/main", "p")
        put("http://purl.oclc.org/ooxml/presentationml/main", "p")
        put(ooxml + "spreadsheetml/2006/main", "x")
        put("http://purl.oclc.org/ooxml/spreadsheetml/main", "x")
        put("http://schemas.microsoft.com/office/excel/2006/2", "x")
        put(ooxml + "officeDocument/2006/relationships", "r")
        put("http://purl.oclc.org/ooxml/officeDocument/relationships", "r")
        put(ooxml + "package/2006/relationships", "")
        put(ooxml + "package/2006/content-types", "")
        put(ooxml + "officeDocument/2006/math", "m")
        put(ooxml + "markup-compatibility/2006", "mc")
        put(ooxml + "officeDocument/2006/sharedTypes", "s")
        put("http://schemas.microsoft.com/office/word/2010/wordprocessingShape", "wps")
        put("http://schemas.microsoft.com/office/word/2010/wordprocessingGroup", "wpg")
        put("http://schemas.microsoft.com/office/word/2010/wordprocessingCanvas", "wpc")
        put("http://schemas.microsoft.com/office/word/2010/wordml", "w14")
        put("http://schemas.microsoft.com/office/word/2012/wordml", "w15")
        put("http://schemas.microsoft.com/office/drawing/2010/main", "a14")
        put("http://schemas.microsoft.com/office/drawing/2008/diagram", "dsp")
        put("http://schemas.microsoft.com/office/drawing/2014/chartex", "cx")
        put("http://schemas.microsoft.com/office/drawing/2010/wordprocessingDrawing", "wp14")
        put("http://schemas.microsoft.com/office/powerpoint/2010/main", "p14")
        put("urn:schemas-microsoft-com:vml", "v")
        put("urn:schemas-microsoft-com:office:office", "o")
        put("urn:schemas-microsoft-com:office:word", "w10")
        put("urn:schemas-microsoft-com:office:excel", "xv")
        put("urn:schemas-microsoft-com:office:powerpoint", "pvml")
        val odf = "urn:oasis:names:tc:opendocument:xmlns:"
        for (p in listOf("office", "style", "text", "table", "chart", "presentation", "dr3d", "form", "script", "meta", "manifest")) {
            put("$odf$p:1.0", p)
        }
        put(odf + "drawing:1.0", "draw")
        put(odf + "xsl-fo-compatible:1.0", "fo")
        put(odf + "svg-compatible:1.0", "svg")
        put(odf + "datastyle:1.0", "number")
        put(odf + "container", "")
        put("urn:org:documentfoundation:names:experimental:office:xmlns:loext:1.0", "loext")
        put("http://www.w3.org/1999/xlink", "xlink")
        put("http://purl.org/dc/elements/1.1/", "dc")
        put("http://www.w3.org/XML/1998/namespace", "xml")
        put("http://www.w3.org/2000/svg", "")
        put("http://www.w3.org/1999/xhtml", "")
        put("http://www.idpf.org/2007/opf", "")
        put("http://www.daisy.org/z3986/2005/ncx/", "")
        put("http://www.idpf.org/2007/ops", "epub")
    }

    /** Öznitelikleri öneksiz tutulan OOXML ad alanları (w:val → "val"). */
    private val PLAIN_ATTRIBUTES = setOf("w", "a", "wp", "pic", "c", "cdr", "dgm", "xdr", "p", "x", "s", "m", "wps", "wpg", "dsp", "cx", "ct", "rel", "")

    private fun prefixOf(uri: String?, qName: String?): String {
        if (uri.isNullOrEmpty()) return ""
        PREFIXES[uri]?.let { return it }
        val q = qName.orEmpty()
        return if (':' in q) q.substringBefore(':') else ""
    }

    /** Eleman adını [parse] ile aynı biçimde verir. */
    fun nameOf(uri: String?, localName: String?, qName: String?): String {
        val local = localName?.takeIf { it.isNotEmpty() } ?: qName?.substringAfter(':').orEmpty()
        val prefix = prefixOf(uri, qName)
        return if (prefix.isEmpty()) local else "$prefix:$local"
    }

    /** Öznitelik anahtarı: OOXML ana ad alanlarında öneksiz, diğerlerinde önekli ("r:id", "text:style-name"). */
    fun attributeKey(attributes: Attributes, i: Int): String {
        val local = attributes.getLocalName(i)?.takeIf { it.isNotEmpty() } ?: attributes.getQName(i).substringAfter(':')
        val uri = attributes.getURI(i)
        if (uri.isNullOrEmpty()) return local
        val prefix = prefixOf(uri, attributes.getQName(i))
        return if (prefix in PLAIN_ATTRIBUTES) local else "$prefix:$local"
    }

    /**
     * XML'i ağaca çevirir. [keepWhitespace] false ise elemanlar arasındaki yalnızca boşluk metinler atılır (OOXML).
     * [html] true ise HTML adlı karakter varlıkları (&nbsp; vb.) tanınır.
     */
    fun parse(bytes: ByteArray, keepWhitespace: Boolean = false, html: Boolean = false): XmlNode {
        val handler = TreeHandler(keepWhitespace)
        stream(bytes, handler, html)
        return handler.root ?: throw DocFormatException(Txt.docs.xmlEmpty)
    }

    /** Ağaç kurmadan okur; büyük dosyalar içindir. */
    fun stream(bytes: ByteArray, handler: DefaultHandler, html: Boolean = false) {
        if (bytes.size >= 2) {
            val b0 = bytes[0].toInt() and 0xFF
            val b1 = bytes[1].toInt() and 0xFF
            if ((b0 == 0xFF && b1 == 0xFE) || (b0 == 0xFE && b1 == 0xFF)) {
                return stream(utf16ToUtf8(bytes), handler, html)
            }
        }
        val clean = Sanitizer.clean(bytes, html)

        val factory = SAXParserFactory.newInstance()
        factory.isNamespaceAware = true
        factory.isValidating = false
        for ((feature, value) in listOf(
            "http://apache.org/xml/features/disallow-doctype-decl" to true,
            "http://xml.org/sax/features/external-general-entities" to false,
            "http://xml.org/sax/features/external-parameter-entities" to false,
            "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
        )) {
            try { factory.setFeature(feature, value) } catch (e: Exception) { }
        }
        try {
            val reader = factory.newSAXParser().xmlReader
            reader.contentHandler = handler
            reader.errorHandler = handler
            reader.entityResolver = org.xml.sax.EntityResolver { _, _ -> InputSource(java.io.StringReader("")) }
            reader.parse(InputSource(ByteArrayInputStream(clean)))
        } catch (e: StopParsing) {
            return
        } catch (e: SAXException) {
            throw DocFormatException(Txt.docs.xmlUnreadableWith(e.message), e)
        } catch (e: java.io.IOException) {
            throw DocFormatException(Txt.docs.xmlUnreadable, e)
        }
    }

    private fun utf16ToUtf8(bytes: ByteArray): ByteArray {
        val text = String(bytes, Charsets.UTF_16)
        return text.replaceFirst(RX_XML_1, "encoding=\"UTF-8\"").toByteArray(Charsets.UTF_8)
    }

    /** Okuyucu yeterince veri topladığında atar; ayrıştırma hatasız biter. */
    class StopParsing : SAXException("stop")

    /** Bu kadar iç içe tablodan sonra daha derindeki tablo yapısı atlanır, içerikleri son hücrede paragraf olarak kalır. */
    private const val MAX_TABLE_NEST = 24

    private val TABLES = setOf("w:tbl", "table:table")
    private val TABLE_PARTS = setOf("w:tr", "w:tc", "table:table-row", "table:table-cell", "table:covered-table-cell", "table:table-rows", "table:table-header-rows")
    private val TABLE_PROPS = setOf("w:tblPr", "w:tblGrid", "w:trPr", "w:tcPr", "w:tblPrEx", "table:table-column", "table:table-columns", "table:table-header-columns")

    private class TreeHandler(private val keepWhitespace: Boolean) : DefaultHandler() {
        var root: XmlNode? = null
        private val stack = ArrayList<XmlNode>()
        private val pushed = ArrayList<Boolean>()
        private var tableDepth = 0
        private var elidedTables = 0
        private var skipping = 0
        private val text = StringBuilder()
        private val names = XmlNames()
        private val shared = HashMap<String, String>()

        /** Kısa ve sık tekrarlanan değerler tek kopya tutulur (büyük belgelerde bellek). */
        private fun share(v: String): String {
            if (v.length > 24) return v
            return shared.getOrPut(v) { v }
        }

        private fun elementName(uri: String?, localName: String?, qName: String?): String = names.element(uri, localName, qName)

        private fun attrKey(attributes: Attributes, i: Int): String = names.attribute(attributes, i)

        /** Biriken metni üstteki elemana ekler; [betweenElements] ise yalnızca boşluksa atılır. */
        private fun flushText(betweenElements: Boolean) {
            if (text.isEmpty()) return
            if (stack.isNotEmpty()) {
                val top = stack[stack.size - 1]
                val blank = !keepWhitespace && text.isBlank()
                if (!blank || !(betweenElements || top.items.any { it is XmlNode })) top.items.add(share(text.toString()))
            }
            text.setLength(0)
        }

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes?) {
            if (skipping > 0) {
                skipping++
                return
            }
            if (stack.size >= MAX_DEPTH) throw SAXException(Txt.docs.xmlTooDeep)
            flushText(betweenElements = true)
            val name = elementName(uri, localName, qName)
            if (elidedTables > 0 && name in TABLE_PROPS) {
                skipping = 1
                return
            }
            val isTable = name in TABLES
            if ((isTable && tableDepth >= MAX_TABLE_NEST) || (elidedTables > 0 && name in TABLE_PARTS)) {
                if (isTable) elidedTables++
                pushed.add(false)
                return
            }
            if (isTable) tableDepth++
            val map: Map<String, String> = if (attributes == null || attributes.length == 0) emptyMap() else {
                val data = arrayOfNulls<String>(attributes.length * 2)
                var n = 0
                for (i in 0 until attributes.length) {
                    val key = attrKey(attributes, i)
                    val value = share(attributes.getValue(i))
                    var k = 0
                    while (k < n && data[k] != key) k += 2
                    data[k] = key
                    data[k + 1] = value
                    if (k == n) n += 2
                }
                @Suppress("UNCHECKED_CAST")
                AttrMap((if (n == data.size) data else data.copyOf(n)) as Array<String>)
            }
            val node = XmlNode(name, map)
            if (stack.isEmpty()) root = node else stack[stack.size - 1].items.add(node)
            stack.add(node)
            pushed.add(true)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            if (skipping > 0) {
                skipping--
                return
            }
            flushText(betweenElements = false)
            val wasPushed = if (pushed.isEmpty()) true else pushed.removeAt(pushed.size - 1)
            if (!wasPushed) {
                if (elementName(uri, localName, qName) in TABLES) elidedTables--
                return
            }
            if (stack.isNotEmpty()) {
                val node = stack.removeAt(stack.size - 1)
                node.items.trimToSize()
                if (node.name in TABLES) tableDepth--
            }
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (skipping > 0) return
            text.append(ch, start, length)
        }
    }
}

/** Salt okunur küçük öznitelik tablosu: anahtar ve değerler yan yana dizide; arama doğrusal (çoğu elemanda 1-5 öznitelik). */
internal class AttrMap(private val data: Array<String>) : AbstractMap<String, String>() {
    override val size: Int get() = data.size / 2

    override fun get(key: String): String? {
        var i = 0
        while (i < data.size) {
            if (data[i] == key) return data[i + 1]
            i += 2
        }
        return null
    }

    override fun containsKey(key: String): Boolean = get(key) != null

    override val entries: Set<Map.Entry<String, String>>
        get() = object : AbstractSet<Map.Entry<String, String>>() {
            override val size: Int get() = data.size / 2
            override fun iterator(): Iterator<Map.Entry<String, String>> = object : Iterator<Map.Entry<String, String>> {
                private var i = 0
                override fun hasNext(): Boolean = i < data.size
                override fun next(): Map.Entry<String, String> {
                    if (i >= data.size) throw NoSuchElementException()
                    val e = Entry(data[i], data[i + 1])
                    i += 2
                    return e
                }
            }
        }

    private class Entry(override val key: String, override val value: String) : Map.Entry<String, String>
}

/**
 * DOCTYPE bildirimlerini güvenle kaldırır: iç alt kümede yalnızca düz metin değerli varlıklar (Illustrator SVG'leri
 * gibi) tek geçişte açılır; dış varlıklar hiç okunmadan boşaltılır, iç içe varlıklar reddedilir.
 */
internal object Sanitizer {
    private val ENTITY = Regex("<!ENTITY\\s+([A-Za-z_][\\w.-]*)\\s+(\"([^\"]*)\"|'([^']*)')\\s*>")

    /** Dış varlıklar (SYSTEM, PUBLIC) hiç çözülmez; başvuruları boş metne döner. */
    private val EXTERNAL = Regex("<!ENTITY\\s+([A-Za-z_][\\w.-]*)\\s+(?:SYSTEM|PUBLIC)\\s+(?:\"[^\"]*\"|'[^']*')(?:\\s+(?:\"[^\"]*\"|'[^']*'))?\\s*>")

    fun clean(bytes: ByteArray, html: Boolean): ByteArray {
        val head = String(bytes, 0, minOf(bytes.size, 8192), Charsets.ISO_8859_1)
        val idx = head.indexOf("<!DOCTYPE", ignoreCase = true)
        if (idx < 0 && !html) return bytes
        var text = String(bytes, Charsets.UTF_8)
        val entities = HashMap<String, String>()
        if (idx >= 0) {
            val start = text.indexOf("<!DOCTYPE", ignoreCase = true)
            val bracket = text.indexOf('[', start)
            val close = text.indexOf('>', start)
            if (close < 0) throw DocFormatException(Txt.docs.xmlUnsafe)
            val end: Int
            if (bracket in 0 until close) {
                val subsetEnd = text.indexOf("]", bracket)
                if (subsetEnd < 0) throw DocFormatException(Txt.docs.xmlUnsafe)
                val subset = text.substring(bracket + 1, subsetEnd)
                for (m in EXTERNAL.findAll(subset)) entities[m.groupValues[1]] = ""
                for (m in ENTITY.findAll(subset)) {
                    val value = m.groupValues[3].ifEmpty { m.groupValues[4] }
                    if ('&' in value || '<' in value || value.length > 4096) throw DocFormatException(Txt.docs.xmlUnsafe)
                    entities[m.groupValues[1]] = value
                }
                val rest = subset.replace(ENTITY, "").replace(EXTERNAL, "").replace(RX_XML_2, "")
                if (rest.contains("<!")) throw DocFormatException(Txt.docs.xmlUnsafe)
                end = text.indexOf('>', subsetEnd).takeIf { it >= 0 } ?: throw DocFormatException(Txt.docs.xmlUnsafe)
            } else {
                end = close
            }
            text = text.substring(0, start) + text.substring(end + 1)
        }
        if (entities.isNotEmpty() || html) {
            val sb = StringBuilder(text.length)
            var i = 0
            while (i < text.length) {
                val c = text[i]
                if (c == '&') {
                    val semi = text.indexOf(';', i)
                    if (semi > i + 1 && semi - i < 40) {
                        val name = text.substring(i + 1, semi)
                        val value = entities[name] ?: if (html) HtmlEntities.lookup(name) else null
                        if (value != null && name !in XML_ENTITIES) {
                            sb.append(escape(value))
                            i = semi + 1
                            continue
                        }
                    }
                }
                sb.append(c)
                i++
            }
            text = sb.toString()
        }
        return text.toByteArray(Charsets.UTF_8)
    }

    private val XML_ENTITIES = setOf("lt", "gt", "amp", "quot", "apos")

    private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;")
}

private val RX_XML_1 = Regex("encoding=[\"'][^\"']*[\"']")
private val RX_XML_2 = Regex("<!--.*?-->", RegexOption.DOT_MATCHES_ALL)

/**
 * Eleman ve öznitelik adlarının [Xml.parse] biçimindeki karşılıkları, ad alanı başına önbellekli. Akışla okuyan
 * işleyiciler her eleman için yeni yazı üretmesin diye kullanılır.
 */
class XmlNames {
    private val elements = HashMap<String, HashMap<String, String>>()
    private val attributes = HashMap<String, HashMap<String, String>>()

    fun element(uri: String?, localName: String?, qName: String?): String {
        val local = localName?.takeIf { it.isNotEmpty() } ?: return Xml.nameOf(uri, localName, qName)
        val byLocal = elements.getOrPut(uri.orEmpty()) { HashMap() }
        return byLocal.getOrPut(local) { Xml.nameOf(uri, localName, qName) }
    }

    fun attribute(a: Attributes, i: Int): String {
        val local = a.getLocalName(i)
        if (local.isNullOrEmpty()) return Xml.attributeKey(a, i)
        val byLocal = attributes.getOrPut(a.getURI(i).orEmpty()) { HashMap() }
        return byLocal.getOrPut(local) { Xml.attributeKey(a, i) }
    }
}
