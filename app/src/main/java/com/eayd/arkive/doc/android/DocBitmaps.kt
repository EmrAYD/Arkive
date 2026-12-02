package com.eayd.arkive.doc.android

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.os.Build
import android.util.LruCache
import androidx.annotation.RequiresApi
import com.eayd.arkive.doc.graphics.ArgbImage
import com.eayd.arkive.doc.graphics.Tiff
import com.eayd.arkive.doc.graphics.TiffException
import com.eayd.arkive.doc.page.ImageFormat
import com.eayd.arkive.doc.page.ImageRef
import java.nio.ByteBuffer

/**
 * Belge içindeki raster resimlerin çözülmüş halleri. Resim ekranda gereken boyuta yakın (2'nin katı küçültmeyle)
 * çözülür ve bellek sınırlı bir önbellekte tutulur.
 */
object DocBitmaps {
    private class Key(val ref: ImageRef, val sample: Int) {
        override fun equals(other: Any?): Boolean = other is Key && other.ref === ref && other.sample == sample
        override fun hashCode(): Int = System.identityHashCode(ref) * 31 + sample
    }

    private val maxBytes: Int = (Runtime.getRuntime().maxMemory() / 8).toInt().coerceIn(16 shl 20, 64 shl 20)

    private val cache = object : LruCache<Key, Bitmap>(maxBytes) {
        override fun sizeOf(key: Key, value: Bitmap): Int = value.byteCount
    }

    /** Çözülemeyen resimler tekrar denenmez. */
    private val failed = java.util.Collections.newSetFromMap(java.util.WeakHashMap<ImageRef, Boolean>())

    /**
     * [ref]'i yaklaşık [targetW] x [targetH] piksel gösterim için çözer. Yön (EXIF) uygulanmaz; çizici uygular.
     * Çözülemezse null.
     */
    fun get(ref: ImageRef, targetW: Int, targetH: Int): Bitmap? {
        if (ref.format.vector) return null
        synchronized(failed) { if (ref in failed) return null }
        val info = ref.info
        val sample = sampleFor(info.width, info.height, targetW, targetH)
        var s = sample
        while (s >= 1) {
            cache.get(Key(ref, s))?.let { return it }
            s /= 2
        }
        val bitmap = try {
            decode(ref, sample, targetW, targetH)
        } catch (e: OutOfMemoryError) {
            cache.evictAll()
            null
        } catch (e: RuntimeException) {
            null
        } catch (e: TiffException) {
            null
        }
        if (bitmap == null) {
            synchronized(failed) { failed.add(ref) }
            return null
        }
        cache.put(Key(ref, sample), bitmap)
        return bitmap
    }

    /** Çözülmüş resimleri bırakır (ön izleme kapanınca). */
    fun clear() {
        cache.evictAll()
    }

    /** Hedefin en az iki katıysa 2'nin katlarıyla küçültme oranı. */
    fun sampleFor(width: Int, height: Int, targetW: Int, targetH: Int): Int {
        if (width <= 0 || height <= 0 || targetW <= 0 || targetH <= 0) return 1
        var sample = 1
        while (width / (sample * 2) >= targetW && height / (sample * 2) >= targetH && sample < 64) sample *= 2
        return sample
    }

    private fun decode(ref: ImageRef, sample: Int, targetW: Int, targetH: Int): Bitmap? = when (ref.format) {
        ImageFormat.RAW -> ref.pixels?.let { toBitmap(it) }
        ImageFormat.TIFF -> {
            val limit = (targetW.toLong() * targetH * 4).coerceIn(1_000_000L, 16_000_000L).toInt()
            toBitmap(Tiff.decode(ref.bytes, maxPixels = limit, jpeg = ::decodePixels))
        }
        ImageFormat.HEIF -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) decodeWithImageDecoder(ref.bytes, sample) else null
        else -> {
            val options = BitmapFactory.Options()
            options.inSampleSize = sample
            options.inPreferredConfig = Bitmap.Config.ARGB_8888
            BitmapFactory.decodeByteArray(ref.bytes, 0, ref.bytes.size, options)
                ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) decodeWithImageDecoder(ref.bytes, sample) else null
        }
    }

    fun toBitmap(image: ArgbImage): Bitmap =
        Bitmap.createBitmap(image.pixels, image.width, image.height, Bitmap.Config.ARGB_8888)

    /** TIFF içindeki JPEG parçalarını platform çözücüsüyle açar. */
    fun decodePixels(bytes: ByteArray): ArgbImage? {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        val px = IntArray(bmp.width * bmp.height)
        bmp.getPixels(px, 0, bmp.width, 0, 0, bmp.width, bmp.height)
        return ArgbImage(bmp.width, bmp.height, px)
    }

    /**
     * HEIC/HEIF ve AVIF; yazılım bitmap'i döner (yazılım tuvaline çizilebilsin diye). Yönü kendisi uygular. Küçültme
     * oranı en az [sample]; resim [maxPixels]'ten büyükse 2'nin katlarıyla artırılır. [used] verilirse kullanılan oran
     * ilk elemanına yazılır.
     */
    @RequiresApi(Build.VERSION_CODES.P)
    fun decodeWithImageDecoder(bytes: ByteArray, sample: Int, maxPixels: Long = Long.MAX_VALUE, used: IntArray? = null): Bitmap? = try {
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes))) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val w = info.size.width.toLong()
            val h = info.size.height.toLong()
            var s = sample.coerceAtLeast(1)
            while (w * h / (s.toLong() * s) > maxPixels && s < 64) s *= 2
            used?.set(0, s)
            if (s > 1) decoder.setTargetSampleSize(s)
        }
    } catch (e: java.io.IOException) {
        null
    }
}
