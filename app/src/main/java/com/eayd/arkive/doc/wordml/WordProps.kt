package com.eayd.arkive.doc.wordml

import com.eayd.arkive.doc.drawingml.Patterns
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.BorderLine
import com.eayd.arkive.doc.flow.BorderStyle
import com.eayd.arkive.doc.flow.LineRule
import com.eayd.arkive.doc.flow.TabAlign
import com.eayd.arkive.doc.flow.TabStop
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.ooxml.DrawingColor
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull

/** Twip (1/20 nokta). */
internal fun twips(v: String?): Float? = v?.trim()?.let { s -> s.parseFloatOrNull()?.div(20f) ?: measure(s) }

/** "12pt", "1in", "2.5cm" gibi birimli değerler (yeni Word sürümleri). */
internal fun measure(s: String): Float? {
    val m = RX_WORDPROPS_1.find(s) ?: return null
    val v = m.groupValues[1].parseFloatOrNull() ?: return null
    return when (m.groupValues[2]) {
        "pt" -> v
        "in" -> v * 72f
        "cm" -> v * 72f / 2.54f
        "mm" -> v * 72f / 25.4f
        else -> v * 12f
    }
}

internal fun XmlNode.on(): Boolean = isOn("val")

/** Renk: "FF0000", "auto" (null döner, otomatik), tema rengi ve açma/koyulaştırma. */
internal fun wordColor(n: XmlNode?, theme: Theme, valKey: String = "val", themeKey: String = "themeColor", tintKey: String = "themeTint", shadeKey: String = "themeShade"): Int? {
    n ?: return null
    n[themeKey]?.let { t ->
        val base = theme.color(t) ?: return@let
        return DrawingColor.wordTint(base, n[tintKey]?.toIntOrNull(16), n[shadeKey]?.toIntOrNull(16))
    }
    val v = n[valKey] ?: return null
    if (v == "auto") return null
    return Argb.parseHex(v)
}

/** w:shd → arka plan rengi (desenli gölgelendirmede ön ve arka renk karıştırılır). */
internal fun shading(n: XmlNode?, theme: Theme): Int? {
    n ?: return null
    val pattern = n["val"]
    if (pattern == "nil") return null
    val fill = wordColor(n, theme, "fill", "themeFill", "themeFillTint", "themeFillShade")
    val color = wordColor(n, theme, "color", "themeColor", "themeTint", "themeShade")
    return when {
        pattern == "solid" -> color ?: Argb.BLACK
        pattern == null || pattern == "clear" -> fill
        else -> {
            val pct = Patterns.percent(pattern)
            if (pct != null) Argb.mix(fill ?: Argb.WHITE, color ?: Argb.BLACK, pct) else fill
        }
    }
}

/** w:top, w:bottom … kenarlığı. */
internal fun border(n: XmlNode?, theme: Theme): BorderLine? {
    n ?: return null
    val v = n["val"] ?: return null
    if (v == "nil" || v == "none") return null
    val width = (n["sz"]?.parseFloatOrNull() ?: 4f) / 8f
    val color = wordColor(n, theme, "color") ?: Argb.BLACK
    val style = when (v) {
        "double", "triple", "thinThickSmallGap", "thickThinSmallGap", "thinThickMediumGap", "thickThinMediumGap",
        "thinThickLargeGap", "thickThinLargeGap", "thinThickThinSmallGap", "doubleWave" -> BorderStyle.Double
        "dotted" -> BorderStyle.Dotted
        "dashed", "dashSmallGap" -> BorderStyle.Dashed
        "dotDash", "dotDotDash", "dashDotStroked" -> BorderStyle.DotDash
        "thick" -> BorderStyle.Thick
        "wave" -> BorderStyle.Wave
        "threeDEmboss", "threeDEngrave", "outset", "inset" -> BorderStyle.ThreeD
        else -> BorderStyle.Single
    }
    val w = if (style == BorderStyle.Double) width * 3f else width
    return BorderLine(w.coerceAtLeast(0.25f), color, style, n["space"]?.parseFloatOrNull() ?: 0f)
}

/** Yazı özellikleri katmanı; null alan "bu katman belirtmiyor" demektir. */
internal class RProps {
    var style: String? = null
    var ascii: String? = null
    var asciiTheme: String? = null
    var eastAsia: String? = null
    var eastAsiaTheme: String? = null
    var size: Float? = null
    var bold: Boolean? = null
    var italic: Boolean? = null
    var underline: Underline? = null
    var underlineColor: Int? = null
    var strike: Boolean? = null
    var dstrike: Boolean? = null
    var color: Int? = null
    var colorAuto: Boolean = false
    var highlight: Int? = null
    var shading: Int? = null
    var vertAlign: VertAlign? = null
    var caps: Boolean? = null
    var smallCaps: Boolean? = null
    var spacing: Float? = null
    var scale: Float? = null
    var position: Float? = null
    var hidden: Boolean? = null
    var shadow: Boolean? = null
    var outline: Boolean? = null

    fun apply(n: XmlNode?, theme: Theme): RProps {
        n ?: return this
        for (k in n.kids) when (k.name) {
            "w:rStyle" -> style = k["val"]
            "w:rFonts" -> {
                (k["ascii"] ?: k["hAnsi"])?.let { ascii = it; asciiTheme = null }
                (k["asciiTheme"] ?: k["hAnsiTheme"])?.let { asciiTheme = it }
                k["eastAsia"]?.let { eastAsia = it }
                k["eastAsiaTheme"]?.let { eastAsiaTheme = it }
            }
            "w:sz" -> k["val"]?.parseFloatOrNull()?.let { size = it / 2f }
            "w:b" -> bold = k.on()
            "w:i" -> italic = k.on()
            "w:u" -> {
                underline = when (k["val"]) {
                    "none", "0", null -> Underline.None
                    "double", "wavyDouble" -> Underline.Double
                    "thick" -> Underline.Thick
                    "dotted", "dottedHeavy" -> Underline.Dotted
                    "dash", "dashedHeavy", "dashLong", "dashLongHeavy", "dotDash", "dashDotHeavy", "dotDotDash", "dashDotDotHeavy" -> Underline.Dashed
                    "wave", "wavyHeavy" -> Underline.Wave
                    "words" -> Underline.Words
                    else -> Underline.Single
                }
                wordColor(k, theme)?.let { underlineColor = it }
            }
            "w:strike" -> strike = k.on()
            "w:dstrike" -> dstrike = k.on()
            "w:color" -> {
                val c = wordColor(k, theme)
                if (c == null && k["val"] == "auto" && k["themeColor"] == null) { colorAuto = true; color = null } else if (c != null) { color = c; colorAuto = false }
            }
            "w:highlight" -> highlight = HIGHLIGHTS[k["val"]]
            "w:shd" -> shading = shading(k, theme)
            "w:vertAlign" -> vertAlign = when (k["val"]) { "superscript" -> VertAlign.Super; "subscript" -> VertAlign.Sub; else -> VertAlign.Baseline }
            "w:caps" -> caps = k.on()
            "w:smallCaps" -> smallCaps = k.on()
            "w:spacing" -> spacing = twips(k["val"])
            "w:w" -> k["val"]?.removeSuffix("%")?.parseFloatOrNull()?.let { scale = it / 100f }
            "w:position" -> k["val"]?.parseFloatOrNull()?.let { position = it / 2f }
            "w:vanish", "w:specVanish" -> hidden = k.on()
            "w:webHidden" -> Unit
            "w:shadow", "w:emboss", "w:imprint" -> shadow = k.on()
            "w:outline" -> outline = k.on()
        }
        return this
    }

    fun mergeFrom(o: RProps): RProps {
        o.style?.let { style = it }
        if (o.ascii != null || o.asciiTheme != null) { ascii = o.ascii; asciiTheme = o.asciiTheme }
        o.eastAsia?.let { eastAsia = it }
        o.eastAsiaTheme?.let { eastAsiaTheme = it }
        o.size?.let { size = it }
        o.bold?.let { bold = it }
        o.italic?.let { italic = it }
        o.underline?.let { underline = it }
        o.underlineColor?.let { underlineColor = it }
        o.strike?.let { strike = it }
        o.dstrike?.let { dstrike = it }
        if (o.color != null || o.colorAuto) { color = o.color; colorAuto = o.colorAuto }
        o.highlight?.let { highlight = it }
        o.shading?.let { shading = it }
        o.vertAlign?.let { vertAlign = it }
        o.caps?.let { caps = it }
        o.smallCaps?.let { smallCaps = it }
        o.spacing?.let { spacing = it }
        o.scale?.let { scale = it }
        o.position?.let { position = it }
        o.hidden?.let { hidden = it }
        o.shadow?.let { shadow = it }
        o.outline?.let { outline = it }
        return this
    }

    fun copy(): RProps = RProps().mergeFrom(this)

    companion object {
        val HIGHLIGHTS: Map<String, Int> = mapOf(
            "yellow" to 0xFFFFFF00.toInt(), "green" to 0xFF00FF00.toInt(), "cyan" to 0xFF00FFFF.toInt(),
            "magenta" to 0xFFFF00FF.toInt(), "blue" to 0xFF0000FF.toInt(), "red" to 0xFFFF0000.toInt(),
            "darkBlue" to 0xFF000080.toInt(), "darkCyan" to 0xFF008080.toInt(), "darkGreen" to 0xFF008000.toInt(),
            "darkMagenta" to 0xFF800080.toInt(), "darkRed" to 0xFF800000.toInt(), "darkYellow" to 0xFF808000.toInt(),
            "darkGray" to 0xFF808080.toInt(), "lightGray" to 0xFFC0C0C0.toInt(), "black" to Argb.BLACK, "white" to Argb.WHITE,
        )
    }
}

/** Sekme işlemi: ekle ya da konumdaki durağı temizle. */
internal class TabOp(val stop: TabStop)

/** Paragraf özellikleri katmanı. */
internal class PProps {
    var style: String? = null
    var align: Align? = null
    var left: Float? = null
    var right: Float? = null
    var firstLine: Float? = null
    var before: Float? = null
    var after: Float? = null
    var beforeAuto: Boolean? = null
    var afterAuto: Boolean? = null
    var line: Float? = null
    var lineRule: LineRule? = null
    var keepNext: Boolean? = null
    var keepLines: Boolean? = null
    var pageBreakBefore: Boolean? = null
    var widowControl: Boolean? = null
    val tabs = ArrayList<TabOp>()
    var borderTop: BorderLine? = null
    var borderBottom: BorderLine? = null
    var borderLeft: BorderLine? = null
    var borderRight: BorderLine? = null
    var borderBetween: BorderLine? = null
    var bordersSet = false
    var shading: Int? = null
    var shadingSet = false
    var contextual: Boolean? = null
    var outline: Int? = null
    var numId: String? = null
    var ilvl: Int? = null
    var bidi: Boolean? = null

    fun apply(n: XmlNode?, theme: Theme): PProps {
        n ?: return this
        for (k in n.kids) when (k.name) {
            "w:pStyle" -> style = k["val"]
            "w:jc" -> align = when (k["val"]) {
                "center" -> Align.Center
                "right", "end" -> Align.Right
                "both", "lowKashida", "mediumKashida", "highKashida", "thaiDistribute" -> Align.Justify
                "distribute" -> Align.Distribute
                else -> Align.Left
            }
            "w:ind" -> {
                (twips(k["left"]) ?: twips(k["start"]))?.let { left = it }
                (twips(k["right"]) ?: twips(k["end"]))?.let { right = it }
                twips(k["hanging"])?.let { firstLine = -it }
                if (k["hanging"] == null) twips(k["firstLine"])?.let { firstLine = it }
            }
            "w:spacing" -> {
                twips(k["before"])?.let { before = it }
                twips(k["after"])?.let { after = it }
                k["beforeAutospacing"]?.let { beforeAuto = it == "1" || it == "true" || it == "on" }
                k["afterAutospacing"]?.let { afterAuto = it == "1" || it == "true" || it == "on" }
                k["line"]?.parseFloatOrNull()?.let { line = it }
                k["lineRule"]?.let { lineRule = when (it) { "exact" -> LineRule.Exact; "atLeast" -> LineRule.AtLeast; else -> LineRule.Auto } }
                if (k["line"] != null && k["lineRule"] == null) lineRule = LineRule.Auto
            }
            "w:keepNext" -> keepNext = k.on()
            "w:keepLines" -> keepLines = k.on()
            "w:pageBreakBefore" -> pageBreakBefore = k.on()
            "w:widowControl" -> widowControl = k.on()
            "w:tabs" -> for (t in k.children("w:tab")) {
                val pos = twips(t["pos"]) ?: continue
                val a = when (t["val"]) {
                    "center" -> TabAlign.Center
                    "right", "end" -> TabAlign.Right
                    "decimal" -> TabAlign.Decimal
                    "bar" -> TabAlign.Bar
                    "clear" -> TabAlign.Clear
                    else -> TabAlign.Left
                }
                val leader = when (t["leader"]) {
                    "dot" -> '.'
                    "hyphen" -> '-'
                    "underscore", "heavy" -> '_'
                    "middleDot" -> '·'
                    else -> null
                }
                tabs.add(TabOp(TabStop(pos, a, leader)))
            }
            "w:pBdr" -> {
                bordersSet = true
                borderTop = border(k.child("w:top"), theme)
                borderBottom = border(k.child("w:bottom"), theme)
                borderLeft = border(k.child("w:left") ?: k.child("w:start"), theme)
                borderRight = border(k.child("w:right") ?: k.child("w:end"), theme)
                borderBetween = border(k.child("w:between"), theme)
            }
            "w:shd" -> { shading = shading(k, theme); shadingSet = true }
            "w:contextualSpacing" -> contextual = k.on()
            "w:outlineLvl" -> outline = k["val"]?.toIntOrNull()
            "w:numPr" -> {
                k.child("w:numId")?.get("val")?.let { numId = it }
                k.child("w:ilvl")?.get("val")?.toIntOrNull()?.let { ilvl = it }
            }
            "w:bidi" -> bidi = k.on()
        }
        return this
    }

    fun mergeFrom(o: PProps): PProps {
        o.style?.let { style = it }
        o.align?.let { align = it }
        o.left?.let { left = it }
        o.right?.let { right = it }
        o.firstLine?.let { firstLine = it }
        o.before?.let { before = it }
        o.after?.let { after = it }
        o.beforeAuto?.let { beforeAuto = it }
        o.afterAuto?.let { afterAuto = it }
        o.line?.let { line = it }
        o.lineRule?.let { lineRule = it }
        o.keepNext?.let { keepNext = it }
        o.keepLines?.let { keepLines = it }
        o.pageBreakBefore?.let { pageBreakBefore = it }
        o.widowControl?.let { widowControl = it }
        tabs.addAll(o.tabs)
        if (o.bordersSet) {
            bordersSet = true
            borderTop = o.borderTop; borderBottom = o.borderBottom; borderLeft = o.borderLeft
            borderRight = o.borderRight; borderBetween = o.borderBetween
        }
        if (o.shadingSet) { shading = o.shading; shadingSet = true }
        o.contextual?.let { contextual = it }
        o.outline?.let { outline = it }
        o.numId?.let { numId = it }
        o.ilvl?.let { ilvl = it }
        o.bidi?.let { bidi = it }
        return this
    }

    /** Sekme işlemlerinden son durak listesi: temizlenenler çıkarılır, konuma göre sıralanır. */
    fun tabStops(): List<TabStop> {
        val out = ArrayList<TabStop>()
        for (op in tabs) {
            out.removeAll { kotlin.math.abs(it.pos - op.stop.pos) < 0.5f }
            if (op.stop.align != TabAlign.Clear) out.add(op.stop)
        }
        return out.sortedBy { it.pos }
    }
}

private val RX_WORDPROPS_1 = Regex("^(-?[0-9.]+)(pt|in|cm|mm|pc|pi)$")
