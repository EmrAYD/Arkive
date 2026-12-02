package com.eayd.arkive.doc.wordbin

import com.eayd.arkive.doc.flow.BorderLine
import com.eayd.arkive.doc.flow.BorderStyle
import com.eayd.arkive.doc.flow.TabAlign
import com.eayd.arkive.doc.flow.TabStop
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.wordbin.DocFile.Companion.forEachSprm

/** Word'ün 16 renkli eski paleti (ico). */
internal val ICO = intArrayOf(
    0, Argb.BLACK, Argb.rgb(0, 0, 255), Argb.rgb(0, 255, 255), Argb.rgb(0, 255, 0), Argb.rgb(255, 0, 255),
    Argb.rgb(255, 0, 0), Argb.rgb(255, 255, 0), Argb.WHITE, Argb.rgb(0, 0, 128), Argb.rgb(0, 128, 128),
    Argb.rgb(0, 128, 0), Argb.rgb(128, 0, 128), Argb.rgb(128, 0, 0), Argb.rgb(128, 128, 0), Argb.rgb(128, 128, 128),
    Argb.rgb(192, 192, 192),
)

/** COLORREF (r, g, b, bayrak); bayrak 0xFF ise otomatik → null. */
internal fun colorRef(b: ByteArray, o: Int): Int? {
    if (u8(b, o + 3) == 0xFF) return null
    return Argb.rgb(u8(b, o), u8(b, o + 1), u8(b, o + 2))
}

/** Karakter özellikleri. */
internal class Chp {
    var bold = false
    var italic = false
    var strike = false
    var dstrike = false
    var outline = false
    var shadow = false
    var emboss = false
    var imprint = false
    var smallCaps = false
    var caps = false
    var vanish = false
    var deleted = false
    var underline = 0
    var color: Int? = null
    var highlight: Int? = null
    var shading: Int? = null
    var hps = 20
    var iss = 0
    var position = 0
    var spacing = 0
    var scale = 100
    var fSpec = false
    var fData = false
    var fOle2 = false
    var picLoc = -1
    var ftc = -1
    var symbolFtc = -1
    var symbolChar = -1
    var istd = 10

    fun copy(): Chp = Chp().also {
        it.bold = bold; it.italic = italic; it.strike = strike; it.dstrike = dstrike; it.outline = outline
        it.shadow = shadow; it.emboss = emboss; it.imprint = imprint; it.smallCaps = smallCaps; it.caps = caps
        it.vanish = vanish; it.deleted = deleted; it.underline = underline; it.color = color; it.highlight = highlight
        it.shading = shading; it.hps = hps; it.iss = iss; it.position = position; it.spacing = spacing
        it.scale = scale; it.fSpec = fSpec; it.fData = fData; it.fOle2 = fOle2; it.picLoc = picLoc; it.ftc = ftc
        it.symbolFtc = symbolFtc; it.symbolChar = symbolChar; it.istd = istd
    }

    /** Biçimi aynı mı (metin parçalarını birleştirmek için). */
    fun sameLook(o: Chp): Boolean = bold == o.bold && italic == o.italic && strike == o.strike && dstrike == o.dstrike &&
        outline == o.outline && shadow == o.shadow && emboss == o.emboss && imprint == o.imprint && smallCaps == o.smallCaps &&
        caps == o.caps && underline == o.underline && color == o.color && highlight == o.highlight && shading == o.shading &&
        hps == o.hps && iss == o.iss && position == o.position && spacing == o.spacing && scale == o.scale && ftc == o.ftc

    fun underlineStyle(): Underline = when (underline) {
        0 -> Underline.None
        2 -> Underline.Words
        3 -> Underline.Double
        4, 20 -> Underline.Dotted
        6 -> Underline.Thick
        7, 9, 10, 23, 25, 26, 39, 55 -> Underline.Dashed
        11, 27, 43 -> Underline.Wave
        else -> Underline.Single
    }

    fun vertAlign(): VertAlign = when (iss) { 1 -> VertAlign.Super; 2 -> VertAlign.Sub; else -> VertAlign.Baseline }

    companion object {
        private fun toggle(current: Boolean, op: Int): Boolean = when (op) {
            0 -> false
            1 -> true
            0x81 -> !current
            else -> current
        }

        fun apply(c: Chp, g: ByteArray, data: ByteArray?) {
            forEachSprm(g) { sprm, o, _ ->
                val op = u8(g, o)
                when (sprm) {
                    0x0835 -> c.bold = toggle(c.bold, op)
                    0x0836 -> c.italic = toggle(c.italic, op)
                    0x0837 -> c.strike = toggle(c.strike, op)
                    0x0838 -> c.outline = toggle(c.outline, op)
                    0x0839 -> c.shadow = toggle(c.shadow, op)
                    0x083A -> c.smallCaps = toggle(c.smallCaps, op)
                    0x083B -> c.caps = toggle(c.caps, op)
                    0x083C -> c.vanish = toggle(c.vanish, op)
                    0x2A53 -> c.dstrike = toggle(c.dstrike, op)
                    0x0858 -> c.emboss = toggle(c.emboss, op)
                    0x0854 -> c.imprint = toggle(c.imprint, op)
                    0x0800 -> c.deleted = op != 0
                    0x2A3E -> c.underline = op
                    0x2A42 -> c.color = if (op in 1..16) ICO[op] else null
                    0x6870 -> c.color = colorRef(g, o)
                    0x4A43 -> c.hps = u16(g, o).coerceIn(2, 3276)
                    0x2A48 -> c.iss = op
                    0x4845 -> c.position = i16(g, o)
                    0x8840 -> c.spacing = i16(g, o)
                    0x4852 -> c.scale = u16(g, o).coerceIn(1, 600)
                    0x2A0C -> c.highlight = if (op in 1..16) ICO[op] else null
                    0x4866 -> c.shading = Shading.of80(u16(g, o))
                    0xCA71 -> if (op >= 10) c.shading = Shading.of(g, o + 1)
                    0x0855 -> c.fSpec = op != 0
                    0x0806 -> c.fData = op != 0
                    0x080A -> c.fOle2 = op != 0
                    0x6A03 -> c.picLoc = i32(g, o)
                    0x4A4F -> c.ftc = u16(g, o)
                    0x4A30 -> c.istd = u16(g, o)
                    0x6A09 -> { c.symbolFtc = u16(g, o); c.symbolChar = u16(g, o + 2) }
                }
            }
        }
    }
}

/** Gölgelendirme (Shd80 ve Shd): ön ve arka renk ile desen yüzdesi. */
internal object Shading {
    private val PCT = mapOf(
        2 to 5, 3 to 10, 4 to 20, 5 to 25, 6 to 30, 7 to 40, 8 to 50, 9 to 60, 10 to 70, 11 to 75, 12 to 80, 13 to 90,
        35 to 3, 36 to 8, 37 to 13, 38 to 15, 39 to 18, 40 to 23, 41 to 28, 42 to 33, 43 to 35, 44 to 38, 45 to 43,
        46 to 45, 47 to 48, 48 to 53, 49 to 55, 50 to 58, 51 to 63, 52 to 65, 53 to 68, 54 to 73, 55 to 78, 56 to 83,
        57 to 85, 58 to 88, 59 to 93, 60 to 95, 61 to 98, 62 to 97,
    )

    fun mix(fore: Int?, back: Int?, ipat: Int): Int? {
        if (ipat == 0) return back
        val f = fore ?: Argb.BLACK
        if (ipat == 1) return f
        val b = back ?: Argb.WHITE
        val pct = PCT[ipat] ?: 50
        return Argb.mix(b, f, pct / 100f)
    }

    fun of80(v: Int): Int? {
        if (v == 0xFFFF) return null
        val fore = (v and 0x1F).let { if (it in 1..16) ICO[it] else null }
        val back = ((v shr 5) and 0x1F).let { if (it in 1..16) ICO[it] else null }
        return mix(fore, back, v shr 10)
    }

    fun of(g: ByteArray, o: Int): Int? {
        val fore = colorRef(g, o)
        val back = colorRef(g, o + 4)
        val ipat = u16(g, o + 8)
        if (ipat == 0xFFFF) return null
        return mix(fore, back, ipat)
    }
}

/** Kenarlık (Brc80 ve Brc); yoksa null. */
internal object Brc {
    fun style(type: Int): BorderStyle? = when (type) {
        0, 0xFF -> null
        3, 10, in 11..19, 21 -> BorderStyle.Double
        6 -> BorderStyle.Dotted
        7, 22 -> BorderStyle.Dashed
        8, 9, 23 -> BorderStyle.DotDash
        20 -> BorderStyle.Wave
        24, 25, 26, 27 -> BorderStyle.ThreeD
        2 -> BorderStyle.Thick
        else -> BorderStyle.Single
    }

    private fun width(dpt: Int, type: Int): Float {
        var w = dpt / 8f
        if (type == 5) w = 0.25f
        if (type == 2) w *= 2
        if (type == 3) w = maxOf(w * 3, 0.75f)
        return w.coerceIn(0.25f, 12f)
    }

    fun of80(b: ByteArray, o: Int): BorderLine? {
        val v = i32(b, o)
        if (v == -1 || v == 0) return null
        val dpt = u8(b, o)
        val type = u8(b, o + 1)
        val st = style(type) ?: return null
        val ico = u8(b, o + 2)
        val space = (u8(b, o + 3) and 0x1F).toFloat()
        val color = if (ico in 1..16) ICO[ico] else Argb.BLACK
        return BorderLine(width(dpt, type), color, st, space)
    }

    fun of(b: ByteArray, o: Int): BorderLine? {
        if (i32(b, o) == -1 && i32(b, o + 4) == -1) return null
        val dpt = u8(b, o + 4)
        val type = u8(b, o + 5)
        val st = style(type) ?: return null
        val space = (u8(b, o + 6) and 0x1F).toFloat()
        return BorderLine(width(dpt, type), colorRef(b, o) ?: Argb.BLACK, st, space)
    }

    /** 0 → belirtilmemiş, -1 → açıkça yok. */
    fun isUnset80(b: ByteArray, o: Int): Boolean = i32(b, o) == 0
}

/** Paragraf ve tablo satırı özellikleri. */
internal class Pap {
    var istd = 0
    var jc = 0
    var left = 0
    var right = 0
    var firstLine = 0
    var before = 0
    var after = 0
    var beforeAuto = false
    var afterAuto = false
    var lineValue = 240
    var lineMult = true
    var keep = false
    var keepNext = false
    var pageBreakBefore = false
    var widowControl = true
    var contextual = false
    var outline = 9
    var bidi = false
    var ilvl = 0
    var ilfo = 0
    var tabs = java.util.TreeMap<Int, TabStop>()
    var borderTop: BorderLine? = null
    var borderLeft: BorderLine? = null
    var borderBottom: BorderLine? = null
    var borderRight: BorderLine? = null
    var borderBetween: BorderLine? = null
    var shading: Int? = null
    var inTable = false
    var ttp = false
    var itap = 0
    var innerCell = false
    var innerTtp = false
    var tap: Tap? = null
    var framed = false
    var pc = 0x20
    var dxaAbs = 0
    var dyaAbs = 0
    var dxaWidth = 0
    var heightAbs = 0
    var wr = 0
    var dxaFromText = 0
    var dyaFromText = 0

    fun copy(): Pap = Pap().also {
        it.istd = istd; it.jc = jc; it.left = left; it.right = right; it.firstLine = firstLine; it.before = before
        it.after = after; it.beforeAuto = beforeAuto; it.afterAuto = afterAuto; it.lineValue = lineValue
        it.lineMult = lineMult; it.keep = keep; it.keepNext = keepNext; it.pageBreakBefore = pageBreakBefore
        it.widowControl = widowControl; it.contextual = contextual; it.outline = outline; it.bidi = bidi
        it.ilvl = ilvl; it.ilfo = ilfo; it.tabs = java.util.TreeMap(tabs); it.borderTop = borderTop
        it.borderLeft = borderLeft; it.borderBottom = borderBottom; it.borderRight = borderRight
        it.borderBetween = borderBetween; it.shading = shading; it.inTable = inTable; it.ttp = ttp; it.itap = itap
        it.innerCell = innerCell; it.innerTtp = innerTtp; it.framed = framed; it.pc = pc; it.dxaAbs = dxaAbs
        it.dyaAbs = dyaAbs; it.dxaWidth = dxaWidth; it.heightAbs = heightAbs; it.wr = wr; it.dxaFromText = dxaFromText
        it.dyaFromText = dyaFromText
    }

    companion object {
        fun apply(p: Pap, g: ByteArray, data: ByteArray?, depth: Int = 0) {
            forEachSprm(g) { sprm, o, len ->
                val op = u8(g, o)
                when (sprm) {
                    0x4600 -> p.istd = u16(g, o)
                    0x2403, 0x2461 -> p.jc = op
                    0x2405 -> p.keep = op != 0
                    0x2406 -> p.keepNext = op != 0
                    0x2407 -> p.pageBreakBefore = op != 0
                    0x2431 -> p.widowControl = op != 0
                    0x246D -> p.contextual = op != 0
                    0x2640 -> p.outline = op
                    0x2441 -> p.bidi = op != 0
                    0x260A -> p.ilvl = op.coerceIn(0, 8)
                    0x460B -> p.ilfo = u16(g, o)
                    0x840F, 0x845E -> p.left = i16(g, o)
                    0x840E, 0x845D -> p.right = i16(g, o)
                    0x8411, 0x8460 -> p.firstLine = i16(g, o)
                    0xA413 -> p.before = u16(g, o)
                    0xA414 -> p.after = u16(g, o)
                    0x245B -> p.beforeAuto = op != 0
                    0x245C -> p.afterAuto = op != 0
                    0x6412 -> { p.lineValue = i16(g, o); p.lineMult = u16(g, o + 2) == 1 }
                    0xC60D -> changeTabs(p, g, o + 1, o + len, withClose = false)
                    0xC615 -> changeTabs(p, g, o + 1, o + len, withClose = true)
                    0x6424 -> p.borderTop = Brc.of80(g, o)
                    0x6425 -> p.borderLeft = Brc.of80(g, o)
                    0x6426 -> p.borderBottom = Brc.of80(g, o)
                    0x6427 -> p.borderRight = Brc.of80(g, o)
                    0x6428 -> p.borderBetween = Brc.of80(g, o)
                    0xC64E -> p.borderTop = Brc.of(g, o + 1)
                    0xC64F -> p.borderLeft = Brc.of(g, o + 1)
                    0xC650 -> p.borderBottom = Brc.of(g, o + 1)
                    0xC651 -> p.borderRight = Brc.of(g, o + 1)
                    0xC652 -> p.borderBetween = Brc.of(g, o + 1)
                    0x442D -> p.shading = Shading.of80(u16(g, o))
                    0xC64D -> if (op >= 10) p.shading = Shading.of(g, o + 1)
                    0x2416 -> p.inTable = op != 0
                    0x2417 -> p.ttp = op != 0
                    0x6649 -> p.itap = i32(g, o)
                    0x244B -> p.innerCell = op != 0
                    0x244C -> p.innerTtp = op != 0
                    0x261B -> { p.pc = op; p.framed = true }
                    0x8418 -> { p.dxaAbs = i16(g, o); p.framed = true }
                    0x8419 -> { p.dyaAbs = i16(g, o); p.framed = true }
                    0x841A -> { p.dxaWidth = i16(g, o); if (p.dxaWidth != 0) p.framed = true }
                    0x442B -> p.heightAbs = u16(g, o)
                    0x2423 -> p.wr = op
                    0x842F -> p.dxaFromText = i16(g, o)
                    0x842E -> p.dyaFromText = i16(g, o)
                    0x6646 -> if (data != null && depth < 2) {
                        val loc = i32(g, o)
                        if (loc >= 0 && loc + 2 <= data.size) {
                            val cb = u16(data, loc)
                            if (loc + 2 + cb <= data.size) apply(p, data.copyOfRange(loc + 2, loc + 2 + cb), data, depth + 1)
                        }
                    }
                    else -> if (((sprm shr 10) and 0x7) == 5) (p.tap ?: Tap().also { p.tap = it }).apply(sprm, g, o, len)
                }
            }
        }

        private fun changeTabs(p: Pap, g: ByteArray, start: Int, end: Int, withClose: Boolean) {
            var pos = start
            if (pos >= end) return
            val deleted = u8(g, pos++)
            val deletes = IntArray(deleted) { if (pos + 2 * it + 2 <= end) i16(g, pos + 2 * it) else Int.MIN_VALUE }
            pos += 2 * deleted
            val close = IntArray(if (withClose) deleted else 0) { if (pos + 2 * it + 2 <= end) i16(g, pos + 2 * it) else 0 }
            if (withClose) pos += 2 * deleted
            for ((k, d) in deletes.withIndex()) {
                val tolerance = close.getOrNull(k)?.coerceAtLeast(0) ?: 0
                p.tabs.keys.filter { it in (d - tolerance)..(d + tolerance) }.forEach { p.tabs.remove(it) }
            }
            if (pos >= end) return
            val added = u8(g, pos++)
            if (pos + 3 * added > end) return
            for (k in 0 until added) {
                val at = i16(g, pos + 2 * k)
                val tbd = u8(g, pos + 2 * added + k)
                val align = when (tbd and 0x07) {
                    1 -> TabAlign.Center
                    2 -> TabAlign.Right
                    3 -> TabAlign.Decimal
                    4 -> TabAlign.Bar
                    else -> TabAlign.Left
                }
                val leader = when ((tbd shr 3) and 0x07) {
                    1 -> '.'
                    2 -> '-'
                    3, 4 -> '_'
                    5 -> '·'
                    else -> null
                }
                p.tabs[at] = TabStop(at / 20f, align, leader)
            }
        }
    }
}

/** Tablo satırı özellikleri (TTP paragrafının sprm'lerinden). */
internal class Tap {
    var centers: IntArray = IntArray(0)
    var tcFlags: IntArray = IntArray(0)
    var tcBorders: Array<Array<BorderLine?>> = emptyArray()
    var tcUnset: Array<BooleanArray> = emptyArray()
    var shades: Array<Int?> = emptyArray()
    var jc = 0
    var gapHalf = 108
    var rowHeight = 0
    var cantSplit = false
    var header = false
    /** top, left, bottom, right, insideH, insideV */
    val tableBorders = arrayOfNulls<BorderLine>(6)
    var padTop: Float? = null
    var padBottom: Float? = null
    var padLeft: Float? = null
    var padRight: Float? = null
    var vAlign: IntArray = IntArray(0)
    var vMerge: IntArray = IntArray(0)

    private fun ensure(n: Int) {
        if (shades.size < n) shades = Array(n) { shades.getOrNull(it) }
        if (vAlign.size < n) vAlign = IntArray(n) { vAlign.getOrElse(it) { 0 } }
        if (vMerge.size < n) vMerge = IntArray(n) { vMerge.getOrElse(it) { 0 } }
        if (tcBorders.size < n) tcBorders = Array(n) { tcBorders.getOrNull(it) ?: arrayOfNulls(4) }
        if (tcUnset.size < n) tcUnset = Array(n) { tcUnset.getOrNull(it) ?: BooleanArray(4) { true } }
        if (tcFlags.size < n) tcFlags = IntArray(n) { tcFlags.getOrElse(it) { 0 } }
    }

    fun apply(sprm: Int, g: ByteArray, o: Int, len: Int) {
        when (sprm) {
            0xD608 -> defTable(g, o, len)
            0x5400, 0x548A -> jc = u16(g, o)
            0x9602 -> gapHalf = i16(g, o)
            0x9407 -> rowHeight = i16(g, o)
            0x3403, 0x3644 -> cantSplit = u8(g, o) != 0
            0x3404 -> header = u8(g, o) != 0
            0xD605 -> for (k in 0 until 6) if (o + 1 + 4 * k + 4 <= o + len) tableBorders[k] = Brc.of80(g, o + 1 + 4 * k)
            0xD613 -> for (k in 0 until 6) if (o + 1 + 8 * k + 8 <= o + len) tableBorders[k] = Brc.of(g, o + 1 + 8 * k)
            0xD609 -> {
                val count = u8(g, o) / 2
                ensure(count)
                for (k in 0 until count) shades[k] = Shading.of80(u16(g, o + 1 + 2 * k))
            }
            0xD612, 0xD616, 0xD60C -> {
                val count = u8(g, o) / 10
                val base = when (sprm) { 0xD612 -> 0; 0xD616 -> 22; else -> 44 }
                ensure(base + count)
                for (k in 0 until count) shades[base + k] = Shading.of(g, o + 1 + 10 * k)
            }
            0xD620 -> setBrc(g, o + 1, wide = false)
            0xD62F -> setBrc(g, o + 1, wide = true)
            0xD632, 0xD634 -> padding(g, o + 1)
            0xD62C -> {
                val first = u8(g, o + 1)
                val lim = u8(g, o + 2)
                ensure(lim)
                for (c in first until minOf(lim, vAlign.size)) vAlign[c] = u8(g, o + 3)
            }
            0xD62B -> {
                val c = u8(g, o + 1)
                ensure(c + 1)
                vMerge[c] = u8(g, o + 2)
            }
        }
    }

    private fun defTable(g: ByteArray, o: Int, len: Int) {
        if (len < 4) return
        val itc = u8(g, o + 2)
        if (itc <= 0 || itc > 63) return
        val at = o + 3
        if (at + (itc + 1) * 2 > g.size) return
        centers = IntArray(itc + 1) { i16(g, at + 2 * it) }
        ensure(itc)
        val tcAt = at + (itc + 1) * 2
        val end = o + len
        for (k in 0 until itc) {
            val t = tcAt + k * 20
            if (t + 20 > end) break
            tcFlags[k] = u16(g, t)
            for (side in 0 until 4) {
                val bo = t + 4 + side * 4
                tcUnset[k][side] = Brc.isUnset80(g, bo)
                tcBorders[k][side] = Brc.of80(g, bo)
            }
            vAlign[k] = (tcFlags[k] shr 7) and 3
        }
    }

    private fun setBrc(g: ByteArray, o: Int, wide: Boolean) {
        val first = u8(g, o)
        val lim = u8(g, o + 1)
        val which = u8(g, o + 2)
        val line = if (wide) Brc.of(g, o + 3) else Brc.of80(g, o + 3)
        ensure(lim)
        for (c in first until minOf(lim, tcBorders.size)) {
            val sides = intArrayOf(1, 2, 4, 8)
            for (s in 0 until 4) if (which and sides[s] != 0) {
                tcBorders[c][s] = line
                tcUnset[c][s] = false
            }
        }
    }

    private fun padding(g: ByteArray, o: Int) {
        val which = u8(g, o + 2)
        val fts = u8(g, o + 3)
        val w = u16(g, o + 4)
        if (fts != 3 && fts != 0) return
        val v = w / 20f
        if (which and 1 != 0) padTop = v
        if (which and 2 != 0) padLeft = v
        if (which and 4 != 0) padBottom = v
        if (which and 8 != 0) padRight = v
    }
}

/** Bölüm özellikleri. */
internal class Sep {
    var bkc = 2
    var titlePage = false
    var width = 12240
    var height = 15840
    var left = 1800
    var right = 1800
    var top = 1440
    var bottom = 1440
    var header = 720
    var footer = 720
    var gutter = 0
    var cols = 1
    var colSpace = 720
    var colLine = false
    var landscape = false
    var pgnStart: Int? = null
    var pgnRestart = false
    var nfcPgn = 0
    val borders = arrayOfNulls<BorderLine>(4)
    var borderFromText = true

    fun apply(g: ByteArray) {
        forEachSprm(g) { sprm, o, _ ->
            when (sprm) {
                0x3009 -> bkc = u8(g, o)
                0x300A -> titlePage = u8(g, o) != 0
                0xB01F -> width = u16(g, o)
                0xB020 -> height = u16(g, o)
                0xB021 -> left = u16(g, o)
                0xB022 -> right = u16(g, o)
                0x9023 -> top = i16(g, o)
                0x9024 -> bottom = i16(g, o)
                0xB017 -> header = u16(g, o)
                0xB018 -> footer = u16(g, o)
                0xB025 -> gutter = u16(g, o)
                0x500B -> cols = u16(g, o) + 1
                0x900C -> colSpace = i16(g, o)
                0x3019 -> colLine = u8(g, o) != 0
                0x301D -> landscape = u8(g, o) == 2
                0x300E -> nfcPgn = u8(g, o)
                0x3011 -> pgnRestart = u8(g, o) != 0
                0x501C -> pgnStart = u16(g, o)
                0x702B -> borders[0] = Brc.of80(g, o)
                0x702C -> borders[1] = Brc.of80(g, o)
                0x702D -> borders[2] = Brc.of80(g, o)
                0x702E -> borders[3] = Brc.of80(g, o)
                0xD234 -> borders[0] = Brc.of(g, o + 1)
                0xD235 -> borders[1] = Brc.of(g, o + 1)
                0xD236 -> borders[2] = Brc.of(g, o + 1)
                0xD237 -> borders[3] = Brc.of(g, o + 1)
                0x522F -> borderFromText = (u16(g, o) shr 5) and 0x7 == 0
            }
        }
    }
}
