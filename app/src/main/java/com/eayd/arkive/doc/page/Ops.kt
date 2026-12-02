package com.eayd.arkive.doc.page

import com.eayd.arkive.doc.font.FontFace

/** Sayfa: nokta cinsinden boyut ve çizim listesi. */
class Page(
    val width: Float,
    val height: Float,
    val content: Group,
    val background: Int = Argb.WHITE,
)

/** Sayfaları gerektikçe üreten liste: boyutlar sayfa üretilmeden bilinir (görüntüleyici yalnız görüneni çizer). */
interface LazyPages {
    fun pageSize(index: Int): Pair<Float, Float>
}

/** Çizim komutu. [bounds] üst grubun koordinatlarında; ekran dışında kalanlar çizilmez. */
sealed class Op {
    abstract val bounds: Box
}

/** Alt komutlar; isteğe bağlı dönüşüm, kırpma ve saydamlıkla. */
class Group(
    val children: List<Op>,
    val transform: Affine? = null,
    /** Alt komutların koordinatlarında kırpma yolu. */
    val clip: PathData? = null,
    val alpha: Float = 1f,
) : Op() {
    override val bounds: Box by lazy {
        var box: Box? = null
        for (child in children) {
            val b = child.bounds
            if (b.isEmpty && child !is TextOp) continue
            box = box?.union(b) ?: b
        }
        var inner = box ?: Box.EMPTY
        if (clip != null) inner = inner.intersect(clip.bounds)
        transform?.mapBox(inner) ?: inner
    }

    companion object {
        val EMPTY = Group(emptyList())
    }
}

/** Dolgulu ve/veya çizgili şekil. */
class ShapeOp(val path: PathData, val fill: Fill?, val stroke: Stroke? = null) : Op() {
    override val bounds: Box by lazy {
        val b = path.bounds
        if (stroke == null) b else b.outset(stroke.width * (if (stroke.join == LineJoin.Miter) 2f else 0.75f) + 0.5f)
    }
}

/**
 * Taban çizgisi ([x], [y]) olan yazı. [width] yerleşim motorunun ölçtüğü genişliktir; çizici gerçek genişlik
 * farklıysa yazıyı yatayda bu genişliğe sığdırır. [spacing] harf aralarına eklenen nokta. [wordSpacing] iki yana
 * yaslı satırlarda her boşluk dizisinden sonra eklenen aralıktır ve [width]'e dahildir; çizici [words] ile böler.
 */
class TextOp(
    val x: Float,
    val y: Float,
    val text: String,
    val face: FontFace,
    val size: Float,
    val color: Int,
    val width: Float,
    val spacing: Float = 0f,
    val wordSpacing: Float = 0f,
) : Op() {
    override val bounds: Box
        get() = Box(x - size * 0.2f, y - size * 1.2f, x + width + size * 0.4f, y + size * 0.5f)

    /** Kelime aralıklı yazıyı kelime kelime komutlara böler; konumlar font ölçüleriyle bulunur. */
    fun words(): List<TextOp> {
        val n = text.length
        var gaps = 0
        var k = 0
        while (k < n) {
            if (text[k] == ' ') {
                while (k < n && text[k] == ' ') k++
                if (k < n) gaps++
            } else k++
        }
        val natural = face.measure(text) * size + spacing * n
        val ratio = if (natural > 0f) ((width - wordSpacing * gaps) / natural).coerceIn(0.3f, 3f) else 1f
        val out = ArrayList<TextOp>(gaps + 1)
        var offset = 0f
        var i = 0
        while (i < n) {
            var end = i
            while (end < n && text[end] != ' ') end++
            var next = end
            while (next < n && text[next] == ' ') next++
            if (end > i) {
                val ww = (face.measure(text, i, end) * size + spacing * (end - i)) * ratio
                out.add(TextOp(x + offset, y, text.substring(i, end), face, size, color, ww, spacing))
            }
            offset += (face.measure(text, i, next) * size + spacing * (next - i)) * ratio
            if (next > end && next < n) offset += wordSpacing
            i = next
        }
        return out
    }
}

/** Resim; [crop] kaynaktan kesilecek oranlar (0..1, sol-üst-sağ-alt). */
class ImageOp(
    val image: ImageRef,
    val rect: Box,
    val crop: Box? = null,
    val alpha: Float = 1f,
    /** Gri tonlamalı çizilir. */
    val grayscale: Boolean = false,
    /** Parlaklık ve karşıtlık (-1..1); her kanal (v - 0.5) * k + 0.5 + parlaklık, k karşıtlıktan. */
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    /** Bu renkteki (RGB) pikseller saydam çizilir: "saydam renk ayarla". */
    val chromaKey: Int? = null,
) : Op() {
    override val bounds: Box get() = rect

    /** Karşıtlık çarpanı: artı değerler keskinleştirir, eksiler griye yaklaştırır. */
    val contrastScale: Float get() = if (contrast >= 0f) 1f / (1f - contrast.coerceAtMost(0.95f)) else 1f + contrast.coerceAtLeast(-1f)

    val adjusted: Boolean get() = brightness != 0f || contrast != 0f
}

/**
 * a:lum (parlaklık/karşıtlık). Office'in "soluk" (washout) ayarı (70000 / -70000) LibreOffice gibi filigran
 * görünümüyle (parlaklık %50, karşıtlık -%70) karşılanır.
 */
object ImageLum {

    /** a:clrChange: hedef renk saydamsa kaynak renk saydamlaştırılacak renktir. */
    fun chromaKey(from: Int?, to: Int?): Int? = if (from != null && to != null && Argb.alpha(to) < 128) from else null

    fun of(bright: Int?, contrast: Int?): Pair<Float, Float> {
        val b = (bright ?: 0) / 100_000f
        val c = (contrast ?: 0) / 100_000f
        if (bright == 70_000 && contrast == -70_000) return 0.5f to -0.7f
        return b.coerceIn(-1f, 1f) to c.coerceIn(-1f, 1f)
    }
}

/** Dolgu. */
sealed class Fill

class SolidFill(val color: Int) : Fill()

/** Doğrusal geçiş; uçlar şeklin koordinatlarında. */
class LinearGradient(
    val x0: Float, val y0: Float, val x1: Float, val y1: Float,
    val colors: IntArray, val stops: FloatArray,
) : Fill()

/** Dairesel geçiş; ([cx], [cy]) merkez, [rx]/[ry] yarıçaplar. */
class RadialGradient(
    val cx: Float, val cy: Float, val rx: Float, val ry: Float,
    val colors: IntArray, val stops: FloatArray,
) : Fill()

/** Resim dolgusu: resim [rect] içine yerleşir; [tile] ise o boyutta döşenir. */
class ImageFill(val image: ImageRef, val rect: Box, val tile: Boolean = false, val alpha: Float = 1f) : Fill()

/** 8x8 desen; [bits] her satır bir bayt, en anlamlı bit soldaki pikseldir. Bir desen pikseli [cell] noktadır. */
class PatternFill(val foreground: Int, val background: Int, val bits: Long, val cell: Float = 1f) : Fill()

enum class LineCap { Butt, Round, Square }

enum class LineJoin { Miter, Round, Bevel }

/** Çizgi. [dash] mutlak uzunluklardır (nokta), null ise düz. */
class Stroke(
    val width: Float,
    val color: Int,
    val dash: FloatArray? = null,
    val cap: LineCap = LineCap.Butt,
    val join: LineJoin = LineJoin.Miter,
    val miterLimit: Float = 4f,
)

/** ARGB renk yardımcıları. */
object Argb {
    const val WHITE: Int = -1
    const val BLACK: Int = -0x1000000
    const val TRANSPARENT: Int = 0

    fun of(a: Int, r: Int, g: Int, b: Int): Int =
        (a.coerceIn(0, 255) shl 24) or (r.coerceIn(0, 255) shl 16) or (g.coerceIn(0, 255) shl 8) or b.coerceIn(0, 255)

    fun rgb(r: Int, g: Int, b: Int): Int = of(255, r, g, b)

    fun alpha(c: Int): Int = c ushr 24
    fun red(c: Int): Int = (c shr 16) and 0xFF
    fun green(c: Int): Int = (c shr 8) and 0xFF
    fun blue(c: Int): Int = c and 0xFF

    fun withAlpha(c: Int, alpha: Float): Int = of((alpha(c) * alpha.coerceIn(0f, 1f) + 0.5f).toInt(), red(c), green(c), blue(c))

    /** "RRGGBB" ya da "AARRGGBB"; çözülemezse null. */
    fun parseHex(hex: String?): Int? {
        val h = hex?.trim()?.removePrefix("#") ?: return null
        val v = h.toLongOrNull(16) ?: return null
        return when (h.length) {
            6 -> (0xFF000000L or v).toInt()
            8 -> v.toInt()
            3 -> {
                val r = ((v shr 8) and 0xF).toInt() * 17
                val g = ((v shr 4) and 0xF).toInt() * 17
                val b = (v and 0xF).toInt() * 17
                rgb(r, g, b)
            }
            else -> null
        }
    }

    /** İki rengin [t] oranında karışımı (0 = [a], 1 = [b]). */
    fun mix(a: Int, b: Int, t: Float): Int {
        val u = t.coerceIn(0f, 1f)
        fun ch(x: Int, y: Int) = (x + (y - x) * u + 0.5f).toInt()
        return of(ch(alpha(a), alpha(b)), ch(red(a), red(b)), ch(green(a), green(b)), ch(blue(a), blue(b)))
    }

    fun gray(c: Int): Int {
        val l = (0.299f * red(c) + 0.587f * green(c) + 0.114f * blue(c) + 0.5f).toInt()
        return of(alpha(c), l, l, l)
    }
}
