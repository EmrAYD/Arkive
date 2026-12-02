package com.eayd.arkive.doc.page

import com.eayd.arkive.doc.graphics.ArgbImage
import com.eayd.arkive.doc.graphics.VectorImages

/** Resim biçimi; içerikten anlaşılır. */
enum class ImageFormat(val vector: Boolean = false) {
    PNG, JPEG, GIF, BMP, WEBP, TIFF, HEIF, ICO,
    EMF(vector = true), WMF(vector = true), SVG(vector = true), SVM(vector = true),

    /** Önceden çözülmüş pikseller ([ImageRef.pixels]). */
    RAW,
    UNKNOWN;

    companion object {
        fun sniff(bytes: ByteArray): ImageFormat {
            if (bytes.size < 12) return if (looksLikeSvg(bytes)) SVG else UNKNOWN
            fun u(i: Int) = bytes[i].toInt() and 0xFF
            fun ascii(at: Int, s: String) = s.indices.all { at + it < bytes.size && u(at + it) == s[it].code }
            return when {
                u(0) == 0x89 && ascii(1, "PNG") -> PNG
                u(0) == 0xFF && u(1) == 0xD8 && u(2) == 0xFF -> JPEG
                ascii(0, "GIF8") -> GIF
                ascii(0, "BM") && bytes.size > 26 -> BMP
                ascii(0, "RIFF") && ascii(8, "WEBP") -> WEBP
                (ascii(0, "II") && u(2) == 42 && u(3) == 0) || (ascii(0, "MM") && u(2) == 0 && u(3) == 42) -> TIFF
                ascii(4, "ftyp") && isHeifBrand(bytes) -> HEIF
                u(0) == 0 && u(1) == 0 && u(2) == 1 && u(3) == 0 -> ICO
                u(0) == 1 && u(1) == 0 && u(2) == 0 && u(3) == 0 && ascii(40, " EMF") -> EMF
                u(0) == 0xD7 && u(1) == 0xCD && u(2) == 0xC6 && u(3) == 0x9A -> WMF
                ascii(0, "VCLMTF") -> SVM
                (u(0) == 1 || u(0) == 2) && u(1) == 0 && u(2) == 9 && u(3) == 0 -> WMF
                looksLikeSvg(bytes) -> SVG
                else -> UNKNOWN
            }
        }

        private fun isHeifBrand(bytes: ByteArray): Boolean {
            val brands = setOf("heic", "heix", "hevc", "hevx", "heim", "heis", "mif1", "msf1", "avif", "avis")
            val boxSize = ((bytes[0].toInt() and 0xFF) shl 24) or ((bytes[1].toInt() and 0xFF) shl 16) or
                ((bytes[2].toInt() and 0xFF) shl 8) or (bytes[3].toInt() and 0xFF)
            val end = minOf(boxSize, bytes.size, 64)
            var i = 8
            while (i + 4 <= end) {
                if (String(bytes, i, 4, Charsets.ISO_8859_1) in brands) return true
                i += if (i == 8) 8 else 4
            }
            return false
        }

        private fun looksLikeSvg(bytes: ByteArray): Boolean {
            val head = String(bytes, 0, minOf(bytes.size, 2048), Charsets.UTF_8).trimStart('﻿', ' ', '\n', '\r', '\t')
            if (!head.startsWith("<")) return false
            return head.contains("<svg")
        }
    }
}

/** Resmin piksel boyutu ve EXIF yönü (1 = düz, 6 = 90°, 3 = 180°, 8 = 270°). Bilinmiyorsa boyut 0. */
data class ImageInfo(val width: Int, val height: Int, val orientation: Int = 1) {
    /** Yön uygulandıktan sonraki genişlik ve yükseklik. */
    val displayWidth: Int get() = if (orientation in 5..8) height else width
    val displayHeight: Int get() = if (orientation in 5..8) width else height
}

/**
 * Belgedeki bir resim. Ham baytlar tutulur; raster resim çizici tarafından çözülür, vektör resim (EMF, WMF, SVG)
 * ilk kullanımda çizim listesine çevrilir.
 */
class ImageRef private constructor(
    val bytes: ByteArray,
    format: ImageFormat?,
    /** Çözülmüş pikseller; yalnızca [ImageFormat.RAW] için. */
    val pixels: ArgbImage?,
) {
    constructor(bytes: ByteArray, format: ImageFormat? = null) : this(bytes, format, null)

    val format: ImageFormat = if (pixels != null) ImageFormat.RAW
    else format?.takeIf { it != ImageFormat.UNKNOWN } ?: ImageFormat.sniff(bytes)

    val info: ImageInfo by lazy {
        if (pixels != null) ImageInfo(pixels.width, pixels.height) else ImageHeaders.read(bytes, this.format)
    }

    /** Vektör resmin çizim listesi; raster ya da bozuksa null. */
    val vector: VectorImage? by lazy { if (this.format.vector) VectorImages.decode(bytes, this.format) else null }

    /** Kendi boyut oranı (genişlik / yükseklik); bilinmiyorsa 1. */
    val aspect: Float
        get() {
            vector?.let { v -> if (v.width > 0f && v.height > 0f) return v.width / v.height }
            val i = info
            return if (i.displayWidth > 0 && i.displayHeight > 0) i.displayWidth.toFloat() / i.displayHeight else 1f
        }

    companion object {
        fun ofPixels(image: ArgbImage): ImageRef = ImageRef(ByteArray(0), ImageFormat.RAW, image)
    }
}

/** Vektör resim: kendi birimlerinde [width] x [height] ve çizimleri. */
class VectorImage(val width: Float, val height: Float, val content: Group)

/** Resim başlıklarından boyut okuma. */
object ImageHeaders {
    fun read(b: ByteArray, format: ImageFormat): ImageInfo = try {
        when (format) {
            ImageFormat.PNG -> ImageInfo(be32(b, 16), be32(b, 20))
            ImageFormat.GIF -> ImageInfo(le16(b, 6), le16(b, 8))
            ImageFormat.BMP -> ImageInfo(le32(b, 18), kotlin.math.abs(le32(b, 22)))
            ImageFormat.JPEG -> jpeg(b)
            ImageFormat.WEBP -> webp(b)
            ImageFormat.TIFF -> com.eayd.arkive.doc.graphics.Tiff.info(b)
            ImageFormat.ICO -> ImageInfo((b[6].toInt() and 0xFF).let { if (it == 0) 256 else it }, (b[7].toInt() and 0xFF).let { if (it == 0) 256 else it })
            else -> ImageInfo(0, 0)
        }
    } catch (e: RuntimeException) {
        ImageInfo(0, 0)
    }

    private fun jpeg(b: ByteArray): ImageInfo {
        var i = 2
        var orientation = 1
        while (i + 4 < b.size) {
            if (b[i].toInt() and 0xFF != 0xFF) { i++; continue }
            val marker = b[i + 1].toInt() and 0xFF
            if (marker == 0xFF) { i++; continue }
            if (marker == 0xD8 || marker in 0xD0..0xD7 || marker == 0x01) { i += 2; continue }
            val len = be16(b, i + 2)
            if (marker == 0xE1 && i + 10 < b.size && String(b, i + 4, 4, Charsets.ISO_8859_1) == "Exif") {
                orientation = exifOrientation(b, i + 10, minOf(b.size, i + 2 + len))
            }
            if (marker in 0xC0..0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                return ImageInfo(be16(b, i + 7), be16(b, i + 5), orientation)
            }
            if (marker == 0xDA) break
            i += 2 + len
        }
        return ImageInfo(0, 0, orientation)
    }

    /** TIFF yapısındaki EXIF bloğundan yön etiketi (0x0112). */
    private fun exifOrientation(b: ByteArray, start: Int, end: Int): Int {
        if (start + 8 > end) return 1
        val little = b[start].toInt() == 'I'.code
        fun r16(p: Int) = if (little) le16(b, p) else be16(b, p)
        fun r32(p: Int) = if (little) le32(b, p) else be32(b, p)
        val ifd = start + r32(start + 4)
        if (ifd + 2 > end) return 1
        val count = r16(ifd)
        for (k in 0 until count) {
            val e = ifd + 2 + k * 12
            if (e + 12 > end) break
            if (r16(e) == 0x0112) return r16(e + 8).takeIf { it in 1..8 } ?: 1
        }
        return 1
    }

    private fun webp(b: ByteArray): ImageInfo {
        val chunk = String(b, 12, 4, Charsets.ISO_8859_1)
        return when (chunk) {
            "VP8 " -> ImageInfo(le16(b, 26) and 0x3FFF, le16(b, 28) and 0x3FFF)
            "VP8L" -> {
                val v = le32(b, 21)
                ImageInfo((v and 0x3FFF) + 1, ((v shr 14) and 0x3FFF) + 1)
            }
            "VP8X" -> ImageInfo(le24(b, 24) + 1, le24(b, 27) + 1)
            else -> ImageInfo(0, 0)
        }
    }

    fun be16(b: ByteArray, i: Int) = ((b[i].toInt() and 0xFF) shl 8) or (b[i + 1].toInt() and 0xFF)
    fun be32(b: ByteArray, i: Int) = (be16(b, i) shl 16) or be16(b, i + 2)
    fun le16(b: ByteArray, i: Int) = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)
    fun le24(b: ByteArray, i: Int) = le16(b, i) or ((b[i + 2].toInt() and 0xFF) shl 16)
    fun le32(b: ByteArray, i: Int) = le16(b, i) or (le16(b, i + 2) shl 16)
}
