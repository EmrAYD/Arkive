package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.Xml
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import com.eayd.arkive.doc.xml.parseFloatOrNull
import com.eayd.arkive.i18n.Txt

/**
 * Excel 2003 XML elektronik tablosu (SpreadsheetML; çoğu zaman .xls ya da .xml uzantılı): stiller (yazı tipi, dolgu,
 * kenarlık, hizalama, sayı biçimi), sütun ve satır boyutları, birleştirmeler, biçimli yazılar, notlar ve sayfa
 * seçenekleri (kılavuz çizgileri, gizli sayfa, sağdan sola).
 */
object XmlSpreadsheetReader {

    private const val NS = "urn:schemas-microsoft-com:office:spreadsheet"

    /** İçerik Excel 2003 XML tablosu mu (ilk 4 KB'ta ad alanı ve Workbook kökü). */
    fun isXmlSpreadsheet(bytes: ByteArray): Boolean {
        val head = String(bytes, 0, minOf(bytes.size, 4096), Charsets.ISO_8859_1)
        return NS in head && Regex("<(\\w+:)?Workbook[\\s>]").containsMatchIn(head)
    }

    fun read(bytes: ByteArray): Workbook {
        val root = Xml.parse(bytes, keepWhitespace = true)
        if (root.localName != "Workbook") throw DocFormatException(Txt.docs.excelUnreadable)
        return Reader(root).read()
    }

    private fun XmlNode.a(local: String): String? = attrs.entries.firstOrNull { it.key.substringAfter(':') == local }?.value

    private fun XmlNode.kid(local: String): XmlNode? = kids.firstOrNull { it.localName == local }

    private class Reader(val root: XmlNode) {
        val styleIndex = HashMap<String, Int>()
        val styles = ArrayList<CellStyle>()
        var defaultFont = CellFont("Arial", 10f)
        var cells = 0
        var truncated = false

        fun read(): Workbook {
            styles()
            val sheets = root.kids.filter { it.localName == "Worksheet" }.mapNotNull { runCatching { sheet(it) }.getOrNull() }
            if (sheets.isEmpty()) throw DocFormatException(Txt.docs.excelUnreadable)
            return Workbook(sheets, styles, false, "xml", defaultFont, incomplete = truncated)
        }

        private fun color(v: String?): Int? = v?.trim()?.removePrefix("#")?.takeIf { it.length == 6 }?.toIntOrNull(16)?.let { it or -0x1000000 }

        private fun styles() {
            val nodes = root.kid("Styles")?.kids?.filter { it.localName == "Style" }.orEmpty()
            val byId = nodes.associateBy { it.a("ID").orEmpty() }
            val defaultNode = byId["Default"]
            val base = defaultNode?.kid("Font")?.let { font(it, CellFont("Arial", 10f)) } ?: CellFont("Arial", 10f)
            defaultFont = base
            styles.add(CellStyle(font = base))
            val building = HashSet<String>()
            fun build(id: String): CellStyle? {
                styleIndex[id]?.let { return styles[it] }
                val n = byId[id] ?: return null
                if (!building.add(id)) return null
                val parent = n.a("Parent")?.let { build(it) } ?: if (id != "Default") defaultNode?.let { build("Default") } else null
                val st = style(n, parent ?: CellStyle(font = base))
                styleIndex[id] = styles.size
                styles.add(st)
                return st
            }
            for (id in byId.keys) build(id)
        }

        private fun font(n: XmlNode, base: CellFont): CellFont = CellFont(
            n.a("FontName") ?: base.name, n.a("Size")?.parseFloatOrNull() ?: base.size,
            bold = n.a("Bold")?.let { it == "1" } ?: base.bold, italic = n.a("Italic")?.let { it == "1" } ?: base.italic,
            underline = when (n.a("Underline")) {
                null -> base.underline
                "Single", "SingleAccounting" -> Underline.Single
                "Double", "DoubleAccounting" -> Underline.Double
                else -> Underline.None
            },
            strike = n.a("StrikeThrough")?.let { it == "1" } ?: base.strike, color = color(n.a("Color")) ?: base.color,
            vertAlign = when (n.a("VerticalAlign")) {
                null -> base.vertAlign
                "Superscript" -> VertAlign.Super
                "Subscript" -> VertAlign.Sub
                else -> VertAlign.Baseline
            },
            outline = n.a("Outline")?.let { it == "1" } ?: base.outline, shadow = n.a("Shadow")?.let { it == "1" } ?: base.shadow,
        )

        private fun style(n: XmlNode, parent: CellStyle): CellStyle {
            val font = n.kid("Font")?.let { font(it, parent.font) } ?: parent.font
            val al = n.kid("Alignment")
            val interior = n.kid("Interior")
            val fill = if (interior == null) parent.fill else {
                val c = color(interior.a("Color"))
                val pc = color(interior.a("PatternColor")) ?: -0x1000000
                when (val p = interior.a("Pattern")) {
                    null -> c?.let { CellFill.Solid(it) } ?: parent.fill
                    "None" -> null
                    "Solid" -> c?.let { CellFill.Solid(it) }
                    else -> CellFill.Pattern(PATTERNS[p] ?: "gray125", pc, c ?: -1)
                }
            }
            val borders = n.kid("Borders")?.let { b ->
                var left: Edge? = null
                var right: Edge? = null
                var top: Edge? = null
                var bottom: Edge? = null
                var up: Edge? = null
                var down: Edge? = null
                for (e in b.kids.filter { it.localName == "Border" }) {
                    val weight = e.a("Weight")?.toIntOrNull() ?: 0
                    val kind = when (e.a("LineStyle")) {
                        "Continuous" -> when (weight) { 0 -> LineKind.Hair; 1 -> LineKind.Thin; 2 -> LineKind.Medium; else -> LineKind.Thick }
                        "Dash" -> if (weight >= 2) LineKind.MediumDashed else LineKind.Dashed
                        "Dot" -> if (weight == 0) LineKind.Hair else LineKind.Dotted
                        "DashDot" -> if (weight >= 2) LineKind.MediumDashDot else LineKind.DashDot
                        "DashDotDot" -> if (weight >= 2) LineKind.MediumDashDotDot else LineKind.DashDotDot
                        "SlantDashDot" -> LineKind.SlantDashDot
                        "Double" -> LineKind.Double
                        else -> null
                    } ?: continue
                    val edge = Edge(kind, color(e.a("Color")) ?: -0x1000000)
                    when (e.a("Position")) {
                        "Left" -> left = edge
                        "Right" -> right = edge
                        "Top" -> top = edge
                        "Bottom" -> bottom = edge
                        "DiagonalRight" -> up = edge
                        "DiagonalLeft" -> down = edge
                    }
                }
                CellBorders(left, right, top, bottom, up, down).takeIf { !it.isEmpty }
            } ?: parent.borders
            val format = n.kid("NumberFormat")?.let { nf -> nf.a("Format")?.let { NAMED[it] ?: it } } ?: parent.format
            return CellStyle(
                font = font, fill = fill, borders = borders, format = format?.takeIf { !it.equals("General", true) },
                hAlign = when (al?.a("Horizontal")) {
                    null -> parent.hAlign
                    "Left" -> HAlign.Left; "Center" -> HAlign.Center; "Right" -> HAlign.Right; "Fill" -> HAlign.Fill
                    "Justify" -> HAlign.Justify; "CenterAcrossSelection" -> HAlign.CenterAcross; "Distributed" -> HAlign.Distributed
                    else -> HAlign.General
                },
                vAlign = when (al?.a("Vertical")) {
                    null -> parent.vAlign
                    "Top" -> VAlign.Top; "Center" -> VAlign.Center; "Justify" -> VAlign.Justify; "Distributed" -> VAlign.Distributed
                    else -> VAlign.Bottom
                },
                wrap = al?.a("WrapText")?.let { it == "1" } ?: parent.wrap,
                indent = al?.a("Indent")?.toIntOrNull() ?: parent.indent,
                rotation = al?.a("Rotate")?.toIntOrNull()?.let { if (it < 0) 90 - it else it }?.coerceIn(0, 180)
                    ?: if (al?.a("VerticalText") == "1") 255 else parent.rotation,
                shrink = al?.a("ShrinkToFit")?.let { it == "1" } ?: parent.shrink,
                rtl = al?.a("ReadingOrder")?.let { it == "RightToLeft" } ?: parent.rtl,
            )
        }

        private fun sheet(ws: XmlNode): Sheet {
            val name = ws.a("Name") ?: "Sheet"
            val table = ws.kid("Table")
            val defWidth = table?.a("DefaultColumnWidth")?.parseFloatOrNull() ?: 48f
            val defHeight = table?.a("DefaultRowHeight")?.parseFloatOrNull() ?: XlsxReader.defaultRowHeight(defaultFont)
            val tableStyle = table?.a("StyleID")?.let { styleIndex[it] }
            val columns = ArrayList<ColumnInfo>()
            val rows = ArrayList<Row>()
            val merges = ArrayList<CellRange>()
            val notes = HashSet<Long>()
            var col = 0
            var r = 0
            for (n in table?.kids.orEmpty()) when (n.localName) {
                "Column" -> {
                    col = (n.a("Index")?.toIntOrNull()?.minus(1)) ?: col
                    val span = n.a("Span")?.toIntOrNull() ?: 0
                    val last = minOf(col + span, SheetLayout.MAX_COLS - 1)
                    columns.add(ColumnInfo(col, last, n.a("Width")?.parseFloatOrNull(), n.a("Hidden") == "1", n.a("StyleID")?.let { styleIndex[it] }))
                    col = last + 1
                }
                "Row" -> {
                    r = (n.a("Index")?.toIntOrNull()?.minus(1)) ?: r
                    if (r >= SheetLayout.MAX_ROWS) break
                    val span = n.a("Span")?.toIntOrNull() ?: 0
                    val cells = ArrayList<Cell>()
                    var c = 0
                    for (cn in n.kids.filter { it.localName == "Cell" }) {
                        c = (cn.a("Index")?.toIntOrNull()?.minus(1)) ?: c
                        if (c >= SheetLayout.MAX_COLS) break
                        val st = cn.a("StyleID")?.let { styleIndex[it] } ?: n.a("StyleID")?.let { styleIndex[it] } ?: tableStyle ?: 0
                        val across = cn.a("MergeAcross")?.toIntOrNull() ?: 0
                        val down = cn.a("MergeDown")?.toIntOrNull() ?: 0
                        if (across > 0 || down > 0) merges.add(CellRange(r, c, r + down, c + across))
                        if (cn.kid("Comment") != null) notes.add(CellRange.key(r, c))
                        val value = cn.kid("Data")?.let { data(it) }
                        if (cells.size + this.cells < XlsxReader.MAX_CELLS) cells.add(Cell(c, st, value)) else truncated = true
                        c += 1 + across
                    }
                    this.cells += cells.size
                    val height = n.a("Height")?.parseFloatOrNull()
                    val hidden = n.a("Hidden") == "1"
                    val rowStyle = n.a("StyleID")?.let { styleIndex[it] }
                    for (k in 0..span) {
                        if (cells.isNotEmpty() || height != null || hidden || rowStyle != null) rows.add(Row(r + k, height, hidden, rowStyle, if (k == 0) cells else emptyList()))
                    }
                    r += span + 1
                }
            }
            val opts = ws.kids.firstOrNull { it.localName == "WorksheetOptions" }
            val hidden = opts?.kid("Visible")?.text?.trim()?.let { it == "SheetHidden" || it == "SheetVeryHidden" } ?: false
            return Sheet(
                name = name, hidden = hidden, rows = rows.sortedBy { it.index }.distinctBy { it.index }, columns = columns,
                defaultColumnWidth = defWidth, defaultRowHeight = defHeight, merges = merges,
                showGrid = opts?.kid("DoNotDisplayGridlines") == null, rightToLeft = opts?.kid("DisplayRightToLeft") != null,
                comments = notes, showZeros = opts?.kid("DoNotDisplayZeros") == null,
            )
        }

        /** Data öğesi: türüne göre sayı, yazı (HTML biçimli olabilir), tarih (seri gün), mantıksal ya da hata. */
        private fun data(d: XmlNode): Any? {
            val type = d.a("Type")
            val text = d.text
            return when (type) {
                "Number" -> text.trim().parseDoubleOrNull() ?: text
                "Boolean" -> text.trim() == "1" || text.trim().equals("true", true)
                "Error" -> CellError(text.trim())
                "DateTime" -> serial(text.trim()) ?: text
                else -> if (d.kids.isEmpty()) text else rich(d)
            }
        }

        private fun rich(d: XmlNode): Any {
            val runs = ArrayList<Pair<String, CellFont?>>()
            fun walk(n: XmlNode, f: CellFont?, depth: Int) {
                if (depth > 20) return
                for (item in n.items) {
                    if (item is String) {
                        if (item.isNotEmpty()) runs.add(item to f)
                        continue
                    }
                    val k = item as? XmlNode ?: continue
                    val base = f ?: defaultFont
                    val nf = when (k.localName.uppercase()) {
                        "B" -> base.with(bold = true)
                        "I" -> base.with(italic = true)
                        "U" -> base.with(underline = Underline.Single)
                        "S" -> base.with(strike = true)
                        "SUP" -> base.with(vertAlign = VertAlign.Super)
                        "SUB" -> base.with(vertAlign = VertAlign.Sub)
                        "FONT" -> CellFont(
                            k.a("Face") ?: base.name, k.a("Size")?.parseFloatOrNull() ?: base.size, base.bold, base.italic,
                            base.underline, base.strike, color(k.a("Color")) ?: base.color, base.vertAlign,
                        )
                        else -> f
                    }
                    walk(k, nf, depth + 1)
                }
            }
            walk(d, null, 0)
            return if (runs.all { it.second == null }) runs.joinToString("") { it.first } else RichText(runs)
        }

        /** "2005-01-01T13:30:00.000" → Excel seri günü (1900 sistemi). */
        private fun serial(s: String): Double? {
            val m = Regex("(\\d{4})-(\\d{2})-(\\d{2})(?:T(\\d{2}):(\\d{2})(?::(\\d{2})(?:\\.(\\d+))?)?)?").find(s) ?: return null
            val y = m.groupValues[1].toInt()
            val mo = m.groupValues[2].toInt()
            val d = m.groupValues[3].toInt()
            val date = runCatching { java.time.LocalDate.of(y, mo, d) }.getOrNull() ?: return null
            val days = date.toEpochDay() - java.time.LocalDate.of(1899, 12, 30).toEpochDay()
            val h = m.groupValues[4].toIntOrNull() ?: 0
            val mi = m.groupValues[5].toIntOrNull() ?: 0
            val se = m.groupValues[6].toIntOrNull() ?: 0
            val serial = days + (h * 3600 + mi * 60 + se) / 86400.0
            return if (days < 61) serial - 1 else serial
        }
    }

    private val PATTERNS = mapOf(
        "Gray75" to "darkGray", "Gray50" to "mediumGray", "Gray25" to "lightGray", "Gray125" to "gray125", "Gray0625" to "gray0625",
        "HorzStripe" to "darkHorizontal", "VertStripe" to "darkVertical", "ReverseDiagStripe" to "darkDown",
        "DiagStripe" to "darkUp", "DiagCross" to "darkGrid", "ThickDiagCross" to "darkTrellis",
        "ThinHorzStripe" to "lightHorizontal", "ThinVertStripe" to "lightVertical", "ThinReverseDiagStripe" to "lightDown",
        "ThinDiagStripe" to "lightUp", "ThinHorzCross" to "lightGrid", "ThinDiagCross" to "lightTrellis",
    )

    /** Adlandırılmış sayı biçimleri. */
    private val NAMED = mapOf(
        "General" to "General", "General Number" to "General", "General Date" to "m/d/yyyy h:mm", "Long Date" to "d mmmm yyyy",
        "Medium Date" to "d-mmm-yy", "Short Date" to "m/d/yyyy", "Long Time" to "h:mm:ss AM/PM", "Medium Time" to "h:mm AM/PM",
        "Short Time" to "h:mm", "Currency" to "#,##0.00 [\$₺-41F];[Red]-#,##0.00 [\$₺-41F]", "Euro Currency" to "[\$€-2] #,##0.00",
        "Fixed" to "0.00", "Standard" to "#,##0.00", "Percent" to "0.00%", "Scientific" to "0.00E+00",
        "Yes/No" to "\"Yes\";\"Yes\";\"No\"", "True/False" to "\"True\";\"True\";\"False\"", "On/Off" to "\"On\";\"On\";\"Off\"",
    )
}
