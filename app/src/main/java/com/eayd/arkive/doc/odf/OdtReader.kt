package com.eayd.arkive.doc.odf

import com.eayd.arkive.doc.drawingml.DrawingStyle
import com.eayd.arkive.doc.drawingml.FillSpec
import com.eayd.arkive.doc.drawingml.LineSpec
import com.eayd.arkive.doc.drawingml.ShapeGeometry
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.AnchorInline
import com.eayd.arkive.doc.flow.Block
import com.eayd.arkive.doc.flow.BlockLayout
import com.eayd.arkive.doc.flow.Borders
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.BreakKind
import com.eayd.arkive.doc.flow.Cell
import com.eayd.arkive.doc.flow.CellBorders
import com.eayd.arkive.doc.flow.Columns
import com.eayd.arkive.doc.flow.FieldInline
import com.eayd.arkive.doc.flow.FieldKind
import com.eayd.arkive.doc.flow.FloatObject
import com.eayd.arkive.doc.flow.FlowDoc
import com.eayd.arkive.doc.flow.HRel
import com.eayd.arkive.doc.flow.HeaderSet
import com.eayd.arkive.doc.flow.HeightRule
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.LabelSuffix
import com.eayd.arkive.doc.flow.LineRule
import com.eayd.arkive.doc.flow.LineSpacing
import com.eayd.arkive.doc.flow.ListLabel
import com.eayd.arkive.doc.flow.NoteRefInline
import com.eayd.arkive.doc.flow.NumberFormat
import com.eayd.arkive.doc.flow.NumberFormats
import com.eayd.arkive.doc.flow.ObjectInline
import com.eayd.arkive.doc.flow.PageContext
import com.eayd.arkive.doc.flow.PageSetup
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.flow.Row
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.Section
import com.eayd.arkive.doc.flow.SectionStart
import com.eayd.arkive.doc.flow.TabAlign
import com.eayd.arkive.doc.flow.TabInline
import com.eayd.arkive.doc.flow.TabStop
import com.eayd.arkive.doc.flow.Table
import com.eayd.arkive.doc.flow.TextFrame
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VMerge
import com.eayd.arkive.doc.flow.VRel
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.flow.Wrap
import com.eayd.arkive.doc.flow.WrapSide
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.SymbolFonts
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import com.eayd.arkive.i18n.Txt
import kotlin.math.max

/** OpenDocument metin belgelerini (odt, ott) akan belge modeline çevirir. */
object OdtReader {
    fun read(pkg: OpcPackage): FlowDoc {
        val content = pkg.xml("content.xml", keepWhitespace = true) ?: throw DocFormatException(Txt.docs.odfUnreadable)
        val styles = pkg.xml("styles.xml", keepWhitespace = true)
        return OdtConverter(pkg, content, styles).convert()
    }
}

private class OdtConverter(private val pkg: OpcPackage, private val content: XmlNode, stylesRoot: XmlNode?) {
    private val st = OdfStyles(stylesRoot, content)
    private var incomplete = false
    private var images = 0
    private val footnotes = LinkedHashMap<String, List<Block>>()
    private val endnotes = LinkedHashMap<String, List<Block>>()
    private var footNo = 0
    private var endNo = 0
    private val listCounters = HashMap<String, IntArray>()
    private var contentWidth = 451f
    /** Sayfaya bağlı çerçeveler: bir sonraki paragrafa eklenir. */
    private val pendingFloats = ArrayList<FloatObject>()
    private val imageCache = HashMap<String, ImageRef?>()
    private var inStyles = false

    fun convert(): FlowDoc {
        val officeBody = content.child("office:body") ?: throw DocFormatException(Txt.docs.odfUnreadable)
        val body = officeBody.child("office:text") ?: officeBody.kids.firstOrNull { k ->
            k.kids.any { it.name.startsWith("text:") || it.name == "table:table" }
        } ?: throw DocFormatException(Txt.docs.odfUnreadable)
        val sections = ArrayList<Section>()
        var master = firstMaster(body) ?: st.masterPages.keys.firstOrNull() ?: "Standard"
        var blocks = ArrayList<Block>()
        contentWidth = setupOf(master).contentWidth
        fun finish(next: String?) {
            if (pendingFloats.isNotEmpty() && blocks.isNotEmpty()) attachPending(blocks)
            sections.add(section(master, blocks, if (sections.isEmpty()) SectionStart.NextPage else SectionStart.NextPage))
            blocks = ArrayList()
            if (next != null) { master = next; contentWidth = setupOf(master).contentWidth }
        }
        for (node in body.kids) {
            if (node.name == "text:p" || node.name == "text:h") {
                val m = st.inherited("paragraph", node["text:style-name"]) { it.masterPage?.takeIf { s -> s.isNotEmpty() } }
                if (m != null && blocks.isNotEmpty()) finish(m) else if (m != null) { master = m; contentWidth = setupOf(master).contentWidth }
            }
            walk(listOf(node), blocks, null)
        }
        if (pendingFloats.isNotEmpty()) attachPending(blocks)
        finish(null)
        return FlowDoc(
            sections = sections, footnotes = footnotes, endnotes = endnotes, format = "odt",
            incomplete = incomplete, imageCount = images,
        )
    }

    private fun firstMaster(body: XmlNode): String? {
        for (k in body.kids) if (k.name == "text:p" || k.name == "text:h") {
            return st.inherited("paragraph", k["text:style-name"]) { it.masterPage?.takeIf { s -> s.isNotEmpty() } }
        }
        return null
    }

    private fun attachPending(blocks: MutableList<Block>) {
        val idx = blocks.indexOfFirst { it is Paragraph }
        if (idx < 0) return
        val p = blocks[idx] as Paragraph
        blocks[idx] = Paragraph(pendingFloats.map { AnchorInline(it) } + p.inlines, p.style, p.mark, p.label)
        pendingFloats.clear()
    }

    private fun layoutOf(master: String): XmlNode? = st.masterPages[master]?.get("style:page-layout-name")?.let { st.pageLayouts[it] }

    private fun setupOf(master: String): PageSetup {
        val pl = layoutOf(master)
        val p = pl?.child("style:page-layout-properties")?.attrs.orEmpty()
        val w = OdfUnits.length(p["fo:page-width"]) ?: 595.3f
        val h = OdfUnits.length(p["fo:page-height"]) ?: 841.9f
        fun m(k: String) = OdfUnits.length(p["fo:margin-$k"]) ?: OdfUnits.length(p["fo:margin"]) ?: 56.7f
        var top = m("top")
        var bottom = m("bottom")
        val hdr = pl?.child("style:header-style")?.child("style:header-footer-properties")?.attrs
        val ftr = pl?.child("style:footer-style")?.child("style:header-footer-properties")?.attrs
        val master0 = st.masterPages[master]
        var headerDist = top
        var footerDist = bottom
        if (hdr != null && master0?.child("style:header") != null) {
            val minH = OdfUnits.length(hdr["fo:min-height"]) ?: OdfUnits.length(hdr["svg:height"]) ?: 0f
            val gap = OdfUnits.length(hdr["fo:margin-bottom"]) ?: 0f
            headerDist = top
            top += minH + gap
        }
        if (ftr != null && master0?.child("style:footer") != null) {
            val minH = OdfUnits.length(ftr["fo:min-height"]) ?: OdfUnits.length(ftr["svg:height"]) ?: 0f
            val gap = OdfUnits.length(ftr["fo:margin-top"]) ?: 0f
            footerDist = bottom
            bottom += minH + gap
        }
        val cols = pl?.child("style:page-layout-properties")?.child("style:columns")
        val n = cols?.get("fo:column-count")?.toIntOrNull() ?: 1
        val borders = Borders(
            OdfUnits.border(p["fo:border-top"] ?: p["fo:border"]), OdfUnits.border(p["fo:border-bottom"] ?: p["fo:border"]),
            OdfUnits.border(p["fo:border-left"] ?: p["fo:border"]), OdfUnits.border(p["fo:border-right"] ?: p["fo:border"]),
        )
        return PageSetup(
            width = w, height = h, marginTop = top, marginBottom = bottom, marginLeft = m("left"), marginRight = m("right"),
            header = headerDist, footer = footerDist,
            columns = Columns(n.coerceIn(1, 12), OdfUnits.length(cols?.get("fo:column-gap")) ?: 18f, cols?.child("style:column-sep") != null),
            borders = borders.takeIf { !it.isEmpty }, bordersFromText = true,
        )
    }

    private fun section(master: String, blocks: List<Block>, start: SectionStart): Section {
        val m = st.masterPages[master]
        val setup = setupOf(master)
        fun part(name: String): List<Block>? {
            val n = m?.child(name) ?: return null
            if (n["style:display"] == "false") return null
            val saved = inStyles
            inStyles = true
            val out = ArrayList<Block>()
            walk(n.kids, out, null)
            inStyles = saved
            return out
        }
        val header = part("style:header")
        val footer = part("style:footer")
        val headerFirst = part("style:header-first") ?: part("loext:header-first")
        val footerFirst = part("style:footer-first") ?: part("loext:footer-first")
        val headerLeft = part("style:header-left")
        val footerLeft = part("style:footer-left")
        return Section(
            setup, blocks,
            HeaderSet(header, headerFirst, headerLeft ?: header),
            HeaderSet(footer, footerFirst, footerLeft ?: footer),
            titlePage = headerFirst != null || footerFirst != null, start = start,
            pageNumberFormat = when (layoutOf(master)?.child("style:page-layout-properties")?.get("style:num-format")) {
                "i" -> NumberFormat.LowerRoman; "I" -> NumberFormat.UpperRoman; "a" -> NumberFormat.LowerLetter; "A" -> NumberFormat.UpperLetter
                else -> NumberFormat.Decimal
            },
        )
    }

    private fun walk(nodes: List<XmlNode>, out: MutableList<Block>, onParagraph: ((XmlNode) -> Unit)?) {
        for (n in nodes) when (n.name) {
            "text:p", "text:h" -> {
                onParagraph?.invoke(n)
                val target = out
                paragraph(n, target, null, 0)
            }
            "text:list" -> list(n, out, 0, n["text:style-name"])
            "table:table" -> table(n)?.let { out.add(it) }
            "text:section", "text:index-body", "text:table-of-content", "text:alphabetical-index", "text:illustration-index",
            "text:table-index", "text:object-index", "text:user-index", "text:bibliography", "office:forms" -> walk(n.kids, out, onParagraph)
            "text:index-title" -> walk(n.kids, out, onParagraph)
            "draw:frame", "draw:custom-shape", "draw:rect", "draw:ellipse", "draw:line", "draw:g", "draw:polygon", "draw:path" ->
                drawing(n, null)?.let { obj -> if (obj is AnchorInline) pendingFloats.add(obj.obj) }
            "text:soft-page-break", "text:sequence-decls", "text:variable-decls", "text:user-field-decls", "office:annotation" -> Unit
        }
        if (pendingFloats.isNotEmpty() && out.isNotEmpty() && onParagraph == null) attachPending(out)
    }

    private class ListCtx(val styleName: String?, val level: Int, val label: ListLabel?)

    private fun list(n: XmlNode, out: MutableList<Block>, level: Int, styleName: String?) {
        val firstPara = n.child("text:list-item")?.kids?.firstOrNull { it.name == "text:p" || it.name == "text:h" }
        val style = n["text:style-name"] ?: styleName
            ?: firstPara?.let { fp -> st.inherited("paragraph", fp["text:style-name"]) { it.listStyle?.takeIf { s -> s.isNotEmpty() } } }
        if (n["text:continue-numbering"] != "true" && n["text:continue-list"] == null && level == 0) listCounters.remove(style ?: "_")
        for (item in n.kids) {
            if (item.name != "text:list-item" && item.name != "text:list-header") continue
            val header = item.name == "text:list-header"
            var first = true
            for (k in item.kids) when (k.name) {
                "text:p", "text:h" -> {
                    val label = if (first && !header) labelFor(style, level, k, item["text:start-value"]?.toIntOrNull()) else null
                    paragraph(k, out, ListCtx(style, level, label), level + 1)
                    first = false
                }
                "text:list" -> list(k, out, level + 1, style)
                "table:table" -> table(k)?.let { out.add(it) }
            }
        }
    }

    /** Liste düzeyinin stili (text:list-level-style-number/bullet). */
    private fun levelStyle(style: String?, level: Int): XmlNode? {
        val ls = style?.let { st.listStyles[it] } ?: return null
        return ls.kids.firstOrNull { (it["text:level"]?.toIntOrNull() ?: 1) == level + 1 }
    }

    private fun labelFor(style: String?, level: Int, para: XmlNode, startOverride: Int?): ListLabel? {
        val lvl = levelStyle(style, level) ?: return null
        val counters = listCounters.getOrPut(style ?: "_") { IntArray(10) { Int.MIN_VALUE } }
        val start = lvl["text:start-value"]?.toIntOrNull() ?: 1
        if (startOverride != null) counters[level] = startOverride - 1
        counters[level] = if (counters[level] == Int.MIN_VALUE) start else counters[level] + 1
        for (k in level + 1 until 10) counters[k] = Int.MIN_VALUE
        val textProps = lvl.child("style:text-properties")?.attrs.orEmpty()
        val base = runProps(para["text:style-name"], null)
        val labelProps = HashMap(base).also { it.putAll(textProps) }
        lvl["text:style-name"]?.let { cs -> labelProps.putAll(st.props("text", cs, "text-properties", inStyles)) }
        val text = when (lvl.name) {
            "text:list-level-style-bullet" -> {
                val c = lvl["text:bullet-char"] ?: "•"
                val font = textProps["style:font-name"]?.let { st.fonts[it]?.first } ?: textProps["fo:font-family"]
                if (SymbolFonts.isSymbolFont(font)) SymbolFonts.map(font, c) else c
            }
            "text:list-level-style-number" -> {
                val display = (lvl["text:display-levels"]?.toIntOrNull() ?: 1).coerceIn(1, level + 1)
                val sb = StringBuilder(lvl["style:num-prefix"].orEmpty())
                for (l in level + 1 - display..level) {
                    val ls = levelStyle(style, l)
                    val v = if (counters[l] == Int.MIN_VALUE) (ls?.get("text:start-value")?.toIntOrNull() ?: 1) else counters[l]
                    sb.append(NumberFormats.odf(v, ls?.get("style:num-format") ?: "1", ls?.get("style:num-letter-sync") == "true"))
                    if (l < level) sb.append('.')
                }
                sb.append(lvl["style:num-suffix"].orEmpty())
                sb.toString()
            }
            "text:list-level-style-image" -> "•"
            else -> return null
        }
        if (text.isEmpty()) return null
        val props = lvl.child("style:list-level-properties")
        val follow = props?.child("style:list-level-label-alignment")?.get("text:label-followed-by")
        val suffix = when (follow) { "space" -> LabelSuffix.Space; "nothing" -> LabelSuffix.Nothing; else -> LabelSuffix.Tab }
        val align = when (props?.get("fo:text-align")) { "center" -> Align.Center; "end", "right" -> Align.Right; else -> Align.Left }
        val style2 = runStyleOf(labelProps, null, null)
        val picture = if (lvl.name == "text:list-level-style-image") pictureLabel(lvl, style2) else null
        return ListLabel(text, style2, suffix, align, picture)
    }

    /** Resimli madde imi: fo:width/fo:height boyutunda (yoksa yazı boyutunda), satırın ortasına hizalı. */
    private fun pictureLabel(lvl: XmlNode, style: RunStyle): ObjectInline? {
        val ref = image(lvl["xlink:href"]) ?: return null
        val props = lvl.child("style:list-level-properties")
        val w = OdfUnits.length(props?.get("fo:width")) ?: style.size
        val h = OdfUnits.length(props?.get("fo:height")) ?: style.size
        if (w <= 0f || h <= 0f) return null
        val center = (style.font.ascent - style.font.descent) * style.size / 2
        return ObjectInline(w, h, Group(listOf(ImageOp(ref, Box(0f, 0f, w, h)))), style, h / 2 - center)
    }

    /** Liste düzeyinin girintileri (label-alignment kipinde). */
    private fun listIndent(style: String?, level: Int): Pair<Float, Float>? {
        val props = levelStyle(style, level)?.child("style:list-level-properties") ?: return null
        val la = props.child("style:list-level-label-alignment")
        if (la != null) {
            val left = OdfUnits.length(la["fo:margin-left"]) ?: 0f
            val indent = OdfUnits.length(la["fo:text-indent"]) ?: 0f
            return left to indent
        }
        val before = OdfUnits.length(props["text:space-before"]) ?: 0f
        val minW = OdfUnits.length(props["text:min-label-width"]) ?: 0f
        return (before + minW) to -minW
    }

    private fun runProps(paraStyle: String?, textStyle: String?): Map<String, String> {
        val out = HashMap(st.props("paragraph", paraStyle, "text-properties", inStyles))
        if (textStyle != null) out.putAll(st.props("text", textStyle, "text-properties", inStyles))
        return out
    }

    private val styleCache = HashMap<Pair<Map<String, String>, String?>, RunStyle>()

    private fun runStyleOf(p: Map<String, String>, link: String?, background: Int?): RunStyle = styleCache.getOrPut(p to link) {
        val fontKey = p["style:font-name"]
        val face = fontKey?.let { st.fonts[it] }
        val family = face?.first ?: p["fo:font-family"]?.trim('\'', '"') ?: "Liberation Serif"
        val bold = p["fo:font-weight"].let { it == "bold" || (it?.toIntOrNull() ?: 400) >= 600 }
        val italic = p["fo:font-style"] == "italic" || p["fo:font-style"] == "oblique"
        val fontFace = FontBook.current.resolve(family, bold, italic, face?.second)
        val size = OdfUnits.length(p["fo:font-size"]) ?: 12f
        val pos = p["style:text-position"]?.trim()
        var vert = VertAlign.Baseline
        var raise = 0f
        var scaleSize = 1f
        if (pos != null) {
            val parts = pos.split(RX_ODTREADER_1)
            val first = parts[0]
            when {
                first == "super" -> vert = VertAlign.Super
                first == "sub" -> vert = VertAlign.Sub
                first.endsWith("%") -> {
                    val v = first.removeSuffix("%").parseFloatOrNull() ?: 0f
                    val rel = parts.getOrNull(1)?.removeSuffix("%")?.parseFloatOrNull()
                    when {
                        v > 0f && (rel ?: 58f) < 100f -> vert = VertAlign.Super
                        v < 0f && (rel ?: 58f) < 100f -> vert = VertAlign.Sub
                        else -> raise = size * v / 100f
                    }
                    if (rel != null && rel >= 100f) scaleSize = 1f
                }
            }
        }
        val ul = p["style:text-underline-style"]
        val underline = when {
            ul == null || ul == "none" -> Underline.None
            p["style:text-underline-type"] == "double" -> Underline.Double
            ul == "dotted" -> Underline.Dotted
            ul == "dash" || ul == "long-dash" || ul == "dot-dash" || ul == "dot-dot-dash" -> Underline.Dashed
            ul == "wave" -> Underline.Wave
            p["style:text-underline-width"] == "bold" -> Underline.Thick
            else -> Underline.Single
        }
        val strike = p["style:text-line-through-style"].let { it != null && it != "none" }
        val dstrike = strike && p["style:text-line-through-type"] == "double"
        val bg = OdfUnits.color(p["fo:background-color"])
        val back = bg ?: background
        val colorAttr = p["fo:color"]
        val color = OdfUnits.color(colorAttr)
            ?: if (link != null) Argb.rgb(0, 0, 128) else if (back != null && isDark(back)) Argb.WHITE else Argb.BLACK
        RunStyle(
            font = fontFace, size = size * scaleSize, color = color, underline = if (link != null && underline == Underline.None) Underline.None else underline,
            strike = strike && !dstrike, doubleStrike = dstrike, highlight = bg, vertAlign = vert,
            caps = p["fo:text-transform"] == "uppercase", smallCaps = p["fo:font-variant"] == "small-caps",
            spacing = OdfUnits.length(p["fo:letter-spacing"]?.takeIf { it != "normal" }) ?: 0f,
            scale = OdfUnits.percent(p["style:text-scale"]) ?: 1f, raise = raise,
            hidden = p["text:display"] == "none", link = link,
            shadow = p["fo:text-shadow"].let { it != null && it != "none" }, outline = p["style:text-outline"] == "true",
        )
    }

    private fun isDark(c: Int): Boolean = (Argb.red(c) * 76 + Argb.green(c) * 151 + Argb.blue(c) * 29) / 256 < 150

    private fun paraStyleOf(name: String?, list: ListCtx?, outlineLevel: Int): ParaStyle {
        val p = st.props("paragraph", name, "paragraph-properties", inStyles)
        val align = when (p["fo:text-align"]) {
            "center" -> Align.Center
            "end", "right" -> Align.Right
            "justify" -> if (p["fo:text-align-last"] == "justify") Align.Distribute else Align.Justify
            else -> Align.Left
        }
        var left = OdfUnits.length(p["fo:margin-left"]) ?: 0f
        val right = OdfUnits.length(p["fo:margin-right"]) ?: 0f
        var first = OdfUnits.length(p["fo:text-indent"]) ?: 0f
        if (list != null) {
            val own = st.style("paragraph", name, inStyles)?.props?.get("paragraph-properties").orEmpty()
            val auto = st.isAutomatic("paragraph", name, inStyles)
            listIndent(list.styleName, list.level)?.let { (l, f) ->
                if (!(auto && own["fo:margin-left"] != null)) left = l
                if (!(auto && own["fo:text-indent"] != null)) first = f
            }
        }
        val lh = p["fo:line-height"]
        val line = when {
            lh != null && lh.endsWith("%") -> LineSpacing(LineRule.Auto, (OdfUnits.percent(lh) ?: 1f).coerceIn(0.25f, 10f))
            lh != null && lh != "normal" -> OdfUnits.length(lh)?.let { LineSpacing(LineRule.Exact, it) } ?: LineSpacing()
            p["style:line-height-at-least"] != null -> LineSpacing(LineRule.AtLeast, OdfUnits.length(p["style:line-height-at-least"]) ?: 0f)
            p["style:line-spacing"] != null -> {
                val extra = OdfUnits.length(p["style:line-spacing"]) ?: 0f
                LineSpacing(LineRule.Auto, 1f + extra / 12f)
            }
            else -> LineSpacing()
        }
        val tabs = ArrayList<TabStop>()
        st.style("paragraph", name, inStyles)?.let { s ->
            var cur: OdfStyle? = s
            val seen = HashSet<String>()
            while (cur != null && seen.add(cur.name)) {
                val ts = cur.node.child("style:paragraph-properties")?.child("style:tab-stops")
                if (ts != null) {
                    for (t in ts.children("style:tab-stop")) {
                        val pos = (OdfUnits.length(t["style:position"]) ?: continue) + left
                        val a = when (t["style:type"]) { "center" -> TabAlign.Center; "right" -> TabAlign.Right; "char" -> TabAlign.Decimal; else -> TabAlign.Left }
                        val leader = t["style:leader-text"]?.firstOrNull()?.takeIf { it != ' ' }
                            ?: when (t["style:leader-style"]) { "dotted" -> '.'; "solid" -> '_'; "dash" -> '-'; else -> null }
                        tabs.add(TabStop(pos, a, leader))
                    }
                    break
                }
                cur = cur.parent?.let { st.named("paragraph", it) }
            }
        }
        val pad = OdfUnits.length(p["fo:padding"]) ?: 0f
        fun b(side: String) = OdfUnits.border(p["fo:border-$side"] ?: p["fo:border"], p["style:border-line-width-$side"] ?: p["style:border-line-width"])
            ?.copy(space = OdfUnits.length(p["fo:padding-$side"]) ?: pad)
        val borders = Borders(b("top"), b("bottom"), b("left"), b("right")).takeIf { !it.isEmpty }
        val outline = outlineLevel.takeIf { it > 0 } ?: st.outlineLevel(name) ?: 0
        val defaultTab = OdfUnits.length(st.props("paragraph", null, "paragraph-properties", true)["style:tab-stop-distance"]) ?: 36f
        return ParaStyle(
            align = align, indentLeft = left, indentRight = right, firstLine = first,
            spaceBefore = OdfUnits.length(p["fo:margin-top"]) ?: 0f, spaceAfter = OdfUnits.length(p["fo:margin-bottom"]) ?: 0f,
            line = line, keepNext = p["fo:keep-with-next"] == "always", keepLines = p["fo:keep-together"] == "always",
            pageBreakBefore = p["fo:break-before"] == "page", widowControl = (p["fo:widows"]?.toIntOrNull() ?: 2) > 0,
            tabs = tabs.sortedBy { it.pos }, borders = borders, shading = OdfUnits.color(p["fo:background-color"]),
            contextualSpacing = p["style:contextual-spacing"] == "true" || p["loext:contextual-spacing"] == "true",
            styleId = name, outline = outline, rtl = p["style:writing-mode"]?.startsWith("rl") == true, defaultTab = defaultTab,
        )
    }

    private fun paragraph(n: XmlNode, out: MutableList<Block>, list: ListCtx?, @Suppress("UNUSED_PARAMETER") depth: Int) {
        val styleName = n["text:style-name"]
        val outline = if (n.name == "text:h") n["text:outline-level"]?.toIntOrNull() ?: 1 else 0
        val style = paraStyleOf(styleName, list, outline)
        val bg = style.shading
        val inlines = ArrayList<Inline>()
        val ctx = InlineCtx(styleName, bg)
        inlines(n, ctx, null, null, inlines, leading = true)
        trimTrailing(inlines)
        val markStyle = runStyleOf(runProps(styleName, null), null, bg)
        val p = st.props("paragraph", styleName, "paragraph-properties", inStyles)
        val para = Paragraph(inlines, style, markStyle, list?.label)
        out.add(para)
        if (p["fo:break-after"] == "page") out.add(Paragraph(listOf(BreakInline(BreakKind.Page, markStyle)), ParaStyle(), markStyle))
    }

    private class InlineCtx(val paraStyle: String?, val background: Int?) {
        var lastWasSpace = true
    }

    /** Paragraf içeriği: metin (boşluklar ODF kuralıyla daraltılır), aralıklar, bağlantılar, alanlar, notlar, çizimler. */
    private fun inlines(n: XmlNode, ctx: InlineCtx, textStyle: String?, link: String?, out: MutableList<Inline>, leading: Boolean) {
        for (item in n.content) {
            if (item is String) {
                val props = runProps(ctx.paraStyle, textStyle)
                val style = runStyleOf(props, link, ctx.background)
                val sb = StringBuilder()
                for (ch in item) {
                    val ws = ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t'
                    if (ws) {
                        if (!ctx.lastWasSpace) sb.append(' ')
                        ctx.lastWasSpace = true
                    } else {
                        sb.append(ch)
                        ctx.lastWasSpace = false
                    }
                }
                if (sb.isEmpty()) continue
                val fontName = props["style:font-name"]?.let { st.fonts[it]?.first }
                val text = if (SymbolFonts.isSymbolFont(fontName)) SymbolFonts.map(fontName, sb.toString()) else sb.toString()
                add(out, text, style)
                continue
            }
            val k = item as XmlNode
            when (k.name) {
                "text:span" -> inlines(k, ctx, k["text:style-name"] ?: textStyle, link, out, false)
                "text:a" -> {
                    val href = k["xlink:href"]?.takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("mailto:") }
                    inlines(k, ctx, k["text:style-name"] ?: textStyle, href ?: link, out, false)
                }
                "text:s" -> {
                    val c = (k["text:c"]?.toIntOrNull() ?: 1).coerceIn(1, 1000)
                    add(out, " ".repeat(c), runStyleOf(runProps(ctx.paraStyle, textStyle), link, ctx.background))
                    ctx.lastWasSpace = true
                }
                "text:tab" -> { out.add(TabInline(runStyleOf(runProps(ctx.paraStyle, textStyle), link, ctx.background))); ctx.lastWasSpace = true }
                "text:line-break" -> { out.add(BreakInline(BreakKind.Line, runStyleOf(runProps(ctx.paraStyle, textStyle), link, ctx.background))); ctx.lastWasSpace = true }
                "text:page-number" -> { out.add(FieldInline(FieldKind.Page, runStyleOf(runProps(ctx.paraStyle, textStyle), null, ctx.background), k.deepText().ifEmpty { "1" })); ctx.lastWasSpace = false }
                "text:page-count" -> { out.add(FieldInline(FieldKind.NumPages, runStyleOf(runProps(ctx.paraStyle, textStyle), null, ctx.background), k.deepText().ifEmpty { "1" })); ctx.lastWasSpace = false }
                "text:note" -> note(k, ctx, textStyle, out)
                "draw:frame", "draw:custom-shape", "draw:rect", "draw:ellipse", "draw:line", "draw:g", "draw:polygon", "draw:path", "draw:a" -> {
                    val target = if (k.name == "draw:a") k.kids.firstOrNull() ?: continue else k
                    drawing(target, runStyleOf(runProps(ctx.paraStyle, textStyle), null, ctx.background))?.let { out.add(it) }
                }
                "office:annotation", "office:annotation-end", "text:bookmark", "text:bookmark-start", "text:bookmark-end",
                "text:reference-mark", "text:reference-mark-start", "text:reference-mark-end", "text:soft-page-break",
                "text:alphabetical-index-mark", "text:toc-mark", "text:change-start", "text:change-end", "text:change" -> Unit
                "text:ruby" -> k.child("text:ruby-base")?.let { inlines(it, ctx, textStyle, link, out, false) }
                else -> inlines(k, ctx, k["text:style-name"] ?: textStyle, link, out, false)
            }
        }
    }

    private fun add(out: MutableList<Inline>, text: String, style: RunStyle) {
        val last = out.lastOrNull()
        if (last is TextInline && last.style == style) out[out.size - 1] = TextInline(last.text + text, style) else out.add(TextInline(text, style))
    }

    private fun trimTrailing(out: MutableList<Inline>) {
        val last = out.lastOrNull() as? TextInline ?: return
        val t = last.text.trimEnd(' ')
        if (t.length == last.text.length) return
        if (t.isEmpty()) out.removeAt(out.size - 1) else out[out.size - 1] = TextInline(t, last.style)
    }

    private fun note(k: XmlNode, ctx: InlineCtx, textStyle: String?, out: MutableList<Inline>) {
        val end = k["text:note-class"] == "endnote"
        val label = k.child("text:note-citation")?.deepText()?.trim()?.ifEmpty { null }
            ?: if (end) PageContext.roman(endNo + 1).lowercase() else (footNo + 1).toString()
        val id = if (end) "e${++endNo}" else "f${++footNo}"
        val blocks = ArrayList<Block>()
        k.child("text:note-body")?.let { walk(it.kids, blocks, null) }
        if (blocks.isNotEmpty()) {
            val first = blocks.first()
            if (first is Paragraph) {
                val labelStyle = first.mark.copy(vertAlign = VertAlign.Super)
                blocks[0] = Paragraph(listOf(TextInline(label, labelStyle), TextInline(" ", first.mark)) + first.inlines, first.style, first.mark, first.label)
            }
        }
        if (end) endnotes[id] = blocks else footnotes[id] = blocks
        val style = runStyleOf(runProps(ctx.paraStyle, textStyle), null, ctx.background).copy(vertAlign = VertAlign.Super)
        out.add(NoteRefInline(id, label, style, end))
        ctx.lastWasSpace = false
    }

    private fun image(href: String?): ImageRef? {
        val h = href?.removePrefix("./") ?: return null
        return imageCache.getOrPut(h) {
            val bytes = pkg.bytes(h) ?: return@getOrPut null
            if (bytes.size > 40 * 1024 * 1024) null else ImageRef(bytes)
        }
    }

    /** Çerçeve ya da şekil: satır içiyse nesne, değilse yüzen nesne. */
    private fun drawing(n: XmlNode, style: RunStyle?): Inline? {
        val w = OdfUnits.length(n["svg:width"]) ?: OdfUnits.length(n["fo:min-width"]) ?: 0f
        var h = OdfUnits.length(n["svg:height"]) ?: OdfUnits.length(n["fo:min-height"]) ?: 0f
        val graphic = st.props("graphic", n["draw:style-name"], "graphic-properties", inStyles)
        val content = ArrayList<Op>()
        var text: TextFrame? = null
        when (n.name) {
            "draw:frame" -> {
                val img = n.child("draw:image")
                val box = n.child("draw:text-box")
                val obj = n.child("draw:object")
                when {
                    img != null -> {
                        images++
                        val ref = image(img["xlink:href"])
                        if (ref != null) content.add(ImageOp(ref, Box(0f, 0f, w, h), clip(graphic, ref)))
                        else { incomplete = true; content.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(Argb.rgb(230, 230, 230)))) }
                    }
                    box != null -> {
                        val blocks = ArrayList<Block>()
                        walk(box.kids, blocks, null)
                        if (h <= 0f) h = BlockLayout.layout(blocks, max(1f, w)).height
                        text = TextFrame(blocks, padding(graphic, "left"), padding(graphic, "top"), padding(graphic, "right"), padding(graphic, "bottom"),
                            when (graphic["draw:textarea-vertical-align"]) { "middle" -> PosAlign.Center; "bottom" -> PosAlign.Bottom; else -> PosAlign.Top },
                            autoGrow = n.child("draw:text-box")?.get("fo:min-height") != null)
                    }
                    obj != null -> {
                        incomplete = true
                        val replacement = n.children("draw:image").firstOrNull()
                        val ref = image(replacement?.get("xlink:href"))
                        if (ref != null && ref.format != com.eayd.arkive.doc.page.ImageFormat.UNKNOWN) content.add(ImageOp(ref, Box(0f, 0f, w, h)))
                        else content.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(Argb.rgb(242, 242, 242)), com.eayd.arkive.doc.page.Stroke(0.5f, Argb.rgb(180, 180, 180))))
                    }
                }
                frameDecor(graphic, w, h, content)
            }
            else -> {
                if (w <= 0f && h <= 0f && n.name != "draw:line") return null
                content.addAll(shape(n, graphic, w, h))
                val blocks = ArrayList<Block>()
                for (k in n.kids) if (k.name == "text:p" || k.name == "text:list") walk(listOf(k), blocks, null)
                if (blocks.isNotEmpty()) text = TextFrame(blocks, 7.2f, 3.6f, 7.2f, 3.6f, when (graphic["draw:textarea-vertical-align"]) { "middle" -> PosAlign.Center; "bottom" -> PosAlign.Bottom; else -> PosAlign.Top })
            }
        }
        val anchor = n["text:anchor-type"] ?: "paragraph"
        if (anchor == "as-char" && style != null) {
            val ops = ArrayList(content)
            text?.let { t ->
                val layout = BlockLayout.layout(t.blocks, max(1f, w - t.insetLeft - t.insetRight))
                layout.draw(ops, t.insetLeft, t.insetTop, PageContext.NONE)
            }
            return ObjectInline(w, h, Group(ops), style)
        }
        val hPos = graphic["style:horizontal-pos"]
        val vPos = graphic["style:vertical-pos"]
        val hRel = when (graphic["style:horizontal-rel"]) {
            "page" -> HRel.Page
            "page-content" -> HRel.Margin
            "page-start-margin" -> HRel.LeftMargin
            "page-end-margin" -> HRel.RightMargin
            "char" -> HRel.Character
            else -> if (anchor == "page") HRel.Page else HRel.Column
        }
        val vRel = when (graphic["style:vertical-rel"]) {
            "page" -> VRel.Page
            "page-content" -> VRel.Margin
            "line", "char", "text" -> VRel.Line
            else -> if (anchor == "page") VRel.Page else VRel.Paragraph
        }
        val wrap = when (graphic["style:wrap"]) {
            "none" -> Wrap.TopBottom
            "run-through" -> Wrap.None
            "left", "right", "parallel", "dynamic", "biggest" -> Wrap.Square
            else -> Wrap.TopBottom
        }
        val side = when (graphic["style:wrap"]) { "left" -> WrapSide.Left; "right" -> WrapSide.Right; "biggest", "dynamic" -> WrapSide.Largest; else -> WrapSide.Both }
        return AnchorInline(
            FloatObject(
                width = w, height = h, content = Group(content), text = text,
                hRel = hRel, hAlign = when (hPos) { "left" -> PosAlign.Left; "center" -> PosAlign.Center; "right" -> PosAlign.Right; "inside" -> PosAlign.Inside; "outside" -> PosAlign.Outside; else -> PosAlign.None },
                x = OdfUnits.length(n["svg:x"]) ?: 0f,
                vRel = vRel, vAlign = when (vPos) { "top" -> PosAlign.Top; "middle", "center" -> PosAlign.Center; "bottom" -> PosAlign.Bottom; else -> PosAlign.None },
                y = OdfUnits.length(n["svg:y"]) ?: 0f,
                wrap = wrap, wrapSide = side, behind = graphic["style:run-through"] == "background",
                distLeft = OdfUnits.length(graphic["fo:margin-left"]) ?: 0f, distRight = OdfUnits.length(graphic["fo:margin-right"]) ?: 0f,
                distTop = OdfUnits.length(graphic["fo:margin-top"]) ?: 0f, distBottom = OdfUnits.length(graphic["fo:margin-bottom"]) ?: 0f,
            ),
        )
    }

    private fun padding(g: Map<String, String>, side: String): Float = OdfUnits.length(g["fo:padding-$side"] ?: g["fo:padding"]) ?: 0f

    /** fo:clip="rect(top, right, bottom, left)" → kırpma oranları. */
    private fun clip(g: Map<String, String>, ref: ImageRef): Box? = OdfUnits.crop(g["fo:clip"], ref)

    private fun frameDecor(g: Map<String, String>, w: Float, h: Float, out: MutableList<Op>) {
        val fill = if (g["draw:fill"] == "solid" || (g["draw:fill"] == null && g["fo:background-color"] != null)) OdfUnits.color(g["draw:fill-color"] ?: g["fo:background-color"]) else null
        fill?.let { out.add(0, ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(it))) }
        val b = OdfUnits.border(g["fo:border"])
        if (b != null) out.add(ShapeOp(PathData.rect(b.width / 2, b.width / 2, w - b.width, h - b.width), null, com.eayd.arkive.doc.page.Stroke(b.width, b.color)))
    }

    /** Basit ODF şekilleri: dikdörtgen, elips, çizgi, özel şekil (enhanced-geometry türü hazır geometri adı olarak). */
    private fun shape(n: XmlNode, g: Map<String, String>, w: Float, h: Float): List<Op> {
        val fill: FillSpec? = when (g["draw:fill"] ?: "solid") {
            "none" -> null
            else -> OdfUnits.color(g["draw:fill-color"] ?: "#729fcf")?.let { FillSpec.Solid(it) }
        }
        val line: LineSpec? = if (g["draw:stroke"] == "none") null else LineSpec(
            OdfUnits.length(g["svg:stroke-width"])?.coerceAtLeast(0.25f) ?: 0.75f,
            OdfUnits.color(g["svg:stroke-color"] ?: "#3465a4") ?: Argb.BLACK,
            if (g["draw:stroke"] == "dash") floatArrayOf(3f, 2f) else null, LineCap.Butt, LineJoin.Round, null, null,
        )
        return when (n.name) {
            "draw:line" -> {
                val x1 = OdfUnits.length(n["svg:x1"]) ?: 0f
                val y1 = OdfUnits.length(n["svg:y1"]) ?: 0f
                val x2 = OdfUnits.length(n["svg:x2"]) ?: 0f
                val y2 = OdfUnits.length(n["svg:y2"]) ?: 0f
                listOf(ShapeOp(PathData.line(x1, y1, x2, y2), null, (line ?: return emptyList()).toStroke()))
            }
            "draw:ellipse" -> DrawingStyle.render(ShapeGeometry.preset("ellipse", w, h), fill, line, w, h)
            "draw:custom-shape" -> {
                val type = n.child("draw:enhanced-geometry")?.get("draw:type").orEmpty()
                val preset = when {
                    type == "ellipse" || type == "circle" -> "ellipse"
                    type == "round-rectangle" -> "roundRect"
                    type.startsWith("ooxml-") -> type.removePrefix("ooxml-")
                    ShapeGeometry.hasPreset(type) -> type
                    type == "isosceles-triangle" -> "triangle"
                    type == "right-triangle" -> "rtTriangle"
                    type == "diamond" -> "diamond"
                    type == "hexagon" -> "hexagon"
                    type == "octagon" -> "octagon"
                    type == "right-arrow" -> "rightArrow"
                    type == "left-arrow" -> "leftArrow"
                    type == "up-arrow" -> "upArrow"
                    type == "down-arrow" -> "downArrow"
                    type == "star5" -> "star5"
                    type == "heart" -> "heart"
                    else -> "rect"
                }
                DrawingStyle.render(ShapeGeometry.preset(preset, w, h), fill, line, w, h)
            }
            else -> DrawingStyle.render(ShapeGeometry.rect(w, h), fill, line, w, h)
        }
    }

    private fun table(t: XmlNode): Table? {
        val tableProps = st.props("table", t["table:style-name"], "table-properties", inStyles)
        val cols = ArrayList<Float>()
        val rel = ArrayList<Float?>()
        val colStyles = ArrayList<String?>()
        fun columns(n: XmlNode) {
            for (k in n.kids) when (k.name) {
                "table:table-column" -> {
                    val repeat = (k["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, 512)
                    val cp = st.props("table-column", k["table:style-name"], "table-column-properties", inStyles)
                    val wv = OdfUnits.length(cp["style:column-width"])
                    val rv = cp["style:rel-column-width"]?.removeSuffix("*")?.parseFloatOrNull()
                    repeat(repeat) { cols.add(wv ?: -1f); rel.add(rv); colStyles.add(k["table:default-cell-style-name"]) }
                }
                "table:table-columns", "table:table-header-columns", "table:table-column-group" -> columns(k)
            }
        }
        columns(t)
        val rowsXml = ArrayList<Pair<XmlNode, Boolean>>()
        fun rows(n: XmlNode, header: Boolean) {
            for (k in n.kids) when (k.name) {
                "table:table-row" -> {
                    val repeat = (k["table:number-rows-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, 100)
                    repeat(repeat) { rowsXml.add(k to header) }
                }
                "table:table-header-rows" -> rows(k, true)
                "table:table-rows", "table:table-row-group" -> rows(k, header)
            }
        }
        rows(t, false)
        if (rowsXml.isEmpty()) return null
        val nCols = max(cols.size, rowsXml.maxOf { (r, _) -> r.kids.filter { it.name == "table:table-cell" || it.name == "table:covered-table-cell" }.sumOf { (it["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceAtMost(512) } })
        while (cols.size < nCols) { cols.add(-1f); rel.add(null) }
        val tableWidth = OdfUnits.length(tableProps["style:width"])
            ?: OdfUnits.percent(tableProps["style:rel-width"])?.let { it * contentWidth }
        if (cols.any { it < 0f }) {
            val total = tableWidth ?: contentWidth
            val relSum = rel.filterNotNull().sum()
            for (i in cols.indices) if (cols[i] < 0f) {
                cols[i] = if (relSum > 0f && rel[i] != null) total * rel[i]!! / relSum else total / cols.size
            }
        }
        var grid = cols.toFloatArray()
        if (tableWidth != null && grid.sum() > 0f && kotlin.math.abs(grid.sum() - tableWidth) > 1f) {
            val k = tableWidth / grid.sum()
            grid = FloatArray(grid.size) { grid[it] * k }
        }
        val rowSpanLeft = IntArray(nCols)
        val spanOf = IntArray(nCols) { 1 }
        val outRows = ArrayList<Row>()
        for ((r, header) in rowsXml) {
            val rp = st.props("table-row", r["table:style-name"], "table-row-properties", inStyles)
            val cells = ArrayList<Cell>()
            var col = 0
            var skip = 0
            for (c in r.kids) {
                if (c.name != "table:table-cell" && c.name != "table:covered-table-cell") continue
                val repeat = (c["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, 512)
                repeat(repeat) {
                    if (c.name == "table:covered-table-cell" && skip > 0) { skip--; return@repeat }
                    if (col >= nCols) return@repeat
                    if (c.name == "table:covered-table-cell") {
                        if (rowSpanLeft[col] > 0) {
                            val vs = spanOf[col].coerceIn(1, nCols - col)
                            for (k in col until col + vs) rowSpanLeft[k] = maxOf(0, rowSpanLeft[k] - 1)
                            cells.add(Cell(emptyList(), vs, VMerge.Continue))
                            col += vs
                            skip = vs - 1
                        } else {
                            cells.add(Cell(emptyList()))
                            col++
                        }
                        return@repeat
                    }
                    val span = (c["table:number-columns-spanned"]?.toIntOrNull() ?: 1).coerceIn(1, nCols - col)
                    val rowSpan = (c["table:number-rows-spanned"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
                    val cp = st.props("table-cell", c["table:style-name"] ?: colStyles.getOrNull(col), "table-cell-properties", inStyles)
                    val blocks = ArrayList<Block>()
                    walk(c.kids, blocks, null)
                    fun b(side: String) = OdfUnits.border(cp["fo:border-$side"] ?: cp["fo:border"], cp["style:border-line-width-$side"] ?: cp["style:border-line-width"])
                    val pad = OdfUnits.length(cp["fo:padding"]) ?: 2.85f
                    fun padOf(side: String) = OdfUnits.length(cp["fo:padding-$side"]) ?: pad
                    cells.add(
                        Cell(
                            blocks, span, if (rowSpan > 1) VMerge.Restart else VMerge.None,
                            OdfUnits.color(cp["fo:background-color"]), CellBorders(b("top"), b("left"), b("bottom"), b("right")),
                            padOf("left"), padOf("top"), padOf("right"), padOf("bottom"),
                            when (cp["style:vertical-align"]) { "middle" -> PosAlign.Center; "bottom" -> PosAlign.Bottom; else -> PosAlign.Top },
                        ),
                    )
                    if (rowSpan > 1) {
                        for (k in col until minOf(nCols, col + span)) rowSpanLeft[k] = rowSpan - 1
                        spanOf[col] = span
                    }
                    col += span
                    skip = span - 1
                }
            }
            val minH = OdfUnits.length(rp["style:min-row-height"])
            val exactH = OdfUnits.length(rp["style:row-height"])
            outRows.add(
                Row(
                    cells, minH ?: exactH ?: 0f,
                    when { minH != null -> HeightRule.AtLeast; exactH != null -> HeightRule.Exact; else -> HeightRule.Auto },
                    header = header, cantSplit = rp["fo:keep-together"] == "always",
                ),
            )
        }
        val align = when (tableProps["table:align"]) { "center" -> Align.Center; "right" -> Align.Right; else -> Align.Left }
        return Table(outRows, grid, align, OdfUnits.length(tableProps["fo:margin-left"]) ?: 0f)
    }
}

private val RX_ODTREADER_1 = Regex("\\s+")
