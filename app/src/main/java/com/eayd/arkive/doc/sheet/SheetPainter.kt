package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.BreakKind
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.TextFrame
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.flow.render
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.FontFace
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Fill
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.LazyPages
import com.eayd.arkive.doc.page.LinearGradient
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.PatternFill
import com.eayd.arkive.doc.page.RadialGradient
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.page.TextOp
import com.eayd.arkive.i18n.AppLanguage
import com.eayd.arkive.i18n.Lang
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Çalışma kitabının sayfaları: her tablo sayfası satır bantlarına bölünür, bantlar görüntüleyicide boşluksuz alt
 * alta durur (Excel ekranı gibi). Sayfalar ilk istendiklerinde çizilir; boyutları baştan bilinir.
 */
class SheetPages(private val book: Workbook) : AbstractList<Page>(), LazyPages {

    private class Band(val sheet: Int, val r0: Int, val r1: Int, val header: Float, val width: Float, val height: Float)

    private val visible: List<Int> = book.sheets.indices.filter { !book.sheets[it].hidden }.ifEmpty { book.sheets.indices.toList() }
    private val layouts = HashMap<Int, SheetLayout>()
    private val painters = HashMap<Int, SheetPainter>()
    private val bands: List<Band>

    init {
        val out = ArrayList<Band>()
        val named = visible.size > 1
        for (s in visible) {
            val sheet = book.sheets[s]
            val header = if (named) HEADER else 0f
            val chart = sheet.chart
            if (chart != null) {
                val a = chart.anchor as Anchor.Absolute
                out.add(Band(s, 0, -1, header, a.width + 2 * CHART_MARGIN, header + a.height + 2 * CHART_MARGIN))
                continue
            }
            val layout = layout(s)
            val width = max(layout.width, MIN_WIDTH)
            if (layout.lastRow < 0) {
                out.add(Band(s, 0, -1, header, width, header + EMPTY_HEIGHT))
                continue
            }
            var r0 = 0
            var first = true
            while (r0 <= layout.lastRow) {
                var r1 = r0
                while (r1 < layout.lastRow && layout.y(r1 + 2) - layout.y(r0) <= BAND && r1 - r0 < 400) r1++
                val h = layout.y(r1 + 1) - layout.y(r0)
                val head = if (first) header else 0f
                out.add(Band(s, r0, r1, head, width, head + max(h, 1f)))
                first = false
                r0 = r1 + 1
            }
        }
        bands = out
    }

    private fun layout(s: Int): SheetLayout = synchronized(layouts) { layouts.getOrPut(s) { SheetLayout(book.sheets[s], book) } }

    private fun painter(s: Int): SheetPainter = synchronized(painters) { painters.getOrPut(s) { SheetPainter(layout(s), book) } }

    override val size: Int get() = bands.size

    override fun pageSize(index: Int): Pair<Float, Float> = bands[index].let { it.width to it.height }

    /** Sayfanın ait olduğu tablo sayfasının adı. */
    fun sheetName(index: Int): String = book.sheets[bands[index].sheet].name

    override fun get(index: Int): Page {
        val b = bands[index]
        val sheet = book.sheets[b.sheet]
        val ops = ArrayList<Op>()
        if (b.header > 0f) header(sheet, b.width, ops)
        val chart = sheet.chart
        if (chart != null) {
            val a = chart.anchor as Anchor.Absolute
            ops.add(Group(chart.draw(a.width, a.height), Affine.translate(CHART_MARGIN, b.header + CHART_MARGIN)))
        } else if (b.r1 < b.r0) {
            emptyGrid(sheet, b.width, b.header, ops)
        } else {
            val l = layout(b.sheet)
            val top = l.y(b.r0)
            val inner = painter(b.sheet).band(b.r0, b.r1)
            ops.add(Group(inner, Affine.translate(0f, b.header - top), PathData.rect(Box(0f, top, b.width, l.y(b.r1 + 1)))))
        }
        return Page(b.width, b.height, Group(ops))
    }

    /** Sayfa adı bandı: açık gri zemin, sekme rengi şeridi ve kalın ad. */
    private fun header(sheet: Sheet, width: Float, ops: MutableList<Op>) {
        ops.add(ShapeOp(PathData.rect(0f, 0f, width, HEADER), SolidFill(HEADER_BG)))
        sheet.tabColor?.let { ops.add(ShapeOp(PathData.rect(0f, 0f, 5f, HEADER), SolidFill(it))) }
        ops.add(ShapeOp(PathData.line(0f, HEADER - 0.5f, width, HEADER - 0.5f), null, Stroke(1f, HEADER_LINE)))
        val face = FontBook.current.resolve("Calibri", bold = true)
        val size = 11f
        val name = sheet.name.ifEmpty { " " }
        val baseline = (HEADER + (face.ascent - face.descent) * size) / 2
        ops.add(TextOp(12f, baseline, name, face, size, HEADER_INK, face.measure(name) * size))
    }

    /** Boş sayfa: birkaç satır ve sütunluk ızgara. */
    private fun emptyGrid(sheet: Sheet, width: Float, top: Float, ops: MutableList<Op>) {
        if (!sheet.showGrid) return
        val pb = PathBuilder()
        var x = sheet.defaultColumnWidth
        while (x < width) { pb.moveTo(x, top); pb.lineTo(x, top + EMPTY_HEIGHT); x += sheet.defaultColumnWidth }
        var y = top + sheet.defaultRowHeight
        while (y < top + EMPTY_HEIGHT) { pb.moveTo(0f, y); pb.lineTo(width, y); y += sheet.defaultRowHeight }
        ops.add(ShapeOp(pb.build(), null, Stroke(GRID_WIDTH, sheet.gridColor ?: GRID)))
    }

    companion object {
        const val HEADER = 24f
        private const val BAND = 900f
        private const val MIN_WIDTH = 120f
        private const val EMPTY_HEIGHT = 150f
        private const val CHART_MARGIN = 12f
        const val GRID = 0xFFDADCE0.toInt()
        const val GRID_WIDTH = 0.5f
        private const val HEADER_BG = 0xFFF1F3F4.toInt()
        private const val HEADER_LINE = 0xFFC8CACD.toInt()
        private const val HEADER_INK = 0xFF202124.toInt()
    }
}

/** Bir tablo sayfasının satır bandını çizer: ızgara, dolgular, yazılar, kenarlıklar, işaretler ve nesneler. */
internal class SheetPainter(private val l: SheetLayout, private val book: Workbook) {
    private val sheet = l.sheet
    private val looks = SheetLooks(l, book)
    private val objectCache = HashMap<Int, List<Op>>()
    private val faces = ConcurrentHashMap<CellFont, FontFace>()
    private val indentUnit = 3 * face(book.defaultFont).measure(" ") * book.defaultFont.size

    fun band(r0: Int, r1: Int): List<Op> {
        val fills = ArrayList<Op>()
        val texts = ArrayList<Op>()
        val marks = ArrayList<Op>()
        val spans = HashMap<Int, MutableList<FloatArray>>()
        val left = 0
        val right = l.lastCol
        columnFills(r0, r1, fills)
        for (r in r0..r1) {
            val h = l.y(r + 1) - l.y(r)
            if (h <= 0f) continue
            val row = sheet.row(r)
            if (row?.style != null) rowFill(r, row, fills)
            for (cell in row?.cells.orEmpty()) {
                if (cell.col > right) break
                val merge = l.mergeOf(r, cell.col)
                if (merge != null && (merge.r1 != r || merge.c1 != cell.col)) continue
                val look = looks.look(r, cell.col, row, cell)
                val rect = if (merge != null) Box(l.x(merge.c1), l.y(merge.r1), l.x(merge.c2 + 1), l.y(merge.r2 + 1)) else Box(l.x(cell.col), l.y(r), l.x(cell.col + 1), l.y(r + 1))
                if (rect.width <= 0f || rect.height <= 0f) continue
                fill(look, rect, fills, merge != null)
                looks.dataBar(r, cell.col)?.let { bar(it, rect, fills) }
                if (cell.value != null && !(look.hideValue)) text(r, cell, row!!, look, rect, merge, texts, spans)
                looks.icon(r, cell.col)?.let { icon(it, rect, marks) }
                if (CellRange.key(r, cell.col) in sheet.comments) commentMark(rect, marks)
            }
            looks.extraFills(r, row, fills) { c -> l.mergeOf(r, c) }
        }
        for (m in l.merges) {
            if (m.r1 >= r0 || m.r2 < r0) continue
            val row = sheet.row(m.r1)
            val cell = row?.cell(m.c1)
            val look = looks.look(m.r1, m.c1, row, cell)
            val rect = Box(l.x(m.c1), l.y(m.r1), l.x(m.c2 + 1), l.y(m.r2 + 1))
            fill(look, rect, fills, true)
            if (cell?.value != null) text(m.r1, cell, row, look, rect, m, texts, spans)
        }
        for (s in sheet.sparklines) if (s.row in r0..r1) sparkline(s, marks)
        val ops = ArrayList<Op>()
        if (sheet.showGrid) grid(r0, r1, left, right, spans, ops)
        ops.addAll(fills)
        ops.addAll(texts)
        borders(r0, r1, ops)
        ops.addAll(marks)
        objects(r0, r1, ops)
        return ops
    }

    private fun face(f: CellFont): FontFace = faces.getOrPut(f) { FontBook.current.resolve(f.name, f.bold, f.italic) }

    /** Sütun biçimlerinin dolgusu (hücresi olmayan yerler için); satır ve hücre dolguları üstüne çizilir. */
    private fun columnFills(r0: Int, r1: Int, out: MutableList<Op>) {
        for (info in l.styledColumns) {
            val st = book.style(info.style ?: continue)
            val f = st.fill ?: continue
            val c2 = min(info.last, l.lastCol)
            if (info.first > c2) continue
            out.add(ShapeOp(PathData.rect(Box(l.x(info.first), l.y(r0), l.x(c2 + 1), l.y(r1 + 1))), paint(f, Box(l.x(info.first), l.y(r0), l.x(c2 + 1), l.y(r1 + 1)))))
        }
    }

    private fun rowFill(r: Int, row: Row, out: MutableList<Op>) {
        val st = book.style(row.style ?: return)
        val box = Box(0f, l.y(r), l.width, l.y(r + 1))
        val f = st.fill
        if (f != null) out.add(ShapeOp(PathData.rect(box), paint(f, box)))
        else if (l.styledColumns.isNotEmpty()) out.add(ShapeOp(PathData.rect(box), SolidFill(Argb.WHITE)))
    }

    private fun fill(look: Look, rect: Box, out: MutableList<Op>, merged: Boolean) {
        val f = look.fill
        when {
            f != null -> out.add(ShapeOp(PathData.rect(rect), paint(f, rect)))
            merged || look.coversBackground -> out.add(ShapeOp(PathData.rect(rect), SolidFill(Argb.WHITE)))
        }
    }

    /** Dolgu boyası: düz, desen (8x8 piksel) ya da geçiş. */
    fun paint(f: CellFill, rect: Box): Fill = when (f) {
        is CellFill.Solid -> SolidFill(f.color)
        is CellFill.Pattern -> {
            val bits = PATTERNS[f.pattern]
            if (bits == null) SolidFill(f.fg) else PatternFill(f.fg, f.bg ?: Argb.WHITE, bits, 0.75f)
        }
        is CellFill.Gradient -> {
            val stops = f.stops.sortedBy { it.first }
            val colors = stops.map { it.second }.toIntArray()
            val pos = stops.map { it.first.coerceIn(0f, 1f) }.toFloatArray()
            val p = f.path
            if (p != null) {
                val cx = rect.left + rect.width * (p[0] + (1 - p[2])) / 2
                val cy = rect.top + rect.height * (p[1] + (1 - p[3])) / 2
                RadialGradient(cx, cy, rect.width, rect.height, colors, pos)
            } else {
                val a = Math.toRadians(f.angle.toDouble())
                val dx = cos(a).toFloat()
                val dy = sin(a).toFloat()
                val half = (abs(dx) * rect.width + abs(dy) * rect.height) / 2
                LinearGradient(rect.centerX - dx * half, rect.centerY - dy * half, rect.centerX + dx * half, rect.centerY + dy * half, colors, pos)
            }
        }
    }

    /**
     * Izgara çizgileri: birleştirmelerin içinde ve taşan yazının altında çizilmez. Gizli sütun ve satırların çizgisi
     * tek kez çizilir.
     */
    private fun grid(r0: Int, r1: Int, c0: Int, c1: Int, spans: Map<Int, List<FloatArray>>, out: MutableList<Op>) {
        val pb = PathBuilder()
        val top = l.y(r0)
        val bottom = l.y(r1 + 1)
        for (c in c0..c1 + 1) {
            val x = l.x(c)
            if (c > c0 && x == l.x(c - 1)) continue
            var start = -1f
            for (r in r0..r1) {
                val y0 = l.y(r)
                val y1 = l.y(r + 1)
                if (y1 <= y0) continue
                val hidden = (c > 0 && c <= l.lastCol && l.mergeOf(r, c)?.let { it.c1 < c } == true) ||
                    spans[r]?.any { x > it[0] + 0.01f && x < it[1] - 0.01f } == true
                if (hidden) {
                    if (start >= 0f) { pb.moveTo(x, start); pb.lineTo(x, y0); start = -1f }
                } else if (start < 0f) start = y0
            }
            if (start >= 0f) { pb.moveTo(x, start); pb.lineTo(x, bottom) }
        }
        for (r in r0..r1 + 1) {
            val y = l.y(r)
            if (r > r0 && y == l.y(r - 1)) continue
            val merges = if (r > 0) l.mergesIn(r).filter { it.r1 < r } else emptyList()
            if (merges.isEmpty()) { pb.moveTo(l.x(c0), y); pb.lineTo(l.x(c1 + 1), y); continue }
            var x0 = l.x(c0)
            for (m in merges.sortedBy { it.c1 }) {
                val mx0 = l.x(m.c1)
                if (mx0 > x0) { pb.moveTo(x0, y); pb.lineTo(mx0, y) }
                x0 = max(x0, l.x(m.c2 + 1))
            }
            if (x0 < l.x(c1 + 1)) { pb.moveTo(x0, y); pb.lineTo(l.x(c1 + 1), y) }
        }
        if (top < bottom) out.add(ShapeOp(pb.build(), null, Stroke(SheetPages.GRID_WIDTH, sheet.gridColor ?: SheetPages.GRID)))
    }

    /** Hücre yazısı: biçimlenmiş değer, hizalama, taşma, kaydırma, döndürme, sığdırma. */
    private fun text(r: Int, cell: Cell, row: Row, look: Look, rect: Box, merge: CellRange?, out: MutableList<Op>, spans: MutableMap<Int, MutableList<FloatArray>>) {
        val st = look.style
        val value = cell.value ?: return
        if (value == 0.0 && !sheet.showZeros) return
        val fixed = cell.text?.takeIf { (value is Double || value is Boolean) && look.format == look.style.format }
        val shown = fixed?.let { Shown(it, null) } ?: display(value, look) ?: return
        val color = shown.color ?: look.font.color ?: Argb.BLACK
        val number = value is Double
        val align = when (st.hAlign) {
            HAlign.General -> when (value) {
                is Double -> if (st.rtl) HAlign.Left else HAlign.Right
                is Boolean, is CellError -> HAlign.Center
                else -> if (st.rtl || sheet.rightToLeft && shown.text.any { it.code in 0x590..0x8FF }) HAlign.Right else HAlign.Left
            }
            else -> st.hAlign
        }
        val font = look.font
        if (st.rotation != 0) return rotated(shown.text, font, color, st, align, rect, out)
        val multiline = st.wrap || align == HAlign.Justify || align == HAlign.Distributed || st.vAlign == VAlign.Justify || st.vAlign == VAlign.Distributed
        val runs = segments(shown, value, font, color, keepBreaks = multiline)
        if (multiline) return wrapped(runs, st, align, rect, out)
        var size = 1f
        var width = runs.sumOf { it.width.toDouble() }.toFloat()
        val indent = st.indent * indentUnit
        val avail = rect.width - 2 * SheetLayout.PAD - (if (align == HAlign.Left || align == HAlign.Right) indent else 0f)
        var segs = runs
        if ((st.shrink || number && width <= avail * HINT_SLACK) && width > avail && avail > 0f) {
            size = (avail / width).coerceAtLeast(0.1f)
            width *= size
        } else if (number && width > avail) {
            val fitted = fitNumber(value as Double, look, avail, font, color)
            segs = fitted
            width = fitted.sumOf { it.width.toDouble() }.toFloat()
        } else if (align == HAlign.Fill && width > 0f) {
            val n = max(1, floor(avail / width).toInt()).coerceAtMost(500)
            segs = List(n) { runs }.flatten()
            width *= n
        }
        var extentL = rect.left
        var extentR = rect.right
        if (!number && merge == null && width > avail && align != HAlign.Fill) {
            val need = width - avail
            when (align) {
                HAlign.Right -> extentL = overflow(r, cell.col, row, -1, need)
                HAlign.Center, HAlign.CenterAcross -> {
                    extentL = overflow(r, cell.col, row, -1, need / 2)
                    extentR = overflow(r, cell.col, row, 1, need / 2)
                }
                else -> extentR = overflow(r, cell.col, row, 1, need)
            }
        }
        if (align == HAlign.CenterAcross && merge == null) extentR = max(extentR, centerAcross(r, cell.col, row))
        if (extentL < rect.left || extentR > rect.right) spans.getOrPut(r) { ArrayList() }.add(floatArrayOf(extentL, extentR))
        val x = when (align) {
            HAlign.Right -> extentR - SheetLayout.PAD - indent - width
            HAlign.Center -> (rect.left + rect.right - width) / 2
            HAlign.CenterAcross -> (extentL + extentR - width) / 2
            else -> extentL + SheetLayout.PAD + if (align == HAlign.Left) indent else 0f
        }
        val maxAscent = segs.maxOfOrNull { it.face.ascent * it.size } ?: 0f
        val maxDescent = segs.maxOfOrNull { it.face.descent * it.size } ?: 0f
        val asc = maxAscent * size
        val desc = maxDescent * size
        val baseline = when (st.vAlign) {
            VAlign.Top -> rect.top + SheetLayout.PAD_Y + asc
            VAlign.Center -> (rect.top + rect.bottom + asc - desc) / 2
            else -> rect.bottom - SheetLayout.PAD_Y - desc
        }
        val ops = ArrayList<Op>()
        var cx = x
        for (s in segs) {
            val sz = s.size * size
            val w = s.width * size
            ops.add(TextOp(cx, baseline - s.raise * size, s.text, s.face, sz, s.color, w))
            if (s.underline != Underline.None) {
                val y = baseline + sz * 0.12f
                ops.add(ShapeOp(PathData.line(cx, y, cx + w, y), null, Stroke(max(0.5f, sz * 0.06f), s.color)))
                if (s.underline == Underline.Double) ops.add(ShapeOp(PathData.line(cx, y + sz * 0.1f, cx + w, y + sz * 0.1f), null, Stroke(max(0.5f, sz * 0.06f), s.color)))
            }
            if (s.strike) {
                val y = baseline - sz * 0.28f
                ops.add(ShapeOp(PathData.line(cx, y, cx + w, y), null, Stroke(max(0.5f, sz * 0.06f), s.color)))
            }
            cx += w
        }
        val clip = Box(extentL, rect.top, extentR, rect.bottom)
        out.add(Group(ops, null, PathData.rect(clip)))
    }

    /** Taşma: [dir] yönündeki boş komşu hücreler boyunca [need] kadar genişler; dolu hücrede ya da birleştirmede durur. */
    private fun overflow(r: Int, c: Int, row: Row, dir: Int, need: Float): Float {
        var got = 0f
        var k = c + dir
        var edge = if (dir > 0) l.x(c + 1) else l.x(c)
        while (got < need && k in 0..l.lastCol + 200) {
            val other = row.cell(k)
            if (other?.value != null || other?.formula != null || l.mergeOf(r, k) != null) break
            val w = if (k <= l.lastCol) l.x(k + 1) - l.x(k) else sheet.defaultColumnWidth
            got += w
            edge = if (dir > 0) edge + w else edge - w
            if (k > l.lastCol) break
            k += dir
        }
        return edge
    }

    /** "Seçim boyunca ortala": sağdaki boş ve aynı hizalamalı hücrelerin sağ kenarı. */
    private fun centerAcross(r: Int, c: Int, row: Row): Float {
        var k = c + 1
        while (k <= l.lastCol) {
            val other = row.cell(k) ?: break
            if (other.value != null || book.style(other.style).hAlign != HAlign.CenterAcross) break
            k++
        }
        return l.x(k)
    }

    /** Yazı parçası: tek yazı tipi ve renkte. */
    private class Seg(val text: String, val face: FontFace, val size: Float, val color: Int, val underline: Underline, val strike: Boolean, val raise: Float) {
        val width: Float = face.measure(text) * size
    }

    private fun seg(text: String, f: CellFont, color: Int): Seg {
        val small = f.vertAlign != VertAlign.Baseline
        val size = if (small) f.size * 0.65f else f.size
        val raise = when (f.vertAlign) { VertAlign.Super -> f.size * 0.33f; VertAlign.Sub -> -f.size * 0.12f; else -> 0f }
        return Seg(text, face(f), size, color, f.underline, f.strike, raise)
    }

    /** Yazı parçaları; kaydırılmayan hücrede satır sonları atılır (Excel tek satır gösterir). */
    private fun segments(shown: Shown, value: Any, font: CellFont, color: Int, keepBreaks: Boolean): List<Seg> {
        fun clean(t: String) = if (keepBreaks) t.replace("\r\n", "\n").replace('\r', '\n') else t.replace("\r", "").replace("\n", "")
        if (value is RichText && shown.rich) {
            return value.runs.filter { it.first.isNotEmpty() }.map { (t, f) ->
                val ff = f ?: font
                seg(clean(t), ff, if (f?.color != null) f.color else color)
            }
        }
        return listOf(seg(clean(shown.text), font, color))
    }

    /** Sığmayan sayı: "Genel" biçimde basamak azaltılır, diğerlerinde "#" ile doldurulur. */
    private fun fitNumber(v: Double, look: Look, avail: Float, font: CellFont, color: Int): List<Seg> {
        val f = face(font)
        if (look.format == null || look.format.equals("General", ignoreCase = true)) {
            for (digits in 9 downTo 1) {
                val t = NumberFormat.generalDigits(v, digits)
                if (f.measure(t) * font.size <= avail) return listOf(seg(t, font, color))
            }
        }
        val hash = f.measure("#") * font.size
        val n = if (hash > 0f) max(1, (avail / hash).toInt()) else 1
        return listOf(seg("#".repeat(n.coerceAtMost(255)), font, color))
    }

    /** Kaydırılan (birden çok satır) yazı: akış motoruyla, hizalamaya göre. */
    private fun wrapped(runs: List<Seg>, st: CellStyle, align: HAlign, rect: Box, out: MutableList<Op>) {
        val inlines = ArrayList<Inline>()
        for (s in runs) {
            val rs = RunStyle(s.face, s.size, s.color, underline = s.underline, strike = s.strike)
            for ((k, part) in s.text.split('\n').withIndex()) {
                if (k > 0) inlines.add(BreakInline(BreakKind.Line, rs))
                if (part.isNotEmpty()) inlines.add(TextInline(part, rs))
            }
        }
        val pa = when (align) {
            HAlign.Center, HAlign.CenterAcross -> Align.Center
            HAlign.Right -> Align.Right
            HAlign.Justify -> Align.Justify
            HAlign.Distributed -> Align.Distribute
            else -> Align.Left
        }
        val indent = st.indent * indentUnit
        val p = Paragraph(inlines, ParaStyle(pa, indentLeft = if (pa == Align.Left) indent else 0f, indentRight = if (pa == Align.Right) indent else 0f), RunStyle(runs.firstOrNull()?.face ?: face(book.defaultFont), runs.firstOrNull()?.size ?: 11f))
        val va = when (st.vAlign) { VAlign.Top, VAlign.Justify, VAlign.Distributed -> PosAlign.Top; VAlign.Center -> PosAlign.Center; else -> PosAlign.Bottom }
        val frame = TextFrame(listOf(p), SheetLayout.PAD, SheetLayout.PAD_Y, SheetLayout.PAD, SheetLayout.PAD_Y, va)
        out.add(Group(frame.render(rect.width, rect.height), Affine.translate(rect.left, rect.top), PathData.rect(rect.offset(-rect.left, -rect.top))))
    }

    /** Döndürülmüş yazı: açı saat yönü tersine; 255 harfler alt alta. Hücre içine hizalanır, dikeyde kırpılır. */
    private fun rotated(text: String, font: CellFont, color: Int, st: CellStyle, align: HAlign, rect: Box, out: MutableList<Op>) {
        val f = face(font)
        val size = font.size
        val lh = f.lineHeight * size
        val ops = ArrayList<Op>()
        if (st.rotation == 255) {
            val chars = text.codePoints().toArray().map { String(Character.toChars(it)) }
            val total = chars.size * lh
            var y = when (st.vAlign) {
                VAlign.Top -> rect.top + SheetLayout.PAD_Y
                VAlign.Center -> (rect.top + rect.bottom - total) / 2
                else -> rect.bottom - SheetLayout.PAD_Y - total
            }
            for (ch in chars) {
                val w = f.measure(ch) * size
                ops.add(TextOp((rect.left + rect.right - w) / 2, y + f.ascent * size, ch, f, size, color, w))
                y += lh
            }
            out.add(Group(ops, null, PathData.rect(rect)))
            return
        }
        val deg = if (st.rotation > 90) -(st.rotation - 90) else st.rotation
        val w = f.measure(text) * size
        val rad = Math.toRadians(deg.toDouble())
        val bw = (w * abs(cos(rad)) + lh * abs(sin(rad))).toFloat()
        val bh = (w * abs(sin(rad)) + lh * abs(cos(rad))).toFloat()
        val cx = when (align) {
            HAlign.Left -> rect.left + SheetLayout.PAD + bw / 2
            HAlign.Center, HAlign.CenterAcross -> rect.centerX
            HAlign.Right -> rect.right - SheetLayout.PAD - bw / 2
            else -> if (deg > 0) rect.right - SheetLayout.PAD - bw / 2 else rect.left + SheetLayout.PAD + bw / 2
        }
        val cy = when (st.vAlign) {
            VAlign.Top -> rect.top + SheetLayout.PAD_Y + bh / 2
            VAlign.Center -> rect.centerY
            else -> rect.bottom - SheetLayout.PAD_Y - bh / 2
        }
        val baseline = (f.ascent - f.descent) * size / 2
        ops.add(TextOp(-w / 2, baseline, text, f, size, color, w))
        val t = Affine.translate(cx, cy).concat(Affine.rotate(-deg.toFloat()))
        out.add(Group(listOf(Group(ops, t)), null, PathData.rect(Box(rect.left - bw, rect.top, rect.right + bw, rect.bottom))))
    }

    /** Görünen yazı ve biçimin rengi; gizlenen sıfırlar ve ";;;" biçimi için null. */
    private class Shown(val text: String, val color: Int?, val rich: Boolean = false)

    private fun display(value: Any, look: Look): Shown? = when (value) {
        is Double -> {
            if (value == 0.0 && !sheet.showZeros) null
            else NumberFormat.format(value, look.format, book.date1904).let { Shown(it.text, it.color) }
        }
        is String -> NumberFormat.formatText(value, look.format).let { Shown(it.text, it.color) }
        is RichText -> {
            val f = NumberFormat.formatText(value.text, look.format)
            if (f.text == value.text) Shown(value.text, f.color, rich = true) else Shown(f.text, f.color)
        }
        is Boolean -> Shown(if (Lang.app == AppLanguage.Turkish) (if (value) "DOĞRU" else "YANLIŞ") else (if (value) "TRUE" else "FALSE"), null)
        is CellError -> Shown(value.code, null)
        else -> null
    }.takeIf { it == null || it.text.isNotEmpty() }

    /** Kenarlıklar: komşu hücrelerin ortak kenarında ağır olan çizilir; hücrenin kendi kenarlığı tablo stilinden önce gelir. */
    private fun borders(r0: Int, r1: Int, out: MutableList<Op>) {
        val edges = HashMap<Long, Edge>()
        fun put(key: Long, e: Edge?) {
            e ?: return
            val old = edges[key]
            if (old == null || e.kind.weight > old.kind.weight) edges[key] = e
        }
        fun hKey(r: Int, c: Int) = (r.toLong() shl 21) or (c.toLong() shl 1)
        fun vKey(r: Int, c: Int) = (r.toLong() shl 21) or (c.toLong() shl 1) or 1L
        val diagonals = ArrayList<Pair<Box, CellBorders>>()
        fun addCell(r: Int, c: Int, b: CellBorders) {
            val m = l.mergeOf(r, c)
            if (m == null || r == m.r1) put(hKey(r, c), b.top)
            if (m == null || r == m.r2) put(hKey(r + 1, c), b.bottom)
            if (m == null || c == m.c1) put(vKey(r, c), b.left)
            if (m == null || c == m.c2) put(vKey(r, c + 1), b.right)
            if (b.diagonalUp != null || b.diagonalDown != null) {
                val box = if (m != null) Box(l.x(m.c1), l.y(m.r1), l.x(m.c2 + 1), l.y(m.r2 + 1)) else Box(l.x(c), l.y(r), l.x(c + 1), l.y(r + 1))
                if (m == null || (r == m.r1 && c == m.c1)) diagonals.add(box to b)
            }
        }
        val from = max(0, r0 - 1)
        val to = min(l.lastRow, r1 + 1)
        looks.tableBorders(from, to) { r, c, b -> addCell(r, c, b) }
        val tableEdges = HashMap(edges)
        edges.clear()
        for (r in from..to) {
            val row = sheet.row(r)
            val rowStyle = row?.style?.let { book.style(it).borders }
            if (rowStyle != null) for (c in 0..l.lastCol) if (row.cell(c) == null) addCell(r, c, rowStyle)
            for (info in l.styledColumns) {
                val b = book.style(info.style ?: continue).borders ?: continue
                for (c in info.first..min(info.last, l.lastCol)) if (row?.cell(c) == null && row?.style == null) addCell(r, c, b)
            }
            for (cell in row?.cells.orEmpty()) {
                if (cell.col > l.lastCol) break
                val b = looks.borders(r, cell.col, row!!, cell) ?: continue
                addCell(r, cell.col, b)
            }
        }
        for ((k, e) in tableEdges) if (k !in edges) edges[k] = e
        val byStyle = HashMap<Pair<LineKind, Int>, PathBuilder>()
        for ((key, e) in edges) {
            val r = (key ushr 21).toInt()
            val c = ((key ushr 1) and 0xFFFFF).toInt()
            val vertical = key and 1L == 1L
            if (vertical) {
                if (r < r0 || r > r1) continue
                val x = l.x(c)
                val y0 = l.y(r)
                val y1 = l.y(r + 1)
                if (y1 <= y0) continue
                line(byStyle, e, x, y0, x, y1, true)
            } else {
                if (r < r0 || r > r1 + 1) continue
                val y = l.y(r)
                val x0 = l.x(c)
                val x1 = l.x(c + 1)
                if (x1 <= x0) continue
                line(byStyle, e, x0, y, x1, y, false)
            }
        }
        for ((key, pb) in byStyle) out.add(ShapeOp(pb.build(), null, stroke(key.first, key.second)))
        for ((box, b) in diagonals) {
            if (box.bottom < l.y(r0) || box.top > l.y(r1 + 1)) continue
            b.diagonalDown?.let { out.add(ShapeOp(PathData.line(box.left, box.top, box.right, box.bottom), null, stroke(it.kind, it.color))) }
            b.diagonalUp?.let { out.add(ShapeOp(PathData.line(box.left, box.bottom, box.right, box.top), null, stroke(it.kind, it.color))) }
        }
    }

    private fun line(byStyle: HashMap<Pair<LineKind, Int>, PathBuilder>, e: Edge, x0: Float, y0: Float, x1: Float, y1: Float, vertical: Boolean) {
        val pb = byStyle.getOrPut(e.kind to e.color) { PathBuilder() }
        if (e.kind == LineKind.Double) {
            val d = 0.75f
            if (vertical) {
                pb.moveTo(x0 - d, y0); pb.lineTo(x1 - d, y1); pb.moveTo(x0 + d, y0); pb.lineTo(x1 + d, y1)
            } else {
                pb.moveTo(x0, y0 - d); pb.lineTo(x1, y1 - d); pb.moveTo(x0, y0 + d); pb.lineTo(x1, y1 + d)
            }
        } else {
            pb.moveTo(x0, y0); pb.lineTo(x1, y1)
        }
    }

    private fun stroke(kind: LineKind, color: Int): Stroke {
        val u = 0.75f
        return when (kind) {
            LineKind.Hair -> Stroke(0.5f, color, floatArrayOf(u, u))
            LineKind.Dotted -> Stroke(u, color, floatArrayOf(u, u))
            LineKind.Dashed -> Stroke(u, color, floatArrayOf(3 * u, u))
            LineKind.DashDot -> Stroke(u, color, floatArrayOf(9 * u, 3 * u, 3 * u, 3 * u))
            LineKind.DashDotDot -> Stroke(u, color, floatArrayOf(9 * u, 3 * u, 3 * u, 3 * u, 3 * u, 3 * u))
            LineKind.Thin -> Stroke(u, color)
            LineKind.Medium -> Stroke(2 * u, color)
            LineKind.Thick -> Stroke(3 * u, color)
            LineKind.MediumDashed -> Stroke(2 * u, color, floatArrayOf(9 * u, 3 * u))
            LineKind.MediumDashDot -> Stroke(2 * u, color, floatArrayOf(9 * u, 3 * u, 3 * u, 3 * u))
            LineKind.MediumDashDotDot -> Stroke(2 * u, color, floatArrayOf(9 * u, 3 * u, 3 * u, 3 * u, 3 * u, 3 * u))
            LineKind.SlantDashDot -> Stroke(2 * u, color, floatArrayOf(11 * u, u, 5 * u, u))
            LineKind.Double -> Stroke(u, color)
        }
    }

    /** Yorum imi: hücrenin sağ üst köşesinde küçük kırmızı üçgen. */
    private fun commentMark(rect: Box, out: MutableList<Op>) {
        val s = min(5f, min(rect.width, rect.height) / 2)
        val path = PathBuilder().moveTo(rect.right - s, rect.top).lineTo(rect.right, rect.top).lineTo(rect.right, rect.top + s).close().build()
        out.add(ShapeOp(path, SolidFill(0xFFD93025.toInt())))
    }

    /** Veri çubuğu: değerin oranında, geçişli ya da düz; eksi değerler eksenin solunda. */
    private fun bar(b: BarLook, rect: Box, out: MutableList<Op>) {
        val inner = Box(rect.left + 1.5f, rect.top + 1.5f, rect.right - 1.5f, rect.bottom - 1.5f)
        if (inner.width <= 0f || inner.height <= 0f) return
        val x0 = inner.left + inner.width * b.from
        val x1 = inner.left + inner.width * b.to
        val box = Box(min(x0, x1), inner.top, max(x0, x1), inner.bottom)
        if (box.width <= 0f) return
        val fill: Fill = if (b.gradient) {
            val end = SheetColors.mix(b.color, Argb.WHITE, 0.9f)
            if (b.to >= b.from) LinearGradient(box.left, 0f, box.right, 0f, intArrayOf(b.color, end), floatArrayOf(0f, 1f))
            else LinearGradient(box.right, 0f, box.left, 0f, intArrayOf(b.color, end), floatArrayOf(0f, 1f))
        } else SolidFill(b.color)
        out.add(ShapeOp(PathData.rect(box), fill, b.border?.let { Stroke(0.75f, it) }))
        if (b.axis != null) {
            val ax = inner.left + inner.width * b.axis
            out.add(ShapeOp(PathData.line(ax, inner.top, ax, inner.bottom), null, Stroke(0.75f, Argb.BLACK, floatArrayOf(1.5f, 1.5f))))
        }
    }

    private fun icon(i: IconLook, rect: Box, out: MutableList<Op>) {
        val s = min(rect.height - 2f, 12f)
        if (s <= 2f) return
        val box = Box(rect.left + 2f, rect.bottom - 1.5f - s, rect.left + 2f + s, rect.bottom - 1.5f)
        out.addAll(SheetIcons.draw(i.set, i.index, box))
    }

    /** Mini grafik: hücre içinde çizgi, sütun ya da kazanç/kayıp. */
    private fun sparkline(s: Sparkline, out: MutableList<Op>) {
        val values = looks.sparkValues(s)
        if (values.isEmpty()) return
        val rect = Box(l.x(s.col), l.y(s.row), l.x(s.col + 1), l.y(s.row + 1))
        out.addAll(Sparklines.draw(s.group, values, Box(rect.left + 2f, rect.top + 2f, rect.right - 2f, rect.bottom - 2f)))
    }

    /** Bandla kesişen çizim nesneleri; her nesne bir kez çizilip saklanır. */
    private fun objects(r0: Int, r1: Int, out: MutableList<Op>) {
        val top = l.y(r0)
        val bottom = l.y(r1 + 1)
        for ((i, o) in sheet.objects.withIndex()) {
            val box = anchorBox(o.anchor)
            if (box.width <= 0f || box.height <= 0f || box.bottom < top || box.top > bottom) continue
            o.callout?.let { callout(it, box, out) }
            val ops = synchronized(objectCache) { objectCache.getOrPut(i) { o.draw(box.width, box.height) } }
            if (ops.isNotEmpty()) out.add(Group(ops, Affine.translate(box.left, box.top)))
        }
    }

    /** Görünür notun oku: hücrenin sağ üst köşesinden kutunun en yakın üst köşesine, ok başı hücrede. */
    private fun callout(key: Long, box: Box, out: MutableList<Op>) {
        val cx = colX(CellRange.col(key) + 1, 0f)
        val cy = rowY(CellRange.row(key), 0f)
        val tx = if (box.left >= cx) box.left else if (box.right <= cx) box.right else cx
        val ty = box.top
        val dx = cx - tx
        val dy = cy - ty
        val len = sqrt(dx * dx + dy * dy)
        if (len < 4f) return
        out.add(ShapeOp(PathData.line(tx, ty, cx, cy), null, Stroke(0.75f, Argb.BLACK)))
        val ux = dx / len
        val uy = dy / len
        val a = 5f
        val head = PathBuilder().moveTo(cx, cy)
            .lineTo(cx - ux * a - uy * a * 0.4f, cy - uy * a + ux * a * 0.4f)
            .lineTo(cx - ux * a + uy * a * 0.4f, cy - uy * a - ux * a * 0.4f).close().build()
        out.add(ShapeOp(head, SolidFill(Argb.BLACK)))
    }

    private fun colX(c: Int, dx: Float): Float {
        if (c <= l.lastCol) return l.x(c) + min(dx, l.x(c + 1) - l.x(c))
        return l.width + (c - l.lastCol - 1) * sheet.defaultColumnWidth + dx
    }

    private fun rowY(r: Int, dy: Float): Float {
        if (r <= l.lastRow) return l.y(r) + min(dy, l.y(r + 1) - l.y(r))
        return l.height + (r - l.lastRow - 1) * sheet.defaultRowHeight + dy
    }

    fun anchorBox(a: Anchor): Box = when (a) {
        is Anchor.TwoCell -> Box(colX(a.c1, a.dx1), rowY(a.r1, a.dy1), colX(a.c2, a.dx2), rowY(a.r2, a.dy2))
        is Anchor.OneCell -> colX(a.c1, a.dx1).let { x -> rowY(a.r1, a.dy1).let { y -> Box(x, y, x + a.width, y + a.height) } }
        is Anchor.Absolute -> Box(a.x, a.y, a.x + a.width, a.y + a.height)
    }

    companion object {
        /** Excel ekranda ipuçlu (daha dar) yazı genişliği kullanır; bu kadar taşan sayı "#" yerine biraz küçültülür. */
        private const val HINT_SLACK = 1.08f

        private fun bits(vararg rows: Int): Long {
            var v = 0L
            for (r in rows) v = (v shl 8) or (r.toLong() and 0xFF)
            return v
        }

        /** Excel'in desen dolguları (8x8 piksel, üst satır en anlamlı bayt). */
        private val PATTERNS: Map<String, Long> = mapOf(
            "gray0625" to bits(0x80, 0, 0x08, 0, 0x80, 0, 0x08, 0),
            "gray125" to bits(0x88, 0, 0x22, 0, 0x88, 0, 0x22, 0),
            "lightGray" to bits(0x88, 0x22, 0x88, 0x22, 0x88, 0x22, 0x88, 0x22),
            "mediumGray" to bits(0xAA, 0x55, 0xAA, 0x55, 0xAA, 0x55, 0xAA, 0x55),
            "darkGray" to bits(0x77, 0xDD, 0x77, 0xDD, 0x77, 0xDD, 0x77, 0xDD),
            "darkHorizontal" to bits(0xFF, 0xFF, 0, 0, 0xFF, 0xFF, 0, 0),
            "lightHorizontal" to bits(0xFF, 0, 0, 0, 0xFF, 0, 0, 0),
            "darkVertical" to bits(0xCC, 0xCC, 0xCC, 0xCC, 0xCC, 0xCC, 0xCC, 0xCC),
            "lightVertical" to bits(0x88, 0x88, 0x88, 0x88, 0x88, 0x88, 0x88, 0x88),
            "darkDown" to bits(0xCC, 0x66, 0x33, 0x99, 0xCC, 0x66, 0x33, 0x99),
            "lightDown" to bits(0x88, 0x44, 0x22, 0x11, 0x88, 0x44, 0x22, 0x11),
            "darkUp" to bits(0x33, 0x66, 0xCC, 0x99, 0x33, 0x66, 0xCC, 0x99),
            "lightUp" to bits(0x11, 0x22, 0x44, 0x88, 0x11, 0x22, 0x44, 0x88),
            "darkGrid" to bits(0xFF, 0xFF, 0xCC, 0xCC, 0xFF, 0xFF, 0xCC, 0xCC),
            "lightGrid" to bits(0xFF, 0x88, 0x88, 0x88, 0xFF, 0x88, 0x88, 0x88),
            "darkTrellis" to bits(0xFF, 0x66, 0xFF, 0x99, 0xFF, 0x66, 0xFF, 0x99),
            "lightTrellis" to bits(0x88, 0x55, 0x22, 0x55, 0x88, 0x55, 0x22, 0x55),
        )
    }
}
