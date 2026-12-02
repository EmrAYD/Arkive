package com.eayd.arkive.doc.wordbin

import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import java.nio.charset.Charset

internal fun u8(b: ByteArray, o: Int): Int = if (o in b.indices) b[o].toInt() and 0xFF else 0
internal fun u16(b: ByteArray, o: Int): Int = u8(b, o) or (u8(b, o + 1) shl 8)
internal fun i16(b: ByteArray, o: Int): Int = u16(b, o).toShort().toInt()
internal fun i32(b: ByteArray, o: Int): Int = u16(b, o) or (u16(b, o + 2) shl 16)

/** FIB: belgenin dizini. [pair] tablo akışındaki (konum, uzunluk) çiftleri, [lw] metin uzunlukları. */
internal class Fib(private val wd: ByteArray, private val pairsAt: Int, private val pairCount: Int, private val lwAt: Int, private val lwCount: Int) {

    fun pair(index: Int): Pair<Int, Int>? {
        if (index >= pairCount) return null
        val o = pairsAt + index * 8
        if (o + 8 > wd.size) return null
        val fc = i32(wd, o)
        val lcb = i32(wd, o + 4)
        if (lcb <= 0 || fc < 0) return null
        return fc to lcb
    }

    fun lw(index: Int): Int = if (index < lwCount) i32(wd, lwAt + index * 4).coerceAtLeast(0) else 0

    val ccpText: Int get() = lw(3)
    val ccpFtn: Int get() = lw(4)
    val ccpHdd: Int get() = lw(5)
    val ccpMcr: Int get() = lw(6)
    val ccpAtn: Int get() = lw(7)
    val ccpEdn: Int get() = lw(8)
    val ccpTxbx: Int get() = lw(9)

    companion object {
        const val STSHF = 1
        const val PLCF_FND_REF = 2
        const val PLCF_FND_TXT = 3
        const val PLCF_SED = 6
        const val PLCF_HDD = 11
        const val PLCF_BTE_CHPX = 12
        const val PLCF_BTE_PAPX = 13
        const val STTBF_FFN = 15
        const val DOP = 31
        const val CLX = 33
        const val PLC_SPA_MOM = 40
        const val PLC_SPA_HDR = 41
        const val PLCF_END_REF = 46
        const val PLCF_END_TXT = 47
        const val DGG_INFO = 50
        const val PLCF_TXBX_TXT = 56
        const val PLCF_HDR_TXBX_TXT = 58
        const val PLF_LST = 73
        const val PLF_LFO = 74

        fun parse(wd: ByteArray): Fib {
            val csw = u16(wd, 0x20)
            var p = 0x22 + csw * 2
            val cslw = u16(wd, p)
            p += 2
            val lwAt = p
            p += cslw * 4
            val cb = u16(wd, p)
            return Fib(wd, p + 2, cb, lwAt, cslw)
        }
    }
}

/** Parça tablosu girdisi: CP aralığı, akıştaki bayt konumu, 8 bitlik mi ve parça özellikleri (Prm). */
internal class Piece(val cpStart: Int, val cpEnd: Int, val fc: Int, val compressed: Boolean, val prm: Int) {
    val byteLen: Int get() = if (compressed) cpEnd - cpStart else (cpEnd - cpStart) * 2
}

/** Biçim aralığı: [start]..[end] CP, sprm listesi ve (paragraflarda) stil. */
internal class PropRange(val start: Int, val end: Int, val grpprl: ByteArray, val istd: Int)

/** Stil: sti, ad, tür (1 paragraf, 2 karakter, 3 tablo), temel stil, paragraf ve karakter sprm'leri. */
internal class DocStyle(val sti: Int, val name: String, val type: Int, val basedOn: Int, val pap: ByteArray, val chp: ByteArray)

/** Font tablosu girdisi: ad, aile (1 roman, 2 swiss, 3 modern) ve karakter kümesi (2 simge). */
internal class DocFont(val name: String, val family: Int, val charset: Int)

/** Liste düzeyi (LVL). */
internal class DocLevel(
    val start: Int,
    val nfc: Int,
    val jc: Int,
    val legal: Boolean,
    val follow: Int,
    val papx: ByteArray,
    val chpx: ByteArray,
    val text: String,
)

internal class DocList(val lsid: Int, val levels: List<DocLevel>)

/** LFO: liste ve düzey başına başlangıç geçersiz kılmaları. */
internal class DocLfo(val lsid: Int, val startAt: Map<Int, Int>, val levels: Map<Int, DocLevel>)

/**
 * Word 97-2003 ikili belgesinin ham yapıları: metin (tüm alt belgeler), parçalar, karakter ve paragraf biçim
 * aralıkları, stiller, fontlar ve listeler.
 */
internal class DocFile(val wd: ByteArray, val table: ByteArray, val data: ByteArray?) {
    val fib: Fib = Fib.parse(wd)
    val pieces: List<Piece>
    val prcs: List<ByteArray>
    val text: String
    val chp: List<PropRange>
    val pap: List<PropRange>
    val styles: Array<DocStyle?>
    val defaultFtc: Int
    val fonts: List<DocFont>
    val lists: Map<Int, DocList>
    val lfos: List<DocLfo>

    init {
        val (p, g) = readPieces()
        pieces = p
        prcs = g
        text = buildText()
        if (text.isEmpty()) throw DocFormatException(Txt.docs.noText)
        chp = readRanges(fib.pair(Fib.PLCF_BTE_CHPX), paragraph = false)
        pap = readRanges(fib.pair(Fib.PLCF_BTE_PAPX), paragraph = true)
        val st = readStyles()
        styles = st.first
        defaultFtc = st.second
        fonts = readFonts()
        lists = readLists()
        lfos = readLfos()
    }

    val mainEnd: Int get() = fib.ccpText
    val ftnStart: Int get() = fib.ccpText
    val hddStart: Int get() = ftnStart + fib.ccpFtn
    val atnStart: Int get() = hddStart + fib.ccpHdd + fib.ccpMcr
    val ednStart: Int get() = atnStart + fib.ccpAtn
    val txbxStart: Int get() = ednStart + fib.ccpEdn
    val hdrTxbxStart: Int get() = txbxStart + fib.ccpTxbx

    private fun readPieces(): Pair<List<Piece>, List<ByteArray>> {
        val (fc, lcb) = fib.pair(Fib.CLX) ?: throw DocFormatException(Txt.docs.noPieceTable)
        var pos = fc
        val end = minOf(fc + lcb, table.size)
        val grpprls = ArrayList<ByteArray>()
        while (pos < end) {
            when (u8(table, pos)) {
                1 -> {
                    val cb = i16(table, pos + 1).coerceAtLeast(0)
                    grpprls.add(table.copyOfRange(minOf(pos + 3, table.size), minOf(pos + 3 + cb, table.size)))
                    pos += 3 + cb
                }
                2 -> {
                    val size = i32(table, pos + 1)
                    val plc = pos + 5
                    if (size < 4 || plc + size > table.size) throw DocFormatException(Txt.docs.pieceTableCorrupt)
                    val n = (size - 4) / 12
                    val out = ArrayList<Piece>(n)
                    for (i in 0 until n) {
                        val cpS = i32(table, plc + 4 * i)
                        val cpE = i32(table, plc + 4 * (i + 1))
                        val pcd = plc + 4 * (n + 1) + 8 * i
                        val raw = i32(table, pcd + 2).toLong() and 0xFFFFFFFFL
                        val compressed = raw and 0x40000000L != 0L
                        val fcv = raw and 0x3FFFFFFFL
                        val byte = if (compressed) fcv / 2 else fcv
                        if (cpE < cpS || cpS < 0 || byte > Int.MAX_VALUE) continue
                        out.add(Piece(cpS, cpE, byte.toInt(), compressed, u16(table, pcd + 6)))
                    }
                    return out to grpprls
                }
                else -> throw DocFormatException(Txt.docs.pieceTableCorrupt)
            }
        }
        throw DocFormatException(Txt.docs.pieceTableNotFound)
    }

    private fun buildText(): String {
        val sb = StringBuilder()
        for (p in pieces) {
            if (p.cpStart != sb.length) {
                if (p.cpStart < sb.length) continue
                while (sb.length < p.cpStart) sb.append('\u0000')
            }
            val cps = p.cpEnd - p.cpStart
            if (cps <= 0) continue
            val avail = minOf(p.byteLen, wd.size - p.fc).coerceAtLeast(0)
            val s = if (p.compressed) decode1252(wd, p.fc, avail) else String(wd, p.fc, avail and 1.inv(), Charsets.UTF_16LE)
            sb.append(s)
            while (sb.length < p.cpEnd) sb.append('\u0000')
            if (sb.length > MAX_CHARS) break
        }
        return sb.toString()
    }

    /** 8 bitlik parça metni: Windows-1252, 0x80-0x9F aralığında Word'ün özel eşlemesiyle. */
    private fun decode1252(b: ByteArray, from: Int, len: Int): String {
        if (len <= 0) return ""
        return String(b, from, len, CP1252)
    }

    private fun readRanges(plc: Pair<Int, Int>?, paragraph: Boolean): List<PropRange> {
        plc ?: return emptyList()
        val (fc, lcb) = plc
        if (fc + lcb > table.size || lcb < 8) return emptyList()
        val n = (lcb - 4) / 8
        val sorted = pieces.sortedBy { it.fc }
        val maxEnd = IntArray(sorted.size)
        for (i in sorted.indices) maxEnd[i] = maxOf(if (i > 0) maxEnd[i - 1] else 0, sorted[i].fc + sorted[i].byteLen)
        val out = ArrayList<PropRange>()

        fun add(a: Int, b: Int, grpprl: ByteArray, istd: Int) {
            if (b <= a) return
            var lo = 0
            var hi = sorted.size
            while (lo < hi) {
                val mid = (lo + hi) ushr 1
                if (sorted[mid].fc < b) lo = mid + 1 else hi = mid
            }
            var i = lo - 1
            while (i >= 0 && maxEnd[i] > a) {
                val p = sorted[i]
                val from = maxOf(a, p.fc)
                val to = minOf(b, p.fc + p.byteLen)
                if (to > from) {
                    val cpS = p.cpStart + if (p.compressed) from - p.fc else (from - p.fc) / 2
                    val cpE = p.cpStart + if (p.compressed) to - p.fc else (to - p.fc + 1) / 2
                    out.add(PropRange(cpS, cpE, grpprl, istd))
                }
                i--
            }
        }

        for (i in 0 until n) {
            val pn = i32(table, fc + 4 * (n + 1) + 4 * i) and 0x3FFFFF
            val page = pn * 512
            if (page < 0 || page + 512 > wd.size) continue
            val count = u8(wd, page + 511)
            val bteFc = i32(table, fc + 4 * i)
            val first = i32(wd, page)
            val half = first != bteFc && first == bteFc * 2
            for (j in 0 until count) {
                var a = i32(wd, page + 4 * j)
                var b = i32(wd, page + 4 * (j + 1))
                if (half) { a /= 2; b /= 2 }
                if (paragraph) {
                    val bOffset = u8(wd, page + 4 * (count + 1) + 13 * j)
                    if (bOffset == 0) { add(a, b, ByteArray(0), 0); continue }
                    val po = page + bOffset * 2
                    if (po + 2 > page + 512) continue
                    val cb = u8(wd, po)
                    val start: Int
                    val size: Int
                    if (cb != 0) { start = po + 1; size = 2 * cb - 1 } else { start = po + 2; size = 2 * u8(wd, po + 1) }
                    if (size < 2 || start + size > page + 512) continue
                    add(a, b, wd.copyOfRange(start + 2, start + size), u16(wd, start))
                } else {
                    val off = u8(wd, page + 4 * (count + 1) + j)
                    if (off == 0) { add(a, b, ByteArray(0), 0); continue }
                    val co = page + off * 2
                    if (co + 1 > page + 512) continue
                    val cb = u8(wd, co)
                    if (co + 1 + cb > page + 512) continue
                    add(a, b, wd.copyOfRange(co + 1, co + 1 + cb), 0)
                }
            }
        }
        out.sortBy { it.start }
        return out
    }

    /** [cp]'yi kapsayan aralık. */
    fun rangeAt(ranges: List<PropRange>, cp: Int): PropRange? {
        var lo = 0
        var hi = ranges.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (ranges[mid].start <= cp) lo = mid + 1 else hi = mid
        }
        val r = ranges.getOrNull(lo - 1) ?: return null
        return if (cp < r.end) r else null
    }

    /** [cp]'den sonraki ilk aralık başı. */
    fun nextStart(ranges: List<PropRange>, cp: Int): Int? {
        var lo = 0
        var hi = ranges.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (ranges[mid].start <= cp) lo = mid + 1 else hi = mid
        }
        return ranges.getOrNull(lo)?.start
    }

    /** [cp]'nin parçasının Prm sprm'leri (hızlı kaydedilmiş belgelerde); yoksa null. */
    fun pieceSprms(cp: Int): ByteArray? {
        var lo = 0
        var hi = pieces.size
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (pieces[mid].cpStart <= cp) lo = mid + 1 else hi = mid
        }
        val p = pieces.getOrNull(lo - 1) ?: return null
        if (cp >= p.cpEnd || p.prm and 1 == 0) return null
        return prcs.getOrNull(p.prm ushr 1)
    }

    private fun readStyles(): Pair<Array<DocStyle?>, Int> {
        val (fc, lcb) = fib.pair(Fib.STSHF) ?: return emptyArray<DocStyle?>() to 0
        val end = minOf(fc + lcb, table.size)
        val cbStshi = u16(table, fc)
        val cstd = u16(table, fc + 2)
        val cbBase = u16(table, fc + 4)
        val ftcAsci = if (cbStshi >= 14) u16(table, fc + 2 + 12) else 0
        var pos = fc + 2 + cbStshi
        val out = arrayOfNulls<DocStyle>(cstd.coerceAtMost(4096))
        for (i in out.indices) {
            if (pos + 2 > end) break
            val cb = u16(table, pos)
            pos += 2
            if (cb == 0) continue
            val s = pos
            val e = minOf(pos + cb, end)
            pos += cb
            if (cbBase < 10 || s + cbBase + 4 > e) continue
            val sti = u16(table, s) and 0x0FFF
            val w1 = u16(table, s + 2)
            val sgc = w1 and 0xF
            val basedOn = (w1 shr 4) and 0x0FFF
            val cupx = u16(table, s + 4) and 0xF
            var q = s + cbBase
            val cch = u16(table, q)
            if (q + 2 + cch * 2 > e) continue
            val name = String(table, q + 2, cch * 2, Charsets.UTF_16LE)
            q += 2 + cch * 2 + 2
            var papx = ByteArray(0)
            var chpx = ByteArray(0)
            for (k in 0 until cupx) {
                if (q + 2 > e) break
                val cbUpx = u16(table, q)
                q += 2
                if (q + cbUpx > e) break
                val d = table.copyOfRange(q, q + cbUpx)
                q += cbUpx + (cbUpx and 1)
                when {
                    sgc == 1 && k == 0 -> if (d.size >= 2) papx = d.copyOfRange(2, d.size)
                    sgc == 1 && k == 1 -> chpx = d
                    sgc == 2 && k == 0 -> chpx = d
                    sgc == 3 && k == 1 -> if (d.size >= 2) papx = d.copyOfRange(2, d.size)
                    sgc == 3 && k == 2 -> chpx = d
                }
            }
            out[i] = DocStyle(sti, name, sgc, basedOn, papx, chpx)
        }
        return out to ftcAsci
    }

    private fun readFonts(): List<DocFont> {
        val (fc, lcb) = fib.pair(Fib.STTBF_FFN) ?: return emptyList()
        if (fc + 4 > table.size) return emptyList()
        val end = minOf(fc + lcb, table.size)
        val count = u16(table, fc)
        var pos = fc + 4
        val out = ArrayList<DocFont>()
        for (i in 0 until count) {
            if (pos >= end) break
            val size = u8(table, pos) + 1
            if (pos + size > end) break
            val ff = (u8(table, pos + 1) shr 4) and 0x7
            val chs = u8(table, pos + 4)
            val sb = StringBuilder()
            var q = pos + 40
            while (q + 2 <= pos + size) {
                val ch = u16(table, q)
                if (ch == 0) break
                sb.append(ch.toChar())
                q += 2
            }
            out.add(DocFont(sb.toString(), ff, chs))
            pos += size
        }
        return out
    }

    private fun readLevel(pos: Int): Pair<DocLevel, Int>? {
        if (pos + 28 > table.size) return null
        val start = i32(table, pos)
        val nfc = u8(table, pos + 4)
        val info = u8(table, pos + 5)
        val follow = u8(table, pos + 15)
        val cbChpx = u8(table, pos + 24)
        val cbPapx = u8(table, pos + 25)
        val papxAt = pos + 28
        val chpxAt = papxAt + cbPapx
        var q = chpxAt + cbChpx
        if (q + 2 > table.size) return null
        val cch = u16(table, q)
        if (q + 2 + cch * 2 > table.size) return null
        val text = String(table, q + 2, cch * 2, Charsets.UTF_16LE)
        q += 2 + cch * 2
        return DocLevel(
            start, nfc, info and 3, info and 4 != 0, follow,
            table.copyOfRange(papxAt, chpxAt), table.copyOfRange(chpxAt, chpxAt + cbChpx), text,
        ) to q
    }

    private fun readLists(): Map<Int, DocList> {
        val out = HashMap<Int, DocList>()
        val (fc, _) = fib.pair(Fib.PLF_LST) ?: return out
        if (fc + 2 > table.size) return out
        val cLst = u16(table, fc).coerceAtMost(4096)
        var pos = fc + 2
        val heads = ArrayList<Pair<Int, Boolean>>()
        for (i in 0 until cLst) {
            if (pos + 28 > table.size) return out
            heads.add(i32(table, pos) to ((u8(table, pos + 26) and 1) != 0))
            pos += 28
        }
        for ((lsid, simple) in heads) {
            val levels = ArrayList<DocLevel>()
            for (l in 0 until if (simple) 1 else 9) {
                val (lvl, next) = readLevel(pos) ?: break
                levels.add(lvl)
                pos = next
            }
            out[lsid] = DocList(lsid, levels)
        }
        return out
    }

    private fun readLfos(): List<DocLfo> {
        val (fc, lcb) = fib.pair(Fib.PLF_LFO) ?: return emptyList()
        if (fc + 4 > table.size) return emptyList()
        val end = minOf(fc + lcb, table.size)
        val count = i32(table, fc).coerceIn(0, 10_000)
        val heads = ArrayList<Pair<Int, Int>>()
        for (i in 0 until count) {
            val o = fc + 4 + 16 * i
            if (o + 16 > table.size) break
            heads.add(i32(table, o) to u8(table, o + 12))
        }
        var pos = fc + 4 + 16 * heads.size
        val out = ArrayList<DocLfo>()
        for ((lsid, clfolvl) in heads) {
            val starts = HashMap<Int, Int>()
            val levels = HashMap<Int, DocLevel>()
            if (clfolvl > 0 && pos + 4 <= end) {
                pos += 4
                for (k in 0 until clfolvl) {
                    if (pos + 8 > end) break
                    val startAt = i32(table, pos)
                    val flags = i32(table, pos + 4)
                    val ilvl = flags and 0xF
                    pos += 8
                    if (flags and 0x10 != 0) starts[ilvl] = startAt
                    if (flags and 0x20 != 0) {
                        val (lvl, next) = readLevel(pos) ?: break
                        levels[ilvl] = lvl
                        pos = next
                    }
                }
            } else if (pos + 4 <= end && clfolvl == 0) {
                pos += 4
            }
            out.add(DocLfo(lsid, starts, levels))
        }
        return out
    }

    companion object {
        const val MAX_CHARS = 4_000_000
        val CP1252: Charset = Charset.forName("windows-1252")

        /** Sprm listesindeki her sprm için [action] (sprm, işlenen başı, işlenen uzunluğu). */
        inline fun forEachSprm(g: ByteArray, action: (Int, Int, Int) -> Unit) {
            var pos = 0
            while (pos + 2 <= g.size) {
                val sprm = u16(g, pos)
                pos += 2
                val len = when (sprm shr 13) {
                    0, 1 -> 1
                    2, 4, 5 -> 2
                    3 -> 4
                    7 -> 3
                    else -> {
                        if (pos >= g.size) return
                        when {
                            sprm == 0xD608 -> if (pos + 2 > g.size) return else u16(g, pos) + 1
                            sprm == 0xC615 && u8(g, pos) == 255 -> return
                            else -> u8(g, pos) + 1
                        }
                    }
                }
                if (pos + len > g.size) return
                action(sprm, pos, len)
                pos += len
            }
        }
    }
}
