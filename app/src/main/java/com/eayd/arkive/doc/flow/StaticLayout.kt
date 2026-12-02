package com.eayd.arkive.doc.flow

import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import kotlin.math.max
import kotlin.math.min

/**
 * Yerleşmiş dikey öğe: [y] düzenin üstüne göre, [height] yüksekliği; [draw] (x, y) köşesine çizer. [split] varsa
 * öğe verilen yükseklikte kendi içinden ikiye bölünebilir (iç tablo satırı).
 */
internal class Placed(
    val y: Float,
    val height: Float,
    val splittable: Boolean,
    val split: ((Float) -> Pair<Placed, Placed>?)? = null,
    val draw: (MutableList<Op>, Float, Float, PageContext) -> Unit,
) {
    fun at(newY: Float) = Placed(newY, height, splittable, split, draw)
}

/**
 * Sayfaya bölünmeden yerleşmiş içerik (tablo hücresi, üst/alt bilgi, metin kutusu, dipnot). [splitAt] ile satır
 * sınırından ikiye bölünebilir (sayfaya sığmayan tablo satırları için).
 */
internal class StaticLayout(val height: Float, val items: List<Placed>, val width: Float) {

    fun draw(out: MutableList<Op>, x: Float, y: Float, ctx: PageContext) {
        for (item in items) item.draw(out, x, y + item.y, ctx)
    }

    /** [limit] yüksekliğe sığan baş ve kalan; bölünecek yer yoksa baş null. */
    fun splitAt(limit: Float): Pair<StaticLayout?, StaticLayout> {
        var cut = -1
        for ((k, item) in items.withIndex()) {
            if (item.y + item.height <= limit + 0.01f) cut = k else break
        }
        val next = items.getOrNull(cut + 1)
        if (next?.split != null && limit - next.y > 12f) {
            val parts = next.split.invoke(limit - next.y)
            if (parts != null) {
                val (a, b) = parts
                val head = items.subList(0, cut + 1) + a.at(next.y)
                val shift = next.y + next.height - b.height
                val rest = listOf(b.at(0f)) + items.subList(cut + 2, items.size).map { it.at(it.y - shift) }
                return StaticLayout(next.y + a.height, head, width) to StaticLayout(max(0f, height - shift), rest, width)
            }
        }
        if (cut < 0) return null to this
        val head = items.subList(0, cut + 1)
        val restStart = items.getOrNull(cut + 1)?.y ?: height
        val rest = items.subList(cut + 1, items.size).map { it.at(it.y - restStart) }
        val headHeight = head.last().y + head.last().height
        return StaticLayout(headHeight, head, width) to StaticLayout(max(0f, height - restStart), rest, width)
    }

    companion object {
        val EMPTY = StaticLayout(0f, emptyList(), 0f)
    }
}

/** Yüzen nesnelerin konumlanacağı sayfa çerçevesi (üst/alt bilgi içi yerleşim için). */
internal class FrameRef(val setup: PageSetup, val columnLeft: Float, val columnWidth: Float)

/** Bloklar: paragraflar ve tablolar; sayfa bölmesi olmadan. */
/**
 * Metin kutusunu [w] x [h] boyutunda hazır çizime çevirir (satır içi şekiller ve gruplar; sayfa numarası alanları
 * yerleşim anındaki değerle değil kayıtlı değerle yazılır).
 */
internal fun TextFrame.render(w: Float, h: Float): List<Op> {
    val vertical = rotation == 90 || rotation == 270
    val boxW = if (vertical) h else w
    val boxH = if (vertical) w else h
    val layout = BlockLayout.layout(blocks, max(1f, boxW - insetLeft - insetRight))
    val avail = boxH - insetTop - insetBottom
    val dy = when (vAlign) { PosAlign.Center -> (avail - layout.height) / 2; PosAlign.Bottom -> avail - layout.height; else -> 0f }
    val ops = ArrayList<Op>()
    layout.draw(ops, insetLeft, insetTop + dy, PageContext.NONE)
    val t = when (rotation) {
        90 -> Affine.translate(w, 0f).concat(Affine.rotate(90f))
        270 -> Affine.translate(0f, h).concat(Affine.rotate(-90f))
        else -> null
    }
    return listOf(Group(ops, t))
}

internal object BlockLayout {

    fun layout(blocks: List<Block>, width: Float, frame: FrameRef? = null, floats: MutableList<PlacedFloat>? = null): StaticLayout {
        val items = ArrayList<Placed>()
        var y = 0f
        var prev: Paragraph? = null
        val reach = floatArrayOf(0f)
        for ((k, block) in blocks.withIndex()) {
            when (block) {
                is Paragraph -> {
                    val next = blocks.getOrNull(k + 1) as? Paragraph
                    y = paragraph(block, width, y, items, prev, next, frame, floats, reach)
                    prev = block
                }
                is Table -> {
                    val t = TableLayout(block, width)
                    for (r in t.rowHeights.indices) {
                        val h = t.rowHeights[r]
                        items.add(rowItem(t, r, y, h, null))
                        y += h
                    }
                    prev = null
                }
            }
        }
        return StaticLayout(max(y, reach[0]), items, width)
    }

    private fun rowItem(t: TableLayout, r: Int, y: Float, h: Float, part: StaticRowPart?): Placed {
        val canSplit = !t.table.rows[r].cantSplit
        return Placed(y, h, false, if (!canSplit) null else { limit ->
            t.splitRow(r, limit, part)?.let { (a, b) -> rowItem(t, r, 0f, a.height, a) to rowItem(t, r, 0f, b.height, b) }
        }) { out, x, top, ctx -> t.drawRow(r, out, x, top, h, ctx, part) }
    }

    /**
     * Tablo hücresi ya da metin kutusundaki yüzen nesne: konum hücreye göre (Word'ün "hücre içinde yerleştir" davranışı),
     * sayfaya göre sabit konumlu eksende sayfaya göre; metin çevresinden akmaz. Paragrafla birlikte bölünsün diye paragrafın üstünde sıfır yükseklikli öğe olur. Sayfaya
     * göre konumlanmamışsa hücre nesneyi içine alacak kadar uzar ([reach]).
     */
    private fun localAnchor(obj: FloatObject, width: Float, top: Float, reach: FloatArray?): Placed {
        val local = FrameRef(PageSetup(width, 0f, 0f, 0f, 0f, 0f), 0f, width)
        val placed = FloatPlacer.place(obj, local, top, 0f)
        if (reach != null && obj.vRel != VRel.Page) reach[0] = max(reach[0], placed.box.bottom)
        val pageX = obj.hRel == HRel.Page && obj.hAlign == PosAlign.None
        val pageY = obj.vRel == VRel.Page && obj.vAlign == PosAlign.None
        return Placed(top, 0f, false, null) { out, x, oy, ctx ->
            val ops = ArrayList<Op>()
            placed.draw(ops, ctx)
            out.add(Group(ops, Affine.translate(if (pageX) 0f else x, if (pageY) 0f else oy - top)))
        }
    }

    /** Paragrafı satır satır yerleştirir; yeni y döner. */
    fun paragraph(
        p: Paragraph,
        width: Float,
        startY: Float,
        items: MutableList<Placed>,
        prev: Paragraph?,
        next: Paragraph?,
        frame: FrameRef?,
        floats: MutableList<PlacedFloat>?,
        reach: FloatArray? = null,
    ): Float {
        val st = p.style
        var y = startY
        val sameAsPrev = prev != null && st.contextualSpacing && prev.style.styleId == st.styleId
        val sameAsNext = next != null && st.contextualSpacing && next.style.styleId == st.styleId
        if (!sameAsPrev) y += st.spaceBefore
        val joinTop = prev?.style?.borders?.let { st.borders?.sameAs(it) } == true
        val joinBottom = next?.style?.borders?.let { st.borders?.sameAs(it) } == true
        val bTop = if (!joinTop) st.borders?.top else st.borders?.between
        if (bTop != null) y += bTop.width + bTop.space
        val top = y
        val breaker = LineBreaker(p)
        val front = ArrayList<Placed>()
        if (frame != null && floats != null) {
            for (i in p.inlines) if (i is AnchorInline) {
                floats.add(FloatPlacer.place(i.obj, frame, top, frame.columnLeft))
            }
        } else {
            for (i in p.inlines) if (i is AnchorInline) {
                val item = localAnchor(i.obj, width, top, reach)
                if (i.obj.behind) items.add(item) else front.add(item)
            }
        }
        while (true) {
            val line = breaker.next(0f, width) ?: break
            val lineY = y
            items.add(Placed(lineY, line.height, true, null) { out, x, oy, ctx -> LineDrawer.draw(line, x, oy, ctx, out) })
            y += line.height
            if (line.last) break
        }
        items.addAll(front)
        val bottom = y
        val bBottom = if (!joinBottom) st.borders?.bottom else null
        if (bBottom != null) y += bBottom.width + bBottom.space
        if (st.shading != null || (st.borders != null && !st.borders.isEmpty)) {
            val decoTop = top - (bTop?.space ?: 0f)
            val decoBottom = bottom + (bBottom?.space ?: 0f)
            items.add(0, Placed(decoTop, 0f, false, null) { out, x, oy, _ ->
                Decorations.paragraph(out, x + st.indentLeft, oy, width - st.indentLeft - st.indentRight, decoBottom - decoTop, st, bTop, bBottom)
            })
        }
        if (!sameAsNext) y += st.spaceAfter
        return y
    }
}

/** Paragraf ve hücre kenarlıkları, gölgelendirme. */
internal object Decorations {

    fun paragraph(out: MutableList<Op>, x: Float, y: Float, w: Float, h: Float, st: ParaStyle, top: BorderLine?, bottom: BorderLine?) {
        val b = st.borders
        val left = b?.left
        val right = b?.right
        val l = x - (left?.let { it.space + it.width } ?: 0f)
        val r = x + w + (right?.let { it.space + it.width } ?: 0f)
        st.shading?.let { out.add(ShapeOp(PathData.rect(l, y, r - l, h), SolidFill(it))) }
        top?.let { line(out, it, l, y - it.width / 2, r, y - it.width / 2) }
        bottom?.let { line(out, it, l, y + h + it.width / 2, r, y + h + it.width / 2) }
        left?.let { line(out, it, l + it.width / 2, y - (top?.width ?: 0f), l + it.width / 2, y + h + (bottom?.width ?: 0f)) }
        right?.let { line(out, it, r - it.width / 2, y - (top?.width ?: 0f), r - it.width / 2, y + h + (bottom?.width ?: 0f)) }
    }

    /** Kenarlık çizgisi; çift çizgide iki ince çizgi. */
    fun line(out: MutableList<Op>, b: BorderLine, x0: Float, y0: Float, x1: Float, y1: Float) {
        if (b.width <= 0f) return
        val w = b.width
        when (b.style) {
            BorderStyle.Double -> {
                val t = max(w / 3f, 0.25f)
                val horizontal = y0 == y1
                val dx = if (horizontal) 0f else t
                val dy = if (horizontal) t else 0f
                out.add(ShapeOp(PathData.line(x0 - dx, y0 - dy, x1 - dx, y1 - dy), null, Stroke(t, b.color)))
                out.add(ShapeOp(PathData.line(x0 + dx, y0 + dy, x1 + dx, y1 + dy), null, Stroke(t, b.color)))
            }
            BorderStyle.Dotted -> out.add(ShapeOp(PathData.line(x0, y0, x1, y1), null, Stroke(w, b.color, floatArrayOf(w, w * 1.5f), LineCap.Butt)))
            BorderStyle.Dashed -> out.add(ShapeOp(PathData.line(x0, y0, x1, y1), null, Stroke(w, b.color, floatArrayOf(w * 4, w * 2))))
            BorderStyle.DotDash -> out.add(ShapeOp(PathData.line(x0, y0, x1, y1), null, Stroke(w, b.color, floatArrayOf(w * 4, w * 2, w, w * 2))))
            else -> out.add(ShapeOp(PathData.line(x0, y0, x1, y1), null, Stroke(w, b.color)))
        }
    }
}

/** Tablo yerleşimi: sütun genişlikleri, satır yükseklikleri, birleşik hücreler. */
internal class TableLayout(val table: Table, available: Float) {
    val columnX: FloatArray
    val width: Float
    val offset: Float
    val rowHeights: FloatArray
    private val cells: List<List<CellPlace>>

    class CellPlace(val cell: Cell, val col: Int, val span: Int, val x: Float, val w: Float, var layout: StaticLayout, var rows: Int = 1)

    init {
        var grid = table.grid.filter { it > 0f }.toFloatArray()
        val maxCols = table.rows.maxOfOrNull { r -> r.gridBefore + r.cells.sumOf { it.gridSpan.coerceAtLeast(1) } } ?: 1
        if (grid.size < maxCols) {
            val known = grid.sum()
            val missing = maxCols - grid.size
            val each = if (known < available) (available - known) / missing else available / maxCols
            grid = grid + FloatArray(missing) { max(each, 12f) }
        }
        val total = grid.sum()
        if (total > available * 1.35f && total > 0f) {
            val k = available / total
            grid = FloatArray(grid.size) { grid[it] * k }
        }
        columnX = FloatArray(grid.size + 1)
        for (i in grid.indices) columnX[i + 1] = columnX[i] + grid[i]
        width = columnX.last()
        offset = when (table.align) {
            Align.Center -> (available - width) / 2
            Align.Right -> available - width
            else -> table.indent
        }
        val placed = ArrayList<MutableList<CellPlace>>()
        for (row in table.rows) {
            var col = row.gridBefore
            val list = ArrayList<CellPlace>()
            for (cell in row.cells) {
                val span = cell.gridSpan.coerceAtLeast(1)
                val c0 = col.coerceAtMost(grid.size - 1)
                val c1 = (col + span).coerceAtMost(grid.size)
                val x = columnX[c0]
                val w = max(columnX[c1] - x, 1f)
                val inner = max(w - cell.marginLeft - cell.marginRight, 1f)
                val layout = if (cell.vMerge == VMerge.Continue) StaticLayout.EMPTY
                else if (cell.rotation == 90 || cell.rotation == 270) BlockLayout.layout(cell.blocks, 10_000f)
                else BlockLayout.layout(cell.blocks, inner)
                list.add(CellPlace(cell, col, span, x, w, layout))
                col += span
            }
            placed.add(list)
        }
        for ((r, list) in placed.withIndex()) {
            for (cp in list) {
                if (cp.cell.vMerge != VMerge.Restart) continue
                var n = 1
                while (r + n < placed.size) {
                    val below = placed[r + n].firstOrNull { it.col == cp.col } ?: break
                    if (below.cell.vMerge != VMerge.Continue) break
                    n++
                }
                cp.rows = n
            }
        }
        cells = placed
        rowHeights = FloatArray(table.rows.size)
        for ((r, row) in table.rows.withIndex()) {
            var h = 0f
            for (cp in placed[r]) {
                if (cp.cell.vMerge == VMerge.Continue || cp.rows > 1) continue
                h = max(h, contentHeight(cp))
            }
            h = when (row.heightRule) {
                HeightRule.Exact -> row.height
                HeightRule.AtLeast -> max(h, row.height)
                HeightRule.Auto -> h
            }
            rowHeights[r] = max(h, 1f)
        }
        for ((r, list) in placed.withIndex()) {
            for (cp in list) {
                if (cp.rows <= 1) continue
                val need = contentHeight(cp)
                var have = 0f
                for (k in r until min(r + cp.rows, rowHeights.size)) have += rowHeights[k]
                if (need > have) rowHeights[min(r + cp.rows, rowHeights.size) - 1] += need - have
            }
        }
    }

    private fun contentHeight(cp: CellPlace): Float {
        val c = cp.cell
        val rotated = c.rotation == 90 || c.rotation == 270
        return (if (rotated) textExtent(cp) else cp.layout.height) + c.marginTop + c.marginBottom
    }

    private fun textExtent(cp: CellPlace): Float {
        var widest = 0f
        for (b in cp.cell.blocks) if (b is Paragraph) widest = max(widest, ParagraphMeasure.width(b))
        return widest
    }

    /** [r] satırının [height] yükseklikteki bölümünü çizer. */
    fun drawRow(r: Int, out: MutableList<Op>, x: Float, y: Float, height: Float, ctx: PageContext, part: StaticRowPart? = null) {
        val ox = x + offset
        for (cp in cells[r]) {
            val c = cp.cell
            if (c.vMerge == VMerge.Continue) continue
            var h = height
            if (cp.rows > 1 && part == null) {
                h = 0f
                for (k in r until min(r + cp.rows, rowHeights.size)) h += rowHeights[k]
            }
            val cx = ox + cp.x
            c.shading?.let { out.add(ShapeOp(PathData.rect(cx, y, cp.w, h), SolidFill(it))) }
            val layout = part?.layouts?.get(cp) ?: cp.layout
            val inner = h - c.marginTop - c.marginBottom
            val dy = when (c.vAlign) {
                PosAlign.Center -> ((inner - layout.height) / 2).coerceAtLeast(0f)
                PosAlign.Bottom -> (inner - layout.height).coerceAtLeast(0f)
                else -> 0f
            }
            if (c.rotation == 90 || c.rotation == 270) {
                val sub = ArrayList<Op>()
                layout.draw(sub, 0f, 0f, ctx)
                val t = if (c.rotation == 90) Affine.translate(cx + cp.w - c.marginRight, y + c.marginTop).concat(Affine.rotate(90f))
                else Affine.translate(cx + c.marginLeft, y + h - c.marginBottom).concat(Affine.rotate(-90f))
                out.add(Group(sub, t, clip = null))
            } else {
                layout.draw(out, cx + c.marginLeft, y + c.marginTop + dy, ctx)
            }
        }
        for (cp in cells[r]) {
            val c = cp.cell
            val cx = ox + cp.x
            var h = height
            if (cp.rows > 1 && part == null) {
                h = 0f
                for (k in r until min(r + cp.rows, rowHeights.size)) h += rowHeights[k]
            }
            val b = c.borders
            val isMergedBelow = c.vMerge == VMerge.Continue
            if (!isMergedBelow) b.top?.let { Decorations.line(out, it, cx, y, cx + cp.w, y) }
            val lastOfMerge = cp.rows <= 1 || part != null
            if (lastOfMerge) b.bottom?.let { Decorations.line(out, it, cx, y + h, cx + cp.w, y + h) }
            b.left?.let { Decorations.line(out, it, cx, y, cx, y + h) }
            b.right?.let { Decorations.line(out, it, cx + cp.w, y, cx + cp.w, y + h) }
            b.diagDown?.let { Decorations.line(out, it, cx, y, cx + cp.w, y + h) }
            b.diagUp?.let { Decorations.line(out, it, cx, y + h, cx + cp.w, y) }
        }
    }

    /** Satırı [limit] yükseklikte böler: hücre içerikleri satır sınırından ayrılır. */
    fun splitRow(r: Int, limit: Float, from: StaticRowPart? = null): Pair<StaticRowPart, StaticRowPart>? {
        val head = HashMap<CellPlace, StaticLayout>()
        val tail = HashMap<CellPlace, StaticLayout>()
        var any = false
        for (cp in cells[r]) {
            val avail = limit - cp.cell.marginTop - cp.cell.marginBottom
            val (h, t) = (from?.layouts?.get(cp) ?: cp.layout).splitAt(avail)
            if (h != null) any = true
            head[cp] = h ?: StaticLayout.EMPTY
            tail[cp] = t
        }
        if (!any) return null
        val tailHeight = tail.entries.maxOfOrNull { it.value.height + it.key.cell.marginTop + it.key.cell.marginBottom } ?: 0f
        return StaticRowPart(head, limit) to StaticRowPart(tail, max(tailHeight, 1f))
    }
}

/** Bölünmüş tablo satırının bir parçası: hücre içerikleri ve yüksekliği. */
internal class StaticRowPart(val layouts: Map<TableLayout.CellPlace, StaticLayout>, val height: Float)

/** Paragrafın tek satırda kaplayacağı genişlik (dikey hücreler için). */
internal object ParagraphMeasure {
    fun width(p: Paragraph): Float {
        val b = LineBreaker(p)
        val line = b.next(0f, 100_000f) ?: return 0f
        return line.contentRight
    }
}
