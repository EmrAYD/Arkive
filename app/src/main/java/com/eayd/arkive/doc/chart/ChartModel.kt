package com.eayd.arkive.doc.chart

import com.eayd.arkive.doc.drawingml.DrawingStyle
import com.eayd.arkive.doc.drawingml.FillSpec
import com.eayd.arkive.doc.drawingml.LineSpec
import com.eayd.arkive.doc.drawingml.kid
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import com.eayd.arkive.doc.xml.parseFloatOrNull

/** Grafik türleri; üç boyutlu türler iki boyutlu karşılıklarıyla çizilir. */
enum class ChartKind { Bar, Line, Area, Pie, Doughnut, Scatter, Bubble, Radar, Stock, Surface }

enum class Grouping { Standard, Clustered, Stacked, PercentStacked }

/** Dolgu ve çizgi; null "otomatik" (grafik stilinden), [FillSpec.None] ve [NO_LINE] "yok" demektir. */
class Look(val fill: FillSpec? = null, val line: LineSpec? = null, val noLine: Boolean = false, val lineWidth: Float? = null) {
    val hasOwnFill: Boolean get() = fill != null
    val hasOwnLine: Boolean get() = line != null || noLine

    companion object {
        val AUTO = Look()
    }
}

class Marker(val symbol: String?, val size: Float?, val look: Look)

/** Veri etiketleri; [position] ctr, inEnd, inBase, outEnd, t, b, l, r, bestFit. */
class Labels(
    val showValue: Boolean,
    val showCategory: Boolean,
    val showSeries: Boolean,
    val showPercent: Boolean,
    val showBubble: Boolean,
    val separator: String?,
    val position: String?,
    val format: String?,
    val text: XmlNode?,
    val look: Look,
    val deleted: Boolean,
    val points: Map<Int, Labels> = emptyMap(),
    /** Elle yazılmış etiket (c:tx/c:rich); alanların önbellek metinleri içindedir. */
    val rich: XmlNode? = null,
    /** Elle taşınmış etiketin varsayılan yerine göre kayması (grafik boyutunun kesri). */
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
) {
    val visible: Boolean get() = !deleted && (rich != null || showValue || showCategory || showSeries || showPercent || showBubble)
}

/** Hata çubukları: [vertical] değer yönünde; tür both/plus/minus; değer türü fixedVal, percentage, stdDev, stdErr, cust. */
class ErrorBars(
    val vertical: Boolean,
    val type: String,
    val valueType: String,
    val value: Double,
    val plus: DoubleArray?,
    val minus: DoubleArray?,
    val endCap: Boolean,
    val look: Look,
)

/** Veri dizisi: hücre önbelleklerinden okunmuş adlar, kategoriler ve değerler (boş hücre NaN). */
class Series(
    val index: Int,
    val order: Int,
    val name: String?,
    val categories: List<String>?,
    val categoryNumbers: DoubleArray?,
    val categoryFormat: String?,
    val values: DoubleArray,
    val valueFormat: String?,
    val bubbleSizes: DoubleArray?,
    val look: Look,
    val points: Map<Int, Look>,
    val explosion: Float,
    val pointExplosion: Map<Int, Float>,
    val marker: Marker?,
    val pointMarkers: Map<Int, Marker>,
    val smooth: Boolean,
    val labels: Labels?,
    val invertIfNegative: Boolean,
    /** Etiketlerin hücre aralığından gelen metinleri (c15:datalabelsRange önbelleği). */
    val labelRange: List<String>? = null,
    val errorBars: List<ErrorBars> = emptyList(),
)

class ChartGroup(
    val kind: ChartKind,
    val horizontal: Boolean,
    val grouping: Grouping,
    val varyColors: Boolean,
    val series: List<Series>,
    val axisIds: List<Int>,
    val gapWidth: Float,
    val overlap: Float,
    val holeSize: Float,
    val firstSliceAngle: Float,
    val scatterStyle: String?,
    val radarStyle: String?,
    val showMarkers: Boolean,
    val labels: Labels?,
    val hiLowLines: Look?,
    val upDownBars: Pair<Look, Look>?,
    val bubbleScale: Float,
)

enum class AxisKind { Category, Value, Date, Series }

class Axis(
    val id: Int,
    val kind: AxisKind,
    val position: String,
    val deleted: Boolean,
    val reversed: Boolean,
    val min: Double?,
    val max: Double?,
    val logBase: Double?,
    val majorUnit: Double?,
    val majorGrid: Look?,
    val minorGrid: Look?,
    val format: String?,
    val sourceLinked: Boolean,
    val majorTick: String,
    val labelPosition: String,
    val look: Look,
    val text: XmlNode?,
    val crossAxis: Int,
    val crosses: String?,
    val crossesAt: Double?,
    val crossBetween: String?,
    val title: Title?,
    val labelSkip: Int?,
    val dispUnit: Double,
)

/** Başlık: zengin metin (c:rich) ya da hücreden gelen düz metin. */
class Title(val rich: XmlNode?, val text: String?, val textStyle: XmlNode?, val overlay: Boolean, val layout: ManualLayout?, val look: Look)

class Legend(val position: String, val overlay: Boolean, val deleted: Set<Int>, val text: XmlNode?, val layout: ManualLayout?, val look: Look)

/** c:manualLayout: kesirler grafik alanına göre; [edge] değilse varsayılan konuma göre kaydırmadır. */
class ManualLayout(val inner: Boolean, val xEdge: Boolean, val yEdge: Boolean, val x: Float?, val y: Float?, val w: Float?, val h: Float?)

/** Veri tablosu (c:dTable): çizim alanının altında dizilerin değerleri. */
class DataTable(val horizontal: Boolean, val vertical: Boolean, val outline: Boolean, val keys: Boolean, val text: XmlNode?, val look: Look)

class Chart(
    val title: Title?,
    val autoTitle: String?,
    val groups: List<ChartGroup>,
    val axes: Map<Int, Axis>,
    val legend: Legend?,
    val plotLayout: ManualLayout?,
    val dataTable: DataTable?,
    val plotLook: Look,
    val spaceLook: Look,
    val baseText: XmlNode?,
    val style: Int,
    val blanksAsZero: Boolean,
    val date1904: Boolean,
    val roundedCorners: Boolean,
    val theme: Theme,
    val images: (String?) -> ImageRef?,
)

/** c:chartSpace okuyucusu: yalnızca dosyadaki önbellek değerleri kullanılır, hücreler hesaplanmaz. */
object ChartReader {

    /** [theme] grafiğin renk eşlemesiyle (c:clrMapOvr ya da varsayılan) kullanılır. */
    fun read(root: XmlNode, theme: Theme, images: (String?) -> ImageRef? = { null }): Chart? {
        val chart = root.kid("chart") ?: return null
        val override = root.kid("clrMapOvr")?.attrs?.mapKeys { it.key.substringAfter(':') }?.takeIf { it.isNotEmpty() }
        val th = theme.withMap(override ?: Theme.DEFAULT_MAP)
        val reader = Reader(th, images)
        val plot = chart.kid("plotArea") ?: return null
        val groups = ArrayList<ChartGroup>()
        val axes = LinkedHashMap<Int, Axis>()
        for (n in plot.kids) {
            when (n.localName) {
                "catAx", "valAx", "dateAx", "serAx" -> reader.axis(n)?.let { axes[it.id] = it }
                else -> reader.group(n)?.let { groups.add(it) }
            }
        }
        val titleNode = chart.kid("title")
        val autoDeleted = chart.kid("autoTitleDeleted")?.let { boolVal(it) } ?: false
        val title = titleNode?.let { reader.title(it) }
        val single = groups.flatMap { it.series }.singleOrNull()
        val autoTitle = when {
            title != null -> null
            autoDeleted || chart.kid("autoTitleDeleted") == null -> null
            single != null -> single.name
            else -> null
        }
        val legend = chart.kid("legend")?.let { reader.legend(it) }
        val style = root.kid("style")?.get("val")?.toIntOrNull()
            ?: root.kids.firstOrNull { it.localName == "AlternateContent" }?.let { ac -> ac.kids.firstNotNullOfOrNull { b -> b.kid("style")?.get("val")?.toIntOrNull() } }
            ?: 2
        return Chart(
            title = title,
            autoTitle = autoTitle,
            groups = groups,
            axes = axes,
            legend = legend,
            plotLayout = reader.layout(plot.kid("layout")),
            dataTable = plot.kid("dTable")?.let { t ->
                fun flag(name: String) = t.kid(name)?.let { boolVal(it) } ?: false
                DataTable(flag("showHorzBorder"), flag("showVertBorder"), flag("showOutline"), flag("showKeys"), t.kid("txPr"), reader.look(t.kid("spPr")))
            },
            plotLook = reader.look(plot.kid("spPr")),
            spaceLook = reader.look(root.kid("spPr")),
            baseText = root.kid("txPr"),
            style = style.let { if (it > 100) it - 100 else it }.coerceIn(1, 48),
            blanksAsZero = chart.kid("dispBlanksAs")?.get("val") == "zero",
            date1904 = root.kid("date1904")?.let { boolVal(it) } ?: false,
            roundedCorners = root.kid("roundedCorners")?.let { boolVal(it) } ?: false,
            theme = th,
            images = images,
        )
    }

    /** c:xxx val="1|0|true|false"; val yoksa doğru. */
    internal fun boolVal(n: XmlNode): Boolean = n["val"].let { it == null || it == "1" || it == "true" }

    private class Reader(val theme: Theme, val images: (String?) -> ImageRef?) {

        fun look(spPr: XmlNode?): Look {
            spPr ?: return Look.AUTO
            val fillNode = spPr.kids.firstOrNull { it.localName in FILLS }
            val fill = fillNode?.let { DrawingStyle.fill(spPr, theme, null, images) }
            val ln = spPr.kid("ln")
            var line: LineSpec? = null
            var noLine = false
            var width: Float? = null
            if (ln != null) {
                width = ln["w"]?.parseFloatOrNull()?.div(12700f)
                when {
                    ln.kid("noFill") != null -> noLine = true
                    ln.kids.any { it.localName in FILLS } -> line = DrawingStyle.line(spPr, theme)
                }
            }
            return Look(fill, line, noLine, width)
        }

        fun layout(n: XmlNode?): ManualLayout? {
            val m = n?.kid("manualLayout") ?: return null
            fun f(name: String) = m.kid(name)?.get("val")?.parseFloatOrNull()
            val x = f("x")
            val y = f("y")
            val w = f("w")
            val h = f("h")
            if (x == null && y == null && w == null && h == null) return null
            return ManualLayout(
                inner = m.kid("layoutTarget")?.get("val") == "inner",
                xEdge = m.kid("xMode")?.get("val") == "edge",
                yEdge = m.kid("yMode")?.get("val") == "edge",
                x = x, y = y, w = w, h = h,
            )
        }

        fun title(n: XmlNode): Title {
            val tx = n.kid("tx")
            val rich = tx?.kid("rich")
            val text = if (rich == null) tx?.let { cellText(it) } else null
            return Title(
                rich = rich,
                text = text,
                textStyle = n.kid("txPr"),
                overlay = n.kid("overlay")?.let { boolVal(it) } ?: false,
                layout = layout(n.kid("layout")),
                look = look(n.kid("spPr")),
            )
        }

        fun legend(n: XmlNode): Legend {
            val deleted = HashSet<Int>()
            for (e in n.kids) {
                if (e.localName != "legendEntry") continue
                val idx = e.kid("idx")?.get("val")?.toIntOrNull() ?: continue
                if (e.kid("delete")?.let { boolVal(it) } == true) deleted.add(idx)
            }
            return Legend(
                position = n.kid("legendPos")?.get("val") ?: "r",
                overlay = n.kid("overlay")?.let { boolVal(it) } ?: false,
                deleted = deleted,
                text = n.kid("txPr"),
                layout = layout(n.kid("layout")),
                look = look(n.kid("spPr")),
            )
        }

        fun axis(n: XmlNode): Axis? {
            val id = n.kid("axId")?.get("val")?.toIntOrNull() ?: return null
            val kind = when (n.localName) {
                "catAx" -> AxisKind.Category
                "dateAx" -> AxisKind.Date
                "serAx" -> AxisKind.Series
                else -> AxisKind.Value
            }
            val scaling = n.kid("scaling")
            val numFmt = n.kid("numFmt")
            val dispUnits = n.kid("dispUnits")
            val unit = dispUnits?.kid("custUnit")?.get("val")?.parseDoubleOrNull() ?: when (dispUnits?.kid("builtInUnit")?.get("val")) {
                "hundreds" -> 1e2
                "thousands" -> 1e3
                "tenThousands" -> 1e4
                "hundredThousands" -> 1e5
                "millions" -> 1e6
                "tenMillions" -> 1e7
                "hundredMillions" -> 1e8
                "billions" -> 1e9
                "trillions" -> 1e12
                else -> 1.0
            }
            return Axis(
                id = id,
                kind = kind,
                position = n.kid("axPos")?.get("val") ?: "b",
                deleted = n.kid("delete")?.let { boolVal(it) } ?: false,
                reversed = scaling?.kid("orientation")?.get("val") == "maxMin",
                min = scaling?.kid("min")?.get("val")?.parseDoubleOrNull(),
                max = scaling?.kid("max")?.get("val")?.parseDoubleOrNull(),
                logBase = scaling?.kid("logBase")?.get("val")?.parseDoubleOrNull()?.takeIf { it > 1.0 },
                majorUnit = n.kid("majorUnit")?.get("val")?.parseDoubleOrNull()?.takeIf { it > 0.0 },
                majorGrid = n.kid("majorGridlines")?.let { look(it.kid("spPr")) },
                minorGrid = n.kid("minorGridlines")?.let { look(it.kid("spPr")) },
                format = numFmt?.get("formatCode"),
                sourceLinked = numFmt?.get("sourceLinked").let { it == "1" || it == "true" },
                majorTick = n.kid("majorTickMark")?.get("val") ?: "out",
                labelPosition = n.kid("tickLblPos")?.get("val") ?: "nextTo",
                look = look(n.kid("spPr")),
                text = n.kid("txPr"),
                crossAxis = n.kid("crossAx")?.get("val")?.toIntOrNull() ?: 0,
                crosses = n.kid("crosses")?.get("val"),
                crossesAt = n.kid("crossesAt")?.get("val")?.parseDoubleOrNull(),
                crossBetween = n.kid("crossBetween")?.get("val"),
                title = n.kid("title")?.let { title(it) },
                labelSkip = n.kid("tickLblSkip")?.get("val")?.toIntOrNull()?.takeIf { it > 0 },
                dispUnit = unit,
            )
        }

        fun group(n: XmlNode): ChartGroup? {
            val name = n.localName
            val kind = when (name) {
                "barChart", "bar3DChart" -> ChartKind.Bar
                "lineChart", "line3DChart" -> ChartKind.Line
                "areaChart", "area3DChart" -> ChartKind.Area
                "pieChart", "pie3DChart", "ofPieChart" -> ChartKind.Pie
                "doughnutChart" -> ChartKind.Doughnut
                "scatterChart" -> ChartKind.Scatter
                "bubbleChart" -> ChartKind.Bubble
                "radarChart" -> ChartKind.Radar
                "stockChart" -> ChartKind.Stock
                "surfaceChart", "surface3DChart" -> ChartKind.Surface
                else -> return null
            }
            val grouping = when (n.kid("grouping")?.get("val")) {
                "stacked" -> Grouping.Stacked
                "percentStacked" -> Grouping.PercentStacked
                "clustered" -> Grouping.Clustered
                "standard" -> if (kind == ChartKind.Bar) Grouping.Clustered else Grouping.Standard
                else -> if (kind == ChartKind.Bar) Grouping.Clustered else Grouping.Standard
            }
            val series = n.kids.filter { it.localName == "ser" }.mapIndexed { i, s -> series(s, i, kind) }.sortedBy { it.order }
            val stacked = grouping == Grouping.Stacked || grouping == Grouping.PercentStacked
            val upDown = n.kid("upDownBars")?.let { u -> look(u.kid("upBars")?.kid("spPr")) to look(u.kid("downBars")?.kid("spPr")) }
            return ChartGroup(
                kind = kind,
                horizontal = n.kid("barDir")?.get("val") == "bar",
                grouping = grouping,
                varyColors = n.kid("varyColors")?.let { boolVal(it) } ?: (kind == ChartKind.Pie || kind == ChartKind.Doughnut),
                series = series,
                axisIds = n.kids.filter { it.localName == "axId" }.mapNotNull { it["val"]?.toIntOrNull() },
                gapWidth = n.kid("gapWidth")?.get("val")?.parseFloatOrNull() ?: 150f,
                overlap = n.kid("overlap")?.get("val")?.parseFloatOrNull() ?: if (stacked) 100f else 0f,
                holeSize = n.kid("holeSize")?.get("val")?.parseFloatOrNull() ?: 50f,
                firstSliceAngle = n.kid("firstSliceAng")?.get("val")?.parseFloatOrNull() ?: 0f,
                scatterStyle = n.kid("scatterStyle")?.get("val"),
                radarStyle = n.kid("radarStyle")?.get("val"),
                showMarkers = n.kid("marker")?.let { boolVal(it) } ?: (kind == ChartKind.Line),
                labels = n.kid("dLbls")?.let { labels(it) },
                hiLowLines = n.kid("hiLowLines")?.let { look(it.kid("spPr")) },
                upDownBars = upDown,
                bubbleScale = n.kid("bubbleScale")?.get("val")?.parseFloatOrNull() ?: 100f,
            )
        }

        private fun series(s: XmlNode, position: Int, kind: ChartKind): Series {
            val idx = s.kid("idx")?.get("val")?.toIntOrNull() ?: position
            val order = s.kid("order")?.get("val")?.toIntOrNull() ?: idx
            val xy = kind == ChartKind.Scatter || kind == ChartKind.Bubble
            val catNode = if (xy) s.kid("xVal") else s.kid("cat")
            val valNode = if (xy) s.kid("yVal") else s.kid("val")
            val cat = catNode?.let { data(it) }
            val v = valNode?.let { data(it) }
            val values = v?.numbers ?: DoubleArray(0)
            val points = HashMap<Int, Look>()
            val explosions = HashMap<Int, Float>()
            val pointMarkers = HashMap<Int, Marker>()
            for (p in s.kids) {
                if (p.localName != "dPt") continue
                val i = p.kid("idx")?.get("val")?.toIntOrNull() ?: continue
                points[i] = look(p.kid("spPr"))
                p.kid("explosion")?.get("val")?.parseFloatOrNull()?.let { explosions[i] = it }
                p.kid("marker")?.let { pointMarkers[i] = marker(it) }
            }
            return Series(
                index = idx,
                order = order,
                name = s.kid("tx")?.let { cellText(it) },
                categories = cat?.labels,
                categoryNumbers = cat?.numbers,
                categoryFormat = cat?.format,
                values = values,
                valueFormat = v?.format,
                bubbleSizes = s.kid("bubbleSize")?.let { data(it) }?.numbers,
                look = look(s.kid("spPr")),
                points = points,
                explosion = s.kid("explosion")?.get("val")?.parseFloatOrNull() ?: 0f,
                pointExplosion = explosions,
                marker = s.kid("marker")?.let { marker(it) },
                pointMarkers = pointMarkers,
                smooth = s.kid("smooth")?.let { boolVal(it) } ?: false,
                labels = s.kid("dLbls")?.let { labels(it) },
                invertIfNegative = s.kid("invertIfNegative")?.let { boolVal(it) } ?: false,
                labelRange = s.kid("extLst")?.kids?.firstNotNullOfOrNull { e -> e.kid("datalabelsRange")?.kid("dlblRangeCache") }?.let { strings(it) },
                errorBars = s.kids.filter { it.localName == "errBars" }.map { e ->
                    ErrorBars(
                        vertical = e.kid("errDir")?.get("val") != "x",
                        type = e.kid("errBarType")?.get("val") ?: "both",
                        valueType = e.kid("errValType")?.get("val") ?: "fixedVal",
                        value = e.kid("val")?.get("val")?.parseDoubleOrNull() ?: 1.0,
                        plus = e.kid("plus")?.let { data(it) }?.numbers,
                        minus = e.kid("minus")?.let { data(it) }?.numbers,
                        endCap = e.kid("noEndCap")?.let { !boolVal(it) } ?: true,
                        look = look(e.kid("spPr")),
                    )
                },
            )
        }

        private fun marker(m: XmlNode): Marker =
            Marker(m.kid("symbol")?.get("val"), m.kid("size")?.get("val")?.parseFloatOrNull(), look(m.kid("spPr")))

        fun labels(n: XmlNode): Labels {
            val points = HashMap<Int, Labels>()
            for (p in n.kids) {
                if (p.localName != "dLbl") continue
                val i = p.kid("idx")?.get("val")?.toIntOrNull() ?: continue
                points[i] = labelsOf(p, null)
            }
            return labelsOf(n, points)
        }

        private fun labelsOf(n: XmlNode, points: Map<Int, Labels>?): Labels {
            fun flag(name: String) = n.kid(name)?.let { boolVal(it) } ?: false
            val numFmt = n.kid("numFmt")
            return Labels(
                showValue = flag("showVal"),
                showCategory = flag("showCatName"),
                showSeries = flag("showSerName"),
                showPercent = flag("showPercent"),
                showBubble = flag("showBubbleSize"),
                separator = n.kid("separator")?.text,
                position = n.kid("dLblPos")?.get("val"),
                format = numFmt?.takeIf { it["sourceLinked"] != "1" }?.get("formatCode"),
                text = n.kid("txPr"),
                look = look(n.kid("spPr")),
                deleted = flag("delete"),
                points = points.orEmpty(),
                rich = n.kid("tx")?.kid("rich"),
                offsetX = layout(n.kid("layout"))?.takeIf { !it.xEdge }?.x ?: 0f,
                offsetY = layout(n.kid("layout"))?.takeIf { !it.yEdge }?.y ?: 0f,
            )
        }

        private class Data(val labels: List<String>?, val numbers: DoubleArray?, val format: String?)

        /** c:cat, c:val, c:xVal, c:yVal, c:bubbleSize: önbellekteki sayılar ya da yazılar. */
        private fun data(n: XmlNode): Data? {
            for (k in n.kids) {
                when (k.localName) {
                    "numRef", "numLit" -> {
                        val cache = if (k.localName == "numRef") k.kid("numCache") else k
                        cache ?: return null
                        val (nums, fmt) = numbers(cache)
                        return Data(null, nums, fmt)
                    }
                    "strRef", "strLit" -> {
                        val cache = if (k.localName == "strRef") k.kid("strCache") else k
                        cache ?: return null
                        val labels = strings(cache)
                        val nums = DoubleArray(labels.size) { labels[it].replace(',', '.').trim().parseDoubleOrNull() ?: Double.NaN }
                        return Data(labels, nums, null)
                    }
                    "multiLvlStrRef" -> {
                        val cache = k.kid("multiLvlStrCache") ?: return null
                        val lvl = cache.kids.firstOrNull { it.localName == "lvl" }
                        val count = cache.kid("ptCount")?.get("val")?.toIntOrNull() ?: 0
                        val labels = if (lvl != null) strings(lvl, count) else List(count) { "" }
                        return Data(labels, null, null)
                    }
                }
            }
            return null
        }

        private fun numbers(cache: XmlNode): Pair<DoubleArray, String?> {
            val pts = cache.kids.filter { it.localName == "pt" }
            val count = cache.kid("ptCount")?.get("val")?.toIntOrNull()
                ?: ((pts.maxOfOrNull { it["idx"]?.toIntOrNull() ?: 0 } ?: -1) + 1)
            val out = DoubleArray(count.coerceIn(0, MAX_POINTS)) { Double.NaN }
            for (p in pts) {
                val i = p["idx"]?.toIntOrNull() ?: continue
                if (i !in out.indices) continue
                out[i] = p.kid("v")?.text?.trim()?.parseDoubleOrNull() ?: Double.NaN
            }
            return out to cache.kid("formatCode")?.text?.takeIf { it.isNotBlank() }
        }

        private fun strings(cache: XmlNode, knownCount: Int? = null): List<String> {
            val pts = cache.kids.filter { it.localName == "pt" }
            val count = knownCount ?: cache.kid("ptCount")?.get("val")?.toIntOrNull()
                ?: ((pts.maxOfOrNull { it["idx"]?.toIntOrNull() ?: 0 } ?: -1) + 1)
            val out = Array(count.coerceIn(0, MAX_POINTS)) { "" }
            for (p in pts) {
                val i = p["idx"]?.toIntOrNull() ?: continue
                if (i in out.indices) out[i] = p.kid("v")?.text.orEmpty()
            }
            return out.asList()
        }

        /** c:tx: hücre başvurusunun önbelleği ya da c:v. */
        fun cellText(tx: XmlNode): String? {
            tx.kid("v")?.let { return it.text }
            val ref = tx.kid("strRef") ?: return null
            val cache = ref.kid("strCache") ?: return null
            return cache.kids.filter { it.localName == "pt" }.joinToString(" ") { it.kid("v")?.text.orEmpty() }.takeIf { it.isNotEmpty() }
        }
    }

    private val FILLS = setOf("noFill", "solidFill", "gradFill", "blipFill", "pattFill", "grpFill")

    /** Bir dizide en çok bu kadar nokta okunur. */
    private const val MAX_POINTS = 100_000
}
