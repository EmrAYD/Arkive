package com.eayd.arkive.doc.html

import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.Block
import com.eayd.arkive.doc.flow.BorderLine
import com.eayd.arkive.doc.flow.BorderStyle
import com.eayd.arkive.doc.flow.Borders
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.BreakKind
import com.eayd.arkive.doc.flow.Cell
import com.eayd.arkive.doc.flow.CellBorders
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.LabelSuffix
import com.eayd.arkive.doc.flow.LineRule
import com.eayd.arkive.doc.flow.LineSpacing
import com.eayd.arkive.doc.flow.ListLabel
import com.eayd.arkive.doc.flow.NumberFormats
import com.eayd.arkive.doc.flow.ObjectInline
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.flow.Row
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.Table
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VMerge
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.FontGeneric
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.CssColor
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import kotlin.math.max
import kotlin.math.min

/** Hesaplanmış CSS biçimi (kalıtılanlar ve kalıtılmayanlar). */
private class Computed(
    var fontSize: Float = 11f,
    var bold: Boolean = false,
    var italic: Boolean = false,
    var family: String? = null,
    var generic: FontGeneric = FontGeneric.Serif,
    var color: Int = Argb.BLACK,
    var align: Align = Align.Left,
    var indent: Float = 0f,
    var lineHeight: Float? = null,
    var lineFactor: Float? = null,
    var underline: Boolean = false,
    var strike: Boolean = false,
    var caps: Boolean = false,
    var smallCaps: Boolean = false,
    var vert: VertAlign = VertAlign.Baseline,
    var pre: Boolean = false,
    var listType: String? = null,
    var spacing: Float = 0f,
    var hidden: Boolean = false,
) {
    var display: String = "inline"
    var marginTop = 0f
    var marginBottom = 0f
    var marginLeft = 0f
    var marginRight = 0f
    var paddingLeft = 0f
    var paddingTop = 0f
    var paddingRight = 0f
    var paddingBottom = 0f
    var background: Int? = null
    var borderTop: BorderLine? = null
    var borderBottom: BorderLine? = null
    var borderLeft: BorderLine? = null
    var borderRight: BorderLine? = null
    var width: Float? = null
    var widthPct: Float? = null
    var height: Float? = null
    var breakBefore = false
    var breakAfter = false

    fun inherit(): Computed = Computed(
        fontSize, bold, italic, family, generic, color, align, indent, lineHeight, lineFactor, false, false, caps,
        smallCaps, VertAlign.Baseline, pre, listType, spacing, hidden,
    ).also { it.underline = underline; it.strike = strike }
}

/**
 * HTML (XHTML) ve CSS'i akan belge bloklarına çevirir: paragraflar, başlıklar, listeler, tablolar, resimler,
 * satır içi biçimler. EPUB bölümleri için kullanılır. [image] göreli yolu resme çevirir.
 */
class HtmlFlow(
    private val sheet: CssSheet,
    private val contentWidth: Float,
    private val image: (String) -> ImageRef?,
    private val baseSize: Float = 11f,
) {
    var images = 0
        private set

    private val out = ArrayList<Block>()
    private val inlines = ArrayList<Inline>()
    private var lastSpace = true
    private var pendingTop = 0f
    private var paraBlock: Computed? = null
    private var blockLeft = 0f
    private var blockRight = 0f
    private var pendingBreak = false
    private var pendingLabel: ListLabel? = null
    private val ancestors = ArrayList<XmlNode>()

    fun convert(root: XmlNode): List<Block> {
        out.clear()
        val body = find(root, "body") ?: root
        val c = Computed(fontSize = baseSize)
        c.display = "block"
        ancestors.add(root)
        block(body, c)
        flush(c)
        return ArrayList(out)
    }

    private fun find(n: XmlNode, local: String): XmlNode? {
        if (n.name.substringAfter(':').equals(local, true)) return n
        for (k in n.kids) find(k, local)?.let { return it }
        return null
    }

    private fun computed(n: XmlNode, parent: Computed): Computed {
        val c = parent.inherit()
        val tag = n.name.substringAfter(':').lowercase()
        defaults(tag, c, parent)
        for (d in sheet.matched(n, ancestors)) apply(c, d.prop, d.value, parent)
        n["style"]?.let { for (d in CssSheet.declarations(it)) apply(c, d.prop, d.value, parent) }
        n["align"]?.let { apply(c, "text-align", it, parent) }
        if (tag == "font") {
            n["color"]?.let { apply(c, "color", it, parent) }
            n["face"]?.let { apply(c, "font-family", it, parent) }
            n["size"]?.toIntOrNull()?.let { s -> c.fontSize = baseSize * (listOf(0.6f, 0.8f, 1f, 1.2f, 1.5f, 2f, 3f).getOrElse(s - 1) { 1f }) }
        }
        return c
    }

    private fun defaults(tag: String, c: Computed, p: Computed) {
        val em = p.fontSize
        when (tag) {
            "p" -> { c.display = "block"; c.marginTop = em * 0.5f; c.marginBottom = em * 0.5f }
            "div", "section", "article", "header", "footer", "nav", "aside", "main", "figure", "figcaption", "body", "html",
            "address", "center", "dl", "fieldset", "form", "hgroup" -> c.display = "block"
            "h1" -> heading(c, em, 2f, 0.67f)
            "h2" -> heading(c, em, 1.5f, 0.83f)
            "h3" -> heading(c, em, 1.17f, 1f)
            "h4" -> heading(c, em, 1f, 1.33f)
            "h5" -> heading(c, em, 0.83f, 1.67f)
            "h6" -> heading(c, em, 0.67f, 2.33f)
            "blockquote" -> { c.display = "block"; c.marginTop = em; c.marginBottom = em; c.marginLeft = 30f; c.marginRight = 30f }
            "pre" -> { c.display = "block"; c.pre = true; c.family = "Courier New"; c.generic = FontGeneric.Mono; c.marginTop = em; c.marginBottom = em }
            "ul", "ol" -> { c.display = "block"; c.marginTop = em * 0.5f; c.marginBottom = em * 0.5f; c.paddingLeft = 24f; c.listType = if (tag == "ul") "disc" else "decimal" }
            "li" -> c.display = "list-item"
            "dd" -> { c.display = "block"; c.marginLeft = 30f }
            "dt" -> { c.display = "block"; c.bold = true }
            "hr" -> { c.display = "block"; c.marginTop = em * 0.5f; c.marginBottom = em * 0.5f }
            "table" -> c.display = "table"
            "b", "strong" -> c.bold = true
            "i", "em", "cite", "var", "dfn" -> c.italic = true
            "u", "ins" -> c.underline = true
            "s", "strike", "del" -> c.strike = true
            "sup" -> { c.vert = VertAlign.Super }
            "sub" -> { c.vert = VertAlign.Sub }
            "small" -> c.fontSize = em * 0.83f
            "big" -> c.fontSize = em * 1.2f
            "code", "tt", "kbd", "samp" -> { c.family = "Courier New"; c.generic = FontGeneric.Mono }
            "a" -> Unit
            "th" -> { c.bold = true; c.align = Align.Center }
            "caption" -> { c.display = "block"; c.align = Align.Center }
            "mark" -> c.background = Argb.rgb(255, 255, 0)
            "script", "style", "head", "title", "noscript", "template" -> c.display = "none"
        }
    }

    private fun heading(c: Computed, em: Float, scale: Float, margin: Float) {
        c.display = "block"
        c.fontSize = em * scale
        c.bold = true
        c.marginTop = c.fontSize * margin
        c.marginBottom = c.fontSize * margin
    }

    private fun length(v: String, em: Float, base: Float = contentWidth): Float? {
        val s = v.trim().lowercase()
        if (s == "0" || s == "auto") return 0f
        val num = RX_HTMLFLOW_2.find(s) ?: return null
        val x = num.groupValues[1].parseFloatOrNull() ?: return null
        return when (num.groupValues[2]) {
            "px", "" -> x * 0.75f
            "pt" -> x
            "em", "rem" -> x * em
            "ex" -> x * em * 0.5f
            "%" -> x / 100f * base
            "in" -> x * 72f
            "cm" -> x * 72f / 2.54f
            "mm" -> x * 72f / 25.4f
            "pc" -> x * 12f
            "vw" -> x / 100f * contentWidth
            else -> null
        }
    }

    private fun apply(c: Computed, prop: String, raw: String, p: Computed) {
        val v = raw.trim()
        val em = p.fontSize
        when (prop) {
            "display" -> c.display = v.lowercase()
            "font-size" -> c.fontSize = when (v.lowercase()) {
                "xx-small" -> baseSize * 0.6f; "x-small" -> baseSize * 0.75f; "small" -> baseSize * 0.89f; "medium" -> baseSize
                "large" -> baseSize * 1.2f; "x-large" -> baseSize * 1.5f; "xx-large" -> baseSize * 2f
                "smaller" -> em * 0.83f; "larger" -> em * 1.2f
                else -> length(v, em, em)?.takeIf { it > 0f } ?: c.fontSize
            }.coerceIn(3f, 144f)
            "font-weight" -> c.bold = v == "bold" || v == "bolder" || (v.toIntOrNull() ?: 400) >= 600
            "font-style" -> c.italic = v == "italic" || v == "oblique"
            "font-family" -> {
                val names = v.split(',').map { it.trim().trim('"', '\'') }
                val generic = names.firstOrNull { it in listOf("serif", "sans-serif", "monospace") }
                c.family = names.firstOrNull { it !in listOf("serif", "sans-serif", "monospace", "cursive", "fantasy") }
                c.generic = when (generic) { "sans-serif" -> FontGeneric.Sans; "monospace" -> FontGeneric.Mono; "serif" -> FontGeneric.Serif; else -> c.generic }
                if (c.family == null && generic != null) c.family = when (generic) { "sans-serif" -> "Arial"; "monospace" -> "Courier New"; else -> "Times New Roman" }
            }
            "font" -> {
                for (part in v.split(RX_HTMLFLOW_1)) {
                    when {
                        part == "bold" -> c.bold = true
                        part == "italic" -> c.italic = true
                        part.contains('/') -> length(part.substringBefore('/'), em, em)?.let { c.fontSize = it }
                        length(part, em, em) != null && part.any { it.isDigit() } -> c.fontSize = length(part, em, em) ?: c.fontSize
                    }
                }
            }
            "color" -> CssColor.parse(v, p.color)?.let { c.color = it }
            "background-color", "background" -> c.background = if (v == "transparent" || v == "none") null else CssColor.parse(v.split(' ').first(), p.color) ?: c.background
            "text-align" -> c.align = when (v.lowercase()) { "center" -> Align.Center; "right", "end" -> Align.Right; "justify" -> Align.Justify; else -> Align.Left }
            "text-indent" -> c.indent = length(v, em) ?: c.indent
            "line-height" -> {
                val n = v.parseFloatOrNull()
                if (n != null) { c.lineFactor = n; c.lineHeight = null }
                else if (v.endsWith("%")) { c.lineFactor = v.removeSuffix("%").parseFloatOrNull()?.div(100f); c.lineHeight = null }
                else if (v != "normal") { c.lineHeight = length(v, c.fontSize, c.fontSize); c.lineFactor = null }
                else { c.lineFactor = null; c.lineHeight = null }
            }
            "text-decoration", "text-decoration-line" -> {
                c.underline = "underline" in v
                c.strike = "line-through" in v
            }
            "text-transform" -> c.caps = v == "uppercase"
            "font-variant" -> c.smallCaps = v == "small-caps"
            "vertical-align" -> c.vert = when (v) { "super" -> VertAlign.Super; "sub" -> VertAlign.Sub; else -> c.vert }
            "white-space" -> c.pre = v.startsWith("pre")
            "letter-spacing" -> c.spacing = if (v == "normal") 0f else length(v, em) ?: 0f
            "visibility" -> c.hidden = v == "hidden"
            "list-style-type", "list-style" -> c.listType = v.split(' ').first()
            "margin" -> box(v, em) { t, r, b, l -> c.marginTop = t; c.marginRight = r; c.marginBottom = b; c.marginLeft = l }
            "margin-top" -> c.marginTop = length(v, em) ?: c.marginTop
            "margin-bottom" -> c.marginBottom = length(v, em) ?: c.marginBottom
            "margin-left" -> c.marginLeft = length(v, em) ?: c.marginLeft
            "margin-right" -> c.marginRight = length(v, em) ?: c.marginRight
            "padding" -> box(v, em) { t, r, b, l -> c.paddingTop = t; c.paddingRight = r; c.paddingBottom = b; c.paddingLeft = l }
            "padding-left" -> c.paddingLeft = length(v, em) ?: c.paddingLeft
            "padding-right" -> c.paddingRight = length(v, em) ?: c.paddingRight
            "padding-top" -> c.paddingTop = length(v, em) ?: c.paddingTop
            "padding-bottom" -> c.paddingBottom = length(v, em) ?: c.paddingBottom
            "border" -> border(v, em).let { c.borderTop = it; c.borderBottom = it; c.borderLeft = it; c.borderRight = it }
            "border-top" -> c.borderTop = border(v, em)
            "border-bottom" -> c.borderBottom = border(v, em)
            "border-left" -> c.borderLeft = border(v, em)
            "border-right" -> c.borderRight = border(v, em)
            "width" -> if (v.endsWith("%")) c.widthPct = v.removeSuffix("%").parseFloatOrNull()?.div(100f) else c.width = length(v, em)?.takeIf { it > 0f }
            "max-width" -> length(v, em)?.takeIf { it > 0f }?.let { m -> c.width = c.width?.let { min(it, m) } }
            "height" -> c.height = length(v, em)?.takeIf { it > 0f }
            "page-break-before", "break-before" -> c.breakBefore = v == "always" || v == "page" || v == "left" || v == "right"
            "page-break-after", "break-after" -> c.breakAfter = v == "always" || v == "page" || v == "left" || v == "right"
        }
    }

    private fun box(v: String, em: Float, set: (Float, Float, Float, Float) -> Unit) {
        val p = v.split(RX_HTMLFLOW_1).map { length(it, em) ?: 0f }
        when (p.size) {
            1 -> set(p[0], p[0], p[0], p[0])
            2 -> set(p[0], p[1], p[0], p[1])
            3 -> set(p[0], p[1], p[2], p[1])
            4 -> set(p[0], p[1], p[2], p[3])
        }
    }

    private fun border(v: String, em: Float): BorderLine? {
        if (v == "none" || v == "0") return null
        var w = 0.75f
        var style = BorderStyle.Single
        var color = Argb.BLACK
        for (part in v.split(RX_HTMLFLOW_1)) {
            when (part.lowercase()) {
                "none", "hidden" -> return null
                "solid" -> style = BorderStyle.Single
                "double" -> style = BorderStyle.Double
                "dotted" -> style = BorderStyle.Dotted
                "dashed" -> style = BorderStyle.Dashed
                "thin" -> w = 0.75f
                "medium" -> w = 2.25f
                "thick" -> w = 3.75f
                else -> length(part, em)?.takeIf { part.any { c -> c.isDigit() } }?.let { w = it } ?: CssColor.parse(part, Argb.BLACK)?.let { color = it }
            }
        }
        return BorderLine(w.coerceIn(0.25f, 12f), color, style)
    }

    private val styleCache = HashMap<String, RunStyle>()

    private fun runStyle(c: Computed, link: String?): RunStyle {
        val key = "${c.fontSize}|${c.bold}|${c.italic}|${c.family}|${c.generic}|${c.color}|${c.underline}|${c.strike}|${c.caps}|${c.smallCaps}|${c.vert}|${c.spacing}|${c.background}|$link"
        return styleCache.getOrPut(key) {
            val face = FontBook.current.resolve(c.family ?: when (c.generic) { FontGeneric.Sans -> "Arial"; FontGeneric.Mono -> "Courier New"; else -> "Times New Roman" }, c.bold, c.italic, c.generic)
            RunStyle(
                font = face, size = c.fontSize, color = if (link != null && c.color == Argb.BLACK) Argb.rgb(0, 0, 192) else c.color,
                underline = if (c.underline) Underline.Single else Underline.None, strike = c.strike, highlight = c.background,
                vertAlign = c.vert, caps = c.caps, smallCaps = c.smallCaps, spacing = c.spacing, link = link,
            )
        }
    }

    private fun isBlock(c: Computed) = c.display == "block" || c.display == "list-item" || c.display == "table" ||
        c.display == "flex" || c.display == "grid" || c.display == "table-row-group"

    /** Blok öğenin içeriği: satır içi çocuklar paragrafa, blok çocuklar kendi paragraflarına. */
    private fun block(n: XmlNode, c: Computed) {
        if (c.display == "none") return
        flush(paraBlock ?: c)
        val savedLeft = blockLeft
        val savedRight = blockRight
        pendingTop = max(pendingTop, c.marginTop)
        if (c.breakBefore) pendingBreak = true
        blockLeft += c.marginLeft + c.paddingLeft
        blockRight += c.marginRight + c.paddingRight
        val savedPara = paraBlock
        paraBlock = c
        ancestors.add(n)
        var listIndex = 0
        val tag = n.name.substringAfter(':').lowercase()
        val start = if (tag == "ol") n["start"]?.toIntOrNull() ?: 1 else 1
        for (item in n.content) {
            if (item is String) { text(item, c, null); continue }
            val k = item as XmlNode
            val kc = computed(k, c)
            if (kc.display == "none" || kc.hidden && isBlock(kc)) continue
            val ktag = k.name.substringAfter(':').lowercase()
            when {
                ktag == "br" -> { inlines.add(BreakInline(BreakKind.Line, runStyle(c, null))); lastSpace = true }
                ktag == "hr" -> { flush(c); hr(kc) }
                ktag == "img" || ktag == "svg" || ktag == "image" -> img(k, kc, c)
                kc.display == "table" -> { flush(c); table(k, kc) }
                kc.display == "list-item" -> {
                    flush(c)
                    val number = start + listIndex
                    listIndex++
                    pendingLabel = label(c.listType ?: "disc", number, ancestors.count { it.name.substringAfter(':').lowercase() in setOf("ul", "ol") }, kc)
                    block(k, kc)
                }
                isBlock(kc) -> block(k, kc)
                else -> inline(k, kc, c, if (ktag == "a") k["href"]?.takeIf { it.startsWith("http") || it.startsWith("mailto:") } else null)
            }
        }
        ancestors.removeAt(ancestors.size - 1)
        flush(c)
        paraBlock = savedPara
        blockLeft = savedLeft
        blockRight = savedRight
        addAfter(c.marginBottom)
        if (c.breakAfter) pendingBreak = true
    }

    private fun inline(n: XmlNode, c: Computed, block: Computed, link: String?) {
        if (c.hidden) return
        ancestors.add(n)
        for (item in n.content) {
            if (item is String) { text(item, c, link); continue }
            val k = item as XmlNode
            val kc = computed(k, c)
            if (kc.display == "none") continue
            val ktag = k.name.substringAfter(':').lowercase()
            when {
                ktag == "br" -> { inlines.add(BreakInline(BreakKind.Line, runStyle(c, link))); lastSpace = true }
                ktag == "img" || ktag == "svg" || ktag == "image" -> img(k, kc, block)
                isBlock(kc) -> { ancestors.removeAt(ancestors.size - 1); block(k, kc); ancestors.add(n) }
                else -> inline(k, kc, block, if (ktag == "a") k["href"]?.takeIf { it.startsWith("http") || it.startsWith("mailto:") } ?: link else link)
            }
        }
        ancestors.removeAt(ancestors.size - 1)
    }

    private fun text(s: String, c: Computed, link: String?) {
        if (s.isEmpty() || c.hidden) return
        val st = runStyle(c, link)
        if (c.pre) {
            val lines = s.split('\n')
            for ((i, line) in lines.withIndex()) {
                if (i > 0) inlines.add(BreakInline(BreakKind.Line, st))
                if (line.isNotEmpty()) add(line.replace('\t', ' '), st)
            }
            lastSpace = false
            return
        }
        val sb = StringBuilder()
        for (ch in s) {
            val ws = ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t'
            if (ws) {
                if (!lastSpace) sb.append(' ')
                lastSpace = true
            } else {
                sb.append(ch)
                lastSpace = false
            }
        }
        if (sb.isNotEmpty()) add(sb.toString(), st)
    }

    private fun add(t: String, st: RunStyle) {
        val last = inlines.lastOrNull()
        if (last is TextInline && last.style == st) inlines[inlines.size - 1] = TextInline(last.text + t, st) else inlines.add(TextInline(t, st))
    }

    private fun label(type: String, number: Int, depth: Int, c: Computed): ListLabel? {
        val text = when (type.lowercase()) {
            "none" -> return null
            "disc" -> if (depth <= 1) "•" else if (depth == 2) "◦" else "▪"
            "circle" -> "◦"
            "square" -> "▪"
            else -> NumberFormats.css(number, type)?.let { "$it." } ?: "•"
        }
        return ListLabel(text, runStyle(c, null), LabelSuffix.Tab, Align.Left)
    }

    /** Biriken satır içi öğeleri paragraf yapar. */
    private fun flush(c: Computed) {
        trimEnd()
        if (inlines.size > 1 && (inlines.last() as? BreakInline)?.kind == BreakKind.Line) inlines.removeAt(inlines.size - 1)
        val label = pendingLabel
        if (inlines.isEmpty() && label == null) return
        val lh = c.lineHeight
        val line = when {
            lh != null -> LineSpacing(LineRule.AtLeast, lh)
            c.lineFactor != null -> LineSpacing(LineRule.Auto, (c.lineFactor!! / 1.15f).coerceIn(0.5f, 4f))
            else -> LineSpacing()
        }
        val bc = paraBlock ?: c
        val borders = Borders(bc.borderTop, bc.borderBottom, bc.borderLeft, bc.borderRight).takeIf { !it.isEmpty }
        var first = bc.indent
        if (label != null) first = -18f
        val style = ParaStyle(
            align = bc.align, indentLeft = blockLeft + (if (label != null) 18f else 0f), indentRight = blockRight, firstLine = first,
            spaceBefore = pendingTop, spaceAfter = 0f, line = line, pageBreakBefore = pendingBreak, borders = borders,
            shading = bc.background, defaultTab = 18f,
        )
        out.add(Paragraph(ArrayList(inlines), style, runStyle(bc, null), label))
        inlines.clear()
        pendingLabel = null
        pendingTop = 0f
        pendingBreak = false
        lastSpace = true
    }

    private fun trimEnd() {
        while (true) {
            val last = inlines.lastOrNull() as? TextInline ?: return
            val t = last.text.trimEnd(' ')
            if (t.length == last.text.length) return
            if (t.isEmpty()) inlines.removeAt(inlines.size - 1) else { inlines[inlines.size - 1] = TextInline(t, last.style); return }
        }
    }

    /** Bloğun alt boşluğu son paragrafa eklenir (komşu boşluklar daraltılır). */
    private fun addAfter(space: Float) {
        if (space <= 0f) return
        val last = out.lastOrNull() as? Paragraph
        if (last != null && last.style.spaceAfter < space) {
            out[out.size - 1] = Paragraph(last.inlines, last.style.withSpacing(last.style.spaceBefore, space), last.mark, last.label, last.frame)
        }
        pendingTop = max(0f, pendingTop - space)
    }

    private fun hr(c: Computed) {
        val line = BorderLine(0.75f, Argb.rgb(128, 128, 128), BorderStyle.Single)
        val st = runStyle(c, null).copy(size = 4f)
        out.add(Paragraph(emptyList(), ParaStyle(indentLeft = blockLeft, indentRight = blockRight, spaceBefore = max(pendingTop, c.marginTop), spaceAfter = c.marginBottom, borders = Borders(bottom = line)), st))
        pendingTop = 0f
    }

    private fun img(n: XmlNode, c: Computed, block: Computed) {
        val src = n["src"] ?: n["xlink:href"] ?: n["href"] ?: n.kids.firstOrNull { it.name.substringAfter(':') == "image" }?.let { it["xlink:href"] ?: it["href"] }
        val ref = src?.let { image(it) }
        images++
        val avail = max(36f, contentWidth - blockLeft - blockRight)
        var w = c.width ?: c.widthPct?.let { it * avail } ?: n["width"]?.let { length(it, c.fontSize) }
        var h = c.height ?: n["height"]?.let { length(it, c.fontSize) }
        val info = ref?.info
        val natW = info?.displayWidth?.takeIf { it > 0 }?.let { it * 0.75f } ?: ref?.vector?.width
        val natH = info?.displayHeight?.takeIf { it > 0 }?.let { it * 0.75f } ?: ref?.vector?.height
        val aspect = if (natW != null && natH != null && natH > 0f) natW / natH else 1f
        if (w == null && h == null) { w = natW ?: 100f; h = natH ?: (w / aspect) }
        else if (w == null) w = h!! * aspect
        else if (h == null) h = w / aspect
        var fw = w!!
        var fh = h!!
        if (fw > avail) { fh *= avail / fw; fw = avail }
        if (fh > 560f) { fw *= 560f / fh; fh = 560f }
        if (fw <= 0f || fh <= 0f) return
        val op = if (ref != null) ImageOp(ref, Box(0f, 0f, fw, fh)) else com.eayd.arkive.doc.page.ShapeOp(com.eayd.arkive.doc.page.PathData.rect(0f, 0f, fw, fh), com.eayd.arkive.doc.page.SolidFill(Argb.rgb(230, 230, 230)))
        inlines.add(ObjectInline(fw, fh, Group(listOf(op)), runStyle(block, null)))
        lastSpace = false
    }

    private fun table(n: XmlNode, c: Computed) {
        val rows = ArrayList<XmlNode>()
        fun collect(x: XmlNode) {
            for (k in x.kids) when (k.name.substringAfter(':').lowercase()) {
                "tr" -> rows.add(k)
                "thead", "tbody", "tfoot" -> collect(k)
            }
        }
        collect(n)
        if (rows.isEmpty()) return
        val nCols = rows.maxOf { r -> r.kids.filter { it.name.substringAfter(':').lowercase() in setOf("td", "th") }.sumOf { (it["colspan"]?.toIntOrNull() ?: 1).coerceIn(1, 50) } }.coerceIn(1, 60)
        val avail = max(36f, contentWidth - blockLeft - blockRight)
        val grid = columnGrid(n, rows, nCols, c, avail)
        val framed = (n["border"]?.trim()?.toIntOrNull() ?: if (n["border"] != null && n["border"]!!.isBlank()) 1 else 0) > 0
        val attrBorder = if (framed) BorderLine(0.75f, Argb.rgb(128, 128, 128)) else null
        val attrPad = n["cellpadding"]?.trim()?.parseFloatOrNull()?.let { it * 0.75f }
        val rowSpanLeft = IntArray(nCols)
        val outRows = ArrayList<Row>()
        val savedLeft = blockLeft
        val savedRight = blockRight
        ancestors.add(n)
        for (r in rows) {
            ancestors.add(r)
            val cells = ArrayList<Cell>()
            var col = 0
            for (td in r.kids) {
                val tag = td.name.substringAfter(':').lowercase()
                if (tag != "td" && tag != "th") continue
                while (col < nCols && rowSpanLeft[col] > 0) { rowSpanLeft[col]--; cells.add(Cell(emptyList(), 1, VMerge.Continue)); col++ }
                if (col >= nCols) break
                val tc = computed(td, c)
                val span = (td["colspan"]?.toIntOrNull() ?: 1).coerceIn(1, nCols - col)
                val rspan = (td["rowspan"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
                val saved = ArrayList(out)
                out.clear()
                blockLeft = 0f
                blockRight = 0f
                tc.display = "block"
                block(td, tc.also { it.marginTop = 0f; it.marginBottom = 0f; it.paddingLeft = 0f; it.paddingRight = 0f })
                val blocks = ArrayList(out)
                out.clear()
                out.addAll(saved)
                val bd = c.borderTop?.let { BorderLine(0.5f, it.color) } ?: attrBorder ?: tc.borderTop
                val pad = attrPad ?: 0f
                cells.add(
                    Cell(
                        blocks, span, if (rspan > 1) VMerge.Restart else VMerge.None, tc.background,
                        CellBorders(tc.borderTop ?: bd, tc.borderLeft ?: bd, tc.borderBottom ?: bd, tc.borderRight ?: bd),
                        max(max(2f, pad), tc.paddingLeft), max(max(1f, pad), tc.paddingTop), max(max(2f, pad), tc.paddingRight), max(max(1f, pad), tc.paddingBottom),
                        when (td["valign"]) { "middle" -> PosAlign.Center; "bottom" -> PosAlign.Bottom; else -> PosAlign.Top },
                    ),
                )
                if (rspan > 1) for (k in col until min(nCols, col + span)) rowSpanLeft[k] = rspan - 1
                col += span
            }
            ancestors.removeAt(ancestors.size - 1)
            outRows.add(Row(cells))
        }
        ancestors.removeAt(ancestors.size - 1)
        blockLeft = savedLeft
        blockRight = savedRight
        val align = if (c.marginLeft == 0f && c.align == Align.Center) Align.Center else Align.Left
        out.add(Table(outRows, grid, align, blockLeft))
    }

    /**
     * Sütun genişlikleri: col öğeleri, tek sütunlu hücrelerin width özniteliği ya da satır içi stili; bilinmeyen
     * sütunlar kalan yeri eşit paylaşır. Tablo genişliği CSS'ten, width özniteliğinden ya da sütunların toplamından.
     */
    private fun columnGrid(n: XmlNode, rows: List<XmlNode>, nCols: Int, c: Computed, avail: Float): FloatArray {
        fun widthOf(x: XmlNode, base: Float): Float? {
            x["style"]?.let { st -> CssSheet.declarations(st).lastOrNull { it.prop == "width" }?.let { d -> length(d.value, c.fontSize, base)?.takeIf { it > 0f }?.let { return it } } }
            return x["width"]?.trim()?.let { w -> if (w.endsWith("%")) w.removeSuffix("%").parseFloatOrNull()?.let { it / 100f * base } else w.parseFloatOrNull()?.let { it * 0.75f } ?: length(w, c.fontSize, base) }?.takeIf { it > 0f }
        }
        val attrTotal = widthOf(n, avail)
        val base = c.width ?: c.widthPct?.let { it * avail } ?: attrTotal ?: avail
        val spec = FloatArray(nCols)
        var ci = 0
        fun cols(x: XmlNode) {
            for (k in x.kids) when (k.name.substringAfter(':').lowercase()) {
                "colgroup" -> cols(k)
                "col" -> {
                    val span = (k["span"]?.toIntOrNull() ?: 1).coerceIn(1, nCols)
                    val w = widthOf(k, base)
                    repeat(span) { if (ci < nCols) { if (w != null) spec[ci] = w; ci++ } }
                }
            }
        }
        cols(n)
        for (r in rows) {
            var col = 0
            for (td in r.kids) {
                val tag = td.name.substringAfter(':').lowercase()
                if (tag != "td" && tag != "th") continue
                val span = (td["colspan"]?.toIntOrNull() ?: 1).coerceIn(1, 50)
                if (span == 1 && col < nCols && spec[col] == 0f) widthOf(td, base)?.let { spec[col] = it }
                col += span
            }
        }
        val known = spec.sum()
        val unknown = spec.count { it == 0f }
        val total = (c.width ?: c.widthPct?.let { it * avail } ?: attrTotal ?: if (unknown == 0 && known > 0f) known else avail).coerceIn(12f, max(avail, 12f))
        val grid = FloatArray(nCols)
        if (unknown == 0 || known >= total) {
            val scale = if (known > 0f) total / known else 0f
            for (k in 0 until nCols) grid[k] = if (spec[k] > 0f) spec[k] * scale else 0f
            if (known <= 0f) grid.fill(total / nCols)
            else if (unknown > 0) {
                val each = total * 0.1f / unknown
                for (k in 0 until nCols) grid[k] = if (spec[k] > 0f) spec[k] * scale * 0.9f else each
            }
        } else {
            val each = (total - known) / unknown
            for (k in 0 until nCols) grid[k] = if (spec[k] > 0f) spec[k] else each
        }
        return grid
    }
}

private val RX_HTMLFLOW_1 = Regex("\\s+")
private val RX_HTMLFLOW_2 = Regex("^(-?[0-9]*\\.?[0-9]+)([a-z%]*)$")
