package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import kotlin.math.ceil

/**
 * Excel 2.x, 3.0 ve 4.0 çalışma sayfaları (BIFF2-4, OLE kapsayıcısız): değerler, yazı tipleri, sayı biçimleri,
 * hizalama, basit kenarlık ve dolgular, sütun genişlikleri ve satır yükseklikleri. Excel 4 çalışma kitabının (BIFF4W)
 * sayfaları sırayla okunur.
 */
internal object XlsLegacy {

    private class Xf(val font: Int, val format: Int, val hAlign: Int, val wrap: Boolean, val vAlign: Int, val borders: IntArray, val fill: Int, val fore: Int, val back: Int)

    fun read(bytes: ByteArray): Workbook {
        val s = BiffStream(bytes)
        val d = s.data
        val charset = biffCharset(1252)
        val fonts = ArrayList<CellFont>()
        val formats = ArrayList<String>()
        val xfs = ArrayList<Xf>()
        val names = ArrayList<String>()
        val sheets = ArrayList<Sheet>()
        var palette: IntArray? = null
        var cells = 0
        var truncated = false
        var rows = HashMap<Int, ArrayList<Cell>>()
        var rowInfo = HashMap<Int, Pair<Float?, Boolean>>()
        var columns = ArrayList<ColumnInfo>()
        var defWidth = 8
        var defHeight: Float? = null
        var showGrid = true
        var ixfe = 0
        var pending: Triple<Int, Int, Int>? = null
        var sheetStream = false
        val legacyStyles = HashMap<Int, Int>()
        val styles = ArrayList<CellStyle>()
        fun color(icv: Int): Int? = if (icv >= 64 || icv == 0x7F) null else IndexedColors.get(icv, palette)
        fun style(x: Xf): CellStyle {
            val font = fonts.getOrNull(x.font) ?: fonts.firstOrNull() ?: CellFont("Arial", 10f)
            fun edge(k: Int): Edge? = if (x.borders[k] == 0) null else Edge(
                when (x.borders[k]) { 2 -> LineKind.Medium; 3 -> LineKind.Dashed; 4 -> LineKind.Dotted; 5 -> LineKind.Thick; 6 -> LineKind.Double; 7 -> LineKind.Hair; else -> LineKind.Thin },
                color(x.borders[k + 4]) ?: -0x1000000,
            )
            return CellStyle(
                font = font,
                fill = when (x.fill) { 0 -> null; 1 -> CellFill.Solid(color(x.fore) ?: -0x1000000); else -> CellFill.Pattern("mediumGray", color(x.fore) ?: -0x1000000, color(x.back) ?: -1) },
                borders = CellBorders(edge(0), edge(1), edge(2), edge(3)).takeIf { !it.isEmpty },
                format = formats.getOrNull(x.format)?.takeIf { !it.equals("General", true) },
                hAlign = when (x.hAlign) { 1 -> HAlign.Left; 2 -> HAlign.Center; 3 -> HAlign.Right; 4 -> HAlign.Fill; 5 -> HAlign.Justify; 6 -> HAlign.CenterAcross; else -> HAlign.General },
                vAlign = when (x.vAlign) { 0 -> VAlign.Top; 1 -> VAlign.Center; else -> VAlign.Bottom },
                wrap = x.wrap,
            )
        }
        fun styleOf(xf: Int): Int = legacyStyles.getOrPut(xf) {
            styles.add(xfs.getOrNull(xf)?.let { style(it) } ?: CellStyle(font = fonts.firstOrNull() ?: CellFont("Arial", 10f)))
            styles.size - 1
        }
        fun attrStyle(o: Int): Int {
            val a0 = BiffStream.u8(d, o)
            val a1 = BiffStream.u8(d, o + 1)
            val a2 = BiffStream.u8(d, o + 2)
            val xf = (a0 and 0x3F).let { if (it == 63) ixfe else it }
            if (xfs.isNotEmpty()) return styleOf(xf)
            val key = 0x100000 or (a1 shl 8) or a2
            return legacyStyles.getOrPut(key) {
                val font = fonts.getOrNull((a1 shr 6) and 3) ?: fonts.firstOrNull() ?: CellFont("Arial", 10f)
                styles.add(
                    CellStyle(
                        font = font, format = formats.getOrNull(a1 and 0x3F)?.takeIf { !it.equals("General", true) },
                        hAlign = when (a2 and 7) { 1 -> HAlign.Left; 2 -> HAlign.Center; 3 -> HAlign.Right; 4 -> HAlign.Fill; else -> HAlign.General },
                        borders = CellBorders(
                            if (a2 and 0x08 != 0) Edge(LineKind.Thin, -0x1000000) else null, if (a2 and 0x10 != 0) Edge(LineKind.Thin, -0x1000000) else null,
                            if (a2 and 0x20 != 0) Edge(LineKind.Thin, -0x1000000) else null, if (a2 and 0x40 != 0) Edge(LineKind.Thin, -0x1000000) else null,
                        ).takeIf { !it.isEmpty },
                        fill = if (a2 and 0x80 != 0) CellFill.Pattern("gray125", -0x1000000, -1) else null,
                    ),
                )
                styles.size - 1
            }
        }
        fun add(r: Int, c: Int, st: Int, v: Any?) {
            if (r !in 0 until SheetLayout.MAX_ROWS || c !in 0 until SheetLayout.MAX_COLS) return
            if (cells >= XlsxReader.MAX_CELLS) { truncated = true; return }
            cells++
            rows.getOrPut(r) { ArrayList() }.add(Cell(c, st, v))
        }
        fun text(o: Int, cch: Int): String = String(d, o, maxOf(0, minOf(cch, d.size - o)), charset)
        fun finish() {
            val font = fonts.firstOrNull() ?: CellFont("Arial", 10f)
            val mdw = XlsxReader.maxDigitWidth(font)
            val list = (rows.keys + rowInfo.keys).toSortedSet().map { r ->
                val info = rowInfo[r]
                Row(r, info?.first, info?.second ?: false, null, rows[r].orEmpty().sortedBy { it.col }.distinctBy { it.col })
            }
            sheets.add(
                Sheet(
                    name = names.getOrNull(sheets.size) ?: "Sheet${sheets.size + 1}", hidden = false, rows = list, columns = columns,
                    defaultColumnWidth = (ceil((defWidth * mdw + 5) / 8.0) * 8 * 0.75).toFloat(),
                    defaultRowHeight = defHeight ?: XlsxReader.defaultRowHeight(font), showGrid = showGrid,
                ),
            )
            rows = HashMap()
            rowInfo = HashMap()
            columns = ArrayList()
            showGrid = true
        }
        fun colPoints(w: Int): Float {
            val mdw = XlsxReader.maxDigitWidth(fonts.firstOrNull() ?: CellFont("Arial", 10f))
            return ((256 * (w / 256.0) + (128 / mdw)) / 256 * mdw).toInt() * 0.75f
        }
        for (r in s.records) {
            val o = r.start
            when (r.type) {
                0x0009, 0x0209, 0x0409, 0x0809 -> sheetStream = BiffStream.u16(d, o + 2) != 0x0100
                0x000A -> if (sheetStream) {
                    finish()
                    sheetStream = false
                }
                0x008F -> names.add(text(o + 7, BiffStream.u8(d, o + 6)))
                0x0031, 0x0231 -> {
                    val h = BiffStream.u16(d, o) / 20f
                    val g = BiffStream.u16(d, o + 2)
                    val icv = if (r.type == 0x0231) BiffStream.u16(d, o + 4) else 0x7FFF
                    val nameAt = if (r.type == 0x0231) o + 6 else o + 4
                    fonts.add(
                        CellFont(
                            text(nameAt + 1, BiffStream.u8(d, nameAt)).ifEmpty { "Arial" }, if (h > 0f) h else 10f, bold = g and 1 != 0,
                            italic = g and 2 != 0, underline = if (g and 4 != 0) Underline.Single else Underline.None,
                            strike = g and 8 != 0, color = color(icv),
                        ),
                    )
                }
                0x0045 -> if (fonts.isNotEmpty()) fonts[fonts.size - 1] = fonts.last().with(color = color(BiffStream.u16(d, o)))
                0x001E -> formats.add(text(o + 1, BiffStream.u8(d, o)))
                0x041E -> formats.add(text(o + 3, BiffStream.u8(d, o + 2)))
                0x0092 -> {
                    val n = BiffStream.u16(d, o)
                    val arr = IntArray(64) { IndexedColors.get(it) ?: -0x1000000 }
                    for (k in 0 until minOf(n, 56)) {
                        val p = o + 2 + 4 * k
                        arr[8 + k] = (BiffStream.u8(d, p) shl 16) or (BiffStream.u8(d, p + 1) shl 8) or BiffStream.u8(d, p + 2) or -0x1000000
                    }
                    palette = arr
                }
                0x0043 -> {
                    val alc = BiffStream.u8(d, o + 3)
                    xfs.add(Xf(BiffStream.u8(d, o), BiffStream.u8(d, o + 2) and 0x3F, alc and 7, false, 2,
                        intArrayOf(if (alc and 8 != 0) 1 else 0, if (alc and 16 != 0) 1 else 0, if (alc and 32 != 0) 1 else 0, if (alc and 64 != 0) 1 else 0, 8, 8, 8, 8),
                        if (alc and 128 != 0) 2 else 0, 8, 9))
                }
                0x0243, 0x0443 -> {
                    val fill = BiffStream.u16(d, o + 6)
                    val b = BiffStream.i32(d, o + 8)
                    val align = BiffStream.u8(d, o + 4)
                    xfs.add(Xf(BiffStream.u8(d, o), BiffStream.u8(d, o + 1), align and 7, align and 8 != 0, if (r.type == 0x0443) (align shr 4) and 3 else 2,
                        intArrayOf((b shr 8) and 7, (b shr 24) and 7, b and 7, (b shr 16) and 7, (b shr 11) and 0x1F, (b ushr 27) and 0x1F, (b shr 3) and 0x1F, (b shr 19) and 0x1F),
                        fill and 0x3F, (fill shr 6) and 0x1F, (fill shr 11) and 0x1F))
                }
                0x0044 -> ixfe = BiffStream.u16(d, o)
                0x0024 -> {
                    val first = BiffStream.u8(d, o)
                    val last = BiffStream.u8(d, o + 1)
                    if (first <= last) columns.add(ColumnInfo(first, last, colPoints(BiffStream.u16(d, o + 2)), false, null))
                }
                0x007D -> {
                    val first = BiffStream.u16(d, o)
                    val last = minOf(BiffStream.u16(d, o + 2), SheetLayout.MAX_COLS - 1)
                    if (first <= last) columns.add(ColumnInfo(first, last, colPoints(BiffStream.u16(d, o + 4)), BiffStream.u16(d, o + 8) and 1 != 0, null))
                }
                0x0055 -> defWidth = BiffStream.u16(d, o).coerceIn(1, 255)
                0x0025 -> BiffStream.u16(d, o).let { if (it and 0x8000 == 0 && it > 0) defHeight = it / 20f }
                0x0225 -> BiffStream.u16(d, o + 2).let { if (it in 1..8192) defHeight = it / 20f }
                0x0008, 0x0208 -> {
                    val h = BiffStream.u16(d, o + 6)
                    val hidden = r.type == 0x0208 && BiffStream.u16(d, o + 12) and 0x20 != 0
                    rowInfo[BiffStream.u16(d, o)] = (if (h and 0x8000 == 0) (h and 0x7FFF) / 20f else null) to hidden
                }
                0x003E -> showGrid = BiffStream.u8(d, o + 1) != 0
                0x023E -> showGrid = BiffStream.u16(d, o) and 2 != 0
                0x0001 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), attrStyle(o + 4), null)
                0x0002 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), attrStyle(o + 4), BiffStream.u16(d, o + 7).toDouble())
                0x0003 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), attrStyle(o + 4), BiffStream.f64(d, o + 7))
                0x0004 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), attrStyle(o + 4), text(o + 8, BiffStream.u8(d, o + 7)))
                0x0005 -> {
                    val v = BiffStream.u8(d, o + 7)
                    add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), attrStyle(o + 4), if (BiffStream.u8(d, o + 8) != 0) CellError(XlsFormula.ERRORS[v] ?: "#N/A") else v != 0)
                }
                0x0006 -> {
                    val st = attrStyle(o + 4)
                    pending = null
                    if (BiffStream.u16(d, o + 13) == 0xFFFF) {
                        when (BiffStream.u8(d, o + 7)) {
                            0 -> pending = Triple(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), st)
                            1 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), st, BiffStream.u8(d, o + 9) != 0)
                            2 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), st, CellError(XlsFormula.ERRORS[BiffStream.u8(d, o + 9)] ?: "#N/A"))
                        }
                    } else add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), st, BiffStream.f64(d, o + 7))
                }
                0x0007 -> pending?.let { (rw, c, st) -> add(rw, c, st, text(o + 1, BiffStream.u8(d, o))); pending = null }
                0x0201 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), styleOf(BiffStream.u16(d, o + 4)), null)
                0x0203 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), styleOf(BiffStream.u16(d, o + 4)), BiffStream.f64(d, o + 6))
                0x0204 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), styleOf(BiffStream.u16(d, o + 4)), text(o + 8, BiffStream.u16(d, o + 6)))
                0x027E -> {
                    val v = BiffStream.i32(d, o + 6)
                    val num = if (v and 2 != 0) (v shr 2).toDouble() else java.lang.Double.longBitsToDouble((v.toLong() and 0xFFFFFFFCL) shl 32)
                    add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), styleOf(BiffStream.u16(d, o + 4)), if (v and 1 != 0) num / 100 else num)
                }
                0x0205 -> {
                    val v = BiffStream.u8(d, o + 6)
                    add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), styleOf(BiffStream.u16(d, o + 4)), if (BiffStream.u8(d, o + 7) != 0) CellError(XlsFormula.ERRORS[v] ?: "#N/A") else v != 0)
                }
                0x0206, 0x0406 -> {
                    val st = styleOf(BiffStream.u16(d, o + 4))
                    pending = null
                    if (BiffStream.u16(d, o + 12) == 0xFFFF) {
                        when (BiffStream.u8(d, o + 6)) {
                            0 -> pending = Triple(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), st)
                            1 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), st, BiffStream.u8(d, o + 8) != 0)
                            2 -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), st, CellError(XlsFormula.ERRORS[BiffStream.u8(d, o + 8)] ?: "#N/A"))
                        }
                    } else add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), st, BiffStream.f64(d, o + 6))
                }
                0x0207 -> pending?.let { (rw, c, st) -> add(rw, c, st, text(o + 2, BiffStream.u16(d, o))); pending = null }
            }
        }
        if (sheetStream || sheets.isEmpty() && (rows.isNotEmpty() || rowInfo.isNotEmpty())) finish()
        if (sheets.isEmpty()) throw DocFormatException(Txt.docs.excelUnreadable)
        if (styles.isEmpty()) styles.add(CellStyle(font = fonts.firstOrNull() ?: CellFont("Arial", 10f)))
        return Workbook(sheets, styles, false, "xls", fonts.firstOrNull() ?: CellFont("Arial", 10f), incomplete = truncated)
    }
}
