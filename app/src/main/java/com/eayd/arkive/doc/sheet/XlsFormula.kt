package com.eayd.arkive.doc.sheet

/**
 * BIFF8 ayrıştırılmış formülü (ptg dizisi) A1 metnine çevirir: koşullu biçim kuralları ve grafik dizilerinin hücre
 * aralıkları için. Bilinmeyen öğede null döner. [sheetName] 3 boyutlu başvurudaki ixti → sayfa adı; [base] göreli
 * (N) başvuruların hücresi.
 */
internal class XlsFormula(
    private val sheetName: (Int) -> String?,
    private val baseRow: Int = 0,
    private val baseCol: Int = 0,
    private val biff8: Boolean = true,
) {

    /** Grafik dizisi başvurusu: sayfa sırası (null: bu sayfa) ve aralık. */
    class Ref(val sheet: String?, val range: CellRange)

    fun text(b: ByteArray, from: Int, len: Int): String? = runCatching { decompile(b, from, len) }.getOrNull()

    /** Formüldeki ilk alan ya da hücre başvuruları (birleşim dahil). BIFF5'te sayfa sırası doğrudan verilir. */
    fun refs(b: ByteArray, from: Int, len: Int): List<Ref> {
        if (!biff8) return refs5(b, from, len)
        val out = ArrayList<Ref>()
        var p = from
        val end = minOf(from + len, b.size)
        while (p < end) {
            val ptg = b[p].toInt() and 0xFF
            val base = if (ptg >= 0x20) (ptg and 0x1F) or 0x20 else ptg
            p++
            when (base) {
                0x24 -> { out.add(Ref(null, CellRange(u16(b, p), col(b, p + 2), u16(b, p), col(b, p + 2)))); p += 4 }
                0x25 -> { out.add(Ref(null, CellRange(u16(b, p), col(b, p + 4), u16(b, p + 2), col(b, p + 6)))); p += 8 }
                0x3A -> { out.add(Ref(sheetName(u16(b, p)), CellRange(u16(b, p + 2), col(b, p + 4), u16(b, p + 2), col(b, p + 4)))); p += 6 }
                0x3B -> { out.add(Ref(sheetName(u16(b, p)), CellRange(u16(b, p + 2), col(b, p + 6), u16(b, p + 4), col(b, p + 8)))); p += 10 }
                0x10, 0x15, 0x11 -> Unit
                0x29 -> p += 2
                0x26, 0x27, 0x28 -> p += 6
                else -> return out
            }
        }
        return out
    }

    private fun refs5(b: ByteArray, from: Int, len: Int): List<Ref> {
        val out = ArrayList<Ref>()
        var p = from
        val end = minOf(from + len, b.size)
        fun row(o: Int) = u16(b, o) and 0x3FFF
        fun c(o: Int) = BiffStream.u8(b, o)
        while (p < end) {
            val ptg = b[p].toInt() and 0xFF
            val base = if (ptg >= 0x20) (ptg and 0x1F) or 0x20 else ptg
            p++
            when (base) {
                0x24 -> { out.add(Ref(null, CellRange(row(p), c(p + 2), row(p), c(p + 2)))); p += 3 }
                0x25 -> { out.add(Ref(null, CellRange(row(p), c(p + 4), row(p + 2), c(p + 5)))); p += 6 }
                0x3A -> { out.add(Ref(sheetName(BiffStream.i16(b, p + 10)), CellRange(row(p + 14), c(p + 16), row(p + 14), c(p + 16)))); p += 17 }
                0x3B -> { out.add(Ref(sheetName(BiffStream.i16(b, p + 10)), CellRange(row(p + 14), c(p + 18), row(p + 16), c(p + 19)))); p += 20 }
                0x10, 0x15, 0x11 -> Unit
                else -> return out
            }
        }
        return out
    }

    private fun u16(b: ByteArray, o: Int) = BiffStream.u16(b, o)

    private fun col(b: ByteArray, o: Int) = u16(b, o) and 0x3FFF

    private fun cellText(row: Int, colField: Int, relative: Boolean): String {
        var r = row
        var c = colField and 0x3FFF
        val colRel = colField and 0x4000 != 0
        val rowRel = colField and 0x8000 != 0
        if (relative) {
            if (rowRel) r = (baseRow + row.toShort().toInt()).mod(SheetLayout.MAX_ROWS)
            if (colRel) c = (baseCol + (c shl 18 shr 18)).mod(SheetLayout.MAX_COLS)
        }
        return (if (colRel) "" else "$") + CellRange.columnName(c) + (if (rowRel) "" else "$") + (r + 1)
    }

    private fun quote(name: String): String = if (name.all { it.isLetterOrDigit() || it == '_' || it == '.' }) name else "'" + name.replace("'", "''") + "'"

    private fun decompile(b: ByteArray, from: Int, len: Int): String? {
        val st = ArrayList<String>()
        var p = from
        val end = minOf(from + len, b.size)
        fun pop(): String = st.removeAt(st.size - 1)
        while (p < end) {
            val ptg = b[p].toInt() and 0xFF
            val base = if (ptg >= 0x20) (ptg and 0x1F) or 0x20 else ptg
            p++
            when (base) {
                in 0x03..0x11 -> {
                    if (st.size < 2) return null
                    val r = pop()
                    val l = pop()
                    st.add(l + BINARY[base - 0x03] + r)
                }
                0x12 -> st.add("+" + pop())
                0x13 -> st.add("-" + pop())
                0x14 -> st.add(pop() + "%")
                0x15 -> st.add("(" + pop() + ")")
                0x16 -> st.add("")
                0x17 -> {
                    val cch = b[p].toInt() and 0xFF
                    val wide = b[p + 1].toInt() and 1 != 0
                    val sb = StringBuilder()
                    for (k in 0 until cch) sb.append(if (wide) u16(b, p + 2 + 2 * k).toChar() else (b[p + 2 + k].toInt() and 0xFF).toChar())
                    st.add("\"" + sb.toString().replace("\"", "\"\"") + "\"")
                    p += 2 + cch * (if (wide) 2 else 1)
                }
                0x19 -> {
                    val type = b[p].toInt() and 0xFF
                    when {
                        type and 0x10 != 0 -> { st.add("SUM(" + pop() + ")"); p += 3 }
                        type and 0x04 != 0 -> p += 3 + 2 * (u16(b, p + 1) + 1)
                        else -> p += 3
                    }
                }
                0x1C -> { st.add(ERRORS[b[p].toInt() and 0xFF] ?: "#N/A"); p += 1 }
                0x1D -> { st.add(if (b[p].toInt() != 0) "TRUE" else "FALSE"); p += 1 }
                0x1E -> { st.add(u16(b, p).toString()); p += 2 }
                0x1F -> { st.add(number(BiffStream.f64(b, p))); p += 8 }
                0x21 -> {
                    val idx = u16(b, p)
                    p += 2
                    val f = FUNCS[idx] ?: return null
                    if (f.second < 0 || st.size < f.second) return null
                    val args = List(f.second) { pop() }.reversed()
                    st.add(f.first + "(" + args.joinToString(",") + ")")
                }
                0x22 -> {
                    val argc = b[p].toInt() and 0x7F
                    val idx = u16(b, p + 1) and 0x7FFF
                    p += 3
                    if (st.size < argc) return null
                    val args = List(argc) { pop() }.reversed()
                    val name = if (idx == 255) args.firstOrNull()?.removePrefix("_xlfn.") ?: return null else FUNCS[idx]?.first ?: return null
                    st.add(name + "(" + (if (idx == 255) args.drop(1) else args).joinToString(",") + ")")
                }
                0x23 -> return null
                0x24 -> { st.add(cellText(u16(b, p), u16(b, p + 2), relative = false)); p += 4 }
                0x25 -> { st.add(cellText(u16(b, p), u16(b, p + 4), false) + ":" + cellText(u16(b, p + 2), u16(b, p + 6), false)); p += 8 }
                0x26, 0x27, 0x28 -> p += 6
                0x29 -> p += 2
                0x2A -> { st.add("#REF!"); p += 4 }
                0x2B -> { st.add("#REF!"); p += 8 }
                0x2C -> { st.add(cellText(u16(b, p), u16(b, p + 2), relative = true)); p += 4 }
                0x2D -> { st.add(cellText(u16(b, p), u16(b, p + 4), true) + ":" + cellText(u16(b, p + 2), u16(b, p + 6), true)); p += 8 }
                0x39 -> { st.add("_xlfn.X"); p += 6 }
                0x3A -> {
                    val sh = sheetName(u16(b, p))?.let { quote(it) + "!" } ?: return null
                    st.add(sh + cellText(u16(b, p + 2), u16(b, p + 4), false)); p += 6
                }
                0x3B -> {
                    val sh = sheetName(u16(b, p))?.let { quote(it) + "!" } ?: return null
                    st.add(sh + cellText(u16(b, p + 2), u16(b, p + 6), false) + ":" + cellText(u16(b, p + 4), u16(b, p + 8), false)); p += 10
                }
                0x3C -> { st.add("#REF!"); p += 6 }
                0x3D -> { st.add("#REF!"); p += 10 }
                else -> return null
            }
        }
        return st.lastOrNull()
    }

    private fun number(v: Double): String = if (v == Math.floor(v) && kotlin.math.abs(v) < 1e15) v.toLong().toString() else v.toString()

    companion object {
        private val BINARY = arrayOf("+", "-", "*", "/", "^", "&", "<", "<=", "=", ">=", ">", "<>", " ", ",", ":")

        val ERRORS = mapOf(0x00 to "#NULL!", 0x07 to "#DIV/0!", 0x0F to "#VALUE!", 0x17 to "#REF!", 0x1D to "#NAME?", 0x24 to "#NUM!", 0x2A to "#N/A")

        /** İşlev sırası → (ad, sabit bağımsız değişken sayısı; -1 değişken). */
        private val FUNCS: Map<Int, Pair<String, Int>> = """
            0 COUNT -1|1 IF -1|2 ISNA 1|3 ISERROR 1|4 SUM -1|5 AVERAGE -1|6 MIN -1|7 MAX -1|8 ROW -1|9 COLUMN -1|10 NA 0|
            12 STDEV -1|13 DOLLAR -1|14 FIXED -1|15 SIN 1|16 COS 1|17 TAN 1|18 ATAN 1|19 PI 0|20 SQRT 1|21 EXP 1|22 LN 1|
            23 LOG10 1|24 ABS 1|25 INT 1|26 SIGN 1|27 ROUND 2|28 LOOKUP -1|29 INDEX -1|30 REPT 2|31 MID 3|32 LEN 1|33 VALUE 1|
            34 TRUE 0|35 FALSE 0|36 AND -1|37 OR -1|38 NOT 1|39 MOD 2|46 VAR -1|48 TEXT 2|63 RAND 0|64 MATCH -1|65 DATE 3|
            66 TIME 3|67 DAY 1|68 MONTH 1|69 YEAR 1|70 WEEKDAY -1|71 HOUR 1|72 MINUTE 1|73 SECOND 1|74 NOW 0|76 ROWS 1|
            77 COLUMNS 1|78 OFFSET -1|82 SEARCH -1|86 TYPE 1|97 ATAN2 2|98 ASIN 1|99 ACOS 1|100 CHOOSE -1|101 HLOOKUP -1|
            102 VLOOKUP -1|105 ISREF 1|109 LOG -1|111 CHAR 1|112 LOWER 1|113 UPPER 1|114 PROPER 1|115 LEFT -1|116 RIGHT -1|
            117 EXACT 2|118 TRIM 1|119 REPLACE 4|120 SUBSTITUTE -1|121 CODE 1|124 FIND -1|126 ISERR 1|127 ISTEXT 1|
            128 ISNUMBER 1|129 ISBLANK 1|130 T 1|131 N 1|140 DATEVALUE 1|141 TIMEVALUE 1|148 INDIRECT -1|162 CLEAN 1|
            169 COUNTA -1|183 PRODUCT -1|184 FACT 1|190 ISNONTEXT 1|193 STDEVP -1|194 VARP -1|197 TRUNC -1|198 ISLOGICAL 1|
            212 ROUNDUP 2|213 ROUNDDOWN 2|216 RANK -1|219 ADDRESS -1|220 DAYS360 -1|221 TODAY 0|227 MEDIAN -1|
            228 SUMPRODUCT -1|261 ERROR.TYPE 1|269 AVEDEV -1|276 COMBIN 2|279 EVEN 1|285 FLOOR 2|288 CEILING 2|298 ODD 1|
            325 LARGE 2|326 SMALL 2|336 CONCATENATE -1|337 POWER 2|342 RADIANS 1|343 DEGREES 1|344 SUBTOTAL -1|345 SUMIF -1|
            346 COUNTIF 2|347 COUNTBLANK 1|359 HYPERLINK -1|362 MAXA -1|363 MINA -1
        """.trimIndent().replace("\n", "").split('|').mapNotNull { e ->
            val parts = e.trim().split(' ')
            if (parts.size != 3) null else parts[0].toInt() to (parts[1] to parts[2].toInt())
        }.toMap()
    }
}
