package com.eayd.arkive.doc

import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.graphics.Tiff
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Fill
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageFill
import com.eayd.arkive.doc.page.ImageFormat
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.LinearGradient
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.PatternFill
import com.eayd.arkive.doc.page.RadialGradient
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.TextOp
import java.awt.AlphaComposite
import java.awt.BasicStroke
import java.awt.Color
import java.awt.Font
import java.awt.Graphics2D
import java.awt.LinearGradientPaint
import java.awt.MultipleGradientPaint
import java.awt.Paint
import java.awt.RadialGradientPaint
import java.awt.RenderingHints
import java.awt.TexturePaint
import java.awt.geom.AffineTransform
import java.awt.geom.Path2D
import java.awt.geom.Point2D
import java.awt.geom.Rectangle2D
import java.awt.image.BufferedImage
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import javax.imageio.ImageIO

/** Testler için gömülü fontları dosyadan yükler. */
object TestFonts {
    val dir: File by lazy {
        val prop = System.getProperty("arkive.fonts")
        listOfNotNull(prop, "src/main/assets/fonts", "app/src/main/assets/fonts").map { File(it) }.first { it.isDirectory }
    }

    fun install() {
        FontBook.current = FontBook { id -> File(dir, "$id.ttf").takeIf { it.isFile }?.readBytes() }
    }
}

/** Çizim listesini java.awt ile resme çizer; testlerde ve görsel karşılaştırmada kullanılır. */
object AwtRenderer {
    private val fonts = ConcurrentHashMap<String, Font>()

    fun render(page: Page, scale: Float): BufferedImage {
        val w = (page.width * scale).toInt().coerceAtLeast(1)
        val h = (page.height * scale).toInt().coerceAtLeast(1)
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON)
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE)
        g.color = Color(page.background, true)
        g.fillRect(0, 0, w, h)
        g.scale(scale.toDouble(), scale.toDouble())
        draw(g, page.content)
        g.dispose()
        return img
    }

    fun save(page: Page, scale: Float, file: File) {
        file.parentFile?.mkdirs()
        ImageIO.write(render(page, scale), "png", file)
    }

    fun draw(g: Graphics2D, op: Op) {
        when (op) {
            is Group -> {
                val saved = g.transform
                val savedClip = g.clip
                val savedComposite = g.composite
                op.transform?.let { g.transform(awt(it)) }
                op.clip?.let { g.clip(path(it)) }
                if (op.alpha < 1f) g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, op.alpha)
                for (c in op.children) draw(g, c)
                g.transform = saved
                g.clip = savedClip
                g.composite = savedComposite
            }
            is ShapeOp -> {
                val p = path(op.path)
                op.fill?.let { f -> g.paint = paint(f); g.fill(p) }
                op.stroke?.let { s ->
                    g.paint = Color(s.color, true)
                    val cap = when (s.cap) { LineCap.Butt -> BasicStroke.CAP_BUTT; LineCap.Round -> BasicStroke.CAP_ROUND; LineCap.Square -> BasicStroke.CAP_SQUARE }
                    val join = when (s.join) { LineJoin.Miter -> BasicStroke.JOIN_MITER; LineJoin.Round -> BasicStroke.JOIN_ROUND; LineJoin.Bevel -> BasicStroke.JOIN_BEVEL }
                    val dash = s.dash?.takeIf { d -> d.isNotEmpty() && d.any { it > 0f } }
                    g.stroke = BasicStroke(s.width.coerceAtLeast(0.01f), cap, join, s.miterLimit.coerceAtLeast(1f), dash, 0f)
                    g.draw(p)
                }
            }
            is TextOp -> if (op.wordSpacing != 0f) {
                for (w in op.words()) draw(g, w)
            } else {
                val base = fonts.getOrPut(op.face.id) {
                    val f = File(TestFonts.dir, op.face.id + ".ttf")
                    if (f.isFile) Font.createFont(Font.TRUETYPE_FONT, f) else Font(Font.SANS_SERIF, Font.PLAIN, 1)
                }
                val font = base.deriveFont(op.size)
                val runs = fallbackRuns(font, op.text)
                val gvs = runs.map { (f, s) -> f.createGlyphVector(g.fontRenderContext, s) }
                if (op.spacing != 0f) {
                    for (gv in gvs) for (k in 0 until gv.numGlyphs) {
                        val p = gv.getGlyphPosition(k)
                        gv.setGlyphPosition(k, Point2D.Double(p.x + op.spacing * k, p.y))
                    }
                }
                val actual = gvs.sumOf { it.logicalBounds.width } .toFloat() + op.spacing * op.text.length
                val saved = g.transform
                g.translate(op.x.toDouble(), op.y.toDouble())
                if (actual > 0f && op.width > 0f && kotlin.math.abs(actual - op.width) > op.width * 0.002f) {
                    g.scale((op.width / actual).toDouble(), 1.0)
                }
                g.color = Color(op.color, true)
                var x = 0f
                for (gv in gvs) {
                    g.drawGlyphVector(gv, x, 0f)
                    x += gv.logicalBounds.width.toFloat() + op.spacing * gv.numGlyphs
                }
                g.transform = saved
            }
            is ImageOp -> {
                val img = image(op.image)
                if (img == null) {
                    g.color = Color(0xFFDDDDDD.toInt(), true)
                    g.fill(Rectangle2D.Float(op.rect.left, op.rect.top, op.rect.width, op.rect.height))
                    return
                }
                val saved = g.composite
                if (op.alpha < 1f) g.composite = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, op.alpha)
                when (img) {
                    is BufferedImage -> {
                        val img = if (op.grayscale || op.adjusted || op.chromaKey != null) adjusted(img, op) else img
                        val c = op.crop
                        val sx = if (c != null) (c.left * img.width).toInt() else 0
                        val sy = if (c != null) (c.top * img.height).toInt() else 0
                        val ex = if (c != null) ((1 - c.right) * img.width).toInt() else img.width
                        val ey = if (c != null) ((1 - c.bottom) * img.height).toInt() else img.height
                        val t = AffineTransform()
                        t.translate(op.rect.left.toDouble(), op.rect.top.toDouble())
                        t.scale(op.rect.width.toDouble() / (ex - sx).coerceAtLeast(1), op.rect.height.toDouble() / (ey - sy).coerceAtLeast(1))
                        val savedT = g.transform
                        g.transform(t)
                        g.drawImage(img, 0, 0, ex - sx, ey - sy, sx, sy, ex, ey, null)
                        g.transform = savedT
                    }
                    is com.eayd.arkive.doc.page.VectorImage -> {
                        val savedT = g.transform
                        val savedClip = g.clip
                        g.clip(Rectangle2D.Float(op.rect.left, op.rect.top, op.rect.width, op.rect.height))
                        g.translate(op.rect.left.toDouble(), op.rect.top.toDouble())
                        g.scale((op.rect.width / img.width).toDouble(), (op.rect.height / img.height).toDouble())
                        draw(g, img.content)
                        g.transform = savedT
                        g.clip = savedClip
                    }
                }
                g.composite = saved
            }
        }
    }

    private val fallbacks: List<Font> by lazy {
        listOf("/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf", "/usr/share/fonts/truetype/wqy/wqy-zenhei.ttc")
            .map { File(it) }.filter { it.isFile }.map { Font.createFont(Font.TRUETYPE_FONT, it) }
    }

    private fun fallbackRuns(font: Font, text: String): List<Pair<Font, String>> {
        if (fallbacks.isEmpty()) return listOf(font to text)
        val fbs = fallbacks.map { it.deriveFont(font.size2D) }
        val out = ArrayList<Pair<Font, String>>()
        val sb = StringBuilder()
        var cur: Font? = null
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val f = if (font.canDisplay(cp)) font else fbs.firstOrNull { it.canDisplay(cp) } ?: font
            if (f !== cur && sb.isNotEmpty()) { out.add(cur!! to sb.toString()); sb.setLength(0) }
            cur = f
            sb.appendCodePoint(cp)
            i += Character.charCount(cp)
        }
        if (sb.isNotEmpty()) out.add(cur!! to sb.toString())
        return out
    }

    private val images = java.util.WeakHashMap<ImageRef, Any>()

    fun image(ref: ImageRef): Any? = synchronized(images) {
        images.getOrPut(ref) {
            ref.vector ?: when (ref.format) {
                ImageFormat.RAW -> ref.pixels?.let { p ->
                    BufferedImage(p.width, p.height, BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, p.width, p.height, p.pixels, 0, p.width) }
                }
                ImageFormat.TIFF -> runCatching {
                    val p = Tiff.decode(ref.bytes, jpeg = { bytes -> jpeg(bytes) })
                    BufferedImage(p.width, p.height, BufferedImage.TYPE_INT_ARGB).also { it.setRGB(0, 0, p.width, p.height, p.pixels, 0, p.width) }
                }.getOrNull()
                else -> runCatching { ImageIO.read(ref.bytes.inputStream()) }.getOrNull()
            } ?: Unit
        }.takeIf { it != Unit }
    }

    fun jpeg(bytes: ByteArray): com.eayd.arkive.doc.graphics.ArgbImage? {
        val img = runCatching { ImageIO.read(bytes.inputStream()) }.getOrNull() ?: return null
        val px = IntArray(img.width * img.height)
        img.getRGB(0, 0, img.width, img.height, px, 0, img.width)
        return com.eayd.arkive.doc.graphics.ArgbImage(img.width, img.height, px)
    }

    private fun awt(m: Affine) = AffineTransform(m.a.toDouble(), m.b.toDouble(), m.c.toDouble(), m.d.toDouble(), m.e.toDouble(), m.f.toDouble())

    fun path(p: PathData): Path2D.Float {
        val out = Path2D.Float(if (p.evenOdd) Path2D.WIND_EVEN_ODD else Path2D.WIND_NON_ZERO)
        p.forEach(
            move = { x, y -> out.moveTo(x, y) },
            line = { x, y -> out.lineTo(x, y) },
            quad = { a, b, c, d -> out.quadTo(a, b, c, d) },
            cubic = { a, b, c, d, e, f -> out.curveTo(a, b, c, d, e, f) },
            close = { out.closePath() },
        )
        return out
    }

    private fun fractions(stops: FloatArray): FloatArray {
        val out = stops.copyOf()
        for (i in out.indices) {
            out[i] = out[i].coerceIn(0f, 1f)
            if (i > 0 && out[i] <= out[i - 1]) out[i] = (out[i - 1] + 1e-4f).coerceAtMost(1f)
        }
        return out
    }

    private fun paint(f: Fill): Paint = when (f) {
        is SolidFill -> Color(f.color, true)
        is LinearGradient -> {
            if (f.x0 == f.x1 && f.y0 == f.y1) Color(f.colors.last(), true)
            else {
                val fr = fractions(f.stops)
                if (fr.distinct().size != fr.size) Color(f.colors.last(), true)
                else LinearGradientPaint(Point2D.Float(f.x0, f.y0), Point2D.Float(f.x1, f.y1), fr, f.colors.map { Color(it, true) }.toTypedArray())
            }
        }
        is RadialGradient -> {
            val fr = fractions(f.stops)
            if (f.rx <= 0f || f.ry <= 0f || fr.distinct().size != fr.size) Color(f.colors.last(), true)
            else {
                val t = AffineTransform()
                t.translate(f.cx.toDouble(), f.cy.toDouble())
                t.scale(1.0, (f.ry / f.rx).toDouble())
                RadialGradientPaint(
                    Point2D.Float(0f, 0f), f.rx, Point2D.Float(0f, 0f), fr, f.colors.map { Color(it, true) }.toTypedArray(),
                    MultipleGradientPaint.CycleMethod.NO_CYCLE, MultipleGradientPaint.ColorSpaceType.SRGB, t,
                )
            }
        }
        is PatternFill -> {
            val tile = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
            for (y in 0 until 8) for (x in 0 until 8) {
                val on = (f.bits shr ((7 - y) * 8 + (7 - x))) and 1L == 1L
                tile.setRGB(x, y, if (on) f.foreground else f.background)
            }
            TexturePaint(tile, Rectangle2D.Float(0f, 0f, 8 * f.cell, 8 * f.cell))
        }
        is ImageFill -> {
            val img = image(f.image) as? BufferedImage
            if (img == null) Color(Argb.rgb(200, 200, 200)) else TexturePaint(img, Rectangle2D.Float(f.rect.left, f.rect.top, f.rect.width, f.rect.height))
        }
    }

    /** Gri tonlama ve parlaklık/karşıtlık uygulanmış kopya. */
    private fun adjusted(src: BufferedImage, op: ImageOp): BufferedImage {
        val out = BufferedImage(src.width, src.height, BufferedImage.TYPE_INT_ARGB)
        val k = op.contrastScale
        val off = (0.5f - 0.5f * k + op.brightness) * 255f
        for (y in 0 until src.height) for (x in 0 until src.width) {
            val p = src.getRGB(x, y)
            var r = (p shr 16) and 0xFF
            var g = (p shr 8) and 0xFF
            var b = p and 0xFF
            if (op.grayscale) { val l = (r * 0.299 + g * 0.587 + b * 0.114).toInt(); r = l; g = l; b = l }
            if (op.chromaKey != null && p and 0xFFFFFF == op.chromaKey and 0xFFFFFF) { out.setRGB(x, y, 0); continue }
            if (op.adjusted) {
                r = (r * k + off).toInt().coerceIn(0, 255)
                g = (g * k + off).toInt().coerceIn(0, 255)
                b = (b * k + off).toInt().coerceIn(0, 255)
            }
            out.setRGB(x, y, (p and -0x1000000) or (r shl 16) or (g shl 8) or b)
        }
        return out
    }
}
