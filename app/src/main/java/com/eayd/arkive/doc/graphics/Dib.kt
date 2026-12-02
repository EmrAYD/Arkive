package com.eayd.arkive.doc.graphics

import com.eayd.arkive.doc.page.ImageRef

/**
 * Windows DIB (başlıksız BMP) çözücü: 1/4/8/16/24/32 bit, RLE4/RLE8, bit alanları; içinde JPEG ya da PNG taşıyanlar
 * olduğu gibi döner. Meta dosyaları, eski Word ve PowerPoint resimleri için.
 */
object Dib {

    /** [data] içinde [offset]'te başlayan BITMAPINFO ve [bitsOffset]'teki pikseller; null ise bilgi hemen ardından gelir. */
    fun toImage(data: ByteArray, offset: Int = 0, bitsOffset: Int? = null, mono: IntArray? = null): ImageRef? = try {
        decode(data, offset, bitsOffset, mono)
    } catch (e: RuntimeException) {
        null
    }

    private fun u8(b: ByteArray, i: Int) = b[i].toInt() and 0xFF
    private fun u16(b: ByteArray, i: Int) = u8(b, i) or (u8(b, i + 1) shl 8)
    private fun s32(b: ByteArray, i: Int) = u16(b, i) or (u16(b, i + 2) shl 16)

    private fun decode(b: ByteArray, offset: Int, bitsOffset: Int?, mono: IntArray?): ImageRef? {
        val headerSize = s32(b, offset)
        val width: Int
        val rawHeight: Int
        val bitCount: Int
        var compression = 0
        var colorsUsed = 0
        var paletteEntrySize = 4
        if (headerSize == 12) {
            width = u16(b, offset + 4)
            rawHeight = u16(b, offset + 6).toShort().toInt()
            bitCount = u16(b, offset + 10)
            paletteEntrySize = 3
        } else {
            width = s32(b, offset + 4)
            rawHeight = s32(b, offset + 8)
            bitCount = u16(b, offset + 14)
            compression = s32(b, offset + 16)
            colorsUsed = s32(b, offset + 32)
        }
        if (width <= 0 || rawHeight == 0 || width > 30000 || kotlin.math.abs(rawHeight) > 30000) return null
        val topDown = rawHeight < 0
        val height = kotlin.math.abs(rawHeight)
        var masks: IntArray? = null
        var paletteStart = offset + headerSize
        if (compression == 3 || compression == 6) {
            masks = if (headerSize >= 52) intArrayOf(s32(b, offset + 40), s32(b, offset + 44), s32(b, offset + 48), if (headerSize >= 56) s32(b, offset + 52) else 0)
            else intArrayOf(s32(b, paletteStart), s32(b, paletteStart + 4), s32(b, paletteStart + 8), 0).also { paletteStart += 12 }
        }
        val paletteCount = if (bitCount <= 8) (if (colorsUsed in 1..256) colorsUsed else 1 shl bitCount) else 0
        val palette = IntArray(paletteCount) { i ->
            val p = paletteStart + i * paletteEntrySize
            if (p + 2 < b.size) (0xFF shl 24) or (u8(b, p + 2) shl 16) or (u8(b, p + 1) shl 8) or u8(b, p) else -0x1000000
        }
        if (mono != null && bitCount == 1) { palette[0] = mono[0]; if (palette.size > 1) palette[1] = mono[1] }
        val bits = bitsOffset ?: (paletteStart + paletteCount * paletteEntrySize)
        if (compression == 4 || compression == 5) {
            val size = s32(b, offset + 20).takeIf { it > 0 } ?: (b.size - bits)
            return ImageRef(b.copyOfRange(bits, minOf(b.size, bits + size)))
        }
        val pixels = IntArray(width * height)
        when (compression) {
            1, 2 -> rle(b, bits, width, height, compression == 2, palette, pixels)
            else -> {
                val stride = ((width * bitCount + 31) / 32) * 4
                var hasAlpha = false
                for (row in 0 until height) {
                    val src = bits + row * stride
                    if (src >= b.size) break
                    val y = if (topDown) row else height - 1 - row
                    val out = y * width
                    for (x in 0 until width) {
                        pixels[out + x] = when (bitCount) {
                            1 -> palette.getOrElse((u8(b, src + x / 8) shr (7 - x % 8)) and 1) { -1 }
                            4 -> palette.getOrElse((u8(b, src + x / 2) shr (if (x % 2 == 0) 4 else 0)) and 0xF) { -1 }
                            8 -> palette.getOrElse(u8(b, src + x)) { -1 }
                            16 -> {
                                val v = u16(b, src + x * 2)
                                if (masks != null) masked(v, masks) else {
                                    val r = (v shr 10) and 0x1F; val g = (v shr 5) and 0x1F; val bl = v and 0x1F
                                    (0xFF shl 24) or ((r * 255 / 31) shl 16) or ((g * 255 / 31) shl 8) or (bl * 255 / 31)
                                }
                            }
                            24 -> {
                                val p = src + x * 3
                                if (p + 2 < b.size) (0xFF shl 24) or (u8(b, p + 2) shl 16) or (u8(b, p + 1) shl 8) or u8(b, p) else -1
                            }
                            32 -> {
                                val p = src + x * 4
                                if (p + 3 >= b.size) -1
                                else if (masks != null) masked(s32(b, p), masks)
                                else {
                                    val a = u8(b, p + 3)
                                    if (a != 0) hasAlpha = true
                                    (a shl 24) or (u8(b, p + 2) shl 16) or (u8(b, p + 1) shl 8) or u8(b, p)
                                }
                            }
                            else -> -1
                        }
                    }
                }
                if (bitCount == 32 && masks == null && !hasAlpha) for (i in pixels.indices) pixels[i] = pixels[i] or (0xFF shl 24)
            }
        }
        return ImageRef.ofPixels(ArgbImage(width, height, pixels))
    }

    private fun masked(v: Int, masks: IntArray): Int {
        fun ch(mask: Int): Int {
            if (mask == 0) return -1
            val shift = Integer.numberOfTrailingZeros(mask)
            val max = mask ushr shift
            return ((v and mask) ushr shift) * 255 / max
        }
        val a = if (masks[3] != 0) ch(masks[3]) else 255
        return (a shl 24) or (ch(masks[0]) shl 16) or (ch(masks[1]) shl 8) or ch(masks[2])
    }

    private fun rle(b: ByteArray, start: Int, width: Int, height: Int, four: Boolean, palette: IntArray, out: IntArray) {
        var x = 0
        var y = height - 1
        var i = start
        fun put(index: Int) {
            if (x in 0 until width && y in 0 until height) out[y * width + x] = palette.getOrElse(index) { -1 }
            x++
        }
        while (i + 1 < b.size && y >= 0) {
            val n = u8(b, i)
            val v = u8(b, i + 1)
            i += 2
            if (n > 0) {
                for (k in 0 until n) put(if (four) (if (k % 2 == 0) v shr 4 else v and 0xF) else v)
            } else when (v) {
                0 -> { x = 0; y-- }
                1 -> return
                2 -> { if (i + 1 < b.size) { x += u8(b, i); y -= u8(b, i + 1) }; i += 2 }
                else -> {
                    val count = v
                    val bytes = if (four) (count + 1) / 2 else count
                    for (k in 0 until count) {
                        val byte = u8(b, i + (if (four) k / 2 else k))
                        put(if (four) (if (k % 2 == 0) byte shr 4 else byte and 0xF) else byte)
                    }
                    i += bytes + (bytes and 1)
                }
            }
        }
    }
}
