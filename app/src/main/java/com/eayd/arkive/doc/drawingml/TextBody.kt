package com.eayd.arkive.doc.drawingml

import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.BlockLayout
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.BreakKind
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.LabelSuffix
import com.eayd.arkive.doc.flow.LineRule
import com.eayd.arkive.doc.flow.LineSpacing
import com.eayd.arkive.doc.flow.ListLabel
import com.eayd.arkive.doc.flow.NumberFormats
import com.eayd.arkive.doc.flow.ObjectInline
import com.eayd.arkive.doc.flow.PageContext
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.ParagraphMeasure
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.TabAlign
import com.eayd.arkive.doc.flow.TabInline
import com.eayd.arkive.doc.flow.TabStop
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.SymbolFonts
import com.eayd.arkive.doc.ooxml.DrawingColor
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.wordml.OfficeMath
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import kotlin.math.max
import kotlin.math.min

/**
 * Metin düzeyi biçimleri: düşükten yükseğe öncelikli lstStyle benzeri kaplar (sunu varsayılanı, ana slayt stilleri,
 * yer tutucuların lstStyle'ları, şeklin kendi lstStyle'ı).
 */
class TextLevels(
    private val sources: List<XmlNode> = emptyList(),
    private val ownStart: Int = sources.size,
    private val tail: List<XmlNode> = emptyList(),
) {

    fun plus(lstStyle: XmlNode?): TextLevels =
        if (lstStyle == null || lstStyle.kids.isEmpty()) this else TextLevels(sources + lstStyle, ownStart + 1, tail)

    /** Şeklin kendi lstStyle'ı: biçimi şekil stilinin yazı başvurusundan (fontRef) önce gelir. */
    fun plusOwn(lstStyle: XmlNode?): TextLevels =
        if (lstStyle == null || lstStyle.kids.isEmpty()) TextLevels(sources, sources.size, tail) else TextLevels(sources + lstStyle, sources.size, tail)

    /** Tüm düzeylerin en altına eklenen a:pPr düğümleri (grafiklerde öğenin ve grafiğin txPr'si, yüksekten düşüğe). */
    fun withBase(pPrs: List<XmlNode>): TextLevels = if (pPrs.isEmpty()) this else TextLevels(sources, ownStart, tail + pPrs)

    /** [level] (0 tabanlı) için yüksekten düşüğe pPr düğümleri; düzey yoksa a:defPPr. */
    fun chain(level: Int): List<XmlNode> = split(level).let { it.first + it.second }

    /** Şeklin kendi düğümleri ve miras düğümleri ayrı ayrı (yüksekten düşüğe). */
    fun split(level: Int): Pair<List<XmlNode>, List<XmlNode>> {
        val name = "a:lvl${level.coerceIn(0, 8) + 1}pPr"
        val own = ArrayList<XmlNode>(2)
        val base = ArrayList<XmlNode>(sources.size * 2)
        for (k in sources.indices.reversed()) {
            val s = sources[k]
            val into = if (k >= ownStart) own else base
            s.child(name)?.let { into.add(it) }
            s.child("a:defPPr")?.let { into.add(it) }
        }
        base.addAll(tail)
        return own to base
    }

    companion object {
        val EMPTY = TextLevels()
    }
}

/** Metin dönüştürme bağlamı: tema, şekil stilinin yazı başvurusu (fontRef), resimler ve slayt numarası. */
class TextContext(
    val theme: Theme,
    val fontRef: XmlNode? = null,
    val images: (String?) -> ImageRef? = { null },
    val slideNumber: Int = 1,
    val dateText: String? = null,
    /** Metin rengi yoksa kullanılacak renk (tablo stili, grafik). */
    val defaultColor: Int? = null,
    /** Yazı boyutu yoksa (punto). */
    val defaultSize: Float = 18f,
    /** Kalınlık ve eğiklik verilmemişse (tablo stilinin bölümü). */
    val defaultBold: Boolean = false,
    val defaultItalic: Boolean = false,
    /** SmartArt renk tanımındaki metin rengi; stilin fontRef renginin yerine geçer. */
    val labelColor: Int? = null,
    /** Alan (a:fld) türüne göre metin; null dönerse alanın kayıtlı metni kullanılır (grafik etiketleri). */
    val fields: ((String) -> String?)? = null,
)

/**
 * DrawingML metin gövdesi (p:txBody, a:txBody, c:rich, dsp:txBody): paragraf ve yazı biçimleri, madde imleri,
 * otomatik numaralar, sekmeler, alanlar, otomatik sığdırma ölçeği; kutu içinde iç boşluk, dikey hizalama, sarmasız
 * metin, dikey yazı ve sütunlarla çizim.
 */
object TextBody {

    private const val EMU = EMU_PER_PT

    /** Gövdedeki paragraflar akış paragraflarına. [bodyPr] otomatik sığdırma ölçeği için. */
    fun paragraphs(txBody: XmlNode, levels: TextLevels, ctx: TextContext, bodyPr: List<XmlNode> = emptyList()): List<Paragraph> {
        val fit = bodyPr.firstNotNullOfOrNull { it.child("a:normAutofit") }
        val fontScale = (fit?.get("fontScale")?.parseFloatOrNull() ?: 100_000f) / 100_000f
        val lineReduce = (fit?.get("lnSpcReduction")?.parseFloatOrNull() ?: 0f) / 100_000f
        val counters = IntArray(9)
        val types = arrayOfNulls<String>(9)
        val out = ArrayList<Paragraph>()
        for (p in txBody.kids) {
            if (p.name.substringAfter(':') != "p") continue
            out.add(paragraph(p, levels, ctx, fontScale, lineReduce, counters, types))
        }
        return out
    }

    private fun paragraph(
        p: XmlNode, levels: TextLevels, ctx: TextContext, fontScale: Float, lineReduce: Float,
        counters: IntArray, types: Array<String?>,
    ): Paragraph {
        val pPr = p.child("a:pPr")
        val level = (pPr?.get("lvl")?.toIntOrNull() ?: 0).coerceIn(0, 8)
        val (ownLevels, baseLevels) = levels.split(level)
        val chain = listOfNotNull(pPr) + ownLevels + baseLevels
        fun attr(name: String): String? = chain.firstNotNullOfOrNull { it[name] }
        fun child(name: String): XmlNode? = chain.firstNotNullOfOrNull { it.child(name) }
        val ownCount = (listOfNotNull(pPr) + ownLevels).count { it.child("a:defRPr") != null }
        val runDefaults = chain.mapNotNull { it.child("a:defRPr") }
        fun rs(rPr: XmlNode?) = runStyle(listOfNotNull(rPr) + runDefaults, ctx, fontScale, ownCount + if (rPr != null) 1 else 0)
        val inlines = ArrayList<Inline>()
        var firstStyle: RunStyle? = null
        var firstSize = 0f
        fun walk(k: XmlNode) {
            when (k.name.substringAfter(':')) {
                "AlternateContent" -> alternateOf(k)?.kids?.forEach { walk(it) }
                "m" -> {
                    val st = rs(null)
                    if (firstStyle == null) { firstStyle = st.first; firstSize = st.second }
                    OfficeMath.inlines(k, st.first, inlines) { r -> rs(r).first }
                }
                "r" -> {
                    val st = rs(k.child("a:rPr"))
                    if (firstStyle == null) { firstStyle = st.first; firstSize = st.second }
                    addText(k.child("a:t")?.text.orEmpty(), st.first, inlines, st.third)
                }
                "br" -> {
                    val st = rs(k.child("a:rPr"))
                    inlines.add(BreakInline(BreakKind.Line, st.first))
                }
                "fld" -> {
                    val st = rs(k.child("a:rPr"))
                    if (firstStyle == null) { firstStyle = st.first; firstSize = st.second }
                    val type = k["type"].orEmpty()
                    val text = ctx.fields?.invoke(type) ?: when {
                        type == "slidenum" -> ctx.slideNumber.toString()
                        type.startsWith("datetime") && ctx.dateText != null && k.child("a:t")?.text.isNullOrEmpty() -> ctx.dateText
                        else -> k.child("a:t")?.text.orEmpty()
                    }
                    addText(text, st.first, inlines, st.third)
                }
            }
        }
        for (k in p.kids) walk(k)
        val endStyle = rs(p.child("a:endParaRPr"))
        val mark = firstStyle ?: endStyle.first
        val size = if (firstStyle != null) firstSize else endStyle.second
        val algn = when (attr("algn")) {
            "ctr" -> Align.Center
            "r" -> Align.Right
            "just", "justLow" -> Align.Justify
            "dist", "thaiDist" -> Align.Distribute
            else -> Align.Left
        }
        val marL = attr("marL")?.parseFloatOrNull()?.div(EMU) ?: 0f
        val marR = attr("marR")?.parseFloatOrNull()?.div(EMU) ?: 0f
        val indent = attr("indent")?.parseFloatOrNull()?.div(EMU) ?: 0f
        val line = spacing(child("a:lnSpc"), size, isLine = true)?.let { ls ->
            if (ls.rule == LineRule.Auto) LineSpacing(LineRule.Auto, max(0.3f, ls.value - lineReduce), above = true) else ls.copy(above = true)
        } ?: LineSpacing(LineRule.Auto, max(0.3f, 1f - lineReduce), above = true)
        val before = spacing(child("a:spcBef"), size, isLine = false)?.value ?: 0f
        val after = spacing(child("a:spcAft"), size, isLine = false)?.value ?: 0f
        val tabs = child("a:tabLst")?.kids?.mapNotNull { t ->
            val pos = t["pos"]?.parseFloatOrNull()?.div(EMU) ?: return@mapNotNull null
            TabStop(pos, when (t["algn"]) { "ctr" -> TabAlign.Center; "r" -> TabAlign.Right; "dec" -> TabAlign.Decimal; else -> TabAlign.Left })
        }.orEmpty()
        val defTab = attr("defTabSz")?.parseFloatOrNull()?.div(EMU) ?: 72f
        val style = ParaStyle(
            align = algn,
            indentLeft = marL,
            indentRight = marR,
            firstLine = indent,
            spaceBefore = before,
            spaceAfter = after,
            line = line,
            widowControl = false,
            tabs = tabs,
            rtl = attr("rtl") == "1",
            defaultTab = defTab,
        )
        val label = if (inlines.isEmpty()) null else bullet(chain, mark, size, ctx, level, counters, types, indent)
        if (label == null) {
            types[level] = null
            counters[level] = 0
        }
        for (d in level + 1 until 9) { types[d] = null; counters[d] = 0 }
        return Paragraph(inlines, style, mark, label)
    }

    private fun addText(text: String, style: RunStyle, out: MutableList<Inline>, symbolFont: String?) {
        if (text.isEmpty()) return
        val mapped = if (symbolFont != null) SymbolFonts.map(symbolFont, text) else text
        var start = 0
        for (i in mapped.indices) {
            val c = mapped[i]
            if (c == '\t' || c == '\u000B') {
                if (i > start) out.add(TextInline(mapped.substring(start, i), style))
                out.add(if (c == '\t') TabInline(style) else BreakInline(BreakKind.Line, style))
                start = i + 1
            }
        }
        if (start < mapped.length) out.add(TextInline(mapped.substring(start), style))
    }

    /** a:lnSpc / a:spcBef / a:spcAft. Satır aralığında yüzde katsayı, diğerlerinde nokta. */
    private fun spacing(node: XmlNode?, size: Float, isLine: Boolean): LineSpacing? {
        node ?: return null
        node.child("a:spcPts")?.get("val")?.parseFloatOrNull()?.let { return LineSpacing(LineRule.Exact, it / 100f) }
        val pct = node.child("a:spcPct")?.get("val")?.parseFloatOrNull()?.div(100_000f) ?: return null
        return if (isLine) LineSpacing(LineRule.Auto, pct) else LineSpacing(LineRule.Exact, pct * size * 1.2f)
    }

    /**
     * Yazı biçimi zinciri (yüksekten düşüğe a:rPr / a:defRPr). Dönüş: biçim, punto (ölçeksiz) ve simge fontu adı
     * (Wingdings gibi; metin eşlenmeli).
     */
    fun runStyle(chain: List<XmlNode>, ctx: TextContext, fontScale: Float = 1f, ownCount: Int = chain.size): Triple<RunStyle, Float, String?> {
        fun attr(name: String): String? = chain.firstNotNullOfOrNull { it[name] }
        fun child(name: String): XmlNode? = chain.firstNotNullOfOrNull { it.child(name) }
        val own = chain.subList(0, ownCount.coerceIn(0, chain.size))
        val base = chain.subList(ownCount.coerceIn(0, chain.size), chain.size)
        val size = attr("sz")?.parseFloatOrNull()?.div(100f) ?: ctx.defaultSize
        val bold = attr("b")?.let { it == "1" || it == "true" } ?: ctx.defaultBold
        val italic = attr("i")?.let { it == "1" || it == "true" } ?: ctx.defaultItalic
        fun latinOf(list: List<XmlNode>) = list.firstNotNullOfOrNull { it.child("a:latin") }?.get("typeface")?.let { resolveFont(it, ctx.theme) }
        val fontRefFont = when (ctx.fontRef?.get("idx")) { "major" -> ctx.theme.majorFont; "minor" -> ctx.theme.minorFont; else -> null }
        val family = latinOf(own) ?: fontRefFont ?: latinOf(base) ?: ctx.theme.minorFont
        val symbol = family?.takeIf { SymbolFonts.isSymbolFont(it) }
        val link = chain.firstOrNull()?.child("a:hlinkClick")?.takeIf { !it["r:id"].isNullOrEmpty() }
        var color: Int? = null
        var transparent = false
        fun scan(list: List<XmlNode>): Boolean {
            for (n in list) {
                val fill = n.kids.firstOrNull { it.name == "a:solidFill" || it.name == "a:gradFill" || it.name == "a:noFill" || it.name == "a:pattFill" }
                    ?: continue
                when (fill.name) {
                    "a:noFill" -> transparent = true
                    "a:solidFill" -> color = DrawingColor.parse(fill, ctx.theme)
                    else -> color = DrawingStyle.fillOf(fill, ctx.theme, null, { null }, null)?.mainColor()
                }
                return true
            }
            return false
        }
        if (!scan(own)) {
            val refColor = ctx.labelColor ?: ctx.fontRef?.let { DrawingColor.parse(it, ctx.theme) }
            if (refColor != null) color = refColor
            else if (ctx.defaultColor == null) scan(base)
        }
        if (link != null) color = ctx.theme.color("hlink") ?: color
        val finalColor = when {
            transparent -> Argb.TRANSPARENT
            color != null -> color!!
            else -> ctx.defaultColor ?: Argb.BLACK
        }
        val u = attr("u")
        val underline = when {
            u == null || u == "none" -> if (link != null) Underline.Single else Underline.None
            u == "dbl" -> Underline.Double
            u.startsWith("heavy") -> Underline.Thick
            u.startsWith("dotted") || u.startsWith("dotDash") || u.startsWith("dotDotDash") -> Underline.Dotted
            u.startsWith("dash") -> Underline.Dashed
            u.startsWith("wavy") -> Underline.Wave
            else -> Underline.Single
        }
        val baseline = attr("baseline")?.parseFloatOrNull() ?: 0f
        val cap = attr("cap")
        val highlight = child("a:highlight")?.let { DrawingColor.parse(it, ctx.theme) }
        val shadow = chain.firstNotNullOfOrNull { it.child("a:effectLst") }?.child("a:outerShdw") != null
        val st = RunStyle(
            font = FontBook.current.resolve(family, bold, italic),
            size = (size * fontScale).coerceIn(1f, 4000f),
            color = finalColor,
            underline = underline,
            strike = attr("strike") == "sngStrike",
            doubleStrike = attr("strike") == "dblStrike",
            highlight = highlight,
            vertAlign = when { baseline > 0f -> VertAlign.Super; baseline < 0f -> VertAlign.Sub; else -> VertAlign.Baseline },
            caps = cap == "all",
            smallCaps = cap == "small",
            spacing = (attr("spc")?.parseFloatOrNull()?.div(100f) ?: 0f) * fontScale,
            link = link?.get("r:id"),
            shadow = shadow,
        )
        return Triple(st, size * fontScale, symbol)
    }

    /** Tema başvuruları ("+mn-lt", "+mj-ea") ve boş adlar. */
    fun resolveFont(typeface: String, theme: Theme): String? {
        if (typeface.isEmpty()) return null
        if (!typeface.startsWith("+")) return typeface
        val major = typeface.startsWith("+mj")
        return when {
            typeface.endsWith("-ea") -> (if (major) theme.majorEastAsia else theme.minorEastAsia)?.takeIf { it.isNotEmpty() } ?: if (major) theme.majorFont else theme.minorFont
            else -> if (major) theme.majorFont else theme.minorFont
        }
    }

    private fun bullet(
        chain: List<XmlNode>, mark: RunStyle, size: Float, ctx: TextContext, level: Int,
        counters: IntArray, types: Array<String?>, indent: Float,
    ): ListLabel? {
        val decision = chain.firstNotNullOfOrNull { n -> n.kids.firstOrNull { it.name in BULLET_KINDS } } ?: return null
        if (decision.name == "a:buNone") return null
        fun child(name: String): XmlNode? = chain.firstNotNullOfOrNull { it.child(name) }
        val fontNode = chain.firstNotNullOfOrNull { n -> n.kids.firstOrNull { it.name == "a:buFont" || it.name == "a:buFontTx" } }
        val bulletFont = fontNode?.takeIf { it.name == "a:buFont" }?.get("typeface")?.let { resolveFont(it, ctx.theme) }
        val sizeNode = chain.firstNotNullOfOrNull { n -> n.kids.firstOrNull { it.name == "a:buSzPct" || it.name == "a:buSzPts" || it.name == "a:buSzTx" } }
        val bulletSize = when (sizeNode?.name) {
            "a:buSzPct" -> size * ((sizeNode["val"]?.parseFloatOrNull() ?: 100_000f) / 100_000f)
            "a:buSzPts" -> (sizeNode["val"]?.parseFloatOrNull() ?: (size * 100f)) / 100f
            else -> size
        }
        val colorNode = chain.firstNotNullOfOrNull { n -> n.kids.firstOrNull { it.name == "a:buClr" || it.name == "a:buClrTx" } }
        val color = colorNode?.takeIf { it.name == "a:buClr" }?.let { DrawingColor.parse(it, ctx.theme) } ?: mark.color
        val face = if (bulletFont != null) FontBook.current.resolve(bulletFont) else mark.font
        val style = mark.copy(font = face, size = bulletSize.coerceIn(1f, 4000f), color = color, underline = Underline.None, strike = false, link = null)
        val suffix = if (indent < 0f) LabelSuffix.Tab else LabelSuffix.Space
        return when (decision.name) {
            "a:buChar" -> {
                types[level] = null
                counters[level] = 0
                val raw = decision["char"].orEmpty()
                val ch = if (raw.isEmpty()) "•" else raw.substring(0, raw.offsetByCodePoints(0, 1))
                ListLabel(if (bulletFont != null && SymbolFonts.isSymbolFont(bulletFont)) SymbolFonts.map(bulletFont, ch) else ch, style, suffix)
            }
            "a:buAutoNum" -> {
                val type = decision["type"] ?: "arabicPeriod"
                val start = decision["startAt"]?.toIntOrNull() ?: 1
                counters[level] = if (types[level] == type) counters[level] + 1 else start
                types[level] = type
                ListLabel(autoNumber(counters[level], type), style.copy(font = mark.font), suffix)
            }
            "a:buBlip" -> {
                types[level] = null
                counters[level] = 0
                ListLabel("•", style, suffix, image = picture(decision, mark, bulletSize, ctx))
            }
            else -> null
        }
    }

    /** Resimli madde imi: madde boyutu yüksekliğinde, kendi oranında, yazının ortasına hizalı. */
    private fun picture(blip: XmlNode, mark: RunStyle, size: Float, ctx: TextContext): ObjectInline? {
        val ref = ctx.images(blip.child("a:blip")?.get("r:embed")) ?: return null
        val h = size.coerceIn(1f, 400f)
        val w = h * ref.aspect.coerceIn(0.1f, 10f)
        val center = (mark.font.ascent - mark.font.descent) * mark.size / 2
        return ObjectInline(w, h, Group(listOf(ImageOp(ref, Box(0f, 0f, w, h)))), mark, h / 2 - center)
    }

    private val BULLET_KINDS = setOf("a:buNone", "a:buChar", "a:buAutoNum", "a:buBlip")

    /** a:buAutoNum türleri: taban ("arabic", "romanUc", "alphaLc" ...) ve ek ("Period", "ParenR" ...). */
    fun autoNumber(n: Int, type: String): String {
        val suffixes = listOf("DbPeriod", "DbPlain", "ParenBoth", "ParenR", "Period", "Plain", "Minus")
        val suffix = suffixes.firstOrNull { type.endsWith(it) } ?: "Period"
        val base = type.removeSuffix(suffix)
        val num = when {
            base == "arabic" -> n.toString()
            base == "arabicDb" || base == "arabicDbl" -> NumberFormats.word(n, "decimalFullWidth")
            base == "romanUc" -> NumberFormats.roman(n)
            base == "romanLc" -> NumberFormats.roman(n).lowercase()
            base == "alphaUc" -> NumberFormats.word(n, "upperLetter")
            base == "alphaLc" -> NumberFormats.word(n, "lowerLetter")
            base == "circleNumWdBlack" -> if (n in 1..10) String(Character.toChars(0x2776 + n - 1)) else n.toString()
            base.startsWith("circleNum") -> NumberFormats.word(n, "decimalEnclosedCircle")
            base.startsWith("ea1") -> NumberFormats.word(n, "chineseCounting")
            base.startsWith("hebrew") -> NumberFormats.word(n, "hebrew1")
            base.startsWith("thaiAlpha") -> NumberFormats.word(n, "thaiLetters")
            base.startsWith("thaiNum") -> NumberFormats.word(n, "thaiNumbers")
            base.startsWith("hindiAlpha") -> NumberFormats.word(n, "hindiConsonants")
            base.startsWith("hindiNum") -> NumberFormats.word(n, "hindiNumbers")
            base.startsWith("arabic1") -> NumberFormats.word(n, "arabicAlpha")
            base.startsWith("arabic2") -> NumberFormats.word(n, "arabicAbjad")
            else -> n.toString()
        }
        return when (suffix) {
            "Period" -> "$num."
            "ParenR" -> "$num)"
            "ParenBoth" -> "($num)"
            "Minus" -> "$num-"
            "DbPeriod" -> "$num．"
            else -> num
        }
    }

    /**
     * Gövdeyi [w] x [h] kutusuna çizer. [bodyPr] yüksekten düşüğe a:bodyPr zinciri (şekil, düzen, ana slayt).
     * Taşan metin kırpılmaz (PowerPoint gibi).
     */
    fun render(txBody: XmlNode, w: Float, h: Float, levels: TextLevels, ctx: TextContext, bodyPr: List<XmlNode>): List<Op> {
        val paras = paragraphs(txBody, levels, ctx, bodyPr)
        if (paras.all { it.inlines.isEmpty() }) return emptyList()
        fun attr(name: String): String? = bodyPr.firstNotNullOfOrNull { it[name] }
        val lIns = attr("lIns")?.parseFloatOrNull()?.div(EMU) ?: 7.2f
        val tIns = attr("tIns")?.parseFloatOrNull()?.div(EMU) ?: 3.6f
        val rIns = attr("rIns")?.parseFloatOrNull()?.div(EMU) ?: 7.2f
        val bIns = attr("bIns")?.parseFloatOrNull()?.div(EMU) ?: 3.6f
        val vert = attr("vert")
        val rotation = when (vert) { "vert", "eaVert", "mongolianVert" -> 90; "vert270" -> 270; else -> 0 }
        val boxW = if (rotation != 0) h else w
        val boxH = if (rotation != 0) w else h
        val availW = max(1f, boxW - lIns - rIns)
        val availH = boxH - tIns - bIns
        val noWrap = attr("wrap") == "none"
        val columns = (attr("numCol")?.toIntOrNull() ?: 1).coerceIn(1, 16)
        val colGap = attr("spcCol")?.parseFloatOrNull()?.div(EMU) ?: 0f
        val ops = ArrayList<Op>()
        var dx = 0f
        val layoutWidth: Float
        if (noWrap) {
            val natural = paras.maxOf { ParagraphMeasure.width(it) + it.style.indentLeft + it.style.indentRight + 1f }
            layoutWidth = max(availW, natural)
            if (layoutWidth > availW) {
                val align = paras.firstOrNull()?.style?.align
                dx = when {
                    attr("anchorCtr") == "1" || align == Align.Center -> (availW - layoutWidth) / 2
                    align == Align.Right -> availW - layoutWidth
                    else -> 0f
                }
            }
        } else {
            layoutWidth = if (columns > 1) max(1f, (availW - colGap * (columns - 1)) / columns) else availW
        }
        val layout = BlockLayout.layout(paras, layoutWidth)
        val anchor = attr("anchor")
        if (columns > 1 && !noWrap && layout.height > availH && availH > 0f) {
            var rest = layout
            var col = 0
            while (col < columns) {
                val x = lIns + col * (layoutWidth + colGap)
                if (col == columns - 1) {
                    rest.draw(ops, x, tIns, PageContext.NONE)
                    break
                }
                val (part, remaining) = rest.splitAt(availH)
                if (part == null) {
                    rest.draw(ops, x, tIns, PageContext.NONE)
                    break
                }
                part.draw(ops, x, tIns, PageContext.NONE)
                rest = remaining
                col++
            }
        } else {
            val dy = when (anchor) {
                "ctr" -> (availH - layout.height) / 2
                "b" -> availH - layout.height
                else -> 0f
            }
            if (attr("anchorCtr") == "1" && !noWrap) {
                val used = paras.maxOf { min(layoutWidth, ParagraphMeasure.width(it) + it.style.indentLeft) }
                dx = (layoutWidth - used) / 2
            }
            layout.draw(ops, lIns + dx, tIns + dy, PageContext.NONE)
        }
        val t = when (rotation) {
            90 -> Affine.translate(w, 0f).concat(Affine.rotate(90f))
            270 -> Affine.translate(0f, h).concat(Affine.rotate(-90f))
            else -> null
        }
        return listOf(Group(ops, t))
    }
}
