package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.page.Op

/** Hücre aralığı: 0 tabanlı, uçlar dahil. */
class CellRange(val r1: Int, val c1: Int, val r2: Int, val c2: Int) {
    operator fun contains(cell: Long): Boolean = contains(row(cell), col(cell))

    fun contains(r: Int, c: Int): Boolean = r in r1..r2 && c in c1..c2

    val single: Boolean get() = r1 == r2 && c1 == c2

    companion object {
        /** Satır ve sütunu tek sayıya katlar (sözlük anahtarı). */
        fun key(r: Int, c: Int): Long = (r.toLong() shl 20) or c.toLong()

        fun row(key: Long): Int = (key ushr 20).toInt()

        fun col(key: Long): Int = (key and 0xFFFFF).toInt()

        /** "B3" ya da "$B$3" → (satır, sütun); geçersizse null. */
        fun cell(ref: String): Pair<Int, Int>? {
            var i = 0
            val s = ref.trim()
            if (i < s.length && s[i] == '$') i++
            var col = 0
            var letters = 0
            while (i < s.length && s[i].uppercaseChar() in 'A'..'Z') {
                col = col * 26 + (s[i].uppercaseChar() - 'A' + 1)
                i++
                letters++
            }
            if (i < s.length && s[i] == '$') i++
            if (letters == 0 || letters > 3 || i >= s.length) return null
            val row = s.substring(i).toIntOrNull() ?: return null
            if (row < 1 || row > 1_048_576 || col > 16_384) return null
            return (row - 1) to (col - 1)
        }

        /** "A1:C4", "A1" ya da "Sayfa1!A1:B2" (sayfa adı atılır) → aralık. */
        fun parse(ref: String?): CellRange? {
            val r = ref?.substringAfterLast('!')?.trim()?.takeIf { it.isNotEmpty() } ?: return null
            val parts = r.split(':')
            val a = cell(parts[0]) ?: return null
            val b = if (parts.size > 1) cell(parts[1]) ?: return null else a
            return CellRange(minOf(a.first, b.first), minOf(a.second, b.second), maxOf(a.first, b.first), maxOf(a.second, b.second))
        }

        /** 0 → "A", 27 → "AB". */
        fun columnName(column: Int): String {
            val sb = StringBuilder()
            var n = column + 1
            while (n > 0) {
                sb.append('A' + (n - 1) % 26)
                n = (n - 1) / 26
            }
            return sb.reverse().toString()
        }
    }
}

enum class HAlign { General, Left, Center, Right, Fill, Justify, CenterAcross, Distributed }

enum class VAlign { Top, Center, Bottom, Justify, Distributed }

/** Hücre yazı biçimi; [color] null ise otomatik (siyah). */
class CellFont(
    val name: String?,
    val size: Float = 11f,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val underline: Underline = Underline.None,
    val strike: Boolean = false,
    val color: Int? = null,
    val vertAlign: VertAlign = VertAlign.Baseline,
    val outline: Boolean = false,
    val shadow: Boolean = false,
) {
    fun with(
        bold: Boolean? = null, italic: Boolean? = null, underline: Underline? = null, strike: Boolean? = null, color: Int? = null,
        vertAlign: VertAlign? = null,
    ): CellFont = CellFont(
        name, size, bold ?: this.bold, italic ?: this.italic, underline ?: this.underline, strike ?: this.strike,
        color ?: this.color, vertAlign ?: this.vertAlign, outline, shadow,
    )

    companion object {
        val DEFAULT = CellFont("Calibri", 11f)
    }
}

/** Kenarlık çizgisi türleri (Excel sırasıyla). */
enum class LineKind(val weight: Int) {
    Hair(1), Dotted(2), DashDotDot(3), DashDot(4), Dashed(5), Thin(6), MediumDashDotDot(7), SlantDashDot(8), MediumDashDot(9),
    MediumDashed(10), Medium(11), Thick(12), Double(13),
}

class Edge(val kind: LineKind, val color: Int)

class CellBorders(
    val left: Edge? = null,
    val right: Edge? = null,
    val top: Edge? = null,
    val bottom: Edge? = null,
    val diagonalUp: Edge? = null,
    val diagonalDown: Edge? = null,
) {
    val isEmpty: Boolean get() = left == null && right == null && top == null && bottom == null && diagonalUp == null && diagonalDown == null
}

/** Hücre dolgusu. */
sealed class CellFill {
    class Solid(val color: Int) : CellFill()

    /** Desen: [pattern] Excel'in desen adı ("gray125", "lightGrid"...), [fg] desen, [bg] zemin rengi. */
    class Pattern(val pattern: String, val fg: Int, val bg: Int?) : CellFill()

    /** Geçiş: doğrusalda [angle] derece; yol geçişinde [path] merkez kutusu (0..1 oranları: sol, üst, sağ, alt). */
    class Gradient(val stops: List<Pair<Float, Int>>, val angle: Float, val path: FloatArray?) : CellFill()
}

/** Hücre biçimi. [format] sayı biçimi kodu (null "Genel"), [rotation] derece (saat yönü tersine; 255 dikey harf yığını). */
class CellStyle(
    val font: CellFont = CellFont.DEFAULT,
    val fill: CellFill? = null,
    val borders: CellBorders? = null,
    val format: String? = null,
    val hAlign: HAlign = HAlign.General,
    val vAlign: VAlign = VAlign.Bottom,
    val wrap: Boolean = false,
    val indent: Int = 0,
    val rotation: Int = 0,
    val shrink: Boolean = false,
    val rtl: Boolean = false,
) {
    companion object {
        val DEFAULT = CellStyle()
    }
}

/** Koşullu biçimin ya da tablo stilinin eklediği biçim; null alanlar hücrenin kendi biçiminden gelir. */
class DiffStyle(
    val bold: Boolean? = null,
    val italic: Boolean? = null,
    val underline: Underline? = null,
    val strike: Boolean? = null,
    val color: Int? = null,
    val fill: CellFill? = null,
    val borders: CellBorders? = null,
    val format: String? = null,
)

/** Biçimli yazı parçaları; [font] null ise hücrenin yazı biçimi. */
class RichText(val runs: List<Pair<String, CellFont?>>) {
    val text: String by lazy(LazyThreadSafetyMode.NONE) { runs.joinToString("") { it.first } }

    override fun toString(): String = text
}

/** Hata değeri ("#DIV/0!" gibi). */
class CellError(val code: String) {
    override fun toString(): String = code
}

/**
 * Hücre: [value] Double, String, [RichText], Boolean, [CellError] ya da null (yalnızca biçimli hücre). [style]
 * [Workbook.styles] sırası; [formula] değeri hesaplanmamış formül (yalnız gerektiğinde tutulur); [text] dosyada
 * hazır gelen görünen yazı (OpenDocument), sayı ve mantıksal değerlerde biçimlemenin yerine geçer.
 */
class Cell(val col: Int, val style: Int, val value: Any?, val formula: String? = null, val text: String? = null)

/** Satır: [height] nokta (verilmemişse null), [style] satırın varsayılan biçimi. Hücreler sütun sırasıyla. */
class Row(val index: Int, val height: Float?, val hidden: Boolean, val style: Int?, val cells: List<Cell>) {
    fun cell(col: Int): Cell? {
        var lo = 0
        var hi = cells.size - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val c = cells[mid].col
            when {
                c < col -> lo = mid + 1
                c > col -> hi = mid - 1
                else -> return cells[mid]
            }
        }
        return null
    }
}

/** Ardışık sütunlar: genişlik nokta (null ise varsayılan), gizli mi, varsayılan biçim. */
class ColumnInfo(val first: Int, val last: Int, val width: Float?, val hidden: Boolean, val style: Int?)

/** Nesne bağlantısı: hücrelere (iki köşe), tek hücreye ve boyuta, ya da sayfaya göre (nokta). */
sealed class Anchor {
    class TwoCell(val c1: Int, val dx1: Float, val r1: Int, val dy1: Float, val c2: Int, val dx2: Float, val r2: Int, val dy2: Float) : Anchor()

    class OneCell(val c1: Int, val dx1: Float, val r1: Int, val dy1: Float, val width: Float, val height: Float) : Anchor()

    class Absolute(val x: Float, val y: Float, val width: Float, val height: Float) : Anchor()
}

/**
 * Sayfadaki çizim (grafik, resim, şekil, görünür not, form denetimi); [draw] verilen boyuttaki kutuya (0,0) köşesinden
 * çizer. [callout] görünür notun hücresi (anahtar): hücre köşesinden kutuya ok çizilir.
 */
class SheetObject(val anchor: Anchor, val callout: Long? = null, val draw: (Float, Float) -> List<Op>)

/** Koşullu biçim kuralı: [ranges] üzerinde, öncelik sırasıyla değerlendirilir. */
class CondRule(
    val type: String,
    val priority: Int,
    val stop: Boolean,
    val dxf: DiffStyle?,
    val operator: String? = null,
    val formulas: List<String> = emptyList(),
    val text: String? = null,
    val rank: Int = 10,
    val percent: Boolean = false,
    val bottom: Boolean = false,
    val aboveAverage: Boolean = true,
    val equalAverage: Boolean = false,
    val stdDev: Int = 0,
    val timePeriod: String? = null,
    val scale: ColorScale? = null,
    val bar: DataBar? = null,
    val icons: IconSet? = null,
)

/** Eşik: tür ("min", "max", "num", "percent", "percentile", "formula") ve değer. */
class Threshold(val type: String, val value: String?, val gte: Boolean = true)

class ColorScale(val thresholds: List<Threshold>, val colors: List<Int>)

class DataBar(
    val min: Threshold,
    val max: Threshold,
    val color: Int,
    val showValue: Boolean = true,
    val gradient: Boolean = true,
    val border: Int? = null,
    val negative: Int? = null,
    val axis: Boolean = true,
    val minLength: Int = 10,
    val maxLength: Int = 90,
)

class IconSet(val name: String, val thresholds: List<Threshold>, val reverse: Boolean, val showValue: Boolean, val custom: List<Pair<String, Int>?> = emptyList())

class CondFormat(val ranges: List<CellRange>, val rules: List<CondRule>)

/**
 * Tablo (Liste nesnesi): [style] hazır ya da kitaptaki stil adı; bant ve vurgu seçenekleri. Başlık ve toplam satırı
 * sayıları aralığa dahildir.
 */
class SheetTable(
    val range: CellRange,
    val style: String?,
    val headerRows: Int,
    val totalsRows: Int,
    val rowStripes: Boolean,
    val columnStripes: Boolean,
    val firstColumn: Boolean,
    val lastColumn: Boolean,
)

/** Mini grafik (sparkline): [range] veri aralığı (aynı sayfa ya da başka sayfa adıyla), [cell] çizileceği hücre. */
class Sparkline(val sheet: String?, val range: CellRange, val row: Int, val col: Int, val group: SparkGroup)

class SparkGroup(
    val type: String,
    val color: Int,
    val negative: Int?,
    val markers: Int?,
    val high: Int?,
    val low: Int?,
    val first: Int?,
    val last: Int?,
    val lineWeight: Float,
    val showMarkers: Boolean,
    val showHigh: Boolean,
    val showLow: Boolean,
    val showFirst: Boolean,
    val showLast: Boolean,
    val showNegative: Boolean,
    val displayEmptyAsGap: Boolean,
)

/**
 * Bir sayfa. [rows] satır sırasıyla (yalnız dolu, biçimli ya da özel yükseklikli satırlar). Boyutlar nokta. [chart]
 * grafik sayfası ise tek grafiktir.
 */
class Sheet(
    val name: String,
    val hidden: Boolean,
    val rows: List<Row>,
    val columns: List<ColumnInfo>,
    val defaultColumnWidth: Float,
    val defaultRowHeight: Float,
    val merges: List<CellRange> = emptyList(),
    val showGrid: Boolean = true,
    val rightToLeft: Boolean = false,
    val objects: List<SheetObject> = emptyList(),
    val condFormats: List<CondFormat> = emptyList(),
    val tables: List<SheetTable> = emptyList(),
    val comments: Set<Long> = emptySet(),
    val sparklines: List<Sparkline> = emptyList(),
    val tabColor: Int? = null,
    val gridColor: Int? = null,
    val showZeros: Boolean = true,
    val defaultRowsHidden: Boolean = false,
    val chart: SheetObject? = null,
) {
    private val byIndex: Map<Int, Row> by lazy(LazyThreadSafetyMode.NONE) { rows.associateBy { it.index } }

    fun row(index: Int): Row? = byIndex[index]

    fun cell(r: Int, c: Int): Cell? = byIndex[r]?.cell(c)
}

/**
 * Okunmuş çalışma kitabı: sayfalar, biçimler ve ayarlar. [incomplete] gösterilemeyen içerik (okunamayan grafik,
 * kesilmiş büyük sayfa) olduğunu söyler.
 */
class Workbook(
    val sheets: List<Sheet>,
    val styles: List<CellStyle>,
    val date1904: Boolean,
    val format: String,
    val defaultFont: CellFont,
    val tableStyles: Map<String, Map<String, DiffStyle>> = emptyMap(),
    val incomplete: Boolean = false,
    val theme: IntArray? = null,
) {
    fun style(index: Int): CellStyle = styles.getOrNull(index) ?: styles.firstOrNull() ?: CellStyle.DEFAULT
}
