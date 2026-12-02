package com.eayd.arkive.doc.graphics

import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.FontFace
import com.eayd.arkive.doc.font.FontGeneric
import com.eayd.arkive.doc.font.SymbolFonts
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Fill
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageFill
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.LinearGradient
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.PatternFill
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.page.TextOp
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * WMF ve EMF'in ortak çizim durumu (GDI). Mantıksal koordinatlar pencere/görünüm alanı ve dünya dönüşümüyle aygıt
 * birimine, [output] ile de noktaya çevrilir. Çizimler doğrudan nokta koordinatlarında üretilir.
 */
internal class GdiCanvas(private val output: Affine, private val devicePxPerMm: Float, private val wmf: Boolean) {

    class Pen(val style: Int, val width: Float, val color: Int, val userDash: FloatArray? = null) {
        val isNull: Boolean get() = (style and 0xF) == 5
    }

    class Brush(val style: Int, val color: Int, val hatch: Int = 0, val image: ImageRef? = null) {
        val isNull: Boolean get() = style == 1
    }

    class Font(
        val height: Int, val width: Int, val escapement: Int, val weight: Int, val italic: Boolean,
        val underline: Boolean, val strike: Boolean, val charset: Int, val face: String,
    )

    class Dc(
        var mapMode: Int = 1,
        var winOrgX: Double = 0.0, var winOrgY: Double = 0.0,
        var winExtX: Double = 1.0, var winExtY: Double = 1.0,
        var vpOrgX: Double = 0.0, var vpOrgY: Double = 0.0,
        var vpExtX: Double = 1.0, var vpExtY: Double = 1.0,
        var windowSet: Boolean = false, var viewportSet: Boolean = false,
        var world: Affine = Affine.IDENTITY,
        var pen: Pen = Pen(0, 0f, Argb.BLACK),
        var brush: Brush = Brush(0, Argb.WHITE),
        var font: Font = Font(-12, 0, 0, 400, false, false, false, 1, "Arial"),
        var textColor: Int = Argb.BLACK,
        var bkColor: Int = Argb.WHITE,
        var bkMode: Int = 2,
        var fillMode: Int = 1,
        var textAlign: Int = 0,
        var posX: Double = 0.0, var posY: Double = 0.0,
        var clip: List<PathData> = emptyList(),
        var clockwise: Boolean = false,
        var miter: Float = 10f,
    ) {
        fun copy(): Dc = Dc(
            mapMode, winOrgX, winOrgY, winExtX, winExtY, vpOrgX, vpOrgY, vpExtX, vpExtY, windowSet, viewportSet,
            world, pen, brush, font, textColor, bkColor, bkMode, fillMode, textAlign, posX, posY, clip, clockwise, miter,
        )
    }

    var dc = Dc()
    private val stack = ArrayList<Dc>()
    val objects = HashMap<Int, Any>()

    /** WMF'de yerleştirilebilir başlığın kutusu (mantıksal birim). */
    var wmfFrame: Box? = null

    private val root = ArrayList<Op>()
    private var segment = ArrayList<Op>()
    private var segmentClip: List<PathData> = emptyList()

    /** BEGINPATH ile ENDPATH arasında çizimler buraya (nokta koordinatlarında) eklenir. */
    var path: PathBuilder? = null
    var finishedPath: PathData? = null

    private var cached: Affine? = null

    fun invalidate() {
        cached = null
    }

    /** Mantıksal → nokta dönüşümü. */
    val transform: Affine
        get() = cached ?: compute().also { cached = it }

    private fun compute(): Affine {
        val d = dc
        val page: Affine = if (wmf) {
            val frame = wmfFrame
            if (d.viewportSet) {
                val sx = d.vpExtX / d.winExtX
                val sy = d.vpExtY / d.winExtY
                Affine(a = sx.toFloat(), d = sy.toFloat(), e = (d.vpOrgX - d.winOrgX * sx).toFloat(), f = (d.vpOrgY - d.winOrgY * sy).toFloat())
            } else if (frame != null && d.windowSet) {
                val sx = frame.width / d.winExtX
                val sy = frame.height / d.winExtY
                Affine(a = sx.toFloat(), d = sy.toFloat(), e = (frame.left - d.winOrgX * sx).toFloat(), f = (frame.top - d.winOrgY * sy).toFloat())
            } else {
                Affine.IDENTITY
            }
        } else {
            val (sx, sy) = when (d.mapMode) {
                2 -> 0.1 * devicePxPerMm to -0.1 * devicePxPerMm
                3 -> 0.01 * devicePxPerMm to -0.01 * devicePxPerMm
                4 -> 0.254 * devicePxPerMm to -0.254 * devicePxPerMm
                5 -> 0.0254 * devicePxPerMm to -0.0254 * devicePxPerMm
                6 -> 25.4 / 1440 * devicePxPerMm to -25.4 / 1440 * devicePxPerMm
                7, 8 -> {
                    var x = d.vpExtX / d.winExtX
                    var y = d.vpExtY / d.winExtY
                    if (d.mapMode == 7) {
                        val m = min(abs(x), abs(y))
                        x = if (x < 0) -m else m
                        y = if (y < 0) -m else m
                    }
                    x to y
                }
                else -> 1.0 to 1.0
            }
            Affine(a = sx.toFloat(), d = sy.toFloat(), e = (d.vpOrgX - d.winOrgX * sx).toFloat(), f = (d.vpOrgY - d.winOrgY * sy).toFloat())
        }
        return output.concat(page).concat(d.world)
    }

    fun save() {
        stack.add(dc.copy())
    }

    fun restore(index: Int) {
        if (stack.isEmpty()) return
        val target = if (index < 0) stack.size + index else index - 1
        if (target !in stack.indices) return
        dc = stack[target]
        while (stack.size > target) stack.removeAt(stack.size - 1)
        invalidate()
    }

    fun x(lx: Double, ly: Double): Float = transform.mapX(lx.toFloat(), ly.toFloat())
    fun y(lx: Double, ly: Double): Float = transform.mapY(lx.toFloat(), ly.toFloat())

    /** Aygıt birimindeki noktayı noktaya çevirir (bölgeler aygıt birimindedir). */
    fun deviceBox(l: Float, t: Float, r: Float, b: Float): PathData = PathData.rect(Box(l, t, r, b)).transform(output)

    private fun emit(op: Op) {
        pendingMask?.let { m -> pendingMask = null; mask = null; emit(m) }
        if (dc.clip !== segmentClip) {
            flushSegment()
            segmentClip = dc.clip
        }
        segment.add(op)
    }

    private fun flushSegment() {
        if (segment.isEmpty()) return
        var ops: List<Op> = segment
        for (c in segmentClip.asReversed()) ops = listOf(Group(ops, clip = c))
        root.addAll(ops)
        segment = ArrayList()
    }

    fun result(): Group {
        pendingMask?.let { m -> pendingMask = null; mask = null; emit(m) }
        flushSegment()
        return Group(ArrayList(root))
    }

    fun setClip(paths: List<PathData>) {
        dc.clip = paths
    }

    fun intersectClip(p: PathData) {
        dc.clip = dc.clip + p
    }

    fun excludeClip(p: PathData, frame: Box) {
        val b = PathBuilder().append(PathData.rect(frame.outset(10000f))).append(p).build(evenOdd = true)
        dc.clip = dc.clip + b
    }

    private fun lineWidth(): Float {
        val pen = dc.pen
        val geometric = (pen.style and 0x10000) != 0
        if (pen.width <= 0f && !geometric) return cosmetic()
        val w = pen.width * transform.meanScale
        return if (w <= 0f) cosmetic() else max(w, cosmetic() * 0.5f)
    }

    private fun cosmetic(): Float = output.meanScale

    fun currentStroke(): Stroke? {
        val pen = dc.pen
        if (pen.isNull) return null
        val w = lineWidth()
        val unit = max(w, cosmetic())
        val dash = when (pen.style and 0xF) {
            1 -> floatArrayOf(3 * unit, unit)
            2 -> floatArrayOf(unit, unit)
            3 -> floatArrayOf(3 * unit, unit, unit, unit)
            4 -> floatArrayOf(3 * unit, unit, unit, unit, unit, unit)
            7 -> pen.userDash?.map { it * transform.meanScale }?.toFloatArray()?.takeIf { it.isNotEmpty() && it.size % 2 == 0 }
            else -> null
        }
        val cap = when (pen.style and 0xF00) { 0x100 -> LineCap.Square; 0x200 -> LineCap.Butt; else -> if (dash != null) LineCap.Butt else LineCap.Round }
        val join = when (pen.style and 0xF000) { 0x1000 -> LineJoin.Bevel; 0x2000 -> LineJoin.Miter; else -> LineJoin.Round }
        return Stroke(w, pen.color, dash, cap, join, dc.miter)
    }

    fun currentFill(): Fill? {
        val b = dc.brush
        return when (b.style) {
            1 -> null
            2 -> PatternFill(b.color, if (dc.bkMode == 2) dc.bkColor else Argb.TRANSPARENT, HATCHES.getOrElse(b.hatch) { HATCHES[0] }, cosmetic())
            3, 5, 6 -> {
                val img = b.image
                if (img == null) SolidFill(b.color) else {
                    val w = img.info.width.coerceAtLeast(1) * cosmetic()
                    val h = img.info.height.coerceAtLeast(1) * cosmetic()
                    ImageFill(img, Box(0f, 0f, w, h), tile = true)
                }
            }
            else -> SolidFill(b.color)
        }
    }

    /** Mantıksal noktalardan yol; [closed] ise kapatılır. */
    fun polyPath(points: DoubleArray, closed: Boolean, builder: PathBuilder = PathBuilder()): PathBuilder {
        if (points.size < 2) return builder
        builder.moveTo(x(points[0], points[1]), y(points[0], points[1]))
        var i = 2
        while (i + 1 < points.size) {
            builder.lineTo(x(points[i], points[i + 1]), y(points[i], points[i + 1]))
            i += 2
        }
        if (closed) builder.close()
        return builder
    }

    fun bezierPath(points: DoubleArray, startWithMove: Boolean, builder: PathBuilder = PathBuilder()): PathBuilder {
        var i = 0
        if (startWithMove) {
            if (points.size < 2) return builder
            builder.moveTo(x(points[0], points[1]), y(points[0], points[1]))
            i = 2
        } else if (builder.isEmpty) {
            builder.moveTo(x(dc.posX, dc.posY), y(dc.posX, dc.posY))
        }
        while (i + 5 < points.size) {
            builder.cubicTo(
                x(points[i], points[i + 1]), y(points[i], points[i + 1]),
                x(points[i + 2], points[i + 3]), y(points[i + 2], points[i + 3]),
                x(points[i + 4], points[i + 5]), y(points[i + 4], points[i + 5]),
            )
            i += 6
        }
        return builder
    }

    /** Şekli ya da açık yolu (BEGINPATH içindeyse) çizer. */
    fun draw(path: PathData, fill: Boolean, stroke: Boolean) {
        val open = this.path
        if (open != null) {
            open.append(path)
            return
        }
        val f = if (fill) currentFill() else null
        val s = if (stroke) currentStroke() else null
        if (f == null && s == null) return
        emit(ShapeOp(path.withEvenOdd(dc.fillMode == 1), f, s))
    }

    fun fillWith(path: PathData, fill: Fill) {
        emit(ShapeOp(path, fill, null))
    }

    fun box(l: Double, t: Double, r: Double, b: Double): PathData {
        val pb = PathBuilder()
        pb.moveTo(x(l, t), y(l, t)).lineTo(x(r, t), y(r, t)).lineTo(x(r, b), y(r, b)).lineTo(x(l, b), y(l, b)).close()
        return pb.build()
    }

    fun ellipse(l: Double, t: Double, r: Double, b: Double): PathData {
        val pb = PathBuilder().ellipse(l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())
        return pb.build().transform(transform)
    }

    fun roundRect(l: Double, t: Double, r: Double, b: Double, cw: Double, ch: Double): PathData {
        val pb = PathBuilder().roundRect(
            min(l, r).toFloat(), min(t, b).toFloat(), max(l, r).toFloat(), max(t, b).toFloat(),
            abs(cw / 2).toFloat(), abs(ch / 2).toFloat(),
        )
        return pb.build().transform(transform)
    }

    /** 0 = yay, 1 = kiriş, 2 = dilim. Başlangıç ve bitiş noktaları ışın yönünü verir. */
    fun arc(l: Double, t: Double, r: Double, b: Double, sx: Double, sy: Double, ex: Double, ey: Double, kind: Int, lineToStart: Boolean = false): PathData {
        val cx = (l + r) / 2
        val cy = (t + b) / 2
        val rx = abs(r - l) / 2
        val ry = abs(b - t) / 2
        if (rx <= 0 || ry <= 0) return PathData(ByteArray(0), FloatArray(0))
        val a0 = Math.toDegrees(atan2((sy - cy) / ry, (sx - cx) / rx))
        val a1 = Math.toDegrees(atan2((ey - cy) / ry, (ex - cx) / rx))
        val flipY = transform.d * transform.a < 0
        var cw = dc.clockwise
        if (flipY) cw = !cw
        var sweep = a1 - a0
        if (cw) { while (sweep <= 0) sweep += 360.0 } else { while (sweep >= 0) sweep -= 360.0 }
        if (abs(sweep) < 1e-6) sweep = if (cw) 360.0 else -360.0
        val pb = PathBuilder()
        if (kind == 2) pb.moveTo(cx.toFloat(), cy.toFloat())
        if (lineToStart) pb.moveTo(dc.posX.toFloat(), dc.posY.toFloat())
        pb.arc(cx.toFloat(), cy.toFloat(), rx.toFloat(), ry.toFloat(), a0.toFloat(), sweep.toFloat(), connect = kind == 2 || lineToStart)
        val endX = cx + rx * cos(Math.toRadians(a0 + sweep))
        val endY = cy + ry * sin(Math.toRadians(a0 + sweep))
        if (lineToStart) { dc.posX = endX; dc.posY = endY }
        if (kind != 0) pb.close()
        return pb.build().transform(transform)
    }

    fun font(f: Font): FontFace {
        val face = f.face
        return FontBook.current.resolve(face, f.weight >= 600, f.italic, if ((f.charset == 2) || SymbolFonts.isSymbolFont(face)) FontGeneric.Sans else null)
    }

    /**
     * Yazı: ([lx], [ly]) mantıksal referans noktası, [dx] karakter ilerlemeleri (mantıksal) ya da null.
     * [opaqueRect] verilirse önce arka plan rengiyle doldurulur.
     */
    fun text(lx: Double, ly: Double, raw: String, dx: IntArray?, opaqueRect: DoubleArray?, clipRect: DoubleArray?) {
        val f = dc.font
        val mapping = if (f.charset == 2 && !SymbolFonts.isSymbolFont(f.face)) "Symbol" else f.face
        val text = SymbolFonts.map(mapping, raw).replace('\u0000', ' ')
        if (opaqueRect != null && opaqueRect.size == 4) {
            emit(ShapeOp(box(opaqueRect[0], opaqueRect[1], opaqueRect[2], opaqueRect[3]), SolidFill(dc.bkColor)))
        }
        if (text.isBlank()) return
        val face = font(f)
        val m = transform
        val sy = sqrt(m.c * m.c + m.d * m.d)
        val sx = sqrt(m.a * m.a + m.b * m.b)
        val heightLogical = when {
            f.height < 0 -> -f.height.toDouble()
            f.height > 0 -> f.height / face.lineHeight.toDouble()
            else -> 12.0
        }
        val size = (heightLogical * sy).toFloat()
        if (size <= 0.01f) return
        val updateCp = (dc.textAlign and 1) != 0
        var px = if (updateCp) dc.posX else lx
        val py = if (updateCp) dc.posY else ly
        val measured = face.measure(text) * size
        val width = if (dx != null && dx.isNotEmpty()) {
            var sum = 0.0
            for (k in 0 until min(dx.size, text.length)) sum += dx[k]
            (sum * sx).toFloat().takeIf { it > 0f } ?: measured
        } else measured
        val spacing = if (width != measured && text.length > 1) ((width - measured) / text.length).coerceAtLeast(-size * 0.3f) else 0f
        val ox = x(px, py)
        val oy = y(px, py)
        val flipY = m.d < 0 && m.a > 0
        val esc = f.escapement / 10f
        val worldAngle = Math.toDegrees(atan2(m.b.toDouble(), m.a.toDouble())).toFloat()
        val angle = (if (flipY) esc else -esc) + worldAngle
        val h = dc.textAlign and 6
        val v = dc.textAlign and 24
        val shiftX = when (h) { 6 -> -width / 2; 2 -> -width; else -> 0f }
        val shiftY = when (v) { 8 -> -face.descent * size; 24 -> 0f; else -> face.ascent * size }
        val ops = ArrayList<Op>()
        val baseX = shiftX
        val baseY = shiftY
        if (dc.bkMode == 2 && opaqueRect == null && Argb.alpha(dc.bkColor) > 0) {
            ops.add(ShapeOp(PathData.rect(baseX, baseY - face.ascent * size, width, (face.ascent + face.descent) * size), SolidFill(dc.bkColor)))
        }
        ops.add(TextOp(baseX, baseY, text, face, size, dc.textColor, width, spacing))
        if (f.underline) {
            ops.add(ShapeOp(PathData.rect(baseX, baseY + face.underlinePosition * size, width, max(face.underlineThickness * size, 0.3f)), SolidFill(dc.textColor)))
        }
        if (f.strike) {
            ops.add(ShapeOp(PathData.rect(baseX, baseY - face.strikePosition * size, width, max(face.strikeThickness * size, 0.3f)), SolidFill(dc.textColor)))
        }
        val t = Affine.translate(ox, oy).concat(if (abs(angle) > 0.01f) Affine.rotate(angle) else Affine.IDENTITY)
        val clip = clipRect?.takeIf { it.size == 4 }?.let { box(it[0], it[1], it[2], it[3]) }
        val group = Group(ops, t)
        emit(if (clip != null) Group(listOf(group), clip = clip) else group)
        if (updateCp) {
            val adv = width / sx.coerceAtLeast(1e-6f)
            px += if (h == 2) -adv.toDouble() else adv.toDouble()
            dc.posX = px
        }
    }

    /** Resmi mantıksal hedef kutusuna çizer; [crop] kaynak kesimi (oran). */
    fun image(img: ImageRef, lx: Double, ly: Double, lw: Double, lh: Double, crop: Box?, alpha: Float = 1f) {
        imageOp(img, lx, ly, lw, lh, crop, alpha)?.let { emit(it) }
    }

    private fun imageOp(img: ImageRef, lx: Double, ly: Double, lw: Double, lh: Double, crop: Box?, alpha: Float = 1f): Op? {
        if (lw == 0.0 || lh == 0.0) return null
        var x0 = lx
        var y0 = ly
        var w = lw
        var h = lh
        var t = transform
        if (w < 0) { t = t.concat(Affine(a = -1f, e = (2 * x0 + w).toFloat())); w = -w; x0 -= w }
        if (h < 0) { t = t.concat(Affine(d = -1f, f = (2 * y0 + h).toFloat())); h = -h; y0 -= h }
        return Group(listOf(ImageOp(img, Box(x0.toFloat(), y0.toFloat(), (x0 + w).toFloat(), (y0 + h).toFloat()), crop, alpha)), t)
    }

    /** SRCAND ile çizilen tek renkli maske; ardından gelen SRCINVERT/SRCPAINT renkli resmi saydamlaştırır. */
    private var mask: Triple<ImageRef, Box?, DoubleArray>? = null

    /** Maske tek başına kalırsa (renkli resim gelmezse) beyaz zemine çizilmiş hali gibi gösterilir. */
    private var pendingMask: Op? = null

    /**
     * Raster işlemli resim çizimi. Simge çizim kalıbı (önce SRCAND maske, sonra SRCINVERT ya da SRCPAINT renkli
     * resim) saydam resme çevrilir; tek başına maske çizilmez.
     */
    fun blit(img: ImageRef, rop: Int, x: Double, y: Double, w: Double, h: Double, crop: Box?, alpha: Float = 1f) {
        val dst = doubleArrayOf(x, y, w, h)
        when (rop) {
            0x008800C6 -> {
                if (isMono(img)) {
                    pendingMask?.let { p -> pendingMask = null; emit(p) }
                    mask = Triple(img, crop, dst)
                    pendingMask = imageOp(img, x, y, w, h, crop, alpha)
                    return
                }
                image(img, x, y, w, h, crop, alpha)
            }
            0x00660046, 0x00EE0086 -> {
                val m = mask
                val pm = pendingMask
                mask = null
                pendingMask = null
                if (m != null && m.third.contentEquals(dst)) {
                    val combined = masked(img, crop, m.first, m.second)
                    if (combined != null) { image(combined, x, y, w, h, null, alpha); return }
                }
                pm?.let { emit(it) }
                image(img, x, y, w, h, crop, alpha)
            }
            0x00990066 -> Unit
            else -> image(img, x, y, w, h, crop, alpha)
        }
    }

    private fun isMono(img: ImageRef): Boolean {
        val px = img.pixels ?: return false
        for (c in px.pixels) {
            val v = c and 0xFFFFFF
            if (v != 0 && v != 0xFFFFFF) return false
        }
        return true
    }

    private fun region(img: ArgbImage, crop: Box?): IntArray {
        val l = ((crop?.left ?: 0f) * img.width).toInt()
        val t = ((crop?.top ?: 0f) * img.height).toInt()
        val r = img.width - ((crop?.right ?: 0f) * img.width).toInt()
        val b = img.height - ((crop?.bottom ?: 0f) * img.height).toInt()
        return intArrayOf(l, t, r.coerceAtLeast(l + 1), b.coerceAtLeast(t + 1))
    }

    private fun masked(color: ImageRef, colorCrop: Box?, mask: ImageRef, maskCrop: Box?): ImageRef? {
        val c = color.pixels ?: return null
        val m = mask.pixels ?: return null
        val cr = region(c, colorCrop)
        val mr = region(m, maskCrop)
        val w = cr[2] - cr[0]
        val h = cr[3] - cr[1]
        val out = IntArray(w * h)
        for (yy in 0 until h) for (xx in 0 until w) {
            val cp = c.pixels[(cr[1] + yy) * c.width + cr[0] + xx]
            val mx = mr[0] + xx * (mr[2] - mr[0]) / w
            val my = mr[1] + yy * (mr[3] - mr[1]) / h
            val transparent = (m.pixels[my.coerceIn(0, m.height - 1) * m.width + mx.coerceIn(0, m.width - 1)] and 0xFFFFFF) != 0
            out[yy * w + xx] = if (transparent) 0 else cp or -0x1000000
        }
        return ImageRef.ofPixels(ArgbImage(w, h, out))
    }

    fun patBlt(l: Double, t: Double, w: Double, h: Double, rop: Int) {
        val p = box(l, t, l + w, t + h)
        val fill: Fill? = when (rop) {
            0x00000042 -> SolidFill(Argb.BLACK)
            0x00FF0062 -> SolidFill(Argb.WHITE)
            0x00F00021 -> currentFill()
            else -> null
        }
        if (fill != null) emit(ShapeOp(p, fill))
    }

    /** Dikdörtgen geçişli dolgu (GRADIENTFILL). */
    fun gradientRect(l: Float, t: Float, r: Float, b: Float, c0: Int, c1: Int, vertical: Boolean) {
        val p = PathData.rect(Box(min(l, r), min(t, b), max(l, r), max(t, b)))
        val fill = if (vertical) LinearGradient(l, t, l, b, intArrayOf(c0, c1), floatArrayOf(0f, 1f))
        else LinearGradient(l, t, r, t, intArrayOf(c0, c1), floatArrayOf(0f, 1f))
        emit(ShapeOp(p, fill))
    }

    fun triangle(points: FloatArray, color: Int) {
        val pb = PathBuilder().moveTo(points[0], points[1]).lineTo(points[2], points[3]).lineTo(points[4], points[5]).close()
        emit(ShapeOp(pb.build(), SolidFill(color)))
    }

    companion object {
        /** COLORREF (0x00BBGGRR) → ARGB. */
        fun colorRef(v: Int): Int {
            if ((v ushr 24) == 0x01) return Argb.BLACK
            return Argb.rgb(v and 0xFF, (v shr 8) and 0xFF, (v shr 16) and 0xFF)
        }

        private fun rows(vararg r: Int): Long = r.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xFF) }

        val HATCHES: LongArray = longArrayOf(
            rows(0, 0, 0, 0xFF, 0, 0, 0, 0),
            rows(8, 8, 8, 8, 8, 8, 8, 8),
            rows(0x80, 0x40, 0x20, 0x10, 8, 4, 2, 1),
            rows(1, 2, 4, 8, 0x10, 0x20, 0x40, 0x80),
            rows(8, 8, 8, 0xFF, 8, 8, 8, 8),
            rows(0x81, 0x42, 0x24, 0x18, 0x18, 0x24, 0x42, 0x81),
        )

        val STOCK_BRUSHES = listOf(Argb.WHITE, Argb.rgb(192, 192, 192), Argb.rgb(128, 128, 128), Argb.rgb(64, 64, 64), Argb.BLACK)

        /** Hazır nesne: beyaz fırça 0 … kara kalem 7, boş kalem 8, sistem fontları 10-17. */
        fun stock(index: Int): Any? = when (index) {
            in 0..4 -> Brush(0, STOCK_BRUSHES[index])
            5 -> Brush(1, Argb.TRANSPARENT)
            6 -> Pen(0, 0f, Argb.WHITE)
            7 -> Pen(0, 0f, Argb.BLACK)
            8 -> Pen(5, 0f, Argb.TRANSPARENT)
            10, 11, 16 -> Font(-12, 0, 0, 400, false, false, false, 0, "Courier New")
            12, 13, 14, 17 -> Font(-12, 0, 0, 400, false, false, false, 0, "Arial")
            18 -> Brush(0, Argb.WHITE)
            19 -> Pen(0, 0f, Argb.BLACK)
            else -> null
        }
    }
}
