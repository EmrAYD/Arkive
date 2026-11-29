package com.eayd.arkive.ai

import com.eayd.arkive.word.OleFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.TreeMap

/**
 * Eski Excel (.xls, Excel 97-2003, BIFF8) kitabından metin; biçim [OfficeText.excel] ile aynıdır. Android'e bağlı
 * değil, testlerle denenir.
 *
 * Parolalı dosyalar ve Excel 95 ve öncesi (BIFF5) okunmaz; bunlar sunucuda özetlenir.
 */
internal object LegacyXls {

    private const val BOF = 0x0809
    private const val EOF = 0x000A
    private const val FILEPASS = 0x002F
    private const val DATEMODE = 0x0022
    private const val FORMAT = 0x041E
    private const val XF = 0x00E0
    private const val BOUNDSHEET = 0x0085
    private const val SST = 0x00FC
    private const val CONTINUE = 0x003C
    private const val LABELSST = 0x00FD
    private const val LABEL = 0x0204
    private const val RSTRING = 0x00D6
    private const val NUMBER = 0x0203
    private const val RK = 0x027E
    private const val MULRK = 0x00BD
    private const val FORMULA = 0x0006
    private const val STRING = 0x0207
    private const val BOOLERR = 0x0205

    private const val BIFF8 = 0x0600
    private const val WORKSHEET = 0

    /** Excel'in hazır tarih ve saat biçimleri (xlrd ile aynı). */
    private val BUILTIN_DATE_FORMATS = (14..22).toSet() + (27..36) + (45..47) + (50..58) + (71..81)

    private val ERRORS = mapOf(
        0x00 to "#NULL!", 0x07 to "#DIV/0!", 0x0F to "#VALUE!", 0x17 to "#REF!", 0x1D to "#NAME?", 0x24 to "#NUM!",
        0x2A to "#N/A",
    )

    private class Record(val type: Int, val start: Int, val length: Int)

    private class Sheet(val name: String, val offset: Int)

    /** Çalışma kitabının sayfaları: "# Sayfa adı" başlığı, her satır hücreleri " | " ile ayrılmış. */
    fun text(bytes: ByteArray): String {
        val ole = OleFile(bytes)
        val stream = listOf("Workbook", "WORKBOOK", "workbook").firstNotNullOfOrNull(ole::stream)
            ?: throw OfficeTextException()
        val workbook = Workbook(stream)
        val lines = ArrayList<String>()
        for (sheet in workbook.sheets) {
            lines += "# ${sheet.name}"
            for (row in workbook.rows(sheet.offset)) {
                val cells = ArrayList<String>()
                for ((column, value) in row) {
                    while (cells.size < column) cells += ""
                    cells += value
                }
                while (cells.isNotEmpty() && cells.last().isEmpty()) cells.removeAt(cells.lastIndex)
                if (cells.isNotEmpty()) lines += cells.joinToString(" | ")
            }
        }
        return lines.joinToString("\n")
    }

    private class Workbook(private val data: ByteArray) {
        val sheets = ArrayList<Sheet>()
        private val shared = ArrayList<String>()
        private val formats = HashMap<Int, String>()
        private val xfFormats = ArrayList<Int>()
        private var date1904 = false

        init {
            val records = records(0)
            val bof = records.firstOrNull() ?: throw OfficeTextException()
            if (bof.type != BOF || bof.length < 2 || u16(bof.start) != BIFF8) throw OfficeTextException()
            var i = 0
            while (i < records.size) {
                val r = records[i]
                when (r.type) {
                    FILEPASS -> throw OfficeTextException(encrypted = true)
                    DATEMODE -> date1904 = r.length >= 2 && u16(r.start) == 1
                    FORMAT -> if (r.length >= 5) formats[u16(r.start)] = unicodeString(r.start + 2, r.start + r.length)
                    XF -> if (r.length >= 4) xfFormats += u16(r.start + 2)
                    BOUNDSHEET -> if (r.length >= 8 && (data[r.start + 5].toInt() and 0xFF) == WORKSHEET) {
                        sheets += Sheet(shortString(r.start + 6, r.start + r.length), u32(r.start))
                    }
                    SST -> {
                        val segments = arrayListOf(r)
                        while (i + 1 < records.size && records[i + 1].type == CONTINUE) segments += records[++i]
                        readSharedStrings(segments)
                    }
                }
                i++
            }
        }

        /** Sayfanın satırları: satır sırasıyla, her satırda sütun -> yazı. */
        fun rows(offset: Int): Collection<Map<Int, String>> {
            val rows = TreeMap<Int, TreeMap<Int, String>>()
            fun put(row: Int, column: Int, value: String) {
                rows.getOrPut(row) { TreeMap() }[column] = OfficeText.collapse(value)
            }
            var pending: Pair<Int, Int>? = null
            val records = records(offset)
            fun continued(index: Int, skip: Int): String {
                val segments = arrayListOf(records[index])
                var next = index + 1
                while (next < records.size && records[next].type == CONTINUE) segments += records[next++]
                return try {
                    SegmentReader(data, segments, skip).unicodeString()
                } catch (e: OfficeTextException) {
                    ""
                }
            }
            for ((index, r) in records.withIndex()) {
                val s = r.start
                when (r.type) {
                    LABELSST -> if (r.length >= 10) put(u16(s), u16(s + 2), shared.getOrNull(u32(s + 6)).orEmpty())
                    LABEL, RSTRING -> if (r.length >= 9) put(u16(s), u16(s + 2), continued(index, 6))
                    NUMBER -> if (r.length >= 14) put(u16(s), u16(s + 2), number(f64(s + 6), u16(s + 4)))
                    RK -> if (r.length >= 10) put(u16(s), u16(s + 2), number(rk(s + 6), u16(s + 4)))
                    MULRK -> if (r.length >= 6) {
                        val row = u16(s)
                        val first = u16(s + 2)
                        val count = (r.length - 6) / 6
                        for (k in 0 until count) put(row, first + k, number(rk(s + 6 + 6 * k), u16(s + 4 + 6 * k)))
                    }
                    FORMULA -> if (r.length >= 14) {
                        val row = u16(s)
                        val column = u16(s + 2)
                        if (u16(s + 12) == 0xFFFF) {
                            when (data[s + 6].toInt()) {
                                0 -> pending = row to column
                                1 -> put(row, column, if (data[s + 8].toInt() != 0) "TRUE" else "FALSE")
                                2 -> put(row, column, ERRORS[data[s + 8].toInt() and 0xFF] ?: "#ERR")
                            }
                        } else {
                            put(row, column, number(f64(s + 6), u16(s + 4)))
                        }
                    }
                    STRING -> pending?.let { (row, column) ->
                        if (r.length >= 3) put(row, column, continued(index, 0))
                        pending = null
                    }
                    BOOLERR -> if (r.length >= 8) {
                        val value = data[s + 6].toInt() and 0xFF
                        val text = if (data[s + 7].toInt() != 0) ERRORS[value] ?: "#ERR" else if (value != 0) "TRUE" else "FALSE"
                        put(u16(s), u16(s + 2), text)
                    }
                }
            }
            return rows.values
        }

        private fun number(value: Double, xf: Int): String {
            val format = xfFormats.getOrNull(xf)
            val custom = format?.let(formats::get)
            val isDate = if (custom != null) OfficeText.isDateFormat(custom) else format in BUILTIN_DATE_FORMATS
            return OfficeText.number(value, isDate, date1904)
        }

        /** [offset]'teki BOF'tan eşi olan EOF'a kadar kayıtlar; içteki grafiklerin (BOF...EOF) kayıtları atlanır. */
        private fun records(offset: Int): List<Record> {
            val out = ArrayList<Record>()
            var pos = offset
            var depth = 0
            while (pos + 4 <= data.size) {
                val type = u16(pos)
                val length = u16(pos + 2)
                if (pos + 4 + length > data.size) break
                if (type == BOF) depth++
                if (depth == 1) out += Record(type, pos + 4, length)
                pos += 4 + length
                if (type == EOF && --depth <= 0) break
            }
            return out
        }

        /** Paylaşılan yazılar (SST); uzun yazılar CONTINUE kayıtlarına bölünebilir. */
        private fun readSharedStrings(segments: List<Record>) {
            val reader = SegmentReader(data, segments)
            reader.skip(4)
            val unique = reader.u32()
            for (k in 0 until unique) {
                if (reader.atEnd()) break
                val count = reader.u16()
                val flags = reader.u8()
                val runs = if (flags and 0x08 != 0) reader.u16() else 0
                val extra = if (flags and 0x04 != 0) reader.u32() else 0
                shared += reader.chars(count, flags and 0x01 != 0)
                reader.skip(4 * runs + extra)
            }
        }

        /** XLUnicodeString: 2 bayt uzunluk, 1 bayt bayrak, isteğe bağlı biçim bilgisi, karakterler. */
        private fun unicodeString(start: Int, end: Int): String {
            if (start + 3 > end) return ""
            val count = u16(start)
            val flags = data[start + 2].toInt()
            var pos = start + 3
            if (flags and 0x08 != 0) pos += 2
            if (flags and 0x04 != 0) pos += 4
            return chars(pos, count, flags and 0x01 != 0, end)
        }

        /** ShortXLUnicodeString: 1 bayt uzunluk, 1 bayt bayrak, karakterler. */
        private fun shortString(start: Int, end: Int): String {
            if (start + 2 > end) return ""
            return chars(start + 2, data[start].toInt() and 0xFF, data[start + 1].toInt() and 0x01 != 0, end)
        }

        private fun chars(start: Int, count: Int, high: Boolean, end: Int): String {
            val width = if (high) 2 else 1
            val n = minOf(count, (end - start).coerceAtLeast(0) / width)
            return if (high) String(data, start, n * 2, Charsets.UTF_16LE) else String(data, start, n, Charsets.ISO_8859_1)
        }

        private fun rk(o: Int): Double {
            val raw = u32(o)
            var value = if (raw and 0x02 != 0) (raw shr 2).toDouble() else Double.fromBits((raw.toLong() and 0xFFFFFFFCL) shl 32)
            if (raw and 0x01 != 0) value /= 100
            return value
        }

        private fun f64(o: Int): Double = ByteBuffer.wrap(data, o, 8).order(ByteOrder.LITTLE_ENDIAN).double

        private fun u16(o: Int): Int = (data[o].toInt() and 0xFF) or ((data[o + 1].toInt() and 0xFF) shl 8)

        private fun u32(o: Int): Int = u16(o) or (u16(o + 2) shl 16)
    }

    /**
     * Birden çok kayda bölünmüş veriyi tek akış gibi okur. Karakterler bir kaydın sonunda bölünürse sonraki kayıt,
     * kalan karakterlerin genişliğini söyleyen bir bayrak baytıyla başlar.
     */
    private class SegmentReader(private val data: ByteArray, private val segments: List<Record>, skip: Int = 0) {
        private var segment = 0
        private var pos = (segments.firstOrNull()?.start ?: 0) + skip

        private val end: Int get() = segments[segment].start + segments[segment].length

        fun atEnd(): Boolean {
            normalize()
            return segment >= segments.size
        }

        private fun normalize() {
            while (segment < segments.size && pos >= end) {
                segment++
                if (segment < segments.size) pos = segments[segment].start
            }
        }

        fun u8(): Int {
            normalize()
            if (segment >= segments.size) throw OfficeTextException()
            return data[pos++].toInt() and 0xFF
        }

        fun u16(): Int = u8() or (u8() shl 8)

        fun u32(): Int = u16() or (u16() shl 16)

        fun skip(count: Int) {
            repeat(count) { u8() }
        }

        /** XLUnicodeString; karakterleri sonraki kayıtlara taşabilir. */
        fun unicodeString(): String {
            val count = u16()
            val flags = u8()
            if (flags and 0x08 != 0) skip(2)
            if (flags and 0x04 != 0) skip(4)
            return chars(count, flags and 0x01 != 0)
        }

        fun chars(count: Int, startHigh: Boolean): String {
            val sb = StringBuilder(count)
            var high = startHigh
            var left = count
            while (left > 0 && segment < segments.size) {
                if (pos >= end) {
                    segment++
                    if (segment >= segments.size) break
                    pos = segments[segment].start
                    if (pos >= end) continue
                    high = (data[pos++].toInt() and 0x01) != 0
                    continue
                }
                val width = if (high) 2 else 1
                val take = minOf(left, (end - pos) / width)
                if (take == 0) {
                    pos = end
                    continue
                }
                sb.append(if (high) String(data, pos, take * 2, Charsets.UTF_16LE) else String(data, pos, take, Charsets.ISO_8859_1))
                pos += take * width
                left -= take
            }
            return sb.toString()
        }
    }
}
