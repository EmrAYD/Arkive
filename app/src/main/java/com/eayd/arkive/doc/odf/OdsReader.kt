package com.eayd.arkive.doc.odf

import com.eayd.arkive.doc.flow.BorderLine
import com.eayd.arkive.doc.flow.BorderStyle
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.sheet.Anchor
import com.eayd.arkive.doc.sheet.Cell
import com.eayd.arkive.doc.sheet.CellBorders
import com.eayd.arkive.doc.sheet.CellError
import com.eayd.arkive.doc.sheet.CellFill
import com.eayd.arkive.doc.sheet.CellFont
import com.eayd.arkive.doc.sheet.CellRange
import com.eayd.arkive.doc.sheet.CellStyle
import com.eayd.arkive.doc.sheet.ColorScale
import com.eayd.arkive.doc.sheet.ColumnInfo
import com.eayd.arkive.doc.sheet.CondFormat
import com.eayd.arkive.doc.sheet.CondRule
import com.eayd.arkive.doc.sheet.DataBar
import com.eayd.arkive.doc.sheet.DiffStyle
import com.eayd.arkive.doc.sheet.Edge
import com.eayd.arkive.doc.sheet.HAlign
import com.eayd.arkive.doc.sheet.IconSet
import com.eayd.arkive.doc.sheet.LineKind
import com.eayd.arkive.doc.sheet.RichText
import com.eayd.arkive.doc.sheet.Row
import com.eayd.arkive.doc.sheet.Sheet
import com.eayd.arkive.doc.sheet.SheetLayout
import com.eayd.arkive.doc.sheet.SheetObject
import com.eayd.arkive.doc.sheet.SheetVml
import com.eayd.arkive.doc.sheet.Threshold
import com.eayd.arkive.doc.sheet.VAlign
import com.eayd.arkive.doc.sheet.Workbook
import com.eayd.arkive.doc.sheet.XlsxReader
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import com.eayd.arkive.doc.xml.parseFloatOrNull
import com.eayd.arkive.i18n.Txt
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * OpenDocument elektronik tablosu (.ods, .ots): hücre değerleri ve dosyadaki görünen yazıları, hücre stilleri
 * (yazı tipi, dolgu, kenarlık, hizalama, kaydırma, döndürme), sütun ve satır boyutları, birleştirmeler, gizli
 * satır/sütun/sayfalar, koşullu biçimler (koşul, renk ölçeği, veri çubuğu, simge kümesi), notlar ve çizimler
 * (resim, şekil, grafik yedek resmi).
 */
object OdsReader {

    fun read(pkg: OpcPackage): Workbook {
        val content = pkg.xml("content.xml", keepWhitespace = true) ?: throw DocFormatException(Txt.docs.odfUnreadable)
        val styles = pkg.xml("styles.xml", keepWhitespace = true)
        return Reader(pkg, content, styles).read()
    }

    private class Reader(val pkg: OpcPackage, val content: XmlNode, stylesRoot: XmlNode?) {
        val shapes = OdpConverter(pkg, content, stylesRoot)
        val st = shapes.styles
        val cellStyles = ArrayList<CellStyle>()
        val styleIndex = HashMap<String, Int>()
        val dataStyles = HashMap<String, XmlNode>()
        lateinit var defaultFont: CellFont
        var cells = 0
        var truncated = false
        var incomplete = false
        var nullDate: LocalDate = LocalDate.of(1899, 12, 30)
        val gridBySheet = HashMap<String, Boolean>()
        var showGrid = true

        fun read(): Workbook {
            for (r in listOfNotNull(content, shapes.stylesRoot)) {
                for (c in listOfNotNull(r.child("office:automatic-styles"), r.child("office:styles"))) {
                    for (k in c.kids) if (k.name.startsWith("number:")) k["style:name"]?.let { dataStyles[it] = k }
                }
            }
            settings()
            defaultFont = font(st.props("table-cell", "Default", "text-properties"), CellFont("Liberation Sans", 10f))
            cellStyles.add(style("Default"))
            styleIndex["Default"] = 0
            val sheetRoot = content.child("office:body")?.child("office:spreadsheet") ?: throw DocFormatException(Txt.docs.odfUnreadable)
            sheetRoot.child("table:calculation-settings")?.child("table:null-date")?.get("table:date-value")?.let { v ->
                runCatching { nullDate = LocalDate.parse(v.take(10)) }
            }
            val sheets = ArrayList<Sheet>()
            for (t in sheetRoot.children("table:table")) {
                runCatching { sheets.add(sheet(t)) }.onFailure {
                    if (it is OutOfMemoryError) throw it
                    incomplete = true
                }
            }
            if (sheets.isEmpty()) throw DocFormatException(Txt.docs.odfUnreadable)
            return Workbook(sheets, cellStyles, false, "ods", defaultFont, incomplete = truncated || incomplete || shapes.incompleteDrawing)
        }

        private fun settings() {
            val root = runCatching { pkg.xml("settings.xml") }.getOrNull() ?: return
            fun bool(n: XmlNode, name: String): Boolean? = n.kids.firstOrNull { it.name == "config:config-item" && it["config:name"] == name }?.deepText()?.trim()?.let { it == "true" }
            fun walk(n: XmlNode, depth: Int) {
                if (depth > 8) return
                for (k in n.kids) {
                    if (k.name == "config:config-item-map-named" && k["config:name"] == "Tables") {
                        for (e in k.kids) e["config:name"]?.let { name -> bool(e, "ShowGrid")?.let { gridBySheet[name] = it } }
                    } else if (k.name == "config:config-item-map-entry" && depth <= 5) {
                        bool(k, "ShowGrid")?.let { if (gridBySheet.isEmpty()) showGrid = it }
                        walk(k, depth + 1)
                    } else walk(k, depth + 1)
                }
            }
            walk(root, 0)
        }

        private fun fontName(tp: Map<String, String>): String? =
            tp["style:font-name"]?.let { st.fonts[it]?.first ?: it } ?: tp["fo:font-family"]?.trim('\'', '"')

        private fun font(tp: Map<String, String>, base: CellFont): CellFont = CellFont(
            fontName(tp) ?: base.name,
            OdfUnits.length(tp["fo:font-size"])?.takeIf { it > 0f } ?: base.size,
            bold = tp["fo:font-weight"]?.let { it == "bold" || (it.toIntOrNull() ?: 400) >= 600 } ?: base.bold,
            italic = tp["fo:font-style"]?.let { it == "italic" || it == "oblique" } ?: base.italic,
            underline = tp["style:text-underline-style"]?.let {
                if (it == "none") Underline.None else if (tp["style:text-underline-type"] == "double") Underline.Double else Underline.Single
            } ?: base.underline,
            strike = tp["style:text-line-through-style"]?.let { it != "none" } ?: base.strike,
            color = tp["fo:color"]?.let { OdfUnits.color(it) } ?: base.color,
            vertAlign = tp["style:text-position"]?.let {
                when {
                    it.startsWith("super") || it.startsWith("33%") -> VertAlign.Super
                    it.startsWith("sub") || it.startsWith("-") -> VertAlign.Sub
                    else -> VertAlign.Baseline
                }
            } ?: base.vertAlign,
            outline = tp["style:text-outline"] == "true", shadow = tp["fo:text-shadow"]?.let { it != "none" } ?: false,
        )

        private fun edge(b: BorderLine?): Edge? {
            b ?: return null
            val kind = when (b.style) {
                BorderStyle.Double -> LineKind.Double
                BorderStyle.Dotted -> LineKind.Dotted
                BorderStyle.Dashed -> if (b.width >= 1.5f) LineKind.MediumDashed else LineKind.Dashed
                else -> when {
                    b.width < 1.2f -> LineKind.Thin
                    b.width < 2.2f -> LineKind.Medium
                    else -> LineKind.Thick
                }
            }
            return Edge(kind, b.color)
        }

        private fun borders(cp: Map<String, String>): CellBorders? {
            fun side(s: String) = edge(OdfUnits.border(cp["fo:border-$s"] ?: cp["fo:border"], cp["style:border-line-width-$s"] ?: cp["style:border-line-width"]))
            return CellBorders(
                side("left"), side("right"), side("top"), side("bottom"),
                edge(OdfUnits.border(cp["style:diagonal-bl-tr"])), edge(OdfUnits.border(cp["style:diagonal-tl-br"])),
            ).takeIf { !it.isEmpty }
        }

        private fun style(name: String): CellStyle {
            val cp = st.props("table-cell", name, "table-cell-properties")
            val pp = st.props("table-cell", name, "paragraph-properties")
            val tp = st.props("table-cell", name, "text-properties")
            val f = font(tp, CellFont("Liberation Sans", 10f))
            val fixed = cp["style:text-align-source"] != "value-type"
            val rot = cp["style:rotation-angle"]?.removeSuffix("deg")?.trim()?.parseFloatOrNull()?.toInt()?.mod(360) ?: 0
            return CellStyle(
                font = f,
                fill = OdfUnits.color(cp["fo:background-color"])?.let { CellFill.Solid(it) },
                borders = borders(cp),
                format = null,
                hAlign = if (!fixed) HAlign.General else when (pp["fo:text-align"]) {
                    "start", "left" -> HAlign.Left
                    "center" -> HAlign.Center
                    "end", "right" -> HAlign.Right
                    "justify" -> HAlign.Justify
                    else -> if (cp["style:repeat-content"] == "true") HAlign.Fill else HAlign.General
                },
                vAlign = when (cp["style:vertical-align"]) { "top" -> VAlign.Top; "middle" -> VAlign.Center; else -> VAlign.Bottom },
                wrap = cp["fo:wrap-option"] == "wrap",
                indent = ((OdfUnits.length(pp["fo:margin-left"]) ?: 0f) / 9f).toInt().coerceIn(0, 15),
                rotation = when {
                    cp["style:direction"] == "ttb" -> 255
                    rot in 1..90 -> rot
                    rot >= 270 -> 90 + (360 - rot)
                    else -> 0
                },
                shrink = cp["style:shrink-to-fit"] == "true",
                rtl = pp["style:writing-mode"]?.startsWith("rl") == true,
            )
        }

        fun styleOf(name: String?): Int {
            name ?: return 0
            return styleIndex.getOrPut(name) {
                cellStyles.add(style(name))
                cellStyles.size - 1
            }
        }

        /** Sayı stilinin koşullu eşlemesine göre değerin rengi (ör. eksiler kırmızı). */
        private fun numberColor(cellStyle: String?, value: Double): Int? {
            val ds = st.style("table-cell", cellStyle)?.node?.get("style:data-style-name")
                ?: cellStyle?.let { n -> st.styleChain("table-cell", n).firstNotNullOfOrNull { it.node["style:data-style-name"] } }
                ?: return null
            var node = dataStyles[ds] ?: return null
            for (m in node.children("style:map")) {
                val cond = m["style:condition"] ?: continue
                if (condition(cond, value)) {
                    node = dataStyles[m["style:apply-style-name"]] ?: node
                    break
                }
            }
            return node.child("style:text-properties")?.get("fo:color")?.let { OdfUnits.color(it) }
        }

        private fun condition(c: String, v: Double): Boolean {
            val m = Regex("value\\(\\)\\s*(<=|>=|!=|<>|=|<|>)\\s*(-?[0-9.Ee+-]+)").find(c) ?: return false
            val n = m.groupValues[2].parseDoubleOrNull() ?: return false
            return when (m.groupValues[1]) {
                "<" -> v < n; ">" -> v > n; "<=" -> v <= n; ">=" -> v >= n; "=" -> v == n; else -> v != n
            }
        }

        private class ColAcc(val width: Float?, val hidden: Boolean, val style: String?)

        private fun sheet(t: XmlNode): Sheet {
            val name = t["table:name"] ?: "Sheet"
            val tableProps = st.props("table", t["table:style-name"], "table-properties")
            val hidden = tableProps["table:display"] == "false"
            val tab = OdfUnits.color(tableProps["tableooo:tab-color"] ?: tableProps["table:tab-color"])
            val cols = ArrayList<Pair<IntRange, ColAcc>>()
            val rows = ArrayList<Row>()
            val merges = ArrayList<CellRange>()
            val notes = HashSet<Long>()
            val objects = ArrayList<Pair<XmlNode, Pair<Int, Int>?>>()
            val visibleNotes = ArrayList<Triple<XmlNode, Int, Int>>()
            var colIndex = 0
            var rowIndex = 0
            val colStyles = ArrayList<String?>()
            fun columns(n: XmlNode) {
                for (k in n.kids) when (k.name) {
                    "table:table-column" -> {
                        val rep = (k["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, SheetLayout.MAX_COLS)
                        val cp = st.props("table-column", k["table:style-name"], "table-column-properties")
                        val acc = ColAcc(OdfUnits.length(cp["style:column-width"]), k["table:visibility"].let { it == "collapse" || it == "filter" }, k["table:default-cell-style-name"])
                        val last = minOf(colIndex + rep - 1, SheetLayout.MAX_COLS - 1)
                        if (colIndex <= last) cols.add(colIndex..last to acc)
                        if (colStyles.size < 1024) for (c in colIndex..minOf(last, colIndex + 1024)) if (colStyles.size == c) colStyles.add(acc.style)
                        colIndex = last + 1
                    }
                    "table:table-columns", "table:table-header-columns", "table:table-column-group" -> columns(k)
                }
            }
            fun colStyle(c: Int): String? = colStyles.getOrNull(c) ?: cols.lastOrNull { c in it.first }?.second?.style
            fun addCell(cell: XmlNode, c: Int, crep: Int, r: Int, list: MutableList<Cell>) {
                val own = cell["table:style-name"]
                val value = value(cell)
                val text = if (value is Double || value is Boolean) cellText(cell, plain = true) as? String else null
                fun styleAt(col: Int): Int {
                    val styleName = own ?: colStyle(col)
                    var idx = styleOf(styleName)
                    if (value is Double) numberColor(styleName, value)?.let { color ->
                        idx = styleIndex.getOrPut("$styleName#$color") {
                            val b = cellStyles[idx]
                            cellStyles.add(CellStyle(b.font.with(color = color), b.fill, b.borders, b.format, b.hAlign, b.vAlign, b.wrap, b.indent, b.rotation, b.shrink, b.rtl))
                            cellStyles.size - 1
                        }
                    }
                    return idx
                }
                val first = styleAt(c)
                val copies = when {
                    value != null -> minOf(crep, 1024)
                    own == null -> minOf(crep, 256)
                    first != 0 && crep <= 256 -> crep
                    first != 0 -> 1
                    else -> 0
                }
                for (k2 in 0 until minOf(copies, SheetLayout.MAX_COLS - c)) {
                    val idx = if (k2 == 0) first else if (own != null) first else styleAt(c + k2)
                    if (value == null && idx == 0) continue
                    if (cells >= XlsxReader.MAX_CELLS) { truncated = true; break }
                    list.add(Cell(c + k2, idx, value, text = text))
                    cells++
                }
                val spanC = cell["table:number-columns-spanned"]?.toIntOrNull() ?: 1
                val spanR = cell["table:number-rows-spanned"]?.toIntOrNull() ?: 1
                if (spanC > 1 || spanR > 1) merges.add(CellRange(r, c, r + spanR - 1, c + spanC - 1))
                cell.child("office:annotation")?.let { a ->
                    notes.add(CellRange.key(r, c))
                    if (a["office:display"] == "true") visibleNotes.add(Triple(a, r, c))
                }
                for (d in cell.kids) if (d.name.startsWith("draw:")) objects.add(d to (r to c))
            }
            fun row(k: XmlNode) {
                val rep = (k["table:number-rows-repeated"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
                val rp = st.props("table-row", k["table:style-name"], "table-row-properties")
                val height = OdfUnits.length(rp["style:row-height"])
                val rowHidden = k["table:visibility"].let { it == "collapse" || it == "filter" }
                val list = ArrayList<Cell>()
                var c = 0
                for (n in k.kids) {
                    if (n.name != "table:table-cell" && n.name != "table:covered-table-cell") continue
                    val crep = (n["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
                    if (c >= SheetLayout.MAX_COLS) break
                    if (n.name == "table:table-cell") addCell(n, c, crep, rowIndex, list)
                    c += crep
                }
                val reps = if (list.isNotEmpty()) minOf(rep, 4096) else if (height != null || rowHidden) minOf(rep, 10_000) else 0
                for (rr in 0 until reps) {
                    val ri = rowIndex + rr
                    if (ri >= SheetLayout.MAX_ROWS) break
                    rows.add(Row(ri, height, rowHidden, null, if (rr == 0 || list.isNotEmpty()) list else emptyList()))
                }
                rowIndex += rep
            }
            fun rows(n: XmlNode) {
                for (k in n.kids) {
                    if (rowIndex >= SheetLayout.MAX_ROWS) return
                    when (k.name) {
                        "table:table-row" -> row(k)
                        "table:table-rows", "table:table-header-rows", "table:table-row-group" -> rows(k)
                        "table:shapes" -> for (d in k.kids) objects.add(d to null)
                    }
                }
            }
            columns(t)
            rows(t)
            for (k in t.kids) if (k.name == "table:shapes") for (d in k.kids) objects.add(d to null)
            val defWidth = 64f
            val defHeight = XlsxReader.defaultRowHeight(defaultFont).coerceAtLeast(12.8f)
            val columns = cols.map { (range, acc) -> ColumnInfo(range.first, range.last, acc.width, acc.hidden, acc.style?.let { styleOf(it) }?.takeIf { it != 0 }) }
            val sortedRows = rows.sortedBy { it.index }
            val rowMap = HashMap<Int, Row>(sortedRows.size * 2)
            for (r in sortedRows) rowMap[r.index] = r
            fun colWidth(c: Int): Float {
                val info = columns.lastOrNull { c in it.first..it.last }
                return if (info?.hidden == true) 0f else info?.width ?: defWidth
            }
            fun rowHeight(r: Int): Float {
                val row = rowMap[r]
                return if (row?.hidden == true) 0f else row?.height ?: defHeight
            }
            fun x(c: Int): Float {
                var s = 0f
                for (k in 0 until minOf(c, SheetLayout.MAX_COLS)) s += colWidth(k)
                return s
            }
            fun y(r: Int): Float {
                var s = 0f
                for (k in 0 until minOf(r, 200_000)) s += rowHeight(k)
                return s
            }
            val sheetObjects = ArrayList<SheetObject>()
            val forms = t.child("office:forms")
            for ((n, cell) in objects) sheetObject(n, cell, forms, ::x, ::y)?.let { sheetObjects.add(it) }
            for ((a, r, c) in visibleNotes) note(a, r, c, ::x, ::y)?.let { sheetObjects.add(it) }
            return Sheet(
                name = name, hidden = hidden, rows = sortedRows, columns = columns, defaultColumnWidth = defWidth,
                defaultRowHeight = defHeight, merges = merges, showGrid = gridBySheet[name] ?: showGrid,
                objects = sheetObjects, condFormats = condFormats(t), comments = notes, tabColor = tab,
            )
        }

        /** Çizim: bitiş hücresi verilmişse oradan geriye, yoksa sayfaya göre svg:x/svg:y. */
        private fun sheetObject(n: XmlNode, cell: Pair<Int, Int>?, forms: XmlNode?, x: (Int) -> Float, y: (Int) -> Float): SheetObject? {
            if (!n.name.startsWith("draw:")) return null
            val b = bounds(n, 0) ?: return null
            if (b[2] - b[0] <= 0f && b[3] - b[1] <= 0f) return null
            val ox = b[0]
            val oy = b[1]
            val w = b[2] - b[0]
            val h = b[3] - b[1]
            val end = n["table:end-cell-address"]?.let { parseCell(it) }
            val left: Float
            val top: Float
            if (end != null && cell != null) {
                left = x(end.second) + (OdfUnits.length(n["table:end-x"]) ?: 0f) - w
                top = y(end.first) + (OdfUnits.length(n["table:end-y"]) ?: 0f) - h
            } else if (cell != null) {
                left = x(cell.second) + ox
                top = y(cell.first) + oy
            } else {
                left = ox
                top = oy
            }
            val node = n
            return SheetObject(Anchor.Absolute(maxOf(0f, left), maxOf(0f, top), maxOf(w, 1f), maxOf(h, 1f))) { _, _ ->
                val ops = shapes.drawShape(node, forms)
                if (ops.isEmpty()) ops else listOf(Group(ops, Affine.translate(-ox, -oy)))
            }
        }

        /**
         * Şeklin kutusu: sol, üst, sağ, alt (dönüşümle döndürülmüş köşeler dahil). Grupta çocukların birleşimi.
         */
        private fun bounds(n: XmlNode, depth: Int): FloatArray? {
            if (n.name == "draw:g") {
                if (depth > 10) return null
                var out: FloatArray? = null
                for (k in n.kids) {
                    val b = bounds(k, depth + 1) ?: continue
                    out = out?.let {
                        floatArrayOf(minOf(it[0], b[0]), minOf(it[1], b[1]), maxOf(it[2], b[2]), maxOf(it[3], b[3]))
                    } ?: b
                }
                return out
            }
            if (n.name == "draw:line" || n.name == "draw:connector" || n.name == "draw:measure") {
                val x1 = OdfUnits.length(n["svg:x1"]) ?: return null
                val y1 = OdfUnits.length(n["svg:y1"]) ?: return null
                val x2 = OdfUnits.length(n["svg:x2"]) ?: x1
                val y2 = OdfUnits.length(n["svg:y2"]) ?: y1
                return floatArrayOf(minOf(x1, x2), minOf(y1, y2), maxOf(x1, x2) + 1f, maxOf(y1, y2) + 1f)
            }
            val w = OdfUnits.length(n["svg:width"]) ?: return null
            val h = OdfUnits.length(n["svg:height"]) ?: return null
            val m = shapes.placementOf(n)
            val box = m.mapBox(Box(0f, 0f, w, h))
            return floatArrayOf(box.left, box.top, box.right, box.bottom)
        }

        private fun note(a: XmlNode, r: Int, c: Int, x: (Int) -> Float, y: (Int) -> Float): SheetObject? {
            val w = OdfUnits.length(a["svg:width"]) ?: 120f
            val h = OdfUnits.length(a["svg:height"]) ?: 60f
            val left = OdfUnits.length(a["svg:x"]) ?: (x(c + 1) + 10f)
            val top = OdfUnits.length(a["svg:y"]) ?: maxOf(0f, y(r) - 8f)
            val text = a.children("text:p").joinToString("\n") { it.deepText() }
            val fill = st.props("graphic", a["draw:style-name"], "graphic-properties")["draw:fill-color"]?.let { OdfUnits.color(it) } ?: SheetVml.NOTE_FILL
            return SheetObject(Anchor.Absolute(left, top, w, h), callout = CellRange.key(r, c)) { cw, ch -> SheetVml.note(text, fill, true, cw, ch) }
        }

        /** "Sheet1.B12" / "'Sayfa 1'.$B$12" → (satır, sütun). */
        private fun parseCell(a: String): Pair<Int, Int>? {
            val ref = a.substringAfterLast('.').replace("$", "")
            return CellRange.cell(ref)
        }

        private fun value(cell: XmlNode): Any? {
            return when (cell["office:value-type"] ?: cell["calcext:value-type"]) {
                "float", "percentage", "currency" -> cell["office:value"]?.parseDoubleOrNull()
                "date" -> cell["office:date-value"]?.let { date(it) }
                "time" -> cell["office:time-value"]?.let { time(it) }
                "boolean" -> cell["office:boolean-value"]?.let { it == "true" || it == "1" }
                "string" -> cell["office:string-value"] ?: cellText(cell, plain = false)
                "error" -> CellError(cellText(cell, plain = true) as? String ?: "#VALUE!")
                null -> {
                    val t = cellText(cell, plain = false)
                    if (t is String && t.isEmpty()) null else t
                }
                else -> cellText(cell, plain = false)
            }
        }

        private fun date(v: String): Double? = runCatching {
            if (v.length > 10) {
                val dt = LocalDateTime.parse(v.take(19))
                val days = dt.toLocalDate().toEpochDay() - nullDate.toEpochDay()
                days + dt.toLocalTime().toSecondOfDay() / 86400.0
            } else (LocalDate.parse(v).toEpochDay() - nullDate.toEpochDay()).toDouble()
        }.getOrNull()

        private fun time(v: String): Double? = runCatching { Duration.parse(v).toMillis() / 86_400_000.0 }.getOrNull()

        /** Hücrenin yazısı: paragraflar satır sonuyla; biçimli parçalar varsa [RichText]. */
        private fun cellText(cell: XmlNode, plain: Boolean): Any {
            val runs = ArrayList<Pair<String, CellFont?>>()
            var rich = false
            fun add(s: String, f: CellFont?) {
                if (s.isEmpty()) return
                if (f != null) rich = true
                runs.add(s to f)
            }
            fun walk(n: XmlNode, f: CellFont?, depth: Int) {
                if (depth > 30) return
                for (item in n.items) {
                    if (item is String) { add(item.replace('\n', ' '), f); continue }
                    val k = item as? XmlNode ?: continue
                    when (k.name) {
                        "text:s" -> add(" ".repeat((k["text:c"]?.toIntOrNull() ?: 1).coerceIn(1, 1000)), f)
                        "text:tab" -> add("\t", f)
                        "text:line-break" -> add("\n", f)
                        "text:span" -> {
                            val tp = st.props("text", k["text:style-name"], "text-properties")
                            walk(k, if (tp.isEmpty() || plain) f else font(tp, f ?: defaultFont), depth + 1)
                        }
                        "office:annotation", "office:annotation-end" -> Unit
                        else -> if (!k.name.startsWith("draw:")) walk(k, f, depth + 1)
                    }
                }
            }
            var first = true
            for (p in cell.kids) {
                if (p.name != "text:p" && p.name != "text:h" && p.name != "text:list") continue
                if (!first) add("\n", null)
                first = false
                walk(p, null, 0)
            }
            if (!rich || plain) return runs.joinToString("") { it.first }
            return RichText(runs)
        }

        /** calcext koşullu biçimleri. */
        private fun condFormats(t: XmlNode): List<CondFormat> {
            val root = t.child("calcext:conditional-formats") ?: return emptyList()
            val out = ArrayList<CondFormat>()
            var priority = 1
            for (cf in root.children("calcext:conditional-format")) {
                val ranges = (cf["calcext:target-range-address"] ?: continue).split(' ').mapNotNull { range(it) }
                if (ranges.isEmpty()) continue
                val rules = ArrayList<CondRule>()
                for (k in cf.kids) runCatching { rule(k, priority++)?.let { rules.add(it) } }
                if (rules.isNotEmpty()) out.add(CondFormat(ranges, rules))
            }
            return out
        }

        private fun range(a: String): CellRange? {
            val parts = a.split(':')
            val s = parseCell(parts[0]) ?: return null
            val e = parts.getOrNull(1)?.let { parseCell(it) } ?: s
            return CellRange(minOf(s.first, e.first), minOf(s.second, e.second), maxOf(s.first, e.first), maxOf(s.second, e.second))
        }

        private fun threshold(e: XmlNode): Threshold {
            val type = when (e["calcext:type"]) {
                "minimum", "auto-minimum" -> "min"
                "maximum", "auto-maximum" -> "max"
                "percent" -> "percent"
                "percentile" -> "percentile"
                "formula" -> "formula"
                else -> "num"
            }
            return Threshold(type, e["calcext:value"]?.let { formula(it) })
        }

        /** ODF formülü → Excel yazımı: [.A1] → A1, [$Sayfa.A1:.B2] → Sayfa!A1:B2, ";" → ",". */
        private fun formula(f: String): String {
            var s = f.removePrefix("of:").removePrefix("=")
            s = Regex("\\[\\$?'?([^\\].']*)'?\\.([^\\]:]+)(?::\\$?'?[^\\].']*'?\\.([^\\]]+))?]").replace(s) { m ->
                val sheet = m.groupValues[1].takeIf { it.isNotEmpty() }?.let { "'${it.replace("'", "''")}'!" }.orEmpty()
                sheet + m.groupValues[2] + (m.groupValues[3].takeIf { it.isNotEmpty() }?.let { ":$it" }.orEmpty())
            }
            return s.replace(';', ',')
        }

        private fun diff(styleName: String?): DiffStyle? {
            val s = st.style("table-cell", styleName) ?: return null
            val cp = s.props["table-cell-properties"].orEmpty()
            val tp = s.props["text-properties"].orEmpty()
            return DiffStyle(
                bold = tp["fo:font-weight"]?.let { it == "bold" || (it.toIntOrNull() ?: 400) >= 600 },
                italic = tp["fo:font-style"]?.let { it == "italic" },
                underline = tp["style:text-underline-style"]?.let { if (it == "none") Underline.None else Underline.Single },
                strike = tp["style:text-line-through-style"]?.let { it != "none" },
                color = tp["fo:color"]?.let { OdfUnits.color(it) },
                fill = cp["fo:background-color"]?.let { OdfUnits.color(it) }?.let { CellFill.Solid(it) },
                borders = borders(cp),
                format = null,
            )
        }

        private fun rule(k: XmlNode, priority: Int): CondRule? = when (k.name) {
            "calcext:condition" -> {
                val v = (k["calcext:value"] ?: "").trim()
                val dxf = diff(k["calcext:apply-style-name"])
                fun args(prefix: String): List<String> = splitArgs(v.removePrefix(prefix).removePrefix("(").removeSuffix(")")).map { formula(it) }
                when {
                    v.startsWith("between(") -> CondRule("cellIs", priority, false, dxf, "between", args("between"))
                    v.startsWith("not-between(") -> CondRule("cellIs", priority, false, dxf, "notBetween", args("not-between"))
                    v.startsWith("formula-is(") -> CondRule("expression", priority, false, dxf, formulas = args("formula-is"))
                    v.startsWith("begins-with(") -> CondRule("beginsWith", priority, false, dxf, text = args("begins-with").firstOrNull()?.trim('"'))
                    v.startsWith("ends-with(") -> CondRule("endsWith", priority, false, dxf, text = args("ends-with").firstOrNull()?.trim('"'))
                    v.startsWith("contains-text(") -> CondRule("containsText", priority, false, dxf, text = args("contains-text").firstOrNull()?.trim('"'))
                    v.startsWith("not-contains-text(") -> CondRule("notContainsText", priority, false, dxf, text = args("not-contains-text").firstOrNull()?.trim('"'))
                    v == "duplicate" -> CondRule("duplicateValues", priority, false, dxf)
                    v == "unique" -> CondRule("uniqueValues", priority, false, dxf)
                    v == "error" -> CondRule("containsErrors", priority, false, dxf)
                    v == "no-error" -> CondRule("notContainsErrors", priority, false, dxf)
                    v.startsWith("top-elements(") -> CondRule("top10", priority, false, dxf, rank = args("top-elements").firstOrNull()?.toIntOrNull() ?: 10)
                    v.startsWith("bottom-elements(") -> CondRule("top10", priority, false, dxf, rank = args("bottom-elements").firstOrNull()?.toIntOrNull() ?: 10, bottom = true)
                    v.startsWith("top-percent(") -> CondRule("top10", priority, false, dxf, rank = args("top-percent").firstOrNull()?.toIntOrNull() ?: 10, percent = true)
                    v.startsWith("bottom-percent(") -> CondRule("top10", priority, false, dxf, rank = args("bottom-percent").firstOrNull()?.toIntOrNull() ?: 10, percent = true, bottom = true)
                    v == "above-average" -> CondRule("aboveAverage", priority, false, dxf)
                    v == "below-average" -> CondRule("aboveAverage", priority, false, dxf, aboveAverage = false)
                    v == "above-equal-average" -> CondRule("aboveAverage", priority, false, dxf, equalAverage = true)
                    v == "below-equal-average" -> CondRule("aboveAverage", priority, false, dxf, aboveAverage = false, equalAverage = true)
                    else -> {
                        val m = Regex("^(<=|>=|!=|=|<|>)(.*)$").find(v) ?: return null
                        val op = when (m.groupValues[1]) {
                            "<=" -> "lessThanOrEqual"; ">=" -> "greaterThanOrEqual"; "!=" -> "notEqual"; "=" -> "equal"; "<" -> "lessThan"; else -> "greaterThan"
                        }
                        CondRule("cellIs", priority, false, dxf, op, listOf(formula(m.groupValues[2])))
                    }
                }
            }
            "calcext:color-scale" -> {
                val entries = k.children("calcext:color-scale-entry")
                if (entries.size < 2) null else CondRule(
                    "colorScale", priority, false, null,
                    scale = ColorScale(entries.map { threshold(it) }, entries.map { OdfUnits.color(it["calcext:color"]) ?: -0x1000000 }),
                )
            }
            "calcext:data-bar" -> {
                val e = k.children("calcext:formatting-entry")
                if (e.size < 2) null else CondRule(
                    "dataBar", priority, false, null,
                    bar = DataBar(
                        threshold(e[0]), threshold(e[1]), OdfUnits.color(k["calcext:positive-color"]) ?: 0xFF638EC6.toInt(),
                        showValue = k["calcext:show-value"] != "false", gradient = k["calcext:gradient"] != "false",
                        negative = OdfUnits.color(k["calcext:negative-color"]), axis = k["calcext:axis-position"] != "none",
                        minLength = k["calcext:min-length"]?.parseFloatOrNull()?.toInt() ?: 0,
                        maxLength = k["calcext:max-length"]?.parseFloatOrNull()?.toInt() ?: 100,
                    ),
                )
            }
            "calcext:icon-set" -> {
                val e = k.children("calcext:formatting-entry")
                CondRule(
                    "iconSet", priority, false, null,
                    icons = IconSet(k["calcext:icon-set-type"] ?: "3Arrows", e.map { threshold(it) }, false, k["calcext:show-value"] != "false"),
                )
            }
            else -> null
        }

        private fun splitArgs(s: String): List<String> {
            val out = ArrayList<String>()
            var depth = 0
            var quote = false
            val sb = StringBuilder()
            for (ch in s) {
                when {
                    ch == '"' -> { quote = !quote; sb.append(ch) }
                    quote -> sb.append(ch)
                    ch == '(' || ch == '[' -> { depth++; sb.append(ch) }
                    ch == ')' || ch == ']' -> { depth--; sb.append(ch) }
                    (ch == ',' || ch == ';') && depth == 0 -> { out.add(sb.toString().trim()); sb.clear() }
                    else -> sb.append(ch)
                }
            }
            if (sb.isNotEmpty() || out.isNotEmpty()) out.add(sb.toString().trim())
            return out
        }
    }
}
