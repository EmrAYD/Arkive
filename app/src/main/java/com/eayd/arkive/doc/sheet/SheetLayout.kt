package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.font.FontBook
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Bir sayfanın ızgarası: kullanılan alan, sütun ve satır konumları (nokta), birleştirmeler. Yüksekliği verilmemiş
 * satırlar Excel gibi içeriğe göre (büyük yazı, kaydırılan metin) yükselir.
 */
internal class SheetLayout(val sheet: Sheet, val book: Workbook) {
    val lastRow: Int
    val lastCol: Int
    val colX: FloatArray
    val rowY: FloatArray
    val merges: List<CellRange>
    private val mergeAt = HashMap<Long, CellRange>()
    private val mergesByRow = HashMap<Int, MutableList<CellRange>>()
    private val columnStyles: List<ColumnInfo>

    init {
        var lr = -1
        var lc = -1
        fun visible(style: Int?): Boolean {
            val s = style?.let { book.style(it) } ?: return false
            return s.fill != null || s.borders != null
        }
        for (row in sheet.rows) {
            var used = false
            for (cell in row.cells) {
                if (cell.value != null || cell.formula != null || visible(cell.style)) {
                    lc = max(lc, cell.col)
                    used = true
                }
            }
            if (used || (row.style != null && visible(row.style))) lr = max(lr, row.index)
        }
        val ms = sheet.merges.filter { it.r2 - it.r1 < 100_000 && it.c2 - it.c1 < 4096 }
        for (m in ms) {
            if (sheet.cell(m.r1, m.c1)?.value != null || visible(sheet.cell(m.r1, m.c1)?.style)) {
                lr = max(lr, m.r2)
                lc = max(lc, m.c2)
            }
        }
        val sortedCols = sheet.columns.sortedBy { it.first }
        fun colWidth(c: Int): Float {
            val info = sortedCols.lastOrNull { it.first <= c }?.takeIf { c <= it.last }
            return if (info?.hidden == true) 0f else info?.width ?: sheet.defaultColumnWidth
        }
        fun rowHeight(r: Int): Float {
            val row = sheet.row(r)
            if (row?.hidden == true) return 0f
            return row?.height ?: if (sheet.defaultRowsHidden) 0f else sheet.defaultRowHeight
        }
        fun reach(start: Int, offset: Float, limit: Int, size: (Int) -> Float): Int {
            var i = start
            var rest = offset
            while (i < limit - 1 && i - start < 5000) {
                val s = size(i)
                if (rest <= s) break
                rest -= s
                i++
            }
            return i
        }
        for (o in sheet.objects) {
            when (val a = o.anchor) {
                is Anchor.TwoCell -> {
                    lr = max(lr, if (a.dy2 > 0f || a.r2 == a.r1) a.r2 else a.r2 - 1)
                    lc = max(lc, if (a.dx2 > 0f || a.c2 == a.c1) a.c2 else a.c2 - 1)
                }
                is Anchor.OneCell -> {
                    lr = max(lr, reach(a.r1, a.dy1 + a.height, MAX_ROWS, ::rowHeight))
                    lc = max(lc, reach(a.c1, a.dx1 + a.width, MAX_COLS, ::colWidth))
                }
                is Anchor.Absolute -> {
                    lr = max(lr, reach(0, a.y + a.height, MAX_ROWS, ::rowHeight))
                    lc = max(lc, reach(0, a.x + a.width, MAX_COLS, ::colWidth))
                }
            }
        }
        for (t in sheet.tables) { lr = max(lr, t.range.r2); lc = max(lc, t.range.c2) }
        for (s in sheet.sparklines) { lr = max(lr, s.row); lc = max(lc, s.col) }
        lastRow = lr.coerceAtMost(MAX_ROWS - 1)
        lastCol = lc.coerceAtMost(MAX_COLS - 1)
        columnStyles = sheet.columns.filter { it.style != null && visible(it.style) }
        colX = FloatArray(lastCol + 2)
        var ci = 0
        val cols = sheet.columns.sortedBy { it.first }
        for (c in 0..lastCol) {
            while (ci < cols.size && cols[ci].last < c) ci++
            val info = cols.getOrNull(ci)?.takeIf { c >= it.first }
            val w = if (info?.hidden == true) 0f else info?.width ?: sheet.defaultColumnWidth
            colX[c + 1] = colX[c] + w
        }
        merges = ms.filter { it.r1 <= lastRow && it.c1 <= lastCol }
        for (m in merges) {
            mergeAt[CellRange.key(m.r1, m.c1)] = m
            for (r in m.r1..minOf(m.r2, lastRow)) mergesByRow.getOrPut(r) { ArrayList() }.add(m)
        }
        rowY = FloatArray(lastRow + 2)
        var ri = 0
        for (r in 0..lastRow) {
            while (ri < sheet.rows.size && sheet.rows[ri].index < r) ri++
            val row = sheet.rows.getOrNull(ri)?.takeIf { it.index == r }
            rowY[r + 1] = rowY[r] + height(row)
        }
    }

    val width: Float get() = colX[lastCol + 1]
    val height: Float get() = rowY[lastRow + 1]

    fun x(c: Int): Float = colX[c.coerceIn(0, lastCol + 1)]
    fun y(r: Int): Float = rowY[r.coerceIn(0, lastRow + 1)]

    /** Hücrenin birleştirmesi (sol üst köşesiyse), yoksa null. */
    fun mergeAt(r: Int, c: Int): CellRange? = mergeAt[CellRange.key(r, c)]

    /** Hücre bir birleştirmenin içinde mi (sol üst köşe dahil). */
    fun mergeOf(r: Int, c: Int): CellRange? = mergesByRow[r]?.firstOrNull { c in it.c1..it.c2 }

    fun mergesIn(r: Int): List<CellRange> = mergesByRow[r].orEmpty()

    /** Satır ve sütun biçimiyle birlikte hücrenin biçim sırası (hücre yoksa satır, o da yoksa sütun). */
    fun styleIndex(row: Row?, cell: Cell?, c: Int): Int? {
        if (cell != null) return cell.style
        row?.style?.let { return it }
        return columnStyle(c)
    }

    fun columnStyle(c: Int): Int? = sheet.columns.firstOrNull { c in it.first..it.last }?.style

    val styledColumns: List<ColumnInfo> get() = columnStyles

    /** Satır yüksekliği: verilmişse o, gizliyse 0, yoksa içeriğe göre (en az varsayılan). */
    private fun height(row: Row?): Float {
        if (row?.hidden == true) return 0f
        row?.height?.let { return it }
        if (row == null) return if (sheet.defaultRowsHidden) 0f else sheet.defaultRowHeight
        if (sheet.defaultRowsHidden && row.cells.isEmpty()) return 0f
        var h = sheet.defaultRowHeight
        for (cell in row.cells) {
            if (cell.value == null) continue
            val style = book.style(cell.style)
            val font = style.font
            if (style.wrap && cell.value is String && mergeOf(row.index, cell.col) == null) {
                val w = (colX.getOrNull(cell.col + 1) ?: continue) - colX[cell.col] - 2 * PAD
                if (w > 4f) h = max(h, wrappedHeight(cell.value, font, w))
            } else if (style.rotation != 0 && cell.value is String && mergeOf(row.index, cell.col) == null) {
                h = max(h, rotatedHeight(cell.value, font, style.rotation))
            } else if (font.size > book.defaultFont.size) {
                h = max(h, lineHeight(font) + 2 * PAD_Y)
            }
        }
        return h
    }

    /** Döndürülmüş yazının kapladığı yükseklik; 255 harflerin alt alta dizilişi. */
    private fun rotatedHeight(text: String, font: CellFont, rotation: Int): Float {
        val lh = lineHeight(font)
        if (rotation == 255) return minOf(text.length, 400) * lh + 2 * PAD_Y
        val face = FontBook.current.resolve(font.name, font.bold, font.italic)
        val w = face.measure(text) * font.size
        val deg = if (rotation > 90) rotation - 90 else rotation
        val rad = Math.toRadians(deg.toDouble())
        return (w * abs(sin(rad)) + lh * abs(cos(rad))).toFloat() + 2 * PAD_Y + 2f
    }

    private fun wrappedHeight(text: String, font: CellFont, width: Float): Float {
        val face = FontBook.current.resolve(font.name, font.bold, font.italic)
        var lines = 0
        for (para in text.split('\n')) {
            var line = 0f
            var count = 1
            for (word in para.split(' ')) {
                val ww = face.measure("$word ") * font.size
                if (line > 0f && line + ww > width + face.measure(" ") * font.size) { count++; line = ww } else line += ww
            }
            lines += count
            if (lines > 200) break
        }
        return ceil(lines * lineHeight(font) + 2 * PAD_Y)
    }

    companion object {
        const val MAX_ROWS = 1_048_576
        const val MAX_COLS = 16_384

        /** Yatay hücre iç boşluğu (Excel'deki 2 piksel). */
        const val PAD = 1.5f
        const val PAD_Y = 1f

        fun lineHeight(font: CellFont): Float {
            val face = FontBook.current.resolve(font.name, font.bold, font.italic)
            return face.lineHeight * font.size
        }
    }
}
