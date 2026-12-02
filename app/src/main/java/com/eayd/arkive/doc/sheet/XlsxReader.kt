package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.drawingml.OfficeGraphics
import com.eayd.arkive.doc.drawingml.ShapeHost
import com.eayd.arkive.doc.drawingml.ShapeTree
import com.eayd.arkive.doc.drawingml.kid
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.xml.AttrMap
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.Xml
import com.eayd.arkive.doc.xml.XmlNames
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import com.eayd.arkive.doc.xml.parseFloatOrNull
import com.eayd.arkive.i18n.Txt
import kotlin.math.ceil
import kotlin.math.roundToInt
import org.xml.sax.Attributes
import org.xml.sax.helpers.DefaultHandler

/**
 * Excel 2007 ve sonrası (.xlsx, .xlsm, .xltx): sayfalar, hücreler, biçimler, birleştirmeler, çizimler (grafik, resim,
 * şekil), koşullu biçimler, tablolar, yorum imleri ve mini grafikler. Büyük sayfalar akışla okunur; çok büyük kitaplar
 * [MAX_CELLS] hücrede kesilir.
 */
object XlsxReader {

    /** Bir kitaptan okunan en çok hücre. */
    const val MAX_CELLS = 400_000

    private const val EMU_PER_PT = 12700f

    fun read(pkg: OpcPackage): Workbook = Reader(pkg).read()

    private class Reader(val pkg: OpcPackage) {
        val wbPath = pkg.rootTarget("/officeDocument") ?: "xl/workbook.xml"
        val themeObj: Theme = pkg.targetOfType(wbPath, "/theme")?.let { Theme.parse(pkg.xml(it)) } ?: Theme.OFFICE
        val theme = SheetColors.themeColors(themeObj)
        val folder = wbPath.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }
        val stylesPath = pkg.targetOfType(wbPath, "/styles") ?: "${folder}styles.xml"
        val stringsPath = pkg.targetOfType(wbPath, "/sharedStrings") ?: "${folder}sharedStrings.xml"
        val styles = XlsxStyles(pkg.xml(stylesPath), theme)
        val strings: List<Any> = pkg.bytes(stringsPath)?.let { sharedStrings(it) }.orEmpty()
        val graphics = OfficeGraphics()
        var cells = 0
        var truncated = false
        val mdw: Int = maxDigitWidth(styles.defaultFont)

        fun read(): Workbook {
            val wb = pkg.xml(wbPath) ?: throw DocFormatException(Txt.docs.excelUnreadable)
            val date1904 = wb.child("x:workbookPr")?.get("date1904").let { it == "1" || it == "true" }
            val sheets = ArrayList<Sheet>()
            for (s in wb.child("x:sheets")?.children("x:sheet").orEmpty()) {
                val rel = pkg.rels(wbPath)[s["r:id"]] ?: continue
                if (rel.external) continue
                val name = s["name"].orEmpty()
                val hidden = s["state"] == "hidden" || s["state"] == "veryHidden"
                val sheet = when {
                    rel.type.endsWith("/worksheet") -> worksheet(rel.target, name, hidden)
                    rel.type.endsWith("/chartsheet") -> chartsheet(rel.target, name, hidden)
                    else -> null
                }
                if (sheet != null) sheets.add(sheet)
            }
            if (sheets.isEmpty()) throw DocFormatException(Txt.docs.excelUnreadable)
            return Workbook(
                sheets, styles.cellStyles, date1904, "xlsx", styles.defaultFont, styles.tableStyles,
                incomplete = truncated || graphics.incomplete, theme = theme,
            )
        }

        /** Sütun genişliği (karakter, dolgu dahil) → nokta; Excel piksel üzerinden yuvarlar. */
        fun columnPoints(chars: Double): Float {
            val px = ((256 * chars + (128 / mdw)) / 256 * mdw).toInt()
            return px * 0.75f
        }

        fun worksheet(path: String, name: String, hidden: Boolean): Sheet? {
            val bytes = pkg.bytes(path) ?: return null
            val h = SheetHandler(this)
            try {
                Xml.stream(bytes, h)
            } catch (e: DocFormatException) {
                if (h.rows.isEmpty()) throw e
                truncated = true
            }
            val parts = h.parts
            val fmt = parts["x:sheetFormatPr"]
            val defaultWidth = fmt?.get("defaultColWidth")?.parseDoubleOrNull()?.let { columnPoints(it) }
                ?: (ceil(((fmt?.get("baseColWidth")?.toIntOrNull() ?: 8) * mdw + 5) / 8.0) * 8 * 0.75).toFloat()
            val defaultHeight = fmt?.get("defaultRowHeight")?.parseFloatOrNull()?.takeIf { it > 0f } ?: defaultRowHeight(styles.defaultFont)
            val columns = parts["x:cols"]?.children("x:col")?.mapNotNull { c ->
                val min = c["min"]?.toIntOrNull() ?: return@mapNotNull null
                val max = (c["max"]?.toIntOrNull() ?: min).coerceAtMost(16_384)
                if (min < 1 || max < min) return@mapNotNull null
                ColumnInfo(
                    min - 1, max - 1, c["width"]?.parseDoubleOrNull()?.let { columnPoints(it) },
                    c["hidden"] == "1" || c["hidden"] == "true", c["style"]?.toIntOrNull(),
                )
            }.orEmpty()
            val view = parts["x:sheetViews"]?.child("x:sheetView")
            val merges = parts["x:mergeCells"]?.children("x:mergeCell")?.mapNotNull { CellRange.parse(it["ref"]) }.orEmpty()
            val notes = HashMap<Long, Any>()
            for (rel in pkg.rels(path).values) {
                if (!rel.external && (rel.type.endsWith("/comments") || rel.type.endsWith("/threadedComment"))) notes(rel.target, notes)
            }
            val legacy = parts["x:legacyDrawing"]?.get("r:id")?.let { id -> pkg.target(path, id) }?.let { SheetVml.read(pkg, it, notes) }.orEmpty()
            val objects = parts["x:drawing"]?.get("r:id")?.let { id -> pkg.target(path, id) }?.let { drawing(it) }.orEmpty() + legacy
            val comments = notes.keys
            val tables = parts["x:tableParts"]?.children("x:tablePart")?.mapNotNull { t -> pkg.target(path, t["r:id"])?.let { table(it) } }.orEmpty()
            val ext = parts["x:extLst"]
            val conds = condFormats(h.condParts, ext)
            val gridIndex = view?.get("colorId")?.toIntOrNull()?.takeIf { view["defaultGridColor"] == "0" }
            return Sheet(
                name = name,
                hidden = hidden,
                rows = h.rows,
                columns = columns,
                defaultColumnWidth = defaultWidth,
                defaultRowHeight = defaultHeight,
                merges = merges,
                showGrid = view?.get("showGridLines").let { it != "0" && it != "false" },
                rightToLeft = view?.get("rightToLeft").let { it == "1" || it == "true" },
                objects = objects,
                condFormats = conds,
                tables = tables,
                comments = comments,
                sparklines = sparklines(ext),
                tabColor = parts["x:sheetPr"]?.child("x:tabColor")?.let { styles.color(it) },
                gridColor = gridIndex?.let { IndexedColors.get(it, styles.palette) },
                showZeros = view?.get("showZeros").let { it != "0" && it != "false" },
                defaultRowsHidden = fmt?.get("zeroHeight").let { it == "1" || it == "true" },
            )
        }

        /** Grafik sayfası: tek grafik, sayfanın kendi boyutunda (yoksa 6 x 4 inç). */
        fun chartsheet(path: String, name: String, hidden: Boolean): Sheet? {
            val root = pkg.xml(path) ?: return null
            val drawingPath = root.child("x:drawing")?.get("r:id")?.let { pkg.target(path, it) } ?: return null
            val objects = drawing(drawingPath)
            val obj = objects.firstOrNull() ?: return null
            val a = obj.anchor as? Anchor.Absolute
            val w = a?.width?.takeIf { it > 36f } ?: 648f
            val h = a?.height?.takeIf { it > 36f } ?: 432f
            return Sheet(
                name, hidden, emptyList(), emptyList(), defaultColumnWidth = 48f, defaultRowHeight = 15f, showGrid = false,
                chart = SheetObject(Anchor.Absolute(0f, 0f, w, h), draw = obj.draw),
            )
        }

        /** Not ve yorum hücreleri [out]'a: anahtar → metin (eski notlarda biçimli olabilir). */
        fun notes(path: String, out: MutableMap<Long, Any>) {
            val root = pkg.xml(path, keepWhitespace = true) ?: return
            val list = root.child("x:commentList")?.children("x:comment") ?: root.kids.filter { it.localName == "threadedComment" }
            for (c in list) {
                val cell = CellRange.cell(c["ref"].orEmpty()) ?: continue
                val key = CellRange.key(cell.first, cell.second)
                val text = c.child("x:text")?.let { stringItem(it, styles) } ?: c.kids.firstOrNull { it.localName == "text" }?.text ?: ""
                if (key !in out || text != "") out[key] = text
            }
        }

        fun table(path: String): SheetTable? {
            val t = pkg.xml(path) ?: return null
            val range = CellRange.parse(t["ref"]) ?: return null
            val info = t.child("x:tableStyleInfo")
            fun on(k: String) = info?.get(k).let { it == "1" || it == "true" }
            return SheetTable(
                range, info?.get("name"),
                headerRows = t["headerRowCount"]?.toIntOrNull() ?: 1,
                totalsRows = t["totalsRowCount"]?.toIntOrNull() ?: 0,
                rowStripes = on("showRowStripes"),
                columnStripes = on("showColumnStripes"),
                firstColumn = on("showFirstColumn"),
                lastColumn = on("showLastColumn"),
            )
        }

        /** Çizim parçası: bağlantılar ve içerikleri (grafik, resim, şekil, grup). */
        fun drawing(path: String): List<SheetObject> {
            val root = pkg.xml(path) ?: return emptyList()
            val host = object : ShapeHost {
                override val theme: Theme = themeObj
                override fun image(id: String?): ImageRef? = pkg.image(path, id)
                override fun graphic(uri: String, data: XmlNode, w: Float, h: Float): List<Op>? =
                    graphics.render(pkg, path, uri, data, w, h, themeObj)
            }
            val out = ArrayList<SheetObject>()
            for (a in root.kids) {
                val anchor = anchor(a) ?: continue
                for (k in a.kids) {
                    val el = if (k.localName == "AlternateContent") host.chooseAlternate(k)?.kids?.firstOrNull { it.localName in OBJECTS } else k
                    if (el == null || el.localName !in OBJECTS) continue
                    out.add(SheetObject(anchor) { w, h -> drawObject(el, host, path, w, h) })
                }
            }
            return out
        }

        fun anchor(a: XmlNode): Anchor? {
            fun pos(n: XmlNode?): FloatArray? {
                n ?: return null
                val col = n.kid("col")?.text?.trim()?.toIntOrNull() ?: return null
                val row = n.kid("row")?.text?.trim()?.toIntOrNull() ?: return null
                val dx = (n.kid("colOff")?.text?.trim()?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
                val dy = (n.kid("rowOff")?.text?.trim()?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
                return floatArrayOf(col.toFloat(), dx, row.toFloat(), dy)
            }
            fun ext(n: XmlNode?): Pair<Float, Float>? {
                n ?: return null
                return ((n["cx"]?.parseFloatOrNull() ?: 0f) / EMU_PER_PT) to ((n["cy"]?.parseFloatOrNull() ?: 0f) / EMU_PER_PT)
            }
            return when (a.localName) {
                "twoCellAnchor" -> {
                    val f = pos(a.kid("from")) ?: return null
                    val t = pos(a.kid("to")) ?: return null
                    Anchor.TwoCell(f[0].toInt(), f[1], f[2].toInt(), f[3], t[0].toInt(), t[1], t[2].toInt(), t[3])
                }
                "oneCellAnchor" -> {
                    val f = pos(a.kid("from")) ?: return null
                    val (w, h) = ext(a.kid("ext")) ?: return null
                    Anchor.OneCell(f[0].toInt(), f[1], f[2].toInt(), f[3], w, h)
                }
                "absoluteAnchor" -> {
                    val p = a.kid("pos") ?: return null
                    val (w, h) = ext(a.kid("ext")) ?: return null
                    Anchor.Absolute((p["x"]?.parseFloatOrNull() ?: 0f) / EMU_PER_PT, (p["y"]?.parseFloatOrNull() ?: 0f) / EMU_PER_PT, w, h)
                }
                else -> null
            }
        }

        /**
         * Tek çizim nesnesi [w] x [h] kutusuna: grafik çerçevesi doğrudan, diğerleri kendi konumlarından bağlantı
         * kutusuna ölçeklenerek (Excel sütun genişliklerinin küçük farkları nesneyi hücrelerden kaydırmasın).
         */
        fun drawObject(el: XmlNode, host: ShapeHost, path: String, w: Float, h: Float): List<Op> {
            if (el.localName == "graphicFrame") {
                val data = el.kid("graphic")?.kid("graphicData") ?: return emptyList()
                return graphics.render(pkg, path, data["uri"].orEmpty(), data, w, h, themeObj).orEmpty()
            }
            val props = el.kids.firstOrNull { it.localName == "spPr" || it.localName == "grpSpPr" }
            val place = ShapeTree.placement(props?.kid("xfrm"))
            val holder = XmlNode("xdr:wsDr", emptyMap())
            holder.items.add(el)
            val ops = ShapeTree.render(holder, host)
            if (ops.isEmpty()) return ops
            if (place == null || place.w <= 0f || place.h <= 0f) return ops
            val turn = ((place.rotation % 180f) + 180f) % 180f
            val box = if (turn >= 45f && turn < 135f) {
                Box(place.box.centerX - place.h / 2, place.box.centerY - place.w / 2, place.box.centerX + place.h / 2, place.box.centerY + place.w / 2)
            } else place.box
            val sx = w / box.width
            val sy = h / box.height
            return listOf(Group(ops, Affine(a = sx, d = sy, e = -box.left * sx, f = -box.top * sy)))
        }

        fun condFormats(parts: List<XmlNode>, ext: XmlNode?): List<CondFormat> {
            val out = ArrayList<CondFormat>()
            val extBars = HashMap<String, XmlNode>()
            val extParts = ArrayList<XmlNode>()
            ext?.kids?.forEach { e ->
                e.kids.firstOrNull { it.localName == "conditionalFormattings" }?.kids?.forEach { cf ->
                    extParts.add(cf)
                    for (r in cf.kids) if (r.localName == "cfRule") r["id"]?.let { extBars[it] = r }
                }
            }
            for (cf in parts) {
                val ranges = cf["sqref"].orEmpty().split(' ').mapNotNull { CellRange.parse(it) }
                if (ranges.isEmpty()) continue
                val rules = cf.children("x:cfRule").mapNotNull { rule(it, extBars) }
                if (rules.isNotEmpty()) out.add(CondFormat(ranges, rules))
            }
            for (cf in extParts) {
                val sqref = cf.kids.firstOrNull { it.localName == "sqref" }?.text.orEmpty()
                val ranges = sqref.split(' ').mapNotNull { CellRange.parse(it) }
                if (ranges.isEmpty()) continue
                val rules = cf.kids.filter { it.localName == "cfRule" && it["type"] != "dataBar" }.mapNotNull { rule(it, emptyMap()) }
                if (rules.isNotEmpty()) out.add(CondFormat(ranges, rules))
            }
            return out
        }

        fun cfvo(n: XmlNode): Threshold {
            val f = n.kids.firstOrNull { it.localName == "f" }?.text
            return Threshold(n["type"] ?: "num", n["val"] ?: f, n["gte"] != "0")
        }

        fun rule(r: XmlNode, extBars: Map<String, XmlNode>): CondRule? {
            val type = r["type"] ?: return null
            val dxf = r["dxfId"]?.toIntOrNull()?.let { styles.dxfs.getOrNull(it) }
                ?: r.kids.firstOrNull { it.localName == "dxf" }?.let { styles.dxf(it) }
            val formulas = r.kids.filter { it.localName == "formula" || it.localName == "f" }.map { it.text }
            val scale = r.kids.firstOrNull { it.localName == "colorScale" }?.let { s ->
                ColorScale(s.kids.filter { it.localName == "cfvo" }.map { cfvo(it) }, s.kids.filter { it.localName == "color" }.mapNotNull { styles.color(it) })
            }
            val bar = r.kids.firstOrNull { it.localName == "dataBar" }?.let { b ->
                val vos = b.kids.filter { it.localName == "cfvo" }
                val id = r.kids.firstOrNull { it.localName == "extLst" }?.kids?.firstNotNullOfOrNull { e -> e.kids.firstOrNull { it.localName == "id" }?.text }
                val x = id?.let { extBars[it] }?.kids?.firstOrNull { it.localName == "dataBar" }
                DataBar(
                    min = vos.getOrNull(0)?.let { cfvo(it) } ?: Threshold("min", null),
                    max = vos.getOrNull(1)?.let { cfvo(it) } ?: Threshold("max", null),
                    color = b.kids.firstOrNull { it.localName == "color" }?.let { styles.color(it) } ?: 0xFF638EC6.toInt(),
                    showValue = b["showValue"] != "0",
                    gradient = x?.get("gradient") != "0",
                    border = x?.kids?.firstOrNull { it.localName == "borderColor" }?.let { styles.color(it) }?.takeIf { x["border"] != "0" },
                    negative = x?.kids?.firstOrNull { it.localName == "negativeFillColor" }?.let { styles.color(it) },
                    axis = x?.get("axisPosition") != "none",
                    minLength = b["minLength"]?.toIntOrNull() ?: 10,
                    maxLength = b["maxLength"]?.toIntOrNull() ?: 90,
                )
            }
            val icons = r.kids.firstOrNull { it.localName == "iconSet" }?.let { s ->
                IconSet(
                    s["iconSet"] ?: "3TrafficLights1",
                    s.kids.filter { it.localName == "cfvo" }.map { cfvo(it) },
                    reverse = s["reverse"] == "1", showValue = s["showValue"] != "0",
                    custom = s.kids.filter { it.localName == "cfIcon" }.map { c -> c["iconSet"]?.let { it to (c["iconId"]?.toIntOrNull() ?: 0) } },
                )
            }
            return CondRule(
                type = type,
                priority = r["priority"]?.toIntOrNull() ?: Int.MAX_VALUE,
                stop = r["stopIfTrue"] == "1",
                dxf = dxf,
                operator = r["operator"],
                formulas = formulas,
                text = r["text"],
                rank = r["rank"]?.toIntOrNull() ?: 10,
                percent = r["percent"] == "1",
                bottom = r["bottom"] == "1",
                aboveAverage = r["aboveAverage"] != "0",
                equalAverage = r["equalAverage"] == "1",
                stdDev = r["stdDev"]?.toIntOrNull() ?: 0,
                timePeriod = r["timePeriod"],
                scale = scale,
                bar = bar,
                icons = icons,
            )
        }

        fun sparklines(ext: XmlNode?): List<Sparkline> {
            ext ?: return emptyList()
            val out = ArrayList<Sparkline>()
            for (e in ext.kids) {
                val groups = e.kids.firstOrNull { it.localName == "sparklineGroups" } ?: continue
                for (g in groups.kids) {
                    if (g.localName != "sparklineGroup") continue
                    fun c(name: String) = g.kids.firstOrNull { it.localName == name }?.let { styles.color(it) }
                    fun on(k: String) = g[k] == "1" || g[k] == "true"
                    val group = SparkGroup(
                        type = g["type"] ?: "line",
                        color = c("colorSeries") ?: 0xFF376092.toInt(),
                        negative = c("colorNegative"), markers = c("colorMarkers"), high = c("colorHigh"), low = c("colorLow"),
                        first = c("colorFirst"), last = c("colorLast"),
                        lineWeight = g["lineWeight"]?.parseFloatOrNull() ?: 0.75f,
                        showMarkers = on("markers"), showHigh = on("high"), showLow = on("low"), showFirst = on("first"),
                        showLast = on("last"), showNegative = on("negative"), displayEmptyAsGap = g["displayEmptyCellsAs"] != "zero",
                    )
                    for (s in g.kids.firstOrNull { it.localName == "sparklines" }?.kids.orEmpty()) {
                        val f = s.kids.firstOrNull { it.localName == "f" }?.text?.trim() ?: continue
                        val target = CellRange.cell(s.kids.firstOrNull { it.localName == "sqref" }?.text.orEmpty()) ?: continue
                        val range = CellRange.parse(f) ?: continue
                        val sheet = f.substringBeforeLast('!', "").trim('\'').takeIf { it.isNotEmpty() }
                        out.add(Sparkline(sheet, range, target.first, target.second, group))
                    }
                }
            }
            return out
        }
    }

    private val OBJECTS = setOf("sp", "pic", "grpSp", "cxnSp", "graphicFrame")

    /** Normal yazı tipinin en geniş rakamının 96 dpi piksel genişliği (sütun birimi). */
    internal fun maxDigitWidth(font: CellFont): Int {
        val face = FontBook.current.resolve(font.name, font.bold, font.italic)
        var w = 0f
        for (d in '0'..'9') w = maxOf(w, face.measure(d.toString()))
        return (w * font.size * 96f / 72f).roundToInt().coerceIn(3, 64)
    }

    /** Yükseklik verilmemiş satır: yazı tipi satır yüksekliği ve Excel'in dolgu pikselleri. */
    internal fun defaultRowHeight(font: CellFont): Float {
        val face = FontBook.current.resolve(font.name, font.bold, font.italic)
        val px = face.lineHeight * font.size * 96f / 72f
        return ((px + 2f).roundToInt()) * 0.75f
    }

    private val ESCAPE = Regex("_x([0-9A-Fa-f]{4})_")

    internal fun unescape(s: String): String =
        if (s.indexOf("_x") < 0) s else ESCAPE.replace(s) { m -> m.groupValues[1].toInt(16).toChar().toString() }

    /** Paylaşılan yazı ya da satır içi yazı (x:si / x:is): düz yazı ya da biçimli parçalar. */
    private fun stringItem(n: XmlNode, styles: XlsxStyles): Any {
        val runs = n.kids.filter { it.name == "x:r" }
        if (runs.isEmpty()) return unescape(n.child("x:t")?.text.orEmpty())
        val out = runs.map { r ->
            val text = unescape(r.child("x:t")?.text.orEmpty())
            text to r.child("x:rPr")?.let { styles.font(it, styles.defaultFont) }
        }
        return if (out.all { it.second == null }) out.joinToString("") { it.first } else RichText(out)
    }

    /** Paylaşılan yazılar akışla okunur (büyük kitaplar). */
    private fun Reader.sharedStrings(bytes: ByteArray): List<Any> {
        val out = ArrayList<Any>()
        val h = object : CaptureHandler() {
            override fun begin(name: String): Boolean = name == "x:si"
            override fun done(node: XmlNode) {
                out.add(stringItem(node, styles))
            }
        }
        Xml.stream(bytes, h)
        return out
    }

    /**
     * Seçilen elemanları küçük ağaçlar olarak toplayan akış okuyucusu: [begin] true dönen eleman ve altı ağaç olur,
     * bitince [done] çağrılır.
     */
    private abstract class CaptureHandler : DefaultHandler() {
        private val stack = ArrayList<XmlNode>()
        private val names = XmlNames()
        protected val text = StringBuilder()
        protected var textWanted = false

        abstract fun begin(name: String): Boolean

        abstract fun done(node: XmlNode)

        open fun start(name: String, attrs: Attributes) {}

        open fun end(name: String) {}

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            val name = names.element(uri, localName, qName)
            if (stack.isNotEmpty() || begin(name)) {
                flush()
                val node = XmlNode(name, attrs(attributes))
                stack.lastOrNull()?.items?.add(node)
                stack.add(node)
                return
            }
            start(name, attributes)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            if (stack.isNotEmpty()) {
                flush()
                val node = stack.removeAt(stack.size - 1)
                if (stack.isEmpty()) done(node)
                return
            }
            end(names.element(uri, localName, qName))
        }

        override fun characters(ch: CharArray, start: Int, length: Int) {
            if (stack.isNotEmpty() || textWanted) text.append(ch, start, length)
        }

        private fun flush() {
            if (stack.isNotEmpty() && text.isNotEmpty()) {
                if (text.isNotBlank() || stack.last().name == "x:t") stack.last().items.add(text.toString())
                text.setLength(0)
            }
        }

        fun attrs(a: Attributes): Map<String, String> {
            if (a.length == 0) return emptyMap()
            val data = Array(a.length * 2) { "" }
            for (i in 0 until a.length) {
                data[2 * i] = names.attribute(a, i)
                data[2 * i + 1] = a.getValue(i)
            }
            return AttrMap(data)
        }
    }

    /** Sayfa XML'i: sheetData akışla hücrelere; diğer bölümler küçük ağaçlar olarak [parts]'a. */
    private class SheetHandler(private val r: Reader) : CaptureHandler() {
        val rows = ArrayList<Row>()
        val parts = HashMap<String, XmlNode>()
        val condParts = ArrayList<XmlNode>()
        private var depth = 0
        private var inData = false
        private var rowIndex = -1
        private var rowHeight: Float? = null
        private var rowHidden = false
        private var rowStyle: Int? = null
        private var rowCells = ArrayList<Cell>()
        private var col = -1
        private var cellStyle = 0
        private var cellType: String? = null
        private var value: String? = null
        private var formula: String? = null
        private var inline: Any? = null
        private var inCell = false
        private var target = 0

        override fun begin(name: String): Boolean {
            if (inCell && name == "x:is") return true
            return depth == 2 && name != "x:sheetData"
        }

        override fun done(node: XmlNode) {
            when {
                node.name == "x:is" -> inline = stringItem(node, r.styles)
                node.name == "x:conditionalFormatting" -> condParts.add(node)
                else -> parts[node.name] = node
            }
        }

        override fun startElement(uri: String?, localName: String?, qName: String?, attributes: Attributes) {
            depth++
            super.startElement(uri, localName, qName, attributes)
        }

        override fun endElement(uri: String?, localName: String?, qName: String?) {
            super.endElement(uri, localName, qName)
            depth--
        }

        override fun start(name: String, attrs: Attributes) {
            when (name) {
                "x:sheetData" -> inData = true
                "x:row" -> if (inData) {
                    if (r.cells >= MAX_CELLS) {
                        r.truncated = true
                        throw Xml.StopParsing()
                    }
                    rowIndex = attrs.getValue("r")?.toIntOrNull()?.minus(1) ?: (rowIndex + 1)
                    val custom = attrs.getValue("ht")?.parseFloatOrNull()
                    rowHeight = custom?.takeIf { it >= 0f }
                    rowHidden = attrs.getValue("hidden").let { it == "1" || it == "true" }
                    rowStyle = if (attrs.getValue("customFormat").let { it == "1" || it == "true" }) attrs.getValue("s")?.toIntOrNull() else null
                    rowCells = ArrayList()
                    col = -1
                }
                "x:c" -> if (inData) {
                    inCell = true
                    col = attrs.getValue("r")?.let(::columnOf) ?: (col + 1)
                    cellStyle = attrs.getValue("s")?.toIntOrNull() ?: 0
                    cellType = attrs.getValue("t")
                    value = null
                    formula = null
                    inline = null
                }
                "x:v" -> if (inCell) { target = 1; textWanted = true; text.setLength(0) }
                "x:f" -> if (inCell) { target = 2; textWanted = true; text.setLength(0) }
            }
        }

        override fun end(name: String) {
            when (name) {
                "x:v", "x:f" -> if (inCell && textWanted) {
                    if (target == 1) value = text.toString() else formula = text.toString()
                    textWanted = false
                    text.setLength(0)
                }
                "x:c" -> if (inCell) {
                    inCell = false
                    val v = cellValue()
                    if ((v != null || cellStyle != 0) && col in 0 until SheetLayout.MAX_COLS && rowIndex in 0 until SheetLayout.MAX_ROWS) {
                        rowCells.add(Cell(col, cellStyle, v, if (v == null && !formula.isNullOrEmpty()) formula else null))
                        r.cells++
                    }
                }
                "x:row" -> if (inData) {
                    if ((rowCells.isNotEmpty() || rowHeight != null || rowHidden || rowStyle != null) && rowIndex in 0 until SheetLayout.MAX_ROWS) {
                        if (rowCells.size > 1 && (1 until rowCells.size).any { rowCells[it].col <= rowCells[it - 1].col }) {
                            rowCells.sortBy { it.col }
                        }
                        rows.add(Row(rowIndex, rowHeight, rowHidden, rowStyle, rowCells))
                    }
                }
                "x:sheetData" -> {
                    inData = false
                    if (rows.size > 1 && (1 until rows.size).any { rows[it].index <= rows[it - 1].index }) rows.sortBy { it.index }
                }
            }
        }

        /** "B12" gibi başvurunun sütunu (0'dan); yazı ayırmadan okunur. Geçersizse null. */
        private fun columnOf(ref: String): Int? {
            var i = 0
            while (i < ref.length && ref[i] == '$') i++
            var c = 0
            var letters = 0
            while (i < ref.length) {
                val ch = ref[i]
                val v = when (ch) {
                    in 'A'..'Z' -> ch - 'A' + 1
                    in 'a'..'z' -> ch - 'a' + 1
                    else -> break
                }
                c = c * 26 + v
                letters++
                i++
            }
            return if (letters in 1..3 && c <= 16_384) c - 1 else null
        }

        private fun cellValue(): Any? {
            val v = value
            return when (cellType) {
                "s" -> v?.trim()?.toIntOrNull()?.let { r.strings.getOrNull(it) }
                "inlineStr" -> inline ?: v?.let { unescape(it) }
                "str" -> v?.let { unescape(it) }
                "b" -> v?.trim()?.let { it == "1" || it.equals("true", ignoreCase = true) }
                "e" -> v?.let { CellError(it.trim()) }
                "d" -> v?.let { isoDate(it) }
                else -> v?.trim()?.takeIf { it.isNotEmpty() }?.parseDoubleOrNull() ?: inline
            }
        }
    }

    /** ISO 8601 tarih → Excel gün sayısı (1900 sistemi). */
    internal fun isoDate(s: String): Any {
        val m = Regex("""(\d{4})-(\d{2})-(\d{2})(?:T(\d{2}):(\d{2})(?::(\d{2}(?:\.\d+)?))?)?""").find(s.trim()) ?: return s
        val (y, mo, d) = Triple(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt())
        val days = java.time.LocalDate.of(y, mo, d).toEpochDay() + 25569
        val h = m.groupValues[4].toIntOrNull() ?: 0
        val mi = m.groupValues[5].toIntOrNull() ?: 0
        val sec = m.groupValues[6].parseDoubleOrNull() ?: 0.0
        return days + (h * 3600 + mi * 60 + sec) / 86400.0
    }
}
