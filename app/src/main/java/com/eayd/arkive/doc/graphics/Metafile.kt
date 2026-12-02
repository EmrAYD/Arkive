package com.eayd.arkive.doc.graphics

import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.ImageFormat
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.VectorImage
import java.nio.charset.Charset
import kotlin.math.abs
import kotlin.math.max

/** Vektör resimleri çizim listesine çevirir. */
object VectorImages {
    fun decode(bytes: ByteArray, format: ImageFormat): VectorImage? = try {
        when (format) {
            ImageFormat.SVG -> Svg.decode(bytes)
            ImageFormat.WMF -> WmfReader(bytes).read()
            ImageFormat.EMF -> EmfReader(bytes).read()
            ImageFormat.SVM -> Svm.decode(bytes)
            else -> null
        }
    } catch (e: Exception) {
        null
    } catch (e: StackOverflowError) {
        null
    }
}

private class Bytes(val b: ByteArray) {
    fun u8(i: Int) = b[i].toInt() and 0xFF
    fun u16(i: Int) = u8(i) or (u8(i + 1) shl 8)
    fun s16(i: Int) = u16(i).toShort().toInt()
    fun s32(i: Int) = u16(i) or (u16(i + 2) shl 16)
    fun f32(i: Int) = java.lang.Float.intBitsToFloat(s32(i))
    fun utf16(i: Int, chars: Int): String {
        val n = max(0, minOf(chars, (b.size - i) / 2))
        return String(b, i, n * 2, Charsets.UTF_16LE)
    }
}

private fun charsetOf(cs: Int): Charset {
    val name = when (cs) {
        128 -> "Shift_JIS"; 129 -> "MS949"; 134 -> "GBK"; 136 -> "Big5"; 161 -> "windows-1253"; 162 -> "windows-1254"
        163 -> "windows-1258"; 177 -> "windows-1255"; 178 -> "windows-1256"; 186 -> "windows-1257"; 204 -> "windows-1251"
        222 -> "x-windows-874"; 238 -> "windows-1250"; 255 -> "IBM437"; 77 -> "x-MacRoman"
        else -> "windows-1252"
    }
    return try { Charset.forName(name) } catch (e: Exception) { Charsets.ISO_8859_1 }
}

/** Windows Metafile (16 bit). */
private class WmfReader(bytes: ByteArray) {
    private val r = Bytes(bytes)
    private val b = bytes

    fun read(): VectorImage? {
        var pos = 0
        var frame: Box? = null
        var inch = 1440
        if (r.s32(0) == 0x9AC6CDD7.toInt()) {
            val l = r.s16(6); val t = r.s16(8); val rr = r.s16(10); val bb = r.s16(12)
            inch = r.u16(14).takeIf { it > 0 } ?: 1440
            frame = Box(minOf(l, rr).toFloat(), minOf(t, bb).toFloat(), maxOf(l, rr).toFloat(), maxOf(t, bb).toFloat())
            pos = 22
        }
        val headerWords = r.u16(pos + 2)
        if (headerWords != 9) return null
        val records = pos + headerWords * 2
        if (frame == null || frame.isEmpty) frame = scanWindow(records) ?: return null
        val scale = 72f / inch
        val output = Affine(a = scale, d = scale, e = -frame.left * scale, f = -frame.top * scale)
        val gdi = GdiCanvas(output, devicePxPerMm = inch / 25.4f, wmf = true)
        gdi.wmfFrame = frame
        gdi.dc.winOrgX = frame.left.toDouble(); gdi.dc.winOrgY = frame.top.toDouble()
        gdi.dc.winExtX = frame.width.toDouble(); gdi.dc.winExtY = frame.height.toDouble()
        play(gdi, records)
        return VectorImage(frame.width * scale, frame.height * scale, gdi.result())
    }

    private fun scanWindow(start: Int): Box? {
        var p = start
        var ox = 0f; var oy = 0f; var ex = 0f; var ey = 0f
        while (p + 6 <= b.size) {
            val size = r.s32(p)
            val fn = r.u16(p + 4)
            if (size < 3 || fn == 0) break
            when (fn) {
                0x020B -> { oy = r.s16(p + 6).toFloat(); ox = r.s16(p + 8).toFloat() }
                0x020C -> { ey = r.s16(p + 6).toFloat(); ex = r.s16(p + 8).toFloat() }
            }
            p += size * 2
        }
        if (ex == 0f || ey == 0f) return null
        return Box(minOf(ox, ox + ex), minOf(oy, oy + ey), maxOf(ox, ox + ex), maxOf(oy, oy + ey))
    }

    private fun addObject(gdi: GdiCanvas, obj: Any) {
        var i = 0
        while (gdi.objects.containsKey(i)) i++
        gdi.objects[i] = obj
    }

    private fun play(gdi: GdiCanvas, start: Int) {
        var p = start
        var guard = 0
        while (p + 6 <= b.size && guard++ < 2_000_000) {
            val size = r.s32(p)
            val fn = r.u16(p + 4)
            if (fn == 0 || size < 3) break
            val a = p + 6
            val end = p + size * 2
            if (end > b.size) break
            try {
                record(gdi, fn, a, end)
            } catch (e: IndexOutOfBoundsException) {
            }
            p = end
        }
    }

    private fun points(at: Int, count: Int): DoubleArray {
        val out = DoubleArray(count * 2)
        for (i in 0 until count) {
            out[i * 2] = r.s16(at + i * 4).toDouble()
            out[i * 2 + 1] = r.s16(at + i * 4 + 2).toDouble()
        }
        return out
    }

    private fun record(gdi: GdiCanvas, fn: Int, a: Int, end: Int) {
        val dc = gdi.dc
        fun w(i: Int) = r.s16(a + i * 2).toDouble()
        when (fn) {
            0x020B -> { dc.winOrgY = w(0); dc.winOrgX = w(1); dc.windowSet = true; gdi.invalidate() }
            0x020C -> { dc.winExtY = w(0).takeIf { it != 0.0 } ?: 1.0; dc.winExtX = w(1).takeIf { it != 0.0 } ?: 1.0; dc.windowSet = true; gdi.invalidate() }
            0x020D -> { dc.vpOrgY = w(0); dc.vpOrgX = w(1); gdi.invalidate() }
            0x020E -> { dc.vpExtY = w(0).takeIf { it != 0.0 } ?: 1.0; dc.vpExtX = w(1).takeIf { it != 0.0 } ?: 1.0; dc.viewportSet = true; gdi.invalidate() }
            0x020F -> { dc.winOrgY += w(0); dc.winOrgX += w(1); gdi.invalidate() }
            0x0211 -> { dc.vpOrgY += w(0); dc.vpOrgX += w(1); gdi.invalidate() }
            0x0410 -> if (w(0) != 0.0 && w(2) != 0.0) {
                dc.winExtY = dc.winExtY * w(1) / w(0); dc.winExtX = dc.winExtX * w(3) / w(2); gdi.invalidate()
            }
            0x0412 -> if (w(0) != 0.0 && w(2) != 0.0) {
                dc.vpExtY = dc.vpExtY * w(1) / w(0); dc.vpExtX = dc.vpExtX * w(3) / w(2); dc.viewportSet = true; gdi.invalidate()
            }
            0x0103 -> { dc.mapMode = w(0).toInt(); gdi.invalidate() }
            0x0102 -> dc.bkMode = w(0).toInt()
            0x0201 -> dc.bkColor = GdiCanvas.colorRef(r.s32(a))
            0x0209 -> dc.textColor = GdiCanvas.colorRef(r.s32(a))
            0x012E -> dc.textAlign = r.u16(a)
            0x0106 -> dc.fillMode = w(0).toInt()
            0x001E -> gdi.save()
            0x0127 -> gdi.restore(w(0).toInt())
            0x02FA -> addObject(gdi, GdiCanvas.Pen(r.u16(a), abs(w(1)).toFloat(), GdiCanvas.colorRef(r.s32(a + 6))))
            0x02FC -> addObject(gdi, GdiCanvas.Brush(r.u16(a), GdiCanvas.colorRef(r.s32(a + 2)), r.u16(a + 6)))
            0x0142 -> {
                val mono = if (r.u16(a) == 3) intArrayOf(dc.textColor, dc.bkColor) else null
                val img = Dib.toImage(b, a + 4, mono = mono)
                addObject(gdi, GdiCanvas.Brush(if (img != null) 5 else 0, Argb.rgb(192, 192, 192), 0, img))
            }
            0x01F9 -> addObject(gdi, GdiCanvas.Brush(0, Argb.rgb(160, 160, 160)))
            0x00F7, 0x06FF -> addObject(gdi, Any())
            0x02FB -> {
                val face = String(b, a + 18, minOf(32, end - (a + 18)), charsetOf(r.u8(a + 13))).substringBefore('\u0000')
                addObject(gdi, GdiCanvas.Font(r.s16(a), r.s16(a + 2), r.s16(a + 4), r.s16(a + 8), r.u8(a + 10) != 0, r.u8(a + 11) != 0, r.u8(a + 12) != 0, r.u8(a + 13), face))
            }
            0x01F0 -> gdi.objects.remove(r.u16(a))
            0x012D -> {
                when (val o = gdi.objects[r.u16(a)]) {
                    is GdiCanvas.Pen -> dc.pen = o
                    is GdiCanvas.Brush -> dc.brush = o
                    is GdiCanvas.Font -> dc.font = o
                }
            }
            0x0214 -> { dc.posY = w(0); dc.posX = w(1) }
            0x0213 -> {
                val y = w(0); val x = w(1)
                gdi.draw(gdi.polyPath(doubleArrayOf(dc.posX, dc.posY, x, y), false).build(), fill = false, stroke = true)
                dc.posX = x; dc.posY = y
            }
            0x0324, 0x0325 -> {
                val n = r.u16(a)
                val pts = points(a + 2, n)
                val closed = fn == 0x0324
                gdi.draw(gdi.polyPath(pts, closed).build(), fill = closed, stroke = true)
            }
            0x0538 -> {
                val polys = r.u16(a)
                val counts = IntArray(polys) { r.u16(a + 2 + it * 2) }
                var at = a + 2 + polys * 2
                val pb = PathBuilder()
                for (c in counts) { gdi.polyPath(points(at, c), true, pb); at += c * 4 }
                gdi.draw(pb.build(), fill = true, stroke = true)
            }
            0x041B -> gdi.draw(gdi.box(w(3), w(2), w(1), w(0)), fill = true, stroke = true)
            0x0418 -> gdi.draw(gdi.ellipse(w(3), w(2), w(1), w(0)), fill = true, stroke = true)
            0x061C -> gdi.draw(gdi.roundRect(w(5), w(4), w(3), w(2), w(1), w(0)), fill = true, stroke = true)
            0x0817, 0x081A, 0x0830 -> {
                val kind = when (fn) { 0x0817 -> 0; 0x0830 -> 1; else -> 2 }
                gdi.draw(gdi.arc(w(7), w(6), w(5), w(4), w(3), w(2), w(1), w(0), kind), fill = kind != 0, stroke = true)
            }
            0x0521 -> {
                val len = r.u16(a)
                val text = String(b, a + 2, minOf(len, end - a - 2), charsetOf(dc.font.charset))
                val tp = a + 2 + ((len + 1) / 2) * 2
                gdi.text(r.s16(tp + 2).toDouble(), r.s16(tp).toDouble(), text, null, null, null)
            }
            0x0A32 -> {
                val y = w(0); val x = w(1)
                val len = r.u16(a + 4)
                val opts = r.u16(a + 6)
                var at = a + 8
                var rect: DoubleArray? = null
                if (opts and 0x6 != 0) {
                    rect = doubleArrayOf(r.s16(at).toDouble(), r.s16(at + 2).toDouble(), r.s16(at + 4).toDouble(), r.s16(at + 6).toDouble())
                    at += 8
                }
                val text = String(b, at, minOf(len, end - at).coerceAtLeast(0), charsetOf(dc.font.charset))
                val dxAt = at + ((len + 1) / 2) * 2
                val dx = if (dxAt + len * 2 <= end) IntArray(len) { r.s16(dxAt + it * 2) } else null
                gdi.text(x, y, text, dx, rect?.takeIf { opts and 2 != 0 }, rect?.takeIf { opts and 4 != 0 })
            }
            0x0416 -> gdi.intersectClip(gdi.box(w(3), w(2), w(1), w(0)))
            0x0415 -> gdi.excludeClip(gdi.box(w(3), w(2), w(1), w(0)), Box(-1e5f, -1e5f, 1e5f, 1e5f))
            0x012C -> gdi.setClip(emptyList())
            0x061D -> gdi.patBlt(w(5), w(4), w(3), w(2), r.s32(a))
            0x0940, 0x0B41, 0x0F43, 0x0922, 0x0B23 -> blit(gdi, fn, a, end, (end - a + 6) / 2)
        }
    }

    private fun blit(gdi: GdiCanvas, fn: Int, a: Int, end: Int, words: Int) {
        fun w(i: Int) = r.s16(a + i * 2).toDouble()
        val rop = r.s32(a)
        val noBitmap = words == (fn shr 8) + 3
        when (fn) {
            0x0F43 -> {
                val sh = w(3); val sw = w(4); val sy = w(5); val sx = w(6)
                val dh = w(7); val dw = w(8); val dy = w(9); val dx = w(10)
                val img = Dib.toImage(b, a + 22) ?: return
                drawBlit(gdi, img, rop, dx, dy, dw, dh, sx, sy, sw, sh)
            }
            0x0B41, 0x0B23 -> {
                if (noBitmap) { gdi.patBlt(w(10), w(9), w(8), w(7), rop); return }
                if (fn == 0x0B23) return
                val sh = w(2); val sw = w(3); val sy = w(4); val sx = w(5)
                val dh = w(6); val dw = w(7); val dy = w(8); val dx = w(9)
                val img = Dib.toImage(b, a + 20) ?: return
                drawBlit(gdi, img, rop, dx, dy, dw, dh, sx, sy, sw, sh)
            }
            0x0940, 0x0922 -> {
                if (noBitmap) { gdi.patBlt(w(8), w(7), w(6), w(5), rop); return }
                if (fn == 0x0922) return
                val sy = w(2); val sx = w(3); val dh = w(4); val dw = w(5); val dy = w(6); val dx = w(7)
                val img = Dib.toImage(b, a + 16) ?: return
                drawBlit(gdi, img, rop, dx, dy, dw, dh, sx, sy, dw, dh)
            }
        }
    }

    private fun drawBlit(gdi: GdiCanvas, img: ImageRef, rop: Int, dx: Double, dy: Double, dw: Double, dh: Double, sx: Double, sy: Double, sw: Double, sh: Double) {
        gdi.blit(img, rop, dx, dy, dw, dh, cropOf(img, sx, sy, sw, sh))
    }
}

private fun cropOf(img: ImageRef, sx: Double, sy: Double, sw: Double, sh: Double): Box? {
    val iw = img.info.width.toDouble()
    val ih = img.info.height.toDouble()
    if (iw <= 0 || ih <= 0 || sw <= 0 || sh <= 0) return null
    if (sx <= 0 && sy <= 0 && sw >= iw && sh >= ih) return null
    return Box(
        (sx / iw).toFloat().coerceIn(0f, 1f), (sy / ih).toFloat().coerceIn(0f, 1f),
        (1 - (sx + sw) / iw).toFloat().coerceIn(0f, 1f), (1 - (sy + sh) / ih).toFloat().coerceIn(0f, 1f),
    )
}

/** Enhanced Metafile (32 bit). EMF+ kayıtları atlanır; Office dosyalarındaki eş GDI kayıtları çizilir. */
private class EmfReader(bytes: ByteArray) {
    private val r = Bytes(bytes)
    private val b = bytes

    fun read(): VectorImage? {
        if (r.s32(0) != 1) return null
        val headerSize = r.s32(4)
        val bl = r.s32(8); val bt = r.s32(12); val br = r.s32(16); val bb = r.s32(20)
        val fl = r.s32(24); val ft = r.s32(28); val fr = r.s32(32); val fb = r.s32(36)
        val devX = r.s32(72).takeIf { it > 0 } ?: 1024
        val devY = r.s32(76).takeIf { it > 0 } ?: 768
        val mmX = r.s32(80).takeIf { it > 0 } ?: 320
        val mmY = r.s32(84).takeIf { it > 0 } ?: 240
        val pxPerMmX = devX.toFloat() / mmX
        val pxPerMmY = devY.toFloat() / mmY
        var frame = Box(fl / 100f * pxPerMmX, ft / 100f * pxPerMmY, fr / 100f * pxPerMmX, fb / 100f * pxPerMmY)
        if (frame.isEmpty) frame = Box(bl.toFloat(), bt.toFloat(), (br + 1).toFloat(), (bb + 1).toFloat())
        if (frame.isEmpty) return null
        val sx = 72f / 25.4f / pxPerMmX
        val sy = 72f / 25.4f / pxPerMmY
        val output = Affine(a = sx, d = sy, e = -frame.left * sx, f = -frame.top * sy)
        val gdi = GdiCanvas(output, devicePxPerMm = (pxPerMmX + pxPerMmY) / 2, wmf = false)
        var p = headerSize.coerceAtLeast(88)
        var guard = 0
        while (p + 8 <= b.size && guard++ < 5_000_000) {
            val type = r.s32(p)
            val size = r.s32(p + 4)
            if (size < 8 || p + size > b.size) break
            if (type == 14) break
            try {
                record(gdi, type, p, size)
            } catch (e: IndexOutOfBoundsException) {
            }
            p += size
        }
        return VectorImage(frame.width * sx, frame.height * sy, gdi.result())
    }

    private fun pts32(at: Int, n: Int): DoubleArray = DoubleArray(n * 2) { r.s32(at + it * 4).toDouble() }
    private fun pts16(at: Int, n: Int): DoubleArray = DoubleArray(n * 2) { r.s16(at + it * 2).toDouble() }

    private fun record(gdi: GdiCanvas, type: Int, p: Int, size: Int) {
        val dc = gdi.dc
        val a = p + 8
        fun i(k: Int) = r.s32(a + k * 4)
        fun d(k: Int) = r.s32(a + k * 4).toDouble()
        when (type) {
            2, 3, 4, 5, 6, 85, 86, 87, 88, 89 -> {
                val n = i(4)
                val wide = type <= 6
                val pts = if (wide) pts32(a + 20, n) else pts16(a + 20, n)
                when (type) {
                    2, 85 -> gdi.draw(gdi.bezierPath(pts, true).build(), fill = false, stroke = true)
                    3, 86 -> gdi.draw(gdi.polyPath(pts, true).build(), fill = true, stroke = true)
                    4, 87 -> gdi.draw(gdi.polyPath(pts, false).build(), fill = false, stroke = true)
                    5, 88 -> {
                        val open = gdi.path
                        val pb = open ?: PathBuilder()
                        if (pb.isEmpty) pb.moveTo(gdi.x(dc.posX, dc.posY), gdi.y(dc.posX, dc.posY))
                        gdi.bezierPath(pts, false, pb)
                        if (open == null) gdi.draw(pb.build(), fill = false, stroke = true)
                        if (pts.size >= 2) { dc.posX = pts[pts.size - 2]; dc.posY = pts[pts.size - 1] }
                    }
                    else -> {
                        val all = doubleArrayOf(dc.posX, dc.posY) + pts
                        val open = gdi.path
                        if (open != null) {
                            if (open.isEmpty) open.moveTo(gdi.x(dc.posX, dc.posY), gdi.y(dc.posX, dc.posY))
                            var k = 0
                            while (k + 1 < pts.size) { open.lineTo(gdi.x(pts[k], pts[k + 1]), gdi.y(pts[k], pts[k + 1])); k += 2 }
                        } else {
                            gdi.draw(gdi.polyPath(all, false).build(), fill = false, stroke = true)
                        }
                        if (pts.size >= 2) { dc.posX = pts[pts.size - 2]; dc.posY = pts[pts.size - 1] }
                    }
                }
            }
            7, 8, 90, 91 -> {
                val polys = i(4)
                val total = i(5)
                val counts = IntArray(polys) { r.s32(a + 24 + it * 4) }
                val wide = type <= 8
                var at = a + 24 + polys * 4
                val closed = type == 8 || type == 91
                val pb = PathBuilder()
                for (c in counts) {
                    if (c <= 0 || c > total) continue
                    val pts = if (wide) pts32(at, c) else pts16(at, c)
                    gdi.polyPath(pts, closed, pb)
                    at += c * (if (wide) 8 else 4)
                }
                gdi.draw(pb.build(), fill = closed, stroke = true)
            }
            9 -> { dc.winExtX = d(0).takeIf { it != 0.0 } ?: 1.0; dc.winExtY = d(1).takeIf { it != 0.0 } ?: 1.0; gdi.invalidate() }
            10 -> { dc.winOrgX = d(0); dc.winOrgY = d(1); gdi.invalidate() }
            11 -> { dc.vpExtX = d(0).takeIf { it != 0.0 } ?: 1.0; dc.vpExtY = d(1).takeIf { it != 0.0 } ?: 1.0; gdi.invalidate() }
            12 -> { dc.vpOrgX = d(0); dc.vpOrgY = d(1); gdi.invalidate() }
            17 -> { dc.mapMode = i(0); gdi.invalidate() }
            18 -> dc.bkMode = i(0)
            19 -> dc.fillMode = i(0)
            22 -> dc.textAlign = i(0)
            24 -> dc.textColor = GdiCanvas.colorRef(i(0))
            25 -> dc.bkColor = GdiCanvas.colorRef(i(0))
            26 -> Unit
            27 -> {
                dc.posX = d(0); dc.posY = d(1)
                gdi.path?.moveTo(gdi.x(dc.posX, dc.posY), gdi.y(dc.posX, dc.posY))
            }
            29 -> gdi.excludeClip(gdi.box(d(0), d(1), d(2), d(3)), Box(-1e5f, -1e5f, 1e5f, 1e5f))
            30 -> gdi.intersectClip(gdi.box(d(0), d(1), d(2), d(3)))
            31 -> if (d(1) != 0.0 && d(3) != 0.0) { dc.vpExtX = dc.vpExtX * d(0) / d(1); dc.vpExtY = dc.vpExtY * d(2) / d(3); gdi.invalidate() }
            32 -> if (d(1) != 0.0 && d(3) != 0.0) { dc.winExtX = dc.winExtX * d(0) / d(1); dc.winExtY = dc.winExtY * d(2) / d(3); gdi.invalidate() }
            33 -> gdi.save()
            34 -> gdi.restore(i(0))
            35 -> { dc.world = xform(a); gdi.invalidate() }
            36 -> {
                val x = xform(a)
                dc.world = when (i(6)) {
                    1 -> Affine.IDENTITY
                    2 -> dc.world.concat(x)
                    3 -> x.concat(dc.world)
                    4 -> x
                    else -> dc.world
                }
                gdi.invalidate()
            }
            37 -> {
                val h = i(0)
                val o = if (h < 0) GdiCanvas.stock(h and 0x7FFFFFFF) else gdi.objects[h]
                when (o) {
                    is GdiCanvas.Pen -> dc.pen = o
                    is GdiCanvas.Brush -> dc.brush = o
                    is GdiCanvas.Font -> dc.font = o
                }
            }
            38 -> gdi.objects[i(0)] = GdiCanvas.Pen(i(1), abs(i(2)).toFloat(), GdiCanvas.colorRef(i(4)))
            39 -> gdi.objects[i(0)] = GdiCanvas.Brush(i(1), GdiCanvas.colorRef(i(2)), i(3))
            40 -> gdi.objects.remove(i(0))
            41 -> {
                val cx = d(0); val cy = d(1); val rad = r.s32(a + 8).toLong().and(0xFFFFFFFFL).toDouble()
                val start = r.f32(a + 12).toDouble(); val sweep = r.f32(a + 16).toDouble()
                val pb = PathBuilder().moveTo(dc.posX.toFloat(), dc.posY.toFloat())
                pb.arc(cx.toFloat(), cy.toFloat(), rad.toFloat(), rad.toFloat(), (-start).toFloat(), (-sweep).toFloat(), connect = true)
                dc.posX = pb.x.toDouble(); dc.posY = pb.y.toDouble()
                gdi.draw(pb.build().transform(gdi.transform), fill = false, stroke = true)
            }
            42 -> gdi.draw(gdi.ellipse(d(0), d(1), d(2), d(3)), fill = true, stroke = true)
            43 -> gdi.draw(gdi.box(d(0), d(1), d(2), d(3)), fill = true, stroke = true)
            44 -> gdi.draw(gdi.roundRect(d(0), d(1), d(2), d(3), d(4), d(5)), fill = true, stroke = true)
            45, 46, 47, 55 -> {
                val kind = when (type) { 46 -> 1; 47 -> 2; else -> 0 }
                val path = gdi.arc(d(0), d(1), d(2), d(3), d(4), d(5), d(6), d(7), kind, lineToStart = type == 55)
                gdi.draw(path, fill = kind != 0, stroke = true)
            }
            54 -> {
                val x = d(0); val y = d(1)
                val open = gdi.path
                if (open != null) {
                    if (open.isEmpty) open.moveTo(gdi.x(dc.posX, dc.posY), gdi.y(dc.posX, dc.posY))
                    open.lineTo(gdi.x(x, y), gdi.y(x, y))
                } else {
                    gdi.draw(gdi.polyPath(doubleArrayOf(dc.posX, dc.posY, x, y), false).build(), fill = false, stroke = true)
                }
                dc.posX = x; dc.posY = y
            }
            57 -> dc.clockwise = i(0) == 2
            58 -> dc.miter = i(0).let { v -> if (v in 1..1000) v.toFloat() else r.f32(a).takeIf { it in 1f..1000f } ?: 10f }
            59 -> gdi.path = PathBuilder()
            60 -> { gdi.finishedPath = gdi.path?.build(); gdi.path = null }
            61 -> gdi.path?.close()
            62, 63, 64 -> {
                val path = gdi.finishedPath ?: gdi.path?.build() ?: return
                gdi.path = null
                gdi.draw(path, fill = type != 64, stroke = type != 62)
                gdi.finishedPath = null
            }
            67 -> {
                val path = gdi.finishedPath ?: return
                when (i(0)) {
                    5 -> gdi.setClip(listOf(path))
                    else -> gdi.intersectClip(path)
                }
                gdi.finishedPath = null
            }
            68 -> { gdi.path = null; gdi.finishedPath = null }
            71, 74 -> {
                val brushIndex = if (type == 71) i(5) else -1
                val rgnAt = if (type == 71) a + 24 else a + 20
                val region = region(rgnAt) ?: return
                val brush = if (brushIndex >= 0) (gdi.objects[brushIndex] as? GdiCanvas.Brush ?: GdiCanvas.stock(brushIndex and 0x7FFFFFFF) as? GdiCanvas.Brush) else dc.brush
                if (brush != null && !brush.isNull) gdi.fillWith(region(gdi, region), SolidFill(brush.color))
            }
            75 -> {
                val mode = i(1)
                val rects = if (i(0) > 0) region(a + 8) else null
                if (rects == null) { if (mode == 5) gdi.setClip(emptyList()); return }
                val path = region(gdi, rects)
                when (mode) {
                    5 -> gdi.setClip(listOf(path))
                    1 -> gdi.intersectClip(path)
                    4 -> gdi.excludeClip(path, Box(-1e5f, -1e5f, 1e5f, 1e5f))
                    else -> gdi.setClip(listOf(path))
                }
            }
            76, 77, 114 -> {
                val x = d(4); val y = d(5); val w = d(6); val h = d(7)
                val rop = i(8)
                val srcX = d(9); val srcY = d(10)
                val offBmi = i(19); val cbBmi = i(20); val offBits = i(21)
                val srcW = if (type == 76) w else d(23)
                val srcH = if (type == 76) h else d(24)
                if (cbBmi == 0) { gdi.patBlt(x, y, w, h, rop); return }
                val img = Dib.toImage(b, p + offBmi, p + offBits) ?: return
                if (type == 114) gdi.image(img, x, y, w, h, cropOf(img, srcX, srcY, srcW, srcH), ((rop shr 16) and 0xFF) / 255f)
                else gdi.blit(img, rop, x, y, w, h, cropOf(img, srcX, srcY, srcW, srcH))
            }
            80 -> {
                val x = d(4); val y = d(5); val srcX = d(6); val srcY = d(7); val w = d(8); val h = d(9)
                val img = Dib.toImage(b, p + i(10), p + i(12)) ?: return
                gdi.image(img, x, y, w, h, cropOf(img, srcX, srcY, w, h))
            }
            81 -> {
                val x = d(4); val y = d(5); val srcX = d(6); val srcY = d(7); val srcW = d(8); val srcH = d(9)
                val offBmi = i(10); val offBits = i(12)
                val rop = i(15)
                val w = d(16); val h = d(17)
                val img = Dib.toImage(b, p + offBmi, p + offBits) ?: return
                gdi.blit(img, rop, x, y, w, h, cropOf(img, srcX, srcY, srcW, srcH))
            }
            82 -> {
                val ih = i(0)
                val lf = a + 4
                val face = r.utf16(lf + 28, 32).substringBefore('\u0000')
                gdi.objects[ih] = GdiCanvas.Font(
                    r.s32(lf), r.s32(lf + 4), r.s32(lf + 8), r.s32(lf + 16), r.u8(lf + 20) != 0, r.u8(lf + 21) != 0,
                    r.u8(lf + 22) != 0, r.u8(lf + 23), face,
                )
            }
            83, 84 -> {
                val t = a + 28
                val refX = r.s32(t).toDouble()
                val refY = r.s32(t + 4).toDouble()
                val n = r.s32(t + 8)
                val offString = r.s32(t + 12)
                val options = r.s32(t + 16)
                val rect = doubleArrayOf(r.s32(t + 20).toDouble(), r.s32(t + 24).toDouble(), r.s32(t + 28).toDouble(), r.s32(t + 32).toDouble())
                val offDx = r.s32(t + 36)
                if (n <= 0 || n > 100_000) {
                    if (options and 2 != 0) gdi.text(refX, refY, "", null, rect, null)
                    return
                }
                val text = if (type == 84) r.utf16(p + offString, n) else String(b, p + offString, minOf(n, b.size - p - offString), charsetOf(dc.font.charset))
                val dx = if (offDx > 0 && p + offDx + n * 4 <= p + size) IntArray(n) { r.s32(p + offDx + it * 4) } else null
                val validRect = rect[2] > rect[0] && rect[3] > rect[1]
                gdi.text(refX, refY, text, dx, rect.takeIf { options and 2 != 0 && validRect }, rect.takeIf { options and 4 != 0 && validRect })
            }
            93, 94 -> {
                val img = Dib.toImage(b, p + i(2), p + i(4), if (type == 93) intArrayOf(dc.textColor, dc.bkColor) else null)
                gdi.objects[i(0)] = GdiCanvas.Brush(if (img != null) 5 else 0, Argb.rgb(160, 160, 160), 0, img)
            }
            95 -> {
                val style = i(5)
                val width = i(6)
                val color = GdiCanvas.colorRef(i(8))
                val entries = i(10)
                val dash = if ((style and 0xF) == 7 && entries > 0) FloatArray(entries) { r.s32(a + 44 + it * 4).toFloat() } else null
                val brushStyle = i(7)
                gdi.objects[i(0)] = GdiCanvas.Pen(if (brushStyle == 1) 5 else style, abs(width).toFloat(), color, dash)
            }
            108 -> {
                val x = d(0); val y = d(1)
                val n = i(2)
                val opts = i(3)
                var at = a + 28
                if (opts and 0x100 == 0) at += 16
                val text = if (opts and 0x200 != 0) String(b, at, minOf(n, b.size - at), charsetOf(dc.font.charset)) else r.utf16(at, n)
                gdi.text(x, y, text, null, null, null)
            }
            118 -> gradientFill(gdi, a)
        }
    }

    private fun xform(at: Int): Affine = Affine(r.f32(at), r.f32(at + 4), r.f32(at + 8), r.f32(at + 12), r.f32(at + 16), r.f32(at + 20))

    /** RGNDATA dikdörtgenleri (aygıt birimi). */
    private fun region(at: Int): List<IntArray>? {
        val count = r.s32(at + 8)
        if (count <= 0 || count > 100_000) return null
        val start = at + 32
        return List(count) { k -> IntArray(4) { r.s32(start + k * 16 + it * 4) } }
    }

    private fun region(gdi: GdiCanvas, rects: List<IntArray>): PathData {
        val pb = PathBuilder()
        for (rc in rects) pb.append(gdi.deviceBox(rc[0].toFloat(), rc[1].toFloat(), rc[2].toFloat(), rc[3].toFloat()))
        return pb.build()
    }

    private fun gradientFill(gdi: GdiCanvas, a: Int) {
        val nVer = r.s32(a + 16)
        val nTri = r.s32(a + 20)
        val mode = r.s32(a + 24)
        if (nVer <= 0 || nVer > 10_000) return
        val vx = FloatArray(nVer)
        val vy = FloatArray(nVer)
        val vc = IntArray(nVer)
        for (k in 0 until nVer) {
            val v = a + 28 + k * 16
            val lx = r.s32(v).toDouble(); val ly = r.s32(v + 4).toDouble()
            vx[k] = gdi.x(lx, ly); vy[k] = gdi.y(lx, ly)
            vc[k] = Argb.of(255, r.u16(v + 8) shr 8, r.u16(v + 10) shr 8, r.u16(v + 12) shr 8)
        }
        val idx = a + 28 + nVer * 16
        for (k in 0 until nTri) {
            if (mode == 2) {
                val t = idx + k * 12
                val i0 = r.s32(t); val i1 = r.s32(t + 4); val i2 = r.s32(t + 8)
                if (i0 !in 0 until nVer || i1 !in 0 until nVer || i2 !in 0 until nVer) continue
                val avg = Argb.mix(Argb.mix(vc[i0], vc[i1], 0.5f), vc[i2], 1f / 3f)
                gdi.triangle(floatArrayOf(vx[i0], vy[i0], vx[i1], vy[i1], vx[i2], vy[i2]), avg)
            } else {
                val t = idx + k * 8
                val i0 = r.s32(t); val i1 = r.s32(t + 4)
                if (i0 !in 0 until nVer || i1 !in 0 until nVer) continue
                gdi.gradientRect(vx[i0], vy[i0], vx[i1], vy[i1], vc[i0], vc[i1], vertical = mode == 1)
            }
        }
    }
}
