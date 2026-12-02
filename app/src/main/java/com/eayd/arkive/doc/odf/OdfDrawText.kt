package com.eayd.arkive.doc.odf

import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.BreakKind
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.LabelSuffix
import com.eayd.arkive.doc.flow.LineRule
import com.eayd.arkive.doc.flow.LineSpacing
import com.eayd.arkive.doc.flow.ListLabel
import com.eayd.arkive.doc.flow.NumberFormats
import com.eayd.arkive.doc.flow.ObjectInline
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.TabAlign
import com.eayd.arkive.doc.flow.TabInline
import com.eayd.arkive.doc.flow.TabStop
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.FontGeneric
import com.eayd.arkive.doc.font.SymbolFonts
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull

/**
 * Metnin temel biçimi: nesnenin stili ([family] ailesinde [style]); ana hat yer tutucusunda düzeylerin sunu stilleri
 * ([outline], 1..9); liste stili yazılmamış listeler için [listStyle]; "otomatik" yazı rengi için [background].
 * [fallback], üst stili yazılmamış yer tutucu stilinin yerine geçen ana sayfa sunu stilidir ("<ana sayfa>-title" ...).
 */
internal class TextBase(
    val family: String,
    val style: String?,
    val outline: ((Int) -> String?)? = null,
    val listStyle: XmlNode? = null,
    val background: Int = Argb.WHITE,
    val defaultSize: Float = 18f,
    val fallback: String? = null,
)

/**
 * Çizim nesnelerindeki metin (sunu ve çizim şekilleri, çerçeveler, tablo hücreleri): biçim zinciri nesnenin çizim ya
 * da sunu stilinden başlar, paragraf ve aralık stilleriyle sürer; yüzde yazı boyutları üst değere göre çözülür;
 * listeler madde imi, resim ([picture] ile yüklenir) ya da numarayla; alanlar [field] ile doldurulur (null dönerse kayıtlı
 * metin yazılır).
 */
internal class OdfDrawText(
    private val st: OdfStyles,
    private val inStyles: Boolean,
    private val picture: (String?) -> ImageRef? = { null },
    private val field: (XmlNode) -> String?,
) {
    private val runCache = HashMap<Map<String, String>, RunStyle>()

    private class Counters {
        val values = IntArray(10) { Int.MIN_VALUE }
        var style: XmlNode? = null
    }

    /** [container] içindeki paragraflar ve listeler. */
    fun paragraphs(container: XmlNode, base: TextBase): List<Paragraph> {
        val out = ArrayList<Paragraph>()
        val ctx = Ctx(base)
        for (k in container.kids) when (k.name) {
            "text:p", "text:h" -> out.add(paragraph(k, ctx, 0, null, null, false))
            "text:list" -> list(k, ctx, 0, null, out)
        }
        return out
    }

    private inner class Ctx(val base: TextBase) {
        val counters = Counters()
        private val baseMaps = HashMap<String, List<Map<String, String>>>()

        /** Düzeyin temel özellikleri: ana hat yer tutucusunda düzeyin sunu stili ve nesnenin kendi otomatik stili. */
        fun base(level: Int, group: String): List<Map<String, String>> = baseMaps.getOrPut("$level|$group") {
            val outlineStyle = if (level > 0) base.outline?.invoke(level + 1) else null
            if (outlineStyle != null) {
                val list = ArrayList(st.chain("presentation", outlineStyle, group, inStyles))
                if (st.isAutomatic(base.family, base.style, inStyles)) st.style(base.family, base.style, inStyles)?.props?.get(group)?.let { list.add(it) }
                list
            } else if (base.fallback != null) {
                val list = ArrayList(st.chain("presentation", base.fallback, group, inStyles))
                st.style(base.family, base.style, inStyles)?.props?.get(group)?.let { list.add(it) }
                list
            } else {
                st.chain(base.family, base.style, group, inStyles)
            }
        }
    }

    private fun own(family: String, name: String?, group: String): List<Map<String, String>> =
        st.styleChain(family, name, inStyles).asReversed().mapNotNull { it.props[group] }

    private fun list(n: XmlNode, ctx: Ctx, level: Int, inherited: XmlNode?, out: MutableList<Paragraph>) {
        val ls = n["text:style-name"]?.let { st.listStyles[it] } ?: inherited ?: ctx.base.listStyle
        val c = ctx.counters
        if (level == 0 && n["text:continue-numbering"] != "true" && n["text:continue-list"] == null) c.values.fill(Int.MIN_VALUE)
        for (item in n.kids) {
            if (item.name != "text:list-item" && item.name != "text:list-header") continue
            val header = item.name == "text:list-header"
            var first = true
            for (k in item.kids) when (k.name) {
                "text:p", "text:h" -> {
                    out.add(paragraph(k, ctx, level, ls, item["text:start-value"]?.toIntOrNull(), !header && first))
                    first = false
                }
                "text:list" -> list(k, ctx, level + 1, ls, out)
            }
        }
    }

    private fun levelStyle(ls: XmlNode?, level: Int): XmlNode? =
        ls?.kids?.firstOrNull { it.name.startsWith("text:list-level-style") && (it["text:level"]?.toIntOrNull() ?: 1) == level + 1 }

    private fun paragraph(p: XmlNode, ctx: Ctx, level: Int, ls: XmlNode?, start: Int?, labelled: Boolean): Paragraph {
        val pStyle = p["text:style-name"]
        val paraMaps = ctx.base(level, "paragraph-properties") + own("paragraph", pStyle, "paragraph-properties")
        val textMaps = ctx.base(level, "text-properties") + own("paragraph", pStyle, "text-properties")
        val mark = run(textMaps, ctx.base, null)
        val inlines = ArrayList<Inline>()
        val state = booleanArrayOf(true)
        inlines(p, ctx.base, textMaps, null, inlines, state)
        trimTrailing(inlines)
        val pp = HashMap<String, String>()
        for (m in paraMaps) pp.putAll(m)
        val lvl = if (ls != null && level >= 0) levelStyle(ls, level) else null
        var label: ListLabel? = null
        var left = OdfUnits.length(pp["fo:margin-left"]) ?: 0f
        var first = OdfUnits.length(pp["fo:text-indent"]) ?: 0f
        if (lvl != null) {
            val props = lvl.child("style:list-level-properties")
            val la = props?.child("style:list-level-label-alignment")
            if (la != null && props["text:list-level-position-and-space-mode"] == "label-alignment") {
                left += OdfUnits.length(la["fo:margin-left"]) ?: 0f
                first += OdfUnits.length(la["fo:text-indent"]) ?: 0f
            } else {
                val before = OdfUnits.length(props?.get("text:space-before")) ?: 0f
                val minW = OdfUnits.length(props?.get("text:min-label-width")) ?: 0f
                left += before + minW
                first -= minW
            }
            if (labelled) label = label(lvl, ls!!, level, ctx, start, inlines, mark)
        }
        return Paragraph(inlines, paraStyle(pp, left, first, mark.size, pStyle, ctx.base), mark, label)
    }

    private fun label(lvl: XmlNode, ls: XmlNode, level: Int, ctx: Ctx, start: Int?, inlines: List<Inline>, mark: RunStyle): ListLabel? {
        val c = ctx.counters
        if (c.style !== ls) { c.values.fill(Int.MIN_VALUE); c.style = ls }
        val startValue = lvl["text:start-value"]?.toIntOrNull() ?: 1
        if (start != null) c.values[level] = start - 1
        c.values[level] = if (c.values[level] == Int.MIN_VALUE) startValue else c.values[level] + 1
        for (k in level + 1 until c.values.size) c.values[k] = Int.MIN_VALUE
        val tp = lvl.child("style:text-properties")?.attrs.orEmpty()
        val textStyle = (inlines.firstOrNull { it is TextInline } as? TextInline)?.style ?: mark
        val text = when (lvl.name) {
            "text:list-level-style-bullet" -> {
                val ch = lvl["text:bullet-char"] ?: return null
                if (ch.isEmpty()) return null
                val font = tp["style:font-name"]?.let { st.fonts[it]?.first } ?: tp["fo:font-family"]?.trim('\'', '"')
                when {
                    SymbolFonts.isSymbolFont(font) -> SymbolFonts.map(font, ch)
                    ch[0].code in 0xE000..0xF8FF -> "•"
                    else -> ch
                }
            }
            "text:list-level-style-number" -> {
                val fmt = lvl["style:num-format"].orEmpty()
                if (fmt.isEmpty()) {
                    (lvl["style:num-prefix"].orEmpty() + lvl["style:num-suffix"].orEmpty()).ifEmpty { return null }
                } else {
                    val display = (lvl["text:display-levels"]?.toIntOrNull() ?: 1).coerceIn(1, level + 1)
                    val sb = StringBuilder(lvl["style:num-prefix"].orEmpty())
                    for (l in level + 1 - display..level) {
                        val s = levelStyle(ls, l)
                        val v = if (c.values[l] == Int.MIN_VALUE) (s?.get("text:start-value")?.toIntOrNull() ?: 1) else c.values[l]
                        sb.append(NumberFormats.odf(v, s?.get("style:num-format") ?: "1", s?.get("style:num-letter-sync") == "true"))
                        if (l < level) sb.append('.')
                    }
                    sb.append(lvl["style:num-suffix"].orEmpty())
                    sb.toString()
                }
            }
            "text:list-level-style-image" -> return imageLabel(lvl, textStyle) ?: ListLabel("•", textStyle, LabelSuffix.Tab)
            else -> return null
        }
        val rel = OdfUnits.percent(tp["fo:font-size"]) ?: OdfUnits.percent(lvl["text:bullet-relative-size"])
        val family = tp["style:font-name"]?.let { st.fonts[it]?.first } ?: tp["fo:font-family"]?.trim('\'', '"')
        val bigDot = text == "\u25CF" && FontBook.normalize(family).let { it == "opensymbol" || it == "starsymbol" }
        val size = (rel?.let { textStyle.size * it } ?: OdfUnits.length(tp["fo:font-size"]) ?: textStyle.size) * (if (bigDot) 1.4f else 1f)
        val face = if (family != null && !SymbolFonts.isSymbolFont(family)) {
            FontBook.current.resolve(family, textStyle.font.bold && lvl.name.endsWith("number"), false)
        } else textStyle.font
        val color = if (tp["style:use-window-font-color"] == "true" || tp["fo:color"] == null) textStyle.color else OdfUnits.color(tp["fo:color"]) ?: textStyle.color
        val props = lvl.child("style:list-level-properties")
        val follow = props?.child("style:list-level-label-alignment")?.get("text:label-followed-by")
        val suffix = when (follow) { "space" -> LabelSuffix.Space; "nothing" -> LabelSuffix.Nothing; else -> LabelSuffix.Tab }
        val align = when (props?.get("fo:text-align")) { "center" -> Align.Center; "end", "right" -> Align.Right; else -> Align.Left }
        val raise = if (lvl.name == "text:list-level-style-bullet") {
            val t = textStyle.font
            ((t.ascent - t.descent) * textStyle.size - (face.ascent - face.descent) * size) / 2
        } else 0f
        return ListLabel(text, RunStyle(face, size, color, vertAlign = VertAlign.Baseline, raise = raise), suffix, align)
    }

    /** Resimli madde imi: fo:width/fo:height boyutunda (yoksa yazı boyutunda), satırın ortasına hizalı. */
    private fun imageLabel(lvl: XmlNode, textStyle: RunStyle): ListLabel? {
        val ref = picture(lvl["xlink:href"]) ?: return null
        val props = lvl.child("style:list-level-properties")
        val w = OdfUnits.length(props?.get("fo:width")) ?: textStyle.size
        val h = OdfUnits.length(props?.get("fo:height")) ?: textStyle.size
        if (w <= 0f || h <= 0f) return null
        val t = textStyle.font
        val center = (t.ascent - t.descent) * textStyle.size / 2
        val obj = ObjectInline(w, h, Group(listOf(ImageOp(ref, Box(0f, 0f, w, h)))), textStyle, h / 2 - center)
        return ListLabel("", textStyle, LabelSuffix.Tab, Align.Left, obj)
    }

    private fun paraStyle(p: Map<String, String>, left: Float, first: Float, size: Float, name: String?, base: TextBase): ParaStyle {
        val align = when (p["fo:text-align"]) {
            "center" -> Align.Center
            "end", "right" -> Align.Right
            "justify" -> if (p["fo:text-align-last"] == "justify") Align.Distribute else Align.Justify
            else -> Align.Left
        }
        val lh = p["fo:line-height"]
        val line = when {
            lh != null && lh.endsWith("%") -> LineSpacing(LineRule.Auto, (OdfUnits.percent(lh) ?: 1f).coerceIn(0.25f, 10f), above = true)
            lh != null && lh != "normal" -> OdfUnits.length(lh)?.let { LineSpacing(LineRule.Exact, it, above = true) } ?: LineSpacing()
            p["style:line-height-at-least"] != null -> LineSpacing(LineRule.AtLeast, OdfUnits.length(p["style:line-height-at-least"]) ?: 0f)
            p["style:line-spacing"] != null -> LineSpacing(LineRule.Auto, 1f + (OdfUnits.length(p["style:line-spacing"]) ?: 0f) / (size * 1.17f).coerceAtLeast(1f))
            else -> LineSpacing()
        }
        val tabs = ArrayList<TabStop>()
        val chains = st.styleChain("paragraph", name, inStyles) + st.styleChain(base.family, base.style, inStyles)
        for (s in chains) {
            val ts = s.node.child("style:paragraph-properties")?.child("style:tab-stops") ?: continue
            val list = ts.children("style:tab-stop")
            if (list.isEmpty()) continue
            for (t in list) {
                val pos = (OdfUnits.length(t["style:position"]) ?: continue) + left
                val a = when (t["style:type"]) { "center" -> TabAlign.Center; "right" -> TabAlign.Right; "char" -> TabAlign.Decimal; else -> TabAlign.Left }
                val leader = t["style:leader-text"]?.firstOrNull()?.takeIf { it != ' ' }
                tabs.add(TabStop(pos, a, leader))
            }
            break
        }
        val dist = OdfUnits.length(p["style:tab-stop-distance"] ?: p["loext:tab-stop-distance"])?.takeIf { it > 0f } ?: 35.43f
        return ParaStyle(
            align = align, indentLeft = left, indentRight = OdfUnits.length(p["fo:margin-right"]) ?: 0f, firstLine = first,
            spaceBefore = OdfUnits.length(p["fo:margin-top"]) ?: 0f, spaceAfter = OdfUnits.length(p["fo:margin-bottom"]) ?: 0f,
            line = line, tabs = tabs.sortedBy { it.pos }, shading = OdfUnits.color(p["fo:background-color"]),
            rtl = p["style:writing-mode"]?.startsWith("rl") == true, defaultTab = dist, styleId = name,
        )
    }

    /** Paragraf içeriği: boşluklar ODF kuralıyla daraltılır; aralıklar, bağlantılar, alanlar, sekmeler, satır sonları. */
    private fun inlines(n: XmlNode, base: TextBase, maps: List<Map<String, String>>, link: String?, out: MutableList<Inline>, lastSpace: BooleanArray) {
        for (item in n.content) {
            if (item is String) {
                add(out, collapse(item, lastSpace), maps, base, link)
                continue
            }
            val k = item as XmlNode
            when (k.name) {
                "text:span" -> inlines(k, base, maps + own("text", k["text:style-name"], "text-properties"), link, out, lastSpace)
                "text:a" -> {
                    val raw = k["xlink:href"]
                    val href = raw?.takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("mailto:") }
                    val linkMaps = if (raw.isNullOrEmpty()) maps else maps + LINK_COLOR
                    inlines(k, base, linkMaps + own("text", k["text:style-name"], "text-properties"), href ?: link, out, lastSpace)
                }
                "text:s" -> {
                    val c = (k["text:c"]?.toIntOrNull() ?: 1).coerceIn(1, 1000)
                    add(out, " ".repeat(c), maps, base, link)
                    lastSpace[0] = true
                }
                "text:tab" -> { out.add(TabInline(run(maps, base, link))); lastSpace[0] = true }
                "text:line-break" -> { out.add(BreakInline(BreakKind.Line, run(maps, base, link))); lastSpace[0] = true }
                "text:soft-page-break", "text:bookmark", "text:bookmark-start", "text:bookmark-end", "office:annotation",
                "office:annotation-end", "text:reference-mark", "text:reference-mark-start", "text:reference-mark-end",
                "text:change-start", "text:change-end", "text:change", "text:toc-mark", "text:alphabetical-index-mark" -> Unit
                "text:page-number", "text:page-count", "presentation:date-time", "presentation:footer", "presentation:header",
                "text:date", "text:time", "text:title", "text:subject", "text:author-name", "text:file-name", "text:sender-name",
                "loext:page-name", "text:page-name" -> {
                    val v = field(k) ?: k.deepText()
                    if (v.isNotEmpty()) {
                        add(out, v, maps, base, link)
                        lastSpace[0] = v.endsWith(" ")
                    }
                }
                "text:ruby" -> k.child("text:ruby-base")?.let { inlines(it, base, maps, link, out, lastSpace) }
                "text:note" -> Unit
                else -> if (!k.name.startsWith("draw:")) inlines(k, base, maps, link, out, lastSpace)
            }
        }
    }

    private fun collapse(s: String, lastSpace: BooleanArray): String {
        val sb = StringBuilder()
        for (ch in s) {
            if (ch == ' ' || ch == '\n' || ch == '\r' || ch == '\t') {
                if (!lastSpace[0]) sb.append(' ')
                lastSpace[0] = true
            } else {
                sb.append(ch)
                lastSpace[0] = false
            }
        }
        return sb.toString()
    }

    private fun add(out: MutableList<Inline>, text: String, maps: List<Map<String, String>>, base: TextBase, link: String?) {
        if (text.isEmpty()) return
        val style = run(maps, base, link)
        val font = merged(maps, base)["style:font-name"]?.let { st.fonts[it]?.first } ?: merged(maps, base)["fo:font-family"]
        val t = if (SymbolFonts.isSymbolFont(font)) SymbolFonts.map(font, text) else text
        val last = out.lastOrNull()
        if (last is TextInline && last.style == style) out[out.size - 1] = TextInline(last.text + t, style) else out.add(TextInline(t, style))
    }

    private fun trimTrailing(out: MutableList<Inline>) {
        val last = out.lastOrNull() as? TextInline ?: return
        val t = last.text.trimEnd(' ')
        if (t.length == last.text.length) return
        if (t.isEmpty()) out.removeAt(out.size - 1) else out[out.size - 1] = TextInline(t, last.style)
    }

    private val mergeCache = HashMap<List<Map<String, String>>, Map<String, String>>()

    /** Zinciri birleştirir: yüzde yazı boyutu üst boyuta göre; fo:color ile otomatik renk birbirini ezer. */
    private fun merged(maps: List<Map<String, String>>, base: TextBase): Map<String, String> = mergeCache.getOrPut(maps) {
        val out = HashMap<String, String>()
        var size = base.defaultSize
        var auto = false
        for (m in maps) {
            m["fo:font-size"]?.let { v ->
                val pct = OdfUnits.percent(v)
                if (pct != null) size *= pct else OdfUnits.length(v)?.let { size = it }
            }
            if (m["style:use-window-font-color"] == "true") auto = true
            if (m["fo:color"] != null) auto = false
            out.putAll(m)
        }
        out["fo:font-size"] = "${size}pt"
        if (auto) out.remove("fo:color")
        out
    }

    private fun run(maps: List<Map<String, String>>, base: TextBase, link: String?): RunStyle {
        val p = merged(maps, base)
        val key = if (link == null) p else p + ("\u0000link" to link)
        return runCache.getOrPut(key) { runStyle(p, link, base) }
    }

    private fun runStyle(p: Map<String, String>, link: String?, base: TextBase): RunStyle {
        val face = p["style:font-name"]?.let { st.fonts[it] }
        val family = face?.first ?: p["fo:font-family"]?.trim('\'', '"') ?: "Liberation Sans"
        val bold = p["fo:font-weight"].let { it == "bold" || (it?.toIntOrNull() ?: 400) >= 600 }
        val italic = p["fo:font-style"] == "italic" || p["fo:font-style"] == "oblique"
        val generic = face?.second ?: when (p["style:font-family-generic"]) { "roman" -> FontGeneric.Serif; "swiss" -> FontGeneric.Sans; "modern" -> FontGeneric.Mono; else -> null }
        val font = FontBook.current.resolve(family, bold, italic, generic)
        val size = OdfUnits.length(p["fo:font-size"]) ?: base.defaultSize
        var vert = VertAlign.Baseline
        var raise = 0f
        var scale = 1f
        p["style:text-position"]?.trim()?.split(Regex("\\s+"))?.let { parts ->
            val first = parts[0]
            val rel = parts.getOrNull(1)?.removeSuffix("%")?.parseFloatOrNull()
            when {
                first == "super" -> vert = VertAlign.Super
                first == "sub" -> vert = VertAlign.Sub
                first.endsWith("%") -> {
                    val v = first.removeSuffix("%").parseFloatOrNull() ?: 0f
                    if (rel != null && rel < 100f && v != 0f) {
                        raise = size * v / 100f
                        scale = rel / 100f
                    } else if (v != 0f) {
                        vert = if (v > 0f) VertAlign.Super else VertAlign.Sub
                    }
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
        val ulColor = p["style:text-underline-color"]?.takeIf { it != "font-color" }?.let { OdfUnits.color(it) }
        val explicit = OdfUnits.color(p["fo:color"])
        val color = explicit ?: if (isDark(base.background)) Argb.WHITE else Argb.BLACK
        return RunStyle(
            font = font, size = (size * scale).coerceAtLeast(1f), color = color, underline = underline, underlineColor = ulColor,
            strike = strike && !dstrike, doubleStrike = dstrike, highlight = OdfUnits.color(p["fo:background-color"]),
            vertAlign = vert, caps = p["fo:text-transform"] == "uppercase", smallCaps = p["fo:font-variant"] == "small-caps",
            spacing = OdfUnits.length(p["fo:letter-spacing"]?.takeIf { it != "normal" }) ?: 0f,
            scale = OdfUnits.percent(p["style:text-scale"]) ?: 1f, raise = raise, link = link,
            shadow = p["fo:text-shadow"].let { it != null && it != "none" }, outline = p["style:text-outline"] == "true",
        )
    }

    companion object {
        /** Bağlantı metninin rengi (LibreOffice gibi lacivert); aralık stilindeki renk bunu ezer. */
        private val LINK_COLOR = mapOf("fo:color" to "#000080")

        fun isDark(c: Int): Boolean = Argb.alpha(c) > 128 && (Argb.red(c) * 76 + Argb.green(c) * 151 + Argb.blue(c) * 29) / 256 < 128

        /** Sığdırma küçültmesi: yazı boyutları ve paragraf aralıkları [f] ile çarpılır. */
        fun scaled(paras: List<Paragraph>, f: Float): List<Paragraph> {
            if (f >= 0.999f) return paras
            fun rs(s: RunStyle) = s.copy(size = s.size * f, spacing = s.spacing * f, raise = s.raise * f)
            return paras.map { p ->
                val inl = p.inlines.map { i ->
                    when (i) {
                        is TextInline -> TextInline(i.text, rs(i.style))
                        is TabInline -> TabInline(rs(i.style))
                        is BreakInline -> BreakInline(i.kind, rs(i.style))
                        else -> i
                    }
                }
                val s = p.style
                val line = if (s.line.rule == LineRule.Auto) s.line else LineSpacing(s.line.rule, s.line.value * f, s.line.above)
                val ps = ParaStyle(
                    s.align, s.indentLeft, s.indentRight, s.firstLine, s.spaceBefore * f, s.spaceAfter * f, line, s.keepNext,
                    s.keepLines, s.pageBreakBefore, s.widowControl, s.tabs, s.borders, s.shading, s.contextualSpacing, s.styleId,
                    s.outline, s.rtl, s.defaultTab, s.autoBefore, s.autoAfter,
                )
                val label = p.label?.let { l ->
                    val img = l.image?.let { ObjectInline(it.width * f, it.height * f, Group(listOf(it.content), Affine.scale(f, f)), rs(it.style), it.descent * f) }
                    ListLabel(l.text, rs(l.style), l.suffix, l.align, img)
                }
                Paragraph(inl, ps, rs(p.mark), label)
            }
        }
    }
}
