package com.eayd.arkive.doc.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.LruCache
import com.eayd.arkive.doc.graphics.Tiff
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageFormat
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.LazyPages
import com.eayd.arkive.doc.page.Page
import java.io.File
import java.io.IOException
import kotlin.math.ceil
import kotlin.math.max

/**
 * Görüntüleyiciye sayfa veren kaynak. Birim kaynağa özgüdür: belgelerde nokta, resimlerde piksel.
 * [render] birden çok iş parçacığından çağrılabilir.
 */
interface PageSource {
    val pageCount: Int
    fun pageWidth(index: Int): Float
    fun pageHeight(index: Int): Float

    /** Sayfanın ([left], [top]) biriminden başlayan bölgesini [bitmap]'e birim başına [scale] piksel ölçekle çizer. */
    fun render(index: Int, bitmap: Bitmap, left: Float, top: Float, scale: Float)

    /** Boş sayfa rengi; saydamsa sayfa kağıt gibi çizilmez (resimler). */
    val pageColor: Int get() = Color.WHITE

    fun close() {}
}

/** Çizim listesinden sayfalar; sayfalar ilk gerektiğinde [provider] ile üretilir ve birkaçı bellekte tutulur. */
class DisplayListSource(
    private val sizes: List<Pair<Float, Float>>,
    override val pageColor: Int = Color.WHITE,
    private val provider: (Int) -> Page,
) : PageSource {
    private val pages = LruCache<Int, Page>(6)
    private val locks = Array(sizes.size) { Any() }

    override val pageCount: Int get() = sizes.size
    override fun pageWidth(index: Int): Float = sizes[index].first
    override fun pageHeight(index: Int): Float = sizes[index].second

    fun page(index: Int): Page {
        pages.get(index)?.let { return it }
        synchronized(locks[index]) {
            pages.get(index)?.let { return it }
            val p = provider(index)
            pages.put(index, p)
            return p
        }
    }

    override fun render(index: Int, bitmap: Bitmap, left: Float, top: Float, scale: Float) {
        val page = page(index)
        val canvas = Canvas(bitmap)
        if (Color.alpha(page.background) > 0) canvas.drawColor(page.background)
        canvas.scale(scale, scale)
        canvas.translate(-left, -top)
        val visible = Box(left, top, left + bitmap.width / scale, top + bitmap.height / scale)
        CanvasRenderer(scale).draw(canvas, page.content, visible)
    }

    companion object {
        fun of(pages: List<Page>, pageColor: Int = Color.WHITE): DisplayListSource {
            val sizes = if (pages is LazyPages) pages.indices.map { pages.pageSize(it) } else pages.map { it.width to it.height }
            return DisplayListSource(sizes, pageColor) { pages[it] }
        }
    }
}

/** PDF; Android'in PdfRenderer'ı aynı anda tek sayfa açabildiği için çizimler sıralıdır. */
class PdfSource private constructor(
    private val descriptor: ParcelFileDescriptor,
    private val renderer: PdfRenderer,
    private val sizes: List<Pair<Float, Float>>,
) : PageSource {
    private val lock = Any()
    private var closed = false

    override val pageCount: Int get() = sizes.size
    override fun pageWidth(index: Int): Float = sizes[index].first
    override fun pageHeight(index: Int): Float = sizes[index].second

    override fun render(index: Int, bitmap: Bitmap, left: Float, top: Float, scale: Float) {
        synchronized(lock) {
            if (closed) return
            bitmap.eraseColor(Color.WHITE)
            val page = renderer.openPage(index)
            try {
                val m = Matrix()
                m.setScale(scale, scale)
                m.postTranslate(-left * scale, -top * scale)
                page.render(bitmap, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            } finally {
                page.close()
            }
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { renderer.close() }
            runCatching { descriptor.close() }
        }
    }

    companion object {
        /** Şifreli PDF'te [SecurityException], bozuksa [IOException] atar. */
        fun open(file: File): PdfSource {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            try {
                val renderer = PdfRenderer(descriptor)
                val sizes = List(renderer.pageCount) { i ->
                    val page = renderer.openPage(i)
                    try { page.width.toFloat() to page.height.toFloat() } finally { page.close() }
                }
                return PdfSource(descriptor, renderer, sizes)
            } catch (e: Throwable) {
                runCatching { descriptor.close() }
                throw e
            }
        }
    }
}

/**
 * Büyük JPEG, PNG ve WebP fotoğraflar: yalnızca görünen bölge, yakınlaştırmaya uygun küçültmeyle çözülür.
 * Birim, yönü uygulanmış resmin pikselidir.
 */
class RegionImageSource private constructor(
    private val decoder: BitmapRegionDecoder,
    private val rawWidth: Int,
    private val rawHeight: Int,
    private val orientation: Int,
) : PageSource {
    private val lock = Any()
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val toDisplay = Matrix().also { orient(it, orientation, rawWidth.toFloat(), rawHeight.toFloat()) }
    private val toRaw = Matrix().also { toDisplay.invert(it) }

    override val pageCount: Int get() = 1
    override fun pageWidth(index: Int): Float = (if (orientation in 5..8) rawHeight else rawWidth).toFloat()
    override fun pageHeight(index: Int): Float = (if (orientation in 5..8) rawWidth else rawHeight).toFloat()
    override val pageColor: Int get() = Color.TRANSPARENT

    override fun render(index: Int, bitmap: Bitmap, left: Float, top: Float, scale: Float) {
        val region = RectF(left, top, left + bitmap.width / scale, top + bitmap.height / scale)
        toRaw.mapRect(region)
        val raw = Rect(
            max(0, region.left.toInt() - 1), max(0, region.top.toInt() - 1),
            minOf(rawWidth, ceil(region.right).toInt() + 1), minOf(rawHeight, ceil(region.bottom).toInt() + 1),
        )
        if (raw.width() <= 0 || raw.height() <= 0) return
        var sample = 1
        while (scale * sample * 2 <= 1f && sample < 32) sample *= 2
        val options = BitmapFactory.Options()
        options.inSampleSize = sample
        options.inPreferredConfig = Bitmap.Config.ARGB_8888
        val part = synchronized(lock) { if (decoder.isRecycled) null else decoder.decodeRegion(raw, options) } ?: return
        val m = Matrix()
        m.setScale(raw.width().toFloat() / part.width, raw.height().toFloat() / part.height)
        m.postTranslate(raw.left.toFloat(), raw.top.toFloat())
        m.postConcat(toDisplay)
        m.postTranslate(-left, -top)
        m.postScale(scale, scale)
        Canvas(bitmap).drawBitmap(part, m, paint)
        part.recycle()
    }

    override fun close() {
        synchronized(lock) { decoder.recycle() }
    }

    companion object {
        /** Bölge çözücü açılamazsa null. */
        fun open(file: File, orientation: Int): RegionImageSource? = try {
            @Suppress("DEPRECATION")
            val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) BitmapRegionDecoder.newInstance(file.path)
            else BitmapRegionDecoder.newInstance(file.path, false)
            if (decoder == null || decoder.width <= 0 || decoder.height <= 0) null
            else RegionImageSource(decoder, decoder.width, decoder.height, orientation)
        } catch (e: IOException) {
            null
        }
    }
}

/**
 * Bütün olarak çözülen resim sayfaları (GIF, BMP, HEIC, TIFF sayfaları). [loader] sayfayı en fazla 16 milyon
 * piksele küçülterek çözer; birim yine özgün pikseldir.
 */
class DecodedImageSource(
    private val sizes: List<Pair<Int, Int>>,
    private val orientations: List<Int>,
    private val loader: (Int) -> Bitmap?,
) : PageSource {
    private val cache = LruCache<Int, Bitmap>(2)
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val lock = Any()

    override val pageCount: Int get() = sizes.size
    override fun pageWidth(index: Int): Float = (if (orientations[index] in 5..8) sizes[index].second else sizes[index].first).toFloat()
    override fun pageHeight(index: Int): Float = (if (orientations[index] in 5..8) sizes[index].first else sizes[index].second).toFloat()
    override val pageColor: Int get() = Color.TRANSPARENT

    private fun bitmap(index: Int): Bitmap? {
        cache.get(index)?.let { return it }
        synchronized(lock) {
            cache.get(index)?.let { return it }
            val b = loader(index) ?: return null
            cache.put(index, b)
            return b
        }
    }

    override fun render(index: Int, bitmap: Bitmap, left: Float, top: Float, scale: Float) {
        val b = bitmap(index) ?: return
        val (w, h) = sizes[index]
        val m = Matrix()
        m.setScale(w.toFloat() / b.width, h.toFloat() / b.height)
        val o = Matrix()
        orient(o, orientations[index], w.toFloat(), h.toFloat())
        m.postConcat(o)
        m.postTranslate(-left, -top)
        m.postScale(scale, scale)
        Canvas(bitmap).drawBitmap(b, m, paint)
    }

    override fun close() {
        cache.evictAll()
    }
}

/** EXIF yönünü uygulayan dönüşüm: ham resim koordinatlarından düz görüntüye. */
internal fun orient(m: Matrix, orientation: Int, w: Float, h: Float) {
    when (orientation) {
        2 -> { m.postScale(-1f, 1f); m.postTranslate(w, 0f) }
        3 -> { m.postRotate(180f); m.postTranslate(w, h) }
        4 -> { m.postScale(1f, -1f); m.postTranslate(0f, h) }
        5 -> { m.postRotate(90f); m.postScale(-1f, 1f) }
        6 -> { m.postRotate(90f); m.postTranslate(h, 0f) }
        7 -> { m.postRotate(-90f); m.postScale(-1f, 1f); m.postTranslate(h, w) }
        8 -> { m.postRotate(-90f); m.postTranslate(0f, w) }
    }
}

/** Resim dosyasını görüntüleyici kaynağına çevirir. */
object ImageSources {
    private const val MAX_PIXELS = 16_000_000

    /** Açılamazsa null. */
    fun open(file: File): PageSource? {
        val head = ByteArray(4096)
        val n = file.inputStream().use { input ->
            var read = 0
            while (read < head.size) {
                val k = input.read(head, read, head.size - read)
                if (k < 0) break
                read += k
            }
            read
        }
        val format = ImageFormat.sniff(head.copyOf(n))
        return when (format) {
            ImageFormat.SVG, ImageFormat.EMF, ImageFormat.WMF, ImageFormat.SVM -> {
                val ref = ImageRef(file.readBytes(), format)
                val v = ref.vector ?: return null
                if (v.width <= 0f || v.height <= 0f) return null
                val page = Page(v.width, v.height, Group(listOf(ImageOp(ref, Box(0f, 0f, v.width, v.height)))))
                DisplayListSource.of(listOf(page))
            }
            ImageFormat.TIFF -> {
                val bytes = file.readBytes()
                val pages = Tiff.pages(bytes).filter { it.width > 0 && it.height > 0 }
                if (pages.isEmpty()) return null
                DecodedImageSource(pages.map { it.width to it.height }, pages.map { it.orientation }) { i ->
                    runCatching { DocBitmaps.toBitmap(Tiff.decode(bytes, i, MAX_PIXELS, DocBitmaps::decodePixels)) }.getOrNull()
                }
            }
            ImageFormat.JPEG, ImageFormat.PNG, ImageFormat.WEBP ->
                RegionImageSource.open(file, exifOrientation(file)) ?: decoded(file, format)
            ImageFormat.HEIF -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) decoded(file, format) else null
            else -> decoded(file, format)
        }
    }

    private fun exifOrientation(file: File): Int = try {
        androidx.exifinterface.media.ExifInterface(file.path).getAttributeInt(
            androidx.exifinterface.media.ExifInterface.TAG_ORIENTATION, 1,
        ).takeIf { it in 1..8 } ?: 1
    } catch (e: Exception) {
        1
    }

    private fun decoded(file: File, format: ImageFormat): PageSource? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        val w = bounds.outWidth
        val h = bounds.outHeight
        if (format == ImageFormat.HEIF || w <= 0 || h <= 0) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return null
            val used = intArrayOf(1)
            val bmp = try {
                DocBitmaps.decodeWithImageDecoder(file.readBytes(), 1, MAX_PIXELS.toLong(), used)
            } catch (e: OutOfMemoryError) {
                null
            } ?: return null
            return DecodedImageSource(listOf(bmp.width * used[0] to bmp.height * used[0]), listOf(1)) { bmp }
        }
        val orientation = if (format == ImageFormat.JPEG || format == ImageFormat.PNG || format == ImageFormat.WEBP) exifOrientation(file) else 1
        return DecodedImageSource(listOf(w to h), listOf(orientation)) {
            var sample = 1
            while (w.toLong() * h / (sample.toLong() * sample) > MAX_PIXELS) sample *= 2
            val options = BitmapFactory.Options()
            options.inSampleSize = sample
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            try {
                BitmapFactory.decodeFile(file.path, options)
            } catch (e: OutOfMemoryError) {
                null
            }
        }
    }
}
