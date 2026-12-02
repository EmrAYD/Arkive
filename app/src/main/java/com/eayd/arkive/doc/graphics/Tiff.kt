package com.eayd.arkive.doc.graphics

import com.eayd.arkive.doc.page.ImageInfo
import java.util.zip.Inflater
import kotlin.math.ceil
import kotlin.math.sqrt

/** Çözülmüş resim: satır satır ARGB pikseller. */
class ArgbImage(val width: Int, val height: Int, val pixels: IntArray)

/** TIFF sayfasının boyutu, yönü ve çözünürlüğü (dpi). */
class TiffPage(val width: Int, val height: Int, val orientation: Int, val dpiX: Float, val dpiY: Float)

/** TIFF bozuk ya da bu sıkıştırma desteklenmiyor. */
class TiffException(message: String) : Exception(message)

/**
 * TIFF çözücü. Sıkıştırmasız, PackBits, LZW, Deflate, CCITT (RLE, G3, G4) ve JPEG (platform çözücüyle);
 * 1-16 bit gri, RGB(A), paletli ve CMYK; şerit ve döşeme düzeni; çok sayfalı dosyalar.
 */
object Tiff {

    fun info(bytes: ByteArray): ImageInfo {
        val page = pages(bytes).firstOrNull() ?: return ImageInfo(0, 0)
        return ImageInfo(page.width, page.height, page.orientation)
    }

    fun pages(bytes: ByteArray): List<TiffPage> = try {
        val r = Reader(bytes)
        r.ifds().map { d ->
            TiffPage(
                d.int(256), d.int(257), d.int(274, 1).takeIf { it in 1..8 } ?: 1,
                d.dpi(282), d.dpi(283),
            )
        }
    } catch (e: RuntimeException) {
        emptyList()
    }

    /**
     * [page] numaralı sayfayı çözer. Piksel sayısı [maxPixels]'i aşarsa alan ortalamasıyla küçültülür.
     * [jpeg] JPEG sıkıştırmalı parçaları çözen platform işlevidir.
     */
    fun decode(
        bytes: ByteArray,
        page: Int = 0,
        maxPixels: Int = 16_000_000,
        jpeg: ((ByteArray) -> ArgbImage?)? = null,
    ): ArgbImage {
        val r = Reader(bytes)
        val ifd = r.ifds().getOrNull(page) ?: throw TiffException("sayfa yok")
        return try {
            Decoder(r, ifd, maxPixels, jpeg).run()
        } catch (e: IndexOutOfBoundsException) {
            throw TiffException("bozuk TIFF")
        }
    }

    internal class Ifd(private val r: Reader, private val entries: Map<Int, IntArray>, val offsets: Map<Int, Int>) {
        fun int(tag: Int, default: Int = 0): Int = entries[tag]?.firstOrNull() ?: default
        fun ints(tag: Int): IntArray? = entries[tag]
        fun has(tag: Int) = entries.containsKey(tag)
        fun dpi(tag: Int): Float {
            val off = offsets[tag] ?: return 0f
            val num = r.u32(off).toFloat()
            val den = r.u32(off + 4).toFloat()
            val unit = int(296, 2)
            val v = if (den != 0f) num / den else 0f
            return if (unit == 3) v * 2.54f else v
        }
        fun bytesAt(tag: Int): ByteArray? {
            val off = offsets[tag] ?: return null
            val n = ints(tag)?.size ?: return null
            return r.b.copyOfRange(off, (off + n).coerceAtMost(r.b.size))
        }
    }

    internal class Reader(val b: ByteArray) {
        val little = b[0].toInt() == 'I'.code

        fun u8(i: Int) = b[i].toInt() and 0xFF
        fun u16(i: Int) = if (little) u8(i) or (u8(i + 1) shl 8) else (u8(i) shl 8) or u8(i + 1)
        fun u32(i: Int) = if (little) u16(i) or (u16(i + 2) shl 16) else (u16(i) shl 16) or u16(i + 2)

        fun ifds(): List<Ifd> {
            if (b.size < 8) throw TiffException("kısa")
            val out = ArrayList<Ifd>()
            var off = u32(4)
            val seen = HashSet<Int>()
            while (off > 0 && off + 2 <= b.size && seen.add(off) && out.size < 10_000) {
                val count = u16(off)
                val entries = HashMap<Int, IntArray>()
                val offsets = HashMap<Int, Int>()
                for (k in 0 until count) {
                    val e = off + 2 + k * 12
                    if (e + 12 > b.size) break
                    val tag = u16(e)
                    val type = u16(e + 2)
                    val n = u32(e + 4)
                    val size = when (type) { 1, 2, 6, 7 -> 1; 3, 8 -> 2; 4, 9, 11, 13 -> 4; 5, 10, 12 -> 8; else -> 0 }
                    if (size == 0 || n < 0) continue
                    val total = size.toLong() * n
                    val at = if (total <= 4) e + 8 else u32(e + 8)
                    offsets[tag] = at
                    if (type == 5 || type == 10 || type == 12) continue
                    if (at < 0 || at + total > b.size) continue
                    entries[tag] = IntArray(minOf(n, 1_000_000)) { i ->
                        when (size) {
                            1 -> u8(at + i)
                            2 -> u16(at + i * 2)
                            else -> u32(at + i * 4)
                        }
                    }
                }
                out.add(Ifd(this, entries, offsets))
                val next = off + 2 + count * 12
                off = if (next + 4 <= b.size) u32(next) else 0
            }
            return out
        }
    }

    private class Decoder(val r: Reader, val d: Ifd, maxPixels: Int, val jpeg: ((ByteArray) -> ArgbImage?)?) {
        val width = d.int(256)
        val height = d.int(257)
        val bits = d.ints(258)?.firstOrNull() ?: 1
        val compression = d.int(259, 1)
        val photometric = d.int(262, if (compression in 2..4) 0 else 1)
        val fillOrder = d.int(266, 1)
        val spp = d.int(277, 1)
        val planar = d.int(284, 1)
        val predictor = d.int(317, 1)
        val sampleFormat = d.int(339, 1)
        val extra = d.ints(338)
        val tiled = d.has(322)
        val tileW = if (tiled) d.int(322) else width
        val tileH = if (tiled) d.int(323) else d.int(278, height).coerceIn(1, height.coerceAtLeast(1))
        val offsets = (if (tiled) d.ints(324) else d.ints(273)) ?: throw TiffException("veri yok")
        val counts = (if (tiled) d.ints(325) else d.ints(279))
        val step: Int
        val outW: Int
        val outH: Int
        val out: IntArray
        private val acc: IntArray
        private var accRows = 0
        private var outRow = 0
        private val palette: IntArray?

        init {
            if (width <= 0 || height <= 0) throw TiffException("boyut yok")
            if (bits !in setOf(1, 2, 4, 8, 16) && !(bits == 32 && sampleFormat == 3)) throw TiffException("bit derinliği")
            val pixels = width.toLong() * height
            step = if (pixels > maxPixels) ceil(sqrt(pixels.toDouble() / maxPixels)).toInt() else 1
            outW = (width + step - 1) / step
            outH = (height + step - 1) / step
            out = IntArray(outW * outH)
            acc = IntArray(outW * 5)
            palette = if (photometric == 3) d.ints(320)?.let { map ->
                val n = map.size / 3
                IntArray(n) { i -> (0xFF shl 24) or ((map[i] shr 8) shl 16) or ((map[n + i] shr 8) shl 8) or (map[2 * n + i] shr 8) }
            } else null
        }

        val samplesPerPlane = if (planar == 2) 1 else spp
        val rowBytes = (tileW * samplesPerPlane * bits + 7) / 8

        fun run(): ArgbImage {
            if (compression == 7 || compression == 6) return runJpeg()
            val across = (width + tileW - 1) / tileW
            val down = (height + tileH - 1) / tileH
            val planes = if (planar == 2) spp else 1
            val row = IntArray(width)
            for (ty in 0 until down) {
                val rows = minOf(tileH, height - ty * tileH)
                val tilesData = Array(planes) { p ->
                    Array(across) { tx ->
                        val index = p * across * down + ty * across + tx
                        decompress(index, tileH, rowBytes)
                    }
                }
                for (y in 0 until rows) {
                    val samples = Array(planes) { p -> rowSamples(tilesData[p], y, across) }
                    toArgb(samples, row)
                    emit(row)
                }
            }
            flush()
            return ArgbImage(outW, outH, out)
        }

        /** Döşemelerin [y] satırındaki örnekler, tüm genişlik boyunca 0..255 ya da 16 bitte 0..65535. */
        private fun rowSamples(tiles: Array<ByteArray>, y: Int, across: Int): IntArray {
            val n = samplesPerPlane
            val outSamples = IntArray(width * n)
            for (tx in 0 until across) {
                val data = tiles[tx]
                val base = y * rowBytes
                val x0 = tx * tileW
                val count = minOf(tileW, width - x0)
                for (x in 0 until count) for (s in 0 until n) {
                    val idx = x * n + s
                    outSamples[(x0 + x) * n + s] = sample(data, base, idx)
                }
            }
            return outSamples
        }

        private fun sample(data: ByteArray, base: Int, idx: Int): Int {
            return when (bits) {
                8 -> data.getOrElse(base + idx) { 0 }.toInt() and 0xFF
                16 -> {
                    val p = base + idx * 2
                    if (p + 1 >= data.size) 0
                    else if (r.little) (data[p].toInt() and 0xFF) or ((data[p + 1].toInt() and 0xFF) shl 8)
                    else ((data[p].toInt() and 0xFF) shl 8) or (data[p + 1].toInt() and 0xFF)
                }
                32 -> {
                    val p = base + idx * 4
                    if (p + 3 >= data.size) 0 else {
                        val v = if (r.little) (data[p].toInt() and 0xFF) or ((data[p + 1].toInt() and 0xFF) shl 8) or
                            ((data[p + 2].toInt() and 0xFF) shl 16) or ((data[p + 3].toInt() and 0xFF) shl 24)
                        else ((data[p].toInt() and 0xFF) shl 24) or ((data[p + 1].toInt() and 0xFF) shl 16) or
                            ((data[p + 2].toInt() and 0xFF) shl 8) or (data[p + 3].toInt() and 0xFF)
                        (java.lang.Float.intBitsToFloat(v).coerceIn(0f, 1f) * 255f).toInt()
                    }
                }
                else -> {
                    val bitPos = idx * bits
                    val byte = data.getOrElse(base + bitPos / 8) { 0 }.toInt() and 0xFF
                    val shift = 8 - bits - (bitPos % 8)
                    (byte shr shift) and ((1 shl bits) - 1)
                }
            }
        }

        private fun maxValue() = when (bits) { 16 -> 65535; 32 -> 255; else -> (1 shl bits) - 1 }

        private fun toArgb(planes: Array<IntArray>, row: IntArray) {
            val maxV = maxValue()
            fun s(x: Int, c: Int): Int = if (planar == 2) planes[c][x] else planes[0][x * spp + c]
            fun scale(v: Int) = if (maxV == 255) v else v * 255 / maxV
            val alphaIndex = if (extra != null && extra.isNotEmpty()) when (photometric) {
                2 -> 3; 5 -> 4; else -> 1
            } else -1
            val premultiplied = extra?.firstOrNull() == 1
            for (x in 0 until width) {
                var argb = when (photometric) {
                    0 -> { val g = 255 - scale(s(x, 0)); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
                    1, 4 -> { val g = scale(s(x, 0)); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
                    3 -> palette?.getOrNull(s(x, 0)) ?: -0x1000000
                    5 -> {
                        val c = scale(s(x, 0)); val m = scale(s(x, 1)); val y = scale(s(x, 2))
                        val k = if (spp >= 4) scale(s(x, 3)) else 0
                        val rr = (255 - c) * (255 - k) / 255
                        val gg = (255 - m) * (255 - k) / 255
                        val bb = (255 - y) * (255 - k) / 255
                        (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                    }
                    6 -> {
                        val yy = scale(s(x, 0)).toFloat()
                        val cb = scale(s(x, 1)) - 128f
                        val cr = scale(s(x, 2)) - 128f
                        val rr = (yy + 1.402f * cr).toInt().coerceIn(0, 255)
                        val gg = (yy - 0.344136f * cb - 0.714136f * cr).toInt().coerceIn(0, 255)
                        val bb = (yy + 1.772f * cb).toInt().coerceIn(0, 255)
                        (0xFF shl 24) or (rr shl 16) or (gg shl 8) or bb
                    }
                    else -> {
                        if (spp >= 3) (0xFF shl 24) or (scale(s(x, 0)) shl 16) or (scale(s(x, 1)) shl 8) or scale(s(x, 2))
                        else { val g = scale(s(x, 0)); (0xFF shl 24) or (g shl 16) or (g shl 8) or g }
                    }
                }
                if (alphaIndex in 1 until spp) {
                    val a = scale(s(x, alphaIndex))
                    if (a < 255) {
                        var rr = (argb shr 16) and 0xFF
                        var gg = (argb shr 8) and 0xFF
                        var bb = argb and 0xFF
                        if (premultiplied && a > 0) {
                            rr = minOf(255, rr * 255 / a); gg = minOf(255, gg * 255 / a); bb = minOf(255, bb * 255 / a)
                        }
                        argb = (a shl 24) or (rr shl 16) or (gg shl 8) or bb
                    }
                }
                row[x] = argb
            }
        }

        /** Satırı alan ortalamasıyla küçültülmüş çıktıya ekler. */
        private fun emit(row: IntArray) {
            if (step == 1) {
                if (outRow < outH) System.arraycopy(row, 0, out, outRow * outW, width)
                outRow++
                return
            }
            for (x in 0 until width) {
                val o = (x / step) * 5
                val c = row[x]
                acc[o] += c ushr 24
                acc[o + 1] += (c shr 16) and 0xFF
                acc[o + 2] += (c shr 8) and 0xFF
                acc[o + 3] += c and 0xFF
                acc[o + 4]++
            }
            accRows++
            if (accRows == step) flush()
        }

        private fun flush() {
            if (step == 1 || accRows == 0) return
            if (outRow < outH) {
                for (x in 0 until outW) {
                    val o = x * 5
                    val n = acc[o + 4].coerceAtLeast(1)
                    out[outRow * outW + x] = ((acc[o] / n) shl 24) or ((acc[o + 1] / n) shl 16) or ((acc[o + 2] / n) shl 8) or (acc[o + 3] / n)
                }
            }
            acc.fill(0)
            accRows = 0
            outRow++
        }

        private fun raw(index: Int): ByteArray {
            val off = offsets.getOrNull(index) ?: return ByteArray(0)
            val len = counts?.getOrNull(index) ?: (r.b.size - off)
            if (off < 0 || off >= r.b.size) return ByteArray(0)
            var data = r.b.copyOfRange(off, minOf(r.b.size, off + len.coerceAtLeast(0)))
            if (fillOrder == 2) data = ByteArray(data.size) { i -> REVERSED[data[i].toInt() and 0xFF] }
            return data
        }

        private fun decompress(index: Int, rows: Int, rowBytes: Int): ByteArray {
            val expected = rows * rowBytes
            val data = raw(index)
            val outBytes = when (compression) {
                1 -> data
                5 -> lzw(data, expected)
                8, 32946 -> inflate(data, expected)
                32773 -> packBits(data, expected)
                2, 3, 4 -> Fax(data, tileW, rows, compression, d.int(292), rowBytes).decode()
                else -> throw TiffException("sıkıştırma $compression")
            }
            val padded = if (outBytes.size >= expected) outBytes else outBytes.copyOf(expected)
            if (predictor == 2) undoPredictor(padded, rows, rowBytes)
            return padded
        }

        private fun undoPredictor(data: ByteArray, rows: Int, rowBytes: Int) {
            val n = samplesPerPlane
            for (y in 0 until rows) {
                val base = y * rowBytes
                if (bits == 8) {
                    for (i in n until tileW * n) {
                        val p = base + i
                        if (p < data.size) data[p] = (data[p] + data[p - n]).toByte()
                    }
                } else if (bits == 16) {
                    for (i in n until tileW * n) {
                        val p = base + i * 2
                        val q = base + (i - n) * 2
                        if (p + 1 >= data.size) break
                        val cur = if (r.little) (data[p].toInt() and 0xFF) or ((data[p + 1].toInt() and 0xFF) shl 8)
                        else ((data[p].toInt() and 0xFF) shl 8) or (data[p + 1].toInt() and 0xFF)
                        val prev = if (r.little) (data[q].toInt() and 0xFF) or ((data[q + 1].toInt() and 0xFF) shl 8)
                        else ((data[q].toInt() and 0xFF) shl 8) or (data[q + 1].toInt() and 0xFF)
                        val v = (cur + prev) and 0xFFFF
                        if (r.little) { data[p] = v.toByte(); data[p + 1] = (v shr 8).toByte() }
                        else { data[p] = (v shr 8).toByte(); data[p + 1] = v.toByte() }
                    }
                }
            }
        }

        private fun runJpeg(): ArgbImage {
            val decoder = jpeg ?: throw TiffException("JPEG")
            if (compression == 6) throw TiffException("eski JPEG")
            val tables = d.bytesAt(347)
            val across = (width + tileW - 1) / tileW
            val down = (height + tileH - 1) / tileH
            val full = IntArray(width)
            val pieces = arrayOfNulls<ArgbImage>(across)
            for (ty in 0 until down) {
                for (tx in 0 until across) {
                    var data = raw(ty * across + tx)
                    if (tables != null && tables.size > 4 && data.size > 2) {
                        data = tables.copyOf(tables.size - 2) + data.copyOfRange(2, data.size)
                    }
                    pieces[tx] = decoder(data)
                }
                val rows = minOf(tileH, height - ty * tileH)
                for (y in 0 until rows) {
                    for (tx in 0 until across) {
                        val p = pieces[tx]
                        val x0 = tx * tileW
                        val count = minOf(tileW, width - x0)
                        for (x in 0 until count) {
                            full[x0 + x] = if (p != null && x < p.width && y < p.height) p.pixels[y * p.width + x] else -1
                        }
                    }
                    emit(full)
                }
            }
            flush()
            return ArgbImage(outW, outH, out)
        }
    }

    private val REVERSED = ByteArray(256) { i ->
        var v = i
        var rev = 0
        repeat(8) { rev = (rev shl 1) or (v and 1); v = v shr 1 }
        rev.toByte()
    }

    private fun packBits(src: ByteArray, expected: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(expected)
        var i = 0
        while (i < src.size && out.size() < expected) {
            val n = src[i++].toInt()
            when {
                n >= 0 -> {
                    val count = minOf(n + 1, src.size - i)
                    out.write(src, i, count)
                    i += count
                }
                n != -128 -> {
                    if (i >= src.size) break
                    val v = src[i++].toInt()
                    repeat(1 - n) { out.write(v) }
                }
            }
        }
        return out.toByteArray()
    }

    private fun inflate(src: ByteArray, expected: Int): ByteArray {
        val inflater = Inflater()
        try {
            inflater.setInput(src)
            val out = ByteArray(expected.coerceAtLeast(1))
            var n = 0
            while (n < out.size && !inflater.finished()) {
                val got = inflater.inflate(out, n, out.size - n)
                if (got == 0 && (inflater.needsInput() || inflater.needsDictionary())) break
                n += got
            }
            return out
        } catch (e: java.util.zip.DataFormatException) {
            throw TiffException("deflate")
        } finally {
            inflater.end()
        }
    }

    private fun lzw(src: ByteArray, expected: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(expected)
        val prefix = IntArray(4096)
        val suffix = ByteArray(4096)
        for (i in 0 until 256) { suffix[i] = i.toByte(); prefix[i] = -1 }
        var next = 258
        var width = 9
        var bitPos = 0L
        val totalBits = src.size * 8L
        var old = -1
        val stack = ByteArray(4096)
        fun read(): Int {
            if (bitPos + width > totalBits) return 257
            var v = 0
            for (k in 0 until width) {
                val p = bitPos + k
                val bit = (src[(p ushr 3).toInt()].toInt() shr (7 - (p and 7).toInt())) and 1
                v = (v shl 1) or bit
            }
            bitPos += width
            return v
        }
        fun write(code: Int): Int {
            var c = code
            var n = 0
            while (c >= 0 && n < 4096) { stack[n++] = suffix[c]; c = prefix[c] }
            for (k in n - 1 downTo 0) out.write(stack[k].toInt())
            return stack[n - 1].toInt()
        }
        while (out.size() < expected) {
            val code = read()
            if (code == 257) break
            if (code == 256) {
                next = 258; width = 9; old = -1
                continue
            }
            if (old == -1) {
                if (code > 255) break
                write(code)
                old = code
                continue
            }
            if (code > next) break
            if (code < next) {
                val first = write(code)
                if (next < 4096) { prefix[next] = old; suffix[next] = first.toByte(); next++ }
            } else {
                var c = old
                while (prefix[c] >= 0) c = prefix[c]
                val f = suffix[c].toInt()
                if (next < 4096) { prefix[next] = old; suffix[next] = f.toByte(); next++ }
                write(next - 1)
            }
            old = code
            width = when {
                next + 1 >= 2048 -> 12
                next + 1 >= 1024 -> 11
                next + 1 >= 512 -> 10
                else -> 9
            }
        }
        return out.toByteArray()
    }
}
