package com.eayd.arkive.doc.graphics

/**
 * CCITT faks sıkıştırması: 2 = Modified Huffman (satırlar bayta hizalı), 3 = T.4 (G3, 1D ya da 2D),
 * 4 = T.6 (G4). Çıktı satır başına [rowBytes] bayt, en anlamlı bit soldaki piksel, 1 = siyah.
 */
internal class Fax(
    private val data: ByteArray,
    private val width: Int,
    private val rows: Int,
    private val compression: Int,
    private val t4Options: Int,
    private val rowBytes: Int,
) {
    private var bitPos = 0L
    private val totalBits = data.size * 8L

    private fun bit(): Int {
        if (bitPos >= totalBits) return -1
        val v = (data[(bitPos ushr 3).toInt()].toInt() shr (7 - (bitPos and 7).toInt())) and 1
        bitPos++
        return v
    }

    private fun alignByte() {
        bitPos = (bitPos + 7) and 7L.inv()
    }

    private fun peek(n: Int): Int {
        var v = 0
        for (k in 0 until n) {
            val p = bitPos + k
            val b = if (p >= totalBits) 0 else (data[(p ushr 3).toInt()].toInt() shr (7 - (p and 7).toInt())) and 1
            v = (v shl 1) or b
        }
        return v
    }

    fun decode(): ByteArray {
        val out = ByteArray(rows * rowBytes)
        var ref = intArrayOf(width, width)
        var refCount = 2
        val cur = IntArray(width + 4)
        val twoD = compression == 3 && (t4Options and 1) != 0
        val byteAlignedEol = compression == 3 && (t4Options and 4) != 0
        for (y in 0 until rows) {
            var count: Int
            when (compression) {
                2 -> {
                    alignByte()
                    count = decode1D(cur)
                }
                3 -> {
                    if (!skipEol(byteAlignedEol) && y > 0 && bitPos >= totalBits) break
                    val mode2D = twoD && bit() == 0
                    count = if (mode2D) decode2D(ref, refCount, cur) else decode1D(cur)
                }
                else -> count = decode2D(ref, refCount, cur)
            }
            if (count < 0) break
            fill(out, y, cur, count)
            if (ref.size < count + 2) ref = IntArray(count + 2 + width)
            System.arraycopy(cur, 0, ref, 0, count)
            ref[count] = width
            ref[count + 1] = width
            refCount = count + 2
        }
        return out
    }

    /** EOL kodunu (000000000001) atlar; bulunduysa true. */
    private fun skipEol(byteAligned: Boolean): Boolean {
        val start = bitPos
        var zeros = 0
        while (bitPos < totalBits) {
            val b = bit()
            if (b == 0) { zeros++; continue }
            if (zeros >= 11) return true
            bitPos = start
            return false
        }
        bitPos = start
        return false
    }

    /** Değişim noktalarını [cur]'a yazar; adet ya da hata için -1. */
    private fun decode1D(cur: IntArray): Int {
        var a0 = 0
        var color = 0
        var n = 0
        while (a0 < width) {
            val run = readRun(color)
            if (run < 0) return if (n > 0 || a0 > 0) n else -1
            a0 = minOf(width, a0 + run)
            cur[n++] = a0
            color = 1 - color
        }
        return n
    }

    private fun decode2D(ref: IntArray, refCount: Int, cur: IntArray): Int {
        var a0 = -1
        var color = 0
        var n = 0
        var bIndex = 0
        while (a0 < width) {
            var i = (bIndex - 2).coerceAtLeast(0)
            if (i % 2 != color) i++
            while (i < refCount && ref[i] <= a0) i += 2
            bIndex = i
            val b1 = if (i < refCount) ref[i] else width
            val b2 = if (i + 1 < refCount) ref[i + 1] else width
            when (val mode = readMode()) {
                MODE_PASS -> a0 = b2
                MODE_HORIZONTAL -> {
                    val start = a0.coerceAtLeast(0)
                    val r1 = readRun(color)
                    val r2 = readRun(1 - color)
                    if (r1 < 0 || r2 < 0) return if (n > 0) n else -1
                    val a1 = minOf(width, start + r1)
                    val a2 = minOf(width, a1 + r2)
                    cur[n++] = a1
                    cur[n++] = a2
                    a0 = a2
                }
                in -3..3 -> {
                    val a1 = (b1 + mode).coerceIn(0, width)
                    if (a1 < a0 && a0 >= 0) return if (n > 0) n else -1
                    cur[n++] = a1
                    a0 = a1
                    color = 1 - color
                }
                else -> return if (n > 0 || a0 >= 0) n else -1
            }
            if (n >= cur.size - 2) break
        }
        return n
    }

    private fun readMode(): Int {
        var zeros = 0
        while (true) {
            val b = bit()
            if (b < 0) return MODE_ERROR
            if (b == 1) break
            zeros++
            if (zeros > 7) return MODE_ERROR
        }
        return when (zeros) {
            0 -> 0
            1 -> if (bit() == 1) 1 else -1
            2 -> MODE_HORIZONTAL
            3 -> MODE_PASS
            4 -> if (bit() == 1) 2 else -2
            5 -> if (bit() == 1) 3 else -3
            else -> MODE_ERROR
        }
    }

    private fun readRun(color: Int): Int {
        var total = 0
        val tree = if (color == 0) WHITE else BLACK
        while (true) {
            var node = 0
            while (true) {
                val b = bit()
                if (b < 0) return -1
                node = tree[node * 2 + b]
                if (node == 0) return -1
                if (node < 0) break
            }
            val run = -node - 1
            total += run
            if (run < 64) return total
        }
    }

    private fun fill(out: ByteArray, y: Int, changes: IntArray, count: Int) {
        var x = 0
        var color = 0
        val base = y * rowBytes
        for (k in 0 until count) {
            val end = changes[k].coerceIn(x, width)
            if (color == 1) {
                for (p in x until end) {
                    val idx = base + (p ushr 3)
                    out[idx] = (out[idx].toInt() or (0x80 ushr (p and 7))).toByte()
                }
            }
            x = end
            color = 1 - color
        }
    }

    companion object {
        private const val MODE_PASS = 100
        private const val MODE_HORIZONTAL = 101
        private const val MODE_ERROR = 102

        private val WHITE_TERM = arrayOf(
            "00110101", "000111", "0111", "1000", "1011", "1100", "1110", "1111", "10011", "10100", "00111", "01000",
            "001000", "000011", "110100", "110101", "101010", "101011", "0100111", "0001100", "0001000", "0010111",
            "0000011", "0000100", "0101000", "0101011", "0010011", "0100100", "0011000", "00000010", "00000011",
            "00011010", "00011011", "00010010", "00010011", "00010100", "00010101", "00010110", "00010111", "00101000",
            "00101001", "00101010", "00101011", "00101100", "00101101", "00000100", "00000101", "00001010", "00001011",
            "01010010", "01010011", "01010100", "01010101", "00100100", "00100101", "01011000", "01011001", "01011010",
            "01011011", "01001010", "01001011", "00110010", "00110011", "00110100",
        )
        private val WHITE_MAKEUP = arrayOf(
            "11011", "10010", "010111", "0110111", "00110110", "00110111", "01100100", "01100101", "01101000",
            "01100111", "011001100", "011001101", "011010010", "011010011", "011010100", "011010101", "011010110",
            "011010111", "011011000", "011011001", "011011010", "011011011", "010011000", "010011001", "010011010",
            "011000", "010011011",
        )
        private val BLACK_TERM = arrayOf(
            "0000110111", "010", "11", "10", "011", "0011", "0010", "00011", "000101", "000100", "0000100", "0000101",
            "0000111", "00000100", "00000111", "000011000", "0000010111", "0000011000", "0000001000", "00001100111",
            "00001101000", "00001101100", "00000110111", "00000101000", "00000010111", "00000011000", "000011001010",
            "000011001011", "000011001100", "000011001101", "000001101000", "000001101001", "000001101010",
            "000001101011", "000011010010", "000011010011", "000011010100", "000011010101", "000011010110",
            "000011010111", "000001101100", "000001101101", "000011011010", "000011011011", "000001010100",
            "000001010101", "000001010110", "000001010111", "000001100100", "000001100101", "000001010010",
            "000001010011", "000000100100", "000000110111", "000000111000", "000000100111", "000000101000",
            "000001011000", "000001011001", "000000101011", "000000101100", "000001011010", "000001100110",
            "000001100111",
        )
        private val BLACK_MAKEUP = arrayOf(
            "0000001111", "000011001000", "000011001001", "000001011011", "000000110011", "000000110100",
            "000000110101", "0000001101100", "0000001101101", "0000001001010", "0000001001011", "0000001001100",
            "0000001001101", "0000001110010", "0000001110011", "0000001110100", "0000001110101", "0000001110110",
            "0000001110111", "0000001010010", "0000001010011", "0000001010100", "0000001010101", "0000001011010",
            "0000001011011", "0000001100100", "0000001100101",
        )
        private val EXTENDED = arrayOf(
            "00000001000", "00000001100", "00000001101", "000000010010", "000000010011", "000000010100",
            "000000010101", "000000010110", "000000010111", "000000011100", "000000011101", "000000011110",
            "000000011111",
        )

        /** İkili ağaç: düğüm i'nin çocukları [2i] ve [2i+1]; negatif değer yaprak (−(koşu+1)), 0 yok. */
        private fun tree(term: Array<String>, makeup: Array<String>): IntArray {
            var nodes = IntArray(2 * 512)
            var count = 1
            fun add(code: String, run: Int) {
                var node = 0
                for ((k, ch) in code.withIndex()) {
                    val b = ch - '0'
                    val slot = node * 2 + b
                    if (k == code.length - 1) {
                        nodes[slot] = -(run + 1)
                    } else {
                        if (nodes[slot] == 0) {
                            if ((count + 1) * 2 > nodes.size) nodes = nodes.copyOf(nodes.size * 2)
                            nodes[slot] = count++
                        }
                        node = nodes[slot]
                    }
                }
            }
            term.forEachIndexed { run, code -> add(code, run) }
            makeup.forEachIndexed { i, code -> add(code, (i + 1) * 64) }
            EXTENDED.forEachIndexed { i, code -> add(code, 1792 + i * 64) }
            return nodes
        }

        private val WHITE = tree(WHITE_TERM, WHITE_MAKEUP)
        private val BLACK = tree(BLACK_TERM, BLACK_MAKEUP)
    }
}
