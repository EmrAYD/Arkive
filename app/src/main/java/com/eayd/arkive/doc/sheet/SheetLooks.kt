package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import java.time.LocalDate
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** Hücrenin çizilecek görünümü: biçim, yazı tipi, dolgu, sayı biçimi ve kenarlıklar (tablo stili ve koşullu biçim dahil). */
internal class Look(
    val style: CellStyle,
    val font: CellFont,
    val fill: CellFill?,
    val format: String?,
    val borders: CellBorders?,
    val hideValue: Boolean = false,
    val coversBackground: Boolean = false,
)

/** Veri çubuğu: hücre genişliğinin oranları (eksi değerlerde [to] < [from]), [axis] eksen konumu. */
internal class BarLook(val from: Float, val to: Float, val color: Int, val gradient: Boolean, val border: Int?, val axis: Float?)

internal class IconLook(val set: String, val index: Int)

/** Tablo stili öğesi: fark biçimi, iç dikey/yatay kenarlıklar ve bant genişliği. */
private class TableElem(val diff: DiffStyle, val vertical: Edge?, val horizontal: Edge?, val size: Int)

/**
 * Hücre görünümlerini toplar: hücre biçimi, tablo stilleri (Excel'in hazır stilleri ya da kitaptakiler) ve koşullu
 * biçimler (renk ölçeği, veri çubuğu, simge kümesi, kurallar). Koşullu biçimler sayfa başına bir kez hesaplanır.
 */
internal class SheetLooks(private val l: SheetLayout, private val book: Workbook) {
    private val sheet = l.sheet

    private class Hit(val diffs: List<DiffStyle>, val scale: Int?, val bar: BarLook?, val icon: IconLook?, val hideValue: Boolean)

    private val hits: Map<Long, Hit> by lazy { CondEval(sheet, book, l).evaluate() }

    private val tables: List<Pair<SheetTable, Map<String, TableElem>>> by lazy {
        sheet.tables.mapNotNull { t -> tableStyle(t.style)?.let { t to it } }
    }

    fun look(r: Int, c: Int, row: Row?, cell: Cell?): Look {
        val idx = l.styleIndex(row, cell, c) ?: 0
        val base = book.style(idx)
        var font = base.font
        var fill = base.fill
        var format = base.format
        var borders = base.borders
        tableDiff(r, c)?.let { d ->
            val plain = font === book.defaultFont || font.color == null || font.color == book.defaultFont.color
            font = font.with(bold = if (d.bold == true) true else null, italic = if (d.italic == true) true else null, color = if (plain) d.color else null)
            if (fill == null) fill = d.fill
        }
        val hit = hits[CellRange.key(r, c)]
        if (hit != null) {
            for (d in hit.diffs.asReversed()) {
                font = font.with(d.bold, d.italic, d.underline, d.strike, d.color)
                d.fill?.let { fill = it }
                d.format?.let { format = it }
                d.borders?.let { b -> borders = merge(borders, b) }
            }
            hit.scale?.let { fill = CellFill.Solid(it) }
        }
        val covers = cell != null && fill == null && (row?.style?.let { book.style(it).fill } != null || l.columnStyle(c)?.let { book.style(it).fill } != null)
        return Look(base, font, fill, format, borders, hit?.hideValue == true, covers)
    }

    fun borders(r: Int, c: Int, row: Row, cell: Cell): CellBorders? {
        val base = book.style(cell.style).borders
        val hit = hits[CellRange.key(r, c)] ?: return base
        var b = base
        for (d in hit.diffs.asReversed()) d.borders?.let { b = merge(b, it) }
        return b
    }

    private fun merge(a: CellBorders?, b: CellBorders): CellBorders = if (a == null) b else CellBorders(
        b.left ?: a.left, b.right ?: a.right, b.top ?: a.top, b.bottom ?: a.bottom, b.diagonalUp ?: a.diagonalUp, b.diagonalDown ?: a.diagonalDown,
    )

    fun dataBar(r: Int, c: Int): BarLook? = hits[CellRange.key(r, c)]?.bar

    fun icon(r: Int, c: Int): IconLook? = hits[CellRange.key(r, c)]?.icon

    /**
     * Hücresi olmayan yerlerin dolguları: tablo stili ve koşullu biçim (ör. satır bantları) boş hücreleri de boyar.
     */
    fun extraFills(r: Int, row: Row?, out: MutableList<Op>, mergeOf: (Int) -> CellRange?) {
        for ((t, _) in tables) {
            if (r !in t.range.r1..t.range.r2) continue
            for (c in t.range.c1..min(t.range.c2, l.lastCol)) {
                if (row?.cell(c) != null || mergeOf(c) != null) continue
                val f = tableDiff(r, c)?.fill ?: continue
                add(r, c, f, out)
            }
        }
        for ((key, hit) in hits) {
            if (CellRange.row(key) != r) continue
            val c = CellRange.col(key)
            if (c > l.lastCol || row?.cell(c) != null || mergeOf(c) != null) continue
            val f = hit.scale?.let { CellFill.Solid(it) } ?: hit.diffs.firstNotNullOfOrNull { it.fill } ?: continue
            add(r, c, f, out)
        }
    }

    private fun add(r: Int, c: Int, f: CellFill, out: MutableList<Op>) {
        val box = Box(l.x(c), l.y(r), l.x(c + 1), l.y(r + 1))
        if (box.width <= 0f || box.height <= 0f) return
        val color = when (f) {
            is CellFill.Solid -> f.color
            is CellFill.Pattern -> f.fg
            is CellFill.Gradient -> f.stops.first().second
        }
        out.add(ShapeOp(PathData.rect(box), SolidFill(color)))
    }

    /** Tablo stilinin kenarlıkları: dış kenarlar, iç çizgiler ve başlık/toplam satırı kenarları. */
    fun tableBorders(r0: Int, r1: Int, put: (Int, Int, CellBorders) -> Unit) {
        for ((t, elems) in tables) {
            val g = t.range
            for (r in max(r0, g.r1)..min(r1, g.r2)) {
                for (c in g.c1..min(g.c2, l.lastCol)) {
                    var left: Edge? = null
                    var right: Edge? = null
                    var top: Edge? = null
                    var bottom: Edge? = null
                    for ((name, region) in regions(t, r, c)) {
                        val e = elems[name] ?: continue
                        val b = e.diff.borders
                        val rl = if (c == region.c1) b?.left else e.vertical
                        val rr = if (c == region.c2) b?.right else e.vertical
                        val rt = if (r == region.r1) b?.top else e.horizontal
                        val rb = if (r == region.r2) b?.bottom else e.horizontal
                        rl?.let { left = it }
                        rr?.let { right = it }
                        rt?.let { top = it }
                        rb?.let { bottom = it }
                    }
                    if (left != null || right != null || top != null || bottom != null) put(r, c, CellBorders(left, right, top, bottom))
                }
            }
        }
    }

    /** Hücreye uygulanan tablo öğeleri (öncelik sırasıyla) ve her öğenin kapsadığı bölge. */
    private fun regions(t: SheetTable, r: Int, c: Int): List<Pair<String, CellRange>> {
        val g = t.range
        val out = ArrayList<Pair<String, CellRange>>()
        out.add("wholeTable" to g)
        val dataTop = g.r1 + t.headerRows
        val dataBottom = g.r2 - t.totalsRows
        val elems = tables.firstOrNull { it.first === t }?.second.orEmpty()
        if (t.columnStripes && r in dataTop..dataBottom) {
            val s1 = elems["firstColumnStripe"]?.size ?: 1
            val s2 = elems["secondColumnStripe"]?.size ?: 1
            val k = (c - g.c1) % (s1 + s2)
            val start = c - k + (if (k < s1) 0 else s1)
            out.add((if (k < s1) "firstColumnStripe" else "secondColumnStripe") to CellRange(dataTop, start, dataBottom, min(g.c2, start + (if (k < s1) s1 else s2) - 1)))
        }
        if (t.rowStripes && r in dataTop..dataBottom) {
            val s1 = elems["firstRowStripe"]?.size ?: 1
            val s2 = elems["secondRowStripe"]?.size ?: 1
            val k = (r - dataTop) % (s1 + s2)
            val start = r - k + (if (k < s1) 0 else s1)
            out.add((if (k < s1) "firstRowStripe" else "secondRowStripe") to CellRange(start, g.c1, min(dataBottom, start + (if (k < s1) s1 else s2) - 1), g.c2))
        }
        if (t.lastColumn && c == g.c2) out.add("lastColumn" to CellRange(g.r1, g.c2, g.r2, g.c2))
        if (t.firstColumn && c == g.c1) out.add("firstColumn" to CellRange(g.r1, g.c1, g.r2, g.c1))
        if (t.headerRows > 0 && r < dataTop) out.add("headerRow" to CellRange(g.r1, g.c1, dataTop - 1, g.c2))
        if (t.totalsRows > 0 && r > dataBottom) out.add("totalRow" to CellRange(dataBottom + 1, g.c1, g.r2, g.c2))
        if (t.headerRows > 0 && r < dataTop && c == g.c1) out.add("firstHeaderCell" to CellRange(g.r1, g.c1, dataTop - 1, g.c1))
        if (t.headerRows > 0 && r < dataTop && c == g.c2) out.add("lastHeaderCell" to CellRange(g.r1, g.c2, dataTop - 1, g.c2))
        if (t.totalsRows > 0 && r > dataBottom && c == g.c1) out.add("firstTotalCell" to CellRange(dataBottom + 1, g.c1, g.r2, g.c1))
        if (t.totalsRows > 0 && r > dataBottom && c == g.c2) out.add("lastTotalCell" to CellRange(dataBottom + 1, g.c2, g.r2, g.c2))
        return out
    }

    /** Hücrenin tablo stilinden aldığı fark (yazı ve dolgu); tablo dışındaysa null. */
    private fun tableDiff(r: Int, c: Int): DiffStyle? {
        for ((t, elems) in tables) {
            if (!t.range.contains(r, c)) continue
            var bold: Boolean? = null
            var italic: Boolean? = null
            var color: Int? = null
            var fill: CellFill? = null
            for ((name, _) in regions(t, r, c)) {
                val d = elems[name]?.diff ?: continue
                d.bold?.let { bold = it }
                d.italic?.let { italic = it }
                d.color?.let { color = it }
                d.fill?.let { fill = it }
            }
            return DiffStyle(bold = bold, italic = italic, color = color, fill = fill)
        }
        return null
    }

    private fun tableStyle(name: String?): Map<String, TableElem>? {
        val n = name ?: return null
        book.tableStyles[n]?.let { custom -> return custom.mapValues { TableElem(it.value, null, null, 1) } }
        val spec = TableStyles.spec(n) ?: return null
        val theme = book.theme ?: return null
        return spec.mapValues { (_, tokens) -> elem(tokens, theme) }
    }

    private fun elem(spec: Pair<String, Int>, theme: IntArray): TableElem {
        var bold: Boolean? = null
        var italic: Boolean? = null
        var color: Int? = null
        var fill: CellFill? = null
        val edges = HashMap<String, Edge>()
        for (t in spec.first.split(';')) {
            if (t.isEmpty()) continue
            val k = t.substringBefore('=')
            val v = t.substringAfter('=', "")
            when (k) {
                "b" -> bold = true
                "i" -> italic = true
                "fc" -> color = TableStyles.color(v, theme)
                "fill" -> fill = TableStyles.color(v, theme)?.let { CellFill.Solid(it) }
                else -> {
                    val kind = XlsxStyles.lineKind(v.substringBefore(':')) ?: continue
                    val col = TableStyles.color(v.substringAfter(':'), theme) ?: -0x1000000
                    edges[k] = Edge(kind, col)
                }
            }
        }
        val borders = CellBorders(edges["bl"], edges["br"], edges["bt"], edges["bb"]).takeIf { !it.isEmpty }
        return TableElem(DiffStyle(bold, italic, null, null, color, fill, borders), edges["bv"], edges["bh"], spec.second)
    }

    /** Mini grafik değerleri (sayı olmayanlar null). */
    fun sparkValues(s: Sparkline): List<Double?> {
        val src = if (s.sheet == null) sheet else book.sheets.firstOrNull { it.name.equals(s.sheet, ignoreCase = true) } ?: return emptyList()
        val r = s.range
        val out = ArrayList<Double?>()
        val vertical = r.c1 == r.c2 && r.r2 > r.r1
        val n = if (vertical) r.r2 - r.r1 + 1 else r.c2 - r.c1 + 1
        for (k in 0 until min(n, 1000)) {
            val v = if (vertical) src.cell(r.r1 + k, r.c1)?.value else src.cell(r.r1, r.c1 + k)?.value
            out.add(v as? Double)
        }
        return out
    }

    /** Koşullu biçimlerin hesaplanması. */
    private class CondEval(val sheet: Sheet, val book: Workbook, val l: SheetLayout) {
        private val out = HashMap<Long, MutableHit>()

        private class MutableHit {
            val diffs = ArrayList<DiffStyle>()
            var scale: Int? = null
            var bar: BarLook? = null
            var icon: IconLook? = null
            var stopped = false
            var hide = false
        }

        fun evaluate(): Map<Long, Hit> {
            val rules = sheet.condFormats.flatMap { cf -> cf.rules.map { it to cf } }.sortedBy { it.first.priority }
            for ((rule, cf) in rules) {
                try {
                    apply(rule, cf)
                } catch (e: RuntimeException) {
                    continue
                }
            }
            return out.mapValues { (_, h) -> Hit(h.diffs, h.scale, h.bar, h.icon, h.hide) }
        }

        /** Aralıktaki hücreler: dolu hücreler, ifade kurallarında boş hücreler de (sınırlı sayıda). */
        private fun cells(cf: CondFormat, includeEmpty: Boolean): List<Long> {
            val keys = ArrayList<Long>()
            for (g in cf.ranges) {
                val r2 = min(g.r2, l.lastRow)
                val c2 = min(g.c2, l.lastCol)
                if (g.r1 > r2 || g.c1 > c2) continue
                if (includeEmpty && (r2 - g.r1 + 1).toLong() * (c2 - g.c1 + 1) <= 200_000) {
                    for (r in g.r1..r2) for (c in g.c1..c2) keys.add(CellRange.key(r, c))
                    continue
                }
                for (row in sheet.rows) {
                    if (row.index < g.r1) continue
                    if (row.index > r2) break
                    for (cell in row.cells) if (cell.col in g.c1..c2 && (cell.value != null || cell.formula != null)) keys.add(CellRange.key(row.index, cell.col))
                }
            }
            return keys
        }

        private fun ctx(r: Int, c: Int, cf: CondFormat): Formula.Context {
            val first = cf.ranges.first()
            return Formula.Context(book, sheet, r, c, r - first.r1, c - first.c1)
        }

        private fun value(r: Int, c: Int): Any? {
            val cell = sheet.cell(r, c) ?: return null
            return Formula.value(sheet, cell, r, Formula.Context(book, sheet, r, c, 0, 0))
        }

        private fun number(r: Int, c: Int): Double? = value(r, c) as? Double

        private fun hit(key: Long): MutableHit = out.getOrPut(key) { MutableHit() }

        private fun apply(rule: CondRule, cf: CondFormat) {
            when (rule.type) {
                "colorScale" -> scale(rule, cf)
                "dataBar" -> bar(rule, cf)
                "iconSet" -> icons(rule, cf)
                else -> {
                    val empty = rule.type == "expression" || rule.type == "containsBlanks" || rule.type == "notContainsBlanks"
                    val keys = cells(cf, empty)
                    val test = predicate(rule, cf, keys) ?: return
                    for (key in keys) {
                        val r = CellRange.row(key)
                        val c = CellRange.col(key)
                        val h = out[key]
                        if (h?.stopped == true) continue
                        if (!test(r, c)) continue
                        val m = hit(key)
                        rule.dxf?.let { m.diffs.add(it) }
                        if (rule.stop) m.stopped = true
                    }
                }
            }
        }

        private fun numbers(keys: List<Long>): List<Double> = keys.mapNotNull { number(CellRange.row(it), CellRange.col(it)) }

        private fun predicate(rule: CondRule, cf: CondFormat, keys: List<Long>): ((Int, Int) -> Boolean)? {
            fun formula(i: Int): Formula? = rule.formulas.getOrNull(i)?.let { Formula.parse(it) }
            return when (rule.type) {
                "expression" -> {
                    val f = formula(0) ?: return null
                    val test: (Int, Int) -> Boolean = { r, c -> Formula.truthy(f.eval(ctx(r, c, cf))) }
                    test
                }
                "cellIs" -> {
                    val f1 = formula(0) ?: return null
                    val f2 = formula(1)
                    val test: (Int, Int) -> Boolean = { r, c ->
                        val v = value(r, c)
                        val a = f1.eval(ctx(r, c, cf))
                        val b = f2?.eval(ctx(r, c, cf))
                        if (v is CellError || a is CellError) false else {
                            val x = Formula.compare(v, a)
                            when (rule.operator) {
                                "lessThan" -> x < 0
                                "lessThanOrEqual" -> x <= 0
                                "greaterThan" -> x > 0
                                "greaterThanOrEqual" -> x >= 0
                                "notEqual" -> x != 0
                                "between" -> b != null && x >= 0 && Formula.compare(v, b) <= 0 || b != null && Formula.compare(v, b) >= 0 && x <= 0
                                "notBetween" -> b != null && !(x >= 0 && Formula.compare(v, b) <= 0 || Formula.compare(v, b) >= 0 && x <= 0)
                                else -> x == 0
                            }
                        }
                    }
                    test
                }
                "containsText", "notContainsText", "beginsWith", "endsWith" -> {
                    val needle = rule.text ?: return null
                    val test: (Int, Int) -> Boolean = { r, c ->
                        val t = value(r, c)?.let { Formula.text(it) }.orEmpty()
                        when (rule.type) {
                            "containsText" -> t.contains(needle, ignoreCase = true)
                            "notContainsText" -> !t.contains(needle, ignoreCase = true)
                            "beginsWith" -> t.startsWith(needle, ignoreCase = true)
                            else -> t.endsWith(needle, ignoreCase = true)
                        }
                    }
                    test
                }
                "containsBlanks" -> { r, c -> value(r, c).let { it == null || (it is String && it.isBlank()) } }
                "notContainsBlanks" -> { r, c -> value(r, c).let { !(it == null || (it is String && it.isBlank())) } }
                "containsErrors" -> { r, c -> value(r, c) is CellError }
                "notContainsErrors" -> { r, c -> value(r, c) !is CellError }
                "duplicateValues", "uniqueValues" -> {
                    val counts = HashMap<String, Int>()
                    for (k in keys) value(CellRange.row(k), CellRange.col(k))?.let { v -> Formula.text(v).lowercase().let { counts[it] = (counts[it] ?: 0) + 1 } }
                    val dup = rule.type == "duplicateValues"
                    val test: (Int, Int) -> Boolean = { r, c -> value(r, c)?.let { v -> (counts[Formula.text(v).lowercase()] ?: 0).let { if (dup) it > 1 else it == 1 } } ?: false }
                    test
                }
                "top10" -> {
                    val all = numbers(keys).sorted()
                    if (all.isEmpty()) return null
                    val n = if (rule.percent) max(1, (all.size * rule.rank / 100.0).toInt()) else rule.rank
                    val limit = if (rule.bottom) all[min(n, all.size) - 1] else all[max(0, all.size - n)]
                    val test: (Int, Int) -> Boolean = { r, c -> number(r, c)?.let { if (rule.bottom) it <= limit else it >= limit } ?: false }
                    test
                }
                "aboveAverage" -> {
                    val all = numbers(keys)
                    if (all.isEmpty()) return null
                    val avg = all.average()
                    val sd = sqrt(all.sumOf { (it - avg) * (it - avg) } / max(1, all.size - 1))
                    val test: (Int, Int) -> Boolean = { r, c ->
                        number(r, c)?.let { v ->
                            val limit = if (rule.stdDev > 0) avg + (if (rule.aboveAverage) 1 else -1) * rule.stdDev * sd else avg
                            if (rule.aboveAverage) (if (rule.equalAverage) v >= limit else v > limit) else (if (rule.equalAverage) v <= limit else v < limit)
                        } ?: false
                    }
                    test
                }
                "timePeriod" -> {
                    val today = LocalDate.now()
                    val test: (Int, Int) -> Boolean = { r, c -> number(r, c)?.let { inPeriod(it, rule.timePeriod, today) } ?: false }
                    test
                }
                else -> null
            }
        }

        private fun inPeriod(v: Double, period: String?, today: LocalDate): Boolean {
            val d = LocalDate.ofEpochDay(floor(v).toLong() - 25569)
            val weekStart = today.minusDays(today.dayOfWeek.value % 7L)
            return when (period) {
                "today" -> d == today
                "yesterday" -> d == today.minusDays(1)
                "tomorrow" -> d == today.plusDays(1)
                "last7Days" -> !d.isAfter(today) && d.isAfter(today.minusDays(7))
                "thisMonth" -> d.year == today.year && d.month == today.month
                "lastMonth" -> today.minusMonths(1).let { d.year == it.year && d.month == it.month }
                "nextMonth" -> today.plusMonths(1).let { d.year == it.year && d.month == it.month }
                "thisWeek" -> !d.isBefore(weekStart) && d.isBefore(weekStart.plusDays(7))
                "lastWeek" -> !d.isBefore(weekStart.minusDays(7)) && d.isBefore(weekStart)
                "nextWeek" -> !d.isBefore(weekStart.plusDays(7)) && d.isBefore(weekStart.plusDays(14))
                else -> false
            }
        }

        /** Eşik değeri: en küçük/büyük, sayı, yüzde, yüzdebirlik ya da formül. */
        private fun threshold(t: Threshold, sorted: List<Double>, cf: CondFormat): Double? {
            if (sorted.isEmpty()) return null
            val lo = sorted.first()
            val hi = sorted.last()
            fun num(): Double? = t.value?.let { v -> v.parseDoubleOrNull() ?: Formula.parse(v)?.let { Formula.num(it.eval(ctx(cf.ranges.first().r1, cf.ranges.first().c1, cf))) } }
            return when (t.type) {
                "min", "autoMin" -> lo
                "max", "autoMax" -> hi
                "percent" -> num()?.let { lo + (hi - lo) * it / 100 }
                "percentile" -> num()?.let { p ->
                    val pos = (sorted.size - 1) * p / 100
                    val i = floor(pos).toInt().coerceIn(0, sorted.size - 1)
                    val j = min(i + 1, sorted.size - 1)
                    sorted[i] + (sorted[j] - sorted[i]) * (pos - i)
                }
                else -> num()
            }
        }

        private fun scale(rule: CondRule, cf: CondFormat) {
            val s = rule.scale ?: return
            if (s.colors.size < 2 || s.thresholds.size < s.colors.size) return
            val keys = cells(cf, false)
            val sorted = numbers(keys).sorted()
            val points = s.thresholds.take(s.colors.size).map { threshold(it, sorted, cf) ?: return }
            for (key in keys) {
                val v = number(CellRange.row(key), CellRange.col(key)) ?: continue
                val h = hit(key)
                if (h.stopped || h.scale != null) continue
                h.scale = when {
                    v <= points.first() -> s.colors.first()
                    v >= points.last() -> s.colors.last()
                    else -> {
                        var k = 0
                        while (k < points.size - 2 && v > points[k + 1]) k++
                        val span = points[k + 1] - points[k]
                        SheetColors.mix(s.colors[k], s.colors[k + 1], if (span == 0.0) 0f else ((v - points[k]) / span).toFloat())
                    }
                }
            }
        }

        private fun bar(rule: CondRule, cf: CondFormat) {
            val b = rule.bar ?: return
            val keys = cells(cf, false)
            val sorted = numbers(keys).sorted()
            var lo = threshold(b.min, sorted, cf) ?: return
            var hi = threshold(b.max, sorted, cf) ?: return
            if (b.min.type == "autoMin") lo = min(lo, 0.0)
            if (b.max.type == "autoMax") hi = max(hi, 0.0)
            if (hi < lo) hi = lo
            val hasNegative = lo < 0 && b.negative != null
            val minLen = b.minLength / 100f
            val maxLen = b.maxLength / 100f
            for (key in keys) {
                val v = number(CellRange.row(key), CellRange.col(key)) ?: continue
                val h = hit(key)
                if (h.stopped || h.bar != null) continue
                if (!b.showValue) h.hide = true
                h.bar = if (hasNegative) {
                    val axis = (-lo / (hi - lo)).toFloat().coerceIn(0f, 1f)
                    if (v < 0) BarLook(axis, axis - axis * (v / lo).toFloat().coerceIn(0f, 1f), b.negative!!, b.gradient, null, if (b.axis) axis else null)
                    else BarLook(axis, axis + (1 - axis) * (if (hi > 0) (v / hi).toFloat().coerceIn(0f, 1f) else 0f), b.color, b.gradient, b.border, if (b.axis) axis else null)
                } else {
                    val t = if (hi == lo) 1f else ((v - lo) / (hi - lo)).toFloat().coerceIn(0f, 1f)
                    BarLook(0f, minLen + (maxLen - minLen) * t, b.color, b.gradient, b.border, null)
                }
            }
        }

        private fun icons(rule: CondRule, cf: CondFormat) {
            val s = rule.icons ?: return
            val keys = cells(cf, false)
            val sorted = numbers(keys).sorted()
            val count = SheetIcons.count(s.name)
            val limits = s.thresholds.take(count).map { t -> threshold(if (t.type == "percent" || t.type == "percentile" || t.type == "num" || t.type == "formula") t else Threshold("percent", "0"), sorted, cf) to t.gte }
            for (key in keys) {
                val v = number(CellRange.row(key), CellRange.col(key)) ?: continue
                val h = hit(key)
                if (h.stopped || h.icon != null) continue
                var idx = 0
                for (k in limits.indices.reversed()) {
                    val (lim, gte) = limits[k]
                    if (lim == null) continue
                    if (if (gte) v >= lim else v > lim) { idx = k; break }
                }
                val custom = s.custom.getOrNull(idx)
                if (!s.showValue) h.hide = true
                h.icon = if (custom != null) IconLook(custom.first, custom.second)
                else IconLook(s.name, if (s.reverse) count - 1 - idx else idx)
            }
        }
    }
}
