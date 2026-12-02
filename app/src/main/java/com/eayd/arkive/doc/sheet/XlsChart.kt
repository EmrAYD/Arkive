package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.chart.ChartPainter
import com.eayd.arkive.doc.chart.ChartReader
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.xml.Xml

/**
 * .xls grafik alt akışı (BIFF8): kayıtlar DrawingML grafiğine (c:chartSpace) çevrilir ve ortak grafik çizicisiyle
 * çizilir. Değerler alt akışın önbelleğinden (SIINDEX), yoksa hücrelerden; "otomatik" biçimler Excel 97-2003
 * grafik paletiyle (dolgu 24-31, çizgi 32-39) doldurulur.
 */
internal class XlsChart(private val r: XlsReader.Reader, private val range: IntRange) {

    private class Line(val color: Int, val pattern: Int, val weight: Int, val auto: Boolean)
    private class Area(val fore: Int, val back: Int, val pattern: Int, val auto: Boolean, val invertNeg: Boolean)
    private class Marker(val fore: Int, val back: Int, val type: Int, val auto: Boolean, val noFill: Boolean, val noLine: Boolean, val size: Float)

    private class Fmt(val point: Int) {
        var line: Line? = null
        var area: Area? = null
        var marker: Marker? = null
        var explode: Int? = null
        var smooth = false
        var labels = 0
    }

    private class Frame {
        var line: Line? = null
        var area: Area? = null
    }

    private class Series(val index: Int) {
        var name: String? = null
        var nameRef: List<XlsFormula.Ref> = emptyList()
        var valRef: List<XlsFormula.Ref> = emptyList()
        var catRef: List<XlsFormula.Ref> = emptyList()
        var bubbleRef: List<XlsFormula.Ref> = emptyList()
        var textCats = true
        var catFormat: String? = null
        var catCount = 0
        var valCount = 0
        var group = 0
        var aux = false
        val formats = LinkedHashMap<Int, Fmt>()
    }

    private class Group(val axisParent: Int, val varied: Boolean) {
        var kind = "bar"
        var horizontal = false
        var stacked = false
        var percent = false
        var overlap = 0
        var gap = 150
        var start = 0
        var hole = 0
        var bubbles = false
        var filledRadar = false
        var legend: Legend? = null
        val lines = HashMap<Int, Line>()
        val dropBars = ArrayList<Frame>()
        var fmt: Fmt? = null
    }

    private class Axis(val type: Int, val parent: Int) {
        var value = false
        var min: Double? = null
        var max: Double? = null
        var major: Double? = null
        var log = false
        var reversed = false
        var crossMax = false
        var cross: Double? = null
        var between = true
        var labelSkip = 1
        var tickMajor = 2
        var tickLabels = 3
        var format: Int? = null
        var font: Int? = null
        var textColor: Int? = null
        val lines = HashMap<Int, Line>()
    }

    private class Legend(val pos: Int) {
        var font: Int? = null
        var frame: Frame? = null
    }

    private class Text(val color: Int?, val autoColor: Boolean, val deleted: Boolean, val flags: Int, val position: Int) {
        var font: Int? = null
        var text: String? = null
        var ref: List<XlsFormula.Ref> = emptyList()
        var link = 0
        var series = -1
        var point = -1
        var frame: Frame? = null
        var legend: Legend? = null
    }

    private val d: ByteArray get() = r.s.data

    private var width = 0f
    private var height = 0f
    private val series = ArrayList<Series>()
    private val groups = ArrayList<Group>()
    private val axes = ArrayList<Axis>()
    private val texts = ArrayList<Text>()
    private var defaultFont: Int? = null
    private var chartFrame: Frame? = null
    private var plotFrame: Frame? = null
    private var blanks = 0
    private val cache = HashMap<Int, HashMap<Int, HashMap<Int, Any>>>()
    private var parsed = false

    /** Grafiğin kendi boyutu (CHART kaydı, nokta). */
    fun size(): Pair<Float, Float>? {
        parse()
        return if (width > 0f && height > 0f) width to height else null
    }

    fun render(w: Float, h: Float): List<Op> = runCatching {
        parse()
        val xml = xml() ?: return emptyList()
        val root = Xml.parse(xml.toByteArray(Charsets.UTF_8))
        val chart = ChartReader.read(root, Theme.OFFICE) ?: return emptyList()
        ChartPainter.render(chart, w, h, false)
    }.getOrElse {
        if (it is OutOfMemoryError) throw it
        emptyList()
    }

    private fun parse() {
        if (parsed) return
        parsed = true
        val recs = r.s.records
        val stack = ArrayList<Any?>()
        var last: Any? = null
        var lineTarget: ((Line) -> Unit)? = null
        var axisParent = 0
        var plotNext = false
        var defaultTextNext = 0
        var si = 0
        var depth = 0
        for (i in range) {
            val rec = recs.getOrNull(i) ?: break
            val o = rec.start
            val top = stack.lastOrNull()
            when (rec.type) {
                XlsReader.BOF -> depth++
                XlsReader.EOF -> depth--
                BEGIN -> { stack.add(last); last = null }
                END -> { if (stack.isNotEmpty()) stack.removeAt(stack.size - 1); last = null }
                CHART -> {
                    width = BiffStream.i32(d, o + 8) / 65536f
                    height = BiffStream.i32(d, o + 12) / 65536f
                }
                FRAME -> {
                    val f = Frame()
                    when {
                        plotNext -> { plotFrame = f; plotNext = false }
                        top is Legend -> top.frame = f
                        top is Text -> top.frame = f
                        chartFrame == null && stack.size <= 1 -> chartFrame = f
                    }
                    last = f
                }
                PLOTAREA -> plotNext = true
                SERIES -> {
                    val s = Series(series.size)
                    s.textCats = BiffStream.u16(d, o) != 1
                    s.catCount = BiffStream.u16(d, o + 4)
                    s.valCount = BiffStream.u16(d, o + 6)
                    series.add(s)
                    last = s
                }
                AI -> {
                    val id = BiffStream.u8(d, o)
                    val rt = BiffStream.u8(d, o + 1)
                    val cce = BiffStream.u16(d, o + 6)
                    val names: (Int) -> String? = if (r.biff8) r::sheetName else { k -> r.sheetInfos.getOrNull(k)?.first }
                    val refs = if (rt == 2 && cce > 0) XlsFormula(names, biff8 = r.biff8).refs(d, o + 8, cce) else emptyList()
                    if (id == 2 && top is Series) top.catFormat = BiffStream.u16(d, o + 4).takeIf { it != 0 }?.let { r.formatCode(it) }
                    when (top) {
                        is Series -> when (id) {
                            0 -> top.nameRef = refs
                            1 -> top.valRef = refs
                            2 -> top.catRef = refs
                            3 -> top.bubbleRef = refs
                        }
                        is Text -> if (id == 0) top.ref = refs
                    }
                }
                SERIESTEXT -> {
                    val rd = BiffReader(d, listOf(BiffRecord(rec.type, o + 2, maxOf(0, rec.size - 2), rec.index)), r.charset)
                    val text = runCatching { r.shortString(rd) }.getOrNull()
                    when (top) {
                        is Series -> top.name = text
                        is Text -> top.text = text
                    }
                }
                DATAFORMAT -> {
                    val xi = BiffStream.u16(d, o)
                    val f = Fmt(if (xi == 0xFFFF) -1 else xi)
                    when (top) {
                        is Series -> top.formats[f.point] = f
                        is Group -> top.fmt = f
                    }
                    last = f
                }
                LINEFORMAT -> {
                    val l = Line(rgb(o), BiffStream.u16(d, o + 4), BiffStream.i16(d, o + 6), BiffStream.u16(d, o + 8) and 1 != 0)
                    val t = lineTarget
                    if (t != null) { t(l); lineTarget = null } else when (top) {
                        is Fmt -> top.line = l
                        is Frame -> top.line = l
                    }
                }
                AREAFORMAT -> {
                    val flags = BiffStream.u16(d, o + 10)
                    val a = Area(rgb(o), rgb(o + 4), BiffStream.u16(d, o + 8), flags and 1 != 0, flags and 2 != 0)
                    when (top) {
                        is Fmt -> top.area = a
                        is Frame -> top.area = a
                    }
                }
                PIEFORMAT -> (top as? Fmt)?.explode = BiffStream.i16(d, o)
                MARKERFORMAT -> {
                    val flags = BiffStream.u16(d, o + 10)
                    val size = if (rec.size >= 20) BiffStream.i32(d, o + 16) / 20f else 5f
                    (top as? Fmt)?.marker = Marker(rgb(o), rgb(o + 4), BiffStream.u16(d, o + 8), flags and 1 != 0, flags and 0x10 != 0, flags and 0x20 != 0, size)
                }
                SERFMT -> (top as? Fmt)?.smooth = BiffStream.u16(d, o) and 1 != 0
                ATTACHEDLABEL -> (top as? Fmt)?.labels = BiffStream.u16(d, o)
                SERTOCRT -> (top as? Series)?.group = BiffStream.u16(d, o)
                SERPARENT -> (top as? Series)?.aux = true
                SHTPROPS -> blanks = BiffStream.u8(d, o + 2)
                AXISPARENT -> { axisParent = BiffStream.u16(d, o); last = axisParent }
                AXIS -> { val a = Axis(BiffStream.u16(d, o), axisParent); axes.add(a); last = a }
                CATSERRANGE -> (top as? Axis)?.let { a ->
                    a.labelSkip = BiffStream.u16(d, o + 2).coerceAtLeast(1)
                    val flags = BiffStream.u16(d, o + 6)
                    a.between = flags and 1 != 0
                    a.crossMax = flags and 2 != 0
                    a.reversed = flags and 4 != 0
                }
                VALUERANGE -> (top as? Axis)?.let { a ->
                    a.value = true
                    val flags = BiffStream.u16(d, o + 40)
                    if (flags and 1 == 0) a.min = BiffStream.f64(d, o)
                    if (flags and 2 == 0) a.max = BiffStream.f64(d, o + 8)
                    if (flags and 4 == 0) a.major = BiffStream.f64(d, o + 16)
                    if (flags and 0x10 == 0) a.cross = BiffStream.f64(d, o + 32)
                    a.log = flags and 0x20 != 0
                    a.reversed = flags and 0x40 != 0
                    a.crossMax = flags and 0x80 != 0
                }
                TICK -> (top as? Axis)?.let { a ->
                    a.tickMajor = BiffStream.u8(d, o)
                    a.tickLabels = BiffStream.u8(d, o + 2)
                    val flags = BiffStream.u16(d, o + 24)
                    if (flags and 1 == 0) a.textColor = rgb(o + 4)
                }
                IFMTRECORD -> (top as? Axis)?.format = BiffStream.u16(d, o)
                FONTX -> when (top) {
                    is Axis -> top.font = BiffStream.u16(d, o)
                    is Text -> { top.font = BiffStream.u16(d, o); top.legend?.font = top.font }
                    is Legend -> top.font = BiffStream.u16(d, o)
                }
                AXISLINEFORMAT -> (top as? Axis)?.let { a -> val id = BiffStream.u16(d, o); lineTarget = { l -> a.lines[id] = l } }
                CHARTFORMAT -> { val g = Group(axisParent, BiffStream.u16(d, o + 16) and 1 != 0); groups.add(g); last = g }
                BAR -> (top as? Group)?.let { g ->
                    g.kind = "bar"
                    g.overlap = -BiffStream.i16(d, o)
                    g.gap = BiffStream.u16(d, o + 2)
                    val f = BiffStream.u16(d, o + 4)
                    g.horizontal = f and 1 != 0
                    g.stacked = f and 2 != 0
                    g.percent = f and 4 != 0
                }
                LINE, AREA -> (top as? Group)?.let { g ->
                    g.kind = if (rec.type == LINE) "line" else "area"
                    val f = BiffStream.u16(d, o)
                    g.stacked = f and 1 != 0
                    g.percent = f and 2 != 0
                }
                PIE, BOPPOP -> (top as? Group)?.let { g ->
                    g.kind = "pie"
                    if (rec.type == PIE) {
                        g.start = BiffStream.u16(d, o)
                        g.hole = BiffStream.u16(d, o + 2)
                    }
                }
                SCATTER -> (top as? Group)?.let { g ->
                    g.kind = "scatter"
                    g.bubbles = BiffStream.u16(d, o + 4) and 1 != 0
                }
                RADAR, RADARAREA -> (top as? Group)?.let { g -> g.kind = "radar"; g.filledRadar = rec.type == RADARAREA }
                SURF -> (top as? Group)?.kind = "surface"
                LEGEND -> {
                    val lg = Legend(BiffStream.u8(d, o + 16))
                    (top as? Group)?.legend = lg
                    last = lg
                }
                DEFAULTTEXT -> defaultTextNext = BiffStream.u16(d, o) + 1
                TEXT -> {
                    val flags = BiffStream.u16(d, o + 24)
                    val t = Text(rgb(o + 4), flags and 1 != 0, flags and 0x40 != 0, flags, if (rec.size >= 30) BiffStream.u16(d, o + 28) and 0xF else 0)
                    when {
                        top is Legend -> t.legend = top
                        defaultTextNext > 0 -> { t.link = -defaultTextNext; defaultTextNext = 0; texts.add(t) }
                        else -> texts.add(t)
                    }
                    last = t
                }
                OBJECTLINK -> (top as? Text)?.let { t ->
                    t.link = BiffStream.u16(d, o)
                    t.series = BiffStream.u16(d, o + 2)
                    t.point = BiffStream.u16(d, o + 4).let { if (it == 0xFFFF) -1 else it }
                }
                DROPBAR -> { val f = Frame(); groups.lastOrNull()?.dropBars?.add(f); last = f }
                CRTLINE -> groups.lastOrNull()?.let { g -> val id = BiffStream.u16(d, o); lineTarget = { l -> g.lines[id] = l } }
                SIINDEX -> si = BiffStream.u16(d, o)
                NUMBER -> if (si > 0) put(si, BiffStream.u16(d, o + 2), BiffStream.u16(d, o), BiffStream.f64(d, o + 6))
                LABEL -> if (si > 0) {
                    val rd = BiffReader(d, listOf(BiffRecord(rec.type, o + 6, maxOf(0, rec.size - 6), rec.index)), r.charset)
                    runCatching { r.string8(rd) }.getOrNull()?.let { put(si, BiffStream.u16(d, o + 2), BiffStream.u16(d, o), it) }
                }
            }
            if (rec.type == XlsReader.EOF && depth <= 0) break
        }
        defaultFont = (texts.firstOrNull { it.link == -3 } ?: texts.firstOrNull { it.link < 0 })?.font
        texts.removeAll { it.link < 0 }
    }

    private fun put(si: Int, col: Int, row: Int, v: Any) {
        cache.getOrPut(si) { HashMap() }.getOrPut(col) { HashMap() }[row] = v
    }

    private fun rgb(o: Int): Int = (BiffStream.u8(d, o) shl 16) or (BiffStream.u8(d, o + 1) shl 8) or BiffStream.u8(d, o + 2) or -0x1000000

    private fun hex(c: Int): String = String.format("%06X", c and 0xFFFFFF)

    private fun esc(s: String): String = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
        .filter { it == '\t' || it == '\n' || it >= ' ' }

    private fun palette(i: Int): Int = IndexedColors.get(i, r.palette) ?: -0x1000000

    /** Hücre değerleri: önce önbellek, yoksa başvurulan hücreler; sondaki boşlar atılır (tarih eksenindeki gibi). */
    private fun values(s: Series, si: Int, refs: List<XlsFormula.Ref>, count: Int): List<Any?> {
        val c = cache[si]?.get(s.index)
        if (c != null && c.isNotEmpty()) {
            val n = (c.keys.maxOrNull() ?: -1) + 1
            return List(n) { c[it] }
        }
        val out = ArrayList<Any?>()
        for (ref in refs) {
            val sheet = ref.sheet?.let { r.sheetByName(it) } ?: continue
            val rg = ref.range
            if ((rg.r2 - rg.r1 + 1).toLong() * (rg.c2 - rg.c1 + 1) > 10_000) continue
            for (row in rg.r1..rg.r2) for (col in rg.c1..rg.c2) {
                out.add(sheet.cell(row, col)?.value?.let { if (it is RichText) it.text else it })
            }
        }
        while (out.isNotEmpty() && out.last() == null) out.removeAt(out.size - 1)
        return out
    }

    private fun text(v: Any?): String = when (v) {
        null -> ""
        is Double -> if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()
        is Boolean -> if (v) "TRUE" else "FALSE"
        else -> v.toString()
    }

    private fun lineXml(l: Line?, autoColor: Int?, autoWidth: Float, sb: StringBuilder) {
        if (l == null || l.auto) {
            if (autoColor == null) return
            sb.append("<a:ln w=\"${(autoWidth * 12700).toInt()}\"><a:solidFill><a:srgbClr val=\"${hex(autoColor)}\"/></a:solidFill></a:ln>")
            return
        }
        if (l.pattern == 5) { sb.append("<a:ln><a:noFill/></a:ln>"); return }
        val w = when (l.weight) { -1 -> 0.5f; 0 -> 0.75f; 1 -> 1.5f; else -> 2.25f }
        val dash = when (l.pattern) { 1 -> "dash"; 2 -> "sysDot"; 3 -> "dashDot"; 4 -> "lgDashDotDot"; else -> null }
        val color = when (l.pattern) { 6 -> SheetColors.mix(l.color, -1, 0.25f); 7 -> SheetColors.mix(l.color, -1, 0.5f); 8 -> SheetColors.mix(l.color, -1, 0.75f); else -> l.color }
        sb.append("<a:ln w=\"${(w * 12700).toInt()}\"><a:solidFill><a:srgbClr val=\"${hex(color)}\"/></a:solidFill>")
        if (dash != null) sb.append("<a:prstDash val=\"$dash\"/>")
        sb.append("</a:ln>")
    }

    private fun fillXml(a: Area?, autoColor: Int?, sb: StringBuilder) {
        if (a == null || a.auto) {
            if (autoColor != null) sb.append("<a:solidFill><a:srgbClr val=\"${hex(autoColor)}\"/></a:solidFill>")
            return
        }
        if (a.pattern == 0) sb.append("<a:noFill/>") else sb.append("<a:solidFill><a:srgbClr val=\"${hex(a.fore)}\"/></a:solidFill>")
    }

    private fun spPr(area: Area?, autoFill: Int?, line: Line?, autoLine: Int?, autoWidth: Float, sb: StringBuilder) {
        val inner = StringBuilder()
        fillXml(area, autoFill, inner)
        lineXml(line, autoLine, autoWidth, inner)
        if (inner.isNotEmpty()) sb.append("<c:spPr>").append(inner).append("</c:spPr>")
    }

    private fun fontXml(ifnt: Int?, color: Int?, sb: StringBuilder, bold: Boolean? = null) {
        val f = r.fontAt(ifnt ?: defaultFont ?: 0)
        val b = bold ?: f.bold
        sb.append("<a:defRPr sz=\"${(f.size * 100).toInt()}\" b=\"${if (b) 1 else 0}\" i=\"${if (f.italic) 1 else 0}\">")
        sb.append("<a:solidFill><a:srgbClr val=\"${hex(color ?: f.color ?: -0x1000000)}\"/></a:solidFill>")
        f.name?.let { sb.append("<a:latin typeface=\"${esc(it)}\"/>") }
        sb.append("</a:defRPr>")
    }

    private fun txPr(ifnt: Int?, color: Int?, sb: StringBuilder) {
        sb.append("<c:txPr><a:bodyPr/><a:lstStyle/><a:p><a:pPr>")
        fontXml(ifnt, color, sb)
        sb.append("</a:pPr><a:endParaRPr lang=\"tr-TR\"/></a:p></c:txPr>")
    }

    private fun titleXml(t: Text, sb: StringBuilder, bold: Boolean?) {
        val text = t.text ?: t.ref.firstOrNull()?.let { ref ->
            val sheet = ref.sheet?.let { r.sheetByName(it) }
            text(sheet?.cell(ref.range.r1, ref.range.c1)?.value)
        } ?: return
        if (text.isEmpty() || t.deleted) return
        sb.append("<c:title><c:tx><c:rich><a:bodyPr/><a:lstStyle/>")
        for (line in text.replace("\r\n", "\n").replace('\r', '\n').split('\n')) {
            sb.append("<a:p><a:pPr>")
            fontXml(t.font, if (t.autoColor) null else t.color, sb, bold)
            sb.append("</a:pPr><a:r><a:t>${esc(line)}</a:t></a:r></a:p>")
        }
        sb.append("</c:rich></c:tx><c:overlay val=\"0\"/>")
        t.frame?.let { f -> spPr(f.area, null, f.line, null, 0.75f, sb) }
        sb.append("</c:title>")
    }

    private fun labelsXml(flags: Int, sb: StringBuilder, idx: Int? = null) {
        if (idx != null) sb.append("<c:dLbl><c:idx val=\"$idx\"/>") else sb.append("<c:dLbls>")
        val label = labelText(-1, -1)
        if (label != null) txPr(label.font, if (label.autoColor) null else label.color, sb)
        sb.append("<c:showLegendKey val=\"0\"/>")
        sb.append("<c:showVal val=\"${if (flags and 1 != 0) 1 else 0}\"/>")
        sb.append("<c:showCatName val=\"${if (flags and 0x14 != 0) 1 else 0}\"/>")
        sb.append("<c:showSerName val=\"${if (flags and 0x40 != 0) 1 else 0}\"/>")
        sb.append("<c:showPercent val=\"${if (flags and 0x6 != 0) 1 else 0}\"/>")
        sb.append("<c:showBubbleSize val=\"${if (flags and 0x20 != 0) 1 else 0}\"/>")
        sb.append(if (idx != null) "</c:dLbl>" else "</c:dLbls>")
    }

    private fun labelText(series: Int, point: Int): Text? = texts.firstOrNull { it.link == 4 && (series < 0 || it.series == series) && (point < 0 || it.point == point) }

    internal fun xml(): String? {
        val visible = series.filter { !it.aux }
        if (visible.isEmpty() || groups.isEmpty()) return null
        val sb = StringBuilder(4096)
        sb.append("<c:chartSpace xmlns:c=\"http://schemas.openxmlformats.org/drawingml/2006/chart\" xmlns:a=\"http://schemas.openxmlformats.org/drawingml/2006/main\">")
        sb.append("<c:roundedCorners val=\"0\"/><c:chart>")
        texts.firstOrNull { it.link == 1 }?.let { titleXml(it, sb, null) }
        sb.append("<c:autoTitleDeleted val=\"1\"/><c:plotArea><c:layout/>")
        var auto = 0
        val usedAxes = HashSet<Int>()
        for ((gi, g) in groups.withIndex()) {
            val members = visible.filter { it.group == gi }
            if (members.isEmpty()) continue
            val pie = g.kind == "pie"
            val tag = when (g.kind) {
                "bar" -> "barChart"
                "line" -> "lineChart"
                "area" -> "areaChart"
                "pie" -> if (g.hole > 0) "doughnutChart" else "pieChart"
                "scatter" -> if (g.bubbles) "bubbleChart" else "scatterChart"
                "radar" -> "radarChart"
                else -> "surfaceChart"
            }
            sb.append("<c:$tag>")
            when (tag) {
                "barChart" -> sb.append("<c:barDir val=\"${if (g.horizontal) "bar" else "col"}\"/>")
                "scatterChart" -> sb.append("<c:scatterStyle val=\"lineMarker\"/>")
                "radarChart" -> sb.append("<c:radarStyle val=\"${if (g.filledRadar) "filled" else "marker"}\"/>")
            }
            if (tag == "barChart" || tag == "lineChart" || tag == "areaChart") {
                sb.append("<c:grouping val=\"${if (g.percent) "percentStacked" else if (g.stacked) "stacked" else if (tag == "barChart") "clustered" else "standard"}\"/>")
            }
            sb.append("<c:varyColors val=\"${if (g.varied || pie) 1 else 0}\"/>")
            for (s in members) {
                val k = auto++
                sb.append("<c:ser><c:idx val=\"${s.index}\"/><c:order val=\"${s.index}\"/>")
                val name = s.name ?: s.nameRef.firstOrNull()?.let { ref ->
                    ref.sheet?.let { r.sheetByName(it) }?.cell(ref.range.r1, ref.range.c1)?.value?.let { text(if (it is RichText) it.text else it) }
                }
                if (name != null) sb.append("<c:tx><c:v>${esc(name)}</c:v></c:tx>")
                val base = s.formats[-1] ?: g.fmt
                val lineKind = g.kind == "line" || g.kind == "scatter" || g.kind == "radar" && !g.filledRadar
                val fillAuto = palette(24 + k % 8)
                val lineAuto = palette(32 + k % 8)
                if (lineKind) spPr(null, null, base?.line, lineAuto, 1.5f, sb)
                else if (!pie) spPr(base?.area, fillAuto, base?.line, -0x1000000, 0.75f, sb)
                else spPr(base?.area?.takeIf { !it.auto }, null, base?.line, -0x1000000, 0.75f, sb)
                if (g.kind == "bar") sb.append("<c:invertIfNegative val=\"${if (base?.area?.invertNeg == true) 1 else 0}\"/>")
                if (lineKind) markerXml(base?.marker, k, lineAuto, sb)
                val values = values(s, 1, s.valRef, s.valCount)
                if (pie) {
                    for (p in values.indices) {
                        val f = s.formats[p]
                        val area = f?.area?.takeIf { !it.auto } ?: base?.area?.takeIf { !it.auto && !g.varied }
                        sb.append("<c:dPt><c:idx val=\"$p\"/>")
                        (f?.explode ?: base?.explode)?.takeIf { it > 0 }?.let { sb.append("<c:explosion val=\"$it\"/>") }
                        spPr(area, palette(24 + p % 8), f?.line ?: base?.line, -0x1000000, 0.75f, sb)
                        sb.append("</c:dPt>")
                    }
                } else {
                    for ((p, f) in s.formats) {
                        if (p < 0 || (f.area == null && f.line == null && f.marker == null)) continue
                        sb.append("<c:dPt><c:idx val=\"$p\"/>")
                        if (lineKind && f.marker != null) markerXml(f.marker, k, lineAuto, sb)
                        if (lineKind) spPr(null, null, f.line, null, 1.5f, sb) else spPr(f.area, null, f.line, null, 0.75f, sb)
                        sb.append("</c:dPt>")
                    }
                }
                val labelFlags = base?.labels ?: 0
                val pointLabels = s.formats.filter { it.key >= 0 && it.value.labels != 0 }
                if (labelFlags != 0 || pointLabels.isNotEmpty()) {
                    sb.append("<c:dLbls>")
                    for ((p, f) in pointLabels) labelsXml(f.labels, sb, p)
                    val label = labelText(s.index, -1)
                    if (label != null) txPr(label.font, if (label.autoColor) null else label.color, sb)
                    sb.append("<c:showLegendKey val=\"0\"/><c:showVal val=\"${if (labelFlags and 1 != 0) 1 else 0}\"/>")
                    sb.append("<c:showCatName val=\"${if (labelFlags and 0x14 != 0) 1 else 0}\"/><c:showSerName val=\"${if (labelFlags and 0x40 != 0) 1 else 0}\"/>")
                    sb.append("<c:showPercent val=\"${if (labelFlags and 0x6 != 0) 1 else 0}\"/><c:showBubbleSize val=\"${if (labelFlags and 0x20 != 0) 1 else 0}\"/></c:dLbls>")
                }
                val cats = values(s, 2, s.catRef, s.catCount).takeIf { v -> v.any { it != null } }
                    ?: visible.firstOrNull()?.takeIf { it !== s }?.let { f -> values(f, 2, f.catRef, f.catCount).takeIf { v -> v.any { it != null } } }
                if (g.kind == "scatter") {
                    if (cats != null && cats.all { it == null || it is Double }) seriesData("xVal", cats, numeric = true, sb)
                    else if (cats != null) seriesData("xVal", cats, numeric = false, sb)
                    seriesData("yVal", values, numeric = true, sb)
                    if (g.bubbles) seriesData("bubbleSize", values(s, 3, s.bubbleRef, s.valCount), numeric = true, sb)
                } else {
                    if (cats != null) {
                        val format = s.catFormat ?: s.catRef.firstOrNull()?.let { ref -> ref.sheet?.let { r.sheetByName(it) }?.let { sh ->
                            sh.cell(ref.range.r1, ref.range.c1)?.let { c -> r.styleFormat(c.style) }
                        } }
                        seriesData("cat", cats, numeric = cats.all { it == null || it is Double }, sb, format)
                    }
                    seriesData("val", values, numeric = true, sb)
                }
                if (lineKind && base?.smooth == true) sb.append("<c:smooth val=\"1\"/>") else if (lineKind) sb.append("<c:smooth val=\"0\"/>")
                sb.append("</c:ser>")
            }
            when (tag) {
                "barChart" -> sb.append("<c:gapWidth val=\"${g.gap}\"/><c:overlap val=\"${if (g.stacked || g.percent) 100 else g.overlap.coerceIn(-100, 100)}\"/>")
                "lineChart" -> {
                    g.lines[1]?.let { l -> sb.append("<c:hiLowLines>"); spPr(null, null, l, null, 0.75f, sb); sb.append("</c:hiLowLines>") }
                    if (g.dropBars.size >= 2) {
                        sb.append("<c:upDownBars><c:gapWidth val=\"150\"/><c:upBars>")
                        spPr(g.dropBars[0].area, -1, g.dropBars[0].line, -0x1000000, 0.75f, sb)
                        sb.append("</c:upBars><c:downBars>")
                        spPr(g.dropBars[1].area, -0x1000000, g.dropBars[1].line, -0x1000000, 0.75f, sb)
                        sb.append("</c:downBars></c:upDownBars>")
                    }
                    sb.append("<c:marker val=\"1\"/>")
                }
                "pieChart" -> sb.append("<c:firstSliceAng val=\"${g.start}\"/>")
                "doughnutChart" -> sb.append("<c:firstSliceAng val=\"${g.start}\"/><c:holeSize val=\"${g.hole.coerceIn(10, 90)}\"/>")
                "bubbleChart" -> sb.append("<c:bubbleScale val=\"100\"/>")
            }
            if (!pie) {
                val baseId = if (g.axisParent == 1) 10 else 1
                sb.append("<c:axId val=\"$baseId\"/><c:axId val=\"${baseId + 1}\"/>")
                usedAxes.add(g.axisParent)
            }
            sb.append("</c:$tag>")
        }
        for (parent in usedAxes.sorted()) axesXml(parent, sb)
        plotFrame?.let { f -> spPr(f.area, null, f.line, null, 0.75f, sb) }
        sb.append("</c:plotArea>")
        groups.firstNotNullOfOrNull { it.legend }?.let { lg ->
            val pos = when (lg.pos) { 0 -> "b"; 1 -> "tr"; 2 -> "t"; 4 -> "l"; else -> "r" }
            sb.append("<c:legend><c:legendPos val=\"$pos\"/><c:overlay val=\"0\"/>")
            lg.frame?.let { f -> spPr(f.area, null, f.line, null, 0.75f, sb) }
            txPr(lg.font, null, sb)
            sb.append("</c:legend>")
        }
        sb.append("<c:plotVisOnly val=\"1\"/><c:dispBlanksAs val=\"${when (blanks) { 1 -> "zero"; 2 -> "span"; else -> "gap" }}\"/></c:chart>")
        val cf = chartFrame
        spPr(cf?.area, -1, cf?.line, -0x1000000, 0.75f, sb)
        txPr(defaultFont, null, sb)
        sb.append("</c:chartSpace>")
        return sb.toString()
    }

    private val markerSymbols = listOf("diamond", "square", "triangle", "x", "star", "circle", "plus", "dash", "dot")

    private fun markerXml(m: Marker?, k: Int, auto: Int, sb: StringBuilder) {
        if (m != null && !m.auto && m.type == 0) { sb.append("<c:marker><c:symbol val=\"none\"/></c:marker>"); return }
        val symbol = if (m == null || m.auto) markerSymbols[k % 7] else when (m.type) {
            1 -> "square"; 2 -> "diamond"; 3 -> "triangle"; 4 -> "x"; 5 -> "star"; 6 -> "dash"; 7 -> "dot"; 8 -> "circle"; 9 -> "plus"; else -> "square"
        }
        val size = (m?.size ?: 5f).toInt().coerceIn(2, 72)
        sb.append("<c:marker><c:symbol val=\"$symbol\"/><c:size val=\"$size\"/><c:spPr>")
        if (m == null || m.auto) sb.append("<a:solidFill><a:srgbClr val=\"${hex(auto)}\"/></a:solidFill><a:ln w=\"9525\"><a:solidFill><a:srgbClr val=\"${hex(auto)}\"/></a:solidFill></a:ln>")
        else {
            if (m.noFill) sb.append("<a:noFill/>") else sb.append("<a:solidFill><a:srgbClr val=\"${hex(m.back)}\"/></a:solidFill>")
            if (m.noLine) sb.append("<a:ln><a:noFill/></a:ln>") else sb.append("<a:ln w=\"9525\"><a:solidFill><a:srgbClr val=\"${hex(m.fore)}\"/></a:solidFill></a:ln>")
        }
        sb.append("</c:spPr></c:marker>")
    }

    private fun seriesData(tag: String, values: List<Any?>, numeric: Boolean, sb: StringBuilder, format: String? = null) {
        sb.append("<c:$tag>")
        if (numeric) {
            sb.append("<c:numLit><c:formatCode>${esc(format ?: "General")}</c:formatCode><c:ptCount val=\"${values.size}\"/>")
            for ((i, v) in values.withIndex()) if (v is Double && !v.isNaN()) sb.append("<c:pt idx=\"$i\"><c:v>$v</c:v></c:pt>")
            sb.append("</c:numLit>")
        } else {
            sb.append("<c:strLit><c:ptCount val=\"${values.size}\"/>")
            for ((i, v) in values.withIndex()) if (v != null) sb.append("<c:pt idx=\"$i\"><c:v>${esc(text(v))}</c:v></c:pt>")
            sb.append("</c:strLit>")
        }
        sb.append("</c:$tag>")
    }

    private fun axesXml(parent: Int, sb: StringBuilder) {
        val list = axes.filter { it.parent == parent }
        val baseId = if (parent == 1) 10 else 1
        val group = groups.firstOrNull { it.axisParent == parent }
        val horizontal = group?.horizontal == true && group.kind == "bar"
        val scatter = group?.kind == "scatter"
        val cat = list.firstOrNull { it.type == 0 }
        val value = list.firstOrNull { it.type == 1 }
        val catTitle = texts.firstOrNull { it.link == 3 }
        val valTitle = texts.firstOrNull { it.link == 2 }
        fun common(a: Axis?, id: Int, cross: Int, pos: String, title: Text?) {
            sb.append("<c:axId val=\"$id\"/><c:scaling>")
            if (a?.log == true) sb.append("<c:logBase val=\"10\"/>")
            sb.append("<c:orientation val=\"${if (a?.reversed == true) "maxMin" else "minMax"}\"/>")
            a?.max?.let { sb.append("<c:max val=\"$it\"/>") }
            a?.min?.let { sb.append("<c:min val=\"$it\"/>") }
            sb.append("</c:scaling><c:delete val=\"${if (a == null) 1 else 0}\"/><c:axPos val=\"$pos\"/>")
            a?.lines?.get(1)?.let { l -> if (l.pattern != 5) { sb.append("<c:majorGridlines>"); spPr(null, null, l, null, 0.75f, sb); sb.append("</c:majorGridlines>") } }
            a?.lines?.get(2)?.let { l -> if (l.pattern != 5) { sb.append("<c:minorGridlines>"); spPr(null, null, l, null, 0.75f, sb); sb.append("</c:minorGridlines>") } }
            if (parent == 0 && title != null) titleXml(title, sb, null)
            a?.format?.let { f -> r.formatCode(f)?.let { sb.append("<c:numFmt formatCode=\"${esc(it)}\" sourceLinked=\"0\"/>") } }
            val tick = when (a?.tickMajor) { 0 -> "none"; 1 -> "in"; 3 -> "cross"; else -> "out" }
            sb.append("<c:majorTickMark val=\"$tick\"/><c:minorTickMark val=\"none\"/>")
            sb.append("<c:tickLblPos val=\"${when (a?.tickLabels) { 0 -> "none"; 1 -> "low"; 2 -> "high"; else -> "nextTo" }}\"/>")
            spPr(null, null, a?.lines?.get(0), -0x1000000, 0.75f, sb)
            txPr(a?.font, a?.textColor, sb)
            sb.append("<c:crossAx val=\"$cross\"/>")
        }
        val catPos = if (horizontal) (if (parent == 1) "r" else "l") else (if (parent == 1) "t" else "b")
        val valPos = if (horizontal) (if (parent == 1) "t" else "b") else (if (parent == 1) "r" else "l")
        if (scatter) {
            sb.append("<c:valAx>")
            common(cat, baseId, baseId + 1, catPos, catTitle)
            sb.append("<c:crossBetween val=\"midCat\"/>")
            cat?.major?.let { sb.append("<c:majorUnit val=\"$it\"/>") }
            sb.append("</c:valAx>")
        } else {
            sb.append("<c:catAx>")
            common(cat, baseId, baseId + 1, catPos, catTitle)
            if (cat != null && cat.labelSkip > 1) sb.append("<c:tickLblSkip val=\"${cat.labelSkip}\"/>")
            sb.append("</c:catAx>")
        }
        sb.append("<c:valAx>")
        common(value, baseId + 1, baseId, valPos, valTitle)
        if (value?.crossMax == true || parent == 1) sb.append("<c:crosses val=\"max\"/>") else value?.cross?.let { sb.append("<c:crossesAt val=\"$it\"/>") }
        sb.append("<c:crossBetween val=\"${if (cat?.between == false || scatter) "midCat" else "between"}\"/>")
        value?.major?.let { sb.append("<c:majorUnit val=\"$it\"/>") }
        sb.append("</c:valAx>")
    }

    companion object {
        private const val CHART = 0x1002
        private const val AI = 0x1051
        private const val SERIES = 0x1003
        private const val DATAFORMAT = 0x1006
        private const val LINEFORMAT = 0x1007
        private const val MARKERFORMAT = 0x1009
        private const val AREAFORMAT = 0x100A
        private const val PIEFORMAT = 0x100B
        private const val ATTACHEDLABEL = 0x100C
        private const val SERIESTEXT = 0x100D
        private const val CHARTFORMAT = 0x1014
        private const val LEGEND = 0x1015
        private const val BAR = 0x1017
        private const val LINE = 0x1018
        private const val PIE = 0x1019
        private const val AREA = 0x101A
        private const val SCATTER = 0x101B
        private const val CRTLINE = 0x101C
        private const val AXIS = 0x101D
        private const val TICK = 0x101E
        private const val VALUERANGE = 0x101F
        private const val CATSERRANGE = 0x1020
        private const val AXISLINEFORMAT = 0x1021
        private const val DEFAULTTEXT = 0x1024
        private const val TEXT = 0x1025
        private const val FONTX = 0x1026
        private const val OBJECTLINK = 0x1027
        private const val FRAME = 0x1032
        private const val BEGIN = 0x1033
        private const val END = 0x1034
        private const val PLOTAREA = 0x1035
        private const val DROPBAR = 0x103D
        private const val RADAR = 0x103E
        private const val SURF = 0x103F
        private const val RADARAREA = 0x1040
        private const val AXISPARENT = 0x1041
        private const val SHTPROPS = 0x1044
        private const val SERTOCRT = 0x1045
        private const val SERPARENT = 0x104A
        private const val IFMTRECORD = 0x104E
        private const val SERFMT = 0x105D
        private const val BOPPOP = 0x1061
        private const val SIINDEX = 0x1065
        private const val NUMBER = 0x0203
        private const val LABEL = 0x0204
    }
}
