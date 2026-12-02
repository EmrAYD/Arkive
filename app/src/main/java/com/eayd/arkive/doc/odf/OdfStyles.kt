package com.eayd.arkive.doc.odf

import com.eayd.arkive.doc.flow.BorderLine
import com.eayd.arkive.doc.flow.BorderStyle
import com.eayd.arkive.doc.font.FontGeneric
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.CssColor
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull

/** ODF uzunlukları ("2cm", "1in", "12pt", "10mm", "3px") → nokta. */
object OdfUnits {
    fun length(v: String?): Float? {
        val s = v?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        var i = s.length
        while (i > 0 && !s[i - 1].isDigit() && s[i - 1] != '.') i--
        val num = s.substring(0, i).parseFloatOrNull() ?: return null
        return when (s.substring(i).lowercase()) {
            "pt", "" -> num
            "cm" -> num * 72f / 2.54f
            "mm" -> num * 72f / 25.4f
            "in", "inch" -> num * 72f
            "pc" -> num * 12f
            "px" -> num * 0.75f
            "em" -> num * 12f
            else -> null
        }
    }

    fun percent(v: String?): Float? {
        val s = v?.trim() ?: return null
        if (!s.endsWith("%")) return null
        return s.removeSuffix("%").parseFloatOrNull()?.let { it / 100f }
    }

    fun color(v: String?): Int? {
        val s = v?.trim() ?: return null
        if (s.isEmpty() || s == "transparent") return null
        return CssColor.parse(s, Argb.BLACK)
    }

    /** "0.06pt solid #000000" → kenarlık; "none" ise null. */
    fun border(v: String?, lineWidth: String? = null): BorderLine? {
        val s = v?.trim() ?: return null
        if (s.isEmpty() || s == "none" || s == "hidden") return null
        var width = 0.75f
        var style = BorderStyle.Single
        var color = com.eayd.arkive.doc.page.Argb.BLACK
        for (part in s.split(RX_ODFSTYLES_1)) {
            val l = length(part)
            when {
                l != null && part.any { it.isLetter() } -> width = l
                part == "double" -> style = BorderStyle.Double
                part == "dotted" -> style = BorderStyle.Dotted
                part == "dashed" -> style = BorderStyle.Dashed
                part == "solid" -> style = BorderStyle.Single
                part == "groove" || part == "ridge" || part == "inset" || part == "outset" -> style = BorderStyle.ThreeD
                else -> CssColor.parse(part, Argb.BLACK)?.let { color = it }
            }
        }
        if (style == BorderStyle.Double && lineWidth != null) {
            val parts = lineWidth.trim().split(RX_ODFSTYLES_1).mapNotNull { length(it) }
            if (parts.isNotEmpty()) width = parts.sum()
        }
        return BorderLine(width.coerceIn(0.25f, 12f), color, style)
    }

    /** Resmin doğal boyutu (nokta): PNG pHYs ya da JPEG JFIF çözünürlüğüyle, yoksa 96 dpi. */
    fun imageSize(ref: ImageRef): Pair<Float, Float>? {
        val info = ref.info
        if (info.displayWidth <= 0 || info.displayHeight <= 0) return null
        val (dx, dy) = dpi(ref.bytes) ?: (96f to 96f)
        val w = info.width * 72f / dx
        val h = info.height * 72f / dy
        return if (info.orientation in 5..8) h to w else w to h
    }

    private fun dpi(b: ByteArray): Pair<Float, Float>? {
        fun u32(i: Int) = ((b[i].toInt() and 0xFF) shl 24) or ((b[i + 1].toInt() and 0xFF) shl 16) or ((b[i + 2].toInt() and 0xFF) shl 8) or (b[i + 3].toInt() and 0xFF)
        fun u16(i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
        if (b.size > 24 && b[0] == 0x89.toByte() && b[1] == 'P'.code.toByte()) {
            var i = 8
            while (i + 8 <= b.size && i < 1 shl 20) {
                val len = u32(i)
                if (len < 0) return null
                val type = String(b, i + 4, 4, Charsets.ISO_8859_1)
                if (type == "pHYs" && i + 17 <= b.size) {
                    if (b[i + 16].toInt() != 1) return null
                    val x = u32(i + 8) * 0.0254f
                    val y = u32(i + 12) * 0.0254f
                    return if (x >= 10f && y >= 10f) x to y else null
                }
                if (type == "IDAT" || type == "IEND") return null
                i += 12 + len
            }
            return null
        }
        if (b.size > 20 && b[0] == 0xFF.toByte() && b[1] == 0xD8.toByte() && b[2] == 0xFF.toByte() && b[3] == 0xE0.toByte() &&
            String(b, 6, 4, Charsets.ISO_8859_1) == "JFIF"
        ) {
            val unit = b[13].toInt()
            val x = u16(14).toFloat()
            val y = u16(16).toFloat()
            if (x < 1f || y < 1f) return null
            return when (unit) {
                1 -> if (x >= 10f) x to y else null
                2 -> x * 2.54f to y * 2.54f
                else -> null
            }
        }
        return null
    }

    /** fo:clip="rect(üst, sağ, alt, sol)" → kırpma oranları (resmin doğal boyutuna göre). */
    fun crop(clip: String?, ref: ImageRef): Box? {
        val c = clip?.trim()?.takeIf { it.startsWith("rect(") } ?: return null
        val parts = c.removePrefix("rect(").removeSuffix(")").split(',', ' ').filter { it.isNotBlank() }.map { length(it) ?: 0f }
        if (parts.size != 4 || parts.all { it == 0f }) return null
        val (w, h) = imageSize(ref) ?: return null
        return Box(parts[3] / w, parts[0] / h, parts[1] / w, parts[2] / h)
    }
}

/** ODF stili: aile, üst stil ve özellik grupları (paragraph-properties, text-properties ...). */
class OdfStyle(
    val name: String,
    val family: String,
    val parent: String?,
    val props: Map<String, Map<String, String>>,
    val node: XmlNode,
    val masterPage: String?,
    val listStyle: String?,
)

/**
 * ODF stil tablosu: varsayılan stiller, adlı stiller ve otomatik stiller (içerik ve styles.xml ayrı ayrı), font
 * yüzleri, liste stilleri, sayfa düzenleri ve ana sayfalar.
 */
class OdfStyles(styles: XmlNode?, content: XmlNode?) {
    private val defaults = HashMap<String, OdfStyle>()
    private val named = HashMap<String, OdfStyle>()
    private val autoContent = HashMap<String, OdfStyle>()
    private val autoStyles = HashMap<String, OdfStyle>()
    val fonts = HashMap<String, Pair<String, FontGeneric?>>()
    val listStyles = HashMap<String, XmlNode>()
    val pageLayouts = HashMap<String, XmlNode>()
    val masterPages = LinkedHashMap<String, XmlNode>()

    /** Çizim tanımları (geçiş, tarama, döşeme resmi, ok ucu, kesik çizgi, saydamlık geçişi): "öğe adı|draw:name". */
    private val drawing = HashMap<String, XmlNode>()

    /** Katmanlar (draw:layer) adıyla. */
    val layers = HashMap<String, XmlNode>()
    private val cache = HashMap<String, Map<String, String>>()

    init {
        for (root in listOfNotNull(styles, content)) {
            root.child("office:font-face-decls")?.let { decls ->
                for (f in decls.children("style:font-face")) {
                    val name = f["style:name"] ?: continue
                    val family = f["svg:font-family"]?.trim('\'', '"') ?: name
                    val generic = when (f["style:font-family-generic"]) {
                        "roman" -> FontGeneric.Serif
                        "swiss" -> FontGeneric.Sans
                        "modern" -> FontGeneric.Mono
                        else -> if (f["style:font-pitch"] == "fixed") FontGeneric.Mono else null
                    }
                    fonts[name] = family to generic
                }
            }
        }
        styles?.child("office:styles")?.let { read(it, named, isDefault = true) }
        styles?.child("office:automatic-styles")?.let { read(it, autoStyles, isDefault = false) }
        content?.child("office:automatic-styles")?.let { read(it, autoContent, isDefault = false) }
        styles?.child("office:master-styles")?.let { ms ->
            for (m in ms.children("style:master-page")) m["style:name"]?.let { masterPages[it] = m }
            ms.child("draw:layer-set")?.children("draw:layer")?.forEach { l -> l["draw:name"]?.let { layers[it] = l } }
        }
    }

    private fun read(container: XmlNode, into: MutableMap<String, OdfStyle>, isDefault: Boolean) {
        for (s in container.kids) {
            when (s.name) {
                "style:style" -> {
                    val name = s["style:name"] ?: continue
                    into[s["style:family"].orEmpty() + ":" + name] = styleOf(s, name)
                }
                "style:default-style" -> if (isDefault) {
                    val fam = s["style:family"] ?: continue
                    defaults[fam] = styleOf(s, "")
                }
                "text:list-style" -> s["style:name"]?.let { listStyles[it] = s }
                "style:page-layout" -> s["style:name"]?.let { pageLayouts[it] = s }
                "draw:gradient", "draw:hatch", "draw:fill-image", "draw:marker", "draw:stroke-dash", "draw:opacity" ->
                    s["draw:name"]?.let { drawing[s.name + "|" + it] = s }
            }
        }
    }

    private fun styleOf(s: XmlNode, name: String): OdfStyle {
        val props = HashMap<String, Map<String, String>>()
        for (k in s.kids) if (k.name.endsWith("-properties")) props[k.name.substringAfter(':')] = k.attrs
        return OdfStyle(
            name, s["style:family"].orEmpty(), s["style:parent-style-name"], props, s,
            s["style:master-page-name"], s["style:list-style-name"],
        )
    }

    /** Stil (önce içerik otomatik stilleri, sonra styles.xml otomatik, sonra adlı). */
    fun style(family: String, name: String?, inStyles: Boolean = false): OdfStyle? {
        name ?: return null
        val key = "$family:$name"
        if (!inStyles) autoContent[key]?.let { return it }
        return autoStyles[key] ?: named[key] ?: if (inStyles) autoContent[key] else null
    }

    fun named(family: String, name: String): OdfStyle? = named["$family:$name"]

    /** Çizim tanımı: [kind] öğe adı ("draw:gradient" ...), [name] draw:name. */
    fun drawing(kind: String, name: String?): XmlNode? = name?.let { drawing["$kind|$it"] }

    /** Stil ve üst stilleri (yapraktan köke). */
    fun styleChain(family: String, name: String?, inStyles: Boolean = false): List<OdfStyle> {
        val out = ArrayList<OdfStyle>()
        var cur = style(family, name, inStyles)
        val seen = HashSet<String>()
        while (cur != null && seen.add(cur.name) && out.size < 30) {
            out.add(cur)
            cur = cur.parent?.let { named[family + ":" + it] ?: style(family, it, inStyles) }
        }
        return out
    }

    /** [group] özellikleri kökten yaprağa: aile varsayılanı (sunu stillerinde çizim varsayılanı) başta. */
    fun chain(family: String, name: String?, group: String, inStyles: Boolean = false): List<Map<String, String>> {
        val out = ArrayList<Map<String, String>>()
        defaultOf(family)?.props?.get(group)?.let { out.add(it) }
        for (s in styleChain(family, name, inStyles).asReversed()) s.props[group]?.let { out.add(it) }
        return out
    }

    private fun defaultOf(family: String): OdfStyle? = defaults[family] ?: if (family == "presentation") defaults["graphic"] else null

    /** Stil otomatik (doğrudan biçim) mi? */
    fun isAutomatic(family: String, name: String?, inStyles: Boolean = false): Boolean {
        name ?: return false
        val key = "$family:$name"
        return if (inStyles) autoStyles.containsKey(key) else autoContent.containsKey(key) || autoStyles.containsKey(key)
    }

    /**
     * Stilin (zinciriyle ve aile varsayılanıyla) [group] özellikleri birleşik halde, ör. "text-properties". Alt stil
     * üst stilin değerlerini ezer.
     */
    fun props(family: String, name: String?, group: String, inStyles: Boolean = false): Map<String, String> {
        val key = "$family|$name|$group|$inStyles"
        cache[key]?.let { return it }
        val out = HashMap<String, String>()
        for (m in chain(family, name, group, inStyles)) out.putAll(m)
        cache[key] = out
        return out
    }

    /** Stil zincirinde ilk tanımlanan liste stili ve ana sayfa adı. */
    fun inherited(family: String, name: String?, pick: (OdfStyle) -> String?): String? {
        var cur = style(family, name)
        val seen = HashSet<String>()
        while (cur != null && seen.add(cur.name)) {
            pick(cur)?.let { return it }
            cur = cur.parent?.let { named["$family:$it"] }
        }
        return null
    }

    /** Stil zincirinde dış başlık düzeyi (style:default-outline-level). */
    fun outlineLevel(name: String?): Int? {
        var cur = style("paragraph", name)
        val seen = HashSet<String>()
        while (cur != null && seen.add(cur.name)) {
            cur.node["style:default-outline-level"]?.toIntOrNull()?.let { return it }
            cur = cur.parent?.let { named["paragraph:$it"] }
        }
        return null
    }
}

private val RX_ODFSTYLES_1 = Regex("\\s+")
