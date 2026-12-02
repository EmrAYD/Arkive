package com.eayd.arkive.doc.chart

import com.eayd.arkive.doc.drawingml.FillSpec
import com.eayd.arkive.doc.drawingml.LineSpec
import com.eayd.arkive.doc.drawingml.TextBody
import com.eayd.arkive.doc.drawingml.TextContext
import com.eayd.arkive.doc.drawingml.TextLevels
import com.eayd.arkive.doc.drawingml.kid
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.BlockLayout
import com.eayd.arkive.doc.flow.PageContext
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.ParagraphMeasure
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.ooxml.DrawingColor
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.page.TextOp
import com.eayd.arkive.doc.sheet.NumberFormat
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import com.eayd.arkive.i18n.Txt
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Grafiği [w] x [h] noktalık çerçeveye çizer: grafik alanı, başlık, gösterge, eksenler, kılavuz çizgileri, diziler
 * ve veri etiketleri. Yerleşim Office'e yakındır; elle verilmiş yerleşimler (c:manualLayout) uygulanır.
 * [presentation] sunularda grafik alanının varsayılanı saydamdır.
 */
object ChartPainter {

    fun render(chart: Chart, w: Float, h: Float, presentation: Boolean): List<Op> {
        if (w <= 1f || h <= 1f) return emptyList()
        return Painter(chart, w, h, presentation).paint()
    }

    internal val AUTO_SYMBOLS = listOf("diamond", "square", "triangle", "x", "star", "circle", "plus", "dash", "dot")
}

private class Painter(val c: Chart, val w: Float, val h: Float, val presentation: Boolean) {
    val theme = c.theme
    val out = ArrayList<Op>()
    val basePPr: XmlNode? = pPrOf(c.baseText)
    val baseSize: Float = style(null, 10f, false).size
    val allSeries: List<Series> = c.groups.flatMap { it.series }

    fun pPrOf(txPr: XmlNode?): XmlNode? = txPr?.kid("p")?.kid("pPr")

    /** Öğenin txPr'si ve grafiğin txPr'si zincirinden yazı biçimi. */
    fun style(own: XmlNode?, size: Float, bold: Boolean): RunStyle {
        val chain = listOfNotNull(pPrOf(own)?.kid("defRPr"), basePPr?.kid("defRPr"))
        return TextBody.runStyle(chain, TextContext(theme, defaultSize = size, defaultBold = bold, defaultColor = Argb.BLACK), 1f, chain.size).first
    }

    fun textWidth(s: String, st: RunStyle): Float = st.font.measure(s) * st.size

    fun lineHeight(st: RunStyle): Float = st.font.lineHeight * st.size

    /** Tek satır yazı; ([x], [top]) sol üst köşe. */
    fun text(target: MutableList<Op>, s: String, x: Float, top: Float, st: RunStyle) {
        if (s.isEmpty()) return
        val asc = st.font.ascent * st.size
        val lead = (lineHeight(st) - (st.font.ascent + st.font.descent) * st.size) / 2
        target.add(TextOp(x, top + lead + asc, s, st.font, st.size, st.color, textWidth(s, st)))
    }

    /** Çok satırlı yazı ("\n"), satırlar yatayda [align] ile ([cx] orta, -1 sol, 1 sağ). */
    fun lines(target: MutableList<Op>, s: String, anchorX: Float, top: Float, st: RunStyle, align: Int) {
        var y = top
        for (line in s.split('\n')) {
            val tw = textWidth(line, st)
            val x = when (align) { -1 -> anchorX; 1 -> anchorX - tw; else -> anchorX - tw / 2 }
            text(target, line, x, y, st)
            y += lineHeight(st)
        }
    }

    fun blockSize(s: String, st: RunStyle): Pair<Float, Float> {
        val ls = s.split('\n')
        return (ls.maxOfOrNull { textWidth(it, st) } ?: 0f) to ls.size * lineHeight(st)
    }

    private val variations: List<(Int) -> Int> = listOf(
        { it },
        { DrawingColor.hsl(it) { h, s, l -> Triple(h, s, l * 0.6f) } },
        { DrawingColor.hsl(it) { h, s, l -> Triple(h, s, l * 0.8f + 0.2f) } },
        { DrawingColor.hsl(it) { h, s, l -> Triple(h, s, l * 0.8f) } },
        { DrawingColor.hsl(it) { h, s, l -> Triple(h, s, l * 0.6f + 0.4f) } },
        { DrawingColor.hsl(it) { h, s, l -> Triple(h, s, l * 0.5f) } },
    )

    /** Grafik stiline göre otomatik renk: [i] dizi (ya da nokta) sırası, [n] toplam. */
    fun autoColor(i: Int, n: Int): Int {
        val col = (c.style - 1) % 8
        return when (col) {
            0 -> {
                val t = if (n <= 1) 0.5f else i.toFloat() / (n - 1)
                val g = (40 + t * 160).toInt().coerceIn(0, 230)
                Argb.rgb(g, g, g)
            }
            1 -> {
                val base = theme.color("accent${i % 6 + 1}") ?: Argb.rgb(68, 114, 196)
                variations[(i / 6) % variations.size](base)
            }
            else -> {
                val base = theme.color("accent${col - 1}") ?: Argb.rgb(68, 114, 196)
                if (n <= 1) base else {
                    val f = i.toFloat() / (n - 1) - 0.5f
                    if (f < 0f) DrawingColor.hsl(base) { h, s, l -> Triple(h, s, l * (1f + f * 0.9f)) }
                    else DrawingColor.hsl(base) { h, s, l -> Triple(h, s, l + (1f - l) * f * 1.2f) }
                }
            }
        }
    }

    fun seriesCount(): Int = max(1, allSeries.maxOfOrNull { it.index + 1 } ?: 1)

    fun pointVary(g: ChartGroup): Boolean = g.varyColors && (g.series.size == 1 || g.kind == ChartKind.Pie || g.kind == ChartKind.Doughnut)

    /** Dizinin (ya da noktanın) dolgusu; null dolgusuz. */
    fun fillOf(g: ChartGroup, s: Series, point: Int?, count: Int): FillSpec? {
        val own = point?.let { s.points[it]?.fill }
        val chosen = own ?: when {
            pointVary(g) && point != null && s.look.fill == null -> FillSpec.Solid(autoColor(point, count))
            else -> s.look.fill ?: FillSpec.Solid(autoColor(s.index, seriesCount()))
        }
        return if (chosen is FillSpec.None) null else chosen
    }

    /** Dizinin çizgisi; [auto] verilmezse otomatik çizgi yoktur. */
    fun lineOf(look: Look?, auto: (() -> LineSpec?)?): LineSpec? {
        if (look != null) {
            if (look.noLine) return null
            look.line?.let { return it }
            if (look.lineWidth != null && auto != null) {
                val a = auto() ?: return null
                return LineSpec(look.lineWidth, a.color, a.dash, a.cap, a.join, null, null)
            }
        }
        return auto?.invoke()
    }

    fun simpleLine(color: Int, width: Float): LineSpec = LineSpec(width, color, null, LineCap.Butt, LineJoin.Round, null, null)

    fun seriesColor(g: ChartGroup, s: Series, point: Int?, count: Int): Int {
        point?.let { p -> s.points[p]?.line?.color?.let { return it } }
        s.look.line?.color?.let { return it }
        if (pointVary(g) && point != null) return autoColor(point, count)
        return (s.look.fill as? FillSpec.Solid)?.color ?: autoColor(s.index, seriesCount())
    }

    fun shape(target: MutableList<Op>, path: PathData, fill: FillSpec?, line: LineSpec?, box: Box) {
        val f = fill?.toFill(box)
        val st = line?.toStroke()
        if (f == null && st == null) return
        target.add(ShapeOp(path, f, st))
    }

    fun paint(): List<Op> {
        val outer = Box(0f, 0f, w, h)
        val spaceFill = c.spaceLook.fill ?: if (presentation) null else FillSpec.Solid(theme.color("bg1") ?: Argb.WHITE)
        val spaceLine = lineOf(c.spaceLook) { if (presentation) null else simpleLine(Argb.rgb(217, 217, 217), 0.75f) }
        val spacePath = if (c.roundedCorners) PathBuilder().roundRect(0f, 0f, w, h, min(w, h) * 0.05f).build() else PathData.rect(outer)
        shape(out, spacePath, spaceFill.takeUnless { it is FillSpec.None }, spaceLine, outer)
        val pad = max(4f, min(w, h) * 0.025f)
        var area = Box(pad, pad, w - pad, h - pad)
        val tail = ArrayList<Op>()
        area = title(area, tail)
        area = legend(area, tail)
        when {
            c.groups.isEmpty() -> Unit
            c.groups.all { it.kind == ChartKind.Pie || it.kind == ChartKind.Doughnut } -> pies(area)
            c.groups.all { it.kind == ChartKind.Radar } -> radar(area)
            else -> cartesian(area)
        }
        out.addAll(tail)
        return out
    }

    fun layoutBox(l: ManualLayout?, def: Box): Box {
        l ?: return def
        val x = l.x?.let { if (l.xEdge) it * w else def.left + it * w } ?: def.left
        val y = l.y?.let { if (l.yEdge) it * h else def.top + it * h } ?: def.top
        val bw = l.w?.let { it * w } ?: def.width
        val bh = l.h?.let { it * h } ?: def.height
        return Box(x, y, x + max(1f, bw), y + max(1f, bh))
    }

    fun title(area: Box, tail: MutableList<Op>): Box {
        val t = c.title
        val plain = when {
            t == null -> c.autoTitle ?: return area
            t.rich != null -> null
            else -> t.text ?: allSeries.singleOrNull()?.name ?: Txt.docs.chartTitle
        }
        val ops = ArrayList<Op>()
        val maxW = area.width * 0.8f
        val (tw, th) = if (t?.rich != null) {
            richBlock(t.rich, t.textStyle, maxW, baseSize * 1.2f, true, ops)
        } else {
            val st = style(t?.textStyle, baseSize * 1.2f, true)
            val (bw, bh) = blockSize(plain.orEmpty(), st)
            lines(ops, plain.orEmpty(), bw / 2, 0f, st, 0)
            bw to bh
        }
        if (ops.isEmpty()) return area
        val def = Box((w - tw) / 2, area.top, (w + tw) / 2, area.top + th)
        val box = t?.layout?.let { l ->
            val x = l.x?.let { if (l.xEdge) it * w else def.left + it * w } ?: def.left
            val y = l.y?.let { if (l.yEdge) it * h else def.top + it * h } ?: def.top
            Box(x, y, x + tw, y + th)
        } ?: def
        t?.let { tt -> backdrop(tail, tt.look, box.outset(2f)) }
        tail.add(Group(ops, Affine.translate(box.left, box.top)))
        if (t?.overlay == true || t?.layout != null) return area
        return Box(area.left, min(area.bottom - 10f, box.bottom + 6f), area.right, area.bottom)
    }

    fun backdrop(target: MutableList<Op>, look: Look, box: Box) {
        val f = look.fill?.takeUnless { it is FillSpec.None }
        val l = lineOf(look, null)
        if (f != null || l != null) shape(target, PathData.rect(box), f, l, box)
    }

    /** Zengin metni [maxW] genişliğe dizer, [target]'a (0,0) köşesinden çizer; boyutunu döndürür. */
    fun richBlock(
        rich: XmlNode, txPr: XmlNode?, maxW: Float, size: Float, bold: Boolean, target: MutableList<Op>,
        fields: ((String) -> String?)? = null,
    ): Pair<Float, Float> {
        val levels = TextLevels.EMPTY.plusOwn(rich.kid("lstStyle")).withBase(listOfNotNull(pPrOf(txPr), basePPr))
        val ctx = TextContext(theme, defaultSize = size, defaultBold = bold, defaultColor = Argb.BLACK, fields = fields)
        val paras = TextBody.paragraphs(rich, levels, ctx).map { centered(it) }
        if (paras.all { it.inlines.isEmpty() }) return 0f to 0f
        val natural = paras.maxOf { ParagraphMeasure.width(it) } + 1f
        val bw = min(max(natural, 1f), max(maxW, 10f))
        val layout = BlockLayout.layout(paras, bw)
        layout.draw(target, 0f, 0f, PageContext.NONE)
        return bw to layout.height
    }

    fun centered(p: Paragraph): Paragraph {
        val s = p.style
        if (s.align != Align.Left) return p
        return Paragraph(p.inlines, ParaStyle(Align.Center, s.indentLeft, s.indentRight, s.firstLine, s.spaceBefore, s.spaceAfter, s.line, widowControl = false, tabs = s.tabs, rtl = s.rtl, defaultTab = s.defaultTab), p.mark, p.label)
    }

    class Entry(val label: String, val group: ChartGroup, val series: Series, val point: Int?, val count: Int)

    fun legendEntries(): List<Entry> {
        val out = ArrayList<Entry>()
        val g0 = c.groups.firstOrNull() ?: return out
        if (c.groups.size == 1 && pointVary(g0) && g0.series.isNotEmpty()) {
            val s = g0.series.first()
            val n = s.values.size
            for (i in 0 until n) out.add(Entry(categoryLabel(s, i, null), g0, s, i, n))
        } else {
            for (g in c.groups) for (s in g.series) out.add(Entry(s.name ?: Txt.docs.seriesName(s.index + 1), g, s, null, 0))
        }
        val deleted = c.legend?.deleted.orEmpty()
        val kept = out.filterIndexed { i, _ -> i !in deleted }
        val pos = c.legend?.position ?: "r"
        val stackedColumns = c.groups.all { (it.kind == ChartKind.Bar && !it.horizontal || it.kind == ChartKind.Area) && (it.grouping == Grouping.Stacked || it.grouping == Grouping.PercentStacked) }
        val horizontalBars = c.groups.all { it.kind == ChartKind.Bar && it.horizontal }
        return if (horizontalBars || stackedColumns && (pos == "r" || pos == "l" || pos == "tr")) kept.reversed() else kept
    }

    fun legend(area: Box, tail: MutableList<Op>): Box {
        val lg = c.legend ?: return area
        val entries = legendEntries()
        if (entries.isEmpty()) return area
        val st = style(lg.text, baseSize, false)
        val lh = lineHeight(st)
        val key = st.size * 0.7f
        val keyW = if (entries.any { isLineKind(it.group) }) st.size * 1.6f else key
        val gap = st.size * 0.4f
        val itemW = entries.map { keyW + gap + textWidth(it.label, st) }
        val pos = lg.position
        val vertical = pos == "r" || pos == "l" || pos == "tr"
        val ops = ArrayList<Op>()
        val bw: Float
        val bh: Float
        if (vertical) {
            bw = min(area.width * 0.45f, (itemW.maxOrNull() ?: 0f) + gap)
            val rows = entries.size
            bh = min(area.height, rows * lh * 1.15f)
            var y = 0f
            for (e in entries) {
                if (y + lh > bh + 0.5f) break
                legendItem(ops, e, 0f, y, keyW, key, lh, st, bw)
                y += lh * 1.15f
            }
        } else {
            val maxW = area.width
            val rows = ArrayList<MutableList<Int>>()
            var cur = ArrayList<Int>()
            var cw = 0f
            for (i in entries.indices) {
                val iw = itemW[i] + gap * 2
                if (cur.isNotEmpty() && cw + iw > maxW) { rows.add(cur); cur = ArrayList(); cw = 0f }
                cur.add(i)
                cw += iw
            }
            if (cur.isNotEmpty()) rows.add(cur)
            val shown = rows.take(max(1, (area.height * 0.3f / (lh * 1.15f)).toInt()))
            bw = shown.maxOf { r -> r.sumOf { (itemW[it] + gap * 2).toDouble() }.toFloat() }
            bh = shown.size * lh * 1.15f
            var y = 0f
            for (r in shown) {
                val rw = r.sumOf { (itemW[it] + gap * 2).toDouble() }.toFloat()
                var x = (bw - rw) / 2 + gap
                for (i in r) {
                    legendItem(ops, entries[i], x, y, keyW, key, lh, st, itemW[i])
                    x += itemW[i] + gap * 2
                }
                y += lh * 1.15f
            }
        }
        val margin = st.size * 0.6f
        val def = when (pos) {
            "l" -> Box(area.left, area.top + (area.height - bh) / 2, area.left + bw, area.top + (area.height + bh) / 2)
            "t" -> Box(area.left + (area.width - bw) / 2, area.top, area.left + (area.width + bw) / 2, area.top + bh)
            "b" -> Box(area.left + (area.width - bw) / 2, area.bottom - bh, area.left + (area.width + bw) / 2, area.bottom)
            "tr" -> Box(area.right - bw, area.top, area.right, area.top + bh)
            else -> Box(area.right - bw, area.top + (area.height - bh) / 2, area.right, area.top + (area.height + bh) / 2)
        }
        val box = lg.layout?.let { layoutBox(it, def) } ?: def
        backdrop(tail, lg.look, box.outset(3f))
        tail.add(Group(ops, Affine.translate(box.left + (box.width - bw) / 2, box.top + (box.height - bh) / 2)))
        if (lg.overlay || lg.layout != null) return area
        return when (pos) {
            "l" -> Box(box.right + margin, area.top, area.right, area.bottom)
            "t" -> Box(area.left, box.bottom + margin, area.right, area.bottom)
            "b" -> Box(area.left, area.top, area.right, box.top - margin)
            "tr" -> Box(area.left, area.top, box.left - margin, area.bottom)
            else -> Box(area.left, area.top, box.left - margin, area.bottom)
        }.let { if (it.width < 20f || it.height < 20f) area else it }
    }

    fun isLineKind(g: ChartGroup): Boolean = g.kind == ChartKind.Line || g.kind == ChartKind.Scatter || g.kind == ChartKind.Stock ||
        (g.kind == ChartKind.Radar && g.radarStyle != "filled")

    fun legendItem(ops: MutableList<Op>, e: Entry, x: Float, y: Float, keyW: Float, key: Float, lh: Float, st: RunStyle, maxText: Float) {
        val cy = y + lh / 2
        if (isLineKind(e.group)) {
            val color = seriesColor(e.group, e.series, e.point, e.count)
            val line = lineOf(e.series.look) { if (e.group.kind == ChartKind.Scatter && e.group.scatterStyle in MARKER_ONLY) null else simpleLine(color, 2f) }
            line?.let { ops.add(ShapeOp(PathData.line(x, cy, x + keyW, cy), null, Stroke(min(it.width, 3f), it.color, it.dash, LineCap.Round))) }
            markerFor(e.group, e.series, null)?.let { m -> drawMarker(ops, m, x + keyW / 2, cy, min(m.size, key + 1f)) }
        } else {
            val box = Box(x + (keyW - key) / 2, cy - key / 2, x + (keyW + key) / 2, cy + key / 2)
            val fill = fillOf(e.group, e.series, e.point, e.count)
            val line = lineOf(e.point?.let { e.series.points[it] } ?: e.series.look, null)
            shape(ops, PathData.rect(box), fill, line?.let { simpleLine(it.color, min(it.width, 1f)) }, box)
        }
        var label = e.label
        val avail = maxText - keyW - st.size * 0.4f
        if (avail > 10f && textWidth(label, st) > avail + 0.5f) {
            while (label.length > 1 && textWidth("$label…", st) > avail) label = label.dropLast(1)
            label = "$label…"
        }
        text(ops, label, x + keyW + st.size * 0.4f, y, st)
    }

    class ResolvedMarker(val symbol: String, val size: Float, val fill: FillSpec?, val line: LineSpec?)

    fun markerFor(g: ChartGroup, s: Series, point: Int?): ResolvedMarker? {
        val m = point?.let { s.pointMarkers[it] } ?: s.marker
        val auto = when (g.kind) {
            ChartKind.Line, ChartKind.Stock -> g.showMarkers
            ChartKind.Scatter -> g.scatterStyle == null || g.scatterStyle in setOf("lineMarker", "marker", "smoothMarker", "none")
            ChartKind.Radar -> g.radarStyle == "marker"
            else -> false
        }
        val symbol = m?.symbol ?: if (auto) ChartPainter.AUTO_SYMBOLS[s.index % ChartPainter.AUTO_SYMBOLS.size] else return null
        if (symbol == "none") return null
        val color = seriesColor(g, s, point, s.values.size)
        val size = (m?.size ?: 5f).coerceIn(2f, 72f)
        val fill = m?.look?.fill ?: if (symbol == "x" || symbol == "plus" || symbol == "star" || symbol == "dash") null else FillSpec.Solid(color)
        val line = lineOf(m?.look) { simpleLine(color, 0.75f) }
        return ResolvedMarker(symbol, size, fill?.takeUnless { it is FillSpec.None }, line)
    }

    fun drawMarker(target: MutableList<Op>, m: ResolvedMarker, x: Float, y: Float, sizeOverride: Float? = null) {
        val r = (sizeOverride ?: m.size) / 2
        val b = PathBuilder()
        when (m.symbol) {
            "circle", "dot" -> b.ellipse(x - r, y - r, x + r, y + r)
            "diamond" -> b.moveTo(x, y - r).lineTo(x + r, y).lineTo(x, y + r).lineTo(x - r, y).close()
            "triangle" -> b.moveTo(x, y - r).lineTo(x + r, y + r).lineTo(x - r, y + r).close()
            "x" -> { b.moveTo(x - r, y - r).lineTo(x + r, y + r); b.moveTo(x - r, y + r).lineTo(x + r, y - r) }
            "plus" -> { b.moveTo(x - r, y).lineTo(x + r, y); b.moveTo(x, y - r).lineTo(x, y + r) }
            "star" -> { b.moveTo(x - r, y - r).lineTo(x + r, y + r); b.moveTo(x - r, y + r).lineTo(x + r, y - r); b.moveTo(x, y - r).lineTo(x, y + r) }
            "dash" -> b.moveTo(x - r, y).lineTo(x + r, y)
            else -> b.rect(x - r, y - r, x + r, y + r)
        }
        val path = b.build()
        val box = Box(x - r, y - r, x + r, y + r)
        val open = m.symbol in setOf("x", "plus", "star", "dash")
        val line = m.line ?: if (open) m.fill?.mainColor()?.let { simpleLine(it, 1f) } else null
        shape(target, path, if (open) null else m.fill, line, box)
    }

    fun labelsFor(g: ChartGroup, s: Series, point: Int): Labels? {
        s.labels?.points?.get(point)?.let { return if (it.deleted) null else merge(it, s.labels).takeIf { m -> m.visible } }
        g.labels?.points?.get(point)?.let { return if (it.deleted) null else it }
        val l = s.labels ?: g.labels ?: return null
        return if (l.visible) l else null
    }

    /** Noktaya özel etiket, bayrakları kendisi taşır; biçim ve yazı verilmemişse diziden alınır. */
    fun merge(p: Labels, base: Labels?): Labels = if (base == null) p else Labels(
        p.showValue, p.showCategory, p.showSeries, p.showPercent, p.showBubble,
        p.separator ?: base.separator, p.position ?: base.position, p.format ?: base.format, p.text ?: base.text,
        if (p.look.hasOwnFill || p.look.hasOwnLine) p.look else base.look, p.deleted, emptyMap(), p.rich, p.offsetX, p.offsetY,
    )

    fun labelText(l: Labels, s: Series, i: Int, value: Double, percent: Double?, bubble: Double?): String {
        val parts = ArrayList<String>()
        if (l.showSeries) parts.add(s.name ?: Txt.docs.seriesName(s.index + 1))
        if (l.showCategory) parts.add(categoryLabel(s, i, null))
        if (l.showValue && !value.isNaN()) parts.add(NumberFormat.format(value, l.format ?: s.valueFormat, c.date1904).text)
        if (l.showPercent && percent != null) parts.add(NumberFormat.format(percent, l.format?.takeIf { it.contains('%') } ?: "0%", c.date1904).text)
        if (l.showBubble && bubble != null) parts.add(NumberFormat.format(bubble, s.valueFormat, c.date1904).text)
        return parts.joinToString(l.separator ?: ", ")
    }

    /** Etiketi [ax], [ay] noktasına [anchor] konumuyla koyar: ctr, t, b, l, r. */
    fun placeLabel(target: MutableList<Op>, l: Labels, s: String, ax: Float, ay: Float, anchor: String, fields: ((String) -> String?)? = null) {
        if (l.rich != null) {
            val ops = ArrayList<Op>()
            val (bw, bh) = richBlock(l.rich, l.text, w * 0.4f, baseSize, false, ops, fields)
            if (ops.isEmpty()) return
            val (x, y) = moved(target, l, ax, ay, anchored(ax, ay, bw, bh, anchor), bw, bh)
            backdrop(target, l.look, Box(x - 2f, y - 1f, x + bw + 2f, y + bh + 1f))
            target.add(Group(ops, Affine.translate(x, y)))
            return
        }
        if (s.isEmpty()) return
        val st = style(l.text, baseSize, false)
        val (bw, bh) = blockSize(s, st)
        val (x, y) = moved(target, l, ax, ay, anchored(ax, ay, bw, bh, anchor), bw, bh)
        backdrop(target, l.look, Box(x - 2f, y - 1f, x + bw + 2f, y + bh + 1f))
        lines(target, s, x + bw / 2, y, st, 0)
    }

    /** Elle taşınmış etiketin yeri; uzağa taşındıysa noktaya ince bir bağlantı çizgisi çekilir. */
    fun moved(target: MutableList<Op>, l: Labels, ax: Float, ay: Float, at: Pair<Float, Float>, bw: Float, bh: Float): Pair<Float, Float> {
        if (l.offsetX == 0f && l.offsetY == 0f) return at
        val x = at.first + l.offsetX * w
        val y = at.second + l.offsetY * h
        val cx = x + bw / 2
        val cy = y + bh / 2
        val ex = cx.coerceIn(x, x + bw)
        val ey = if (ay < y) y else if (ay > y + bh) y + bh else cy
        if (abs(cx - ax) + abs(cy - ay) > bh * 1.5f) {
            target.add(ShapeOp(PathData.line(ax, ay, ex, ey), null, Stroke(0.75f, Argb.rgb(89, 89, 89))))
        }
        return x to y
    }

    /** Elle yazılmış etiketteki alanların (değer, dizi adı, kategori, yüzde, hücre aralığı) metinleri. */
    fun fieldsFor(l: Labels, s: Series, i: Int, value: Double, percent: Double?, bubble: Double?): (String) -> String? = { type ->
        when (type.uppercase()) {
            "VALUE", "YVALUE" -> if (value.isNaN()) "" else NumberFormat.format(value, l.format ?: s.valueFormat, c.date1904).text
            "SERIESNAME" -> s.name ?: Txt.docs.seriesName(s.index + 1)
            "CATEGORYNAME", "XVALUE" -> categoryLabel(s, i, null)
            "PERCENTAGE" -> percent?.let { NumberFormat.format(it, "0%", c.date1904).text }
            "BUBBLESIZE" -> bubble?.let { NumberFormat.format(it, s.valueFormat, c.date1904).text }
            "CELLRANGE", "CELLREF" -> s.labelRange?.getOrNull(i)
            else -> null
        }
    }

    fun anchored(ax: Float, ay: Float, bw: Float, bh: Float, anchor: String): Pair<Float, Float> {
        val gap = 3f
        return when (anchor) {
            "t" -> ax - bw / 2 to ay - bh - gap
            "b" -> ax - bw / 2 to ay + gap
            "l" -> ax - bw - gap to ay - bh / 2
            "r" -> ax + gap to ay - bh / 2
            else -> ax - bw / 2 to ay - bh / 2
        }
    }

    fun categoryCount(groups: List<ChartGroup>): Int =
        groups.flatMap { it.series }.maxOfOrNull { max(it.values.size, it.categories?.size ?: it.categoryNumbers?.size ?: 0) } ?: 0

    fun categoryLabel(s: Series, i: Int, axis: Axis?): String {
        val src = if (s.categories != null || s.categoryNumbers != null) s else allSeries.firstOrNull { it.categories != null || it.categoryNumbers != null }
        src?.categories?.let { return it.getOrNull(i).orEmpty() }
        val v = src?.categoryNumbers?.getOrNull(i)
        if (v != null && !v.isNaN()) {
            val fmt = if (axis != null && !axis.sourceLinked && axis.format != null) axis.format else src.categoryFormat
            return NumberFormat.format(v, fmt, c.date1904).text
        }
        return (i + 1).toString()
    }

    fun pies(area: Box) {
        val plot = layoutBox(c.plotLayout, area)
        drawPlotBackground(plot)
        val g = c.groups.first()
        val rings = if (g.kind == ChartKind.Doughnut) g.series else g.series.take(1)
        if (rings.isEmpty()) return
        val anyOutside = rings.any { s -> (0 until s.values.size).any { i -> labelsFor(g, s, i)?.position == "outEnd" || labelsFor(g, s, i)?.position == "bestFit" && g.kind == ChartKind.Pie } }
        val maxExplode = rings.maxOf { s -> max(s.explosion, s.pointExplosion.values.maxOrNull() ?: 0f) } / 100f
        val labelRoom = if (anyOutside) baseSize * 2.2f else 0f
        var r = (min(plot.width, plot.height) / 2 - labelRoom).coerceAtLeast(4f) / (1f + maxExplode)
        if (c.plotLayout?.inner == true) r = min(plot.width, plot.height) / 2 / (1f + maxExplode)
        val cx = plot.left + plot.width / 2
        val cy = plot.top + plot.height / 2
        val hole = if (g.kind == ChartKind.Doughnut) (g.holeSize.coerceIn(10f, 90f) / 100f) * r else 0f
        val ringW = (r - hole) / rings.size
        val labels = ArrayList<Op>()
        for ((k, s) in rings.withIndex()) {
            val values = DoubleArray(s.values.size) { abs(s.values[it]).let { v -> if (v.isNaN()) 0.0 else v } }
            val total = values.sum()
            if (total <= 0.0) continue
            val inner = hole + k * ringW
            val outer = inner + ringW
            var angle = g.firstSliceAngle - 90f
            for (i in values.indices) {
                val sweep = (values[i] / total * 360.0).toFloat()
                if (sweep <= 0f) continue
                val mid = Math.toRadians((angle + sweep / 2).toDouble())
                val ex = (s.pointExplosion[i] ?: s.explosion) / 100f * r
                val ox = (cos(mid) * ex).toFloat()
                val oy = (sin(mid) * ex).toFloat()
                val b = PathBuilder()
                if (sweep >= 359.99f) {
                    b.ellipse(cx - outer, cy - outer, cx + outer, cy + outer)
                    if (inner > 0f) b.ellipse(cx - inner, cy - inner, cx + inner, cy + inner)
                } else if (inner > 0f) {
                    b.arc(cx + ox, cy + oy, outer, outer, angle, sweep, connect = false)
                    b.arc(cx + ox, cy + oy, inner, inner, angle + sweep, -sweep, connect = true)
                    b.close()
                } else {
                    b.moveTo(cx + ox, cy + oy)
                    b.arc(cx + ox, cy + oy, outer, outer, angle, sweep, connect = true)
                    b.close()
                }
                val box = Box(cx - outer, cy - outer, cx + outer, cy + outer)
                val fill = fillOf(g, s, i, values.size)
                val line = lineOf(s.points[i] ?: s.look, null) ?: lineOf(s.look, null)
                shape(out, b.build(evenOdd = sweep >= 359.99f), fill, line, box)
                labelsFor(g, s, i)?.let { l ->
                    val txt = labelText(l, s, i, s.values[i], values[i] / total, null)
                    val pos = l.position ?: if (g.kind == ChartKind.Doughnut) "ctr" else "bestFit"
                    val st = style(l.text, baseSize, false)
                    val (tw, th) = blockSize(txt, st)
                    val arcLen = Math.toRadians(sweep.toDouble()) * (inner + outer) / 2
                    val fits = arcLen > tw * 0.9 && (outer - inner) > th * 1.2f
                    val outside = pos == "outEnd" || (pos == "bestFit" && !fits && g.kind == ChartKind.Pie)
                    val rr = when {
                        outside -> outer + 4f
                        pos == "inEnd" -> outer - (outer - inner) * 0.2f
                        pos == "inBase" -> inner + (outer - inner) * 0.2f
                        else -> if (inner > 0f) (inner + outer) / 2 else outer * 0.62f
                    }
                    val lx = cx + ox + (cos(mid) * rr).toFloat()
                    val ly = cy + oy + (sin(mid) * rr).toFloat()
                    val anchor = if (!outside) "ctr" else when {
                        cos(mid) > 0.3 -> "r"
                        cos(mid) < -0.3 -> "l"
                        sin(mid) > 0 -> "b"
                        else -> "t"
                    }
                    placeLabel(labels, l, txt, if (anchor == "r") lx - 3f else if (anchor == "l") lx + 3f else lx, ly, anchor, fieldsFor(l, s, i, s.values[i], values[i] / total, null))
                }
                angle += sweep
            }
        }
        out.addAll(labels)
    }

    fun drawPlotBackground(plot: Box) {
        val f = c.plotLook.fill?.takeUnless { it is FillSpec.None }
        val l = lineOf(c.plotLook, null)
        if (f != null || l != null) shape(out, PathData.rect(plot), f, l, plot)
    }

    fun radar(area: Box) {
        val g = c.groups.first()
        val axis = c.axes.values.firstOrNull { it.kind == AxisKind.Value }
        val catAxis = c.axes.values.firstOrNull { it.kind != AxisKind.Value }
        val n = categoryCount(c.groups)
        if (n == 0) return
        val st = style(catAxis?.text, baseSize, false)
        val vst = style(axis?.text, baseSize, false)
        val plotOuter = layoutBox(c.plotLayout, area)
        val room = lineHeight(st) * 1.2f + (if (catAxis?.deleted == true) 0f else (0 until n).maxOf { textWidth(categoryLabel(g.series.first(), it, catAxis), st) } * 0.5f)
        val r = (min(plotOuter.width, plotOuter.height) / 2 - room).coerceAtLeast(10f)
        val cx = plotOuter.left + plotOuter.width / 2
        val cy = plotOuter.top + plotOuter.height / 2
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        for (s in g.series) for (v in s.values) if (!v.isNaN()) { lo = min(lo, v); hi = max(hi, v) }
        if (lo == Double.POSITIVE_INFINITY) { lo = 0.0; hi = 1.0 }
        val scale = AxisScale.auto(lo, hi, max(2, (r / (lineHeight(vst) * 1.6f)).toInt()), axis?.min, axis?.max, axis?.majorUnit)
        fun pt(i: Int, v: Double): Pair<Float, Float> {
            val a = Math.toRadians(-90.0 + 360.0 * i / n)
            val rr = r * scale.fraction(v).toFloat().coerceIn(0f, 1.05f)
            return (cx + cos(a) * rr).toFloat() to (cy + sin(a) * rr).toFloat()
        }
        val gridLine = axis?.majorGrid?.let { lineOf(it) { simpleLine(Argb.rgb(217, 217, 217), 0.75f) } } ?: if (axis == null) simpleLine(Argb.rgb(217, 217, 217), 0.75f) else null
        if (gridLine != null) {
            for (t in scale.ticks()) {
                val b = PathBuilder()
                for (i in 0 until n) { val (x, y) = pt(i, t); if (i == 0) b.moveTo(x, y) else b.lineTo(x, y) }
                b.close()
                out.add(ShapeOp(b.build(), null, gridLine.toStroke()))
            }
        }
        val spoke = lineOf(catAxis?.majorGrid ?: catAxis?.look) { simpleLine(Argb.rgb(217, 217, 217), 0.75f) }
        if (spoke != null && catAxis?.deleted != true) for (i in 0 until n) {
            val (x, y) = pt(i, scale.max)
            out.add(ShapeOp(PathData.line(cx, cy, x, y), null, spoke.toStroke()))
        }
        for (s in g.series) {
            val color = seriesColor(g, s, null, 0)
            val b = PathBuilder()
            var started = false
            for (i in 0 until n) {
                val v = s.values.getOrNull(i) ?: Double.NaN
                if (v.isNaN()) continue
                val (x, y) = pt(i, v)
                if (!started) { b.moveTo(x, y); started = true } else b.lineTo(x, y)
            }
            if (!started) continue
            b.close()
            val box = Box(cx - r, cy - r, cx + r, cy + r)
            if (g.radarStyle == "filled") shape(out, b.build(), fillOf(g, s, null, 0), lineOf(s.look, null), box)
            else lineOf(s.look) { simpleLine(color, 2f) }?.let { out.add(ShapeOp(b.build(), null, it.toStroke())) }
            for (i in 0 until n) {
                val v = s.values.getOrNull(i) ?: continue
                if (v.isNaN()) continue
                val (x, y) = pt(i, v)
                markerFor(g, s, i)?.let { drawMarker(out, it, x, y) }
                labelsFor(g, s, i)?.let { l -> placeLabel(out, l, labelText(l, s, i, v, null, null), x, y, "t", fieldsFor(l, s, i, v, null, null)) }
            }
        }
        if (catAxis?.deleted != true) for (i in 0 until n) {
            val a = Math.toRadians(-90.0 + 360.0 * i / n)
            val lx = cx + (cos(a) * (r + 4f)).toFloat()
            val ly = cy + (sin(a) * (r + 4f)).toFloat()
            val s = categoryLabel(g.series.first(), i, catAxis)
            val (tw, th) = blockSize(s, st)
            val x = when { cos(a) > 0.2 -> lx; cos(a) < -0.2 -> lx - tw; else -> lx - tw / 2 }
            val y = when { sin(a) > 0.2 -> ly; sin(a) < -0.2 -> ly - th; else -> ly - th / 2 }
            lines(out, s, x + tw / 2, y, st, 0)
        }
        if (axis != null && !axis.deleted && axis.labelPosition != "none") {
            for (t in scale.ticks()) {
                val (x, y) = pt(0, t)
                val s = axisNumber(axis, t, g)
                text(out, s, x - textWidth(s, vst) - 4f, y - lineHeight(vst) / 2, vst)
            }
        }
    }

    fun axisNumber(axis: Axis?, v: Double, g: ChartGroup?): String {
        val shown = v / (axis?.dispUnit ?: 1.0)
        val linked = g?.series?.firstOrNull()?.valueFormat
        var fmt = if (axis == null || axis.sourceLinked || axis.format == null) linked else axis.format
        if (g?.grouping == Grouping.PercentStacked && (fmt == null || fmt.equals("General", true))) fmt = "0%"
        return NumberFormat.format(AxisScale.clean(shown), fmt, c.date1904).text
    }

    /** Bir eksenin çizim bilgisi. */
    inner class Plan(val axis: Axis, val vertical: Boolean, val category: Boolean, val groups: MutableList<ChartGroup>) {
        var scale: AxisScale = AxisScale(0.0, 1.0, 0.2)
        var count = 0
        var between = true
        var rect = Box(0f, 0f, 1f, 1f)
        val st: RunStyle = style(axis.text, baseSize, false)
        var labels: List<String> = emptyList()
        var rotate = 0f
        var skip = 1

        /** Değerin piksel konumu. */
        fun pos(v: Double): Float {
            var f = scale.fraction(v).toFloat()
            if (axis.reversed) f = 1f - f
            return if (vertical) rect.bottom - f * rect.height else rect.left + f * rect.width
        }

        /** Kategori [i]'nin orta noktası. */
        fun cat(i: Float): Float {
            val n = max(1, count)
            var f = if (between) (i + 0.5f) / n else if (n <= 1) 0.5f else i / (n - 1)
            if (axis.reversed) f = 1f - f
            return if (vertical) rect.bottom - f * rect.height else rect.left + f * rect.width
        }

        fun band(): Float = (if (vertical) rect.height else rect.width) / max(1, if (between) count else max(1, count - 1))

        val visible: Boolean get() = !axis.deleted && axis.labelPosition != "none"
    }

    fun cartesian(area: Box) {
        val plans = HashMap<Int, Plan>()
        for (g in c.groups) {
            if (g.kind == ChartKind.Pie || g.kind == ChartKind.Doughnut || g.kind == ChartKind.Radar) continue
            val ids = g.axisIds
            val xy = g.kind == ChartKind.Scatter || g.kind == ChartKind.Bubble
            val first = ids.getOrNull(0)?.let { c.axes[it] } ?: defaultAxis(-1 - plans.size * 2, if (xy) AxisKind.Value else AxisKind.Category, "b")
            val second = ids.getOrNull(1)?.let { c.axes[it] } ?: defaultAxis(-2 - plans.size * 2, AxisKind.Value, "l")
            val horizontalBars = g.kind == ChartKind.Bar && g.horizontal
            val fv = first.position == "l" || first.position == "r"
            val sv = second.position == "l" || second.position == "r"
            val (firstVertical, secondVertical) = if (fv != sv) fv to sv else if (horizontalBars) true to false else false to true
            plans.getOrPut(first.id) { Plan(first, firstVertical, !xy, ArrayList()) }.groups.add(g)
            plans.getOrPut(second.id) { Plan(second, secondVertical, false, ArrayList()) }.groups.add(g)
        }
        if (plans.isEmpty()) return
        val outer = layoutBox(c.plotLayout, area)
        for (p in plans.values) prepare(p, outer)
        val tablePlan = c.dataTable?.let { plans.values.firstOrNull { it.category && !it.vertical } }
        val table = tablePlan?.let { tableSize(it) }
        var inner = outer
        if (c.plotLayout?.inner != true) {
            repeat(2) {
                var l = if (table != null) outer.left + table.first else outer.left
                var t = outer.top
                var r = outer.right
                var b = outer.bottom
                for (p in plans.values) {
                    p.rect = inner
                    measureLabels(p)
                    val need = if (p === tablePlan && table != null) table.second + 2f else space(p)
                    when (side(p)) {
                        "l" -> l = max(l, outer.left + need)
                        "r" -> r = min(r, outer.right - need)
                        "t" -> t = max(t, outer.top + need)
                        else -> b = min(b, outer.bottom - need)
                    }
                }
                inner = Box(l, t, max(l + 10f, r), max(t + 10f, b))
                for (p in plans.values) { p.rect = inner; prepare(p, inner) }
            }
        }
        for (p in plans.values) { p.rect = inner; measureLabels(p) }
        if (tablePlan != null) tablePlan.labels = emptyList()
        drawPlotBackground(inner)
        for (p in plans.values) gridlines(p)
        val labelOps = ArrayList<Op>()
        for (g in c.groups) {
            val xPlan = plans[g.axisIds.getOrNull(0)] ?: plans.values.firstOrNull { it.category } ?: continue
            val yPlan = plans[g.axisIds.getOrNull(1)] ?: plans.values.firstOrNull { !it.category && it !== xPlan } ?: continue
            when (g.kind) {
                ChartKind.Bar -> bars(g, xPlan, yPlan, labelOps)
                ChartKind.Area -> areas(g, xPlan, yPlan, labelOps)
                ChartKind.Scatter, ChartKind.Bubble -> scatter(g, xPlan, yPlan, labelOps)
                else -> linesOf(g, xPlan, yPlan, labelOps)
            }
        }
        for (p in plans.values) axisLine(p, plans)
        if (tablePlan != null && table != null) dataTable(tablePlan, table.first)
        out.addAll(labelOps)
    }

    /** Veri tablosunun sol ad sütunu genişliği ve toplam yüksekliği. */
    fun tableSize(p: Plan): Pair<Float, Float> {
        val t = c.dataTable ?: return 0f to 0f
        val st = style(t.text, baseSize, false)
        val series = p.groups.flatMap { it.series }
        val key = if (t.keys) st.size * 1.2f else 0f
        val nameW = (series.maxOfOrNull { textWidth(it.name ?: Txt.docs.seriesName(it.index + 1), st) } ?: 0f) + key + 8f
        val rowH = lineHeight(st) * 1.25f
        return nameW to rowH * (series.size + 1)
    }

    fun dataTable(p: Plan, nameW: Float) {
        val t = c.dataTable ?: return
        val st = style(t.text, baseSize, false)
        val series = p.groups.flatMap { g -> g.series.map { g to it } }
        val rowH = lineHeight(st) * 1.25f
        val r = p.rect
        val top = r.bottom
        val left = r.left - nameW
        val bottom = top + rowH * (series.size + 1)
        val stroke = lineOf(t.look) { simpleLine(Argb.rgb(134, 134, 134), 0.75f) }?.toStroke()
        val first = p.groups.flatMap { it.series }.firstOrNull()
        for (i in 0 until p.count) {
            val cx = p.cat(i.toFloat())
            val label = first?.let { categoryLabel(it, i, p.axis) }.orEmpty()
            lines(out, label, cx, top + (rowH - lineHeight(st)) / 2, st, 0)
        }
        for ((k, pair) in series.withIndex()) {
            val (g, s) = pair
            val y = top + rowH * (k + 1)
            val name = s.name ?: Txt.docs.seriesName(s.index + 1)
            var x = left + 4f
            if (t.keys) {
                val ks = st.size * 0.7f
                val box = Box(x, y + (rowH - ks) / 2, x + ks, y + (rowH + ks) / 2)
                if (isLineKind(g)) out.add(ShapeOp(PathData.line(box.left - 1f, (box.top + box.bottom) / 2, box.right + 1f, (box.top + box.bottom) / 2), null, Stroke(1.5f, seriesColor(g, s, null, 0))))
                else shape(out, PathData.rect(box), fillOf(g, s, null, 0), null, box)
                x += st.size * 1.2f
            }
            text(out, name, x, y + (rowH - lineHeight(st)) / 2, st)
            for (i in 0 until p.count) {
                val v = s.values.getOrNull(i) ?: continue
                if (v.isNaN()) continue
                lines(out, NumberFormat.format(v, s.valueFormat, c.date1904).text, p.cat(i.toFloat()), y + (rowH - lineHeight(st)) / 2, st, 0)
            }
        }
        stroke ?: return
        if (t.horizontal) for (k in 0..series.size) {
            val y = top + rowH * k
            out.add(ShapeOp(PathData.line(if (k == 0) r.left else left, y, r.right, y), null, stroke))
        }
        if (t.vertical) for (i in 0..p.count) {
            val x = edge(p, i)
            out.add(ShapeOp(PathData.line(x, top, x, bottom), null, stroke))
        }
        if (t.outline) {
            out.add(ShapeOp(PathData.line(left, top + rowH, left, bottom), null, stroke))
            out.add(ShapeOp(PathData.line(left, bottom, r.right, bottom), null, stroke))
            out.add(ShapeOp(PathData.line(r.right, top, r.right, bottom), null, stroke))
            out.add(ShapeOp(PathData.line(left, top + rowH, r.left, top + rowH), null, stroke))
        }
    }

    fun defaultAxis(id: Int, kind: AxisKind, pos: String) = Axis(
        id, kind, pos, false, false, null, null, null, null, if (kind == AxisKind.Value) Look.AUTO else null, null, null, true, "out", "nextTo",
        Look.AUTO, null, 0, "autoZero", null, null, null, null, 1.0,
    )

    fun side(p: Plan): String = when {
        p.vertical -> if (p.axis.position == "r") "r" else "l"
        else -> if (p.axis.position == "t") "t" else "b"
    }

    /** Eksen ölçeği ya da kategori sayısı. */
    fun prepare(p: Plan, rect: Box) {
        val groups = p.groups
        if (p.category) {
            p.count = categoryCount(groups)
            p.between = p.axis.crossBetween?.let { it == "between" } ?: !groups.all { it.kind == ChartKind.Area }
            val otherBetween = c.axes.values.firstOrNull { it.crossAxis == p.axis.id }?.crossBetween
            if (otherBetween != null) p.between = otherBetween == "between"
            return
        }
        var lo = Double.POSITIVE_INFINITY
        var hi = Double.NEGATIVE_INFINITY
        fun take(v: Double) { if (!v.isNaN() && v.isFinite()) { lo = min(lo, v); hi = max(hi, v) } }
        for (g in groups) {
            val xy = g.kind == ChartKind.Scatter || g.kind == ChartKind.Bubble
            val isX = xy && g.axisIds.getOrNull(0) == p.axis.id
            when {
                isX -> for (s in g.series) {
                    val xs = xValues(s)
                    xs.forEach { take(it) }
                }
                g.grouping == Grouping.PercentStacked -> { take(0.0); take(1.0); if (g.series.any { s -> s.values.any { it < 0 } }) take(-1.0) }
                g.grouping == Grouping.Stacked -> {
                    val n = g.series.maxOfOrNull { it.values.size } ?: 0
                    for (i in 0 until n) {
                        var pos = 0.0
                        var neg = 0.0
                        for (s in g.series) { val v = s.values.getOrNull(i) ?: continue; if (v.isNaN()) continue; if (v >= 0) pos += v else neg += v }
                        take(pos); take(neg)
                    }
                }
                else -> for (s in g.series) s.values.forEach { take(it) }
            }
        }
        if (lo == Double.POSITIVE_INFINITY) { lo = 0.0; hi = 1.0 }
        val st = p.st
        val len = if (p.vertical) rect.height else rect.width
        val per = if (p.vertical) lineHeight(st) * 1.25f else max(lineHeight(st) * 2.5f, textWidth("0000000", st) * 0.9f)
        val maxTicks = (len / per).toInt().coerceIn(2, 10)
        val percent = groups.any { it.grouping == Grouping.PercentStacked }
        p.scale = AxisScale.auto(lo, hi, maxTicks, p.axis.min, p.axis.max ?: if (percent && hi <= 1.0) 1.0 else null, p.axis.majorUnit, p.axis.logBase)
    }

    fun xValues(s: Series): DoubleArray {
        val n = s.values.size
        val nums = s.categoryNumbers
        if (nums != null && nums.any { !it.isNaN() } && s.categories == null) return DoubleArray(n) { nums.getOrNull(it) ?: Double.NaN }
        if (nums != null && s.categories != null && nums.all { !it.isNaN() }) return DoubleArray(n) { nums.getOrNull(it) ?: Double.NaN }
        return DoubleArray(n) { (it + 1).toDouble() }
    }

    fun measureLabels(p: Plan) {
        if (!p.visible) { p.labels = emptyList(); return }
        val g = p.groups.first()
        if (p.category) {
            val s = p.groups.flatMap { it.series }.firstOrNull() ?: return
            p.labels = (0 until p.count).map { categoryLabel(s, it, p.axis) }
            p.rotate = 0f
            p.skip = p.axis.labelSkip ?: 1
            if (!p.vertical && p.labels.isNotEmpty()) {
                val band = p.band() * p.skip
                val widest = p.labels.maxOf { blockSize(it, p.st).first }
                if (widest > band * 0.98f && p.axis.labelSkip == null) {
                    val wrapped = p.labels.map { wrap(it, p.st, band * 0.98f) }
                    val fits = widest <= band * 2.2f && wrapped.all { blockSize(it, p.st).first <= band * 0.98f }
                    if (fits || p.count <= 1) {
                        p.labels = wrapped
                    } else {
                        p.rotate = -45f
                        val step = lineHeight(p.st) * 1.45f
                        if (p.band() < step) p.skip = kotlin.math.ceil(step / p.band()).toInt()
                    }
                }
            } else if (p.vertical && p.labels.isNotEmpty()) {
                val step = lineHeight(p.st) * 1.05f
                if (p.band() < step && p.axis.labelSkip == null) p.skip = kotlin.math.ceil(step / p.band()).toInt()
            }
        } else {
            p.labels = p.scale.ticks().map { axisNumber(p.axis, it, g) }
        }
    }

    fun wrap(s: String, st: RunStyle, width: Float): String {
        val words = s.split(' ')
        if (words.size <= 1) return s
        val lines = ArrayList<String>()
        var cur = ""
        for (wd in words) {
            val next = if (cur.isEmpty()) wd else "$cur $wd"
            if (cur.isNotEmpty() && textWidth(next, st) > width) { lines.add(cur); cur = wd } else cur = next
        }
        if (cur.isNotEmpty()) lines.add(cur)
        return lines.joinToString("\n")
    }

    /** Eksenin plot dışında kapladığı yer: yazılar, çentikler ve eksen başlığı. */
    fun space(p: Plan): Float {
        var need = 0f
        if (p.visible && p.labels.isNotEmpty() && p.axis.labelPosition != "none") {
            val sizes = p.labels.map { blockSize(it, p.st) }
            need = if (p.vertical) sizes.maxOf { it.first } + 6f else {
                if (p.rotate != 0f) sizes.maxOf { it.first } * 0.72f + lineHeight(p.st) * 0.72f + 4f else sizes.maxOf { it.second } + 4f
            }
        }
        if (!p.axis.deleted && (p.axis.majorTick == "out" || p.axis.majorTick == "cross")) need += 3f
        p.axis.title?.let { t ->
            val ops = ArrayList<Op>()
            val size = axisTitleOps(t, p, ops)
            need += (if (p.vertical) size.first else size.second) + 6f
        }
        return need
    }

    /** Eksen başlığını (0,0) kutusuna çizer; dikey eksende yazı döndürülmüş olarak boyut döner. */
    fun axisTitleOps(t: Title, p: Plan, target: MutableList<Op>): Pair<Float, Float> {
        val maxW = if (p.vertical) h * 0.8f else w * 0.8f
        val ops = ArrayList<Op>()
        val (tw, th) = if (t.rich != null) richBlock(t.rich, t.textStyle, maxW, baseSize, true, ops) else {
            val st = style(t.textStyle, baseSize, true)
            val text = t.text ?: Txt.docs.chartTitle
            val (bw, bh) = blockSize(text, st)
            lines(ops, text, bw / 2, 0f, st, 0)
            bw to bh
        }
        val rot = t.rich?.kid("bodyPr")?.get("rot")?.parseFloatOrNull()?.div(60000f) ?: if (p.vertical) -90f else 0f
        return if (abs(rot) == 90f) {
            val tr = if (rot < 0) Affine.translate(0f, tw).concat(Affine.rotate(-90f)) else Affine.translate(th, 0f).concat(Affine.rotate(90f))
            target.add(Group(ops, tr))
            th to tw
        } else {
            target.add(Group(ops))
            tw to th
        }
    }

    fun gridlines(p: Plan) {
        val r = p.rect
        fun draw(look: Look?, values: List<Float>) {
            look ?: return
            val line = lineOf(look) { simpleLine(Argb.rgb(217, 217, 217), 0.75f) } ?: return
            val st = line.toStroke()
            for (v in values) {
                out.add(ShapeOp(if (p.vertical) PathData.line(r.left, v, r.right, v) else PathData.line(v, r.top, v, r.bottom), null, st))
            }
        }
        if (p.category) {
            val n = p.count
            val positions = if (p.between) (0..n).map { edge(p, it) } else (0 until n).map { p.cat(it.toFloat()) }
            draw(p.axis.majorGrid, positions)
        } else {
            val ticks = p.scale.ticks()
            draw(p.axis.majorGrid, ticks.map { p.pos(it) })
            p.axis.minorGrid?.let { mg ->
                val minor = ArrayList<Float>()
                for (k in 0 until ticks.size - 1) for (j in 1..4) minor.add(p.pos(ticks[k] + (ticks[k + 1] - ticks[k]) * j / 5))
                draw(mg, minor)
            }
        }
    }

    fun edge(p: Plan, i: Int): Float {
        val n = max(1, p.count)
        var f = i.toFloat() / n
        if (p.axis.reversed) f = 1f - f
        return if (p.vertical) p.rect.bottom - f * p.rect.height else p.rect.left + f * p.rect.width
    }

    /** Eksenin karşı eksen üzerindeki konumu (çizgisi ve "yanında" yazıları buraya). */
    fun crossing(p: Plan, plans: Map<Int, Plan>): Float {
        val other = plans[p.axis.crossAxis] ?: plans.values.firstOrNull { it !== p && it.vertical != p.vertical }
        val r = p.rect
        val atMin = if (p.vertical) r.left else r.bottom
        val atMax = if (p.vertical) r.right else r.top
        other ?: return if (side(p) == "r" || side(p) == "t") atMax else atMin
        if (other.category) {
            return when (p.axis.crosses) {
                "max" -> if (other.axis.reversed) atMin else atMax
                else -> if (p.axis.crossesAt != null) other.cat(p.axis.crossesAt.toFloat() - 1f) else if (other.axis.reversed) atMax else atMin
            }
        }
        val v = when {
            p.axis.crossesAt != null -> p.axis.crossesAt
            p.axis.crosses == "max" -> other.scale.max
            p.axis.crosses == "min" -> other.scale.min
            else -> if (other.scale.min <= 0.0 && other.scale.max >= 0.0) 0.0 else if (other.scale.max < 0.0) other.scale.max else other.scale.min
        }
        return other.pos(v.coerceIn(other.scale.min, other.scale.max))
    }

    fun axisLine(p: Plan, plans: Map<Int, Plan>) {
        if (p.axis.deleted) return
        val r = p.rect
        val at = crossing(p, plans)
        val line = lineOf(p.axis.look) { simpleLine(Argb.rgb(134, 134, 134), 0.75f) }
        if (line != null) {
            val st = line.toStroke()
            out.add(ShapeOp(if (p.vertical) PathData.line(at, r.top, at, r.bottom) else PathData.line(r.left, at, r.right, at), null, st))
            val tickLen = 4f
            val (a, b) = when (p.axis.majorTick) {
                "out" -> if (side(p) == "l" || side(p) == "b") -tickLen to 0f else 0f to tickLen
                "in" -> if (side(p) == "l" || side(p) == "b") 0f to tickLen else -tickLen to 0f
                "cross" -> -tickLen to tickLen
                else -> 0f to 0f
            }
            if (a != b) {
                val positions = if (p.category) (if (p.between) (0..p.count).map { edge(p, it) } else (0 until p.count).map { p.cat(it.toFloat()) }) else p.scale.ticks().map { p.pos(it) }
                val dir = if (p.vertical) 1f else -1f
                for (v in positions) {
                    out.add(ShapeOp(if (p.vertical) PathData.line(at + a * dir, v, at + b * dir, v) else PathData.line(v, at - a * dir, v, at - b * dir), null, st))
                }
            }
        }
        if (p.visible) {
            val labelAt = when (p.axis.labelPosition) {
                "low" -> if (p.vertical) (if (p.axis.reversed) r.right else r.left) else (if (p.axis.reversed) r.top else r.bottom)
                "high" -> if (p.vertical) r.right else r.top
                else -> at
            }
            val outward = when (p.axis.labelPosition) {
                "high" -> if (p.vertical) 1 else -1
                "low" -> if (p.vertical) -1 else 1
                else -> if (side(p) == "r") 1 else if (side(p) == "t") -1 else if (p.vertical) -1 else 1
            }
            val tickPad = if (p.axis.majorTick == "out" || p.axis.majorTick == "cross") 6f else 3f
            for ((i, s) in p.labels.withIndex()) {
                if (p.category && i % max(1, p.skip) != 0) continue
                val pos = if (p.category) p.cat(i.toFloat()) else p.pos(p.scale.ticks()[i])
                val (bw, bh) = blockSize(s, p.st)
                if (p.vertical) {
                    val x = if (outward < 0) labelAt - tickPad - bw else labelAt + tickPad
                    lines(out, s, if (outward < 0) x + bw else x, pos - bh / 2, p.st, if (outward < 0) 1 else -1)
                } else if (p.rotate != 0f) {
                    val ops = ArrayList<Op>()
                    text(ops, s.replace('\n', ' '), -blockSize(s.replace('\n', ' '), p.st).first, -lineHeight(p.st) / 2, p.st)
                    val y = if (outward > 0) labelAt + tickPad else labelAt - tickPad
                    out.add(Group(ops, Affine.translate(pos, y).concat(Affine.rotate(p.rotate))))
                } else {
                    val y = if (outward > 0) labelAt + tickPad - 2f else labelAt - tickPad + 2f - bh
                    lines(out, s, pos, y, p.st, 0)
                }
            }
        }
        p.axis.title?.let { t ->
            val ops = ArrayList<Op>()
            val (tw, th) = axisTitleOps(t, p, ops)
            val labelSpace = space(p) - (if (p.vertical) tw else th) - 6f
            val x: Float
            val y: Float
            if (p.vertical) {
                y = r.top + (r.height - th) / 2
                x = if (side(p) == "r") r.right + labelSpace + 4f else r.left - labelSpace - 4f - tw
            } else {
                x = r.left + (r.width - tw) / 2
                y = if (side(p) == "t") r.top - labelSpace - 4f - th else r.bottom + labelSpace + 4f
            }
            val box = t.layout?.let { layoutBox(it, Box(x, y, x + tw, y + th)) } ?: Box(x, y, x + tw, y + th)
            out.add(Group(ops, Affine.translate(box.left, box.top)))
        }
    }

    /** Değer eksenindeki taban (sütunların ve alanların başladığı yer). */
    fun base(yPlan: Plan): Double {
        val s = yPlan.scale
        if (s.logBase != null) return s.min
        return if (s.min <= 0.0 && s.max >= 0.0) 0.0 else if (s.max < 0.0) s.max else s.min
    }

    fun stackedValues(g: ChartGroup): Array<DoubleArray> {
        val n = g.series.maxOfOrNull { it.values.size } ?: 0
        return Array(g.series.size) { k -> DoubleArray(n) { i -> g.series[k].values.getOrNull(i) ?: Double.NaN } }.also { vals ->
            if (g.grouping == Grouping.PercentStacked) {
                for (i in 0 until n) {
                    var total = 0.0
                    for (k in vals.indices) if (!vals[k][i].isNaN()) total += abs(vals[k][i])
                    if (total > 0) for (k in vals.indices) if (!vals[k][i].isNaN()) vals[k][i] = vals[k][i] / total
                }
            }
        }
    }

    fun bars(g: ChartGroup, cat: Plan, valPlan: Plan, labels: MutableList<Op>) {
        val vals = stackedValues(g)
        val stacked = g.grouping == Grouping.Stacked || g.grouping == Grouping.PercentStacked
        val n = cat.count
        val slots = if (stacked) 1 else max(1, g.series.size)
        val band = cat.band()
        val gap = g.gapWidth / 100f
        val ov = (g.overlap / 100f).coerceIn(-1f, 1f)
        val barW = band / (slots - (slots - 1) * ov + gap)
        val clusterW = barW * (slots - (slots - 1) * ov)
        val base = base(valPlan)
        val posSum = DoubleArray(n)
        val negSum = DoubleArray(n)
        for ((k, s) in g.series.withIndex()) {
            val slot = if (stacked) 0 else k
            val ends = MutableList<Pair<Float, Double>?>(n) { null }
            for (i in 0 until min(n, vals[k].size)) {
                val v = vals[k][i]
                if (v.isNaN()) continue
                val from: Double
                val to: Double
                if (stacked) {
                    if (v >= 0) { from = posSum[i]; to = from + v; posSum[i] = to } else { from = negSum[i]; to = from + v; negSum[i] = to }
                } else { from = base; to = v }
                val center = cat.cat(i.toFloat())
                val dirSign = (if (cat.vertical) -1f else 1f) * (if (cat.axis.reversed) -1f else 1f)
                val start = center - dirSign * clusterW / 2
                val a0 = start + dirSign * slot * barW * (1 - ov)
                val a1 = a0 + dirSign * barW
                val v0 = valPlan.pos(from.coerceIn(valPlan.scale.min, valPlan.scale.max))
                val v1 = valPlan.pos(to.coerceIn(valPlan.scale.min, valPlan.scale.max))
                val box = if (cat.vertical) Box(min(v0, v1), min(a0, a1), max(v0, v1), max(a0, a1)) else Box(min(a0, a1), min(v0, v1), max(a0, a1), max(v0, v1))
                ends[i] = (a0 + a1) / 2 to to
                var fill = fillOf(g, s, i, n)
                if (s.invertIfNegative && v < 0 && s.points[i]?.fill == null) fill = FillSpec.Solid(Argb.WHITE)
                val line = lineOf(s.points[i] ?: s.look, null) ?: if (s.invertIfNegative && v < 0) simpleLine(seriesColor(g, s, i, n), 0.75f) else null
                shape(out, PathData.rect(box), fill, line, box)
                labelsFor(g, s, i)?.let { l ->
                    val txt = labelText(l, s, i, s.values[i], null, null)
                    val pos = l.position ?: if (stacked) "ctr" else "outEnd"
                    val up = to >= from
                    val (ax, ay, anchor) = if (!cat.vertical) {
                        val cx = (box.left + box.right) / 2
                        when (pos) {
                            "ctr" -> Triple(cx, (box.top + box.bottom) / 2, "ctr")
                            "inEnd" -> Triple(cx, if (up) box.top + 2f else box.bottom - 2f, if (up) "b" else "t")
                            "inBase" -> Triple(cx, if (up) box.bottom - 2f else box.top + 2f, if (up) "t" else "b")
                            else -> Triple(cx, if (up) box.top else box.bottom, if (up) "t" else "b")
                        }
                    } else {
                        val cy = (box.top + box.bottom) / 2
                        when (pos) {
                            "ctr" -> Triple((box.left + box.right) / 2, cy, "ctr")
                            "inEnd" -> Triple(if (up) box.right - 2f else box.left + 2f, cy, if (up) "l" else "r")
                            "inBase" -> Triple(if (up) box.left + 2f else box.right - 2f, cy, if (up) "r" else "l")
                            else -> Triple(if (up) box.right else box.left, cy, if (up) "r" else "l")
                        }
                    }
                    placeLabel(labels, l, txt, ax, ay, anchor, fieldsFor(l, s, i, s.values[i], null, null))
                }
            }
            if (s.errorBars.isNotEmpty()) errorBars(s, ends, valPlan, verticalValues = !cat.vertical, wantVertical = true)
        }
    }

    fun linesOf(g: ChartGroup, cat: Plan, valPlan: Plan, labels: MutableList<Op>) {
        val vals = stackedValues(g)
        val stacked = g.grouping == Grouping.Stacked || g.grouping == Grouping.PercentStacked
        val n = cat.count
        val cum = DoubleArray(n)
        val stock = g.kind == ChartKind.Stock
        val points = ArrayList<List<Pair<Float, Float>?>>()
        val ends = ArrayList<List<Pair<Float, Double>?>>()
        for (k in g.series.indices) {
            val pts = ArrayList<Pair<Float, Float>?>()
            val at = ArrayList<Pair<Float, Double>?>()
            for (i in 0 until n) {
                var v = vals[k].getOrNull(i) ?: Double.NaN
                if (v.isNaN() && c.blanksAsZero) v = 0.0
                if (v.isNaN()) { pts.add(null); at.add(null); continue }
                if (stacked) { cum[i] += v; v = cum[i] }
                val a = cat.cat(i.toFloat())
                val b = valPlan.pos(v.coerceIn(valPlan.scale.min, valPlan.scale.max))
                pts.add(if (cat.vertical) b to a else a to b)
                at.add(a to v)
            }
            points.add(pts)
            ends.add(at)
        }
        if (stock) stockExtras(g, cat, valPlan)
        for ((k, s) in g.series.withIndex()) {
            val color = seriesColor(g, s, null, 0)
            val auto: (() -> LineSpec?)? = if (stock) null else ({ simpleLine(color, 2.25f) })
            val line = lineOf(s.look, auto)
            if (line != null) polyline(points[k], s.smooth, line)
            if (s.errorBars.isNotEmpty()) errorBars(s, ends[k], valPlan, verticalValues = !cat.vertical, wantVertical = true)
            for ((i, pt) in points[k].withIndex()) {
                pt ?: continue
                markerFor(g, s, i)?.let { drawMarker(out, it, pt.first, pt.second) }
                labelsFor(g, s, i)?.let { l ->
                    val anchor = when (l.position) { "t" -> "t"; "b" -> "b"; "l" -> "l"; "ctr" -> "ctr"; else -> "r" }
                    placeLabel(labels, l, labelText(l, s, i, s.values.getOrElse(i) { Double.NaN }, null, null), pt.first, pt.second, anchor, fieldsFor(l, s, i, s.values.getOrElse(i) { Double.NaN }, null, null))
                }
            }
        }
    }

    fun stockExtras(g: ChartGroup, cat: Plan, valPlan: Plan) {
        val n = cat.count
        val hiLow = g.hiLowLines?.let { lineOf(it) { simpleLine(Argb.BLACK, 0.75f) } }
        if (hiLow != null) for (i in 0 until n) {
            var lo = Double.POSITIVE_INFINITY
            var hi = Double.NEGATIVE_INFINITY
            for (s in g.series) { val v = s.values.getOrNull(i) ?: continue; if (v.isNaN()) continue; lo = min(lo, v); hi = max(hi, v) }
            if (lo == Double.POSITIVE_INFINITY) continue
            val a = cat.cat(i.toFloat())
            out.add(ShapeOp(PathData.line(a, valPlan.pos(lo), a, valPlan.pos(hi)), null, hiLow.toStroke()))
        }
        val ud = g.upDownBars ?: return
        if (g.series.size < 4) return
        val open = g.series[0]
        val close = g.series[3]
        val bw = cat.band() * 0.4f
        for (i in 0 until n) {
            val o = open.values.getOrNull(i) ?: continue
            val cl = close.values.getOrNull(i) ?: continue
            if (o.isNaN() || cl.isNaN()) continue
            val up = cl >= o
            val look = if (up) ud.first else ud.second
            val a = cat.cat(i.toFloat())
            val y0 = valPlan.pos(o)
            val y1 = valPlan.pos(cl)
            val box = Box(a - bw / 2, min(y0, y1), a + bw / 2, max(y0, y1))
            val fill = look.fill?.takeUnless { it is FillSpec.None } ?: FillSpec.Solid(if (up) Argb.WHITE else Argb.BLACK)
            shape(out, PathData.rect(box), fill, lineOf(look) { simpleLine(Argb.BLACK, 0.75f) }, box)
        }
    }

    /**
     * Hata çubukları: her nokta için [at] konumu (değer eksenine dik konum) ve değer verilir; [valuePlan] çubuğun
     * yönündeki eksendir.
     */
    fun errorBars(s: Series, points: List<Pair<Float, Double>?>, valuePlan: Plan, verticalValues: Boolean, wantVertical: Boolean) {
        for (e in s.errorBars) {
            if (e.vertical != wantVertical) continue
            val line = lineOf(e.look) { simpleLine(Argb.rgb(89, 89, 89), 0.75f) } ?: continue
            val st = line.toStroke()
            val valid = s.values.filter { !it.isNaN() }
            val mean = if (valid.isEmpty()) 0.0 else valid.average()
            val sd = if (valid.size < 2) 0.0 else sqrt(valid.sumOf { (it - mean) * (it - mean) } / (valid.size - 1))
            for ((i, p) in points.withIndex()) {
                p ?: continue
                val v = p.second
                val (plus, minus) = when (e.valueType) {
                    "percentage" -> abs(v) * e.value / 100 to abs(v) * e.value / 100
                    "stdDev" -> sd * e.value to sd * e.value
                    "stdErr" -> sd / sqrt(max(1, valid.size).toDouble()) to sd / sqrt(max(1, valid.size).toDouble())
                    "cust" -> (e.plus?.getOrNull(i)?.takeIf { !it.isNaN() } ?: 0.0) to (e.minus?.getOrNull(i)?.takeIf { !it.isNaN() } ?: 0.0)
                    else -> e.value to e.value
                }
                val hi = if (e.type == "minus") v else v + plus
                val lo = if (e.type == "plus") v else v - minus
                val a = p.first
                val p0 = valuePlan.pos(lo.coerceIn(valuePlan.scale.min, valuePlan.scale.max))
                val p1 = valuePlan.pos(hi.coerceIn(valuePlan.scale.min, valuePlan.scale.max))
                val cap = 3f
                if (verticalValues) {
                    out.add(ShapeOp(PathData.line(a, p0, a, p1), null, st))
                    if (e.endCap) {
                        if (e.type != "plus") out.add(ShapeOp(PathData.line(a - cap, p0, a + cap, p0), null, st))
                        if (e.type != "minus") out.add(ShapeOp(PathData.line(a - cap, p1, a + cap, p1), null, st))
                    }
                } else {
                    out.add(ShapeOp(PathData.line(p0, a, p1, a), null, st))
                    if (e.endCap) {
                        if (e.type != "plus") out.add(ShapeOp(PathData.line(p0, a - cap, p0, a + cap), null, st))
                        if (e.type != "minus") out.add(ShapeOp(PathData.line(p1, a - cap, p1, a + cap), null, st))
                    }
                }
            }
        }
    }

    fun polyline(pts: List<Pair<Float, Float>?>, smooth: Boolean, line: LineSpec) {
        val runs = ArrayList<List<Pair<Float, Float>>>()
        var cur = ArrayList<Pair<Float, Float>>()
        for (p in pts) {
            if (p == null) { if (cur.isNotEmpty()) runs.add(cur); cur = ArrayList() } else cur.add(p)
        }
        if (cur.isNotEmpty()) runs.add(cur)
        val stroke = Stroke(line.width, line.color, line.dash, if (line.cap == LineCap.Butt) LineCap.Round else line.cap, LineJoin.Round)
        for (r in runs) {
            if (r.size < 2) continue
            out.add(ShapeOp(path(r, smooth), null, stroke))
        }
    }

    fun path(r: List<Pair<Float, Float>>, smooth: Boolean): PathData {
        val b = PathBuilder().moveTo(r[0].first, r[0].second)
        if (!smooth || r.size < 3) {
            for (k in 1 until r.size) b.lineTo(r[k].first, r[k].second)
        } else {
            for (k in 0 until r.size - 1) {
                val p0 = r[max(0, k - 1)]
                val p1 = r[k]
                val p2 = r[k + 1]
                val p3 = r[min(r.size - 1, k + 2)]
                val t = 1f / 6f
                b.cubicTo(
                    p1.first + (p2.first - p0.first) * t, p1.second + (p2.second - p0.second) * t,
                    p2.first - (p3.first - p1.first) * t, p2.second - (p3.second - p1.second) * t,
                    p2.first, p2.second,
                )
            }
        }
        return b.build()
    }

    fun areas(g: ChartGroup, cat: Plan, valPlan: Plan, labels: MutableList<Op>) {
        val vals = stackedValues(g)
        val stacked = g.grouping == Grouping.Stacked || g.grouping == Grouping.PercentStacked
        val n = cat.count
        if (n == 0) return
        val prev = DoubleArray(n) { base(valPlan) }
        val order = if (stacked) g.series.indices.toList() else g.series.indices.toList()
        for (k in order) {
            val s = g.series[k]
            val top = DoubleArray(n) { i ->
                val v = vals[k].getOrNull(i) ?: Double.NaN
                val vv = if (v.isNaN()) 0.0 else v
                if (stacked) prev[i] + vv else vv
            }
            val b = PathBuilder()
            fun pt(i: Int, v: Double): Pair<Float, Float> {
                val a = cat.cat(i.toFloat())
                val p = valPlan.pos(v.coerceIn(valPlan.scale.min, valPlan.scale.max))
                return if (cat.vertical) p to a else a to p
            }
            for (i in 0 until n) { val (x, y) = pt(i, top[i]); if (i == 0) b.moveTo(x, y) else b.lineTo(x, y) }
            for (i in n - 1 downTo 0) { val (x, y) = pt(i, if (stacked) prev[i] else base(valPlan)); b.lineTo(x, y) }
            b.close()
            val box = valPlan.rect
            shape(out, b.build(), fillOf(g, s, null, 0), lineOf(s.look, null), box)
            for (i in 0 until n) {
                labelsFor(g, s, i)?.let { l ->
                    val (x, y) = pt(i, (top[i] + (if (stacked) prev[i] else base(valPlan))) / 2)
                    placeLabel(labels, l, labelText(l, s, i, s.values.getOrElse(i) { Double.NaN }, null, null), x, y, "ctr", fieldsFor(l, s, i, s.values.getOrElse(i) { Double.NaN }, null, null))
                }
            }
            if (stacked) for (i in 0 until n) prev[i] = top[i]
        }
    }

    fun scatter(g: ChartGroup, xPlan: Plan, yPlan: Plan, labels: MutableList<Op>) {
        val bubble = g.kind == ChartKind.Bubble
        val maxSize = if (bubble) g.series.flatMap { s -> s.bubbleSizes?.toList().orEmpty() }.filter { !it.isNaN() }.maxOfOrNull { abs(it) } ?: 1.0 else 1.0
        val maxR = min(yPlan.rect.height, xPlan.rect.width) * 0.25f * g.bubbleScale / 100f / 2f
        for (s in g.series) {
            val xs = xValues(s)
            val pts = ArrayList<Pair<Float, Float>?>()
            for (i in s.values.indices) {
                val x = xs.getOrNull(i) ?: Double.NaN
                val y = s.values[i]
                if (x.isNaN() || y.isNaN()) { pts.add(null); continue }
                pts.add(xPlan.pos(x) to yPlan.pos(y))
            }
            val color = seriesColor(g, s, null, 0)
            if (bubble) {
                for ((i, p) in pts.withIndex()) {
                    p ?: continue
                    val size = s.bubbleSizes?.getOrNull(i)?.takeIf { !it.isNaN() && it > 0 } ?: continue
                    val r = (sqrt(size / maxSize) * maxR).toFloat().coerceAtLeast(1f)
                    val box = Box(p.first - r, p.second - r, p.first + r, p.second + r)
                    shape(out, PathData.ellipse(box), fillOf(g, s, i, s.values.size), lineOf(s.points[i] ?: s.look, null), box)
                    labelsFor(g, s, i)?.let { l -> placeLabel(labels, l, labelText(l, s, i, s.values[i], null, size), p.first, p.second, "ctr", fieldsFor(l, s, i, s.values[i], null, size)) }
                }
                continue
            }
            val style = g.scatterStyle
            val auto: (() -> LineSpec?)? = if (style == "marker" || style == "none") null else ({ simpleLine(color, 2.25f) })
            lineOf(s.look, auto)?.let { polyline(pts, s.smooth || style == "smooth" || style == "smoothMarker", it) }
            if (s.errorBars.isNotEmpty()) {
                val ys = s.values.indices.map { i -> val x = xs.getOrNull(i) ?: Double.NaN; if (x.isNaN() || s.values[i].isNaN()) null else xPlan.pos(x) to s.values[i] }
                val xsAt = s.values.indices.map { i -> val x = xs.getOrNull(i) ?: Double.NaN; if (x.isNaN() || s.values[i].isNaN()) null else yPlan.pos(s.values[i]) to x }
                errorBars(s, ys, yPlan, verticalValues = true, wantVertical = true)
                errorBars(s, xsAt, xPlan, verticalValues = false, wantVertical = false)
            }
            for ((i, p) in pts.withIndex()) {
                p ?: continue
                markerFor(g, s, i)?.let { drawMarker(out, it, p.first, p.second) }
                labelsFor(g, s, i)?.let { l ->
                    val anchor = when (l.position) { "t" -> "t"; "b" -> "b"; "l" -> "l"; "ctr" -> "ctr"; else -> "r" }
                    placeLabel(labels, l, labelText(l, s, i, s.values[i], null, null), p.first, p.second, anchor, fieldsFor(l, s, i, s.values[i], null, null))
                }
            }
        }
    }
}

private val MARKER_ONLY = setOf("marker", "none")
