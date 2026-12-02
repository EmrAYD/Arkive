package com.eayd.arkive.doc.sheet

import java.nio.charset.Charset

/** BIFF kaydı: tür ve [data] içindeki veri aralığı (başlık hariç). */
internal class BiffRecord(val type: Int, val start: Int, val size: Int, val index: Int) {
    val end: Int get() = start + size
}

/** BIFF akışının kayıtları (Excel 5-2003); bozuk kayıt boyunda akış biter. */
internal class BiffStream(val data: ByteArray) {
    val records: List<BiffRecord> = run {
        val out = ArrayList<BiffRecord>()
        var p = 0
        while (p + 4 <= data.size) {
            val type = u16(data, p)
            val size = u16(data, p + 2)
            if (p + 4 + size > data.size) break
            out.add(BiffRecord(type, p + 4, size, out.size))
            p += 4 + size
        }
        out
    }

    /** [r] kaydı ve ardındaki CONTINUE kayıtlarının veri aralıkları. */
    fun segments(r: BiffRecord, also: Set<Int> = emptySet()): List<BiffRecord> {
        val out = arrayListOf(r)
        var i = r.index + 1
        while (i < records.size && (records[i].type == CONTINUE || records[i].type in also)) out.add(records[i++])
        return out
    }

    companion object {
        const val CONTINUE = 0x003C

        fun u8(b: ByteArray, o: Int): Int = if (o in b.indices) b[o].toInt() and 0xFF else 0
        fun u16(b: ByteArray, o: Int): Int = u8(b, o) or (u8(b, o + 1) shl 8)
        fun i16(b: ByteArray, o: Int): Int = u16(b, o).toShort().toInt()
        fun i32(b: ByteArray, o: Int): Int = u16(b, o) or (u16(b, o + 2) shl 16)
        fun u32(b: ByteArray, o: Int): Long = i32(b, o).toLong() and 0xFFFFFFFFL
        fun f64(b: ByteArray, o: Int): Double {
            var v = 0L
            for (k in 7 downTo 0) v = (v shl 8) or u8(b, o + k).toLong()
            return java.lang.Double.longBitsToDouble(v)
        }
    }
}

/**
 * Bölümlere (kayıt + CONTINUE) yayılmış veriyi sırayla okur. Unicode dizge bir bölüm sınırında bölünürse yeni bölüm
 * kendi bayrak baytıyla (8/16 bit) başlar; [string] bunu bilir.
 */
internal class BiffReader(private val data: ByteArray, private val segs: List<BiffRecord>, private val charset: Charset) {
    private var seg = 0
    private var pos = segs.firstOrNull()?.start ?: 0

    val remaining: Int get() {
        var n = 0
        for (i in seg until segs.size) n += if (i == seg) segs[i].end - pos else segs[i].size
        return n
    }

    private fun ensure(): Boolean {
        while (seg < segs.size && pos >= segs[seg].end) {
            seg++
            if (seg < segs.size) pos = segs[seg].start
        }
        return seg < segs.size
    }

    fun u8(): Int {
        if (!ensure()) return 0
        return data[pos++].toInt() and 0xFF
    }

    fun u16(): Int = u8() or (u8() shl 8)

    fun i32(): Int = u16() or (u16() shl 16)

    fun skip(n: Int) {
        var left = n
        while (left > 0 && ensure()) {
            val take = minOf(left, segs[seg].end - pos)
            pos += take
            left -= take
        }
    }

    fun bytes(n: Int): ByteArray {
        val out = ByteArray(maxOf(0, n))
        for (i in out.indices) out[i] = u8().toByte()
        return out
    }

    /** BIFF8 dizge gövdesi: [cch] karakter, [flags] ilk bayrak (bit 0: 16 bit). Bölüm sınırında yeni bayrak okunur. */
    fun chars(cch: Int, flags: Int): String {
        val sb = StringBuilder(minOf(cch, 4096))
        var wide = flags and 1 != 0
        var left = cch
        while (left > 0 && seg < segs.size) {
            val avail = maxOf(0, segs[seg].end - pos)
            val n = minOf(left, if (wide) avail / 2 else avail)
            if (wide) {
                for (k in 0 until n) sb.append(((data[pos + 2 * k].toInt() and 0xFF) or ((data[pos + 2 * k + 1].toInt() and 0xFF) shl 8)).toChar())
                pos += 2 * n
            } else {
                for (k in 0 until n) sb.append((data[pos + k].toInt() and 0xFF).toChar())
                pos += n
            }
            left -= n
            if (left > 0) {
                seg++
                if (seg >= segs.size) break
                pos = segs[seg].start
                if (pos >= segs[seg].end) continue
                wide = data[pos++].toInt() and 1 != 0
            }
        }
        return sb.toString()
    }

    /** 8 bit kod sayfalı dizge (BIFF5). */
    fun narrow(cch: Int): String = String(bytes(cch), charset)
}

/** Kod sayfası numarası → karakter kümesi (BIFF5 dizgeleri). */
internal fun biffCharset(codepage: Int): Charset {
    val name = when (codepage) {
        367 -> "US-ASCII"
        437 -> "IBM437"
        850 -> "IBM850"
        852 -> "IBM852"
        857 -> "IBM857"
        866 -> "IBM866"
        874 -> "x-windows-874"
        932 -> "Shift_JIS"
        936 -> "GBK"
        949 -> "x-windows-949"
        950 -> "Big5"
        1200 -> "UTF-16LE"
        10000, 32768 -> "x-MacRoman"
        in 1250..1258 -> "windows-$codepage"
        else -> "windows-1252"
    }
    return runCatching { Charset.forName(name) }.getOrDefault(Charsets.ISO_8859_1)
}
