package com.eayd.arkive.doc.escher

import com.eayd.arkive.doc.graphics.Dib
import com.eayd.arkive.doc.page.ImageFormat
import com.eayd.arkive.doc.page.ImageRef
import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/**
 * OfficeArt (Escher) kaydı: eski Word, PowerPoint ve Excel dosyalarındaki çizimlerin ortak biçimi. [start] gövdenin
 * başı, [length] uzunluğu; kapsayıcıların çocukları ilk istekte ayrıştırılır.
 */
class ERecord internal constructor(
    val buf: ByteArray,
    val ver: Int,
    val inst: Int,
    val type: Int,
    val start: Int,
    val length: Int,
) {
    val end: Int get() = start + length
    val isContainer: Boolean get() = ver == 0xF

    val children: List<ERecord> by lazy(LazyThreadSafetyMode.NONE) {
        if (isContainer) Escher.records(buf, start, end) else emptyList()
    }

    fun child(type: Int): ERecord? = children.firstOrNull { it.type == type }

    fun childrenOf(type: Int): List<ERecord> = children.filter { it.type == type }

    /** Alt ağaçta ilk [type] kaydı. */
    fun find(type: Int, depth: Int = 0): ERecord? {
        if (depth > 12) return null
        for (c in children) {
            if (c.type == type) return c
            if (c.isContainer) c.find(type, depth + 1)?.let { return it }
        }
        return null
    }

    fun u8(o: Int): Int = if (start + o < buf.size) buf[start + o].toInt() and 0xFF else 0
    fun u16(o: Int): Int = u8(o) or (u8(o + 1) shl 8)
    fun i16(o: Int): Int = u16(o).toShort().toInt()
    fun i32(o: Int): Int = u16(o) or (u16(o + 2) shl 16)
}

/** Kayıt türleri ve ayrıştırma. */
object Escher {
    const val DGG_CONTAINER = 0xF000
    const val BSTORE_CONTAINER = 0xF001
    const val DG_CONTAINER = 0xF002
    const val SPGR_CONTAINER = 0xF003
    const val SP_CONTAINER = 0xF004
    const val FBSE = 0xF007
    const val FSPGR = 0xF009
    const val FSP = 0xF00A
    const val FOPT = 0xF00B
    const val CLIENT_TEXTBOX = 0xF00D
    const val CHILD_ANCHOR = 0xF00F
    const val CLIENT_ANCHOR = 0xF010
    const val CLIENT_DATA = 0xF011
    const val SECONDARY_FOPT = 0xF121
    const val TERTIARY_FOPT = 0xF122

    /** [from]..[to] aralığındaki kayıtlar; bozuk uzunlukta durur. */
    fun records(buf: ByteArray, from: Int, to: Int): List<ERecord> {
        val out = ArrayList<ERecord>()
        var pos = from
        val limit = minOf(to, buf.size)
        while (pos + 8 <= limit) {
            val r = record(buf, pos, limit) ?: break
            out.add(r)
            if (r.end <= pos) break
            pos = r.end
        }
        return out
    }

    /** [at] konumundaki tek kayıt. */
    fun record(buf: ByteArray, at: Int, limit: Int = buf.size): ERecord? {
        if (at < 0 || at + 8 > minOf(limit, buf.size)) return null
        val verInst = u16(buf, at)
        val type = u16(buf, at + 2)
        val len = u32(buf, at + 4)
        if (type < 0xF000 || type > 0xFFFF) return null
        val avail = minOf(limit, buf.size) - (at + 8)
        val length = if (len < 0 || len > avail) avail else len
        return ERecord(buf, verInst and 0xF, verInst ushr 4, type, at + 8, length)
    }

    internal fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
    internal fun u32(b: ByteArray, o: Int): Int = u16(b, o) or (u16(b, o + 2) shl 16)
}

/**
 * Şekil özellikleri (OfficeArtFOPT): basit değerler ve karmaşık (dizi, metin) veriler. Mantıksal özellikler dörtlü
 * kümeler halinde saklanır: alt 16 bit değer, üst 16 bit "kullan" bitleri.
 */
class EProps(private val values: Map<Int, Int>, private val complex: Map<Int, ByteArray>) {

    operator fun get(pid: Int): Int? = values[pid]

    fun has(pid: Int): Boolean = values.containsKey(pid)

    fun complex(pid: Int): ByteArray? = complex[pid]

    /** 16.16 sabit noktalı sayı. */
    fun fixed(pid: Int): Float? = values[pid]?.let { it / 65536f }

    /** Mantıksal küme [setPid] içindeki [bit]; "kullan" biti kapalıysa null. Eski yazıcılar "kullan" bitlerini hiç yazmaz. */
    fun flag(setPid: Int, bit: Int): Boolean? {
        val v = values[setPid] ?: return null
        val use = v ushr 16
        if (use != 0 && use and (1 shl bit) == 0) return null
        return v and (1 shl bit) != 0
    }

    fun string(pid: Int): String? {
        val b = complex[pid] ?: return null
        val s = String(b, 0, b.size and 1.inv(), Charsets.UTF_16LE)
        val z = s.indexOf('\u0000')
        return if (z >= 0) s.substring(0, z) else s
    }

    /** Bu özelliklerin üstüne [over] yazılmış hali (PowerPoint ana slayt kalıtımı için). */
    fun overriddenBy(over: EProps): EProps {
        val merged = HashMap(values)
        for ((pid, v) in over.values) {
            val old = merged[pid]
            merged[pid] = if (old != null && pid and 0x3F == 0x3F) merge(old, v) else v
        }
        return EProps(merged, complex + over.complex)
    }

    companion object {
        val EMPTY = EProps(emptyMap(), emptyMap())

        /** Mantıksal küme birleştirme: yalnızca yeni değerin "kullan" bitleri açık olan bitler değişir. */
        private fun merge(old: Int, new: Int): Int {
            val use = new ushr 16
            if (use == 0) return new
            return (old and (use or (use shl 16)).inv()) or new
        }

        /** Şekil kapsayıcısının birincil, ikincil ve üçüncül özellik kayıtları birlikte. */
        fun of(sp: ERecord?): EProps {
            sp ?: return EMPTY
            val values = HashMap<Int, Int>()
            val complex = HashMap<Int, ByteArray>()
            for (t in intArrayOf(Escher.FOPT, Escher.SECONDARY_FOPT, Escher.TERTIARY_FOPT)) {
                for (r in sp.childrenOf(t)) read(r, values, complex)
            }
            return EProps(values, complex)
        }

        /**
         * Dizi özelliğinin (IMsoArray) gerçek uzunluğu: bazı yazıcılar 6 baytlık dizi başlığını uzunluğa katmaz;
         * öğelerin boyu tam uzunluğa eşitse başlık eklenir.
         */
        private fun arraySize(r: ERecord, at: Int, op: Int): Int? {
            if (at + 6 > r.end) return null
            val n = Escher.u16(r.buf, at)
            val alloc = Escher.u16(r.buf, at + 2)
            val cb = Escher.u16(r.buf, at + 4)
            val elem = if (cb == 0xFFF0) 4 else cb
            if (elem !in setOf(2, 4, 8, 12, 16) || n > alloc && alloc != 0) return null
            return if (n * elem == op) op + 6 else null
        }

        fun read(r: ERecord, values: MutableMap<Int, Int>, complex: MutableMap<Int, ByteArray>) {
            val n = r.inst
            var data = r.start + 6 * n
            for (i in 0 until n) {
                if (6 * i + 6 > r.length) break
                val id = r.u16(6 * i)
                val op = r.i32(6 * i + 2)
                val pid = id and 0x3FFF
                val old = values[pid]
                values[pid] = if (old != null && pid and 0x3F == 0x3F) merge(old, op) else op
                if (id and 0x8000 != 0 && op > 0) {
                    val size = arraySize(r, data, op) ?: op
                    val len = minOf(size, r.end - data).coerceAtLeast(0)
                    if (len > 0) complex[pid] = r.buf.copyOfRange(data, data + len)
                    data += size
                }
            }
        }
    }
}

/** OfficeArt resimleri (BLIP): JPEG, PNG, DIB, TIFF, EMF, WMF. */
object Blips {

    /** [at] konumundaki BLIP kaydını resme çevirir. */
    fun decode(buf: ByteArray, at: Int, limit: Int = buf.size): ImageRef? {
        val r = Escher.record(buf, at, limit) ?: return null
        return decode(r)
    }

    fun decode(r: ERecord): ImageRef? {
        val twoUids = r.inst and 1 == 1
        val uids = if (twoUids) 32 else 16
        return try {
            when (r.type) {
                0xF01A, 0xF01B, 0xF01C -> metafile(r, uids)
                0xF01D, 0xF02A, 0xF01E, 0xF029 -> {
                    val from = r.start + uids + 1
                    if (from >= r.end) null else ImageRef(r.buf.copyOfRange(from, r.end))
                }
                0xF01F -> {
                    val from = r.start + uids + 1
                    if (from >= r.end) null else Dib.toImage(r.buf.copyOfRange(from, r.end))
                }
                else -> null
            }
        } catch (e: RuntimeException) {
            null
        }
    }

    private fun metafile(r: ERecord, uids: Int): ImageRef? {
        if (r.type == 0xF01C) return null
        val h = r.start + uids
        if (h + 34 > r.end) return null
        val size = Escher.u32(r.buf, h)
        val saved = Escher.u32(r.buf, h + 28)
        val compression = r.buf[h + 32].toInt() and 0xFF
        val from = h + 34
        val len = minOf(saved, r.end - from).coerceAtLeast(0)
        if (len <= 0) return null
        val raw = r.buf.copyOfRange(from, from + len)
        val bytes = if (compression == 0) inflate(raw, size.coerceIn(0, MAX_METAFILE)) ?: return null else raw
        val format = if (r.type == 0xF01A) ImageFormat.EMF else ImageFormat.WMF
        return ImageRef(bytes, format)
    }

    private fun inflate(data: ByteArray, expected: Int): ByteArray? {
        val inf = Inflater()
        return try {
            inf.setInput(data)
            val out = ByteArrayOutputStream(if (expected > 0) expected else data.size * 3)
            val buf = ByteArray(16 * 1024)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                out.write(buf, 0, n)
                if (out.size() > MAX_METAFILE) return null
            }
            out.toByteArray()
        } catch (e: java.util.zip.DataFormatException) {
            null
        } finally {
            inf.end()
        }
    }

    /** FBSE kaydının resmi: kaydın içinde ya da [delay] akışında foDelay konumunda. */
    fun fromFbse(fbse: ERecord, delay: ByteArray?): ImageRef? {
        if (fbse.length < 36) return null
        val size = fbse.i32(20)
        val foDelay = fbse.i32(28)
        val cbName = fbse.u8(33)
        val embedded = fbse.start + 36 + cbName
        if (embedded + 8 <= fbse.end) decode(fbse.buf, embedded, fbse.end)?.let { return it }
        if (delay != null && size > 0 && foDelay >= 0 && foDelay + 8 <= delay.size) {
            return decode(delay, foDelay, minOf(delay.size, foDelay + size + 8))
        }
        return null
    }

    private const val MAX_METAFILE = 32 * 1024 * 1024
}
