package com.eayd.arkive.doc.flow

import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.Stroke
import kotlin.math.max
import kotlin.math.min

/** Sayfaya yerleşmiş yüzen nesne; [box] sayfa koordinatlarında. */
internal class PlacedFloat(val obj: FloatObject, val box: Box, val draw: (MutableList<Op>, PageContext) -> Unit) {
    val exclusion: Box = Box(box.left - obj.distLeft, box.top - obj.distTop, box.right + obj.distRight, box.bottom + obj.distBottom)
    val wraps: Boolean get() = obj.wrap != Wrap.None && !obj.behind
}

internal object FloatPlacer {

    fun place(obj: FloatObject, frame: FrameRef, paragraphTop: Float, lineLeft: Float): PlacedFloat {
        val s = frame.setup
        val w = obj.width
        val h = obj.height
        val (relLeft, relWidth) = when (obj.hRel) {
            HRel.Page -> 0f to s.width
            HRel.Margin -> s.marginLeft to s.contentWidth
            HRel.Column -> frame.columnLeft to frame.columnWidth
            HRel.Character -> lineLeft to frame.columnWidth
            HRel.LeftMargin, HRel.InsideMargin -> 0f to s.marginLeft
            HRel.RightMargin, HRel.OutsideMargin -> (s.width - s.marginRight) to s.marginRight
        }
        val x = when (obj.hAlign) {
            PosAlign.Left, PosAlign.Inside -> relLeft
            PosAlign.Center -> relLeft + (relWidth - w) / 2
            PosAlign.Right, PosAlign.Outside -> relLeft + relWidth - w
            else -> relLeft + obj.x
        }
        val (relTop, relHeight) = when (obj.vRel) {
            VRel.Page -> 0f to s.height
            VRel.Margin -> s.marginTop to (s.height - s.marginTop - s.marginBottom)
            VRel.Paragraph, VRel.Line -> paragraphTop to 0f
            VRel.TopMargin -> 0f to s.marginTop
            VRel.BottomMargin -> (s.height - s.marginBottom) to s.marginBottom
        }
        val y = when (obj.vAlign) {
            PosAlign.Top, PosAlign.Inside -> relTop
            PosAlign.Center -> relTop + (relHeight - h) / 2
            PosAlign.Bottom, PosAlign.Outside -> relTop + relHeight - h
            else -> relTop + obj.y
        }
        val box = Box.of(x, y, w, h)
        val text = obj.text
        val textLayout = text?.let { BlockLayout.layout(it.blocks, max(1f, (if (it.rotation == 90 || it.rotation == 270) h else w) - it.insetLeft - it.insetRight)) }
        return PlacedFloat(obj, box) { out, ctx ->
            val ops = ArrayList<Op>()
            obj.content?.let { ops.add(it) }
            if (text != null && textLayout != null) {
                val inner = ArrayList<Op>()
                val boxH = if (text.rotation == 90 || text.rotation == 270) w else h
                val avail = boxH - text.insetTop - text.insetBottom
                val dy = when (text.vAlign) {
                    PosAlign.Center -> (avail - textLayout.height) / 2
                    PosAlign.Bottom -> avail - textLayout.height
                    else -> 0f
                }
                textLayout.draw(inner, text.insetLeft, text.insetTop + dy, ctx)
                val t = when (text.rotation) {
                    90 -> Affine.translate(w, 0f).concat(Affine.rotate(90f))
                    270 -> Affine.translate(0f, h).concat(Affine.rotate(-90f))
                    else -> null
                }
                ops.add(Group(inner, t, clip = if (text.autoGrow) null else PathData.rect(-2f, -2f, w + 4f, h + 4f)))
            }
            val placeT = Affine.translate(box.left, box.top)
            val rot = if (obj.rotation != 0f) Affine.rotate(obj.rotation, w / 2, h / 2) else null
            out.add(Group(ops, if (rot != null) placeT.concat(rot) else placeT))
        }
    }
}

/**
 * Akan belgeyi sayfalara böler: sütunlar, sayfa ve bölüm sonları, yüzen nesnelerin çevresinden akış, tablo satırı
 * bölme, başlık satırı tekrarı, yetim/dul satır denetimi, sonrakiyle birlikte tutma, dipnotlar, üst/alt bilgiler ve
 * sayfa numaraları.
 */
class Paginator(private val doc: FlowDoc, private val maxPages: Int = 3000) {

    private class PageBuild(
        val setup: PageSetup,
        val section: Section,
        val sectionIndex: Int,
        val indexInSection: Int,
        val number: Int,
    ) {
        val body = ArrayList<(MutableList<Op>, PageContext) -> Unit>()
        val floats = ArrayList<PlacedFloat>()
        val notes = ArrayList<StaticLayout>()
        var notesHeight = 0f
        var top = setup.marginTop
        var bottom = setup.height - setup.marginBottom
    }

    private val pages = ArrayList<PageBuild>()
    private lateinit var page: PageBuild
    private lateinit var section: Section
    private var sectionIndex = 0
    private var column = 0
    private var y = 0f
    private var pageNumber = 0
    private var indexInSection = 0
    private var atColumnTop = true
    private val headerCache = HashMap<List<Block>, StaticLayout>()
    private val noteCache = HashMap<String, StaticLayout>()
    private val inheritedHeaders = arrayOfNulls<List<Block>>(3)
    private val inheritedFooters = arrayOfNulls<List<Block>>(3)
    private val sectionHeaders = ArrayList<Array<List<Block>?>>()
    private val sectionFooters = ArrayList<Array<List<Block>?>>()

    private val setup: PageSetup get() = section.setup

    private fun columnCount() = setup.columns.count.coerceIn(1, 12)

    private fun columnWidth(c: Int): Float {
        val cols = setup.columns
        val n = columnCount()
        cols.widths?.getOrNull(c)?.let { return it }
        return ((setup.contentWidth - cols.space * (n - 1)) / n).coerceAtLeast(10f)
    }

    private fun columnLeft(c: Int): Float {
        var x = setup.marginLeft + setup.gutter
        for (k in 0 until c) x += columnWidth(k) + setup.columns.space
        return x
    }

    private val bodyBottom: Float get() = page.bottom - page.notesHeight

    fun layout(): List<Page> {
        if (doc.sections.isEmpty()) return emptyList()
        for ((i, s) in doc.sections.withIndex()) {
            sectionIndex = i
            val previous = if (i == 0) null else section
            section = s
            val h = arrayOf(s.headers.default ?: inheritedHeaders[0], s.headers.first ?: inheritedHeaders[1], s.headers.even ?: inheritedHeaders[2])
            val f = arrayOf(s.footers.default ?: inheritedFooters[0], s.footers.first ?: inheritedFooters[1], s.footers.even ?: inheritedFooters[2])
            for (k in 0..2) { inheritedHeaders[k] = h[k]; inheritedFooters[k] = f[k] }
            sectionHeaders.add(h)
            sectionFooters.add(f)
            val continuous = previous != null && s.start == SectionStart.Continuous &&
                previous.setup.width == s.setup.width && previous.setup.height == s.setup.height
            if (i == 0 || !continuous) {
                indexInSection = 0
                s.pageNumberStart?.let { pageNumber = it - 1 }
                newPage(forceParity = when (s.start) { SectionStart.EvenPage -> 0; SectionStart.OddPage -> 1; else -> -1 })
            } else {
                column = 0
                atColumnTop = false
            }
            placeBlocks(s.blocks)
            if (pages.size >= maxPages) break
        }
        if (doc.endnotes.isNotEmpty() && pages.size < maxPages) {
            separator()
            for ((_, blocks) in doc.endnotes) placeBlocks(blocks)
        }
        return finish()
    }

    private fun separator() {
        val w = columnWidth(column) / 3
        val left = columnLeft(column)
        val yy = y + 6f
        page.body.add { out, _ -> out.add(ShapeOp(PathData.line(left, yy, left + w, yy), null, Stroke(0.5f, Argb.BLACK))) }
        y += 12f
    }

    private fun headerLayout(blocks: List<Block>?, width: Float): StaticLayout? {
        if (blocks.isNullOrEmpty()) return null
        return headerCache.getOrPut(blocks) { BlockLayout.layout(blocks, width) }
    }

    private fun headerIndex(indexInSec: Int, number: Int): Int = when {
        section.titlePage && indexInSec == 0 -> 1
        doc.evenAndOddHeaders && number % 2 == 0 -> 2
        else -> 0
    }

    private fun newPage(forceParity: Int = -1) {
        if (pages.size >= maxPages) return
        pageNumber++
        if (forceParity >= 0 && pageNumber % 2 != forceParity && pages.isNotEmpty()) {
            pages.add(PageBuild(setup, section, sectionIndex, indexInSection++, pageNumber))
            pageNumber++
        }
        val pb = PageBuild(setup, section, sectionIndex, indexInSection, pageNumber)
        val hi = headerIndex(indexInSection, pageNumber)
        indexInSection++
        val hdr = headerLayout(sectionHeaders[sectionIndex][hi], setup.contentWidth)
        val ftr = headerLayout(sectionFooters[sectionIndex][hi], setup.contentWidth)
        if (hdr != null) pb.top = max(setup.marginTop, setup.header + hdr.height)
        if (ftr != null) pb.bottom = min(setup.height - setup.marginBottom, setup.height - setup.footer - ftr.height)
        if (pb.bottom - pb.top < 72f) pb.bottom = pb.top + 72f
        pages.add(pb)
        page = pb
        column = 0
        y = pb.top
        atColumnTop = true
    }

    private fun nextColumn() {
        if (column + 1 < columnCount()) {
            column++
            y = page.top
            atColumnTop = true
        } else {
            newPage()
        }
    }

    private fun placeBlocks(blocks: List<Block>) {
        var prev: Paragraph? = null
        var k = 0
        while (k < blocks.size) {
            if (pages.size >= maxPages) return
            val b = blocks[k]
            when (b) {
                is Paragraph -> {
                    val next = blocks.getOrNull(k + 1)
                    keepTogether(blocks, k)
                    placeParagraph(b, prev, next as? Paragraph)
                    prev = b
                }
                is Table -> {
                    placeTable(b)
                    prev = null
                }
            }
            k++
        }
    }

    /** Sonrakiyle birlikte tutulacak paragraflar sığmıyorsa sayfayı önceden çevirir. */
    private fun keepTogether(blocks: List<Block>, start: Int) {
        if (atColumnTop) return
        val first = blocks[start] as? Paragraph ?: return
        if (!first.style.keepNext && !first.style.keepLines) return
        var need = 0f
        var k = start
        val width = columnWidth(column)
        while (k < blocks.size) {
            val b = blocks[k]
            if (b is Paragraph) {
                val h = BlockLayout.layout(listOf(b), width).height
                if (!b.style.keepNext) {
                    need += if (k == start) h else min(h, firstLineHeight(b) + b.style.spaceBefore)
                    break
                }
                need += h
            } else if (b is Table) {
                val t = TableLayout(b, width)
                need += t.rowHeights.firstOrNull() ?: 0f
                break
            }
            k++
            if (k - start > 6) break
        }
        val full = bodyBottom - page.top
        if (y + need > bodyBottom && need <= full) nextColumn()
    }

    private fun firstLineHeight(p: Paragraph): Float = LineBreaker(p).next(0f, columnWidth(column))?.height ?: 0f

    private fun placeParagraph(p: Paragraph, prev: Paragraph?, next: Paragraph?) {
        val st = p.style
        if (st.pageBreakBefore && !atColumnTop) newPage()
        val sameAsPrev = prev != null && st.contextualSpacing && prev.style.styleId == st.styleId
        val sameAsNext = next != null && st.contextualSpacing && next.style.styleId == st.styleId
        if (!sameAsPrev) y += st.spaceBefore
        val joinTop = prev?.style?.borders?.let { st.borders?.sameAs(it) } == true
        val joinBottom = next?.style?.borders?.let { st.borders?.sameAs(it) } == true
        val bTop = if (!joinTop) st.borders?.top else st.borders?.between
        if (bTop != null) y += bTop.width + bTop.space
        val breaker = LineBreaker(p)
        val start = breaker.state()
        val myFloats = ArrayList<PlacedFloat>()
        var fragmentTop = y
        val fragment = ArrayList<Pair<Line, Float>>()
        val fragmentMarks = ArrayList<Any>()
        var fragmentColumn = column
        var fragmentAtTop = atColumnTop
        var firstFragment = true
        var anyCommitted = false
        var endBreak: BreakKind? = null

        fun placeAnchors() {
            val frame = FrameRef(setup, columnLeft(column), columnWidth(column))
            for (i in p.inlines) if (i is AnchorInline) {
                val pf = FloatPlacer.place(i.obj, frame, y, columnLeft(column) + st.indentLeft)
                page.floats.add(pf)
                myFloats.add(pf)
            }
        }

        fun commit(last: Boolean) {
            if (fragment.isEmpty() && !(last && firstFragment)) return
            val left = columnLeft(fragmentColumn)
            val width = columnWidth(fragmentColumn)
            val lines = ArrayList(fragment)
            val top = fragmentTop
            val bottom = if (lines.isEmpty()) top else lines.last().second + lines.last().first.height
            val isFirst = firstFragment
            if (st.shading != null || (st.borders != null && !st.borders.isEmpty)) {
                val bb = if (last && !joinBottom) st.borders?.bottom else null
                val tb = if (isFirst) bTop else null
                page.body.add { out, _ ->
                    Decorations.paragraph(
                        out, left + st.indentLeft, top - (tb?.space ?: 0f), width - st.indentLeft - st.indentRight,
                        bottom - top + (tb?.space ?: 0f) + (bb?.space ?: 0f), st, tb, bb,
                    )
                }
            }
            for ((line, ly) in lines) page.body.add { out, ctx -> LineDrawer.draw(line, left, ly, ctx, out) }
            fragment.clear()
            fragmentMarks.clear()
            firstFragment = false
            anyCommitted = true
        }

        /** Paragrafın hiç satırı bu sayfada kalmadıysa yüzen nesneleri de yeni sayfaya taşır. */
        fun moveOn(breakKind: BreakKind?) {
            val nothingHere = !anyCommitted && fragment.isEmpty()
            commit(false)
            if (nothingHere) {
                page.floats.removeAll(myFloats)
                myFloats.clear()
            }
            if (breakKind == BreakKind.Page) newPage() else nextColumn()
            fragmentTop = y
            fragmentColumn = column
            fragmentAtTop = true
            if (nothingHere) placeAnchors()
        }

        placeAnchors()
        var guard = 0
        while (guard++ < 100_000) {
            if (pages.size >= maxPages) return
            val estimate = breaker.estimateHeight()
            val (segLeft, segRight, skipTo) = freeSegment(y, estimate)
            if (skipTo != null) {
                y = max(y + 1f, skipTo)
                if (y + estimate > bodyBottom) moveOn(null)
                continue
            }
            val mark = breaker.state()
            val line = breaker.next(segLeft, segRight) ?: break
            var notesHeight = 0f
            for (n in line.notes) notesHeight += noteLayout(n).height
            val fits = y + line.height + notesHeight <= bodyBottom + 0.5f
            if (!fits && !(atColumnTop && fragment.isEmpty() && !anyCommitted)) {
                val onPage = fragment.size
                val widow = st.widowControl && line.last && onPage >= 2 && (onPage >= 3 || anyCommitted)
                val orphan = st.widowControl && !line.last && onPage == 1 && !anyCommitted && !fragmentAtTop
                when {
                    widow -> {
                        breaker.restore(fragmentMarks.removeAt(fragmentMarks.size - 1))
                        fragment.removeAt(fragment.size - 1)
                    }
                    orphan -> {
                        breaker.restore(start)
                        fragment.clear()
                        fragmentMarks.clear()
                    }
                    else -> breaker.restore(mark)
                }
                moveOn(null)
                continue
            }
            fragmentMarks.add(mark)
            fragment.add(line to y)
            for (n in line.notes) addNote(n)
            y += line.height
            atColumnTop = false
            val kind = line.breakAfter
            if ((kind == BreakKind.Page || kind == BreakKind.Column) && !line.last) {
                moveOn(kind)
                continue
            }
            if (line.last) {
                endBreak = kind
                break
            }
        }
        commit(true)
        val bBottom = if (!joinBottom) st.borders?.bottom else null
        if (bBottom != null) y += bBottom.width + bBottom.space
        if (!sameAsNext) y += st.spaceAfter
        when (endBreak) {
            BreakKind.Page -> newPage()
            BreakKind.Column -> nextColumn()
            else -> Unit
        }
    }

    /** [top]..[top]+[h] bandında yüzen nesnelerden boş kalan en geniş aralık; tümü kapalıysa atlanacak y. */
    private fun freeSegment(top: Float, h: Float): Triple<Float, Float, Float?> {
        val width = columnWidth(column)
        val colLeft = columnLeft(column)
        var intervals = mutableListOf(0f to width)
        var skip: Float? = null
        for (f in page.floats) {
            if (!f.wraps) continue
            val e = f.exclusion
            if (e.bottom <= top || e.top >= top + h) continue
            val l = e.left - colLeft
            val r = e.right - colLeft
            if (r <= 0f || l >= width) continue
            if (f.obj.wrap == Wrap.TopBottom) {
                skip = max(skip ?: 0f, e.bottom)
                continue
            }
            val out = ArrayList<Pair<Float, Float>>()
            for ((a, b) in intervals) {
                if (r <= a || l >= b) { out.add(a to b); continue }
                when (f.obj.wrapSide) {
                    WrapSide.Left -> if (l > a) out.add(a to l)
                    WrapSide.Right -> if (r < b) out.add(r to b)
                    else -> {
                        if (l > a) out.add(a to l)
                        if (r < b) out.add(r to b)
                    }
                }
            }
            intervals = out
        }
        if (skip != null) return Triple(0f, width, skip)
        val usable = intervals.filter { it.second - it.first >= 24f }
        if (usable.isEmpty()) {
            var nextFree = Float.MAX_VALUE
            for (f in page.floats) if (f.wraps && f.exclusion.bottom > top && f.exclusion.top < top + h) nextFree = min(nextFree, f.exclusion.bottom)
            return Triple(0f, width, if (nextFree == Float.MAX_VALUE) top + h else nextFree)
        }
        val best = usable.maxByOrNull { it.second - it.first }!!
        return Triple(best.first, best.second, null)
    }

    private fun noteLayout(n: NoteRefInline): StaticLayout {
        val blocks = (if (n.endnote) null else doc.footnotes[n.id]) ?: return StaticLayout.EMPTY
        return noteCache.getOrPut(n.id) { BlockLayout.layout(blocks, setup.contentWidth) }
    }

    private fun addNote(n: NoteRefInline) {
        if (n.endnote) return
        val layout = noteLayout(n)
        if (layout.height <= 0f) return
        if (page.notes.isEmpty()) page.notesHeight += 12f
        page.notes.add(layout)
        page.notesHeight += layout.height
    }

    private fun placeTable(table: Table) {
        val width = columnWidth(column)
        val t = TableLayout(table, width)
        val headerRows = table.rows.takeWhile { it.header }.size
        var r = 0
        var pendingPart: StaticRowPart? = null
        while (r < table.rows.size) {
            if (pages.size >= maxPages) return
            val part = pendingPart
            val h = part?.height ?: t.rowHeights[r]
            val avail = bodyBottom - y
            if (h > avail + 0.5f) {
                val canSplit = !table.rows[r].cantSplit || h > bodyBottom - page.top
                val split = if (canSplit && avail > 24f) t.splitRow(r, avail, part) else null
                if (split != null) {
                    drawRowAt(t, r, split.first, avail)
                    pendingPart = split.second
                    newTablePage(t, headerRows, r)
                    continue
                }
                if (!atColumnTop) {
                    newTablePage(t, headerRows, r)
                    continue
                }
            }
            drawRowAt(t, r, part, h)
            pendingPart = null
            r++
        }
    }

    private fun drawRowAt(t: TableLayout, r: Int, part: StaticRowPart?, h: Float) {
        val left = columnLeft(column)
        val top = y
        page.body.add { out, ctx -> t.drawRow(r, out, left, top, h, ctx, part) }
        y += h
        atColumnTop = false
    }

    private fun newTablePage(t: TableLayout, headerRows: Int, current: Int) {
        nextColumn()
        if (current >= headerRows) for (hr in 0 until headerRows) drawRowAt(t, hr, null, t.rowHeights[hr])
    }

    private fun finish(): List<Page> {
        val total = pages.size
        val perSection = HashMap<Int, Int>()
        for (pb in pages) perSection[pb.sectionIndex] = (perSection[pb.sectionIndex] ?: 0) + 1
        return pages.map { pb ->
            val ctx = PageContext(pb.number, total, perSection[pb.sectionIndex] ?: 1, pb.section.pageNumberFormat)
            val s = pb.setup
            val behind = ArrayList<Op>()
            val front = ArrayList<Op>()
            val body = ArrayList<Op>()
            val hi = when {
                pb.section.titlePage && pb.indexInSection == 0 -> 1
                doc.evenAndOddHeaders && pb.number % 2 == 0 -> 2
                else -> 0
            }
            val frame = FrameRef(s, s.marginLeft, s.contentWidth)
            for ((list, top) in listOf(sectionHeaders[pb.sectionIndex][hi] to s.header, sectionFooters[pb.sectionIndex][hi] to null)) {
                if (list.isNullOrEmpty()) continue
                val floats = ArrayList<PlacedFloat>()
                val layout = BlockLayout.layout(list, s.contentWidth, frame, floats)
                val y0 = top ?: (s.height - s.footer - layout.height)
                for (f in floats) {
                    val pf = if (f.obj.vRel == VRel.Paragraph || f.obj.vRel == VRel.Line) {
                        FloatPlacer.place(f.obj, frame, y0 + f.box.top, s.marginLeft)
                    } else f
                    pf.draw(behind, ctx)
                }
                layout.draw(body, s.marginLeft, y0, ctx)
            }
            for (f in pb.floats.sortedBy { it.obj.z }) f.draw(if (f.obj.behind) behind else front, ctx)
            for (d in pb.body) d(body, ctx)
            if (pb.notes.isNotEmpty()) {
                var ny = pb.bottom - pb.notesHeight
                val left = s.marginLeft
                body.add(ShapeOp(PathData.line(left, ny + 6f, left + 144f, ny + 6f), null, Stroke(0.5f, Argb.BLACK)))
                ny += 12f
                for (n in pb.notes) {
                    n.draw(body, left, ny, ctx)
                    ny += n.height
                }
            }
            s.borders?.let { b -> drawPageBorders(body, s, b, pb) }
            val ops = ArrayList<Op>(behind.size + body.size + front.size)
            ops.addAll(behind)
            ops.addAll(body)
            ops.addAll(front)
            Page(s.width, s.height, Group(ops), doc.background ?: Argb.WHITE)
        }
    }

    private fun drawPageBorders(out: MutableList<Op>, s: PageSetup, b: Borders, pb: PageBuild) {
        val l: Float
        val t: Float
        val r: Float
        val bo: Float
        if (s.bordersFromText) {
            l = s.marginLeft - (b.left?.space ?: 0f)
            t = pb.top - (b.top?.space ?: 0f)
            r = s.width - s.marginRight + (b.right?.space ?: 0f)
            bo = pb.bottom + (b.bottom?.space ?: 0f)
        } else {
            l = b.left?.space ?: 24f
            t = b.top?.space ?: 24f
            r = s.width - (b.right?.space ?: 24f)
            bo = s.height - (b.bottom?.space ?: 24f)
        }
        b.top?.let { Decorations.line(out, it, l, t, r, t) }
        b.bottom?.let { Decorations.line(out, it, l, bo, r, bo) }
        b.left?.let { Decorations.line(out, it, l, t, l, bo) }
        b.right?.let { Decorations.line(out, it, r, t, r, bo) }
    }
}
