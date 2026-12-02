package com.eayd.arkive.doc.graphics

import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.FontFace
import com.eayd.arkive.doc.font.SymbolFonts
import com.eayd.arkive.doc.odf.Gradient
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.page.TextOp
import com.eayd.arkive.doc.page.VectorImage
import java.util.zip.Inflater
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * StarView meta dosyası (SVM, "VCLMTF" başlıklı): LibreOffice'in gömülü nesneler (grafik, formül, gömülü belge, OLE)
 * için yazdığı yedek resim. Çizgi, alan, yazı, resim, geçiş, tarama, saydamlık, kırpma ve eşleme kipi komutları
 * çizim listesine çevrilir; birim yüzde bir milimetredir.
 */
internal object Svm {
    fun decode(bytes: ByteArray): VectorImage? = SvmReader(SvmIn(bytes, 0, bytes.size), 0).read()
}

/** Küçük-sonlu okuma; sınır dışına taşan okuma istisna atar. */
private class SvmIn(val b: ByteArray, var pos: Int, val end: Int) {
    fun need(n: Int) {
        if (n < 0 || pos + n > end) throw IndexOutOfBoundsException()
    }

    fun u8(): Int { need(1); return b[pos++].toInt() and 0xFF }
    fun u16(): Int { need(2); val v = (b[pos].toInt() and 0xFF) or ((b[pos + 1].toInt() and 0xFF) shl 8); pos += 2; return v }
    fun s16(): Int = u16().toShort().toInt()
    fun s32(): Int { need(4); val v = (b[pos].toInt() and 0xFF) or ((b[pos + 1].toInt() and 0xFF) shl 8) or ((b[pos + 2].toInt() and 0xFF) shl 16) or ((b[pos + 3].toInt() and 0xFF) shl 24); pos += 4; return v }
    fun f64(): Double { need(8); var v = 0L; for (i in 0 until 8) v = v or ((b[pos + i].toLong() and 0xFF) shl (8 * i)); pos += 8; return java.lang.Double.longBitsToDouble(v) }
    fun bool(): Boolean = u8() != 0

    /** Sürüm uyumluluk başlığı: (sürüm, kaydın bittiği yer). */
    fun compat(): Pair<Int, Int> {
        val ver = u16()
        val len = s32()
        val e = if (len < 0 || pos.toLong() + len > end) end else pos + len
        return ver to e
    }

    /** VCL rengi: 0xTTRRGGBB, T saydamlık. */
    fun color(): Int {
        val v = s32()
        val t = (v ushr 24) and 0xFF
        return Argb.of(255 - t, (v shr 16) and 0xFF, (v shr 8) and 0xFF, v and 0xFF)
    }

    /** Eski renk kaydı: 0x8000 ise 16 bitlik kanallar, değilse adlı renk. */
    fun oldColor(): Int {
        val id = u16()
        if (id and 0x8000 != 0) {
            val r = u16() shr 8
            val g = u16() shr 8
            val bl = u16() shr 8
            return Argb.rgb(r, g, bl)
        }
        return NAMED.getOrElse(id) { Argb.BLACK }
    }

    fun polygon(): IntArray {
        val n = u16()
        need(n * 8)
        val out = IntArray(n * 2)
        for (i in 0 until n * 2) out[i] = s32()
        return out
    }

    fun polyPolygon(): MutableList<Pair<IntArray, ByteArray?>> {
        val n = u16()
        val out = ArrayList<Pair<IntArray, ByteArray?>>()
        repeat(n) { out.add(polygon() to null) }
        return out
    }

    /** Polygon::Read: uyumluluk başlığı, noktalar ve isteğe bağlı eğri bayrakları. */
    fun polygonEx(): Pair<IntArray, ByteArray?> {
        val (_, e) = compat()
        val pts = polygon()
        val has = bool()
        var flags: ByteArray? = null
        if (has) {
            val n = pts.size / 2
            need(n)
            flags = b.copyOfRange(pos, pos + n)
            pos += n
        }
        pos = e
        return pts to flags
    }

    fun bytes8(): String { val n = u16(); need(n); val s = String(b, pos, n, Charsets.ISO_8859_1); pos += n; return s }
    fun utf16(): String { val n = u16(); need(n * 2); val s = String(b, pos, n * 2, Charsets.UTF_16LE); pos += n * 2; return s }

    /** Yazı kümesine göre: Unicode ise 32 bit uzunluklu UTF-16, değilse 16 bit uzunluklu bayt dizisi. */
    fun uniOrByte(charset: Int): String {
        if (charset == 0xFFFF) {
            val n = s32()
            need(n * 2)
            val s = String(b, pos, n * 2, Charsets.UTF_16LE)
            pos += n * 2
            return s
        }
        val n = u16()
        need(n)
        val cs = if (charset == 76) Charsets.UTF_8 else Charsets.ISO_8859_1
        val s = String(b, pos, n, cs)
        pos += n
        return s
    }

    companion object {
        val NAMED = intArrayOf(
            Argb.BLACK, Argb.rgb(0, 0, 0x80), Argb.rgb(0, 0x80, 0), Argb.rgb(0, 0x80, 0x80), Argb.rgb(0x80, 0, 0),
            Argb.rgb(0x80, 0, 0x80), Argb.rgb(0x80, 0x80, 0), Argb.rgb(0x80, 0x80, 0x80), Argb.rgb(0xC0, 0xC0, 0xC0),
            Argb.rgb(0, 0, 0xFF), Argb.rgb(0, 0xFF, 0), Argb.rgb(0, 0xFF, 0xFF), Argb.rgb(0xFF, 0, 0), Argb.rgb(0xFF, 0, 0xFF),
            Argb.rgb(0xFF, 0xFF, 0), Argb.WHITE,
        )
    }
}

/** Eşleme kipi: birim çarpanı (yüzde bir milimetreye), başlangıç ve ölçek. */
private data class SvmMap(val unit: Double, val ox: Double, val oy: Double, val sx: Double, val sy: Double)

private data class SvmFont(
    val name: String = "Liberation Sans",
    val height: Int = 0,
    val charset: Int = 0,
    val weight: Int = 5,
    val italic: Boolean = false,
    val underline: Int = 0,
    val strike: Int = 0,
    val orientation: Int = 0,
    val outline: Boolean = false,
)

private class SvmState(
    var line: Int? = Argb.BLACK,
    var fill: Int? = Argb.WHITE,
    var text: Int = Argb.BLACK,
    var textFill: Int? = null,
    var align: Int = 0,
    var font: SvmFont = SvmFont(),
    var map: SvmMap,
    var clip: List<PathData> = emptyList(),
    var rop: Int = 0,
) {
    fun copy() = SvmState(line, fill, text, textFill, align, font, map, clip, rop)
}

private class SvmReader(private val inp: SvmIn, private val depth: Int) {
    private val out = ArrayList<Op>()
    private var pending = ArrayList<Op>()
    private var pendingClip: List<PathData> = emptyList()
    private lateinit var st: SvmState
    private val stack = ArrayList<Pair<Int, SvmState>>()
    private var width = 0.0
    private var height = 0.0

    fun read(): VectorImage? {
        if (depth > 4) return null
        if (inp.end - inp.pos < 6 || String(inp.b, inp.pos, 6, Charsets.ISO_8859_1) != "VCLMTF") return null
        inp.pos += 6
        val (_, headEnd) = inp.compat()
        inp.s32()
        val pref = mapMode(null) ?: SvmMap(1.0, 0.0, 0.0, 1.0, 1.0)
        val pw = inp.s32()
        val ph = inp.s32()
        val count = inp.s32()
        inp.pos = headEnd
        st = SvmState(map = pref)
        width = abs(pw * pref.sx * pref.unit)
        height = abs(ph * pref.sy * pref.unit)
        var i = 0
        while (i < count && i < 400_000 && inp.pos + 8 <= inp.end) {
            val type = inp.u16()
            val (ver, e) = inp.compat()
            try {
                action(type, ver, e)
            } catch (ex: RuntimeException) {
                Unit
            }
            inp.pos = e
            i++
        }
        flush()
        if (width <= 0.0 || height <= 0.0) return null
        return VectorImage(width.toFloat(), height.toFloat(), Group(out, clip = PathData.rect(0f, 0f, width.toFloat(), height.toFloat())))
    }

    /** readMapMode; [current] göreli kip (MapRelative) için. Yalın kipte başlangıç ve ölçek yok sayılır. */
    private fun mapMode(current: SvmMap?): SvmMap? {
        val (_, e) = inp.compat()
        val unit = inp.s16()
        val ox = inp.s32()
        val oy = inp.s32()
        val sxn = inp.s32(); val sxd = inp.s32()
        val syn = inp.s32(); val syd = inp.s32()
        val simple = inp.bool()
        inp.pos = e
        if (unit < 0 || unit > 13) return null
        val sx = if (simple || sxd == 0) 1.0 else sxn.toDouble() / sxd
        val sy = if (simple || syd == 0) 1.0 else syn.toDouble() / syd
        if (sx == 0.0 || sy == 0.0 || abs(sx) > 1e5 || abs(sy) > 1e5) return null
        val o = if (simple) 0.0 to 0.0 else ox.toDouble() to oy.toDouble()
        if (unit == 13) {
            val c = current ?: return null
            return SvmMap(c.unit, c.ox + o.first, c.oy + o.second, c.sx * sx, c.sy * sy)
        }
        return SvmMap(UNITS[unit], o.first, o.second, sx, sy)
    }

    private fun x(v: Number): Float = ((v.toDouble() + st.map.ox) * st.map.sx * st.map.unit).toFloat()
    private fun y(v: Number): Float = ((v.toDouble() + st.map.oy) * st.map.sy * st.map.unit).toFloat()
    private fun lw(v: Number): Float = abs(v.toDouble() * st.map.sx * st.map.unit).toFloat()
    private fun lh(v: Number): Float = abs(v.toDouble() * st.map.sy * st.map.unit).toFloat()

    private fun emit(op: Op) {
        if (st.rop != 0) return
        if (st.clip !== pendingClip) {
            flush()
            pendingClip = st.clip
        }
        pending.add(op)
    }

    private fun flush() {
        if (pending.isEmpty()) return
        var ops: List<Op> = pending
        for (c in pendingClip.asReversed()) ops = listOf(Group(ops, clip = c))
        out.addAll(ops)
        pending = ArrayList()
    }

    private fun rect(): Box? {
        val l = inp.s32(); val t = inp.s32(); val r = inp.s32(); val b = inp.s32()
        if (r == EMPTY || b == EMPTY) return null
        val x0 = x(l); val y0 = y(t); val x1 = x(r); val y1 = y(b)
        return Box(min(x0, x1), min(y0, y1), max(x0, x1), max(y0, y1))
    }

    private fun path(pts: IntArray, flags: ByteArray?, closed: Boolean, b: PathBuilder = PathBuilder()): PathBuilder {
        val n = pts.size / 2
        if (n == 0) return b
        b.moveTo(x(pts[0]), y(pts[1]))
        var i = 1
        while (i < n) {
            if (flags != null && flags[i].toInt() == 2 && i + 2 < n && flags[i + 1].toInt() == 2) {
                b.cubicTo(x(pts[2 * i]), y(pts[2 * i + 1]), x(pts[2 * i + 2]), y(pts[2 * i + 3]), x(pts[2 * i + 4]), y(pts[2 * i + 5]))
                i += 3
            } else {
                b.lineTo(x(pts[2 * i]), y(pts[2 * i + 1]))
                i++
            }
        }
        if (closed) b.close()
        return b
    }

    private fun hairline(): Float = (26.5 * 1.0).toFloat()

    private fun lineStroke(): Stroke? = st.line?.let { Stroke(hairline(), it, null, LineCap.Butt, LineJoin.Round) }

    /** LineInfo: biçim (0 yok, 1 düz, 2 kesik), kalınlık, kesik/nokta düzeni, birleşim, uç. */
    private fun lineInfo(): Stroke? {
        val (ver, e) = inp.compat()
        val style = inp.u16()
        var w = inp.s32().toDouble()
        var dashCount = 0; var dashLen = 0.0; var dotCount = 0; var dotLen = 0.0; var dist = 0.0
        var join = 3
        var cap = 0
        if (ver >= 2) {
            dashCount = inp.u16(); dashLen = inp.s32().toDouble()
            dotCount = inp.u16(); dotLen = inp.s32().toDouble()
            dist = inp.s32().toDouble()
        }
        if (ver >= 3) join = inp.u16()
        if (ver >= 4) cap = inp.u16()
        if (ver >= 5) { w = inp.f64(); dashLen = inp.f64(); dotLen = inp.f64(); dist = inp.f64() }
        inp.pos = e
        val color = st.line ?: return null
        if (style == 0) return null
        val width = if (w <= 0.0) hairline() else lw(w)
        val dash = if (style == 2) {
            val d = ArrayList<Float>()
            repeat(dashCount.coerceIn(0, 20)) { d.add(max(lw(dashLen), 1f)); d.add(max(lw(dist), 1f)) }
            repeat(dotCount.coerceIn(0, 20)) { d.add(max(lw(dotLen), 1f)); d.add(max(lw(dist), 1f)) }
            if (d.isEmpty()) null else d.toFloatArray()
        } else null
        val j = when (join) { 1 -> LineJoin.Bevel; 2 -> LineJoin.Miter; else -> LineJoin.Round }
        val c = when (cap) { 1 -> LineCap.Round; 2 -> LineCap.Square; else -> LineCap.Butt }
        return Stroke(width, color, dash, c, j)
    }

    private fun shape(p: PathData, fill: Boolean = true, stroke: Stroke? = lineStroke()) {
        val f = if (fill) st.fill?.let { SolidFill(it) } else null
        if (f == null && stroke == null) return
        emit(ShapeOp(p, f, stroke))
    }

    private fun action(type: Int, ver: Int, e: Int) {
        when (type) {
            100 -> { val px = inp.s32(); val py = inp.s32(); val c = inp.color(); emit(ShapeOp(PathData.rect(x(px), y(py), hairline(), hairline()), SolidFill(c))) }
            101 -> { val px = inp.s32(); val py = inp.s32(); st.line?.let { emit(ShapeOp(PathData.rect(x(px), y(py), hairline(), hairline()), SolidFill(it))) } }
            102 -> {
                val x0 = inp.s32(); val y0 = inp.s32(); val x1 = inp.s32(); val y1 = inp.s32()
                val s = if (ver >= 2) lineInfo() else lineStroke()
                if (s != null) emit(ShapeOp(PathData.line(x(x0), y(y0), x(x1), y(y1)), null, s))
            }
            103 -> rect()?.let { shape(PathData.rect(it)) }
            104 -> {
                val r = rect() ?: return
                val rx = lw(inp.s32()); val ry = lh(inp.s32())
                shape(if (rx > 0f && ry > 0f) PathBuilder().roundRect(r.left, r.top, r.right, r.bottom, min(rx, r.width / 2), min(ry, r.height / 2)).build() else PathData.rect(r))
            }
            105 -> rect()?.let { shape(PathData.ellipse(it)) }
            106, 107, 108 -> {
                val r = rect() ?: return
                val sx = x(inp.s32()); val sy = y(inp.s32()); val ex = x(inp.s32()); val ey = y(inp.s32())
                shape(arc(r, sx, sy, ex, ey, type), fill = type != 106)
            }
            109 -> {
                var poly = inp.polygon() to (null as ByteArray?)
                val s = if (ver >= 2) lineInfo() else lineStroke()
                if (ver >= 3 && inp.bool()) poly = inp.polygonEx()
                if (s != null && poly.first.size >= 4) emit(ShapeOp(path(poly.first, poly.second, false).build(), null, s))
            }
            110 -> {
                var poly = inp.polygon() to (null as ByteArray?)
                if (ver >= 2 && inp.bool()) poly = inp.polygonEx()
                if (poly.first.size >= 4) shape(path(poly.first, poly.second, true).build())
            }
            111 -> polyPolygon(ver)?.let { shape(it) }
            112 -> {
                val px = inp.s32(); val py = inp.s32()
                var s = inp.uniOrByte(st.font.charset)
                var idx = inp.u16(); var len = inp.u16()
                if (ver >= 2) s = inp.utf16()
                idx = idx.coerceIn(0, s.length); len = len.coerceIn(0, s.length - idx)
                text(px, py, s.substring(idx, idx + len), null)
            }
            113 -> {
                val px = inp.s32(); val py = inp.s32()
                var s = inp.uniOrByte(st.font.charset)
                var idx = inp.u16(); var len = inp.u16()
                val n = inp.s32()
                var last: Int? = null
                if (n in 1..len) {
                    inp.need(n * 4)
                    for (k in 0 until n) { val v = inp.s32(); if (k == n - 1) last = v }
                }
                if (ver >= 2) s = inp.utf16()
                idx = idx.coerceIn(0, s.length); len = len.coerceIn(0, s.length - idx)
                text(px, py, s.substring(idx, idx + len), last?.takeIf { n == len && it > 0 }?.let { lw(it) })
            }
            114 -> {
                val px = inp.s32(); val py = inp.s32()
                var s = inp.uniOrByte(st.font.charset)
                val w = inp.s32()
                var idx = inp.u16(); var len = inp.u16()
                if (ver >= 2) s = inp.utf16()
                idx = idx.coerceIn(0, s.length); len = len.coerceIn(0, s.length - idx)
                text(px, py, s.substring(idx, idx + len), if (w > 0) lw(w) else null)
            }
            115 -> {
                val r = rect() ?: return
                var s = inp.uniOrByte(st.font.charset)
                val flags = inp.u16()
                if (ver >= 2) s = inp.utf16()
                textRect(r, s, flags)
            }
            146 -> {
                val px = inp.s32(); val py = inp.s32()
                val w = inp.s32()
                val strike = inp.s32(); val under = inp.s32()
                textLine(px, py, lw(max(0, w)), strike, under)
            }
            116 -> { val img = dib(false) ?: return; val px = inp.s32(); val py = inp.s32(); bitmap(img, px, py, null, null, null) }
            117 -> { val img = dib(false) ?: return; val px = inp.s32(); val py = inp.s32(); val w = inp.s32(); val h = inp.s32(); bitmap(img, px, py, w, h, null) }
            118 -> {
                val img = dib(false) ?: return
                val px = inp.s32(); val py = inp.s32(); val w = inp.s32(); val h = inp.s32()
                val src = IntArray(4) { inp.s32() }
                bitmap(img, px, py, w, h, src)
            }
            119 -> { val img = dib(true) ?: return; val px = inp.s32(); val py = inp.s32(); bitmap(img, px, py, null, null, null) }
            120 -> { val img = dib(true) ?: return; val px = inp.s32(); val py = inp.s32(); val w = inp.s32(); val h = inp.s32(); bitmap(img, px, py, w, h, null) }
            121 -> {
                val img = dib(true) ?: return
                val px = inp.s32(); val py = inp.s32(); val w = inp.s32(); val h = inp.s32()
                val src = IntArray(4) { inp.s32() }
                bitmap(img, px, py, w, h, src)
            }
            125 -> {
                val r = rect() ?: return
                gradient(PathData.rect(r), r)
            }
            148 -> {
                val p = polyPolygon(1) ?: return
                gradient(p, p.bounds)
            }
            126 -> {
                val p = polyPolygon(1) ?: return
                hatch(p)
            }
            142 -> {
                val p = polyPolygon(1) ?: return
                val t = inp.u16().coerceIn(0, 100)
                val a = 1f - t / 100f
                val f = st.fill?.let { SolidFill(Argb.withAlpha(it, Argb.alpha(it) / 255f * a)) }
                val s = st.line?.let { Stroke(hairline(), Argb.withAlpha(it, Argb.alpha(it) / 255f * a)) }
                if (f != null || s != null) emit(ShapeOp(p, f, s))
            }
            147 -> floatTransparent()
            143 -> eps()
            128 -> {
                val region = region()
                val clip = inp.bool()
                st.clip = if (clip && region != null) listOf(region) else emptyList()
            }
            129 -> rect()?.let { st.clip = st.clip + PathData.rect(it) }
            130 -> region()?.let { st.clip = st.clip + it }
            131 -> {
                val dx = lw(inp.s32()) * (if (st.map.sx < 0) -1f else 1f)
                val dy = lh(inp.s32()) * (if (st.map.sy < 0) -1f else 1f)
                st.clip = st.clip.map { it.transform(Affine.translate(dx, dy)) }
            }
            132 -> { val c = inp.color(); st.line = if (inp.bool()) c else null }
            133 -> { val c = inp.color(); st.fill = if (inp.bool()) c else null }
            134 -> st.text = inp.color()
            135 -> { val c = inp.color(); st.textFill = if (inp.bool()) c else null }
            136 -> st.align = inp.u16()
            137 -> mapMode(st.map)?.let { st.map = it }
            138 -> font()
            139 -> stack.add(inp.u16() to st.copy())
            140 -> pop()
            141 -> st.rop = inp.u16()
        }
        if (inp.pos > e) inp.pos = e
    }

    private fun pop() {
        val (flags, saved) = stack.removeLastOrNull() ?: return
        if (flags and 0x0001 != 0) st.line = saved.line
        if (flags and 0x0002 != 0) st.fill = saved.fill
        if (flags and 0x0004 != 0) st.font = saved.font
        if (flags and 0x0008 != 0) st.text = saved.text
        if (flags and 0x0010 != 0) st.map = saved.map
        if (flags and 0x0020 != 0) st.clip = saved.clip
        if (flags and 0x0040 != 0) st.rop = saved.rop
        if (flags and 0x0080 != 0) st.textFill = saved.textFill
        if (flags and 0x0100 != 0) st.align = saved.align
    }

    private fun polyPolygon(ver: Int): PathData? {
        val polys = inp.polyPolygon()
        if (ver >= 2) {
            val n = inp.u16()
            repeat(n) {
                val index = inp.u16()
                val p = inp.polygonEx()
                if (index < polys.size) polys[index] = p
            }
        }
        val b = PathBuilder()
        for ((pts, flags) in polys) if (pts.size >= 4) path(pts, flags, true, b)
        val d = b.build()
        return if (d.verbs.isEmpty()) null else PathData(d.verbs, d.coords, true)
    }

    /** Yay, dilim ve kiriş: başlangıç ve bitiş noktalarının merkezden açıları; saat yönünün tersine. */
    private fun arc(r: Box, sx: Float, sy: Float, ex: Float, ey: Float, kind: Int): PathData {
        val cx = (r.left + r.right) / 2; val cy = (r.top + r.bottom) / 2
        val rx = r.width / 2; val ry = r.height / 2
        if (rx <= 0f || ry <= 0f) return PathData.line(sx, sy, ex, ey)
        val a0 = Math.toDegrees(atan2(((sy - cy) / ry).toDouble(), ((sx - cx) / rx).toDouble())).toFloat()
        val a1 = Math.toDegrees(atan2(((ey - cy) / ry).toDouble(), ((ex - cx) / rx).toDouble())).toFloat()
        var sweep = a1 - a0
        while (sweep >= 0f) sweep -= 360f
        if (sweep < -360f) sweep += 360f
        val b = PathBuilder()
        if (kind == 107) b.moveTo(cx, cy)
        b.arc(cx, cy, rx, ry, a0, sweep, connect = kind == 107)
        if (kind != 106) b.close()
        return b.build()
    }

    private fun font() {
        val (_, e) = inp.compat()
        val name = inp.bytes8()
        inp.bytes8()
        inp.s32()
        val h = inp.s32()
        val charset = inp.u16()
        inp.u16(); inp.u16()
        val weight = inp.u16()
        val underline = inp.u16()
        val strike = inp.u16()
        val italic = inp.u16()
        inp.u16(); inp.u16()
        val orientation = inp.s16()
        inp.bool()
        val outline = inp.bool()
        inp.pos = e
        st.font = SvmFont(name.ifEmpty { "Liberation Sans" }, abs(h), charset, weight, italic == 1 || italic == 2, underline, strike, orientation, outline)
    }

    private fun face(f: SvmFont): FontFace = FontBook.current.resolve(f.name, f.weight >= 7, f.italic)

    /** Yazı: hiza (üst, taban çizgisi, alt), döndürme (onda bir derece, saat yönünün tersine), genişlik verilmişse sığdırma. */
    private fun text(px: Int, py: Int, raw: String, width: Float?) {
        if (raw.isEmpty()) return
        val f = st.font
        val str = if (f.charset == 2 || SymbolFonts.isSymbolFont(f.name)) SymbolFonts.map(if (f.charset == 2) "Symbol" else f.name, raw) else raw
        if (str.isBlank()) return
        val face = face(f)
        val size = if (f.height > 0) lh(f.height) else 12f * 2540f / 72f
        if (size <= 0.01f) return
        val measured = face.measure(str) * size
        val w = width ?: measured
        val spacing = if (width != null && str.length > 1) ((width - measured) / str.length).coerceIn(-size * 0.3f, size) else 0f
        val baseY = when (st.align) { 0 -> face.ascent * size; 2 -> -face.descent * size; else -> 0f }
        val ops = ArrayList<Op>()
        st.textFill?.let { ops.add(ShapeOp(PathData.rect(0f, baseY - face.ascent * size, w, (face.ascent + face.descent) * size), SolidFill(it))) }
        ops.add(TextOp(0f, baseY, str, face, size, st.text, w, spacing))
        decorations(ops, face, size, 0f, baseY, w, f.strike, f.underline)
        val angle = f.orientation / 10f
        val t = Affine.translate(x(px), y(py)).concat(if (angle != 0f) Affine.rotate(-angle) else Affine.IDENTITY)
        emit(Group(ops, t))
    }

    private fun decorations(ops: MutableList<Op>, face: FontFace, size: Float, x0: Float, base: Float, w: Float, strike: Int, under: Int) {
        if (under in 1..18 && under != 4) ops.add(ShapeOp(PathData.rect(x0, base + face.underlinePosition * size, w, max(face.underlineThickness * size, 5f)), SolidFill(st.text)))
        if (strike == 1 || strike == 2 || strike == 4) ops.add(ShapeOp(PathData.rect(x0, base - face.strikePosition * size, w, max(face.strikeThickness * size, 5f)), SolidFill(st.text)))
    }

    private fun textLine(px: Int, py: Int, w: Float, strike: Int, under: Int) {
        if (w <= 0f) return
        val face = face(st.font)
        val size = lh(st.font.height.coerceAtLeast(1))
        val ops = ArrayList<Op>()
        decorations(ops, face, size, 0f, 0f, w, strike, under)
        if (ops.isNotEmpty()) emit(Group(ops, Affine.translate(x(px), y(py))))
    }

    /** Kutudaki yazı: satırlara bölünür; yatay (sol/orta/sağ) ve dikey (üst/orta/alt) hiza bayraklarına göre. */
    private fun textRect(r: Box, s: String, flags: Int) {
        val lines = s.split('\n', '\r').filter { it.isNotEmpty() }
        if (lines.isEmpty()) return
        val f = st.font
        val face = face(f)
        val size = lh(f.height.coerceAtLeast(1))
        val lineH = (face.ascent + face.descent) * size * 1.15f
        val total = lineH * lines.size
        var top = when {
            flags and 0x200 != 0 -> r.bottom - total
            flags and 0x100 != 0 -> r.top + (r.height - total) / 2
            else -> r.top
        }
        val ops = ArrayList<Op>()
        for (line in lines) {
            val w = face.measure(line) * size
            val lx = when {
                flags and 0x40 != 0 -> r.right - w
                flags and 0x20 != 0 -> r.left + (r.width - w) / 2
                else -> r.left
            }
            ops.add(TextOp(lx, top + face.ascent * size, line, face, size, st.text, w))
            top += lineH
        }
        emit(Group(ops, clip = PathData.rect(r)))
    }

    /** DIB (dosya başlıklı, gerekirse zlib ile sıkıştırılmış); [ex] ise ardından saydamlık maskesi. */
    private fun dib(ex: Boolean): ImageRef? {
        val img = dibOnce() ?: return null
        if (!ex) return img
        val save = inp.pos
        try {
            if (inp.end - inp.pos < 9) return img
            val m1 = inp.s32(); val m2 = inp.s32()
            if (m1 != 0x25091962 || m2 != 0xACB20201.toInt()) { inp.pos = save; return img }
            when (inp.u8()) {
                2 -> {
                    val mask = dibOnce() ?: return img
                    return combine(img, mask)
                }
                1 -> {
                    val key = inp.oldColor()
                    val px = img.pixels ?: return img
                    val out = IntArray(px.pixels.size) { k -> val c = px.pixels[k]; if ((c and 0xFFFFFF) == (key and 0xFFFFFF)) 0 else c }
                    return ImageRef.ofPixels(ArgbImage(px.width, px.height, out))
                }
            }
        } catch (e: RuntimeException) {
            inp.pos = save
        }
        return img
    }

    private fun combine(img: ImageRef, mask: ImageRef): ImageRef {
        val p = img.pixels ?: return img
        val m = mask.pixels ?: return img
        if (m.width != p.width || m.height != p.height) return img
        val out = IntArray(p.pixels.size) { k ->
            val a = 255 - (Argb.red(m.pixels[k]) + Argb.green(m.pixels[k]) + Argb.blue(m.pixels[k])) / 3
            (p.pixels[k] and 0xFFFFFF) or (a shl 24)
        }
        return ImageRef.ofPixels(ArgbImage(p.width, p.height, out))
    }

    private fun dibOnce(): ImageRef? {
        val start = inp.pos
        val b = inp.b
        if (inp.end - start < 14 + 40 || b[start] != 'B'.code.toByte() || b[start + 1] != 'M'.code.toByte()) return null
        inp.pos = start + 2
        val fileSize = inp.s32()
        inp.s32()
        val offBits = inp.s32()
        val info = start + 14
        inp.pos = info
        val hs = inp.s32()
        if (hs < 12 || hs > 124 || info + hs > inp.end) return null
        val bitCount: Int
        val compression: Int
        val height: Int
        val widthPx: Int
        var colorsUsed = 0
        var sizeImage = 0
        if (hs == 12) {
            widthPx = inp.u16(); height = inp.u16(); inp.u16(); bitCount = inp.u16(); compression = 0
        } else {
            widthPx = inp.s32(); height = inp.s32(); inp.u16(); bitCount = inp.u16(); compression = inp.s32()
            sizeImage = inp.s32(); inp.s32(); inp.s32(); colorsUsed = inp.s32()
        }
        if (widthPx <= 0 || widthPx > 20000 || abs(height) > 20000) return null
        val headerEnd = info + hs
        if (compression == ZCOMPRESS) {
            inp.pos = headerEnd
            val coded = inp.s32()
            val uncoded = inp.s32()
            val real = inp.s32()
            if (coded < 0 || uncoded < 0 || uncoded > 200_000_000) return null
            val dataStart = inp.pos
            val n = min(coded, inp.end - dataStart)
            val decoded = ByteArray(uncoded)
            val inf = Inflater()
            try {
                inf.setInput(b, dataStart, n)
                var got = 0
                while (got < uncoded && !inf.finished()) {
                    val k = inf.inflate(decoded, got, uncoded - got)
                    if (k == 0 && (inf.needsInput() || inf.needsDictionary())) break
                    got += k
                }
            } catch (e: java.util.zip.DataFormatException) {
                return null
            } finally {
                inf.end()
            }
            inp.pos = dataStart + n
            val plain = ByteArray(hs + uncoded)
            System.arraycopy(b, info, plain, 0, hs)
            plain[16] = (real and 0xFF).toByte(); plain[17] = ((real shr 8) and 0xFF).toByte()
            plain[18] = ((real shr 16) and 0xFF).toByte(); plain[19] = ((real shr 24) and 0xFF).toByte()
            System.arraycopy(decoded, 0, plain, hs, uncoded)
            return Dib.toImage(plain, 0)
        }
        val palette = if (bitCount <= 8) (if (colorsUsed > 0) colorsUsed else 1 shl bitCount) * (if (hs == 12) 3 else 4) else if (compression == 3 && hs == 40) 12 else 0
        val stride = ((widthPx * bitCount + 31) / 32) * 4
        val bitsStart = if (offBits >= 14 + hs && start + offBits < inp.end) start + offBits else headerEnd + palette
        val dataSize = if ((compression == 1 || compression == 2) && sizeImage > 0) sizeImage else stride * abs(height)
        val end = if (dataSize > 0) min(inp.end, bitsStart + dataSize) else min(inp.end, start + fileSize.coerceAtLeast(14))
        inp.pos = end
        return Dib.toImage(b, info, bitsStart)
    }

    /** Resim: hedef kutusu (verilmezse 96 dpi doğal boyut); [src] kaynak kesimi (piksel). */
    private fun bitmap(img: ImageRef, px: Int, py: Int, w: Int?, h: Int?, src: IntArray?) {
        val info = img.info
        val x0 = x(px); val y0 = y(py)
        val bw = if (w != null) lw(w) else info.width * 26.46f
        val bh = if (h != null) lh(h) else info.height * 26.46f
        if (bw <= 0f || bh <= 0f) return
        val crop = if (src != null && info.width > 0 && info.height > 0) {
            Box(
                src[0].toFloat() / info.width, src[1].toFloat() / info.height,
                1f - (src[0] + src[2]).toFloat() / info.width, 1f - (src[1] + src[3]).toFloat() / info.height,
            )
        } else null
        emit(ImageOp(img, Box(min(x0, x0 + bw), min(y0, y0 + bh), max(x0, x0 + bw), max(y0, y0 + bh)), crop))
    }

    /** readGradient: biçim, başlangıç/bitiş renkleri, açı, kenar payı, merkez, yoğunluklar. */
    private fun readGradient(): Pair<Gradient, Pair<Int, Int>> {
        val (_, e) = inp.compat()
        val style = inp.u16()
        val c0 = inp.oldColor()
        val c1 = inp.oldColor()
        val angle = inp.u16()
        val border = inp.u16()
        val ox = inp.u16(); val oy = inp.u16()
        val i0 = inp.u16(); val i1 = inp.u16()
        inp.u16()
        inp.pos = e
        fun intensity(c: Int, i: Int): Int {
            val k = (i.coerceIn(0, 100)) / 100f
            return Argb.of(255, (Argb.red(c) * k).toInt(), (Argb.green(c) * k).toInt(), (Argb.blue(c) * k).toInt())
        }
        val name = when (style) { 1 -> "axial"; 2 -> "radial"; 3 -> "ellipsoid"; 4 -> "square"; 5 -> "rectangular"; else -> "linear" }
        val g = Gradient(name, intArrayOf(intensity(c0, i0), intensity(c1, i1)), floatArrayOf(0f, 1f), (angle % 3600) / 10f, border.coerceIn(0, 100) / 100f, ox.coerceIn(0, 100) / 100f, oy.coerceIn(0, 100) / 100f)
        return g to (c0 to c1)
    }

    private fun gradient(p: PathData, box: Box) {
        val (g, _) = readGradient()
        val ops = ArrayList<Op>()
        g.render(p, box, g.colors, ops)
        for (op in ops) emit(op)
    }

    /** Tarama: tek, çift ya da üçlü çizgiler; aralık mantıksal birimde, açı onda bir derece. */
    private fun hatch(p: PathData) {
        val (_, e) = inp.compat()
        val style = inp.u16()
        val color = inp.oldColor()
        val dist = max(lw(inp.s32()), 10f)
        val angle = inp.s16() / 10f
        inp.pos = e
        val box = p.bounds
        val cx = (box.left + box.right) / 2; val cy = (box.top + box.bottom) / 2
        val reach = sqrt(box.width * box.width + box.height * box.height) / 2 + dist
        val angles = when (style) { 1 -> listOf(angle, angle + 90f); 2 -> listOf(angle, angle + 90f, angle + 45f); else -> listOf(angle) }
        val b = PathBuilder()
        var count = 0
        for (a in angles) {
            val r = Math.toRadians(a.toDouble())
            val dx = cos(r).toFloat(); val dy = -sin(r).toFloat()
            var k = -reach
            while (k <= reach && count < 4000) {
                val px = cx - dy * k; val py = cy + dx * k
                b.moveTo(px - dx * reach, py - dy * reach).lineTo(px + dx * reach, py + dy * reach)
                k += dist
                count++
            }
        }
        emit(Group(listOf(ShapeOp(b.build(), null, Stroke(hairline(), color))), clip = p))
    }

    /** Bölge: bantlar (dikdörtgenler) ya da çokgen. */
    private fun region(): PathData? {
        val (ver, e) = inp.compat()
        inp.u16()
        val type = inp.u16()
        if (type == 0 || type == 1) { inp.pos = e; return if (type == 1) PathData.rect(0f, 0f, 0f, 0f) else null }
        val b = PathBuilder()
        var top = 0; var bottom = 0
        var any = false
        var tag = inp.u16()
        var guard = 0
        while (tag != 2 && guard++ < 100_000) {
            val v0 = inp.s32(); val v1 = inp.s32()
            if (tag == 0) { top = v0; bottom = v1 } else {
                val l = x(v0); val r = x(v1 + 1); val t = y(top); val bt = y(bottom + 1)
                b.rect(min(l, r), min(t, bt), max(l, r), max(t, bt))
                any = true
            }
            tag = inp.u16()
        }
        var result: PathData? = if (any) b.build() else null
        if (ver >= 2 && inp.pos < e && inp.bool()) {
            val polys = inp.polyPolygon()
            val pb = PathBuilder()
            for ((pts, _) in polys) if (pts.size >= 4) path(pts, null, true, pb)
            val d = pb.build()
            if (d.verbs.isNotEmpty()) result = d
        }
        inp.pos = e
        return result
    }

    /** İç içe meta dosyası: okunduktan sonra [place] hedef kutuyu ve saydamlığı verir. */
    private fun nested(place: () -> Pair<Box, Float>?) {
        val sub = SvmReader(SvmIn(inp.b, inp.pos, inp.end), depth + 1)
        val img = sub.read()
        inp.pos = sub.inp.pos.coerceAtLeast(inp.pos)
        val (target, alpha) = place() ?: return
        if (img == null || img.width <= 0f || img.height <= 0f) return
        val t = Affine.translate(target.left, target.top).concat(Affine(a = target.width / img.width, d = target.height / img.height))
        emit(Group(listOf(img.content), t, alpha = alpha.coerceIn(0f, 1f)))
    }

    /** Geçişli saydamlık: iç meta dosyası, geçişin ortalama gri düzeyi kadar saydam (beyaz tam saydam). */
    private fun floatTransparent() {
        nested {
            val px = inp.s32(); val py = inp.s32(); val w = inp.s32(); val h = inp.s32()
            val (_, colors) = readGradient()
            val gray = (Argb.red(colors.first) + Argb.red(colors.second)) / 2f
            Box(x(px), y(py), x(px) + lw(w), y(py) + lh(h)) to (1f - gray / 255f)
        }
    }

    private fun eps() {
        val (_, e) = inp.compat()
        inp.u16()
        val size = inp.s32()
        inp.s32()
        inp.pos = e
        inp.pos += size.coerceIn(0, inp.end - inp.pos)
        val px = inp.s32(); val py = inp.s32(); val w = inp.s32(); val h = inp.s32()
        val box = Box(x(px), y(py), x(px) + lw(w), y(py) + lh(h))
        nested { box to 1f }
    }

    companion object {
        const val EMPTY = -32767
        const val ZCOMPRESS = 0x01004453
        val UNITS = doubleArrayOf(
            1.0, 10.0, 100.0, 1000.0, 2.54, 25.4, 254.0, 2540.0, 2540.0 / 72.0, 2540.0 / 1440.0, 2540.0 / 96.0, 2540.0 / 96.0, 2540.0 / 96.0, 1.0,
        )
    }
}
