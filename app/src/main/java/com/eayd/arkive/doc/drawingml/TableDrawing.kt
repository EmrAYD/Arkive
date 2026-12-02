package com.eayd.arkive.doc.drawingml

import com.eayd.arkive.doc.flow.BlockLayout
import com.eayd.arkive.doc.flow.PageContext
import com.eayd.arkive.doc.ooxml.DrawingColor
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.xml.Xml
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import kotlin.math.max

/**
 * DrawingML tablosu (a:tbl): sütun ızgarası, birleşik hücreler, satır yüksekliğinin içeriğe göre büyümesi, hücre
 * dolgusu ve kenarlıkları, tablo stili bölümleri (başlık satırı, şeritler, ilk/son sütun, köşeler).
 */
object TableDrawing {

    private class CellInfo(val node: XmlNode, val row: Int, val col: Int, val colSpan: Int, val rowSpan: Int)

    private class Part(val node: XmlNode, val rows: IntRange, val cols: IntRange)

    fun render(tbl: XmlNode, w: Float, h: Float, host: ShapeHost): List<Op> {
        val grid = tbl.kid("tblGrid")?.kids?.filter { it.localName == "gridCol" }?.map { (it["w"]?.parseFloatOrNull() ?: 0f) / EMU_PER_PT }.orEmpty()
        if (grid.isEmpty()) return emptyList()
        val rows = tbl.kids.filter { it.localName == "tr" }
        if (rows.isEmpty()) return emptyList()
        val nCols = grid.size
        val nRows = rows.size
        val colX = FloatArray(nCols + 1)
        for (c in 0 until nCols) colX[c + 1] = colX[c] + grid[c]
        val cells = ArrayList<CellInfo>()
        for ((r, tr) in rows.withIndex()) {
            var c = 0
            for (tc in tr.kids) {
                if (tc.localName != "tc") continue
                if (c >= nCols) break
                val span = (tc["gridSpan"]?.toIntOrNull() ?: 1).coerceIn(1, nCols - c)
                val rspan = (tc["rowSpan"]?.toIntOrNull() ?: 1).coerceIn(1, nRows - r)
                if (tc["hMerge"] != "1" && tc["vMerge"] != "1") cells.add(CellInfo(tc, r, c, span, rspan))
                c++
            }
        }
        val tblPr = tbl.kid("tblPr")
        fun flag(name: String) = tblPr?.get(name) == "1" || tblPr?.get(name) == "true"
        val styleId = tblPr?.kid("tableStyleId")?.text?.trim()
        val style = tblPr?.kid("tblStyle") ?: host.tableStyle(styleId) ?: builtIn(styleId)
        val parts = parts(style, nRows, nCols, flag("firstRow"), flag("lastRow"), flag("firstCol"), flag("lastCol"), flag("bandRow"), flag("bandCol"))

        val rowH = FloatArray(nRows) { r -> (rows[r]["h"]?.parseFloatOrNull() ?: 0f) / EMU_PER_PT }
        val layouts = HashMap<CellInfo, Triple<com.eayd.arkive.doc.flow.StaticLayout, Float, Float>>()
        for (cell in cells) {
            val tcPr = cell.node.kid("tcPr")
            val marL = emu(tcPr?.get("marL"), 7.2f)
            val marR = emu(tcPr?.get("marR"), 7.2f)
            val marT = emu(tcPr?.get("marT"), 3.6f)
            val marB = emu(tcPr?.get("marB"), 3.6f)
            val width = max(1f, colX[cell.col + cell.colSpan] - colX[cell.col] - marL - marR)
            val txBody = cell.node.kid("txBody")
            val applicable = parts.filter { cell.row in it.rows && cell.col in it.cols }
            val ctx = textContext(applicable, host)
            val paras = txBody?.let { TextBody.paragraphs(it, host.tableTextLevels().plus(it.kid("lstStyle")), ctx) }.orEmpty()
            val layout = BlockLayout.layout(paras, width)
            layouts[cell] = Triple(layout, marT, marB)
            if (cell.rowSpan == 1) rowH[cell.row] = max(rowH[cell.row], layout.height + marT + marB)
        }
        for (cell in cells) {
            if (cell.rowSpan <= 1) continue
            val (layout, marT, marB) = layouts[cell] ?: continue
            val need = layout.height + marT + marB
            var have = 0f
            for (r in cell.row until cell.row + cell.rowSpan) have += rowH[r]
            if (need > have) rowH[cell.row + cell.rowSpan - 1] += need - have
        }
        val rowY = FloatArray(nRows + 1)
        for (r in 0 until nRows) rowY[r + 1] = rowY[r] + rowH[r]

        val fills = ArrayList<Op>()
        val texts = ArrayList<Op>()
        val borders = ArrayList<Op>()
        tableBackground(tblPr, style, host)?.toFill(Box(0f, 0f, colX[nCols], rowY[nRows]))?.let {
            fills.add(ShapeOp(PathData.rect(0f, 0f, colX[nCols], rowY[nRows]), it))
        }
        for (cell in cells) {
            val x0 = colX[cell.col]
            val x1 = colX[cell.col + cell.colSpan]
            val y0 = rowY[cell.row]
            val y1 = rowY[cell.row + cell.rowSpan]
            val box = Box(x0, y0, x1, y1)
            val tcPr = cell.node.kid("tcPr")
            val applicable = parts.filter { cell.row in it.rows && cell.col in it.cols }
            val ownFill = tcPr?.kids?.firstOrNull { it.localName in FILLS }?.let { DrawingStyle.fillOf(it, host.theme, null, host::image, null) }
            val fill = ownFill ?: applicable.asReversed().firstNotNullOfOrNull { styleFill(it.node, host) }
            fill?.toFill(box)?.let { fills.add(ShapeOp(PathData.rect(box), it)) }
            val (layout, marT, marB) = layouts[cell] ?: continue
            val marL = emu(tcPr?.get("marL"), 7.2f)
            val avail = y1 - y0 - marT - marB
            val dy = when (tcPr?.get("anchor")) { "ctr" -> (avail - layout.height) / 2; "b" -> avail - layout.height; else -> 0f }
            val ops = ArrayList<Op>()
            layout.draw(ops, x0 + marL, y0 + marT + max(0f, dy), PageContext.NONE)
            texts.addAll(ops)
            fun edge(own: String, side: String, x0e: Float, y0e: Float, x1e: Float, y1e: Float, outer: (Part) -> Boolean) {
                val node = tcPr?.kid(own)
                val line = if (node != null) DrawingStyle.line(lnHolder(node), host.theme) else {
                    var found: LineSpec? = null
                    var decided = false
                    for (p in applicable.asReversed()) {
                        val bdr = p.node.kid("tcStyle")?.kid("tcBdr") ?: continue
                        val key = if (outer(p)) side else if (side == "left" || side == "right") "insideV" else "insideH"
                        val b = bdr.kid(key) ?: continue
                        found = borderLine(b, host)
                        decided = true
                        break
                    }
                    if (decided) found else null
                }
                if (line != null && line.width > 0f) borders.add(ShapeOp(PathData.line(x0e, y0e, x1e, y1e), null, line.toStroke()))
            }
            edge("lnL", "left", x0, y0, x0, y1) { cell.col == it.cols.first }
            edge("lnR", "right", x1, y0, x1, y1) { cell.col + cell.colSpan - 1 == it.cols.last }
            edge("lnT", "top", x0, y0, x1, y0) { cell.row == it.rows.first }
            edge("lnB", "bottom", x0, y1, x1, y1) { cell.row + cell.rowSpan - 1 == it.rows.last }
            tcPr?.kid("lnTlToBr")?.let { n -> DrawingStyle.line(lnHolder(n), host.theme)?.let { borders.add(ShapeOp(PathData.line(x0, y0, x1, y1), null, it.toStroke())) } }
            tcPr?.kid("lnBlToTr")?.let { n -> DrawingStyle.line(lnHolder(n), host.theme)?.let { borders.add(ShapeOp(PathData.line(x0, y1, x1, y0), null, it.toStroke())) } }
        }
        return listOf(Group(fills + texts + borders))
    }

    private val FILLS = setOf("noFill", "solidFill", "gradFill", "blipFill", "pattFill")

    private fun emu(v: String?, default: Float): Float = v?.parseFloatOrNull()?.div(EMU_PER_PT) ?: default

    /** a:lnL gibi bir düğüm DrawingStyle.line'ın beklediği "a:ln çocuklu" biçime: düğümün kendisi a:ln gibidir. */
    private fun lnHolder(n: XmlNode): XmlNode = XmlNode("a:spPr", emptyMap()).also { holder ->
        val ln = XmlNode("a:ln", n.attrs)
        ln.items.addAll(n.items)
        holder.items.add(ln)
    }

    private fun borderLine(b: XmlNode, host: ShapeHost): LineSpec? {
        b.kid("ln")?.let { return DrawingStyle.line(XmlNode("a:spPr", emptyMap()).also { it.items.add(b.kid("ln")!!) }, host.theme) }
        b.kid("lnRef")?.let { return DrawingStyle.line(null, host.theme, it) }
        return null
    }

    private fun styleFill(part: XmlNode, host: ShapeHost): FillSpec? {
        val fill = part.kid("tcStyle")?.kid("fill")
        if (fill != null) fill.kids.firstOrNull()?.let { return DrawingStyle.fillOf(it, host.theme, null, host::image, null) }
        part.kid("tcStyle")?.kid("fillRef")?.let { return DrawingStyle.fill(null, host.theme, it) }
        return null
    }

    private fun tableBackground(tblPr: XmlNode?, style: XmlNode?, host: ShapeHost): FillSpec? {
        tblPr?.kids?.firstOrNull { it.localName in FILLS }?.let { return DrawingStyle.fillOf(it, host.theme, null, host::image, null) }
        val bg = style?.kid("tblBg") ?: return null
        bg.kids.firstOrNull { it.localName in FILLS }?.let { return DrawingStyle.fillOf(it, host.theme, null, host::image, null) }
        bg.kid("fillRef")?.let { return DrawingStyle.fill(null, host.theme, it) }
        return null
    }

    /** Hücreye uyan stil bölümlerinin yazı biçimi (en özel bölüm kazanır). */
    private fun textContext(applicable: List<Part>, host: ShapeHost): TextContext {
        var bold: Boolean? = null
        var italic: Boolean? = null
        var color: Int? = null
        var fontRef: XmlNode? = null
        for (p in applicable.asReversed()) {
            val tx = p.node.kid("tcTxStyle") ?: continue
            if (bold == null) tx["b"]?.let { bold = it == "on" }
            if (italic == null) tx["i"]?.let { italic = it == "on" }
            if (color == null) color = DrawingColor.parse(tx, host.theme)
            if (fontRef == null) fontRef = tx.kid("fontRef")
        }
        val base = host.textContext(null)
        return TextContext(
            base.theme, fontRef?.let { f -> if (color != null) null else f }, base.images, base.slideNumber, base.dateText,
            defaultColor = color ?: fontRef?.let { DrawingColor.parse(it, host.theme) } ?: base.defaultColor,
            defaultSize = base.defaultSize,
            defaultBold = bold ?: false,
            defaultItalic = italic ?: false,
        )
    }

    private fun parts(
        style: XmlNode?, nRows: Int, nCols: Int,
        firstRow: Boolean, lastRow: Boolean, firstCol: Boolean, lastCol: Boolean, bandRow: Boolean, bandCol: Boolean,
    ): List<Part> {
        style ?: return emptyList()
        val all = 0 until nRows
        val allCols = 0 until nCols
        val out = ArrayList<Part>()
        style.kid("wholeTbl")?.let { out.add(Part(it, all, allCols)) }
        val r0 = if (firstRow) 1 else 0
        val r1 = if (lastRow) nRows - 2 else nRows - 1
        val c0 = if (firstCol) 1 else 0
        val c1 = if (lastCol) nCols - 2 else nCols - 1
        if (bandCol) {
            for (c in c0..c1) {
                val name = if ((c - c0) % 2 == 0) "band1V" else "band2V"
                style.kid(name)?.let { out.add(Part(it, all, c..c)) }
            }
        }
        if (bandRow) {
            for (r in r0..r1) {
                val name = if ((r - r0) % 2 == 0) "band1H" else "band2H"
                style.kid(name)?.let { out.add(Part(it, r..r, allCols)) }
            }
        }
        if (firstCol) style.kid("firstCol")?.let { out.add(Part(it, all, 0..0)) }
        if (lastCol) style.kid("lastCol")?.let { out.add(Part(it, all, nCols - 1 until nCols)) }
        if (firstRow) style.kid("firstRow")?.let { out.add(Part(it, 0..0, allCols)) }
        if (lastRow) style.kid("lastRow")?.let { out.add(Part(it, nRows - 1 until nRows, allCols)) }
        if (firstRow && firstCol) style.kid("nwCell")?.let { out.add(Part(it, 0..0, 0..0)) }
        if (firstRow && lastCol) style.kid("neCell")?.let { out.add(Part(it, 0..0, nCols - 1 until nCols)) }
        if (lastRow && firstCol) style.kid("swCell")?.let { out.add(Part(it, nRows - 1 until nRows, 0..0)) }
        if (lastRow && lastCol) style.kid("seCell")?.let { out.add(Part(it, nRows - 1 until nRows, nCols - 1 until nCols)) }
        return out
    }

    /** PowerPoint'in yerleşik "Orta Stil 2" ailesi; tableStyles.xml'de tanımı olmayan tablolar için. */
    private fun builtIn(id: String?): XmlNode? {
        val accent = MEDIUM2[id?.uppercase()] ?: return null
        return cache.getOrPut(accent) { Xml.parse(medium2(accent).toByteArray()) }
    }

    private val cache = java.util.concurrent.ConcurrentHashMap<String, XmlNode>()

    private val MEDIUM2 = mapOf(
        "{073A0DAA-6AF3-43AB-8588-CEC1D06C72B9}" to "dk1",
        "{5C22544A-7EE6-4342-B048-85BDC9FD1C3A}" to "accent1",
        "{21E4AEA4-8DFA-4A89-87EB-49C32662AFE8}" to "accent2",
        "{F5AB1C69-6EDB-4FF4-983F-18BD219EF322}" to "accent3",
        "{00A15C55-8517-42AA-B614-E9B94910E393}" to "accent4",
        "{7DF18680-E054-41AD-8BC1-D1AEF772440D}" to "accent5",
        "{93296810-A885-4BE3-A3E7-6D5BEEA58F35}" to "accent6",
    )

    private fun medium2(accent: String): String {
        fun ln(w: Int) = """<a:ln w="$w" cmpd="sng"><a:solidFill><a:schemeClr val="lt1"/></a:solidFill></a:ln>"""
        val white = ln(12700)
        val txLight = """<a:tcTxStyle b="on"><a:fontRef idx="minor"><a:prstClr val="black"/></a:fontRef><a:schemeClr val="lt1"/></a:tcTxStyle>"""
        val solid = """<a:fill><a:solidFill><a:schemeClr val="$accent"/></a:solidFill></a:fill>"""
        fun tint(v: Int) = """<a:fill><a:solidFill><a:schemeClr val="$accent"><a:tint val="$v"/></a:schemeClr></a:solidFill></a:fill>"""
        return """<a:tblStyle xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main">""" +
            """<a:wholeTbl><a:tcTxStyle><a:fontRef idx="minor"><a:prstClr val="black"/></a:fontRef><a:schemeClr val="dk1"/></a:tcTxStyle>""" +
            """<a:tcStyle><a:tcBdr><a:left>$white</a:left><a:right>$white</a:right><a:top>$white</a:top><a:bottom>$white</a:bottom>""" +
            """<a:insideH>$white</a:insideH><a:insideV>$white</a:insideV></a:tcBdr>${tint(20000)}</a:tcStyle></a:wholeTbl>""" +
            """<a:band1H><a:tcStyle><a:tcBdr/>${tint(40000)}</a:tcStyle></a:band1H>""" +
            """<a:band1V><a:tcStyle><a:tcBdr/>${tint(40000)}</a:tcStyle></a:band1V>""" +
            """<a:lastCol>$txLight<a:tcStyle><a:tcBdr/>$solid</a:tcStyle></a:lastCol>""" +
            """<a:firstCol>$txLight<a:tcStyle><a:tcBdr/>$solid</a:tcStyle></a:firstCol>""" +
            """<a:lastRow>$txLight<a:tcStyle><a:tcBdr><a:top>${ln(38100)}</a:top></a:tcBdr>$solid</a:tcStyle></a:lastRow>""" +
            """<a:firstRow>$txLight<a:tcStyle><a:tcBdr><a:bottom>${ln(38100)}</a:bottom></a:tcBdr>$solid</a:tcStyle></a:firstRow>""" +
            """</a:tblStyle>"""
    }
}
