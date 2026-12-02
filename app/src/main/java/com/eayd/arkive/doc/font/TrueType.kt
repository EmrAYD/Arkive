package com.eayd.arkive.doc.font

/** TrueType/OpenType dosyasından ölçüler: harf genişlikleri, yükseklikler, alt çizgi yeri. Çizim yapmaz. */
class FontMetrics internal constructor(
    val unitsPerEm: Int,
    /** Satır yüksekliği (em), Word'ün tek satır aralığı. */
    val lineHeight: Float,
    /** Satır üstünden taban çizgisine uzaklık (em). */
    val ascent: Float,
    /** Taban çizgisinden aşağı (em, pozitif). */
    val descent: Float,
    val capHeight: Float,
    val xHeight: Float,
    /** Alt çizginin taban çizgisinin altındaki yeri (em, pozitif aşağı). */
    val underlinePosition: Float,
    val underlineThickness: Float,
    /** Üstü çizili çizginin taban çizgisinin üstündeki yeri (em). */
    val strikePosition: Float,
    val strikeThickness: Float,
    private val dense: CharArray,
    private val ranges: IntArray,
    private val advances: IntArray,
) {
    /** Aynı genişliklerle başka dikey ölçüler (yerine geçen fontun asıl fontun satır yüksekliğini alması için). */
    internal fun withVertical(newAscent: Float, newDescent: Float) = FontMetrics(
        unitsPerEm, newAscent + newDescent, newAscent, newDescent, capHeight, xHeight, underlinePosition,
        underlineThickness, strikePosition, strikeThickness, dense, ranges, advances,
    )

    /** Kod noktasının genişliği (em); fontta yoksa NaN. */
    fun advance(cp: Int): Float {
        if (cp in 0 until DENSE) {
            val v = dense[cp]
            return if (v == MISSING) Float.NaN else v.code.toFloat() / unitsPerEm
        }
        val glyph = glyphOf(cp)
        if (glyph <= 0) return Float.NaN
        return advances[minOf(glyph, advances.size - 1)].toFloat() / unitsPerEm
    }

    fun hasGlyph(cp: Int): Boolean = if (cp in 0 until DENSE) dense[cp] != MISSING else glyphOf(cp) > 0

    private fun glyphOf(cp: Int): Int {
        var lo = 0
        var hi = ranges.size / 3 - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val start = ranges[mid * 3]
            val end = ranges[mid * 3 + 1]
            when {
                cp < start -> hi = mid - 1
                cp > end -> lo = mid + 1
                else -> return glyphInRange(mid, cp)
            }
        }
        return 0
    }

    private fun glyphInRange(index: Int, cp: Int): Int {
        val v = ranges[index * 3 + 2]
        return if (v >= 0) v + (cp - ranges[index * 3]) else -1
    }

    companion object {
        internal const val DENSE = 0x3000
        internal const val MISSING = '￿'
    }
}

/** TrueType tablolarını okur. */
object TrueType {

    /** Bozuk ya da desteklenmeyen dosyada null. */
    fun parse(bytes: ByteArray): FontMetrics? = try {
        Reader(bytes).read()
    } catch (e: RuntimeException) {
        null
    }

    private class Reader(val b: ByteArray) {
        val tables = HashMap<String, Int>()

        fun u8(i: Int) = b[i].toInt() and 0xFF
        fun u16(i: Int) = (u8(i) shl 8) or u8(i + 1)
        fun s16(i: Int) = u16(i).toShort().toInt()
        fun u32(i: Int) = (u16(i) shl 16) or u16(i + 2)

        fun read(): FontMetrics? {
            var base = 0
            if (String(b, 0, 4, Charsets.ISO_8859_1) == "ttcf") base = u32(12)
            val count = u16(base + 4)
            for (k in 0 until count) {
                val rec = base + 12 + k * 16
                tables[String(b, rec, 4, Charsets.ISO_8859_1)] = u32(rec + 8)
            }
            val head = tables["head"] ?: return null
            val hhea = tables["hhea"] ?: return null
            val hmtx = tables["hmtx"] ?: return null
            val cmap = tables["cmap"] ?: return null
            val upm = u16(head + 18).takeIf { it > 0 } ?: return null
            val hAsc = s16(hhea + 4)
            val hDesc = s16(hhea + 6)
            val hGap = s16(hhea + 8)
            val numH = u16(hhea + 34).coerceAtLeast(1)
            val advances = IntArray(numH) { u16(hmtx + it * 4) }

            var winAsc = hAsc
            var winDesc = -hDesc
            var cap = (upm * 0.7f).toInt()
            var xh = (upm * 0.5f).toInt()
            var strikePos = (upm * 0.25f).toInt()
            var strikeSize = (upm * 0.05f).toInt()
            tables["OS/2"]?.let { os2 ->
                val version = u16(os2)
                strikeSize = s16(os2 + 26)
                strikePos = s16(os2 + 28)
                winAsc = u16(os2 + 74)
                winDesc = u16(os2 + 76)
                if (version >= 2) {
                    s16(os2 + 86).takeIf { it > 0 }?.let { xh = it }
                    s16(os2 + 88).takeIf { it > 0 }?.let { cap = it }
                }
            }
            var ulPos = -(upm * 0.1f).toInt()
            var ulSize = (upm * 0.05f).toInt()
            tables["post"]?.let { post ->
                ulPos = s16(post + 8)
                ulSize = s16(post + 10)
            }

            val ranges = ArrayList<IntArray>()
            readCmap(cmap, ranges)
            ranges.sortBy { it[0] }
            val flat = IntArray(ranges.size * 3)
            ranges.forEachIndexed { i, r -> flat[i * 3] = r[0]; flat[i * 3 + 1] = r[1]; flat[i * 3 + 2] = r[2] }

            val dense = CharArray(FontMetrics.DENSE) { FontMetrics.MISSING }
            for (r in ranges) {
                if (r[0] >= FontMetrics.DENSE) continue
                for (cp in r[0]..minOf(r[1], FontMetrics.DENSE - 1)) {
                    val glyph = if (r[2] >= 0) r[2] + (cp - r[0]) else glyphFromFormat4(r, cp)
                    if (glyph > 0) dense[cp] = advances[minOf(glyph, advances.size - 1)].toChar()
                }
            }

            val hheaHeight = hAsc - hDesc + hGap
            val winHeight = winAsc + winDesc
            val line = maxOf(hheaHeight, winHeight)
            val fupm = upm.toFloat()
            return FontMetrics(
                unitsPerEm = upm,
                lineHeight = line / fupm,
                ascent = (if (winHeight >= hheaHeight) winAsc else hAsc + hGap) / fupm,
                descent = (if (winHeight >= hheaHeight) winDesc else -hDesc) / fupm,
                capHeight = cap / fupm,
                xHeight = xh / fupm,
                underlinePosition = -ulPos / fupm,
                underlineThickness = ulSize.coerceAtLeast(1) / fupm,
                strikePosition = strikePos / fupm,
                strikeThickness = strikeSize.coerceAtLeast(1) / fupm,
                dense = dense,
                ranges = flattenFormat4(flat),
                advances = advances,
            )
        }

        /** Biçim 4'ün idRangeOffset kullanan aralıkları tek tek kod noktasına açılır. */
        private val format4Lookups = HashMap<Int, Int>()

        private fun glyphFromFormat4(r: IntArray, cp: Int): Int = format4Lookups[cp] ?: 0

        private fun flattenFormat4(flat: IntArray): IntArray {
            if (format4Lookups.isEmpty()) return flat
            val out = ArrayList<IntArray>()
            var i = 0
            while (i < flat.size) {
                if (flat[i + 2] >= 0) out.add(intArrayOf(flat[i], flat[i + 1], flat[i + 2]))
                else for (cp in flat[i]..flat[i + 1]) {
                    val g = format4Lookups[cp] ?: 0
                    if (g > 0) out.add(intArrayOf(cp, cp, g))
                }
                i += 3
            }
            out.sortBy { it[0] }
            val merged = IntArray(out.size * 3)
            out.forEachIndexed { k, r -> merged[k * 3] = r[0]; merged[k * 3 + 1] = r[1]; merged[k * 3 + 2] = r[2] }
            return merged
        }

        private fun readCmap(cmap: Int, out: MutableList<IntArray>) {
            val n = u16(cmap + 2)
            var best = -1
            var bestScore = -1
            var symbol = false
            for (k in 0 until n) {
                val rec = cmap + 4 + k * 8
                val platform = u16(rec)
                val encoding = u16(rec + 2)
                val sub = cmap + u32(rec + 4)
                val format = u16(sub)
                val score = when {
                    platform == 3 && encoding == 10 && format == 12 -> 5
                    platform == 0 && (encoding == 4 || encoding == 6) && format == 12 -> 4
                    platform == 3 && encoding == 1 && format == 4 -> 3
                    platform == 0 && format == 4 -> 2
                    platform == 3 && encoding == 0 && format == 4 -> 1
                    else -> -1
                }
                if (score > bestScore) {
                    bestScore = score
                    best = sub
                    symbol = platform == 3 && encoding == 0
                }
            }
            if (best < 0) return
            when (u16(best)) {
                12 -> {
                    val groups = u32(best + 12)
                    for (g in 0 until groups) {
                        val p = best + 16 + g * 12
                        out.add(intArrayOf(u32(p), u32(p + 4), u32(p + 8)))
                    }
                }
                4 -> {
                    val segX2 = u16(best + 6)
                    val ends = best + 14
                    val starts = ends + segX2 + 2
                    val deltas = starts + segX2
                    val offsets = deltas + segX2
                    for (s in 0 until segX2 / 2) {
                        val end = u16(ends + s * 2)
                        val start = u16(starts + s * 2)
                        if (start == 0xFFFF) continue
                        val delta = s16(deltas + s * 2)
                        val roPos = offsets + s * 2
                        val ro = u16(roPos)
                        if (ro == 0) {
                            if ((start + delta) and 0xFFFF == 0 && start == end) continue
                            if (((start + delta) and 0xFFFF) + (end - start) <= 0xFFFF) {
                                out.add(intArrayOf(start, end, (start + delta) and 0xFFFF))
                            } else {
                                for (cp in start..end) format4Lookups[cp] = (cp + delta) and 0xFFFF
                                out.add(intArrayOf(start, end, -1))
                            }
                        } else {
                            for (cp in start..end) {
                                val gp = roPos + ro + (cp - start) * 2
                                if (gp + 1 >= b.size) continue
                                val g = u16(gp)
                                if (g != 0) format4Lookups[cp] = (g + delta) and 0xFFFF
                            }
                            out.add(intArrayOf(start, end, -1))
                        }
                    }
                    if (symbol) {
                        val extra = ArrayList<IntArray>()
                        for (r in out) if (r[0] in 0xF000..0xF0FF) {
                            extra.add(intArrayOf(r[0] - 0xF000, minOf(r[1], 0xF0FF) - 0xF000, r[2]))
                        }
                        out.addAll(extra)
                    }
                }
            }
        }
    }
}
