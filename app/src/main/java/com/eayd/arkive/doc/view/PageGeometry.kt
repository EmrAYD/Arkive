package com.eayd.arkive.doc.view

import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/** Görüntüleyici düzeni: belge sayfaları alt alta, tek resim ortada, tablo sayfaları boşluksuz ve sola yaslı. */
enum class PageViewMode { Document, Image, Sheet }

/** Bir sayfanın bir ölçek düzeyindeki 512 piksellik parçası. */
data class TileKey(val page: Int, val level: Int, val x: Int, val y: Int)

/**
 * Sayfaların yerleşimi ve görüntüleyicinin konumu. Koordinatlar kaynağın biriminde (belgede nokta, resimde piksel);
 * ekran pikseli = (birim − kaydırma) × ölçek. Döşemeler [TILE] piksel; düzey k'nin ölçeği sığdırma ölçeği × 2^k.
 */
class PageGeometry(
    private val widths: FloatArray,
    private val heights: FloatArray,
    private val mode: PageViewMode,
    private val density: Float,
) {
    val pageCount: Int get() = widths.size

    var scale = 1f
        private set
    var offsetX = 0f
        private set
    var offsetY = 0f
        private set
    var ready = false
        private set
    var viewportW = 0
        private set
    var viewportH = 0
        private set
    var fitScale = 1f
        private set
    var minScale = 1f
        private set
    var maxScale = 4f
        private set
    private var contentW = 0f
    private var contentH = 0f
    private val tops = FloatArray(widths.size)
    private val lefts = FloatArray(widths.size)

    fun pageTop(i: Int): Float = tops[i]
    fun pageLeft(i: Int): Float = lefts[i]
    fun pageWidth(i: Int): Float = widths[i]
    fun pageHeight(i: Int): Float = heights[i]

    /** Ekran boyutu değişti; ilk çağrıda başlangıç ölçeği kurulur, sonrakilerde görünen yer korunur. */
    fun setViewport(width: Int, height: Int) {
        if (width <= 0 || height <= 0 || pageCount == 0) return
        val relative = if (ready) scale / fitScale else 0f
        val centerX = offsetX + viewportW / 2f / scale
        val centerY = offsetY + viewportH / 2f / scale
        viewportW = width
        viewportH = height
        val pad = if (mode == PageViewMode.Document) 8f * density else 0f
        var maxW = 0f
        for (w in widths) maxW = max(maxW, w)
        if (maxW <= 0f) return
        fitScale = when (mode) {
            PageViewMode.Image -> min(width / maxW, height / heights[0].coerceAtLeast(1f))
            PageViewMode.Sheet -> min(width / maxW, density).coerceAtLeast(1e-4f)
            PageViewMode.Document -> ((width - 2 * pad) / maxW).coerceAtLeast(1e-4f)
        }
        val gap = if (mode == PageViewMode.Document) pad / fitScale else 0f
        val margin = pad / fitScale
        var y = margin
        for (i in 0 until pageCount) {
            tops[i] = y
            lefts[i] = if (mode == PageViewMode.Sheet) 0f else margin + (maxW - widths[i]) / 2f
            y += heights[i] + gap
        }
        contentW = maxW + 2 * margin
        contentH = y - gap + margin
        when (mode) {
            PageViewMode.Document -> { minScale = fitScale; maxScale = fitScale * 8f }
            PageViewMode.Image -> { minScale = fitScale; maxScale = max(fitScale * 4f, 6f) }
            PageViewMode.Sheet -> { minScale = min(fitScale, 0.5f * density); maxScale = max(6f * density, fitScale) }
        }
        if (ready) {
            scale = (relative * fitScale).coerceIn(minScale, maxScale)
            offsetX = centerX - viewportW / 2f / scale
            offsetY = centerY - viewportH / 2f / scale
        } else {
            scale = if (mode == PageViewMode.Sheet) max(fitScale, density).coerceAtMost(maxScale) else fitScale
            offsetX = 0f
            offsetY = 0f
            ready = true
        }
        clamp()
    }

    private fun clamp() {
        val visW = viewportW / scale
        val visH = viewportH / scale
        offsetX = when {
            contentW > visW -> offsetX.coerceIn(0f, contentW - visW)
            mode == PageViewMode.Sheet -> 0f
            else -> -(visW - contentW) / 2f
        }
        offsetY = if (contentH <= visH) {
            if (mode == PageViewMode.Image) -(visH - contentH) / 2f else 0f
        } else offsetY.coerceIn(0f, contentH - visH)
    }

    /** Ekran pikseli kadar kaydırır; hareket olduysa true. */
    fun panBy(dx: Float, dy: Float): Boolean {
        if (!ready) return false
        val ox = offsetX
        val oy = offsetY
        offsetX -= dx / scale
        offsetY -= dy / scale
        clamp()
        return ox != offsetX || oy != offsetY
    }

    /** Ölçeği değiştirir; ekrandaki ([fx], [fy]) noktasının altındaki içerik yerinde kalır. */
    fun zoomTo(target: Float, fx: Float, fy: Float) {
        if (!ready) return
        val s = target.coerceIn(minScale, maxScale)
        val cx = offsetX + fx / scale
        val cy = offsetY + fy / scale
        scale = s
        offsetX = cx - fx / s
        offsetY = cy - fy / s
        clamp()
    }

    /** Çift dokunuşun hedef ölçeği: büyütülmüşse sığdırma, değilse 2,5 kat. */
    fun doubleTapTarget(): Float = if (scale > minScale * 1.05f) minScale else min(maxScale, minScale * 2.5f)

    /** Ekran ortasındaki sayfa. */
    fun currentPage(): Int {
        val center = offsetY + viewportH / 2f / scale
        var page = 0
        for (i in 0 until pageCount) if (tops[i] <= center) page = i
        return page
    }

    fun levelScale(level: Int): Float = fitScale * 2f.pow(level)

    /** Ölçeği karşılayan en küçük düzey; çizimler biraz keskin kalsın diye bir üst düzeye yuvarlanır. */
    fun levelFor(s: Float = scale): Int = ceil(ln(s / fitScale) / ln(2f) - 0.15f).toInt().coerceIn(-4, 6)

    /** [top]..[bottom] (birim) aralığına giren sayfalar. */
    fun pagesBetween(top: Float, bottom: Float): IntRange {
        val n = pageCount
        if (n == 0 || !ready) return IntRange.EMPTY
        var first = n
        var lo = 0
        var hi = n - 1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if (tops[mid] + heights[mid] < top) lo = mid + 1 else { first = mid; hi = mid - 1 }
        }
        if (first >= n) return IntRange.EMPTY
        var last = first
        while (last + 1 < n && tops[last + 1] <= bottom) last++
        if (tops[first] > bottom) return IntRange.EMPTY
        return first..last
    }

    val visibleTop: Float get() = offsetY
    val visibleBottom: Float get() = offsetY + viewportH / scale
    val visibleLeft: Float get() = offsetX
    val visibleRight: Float get() = offsetX + viewportW / scale

    /** Sayfanın verilen alana (birim) düşen döşeme aralığı: [x0, y0, x1, y1] (dahil), boşsa null. */
    fun tileRange(page: Int, level: Int, l: Float, t: Float, r: Float, b: Float): IntArray? {
        val ls = levelScale(level)
        val x0 = max(0f, l - lefts[page])
        val y0 = max(0f, t - tops[page])
        val x1 = min(widths[page], r - lefts[page])
        val y1 = min(heights[page], b - tops[page])
        if (x1 <= x0 || y1 <= y0) return null
        return intArrayOf(
            floor(x0 * ls / TILE).toInt(), floor(y0 * ls / TILE).toInt(),
            ceil(x1 * ls / TILE).toInt() - 1, ceil(y1 * ls / TILE).toInt() - 1,
        )
    }

    /** Döşemenin piksel boyutu (kenardakiler küçüktür). */
    fun tileSize(key: TileKey): Pair<Int, Int> {
        val ls = levelScale(key.level)
        val pw = ceil(widths[key.page] * ls).toInt()
        val ph = ceil(heights[key.page] * ls).toInt()
        return min(TILE, pw - key.x * TILE) to min(TILE, ph - key.y * TILE)
    }

    /**
     * Çizilmesi istenen döşemeler, önem sırasıyla: görünen alan (güncel düzey), yarım ekran ötesi ve
     * büyütülmüşken görünen sayfaların tam görünümü (düzey 0, yedek olarak).
     */
    fun wantedTiles(): List<TileKey> {
        if (!ready) return emptyList()
        val level = levelFor()
        val out = LinkedHashSet<TileKey>()
        val margin = 0.5f * viewportH / scale
        fun add(page: Int, lv: Int, l: Float, t: Float, r: Float, b: Float) {
            val range = tileRange(page, lv, l, t, r, b) ?: return
            if ((range[2] - range[0] + 1).toLong() * (range[3] - range[1] + 1) > MAX_TILES) return
            for (ty in range[1]..range[3]) for (tx in range[0]..range[2]) out.add(TileKey(page, lv, tx, ty))
        }
        for (i in pagesBetween(visibleTop, visibleBottom)) add(i, level, visibleLeft, visibleTop, visibleRight, visibleBottom)
        for (i in pagesBetween(visibleTop - margin, visibleBottom + margin)) {
            add(i, level, visibleLeft, visibleTop - margin, visibleRight, visibleBottom + margin)
        }
        if (level > 0) for (i in pagesBetween(visibleTop, visibleBottom)) add(i, 0, -1e9f, -1e9f, 1e9f, 1e9f)
        return out.toList()
    }

    /** Ekranda döşemenin kapladığı tam sayı dikdörtgen: [sol, üst, sağ, alt]. Komşu döşemeler aynı kenarı paylaşır. */
    fun tileOnScreen(key: TileKey, widthPx: Int, heightPx: Int): IntArray {
        val ratio = scale / levelScale(key.level)
        val px = (lefts[key.page] - offsetX) * scale
        val py = (tops[key.page] - offsetY) * scale
        return intArrayOf(
            Math.round(px + key.x * TILE * ratio), Math.round(py + key.y * TILE * ratio),
            Math.round(px + (key.x * TILE + widthPx) * ratio), Math.round(py + (key.y * TILE + heightPx) * ratio),
        )
    }

    companion object {
        const val TILE = 512
        private const val MAX_TILES = 400
    }
}
