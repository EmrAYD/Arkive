package com.eayd.arkive.doc.android

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import com.eayd.arkive.doc.page.Affine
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
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.PatternFill
import com.eayd.arkive.doc.page.RadialGradient
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.TextOp
import kotlin.math.abs
import kotlin.math.max

/**
 * Çizim listesini Android tuvaline çizer. Her çizim işi kendi örneğini kullanır (Paint nesneleri paylaşılmaz).
 * [pixelScale] bir noktanın ekran pikseli karşılığıdır; resimler bu ölçeğe göre küçültülerek çözülür.
 */
class CanvasRenderer(private val pixelScale: Float) {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val text = Paint(Paint.ANTI_ALIAS_FLAG or Paint.SUBPIXEL_TEXT_FLAG or Paint.LINEAR_TEXT_FLAG).apply {
        fontFeatureSettings = "'kern' 0, 'liga' 0, 'clig' 0"
    }
    private val image = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
    private val path = Path()
    private val rectF = RectF()
    private val rect = Rect()
    private val matrix = Matrix()

    /** [group]'u çizer; [visible] grubun koordinatlarında görünen alan (dışındakiler atlanır). */
    fun draw(canvas: Canvas, group: Group, visible: Box?, scale: Float = 1f) {
        drawGroup(canvas, group, visible, scale)
    }

    private fun drawOp(canvas: Canvas, op: Op, visible: Box?, scale: Float) {
        if (visible != null) {
            val b = op.bounds
            if (b.right < visible.left || b.left > visible.right || b.bottom < visible.top || b.top > visible.bottom) return
        }
        when (op) {
            is Group -> drawGroup(canvas, op, visible, scale)
            is ShapeOp -> drawShape(canvas, op, scale)
            is TextOp -> drawText(canvas, op)
            is ImageOp -> drawImage(canvas, op, scale)
        }
    }

    private fun drawGroup(canvas: Canvas, g: Group, visible: Box?, scale: Float) {
        if (g.alpha <= 0f) return
        val t = g.transform
        val needsSave = t != null || g.clip != null || g.alpha < 1f
        val saved = if (needsSave) {
            if (g.alpha < 1f) {
                val b = g.bounds
                rectF.set(b.left, b.top, b.right, b.bottom)
                canvas.saveLayerAlpha(rectF, (g.alpha * 255).toInt().coerceIn(0, 255))
            } else canvas.save()
        } else -1
        var innerVisible = visible
        var innerScale = scale
        if (t != null) {
            matrix.setValues(floatArrayOf(t.a, t.c, t.e, t.b, t.d, t.f, 0f, 0f, 1f))
            canvas.concat(matrix)
            innerScale = scale * t.meanScale
            innerVisible = if (visible == null) null else t.invert()?.mapBox(visible)
        }
        g.clip?.let { canvas.clipPath(toPath(it, Path())) }
        for (child in g.children) drawOp(canvas, child, innerVisible, innerScale)
        if (saved >= 0) canvas.restoreToCount(saved)
    }

    private fun toPath(p: PathData, out: Path): Path {
        out.reset()
        out.fillType = if (p.evenOdd) Path.FillType.EVEN_ODD else Path.FillType.WINDING
        p.forEach(
            move = { x, y -> out.moveTo(x, y) },
            line = { x, y -> out.lineTo(x, y) },
            quad = { a, b, c, d -> out.quadTo(a, b, c, d) },
            cubic = { a, b, c, d, e, f -> out.cubicTo(a, b, c, d, e, f) },
            close = { out.close() },
        )
        return out
    }

    private fun drawShape(canvas: Canvas, op: ShapeOp, scale: Float) {
        toPath(op.path, path)
        op.fill?.let { f ->
            if (f is ImageFill && !f.tile) {
                drawImageFill(canvas, f, scale)
            } else if (applyFill(fill, f, scale)) {
                canvas.drawPath(path, fill)
            }
            fill.shader = null
            fill.alpha = 255
        }
        op.stroke?.let { s ->
            stroke.color = s.color
            stroke.strokeWidth = max(s.width, 0.01f)
            stroke.strokeCap = when (s.cap) { LineCap.Butt -> Paint.Cap.BUTT; LineCap.Round -> Paint.Cap.ROUND; LineCap.Square -> Paint.Cap.SQUARE }
            stroke.strokeJoin = when (s.join) { LineJoin.Miter -> Paint.Join.MITER; LineJoin.Round -> Paint.Join.ROUND; LineJoin.Bevel -> Paint.Join.BEVEL }
            stroke.strokeMiter = s.miterLimit.coerceAtLeast(1f)
            val dash = s.dash
            stroke.pathEffect = if (dash != null && dash.size >= 2 && dash.size % 2 == 0 && dash.any { it > 0f }) {
                DashPathEffect(FloatArray(dash.size) { max(dash[it], 0.01f) }, 0f)
            } else null
            canvas.drawPath(path, stroke)
        }
    }

    private fun drawImageFill(canvas: Canvas, f: ImageFill, scale: Float) {
        val save = canvas.save()
        canvas.clipPath(path)
        drawImageInto(canvas, f.image, f.rect, null, f.alpha, false, scale)
        canvas.restoreToCount(save)
    }

    private fun applyFill(paint: Paint, f: Fill, scale: Float): Boolean {
        paint.style = Paint.Style.FILL
        paint.shader = null
        when (f) {
            is SolidFill -> paint.color = f.color
            is LinearGradient -> {
                if (f.colors.size < 2) { paint.color = f.colors.firstOrNull() ?: return false; return true }
                paint.color = -0x1000000
                paint.shader = android.graphics.LinearGradient(f.x0, f.y0, f.x1, f.y1, f.colors, positions(f.stops), Shader.TileMode.CLAMP)
            }
            is RadialGradient -> {
                if (f.colors.size < 2 || f.rx <= 0f || f.ry <= 0f) { paint.color = f.colors.lastOrNull() ?: return false; return true }
                paint.color = -0x1000000
                val shader = android.graphics.RadialGradient(f.cx, f.cy, f.rx, f.colors, positions(f.stops), Shader.TileMode.CLAMP)
                if (f.ry != f.rx) {
                    val m = Matrix()
                    m.setScale(1f, f.ry / f.rx, f.cx, f.cy)
                    shader.setLocalMatrix(m)
                }
                paint.shader = shader
            }
            is PatternFill -> {
                val tile = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
                for (y in 0 until 8) for (x in 0 until 8) {
                    val on = (f.bits shr ((7 - y) * 8 + (7 - x))) and 1L == 1L
                    tile.setPixel(x, y, if (on) f.foreground else f.background)
                }
                val shader = BitmapShader(tile, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                val m = Matrix()
                m.setScale(f.cell, f.cell)
                shader.setLocalMatrix(m)
                paint.color = -0x1000000
                paint.shader = shader
            }
            is ImageFill -> {
                val bmp = bitmapFor(f.image, f.rect.width, f.rect.height, scale) ?: run { paint.color = -0x333334; return true }
                val shader = BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
                val m = Matrix()
                m.setScale(f.rect.width / bmp.width, f.rect.height / bmp.height)
                m.postTranslate(f.rect.left, f.rect.top)
                shader.setLocalMatrix(m)
                paint.color = -0x1000000
                paint.alpha = (f.alpha * 255).toInt().coerceIn(0, 255)
                paint.shader = shader
            }
        }
        return true
    }

    private fun positions(stops: FloatArray): FloatArray {
        val out = FloatArray(stops.size)
        var last = 0f
        for (i in stops.indices) {
            val v = stops[i].coerceIn(0f, 1f).coerceAtLeast(last)
            out[i] = v
            last = v
        }
        return out
    }

    private fun drawText(canvas: Canvas, op: TextOp) {
        if (op.text.isEmpty() || op.size <= 0f) return
        if (op.wordSpacing != 0f) {
            for (w in op.words()) drawText(canvas, w)
            return
        }
        text.typeface = AndroidFonts.typeface(op.face.id)
        text.textSize = op.size
        text.color = op.color
        text.textScaleX = 1f
        text.letterSpacing = if (op.spacing != 0f) op.spacing / op.size else 0f
        val measured = text.measureText(op.text)
        if (measured > 0f && op.width > 0f && abs(measured - op.width) > op.width * 0.002f) {
            text.textScaleX = (op.width / measured).coerceIn(0.3f, 3f)
        }
        canvas.drawText(op.text, op.x, op.y, text)
    }

    private fun drawImage(canvas: Canvas, op: ImageOp, scale: Float) {
        drawImageInto(canvas, op.image, op.rect, op.crop, op.alpha, op.grayscale, scale, op)
    }

    /** [key] renkli pikselleri saydam kopya; kaynak bitmap başına bir kez hazırlanır (döşemeler arasında ortak). */
    private fun keyed(src: Bitmap, key: Int): Bitmap {
        synchronized(keyedCache) { keyedCache[src] }?.let { (k, b) -> if (k == key && !b.isRecycled) return b }
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0 || w.toLong() * h > 40_000_000L) return src
        val px = IntArray(w * h)
        src.getPixels(px, 0, w, 0, 0, w, h)
        val rgb = key and 0xFFFFFF
        for (i in px.indices) if (px[i] and 0xFFFFFF == rgb) px[i] = 0
        val out = Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
        synchronized(keyedCache) { keyedCache[src] = key to out }
        return out
    }

    /** Gri tonlama ve parlaklık/karşıtlık renk matrisi. */
    private fun filterFor(gray: Boolean, adjust: ImageOp?): ColorMatrixColorFilter? {
        if (!gray && adjust == null) return null
        val m = ColorMatrix()
        if (gray) m.setSaturation(0f)
        if (adjust != null) {
            val k = adjust.contrastScale
            val off = (0.5f - 0.5f * k + adjust.brightness) * 255f
            m.postConcat(ColorMatrix(floatArrayOf(k, 0f, 0f, 0f, off, 0f, k, 0f, 0f, off, 0f, 0f, k, 0f, off, 0f, 0f, 0f, 1f, 0f)))
        }
        return ColorMatrixColorFilter(m)
    }

    private fun drawImageInto(canvas: Canvas, ref: ImageRef, dst: Box, crop: Box?, alpha: Float, gray: Boolean, scale: Float, adjust: ImageOp? = null) {
        if (dst.width <= 0f || dst.height <= 0f) return
        val vector = ref.vector
        if (vector != null) {
            if (vector.width <= 0f || vector.height <= 0f) return
            val save = if (alpha < 1f) {
                rectF.set(dst.left, dst.top, dst.right, dst.bottom)
                canvas.saveLayerAlpha(rectF, (alpha * 255).toInt().coerceIn(0, 255))
            } else canvas.save()
            canvas.clipRect(dst.left, dst.top, dst.right, dst.bottom)
            var src = Box(0f, 0f, vector.width, vector.height)
            if (crop != null) {
                src = Box(
                    vector.width * crop.left, vector.height * crop.top,
                    vector.width * (1 - crop.right), vector.height * (1 - crop.bottom),
                )
            }
            val t = Affine.fit(src, dst)
            matrix.setValues(floatArrayOf(t.a, t.c, t.e, t.b, t.d, t.f, 0f, 0f, 1f))
            canvas.concat(matrix)
            CanvasRenderer(pixelScale).draw(canvas, vector.content, null, scale * t.meanScale)
            canvas.restoreToCount(save)
            return
        }
        val info = ref.info
        val bmp = bitmapFor(ref, dst.width, dst.height, scale)?.let { b -> adjust?.chromaKey?.let { keyed(b, it) } ?: b }
        if (bmp == null) {
            fill.shader = null
            fill.style = Paint.Style.FILL
            fill.color = -0x222223
            canvas.drawRect(dst.left, dst.top, dst.right, dst.bottom, fill)
            return
        }
        image.alpha = (alpha * 255).toInt().coerceIn(0, 255)
        image.colorFilter = filterFor(gray, adjust?.takeIf { it.adjusted })
        val orientation = if (ref.format == com.eayd.arkive.doc.page.ImageFormat.HEIF) 1 else info.orientation
        val save = canvas.save()
        canvas.clipRect(dst.left, dst.top, dst.right, dst.bottom)
        val bw = bmp.width.toFloat()
        val bh = bmp.height.toFloat()
        val rotated = orientation in 5..8
        val ow = if (rotated) bh else bw
        val oh = if (rotated) bw else bh
        var cl = 0f
        var ct = 0f
        var cr = ow
        var cb = oh
        if (crop != null) {
            cl = ow * crop.left; ct = oh * crop.top; cr = ow * (1 - crop.right); cb = oh * (1 - crop.bottom)
        }
        if (cr <= cl || cb <= ct) { canvas.restoreToCount(save); return }
        matrix.reset()
        orient(matrix, orientation, bw, bh)
        matrix.postTranslate(-cl, -ct)
        matrix.postScale(dst.width / (cr - cl), dst.height / (cb - ct))
        matrix.postTranslate(dst.left, dst.top)
        canvas.drawBitmap(bmp, matrix, image)
        canvas.restoreToCount(save)
    }

    private fun bitmapFor(ref: ImageRef, w: Float, h: Float, scale: Float): Bitmap? {
        val px = max(1f, w * scale * pixelScale).toInt()
        val py = max(1f, h * scale * pixelScale).toInt()
        val rotated = ref.info.orientation in 5..8
        return DocBitmaps.get(ref, if (rotated) py else px, if (rotated) px else py)
    }

    private companion object {
        /** Kaynak bitmap → (saydam yapılan renk, saydam kopya); kaynak önbellekten düşünce kendiliğinden silinir. */
        val keyedCache = java.util.WeakHashMap<Bitmap, Pair<Int, Bitmap>>()
    }
}
