package com.eayd.arkive.doc.odf

import com.eayd.arkive.doc.drawingml.FillMode
import com.eayd.arkive.doc.drawingml.ShapeGeometry
import com.eayd.arkive.doc.drawingml.ShapeOutline
import com.eayd.arkive.doc.drawingml.ShapePath
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/**
 * ODF özel şekil geometrisi (draw:enhanced-geometry): görünüm kutusu, alt yol boyutları, tutamak değerleri
 * (draw:modifiers), denklemler, yol komutları, metin alanı ve aynalama. Yol yazılmamışsa draw:type adı hazır
 * DrawingML şekline eşlenir.
 */
internal object EnhancedGeometry {

    /** Şeklin [w] x [h] noktalık kutudaki yolları ve metin alanı. [hasFill]/[hasStroke] denklemlerdeki değerlerdir. */
    fun outline(geo: XmlNode?, w: Float, h: Float, hasFill: Boolean = true, hasStroke: Boolean = true): ShapeOutline {
        val path = geo?.get("drawooo:enhanced-path") ?: geo?.get("draw:enhanced-path")
        val raw = if (geo == null || path.isNullOrBlank()) {
            ShapeGeometry.preset(presetName(geo?.get("draw:type")), w, h)
        } else {
            try {
                Evaluator(geo, w, h, hasFill, hasStroke).run(path)
            } catch (e: RuntimeException) {
                ShapeGeometry.rect(w, h)
            }
        }
        val flipH = geo?.get("draw:mirror-horizontal") == "true"
        val flipV = geo?.get("draw:mirror-vertical") == "true"
        if (!flipH && !flipV) return raw
        val m = Affine(a = if (flipH) -1f else 1f, d = if (flipV) -1f else 1f, e = if (flipH) w else 0f, f = if (flipV) h else 0f)
        val l = if (flipH) w - raw.textRight else raw.textLeft
        val r = if (flipH) w - raw.textLeft else raw.textRight
        val t = if (flipV) h - raw.textBottom else raw.textTop
        val b = if (flipV) h - raw.textTop else raw.textBottom
        return ShapeOutline(raw.paths.map { ShapePath(it.path.transform(m), it.fill, it.stroke) }, l, t, r, b)
    }

    /** draw:type → DrawingML hazır şekil adı ("ooxml-" önekli adlar olduğu gibi). */
    fun presetName(type: String?): String {
        val t = type.orEmpty()
        return when {
            t.startsWith("ooxml-") -> t.removePrefix("ooxml-").takeIf { ShapeGeometry.hasPreset(it) } ?: "rect"
            t == "ellipse" || t == "circle" -> "ellipse"
            t == "round-rectangle" || t == "round-quadrat" -> "roundRect"
            t == "isosceles-triangle" -> "triangle"
            t == "right-triangle" -> "rtTriangle"
            t == "right-arrow" -> "rightArrow"
            t == "left-arrow" -> "leftArrow"
            t == "up-arrow" -> "upArrow"
            t == "down-arrow" -> "downArrow"
            t == "left-right-arrow" -> "leftRightArrow"
            t == "up-down-arrow" -> "upDownArrow"
            t == "star4" || t == "star5" || t == "star6" || t == "star8" || t == "star12" || t == "star24" -> t
            t == "cross" -> "plus"
            t == "flowchart-process" -> "flowChartProcess"
            t == "flowchart-decision" -> "flowChartDecision"
            t == "flowchart-terminator" -> "flowChartTerminator"
            t == "flowchart-connector" -> "flowChartConnector"
            t == "pentagon" -> "homePlate"
            ShapeGeometry.hasPreset(t) -> t
            else -> "rect"
        }
    }

    private class Sub(val path: PathBuilder) {
        var noFill = false
        var noStroke = false
        var mode = FillMode.Norm
        var open = false
        var any = false
    }

    private class Evaluator(geo: XmlNode, private val w: Float, private val h: Float, hasFill: Boolean, hasStroke: Boolean) {
        private val vb = numbers(geo["svg:viewBox"]).takeIf { it.size == 4 } ?: doubleArrayOf(0.0, 0.0, 21600.0, 21600.0)
        private val sub = numbers(geo["drawooo:sub-view-size"] ?: geo["draw:sub-view-size"] ?: geo["loext:sub-view-size"])
        private val modifiers = numbers(geo["draw:modifiers"])
        private val equations = HashMap<String, String>()
        private val cache = HashMap<String, Double>()
        private val busy = HashSet<String>()
        private val type = geo["draw:type"].orEmpty()
        private val ooxml = type.startsWith("ooxml")
        private val binary = type.startsWith("mso")
        private val fullEllipse = type in PRESETS_WITH_U
        private val names = mapOf(
            "left" to vb[0], "top" to vb[1], "right" to vb[0] + vb[2], "bottom" to vb[1] + vb[3],
            "width" to vb[2], "height" to vb[3], "logwidth" to w * 2540.0 / 72.0, "logheight" to h * 2540.0 / 72.0,
            "xstretch" to (geo["draw:path-stretchpoint-x"]?.parseDoubleOrNull() ?: 0.0),
            "ystretch" to (geo["draw:path-stretchpoint-y"]?.parseDoubleOrNull() ?: 0.0),
            "hasfill" to if (hasFill) 1.0 else 0.0, "hasstroke" to if (hasStroke) 1.0 else 0.0, "pi" to PI,
        )
        private var sx = 1.0
        private var sy = 1.0
        private var ox = 0.0
        private var oy = 0.0
        private val textAreas = geo["draw:text-areas"]

        init {
            for (e in geo.children("draw:equation")) e["draw:name"]?.let { equations[it] = e["draw:formula"] ?: "0" }
        }

        private fun pathSize(index: Int) {
            val subW = sub.getOrNull(index * 2)
            val subH = sub.getOrNull(index * 2 + 1)
            val cw = if (subW != null && subH != null) abs(subW) else vb[2]
            val ch = if (subW != null && subH != null) abs(subH) else vb[3]
            ox = if (subW != null) 0.0 else vb[0]
            oy = if (subH != null) 0.0 else vb[1]
            sx = if (cw == 0.0) 72.0 / 2540.0 else w / cw
            sy = if (ch == 0.0) 72.0 / 2540.0 else h / ch
        }

        private fun x(v: Double): Float = ((v - ox) * sx).toFloat()
        private fun y(v: Double): Float = ((v - oy) * sy).toFloat()

        fun equation(name: String): Double {
            cache[name]?.let { return it }
            val src = equations[name] ?: return 0.0
            if (!busy.add(name) || busy.size > 400) return 0.0
            val v = try { Expr(src).parse() } finally { busy.remove(name) }
            val out = if (v.isNaN() || v.isInfinite()) 0.0 else v
            cache[name] = out
            return out
        }

        /** Yol parametresi: sayı, ?denklem, $tutamak ya da ad. */
        fun value(token: String): Double = when {
            token.startsWith("?") -> equation(token.substring(1))
            token.startsWith("$") -> modifiers.getOrElse(token.substring(1).toIntOrNull() ?: -1) { 0.0 }
            token.isNotEmpty() && (token[0].isLetter()) -> names[token] ?: 0.0
            else -> token.parseDoubleOrNull() ?: 0.0
        }

        fun run(path: String): ShapeOutline {
            val tokens = tokenize(path)
            val subs = ArrayList<Sub>()
            var index = 0
            pathSize(0)
            var cur = Sub(PathBuilder())
            var px = 0f
            var py = 0f
            var startX = 0f
            var startY = 0f
            fun finish() {
                if (cur.any) subs.add(cur)
                index++
                pathSize(index)
                cur = Sub(PathBuilder())
            }
            var i = 0
            var cmd = ' '
            fun has(n: Int): Boolean {
                if (i + n > tokens.size) return false
                for (k in 0 until n) if (isCommand(tokens[i + k])) return false
                return true
            }
            fun num(): Double = value(tokens[i++])
            fun move(nx: Float, ny: Float) {
                cur.path.moveTo(nx, ny)
                px = nx; py = ny; startX = nx; startY = ny
                cur.any = true
                cur.open = true
            }
            fun line(nx: Float, ny: Float) {
                if (!cur.any) move(px, py)
                cur.path.lineTo(nx, ny)
                px = nx; py = ny
            }
            var steps = 0
            while (i < tokens.size && steps++ < 200_000) {
                val t = tokens[i]
                if (isCommand(t)) { cmd = t[0]; i++ } else if (cmd == ' ') { i++; continue }
                when (cmd) {
                    'M' -> {
                        if (!has(2)) { skipParams(tokens, i).also { i = it }; continue }
                        move(x(num()), y(num()))
                        while (has(2)) line(x(num()), y(num()))
                    }
                    'L' -> while (has(2)) line(x(num()), y(num()))
                    'C' -> while (has(6)) {
                        if (!cur.any) move(px, py)
                        val x1 = x(num()); val y1 = y(num()); val x2 = x(num()); val y2 = y(num()); val x3 = x(num()); val y3 = y(num())
                        cur.path.cubicTo(x1, y1, x2, y2, x3, y3)
                        px = x3; py = y3
                    }
                    'Q' -> while (has(4)) {
                        if (!cur.any) move(px, py)
                        val x1 = x(num()); val y1 = y(num()); val x2 = x(num()); val y2 = y(num())
                        cur.path.quadTo(x1, y1, x2, y2)
                        px = x2; py = y2
                    }
                    'Z' -> {
                        if (cur.any) {
                            cur.path.close()
                            cur.open = false
                            px = startX; py = startY
                        }
                    }
                    'N' -> finish()
                    'F' -> cur.noFill = true
                    'S' -> cur.noStroke = true
                    'H' -> cur.mode = FillMode.Darken
                    'I' -> cur.mode = FillMode.DarkenLess
                    'J' -> cur.mode = FillMode.Lighten
                    'K' -> cur.mode = FillMode.LightenLess
                    'T', 'U' -> while (has(6)) {
                        val cx = x(num()); val cy = y(num())
                        val wr = abs(num()); val hr = abs(num())
                        val rx = (wr * sx).toFloat(); val ry = (hr * sy).toFloat()
                        val a0 = num(); val a1 = num()
                        if (rx <= 0f && ry <= 0f) continue
                        val start: Double
                        val sweep: Double
                        when {
                            binary -> {
                                val scale = if (type == "mso-spt143") 1.0 else 65536.0
                                start = -a0 / scale
                                sweep = -a1 / scale
                            }
                            fullEllipse -> { start = 0.0; sweep = 360.0 }
                            abs(abs(a1 - a0) - 360.0) < 1e-9 -> { start = circleAngle(wr, hr, a0); sweep = 360.0 }
                            else -> {
                                start = circleAngle(wr, hr, a0)
                                var e = circleAngle(wr, hr, a1) - start
                                if (e < 0) e += 360.0
                                sweep = e
                            }
                        }
                        val r0 = Math.toRadians(start)
                        val sxp = cx + rx * cos(r0).toFloat()
                        val syp = cy + ry * sin(r0).toFloat()
                        if (cmd == 'U' || !cur.any) move(sxp, syp) else line(sxp, syp)
                        cur.path.arc(cx, cy, rx, ry, start.toFloat(), sweep.toFloat(), connect = true)
                        px = cur.path.x; py = cur.path.y
                    }
                    'A', 'B', 'W', 'V' -> while (has(8)) {
                        val x1 = x(num()); val y1 = y(num()); val x2 = x(num()); val y2 = y(num())
                        val x3 = x(num()); val y3 = y(num()); val x4 = x(num()); val y4 = y(num())
                        val l = minOf(x1, x2); val r = maxOf(x1, x2); val tp = minOf(y1, y2); val b = maxOf(y1, y2)
                        val cx = (l + r) / 2; val cy = (tp + b) / 2
                        val rx = (r - l) / 2; val ry = (b - tp) / 2
                        if (rx <= 0f || ry <= 0f) {
                            if (cmd == 'B' || cmd == 'V' || !cur.any) move(x3, y3) else line(x3, y3)
                            line(x4, y4)
                            continue
                        }
                        val t0 = atan2(((y3 - cy) / ry).toDouble(), ((x3 - cx) / rx).toDouble())
                        val t1 = atan2(((y4 - cy) / ry).toDouble(), ((x4 - cx) / rx).toDouble())
                        val clockwise = cmd == 'W' || cmd == 'V'
                        var sweep = t1 - t0
                        if (clockwise) { while (sweep <= 1e-9) sweep += 2 * PI } else { while (sweep >= -1e-9) sweep -= 2 * PI }
                        val sxp = cx + rx * cos(t0).toFloat()
                        val syp = cy + ry * sin(t0).toFloat()
                        if (cmd == 'B' || cmd == 'V' || !cur.any) move(sxp, syp) else line(sxp, syp)
                        cur.path.arc(cx, cy, rx, ry, Math.toDegrees(t0).toFloat(), Math.toDegrees(sweep).toFloat(), connect = true)
                        px = cur.path.x; py = cur.path.y
                    }
                    'X', 'Y' -> {
                        var horizontal = cmd == 'X'
                        while (has(2)) {
                            if (!cur.any) move(px, py)
                            val nx = x(num()); val ny = y(num())
                            val k = 0.5522848f
                            if (horizontal) cur.path.cubicTo(px + k * (nx - px), py, nx, ny + k * (py - ny), nx, ny)
                            else cur.path.cubicTo(px, py + k * (ny - py), nx + k * (px - nx), ny, nx, ny)
                            px = nx; py = ny
                            horizontal = !horizontal
                        }
                    }
                    'G' -> while (has(4)) {
                        if (!cur.any) move(px, py)
                        val wr = abs((num() * sx).toFloat()); val hr = abs((num() * sy).toFloat())
                        val st = angle(num()); val sw = angle(num())
                        cur.path.arcToOoxml(wr, hr, st, sw)
                        px = cur.path.x; py = cur.path.y
                    }
                    else -> i = skipParams(tokens, i)
                }
            }
            if (cur.any) subs.add(cur)
            val paths = subs.map { s ->
                val fill = when {
                    s.noFill -> FillMode.None
                    s.open && s.noStroke && !ooxml -> FillMode.None
                    else -> s.mode
                }
                ShapePath(s.path.build(evenOdd = true), fill, !s.noStroke)
            }
            pathSize(0)
            val area = textArea()
            return ShapeOutline(paths, area[0], area[1], area[2], area[3])
        }

        private fun textArea(): FloatArray {
            val t = textAreas?.let { tokenize(it) }?.filter { !isCommand(it) }
            if (t == null || t.size < 4) return floatArrayOf(0f, 0f, w, h)
            val l = x(value(t[0])); val tp = y(value(t[1])); val r = x(value(t[2])); val b = y(value(t[3]))
            return floatArrayOf(minOf(l, r), minOf(tp, b), maxOf(l, r), maxOf(tp, b))
        }

        private fun skipParams(tokens: List<String>, from: Int): Int {
            var k = from
            while (k < tokens.size && !isCommand(tokens[k])) k++
            return k
        }

        /** Denklem: + - * / ( ), sayılar, ?ad, $n, adlar ve abs sqrt sin cos tan atan atan2 min max if. */
        private inner class Expr(private val s: String) {
            private var i = 0
            private var depth = 0

            fun parse(): Double = add()

            private fun ws() {
                while (i < s.length && s[i].isWhitespace()) i++
            }

            private fun add(): Double {
                var v = mul()
                while (true) {
                    ws()
                    if (i >= s.length) return v
                    when (s[i]) {
                        '+' -> { i++; v += mul() }
                        '-' -> { i++; v -= mul() }
                        else -> return v
                    }
                }
            }

            private fun mul(): Double {
                var v = unary()
                while (true) {
                    ws()
                    if (i >= s.length) return v
                    when (s[i]) {
                        '*' -> { i++; v *= unary() }
                        '/' -> { i++; val d = unary(); v = if (d == 0.0) 0.0 else v / d }
                        else -> return v
                    }
                }
            }

            private fun unary(): Double {
                ws()
                if (i < s.length && s[i] == '-') { i++; return -unary() }
                if (i < s.length && s[i] == '+') { i++; return unary() }
                return primary()
            }

            private fun primary(): Double {
                ws()
                if (i >= s.length || ++depth > 200) return 0.0
                try {
                    val c = s[i]
                    return when {
                        c == '(' -> {
                            i++
                            val v = add()
                            ws()
                            if (i < s.length && s[i] == ')') i++
                            v
                        }
                        c == '?' -> { i++; equation(name()) }
                        c == '$' -> {
                            i++
                            val start = i
                            while (i < s.length && s[i].isDigit()) i++
                            modifiers.getOrElse(s.substring(start, i).toIntOrNull() ?: -1) { 0.0 }
                        }
                        c.isDigit() || c == '.' -> number()
                        c.isLetter() -> {
                            val n = name()
                            ws()
                            if (i < s.length && s[i] == '(') {
                                i++
                                val args = ArrayList<Double>()
                                while (i < s.length) {
                                    args.add(add())
                                    ws()
                                    if (i < s.length && s[i] == ',') { i++; continue }
                                    if (i < s.length && s[i] == ')') i++
                                    break
                                }
                                func(n, args)
                            } else {
                                names[n] ?: 0.0
                            }
                        }
                        else -> { i++; 0.0 }
                    }
                } finally {
                    depth--
                }
            }

            private fun name(): String {
                val start = i
                while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_')) i++
                return s.substring(start, i)
            }

            private fun number(): Double {
                val start = i
                while (i < s.length && (s[i].isDigit() || s[i] == '.')) i++
                if (i < s.length && (s[i] == 'e' || s[i] == 'E')) {
                    val save = i
                    i++
                    if (i < s.length && (s[i] == '+' || s[i] == '-')) i++
                    if (i < s.length && s[i].isDigit()) { while (i < s.length && s[i].isDigit()) i++ } else i = save
                }
                return s.substring(start, i).parseDoubleOrNull() ?: 0.0
            }

            private fun func(n: String, a: List<Double>): Double {
                fun arg(k: Int) = a.getOrElse(k) { 0.0 }
                return when (n) {
                    "abs" -> abs(arg(0))
                    "sqrt" -> if (arg(0) > 0) sqrt(arg(0)) else 0.0
                    "sin" -> sin(arg(0))
                    "cos" -> cos(arg(0))
                    "tan" -> tan(arg(0))
                    "atan" -> atan(arg(0))
                    "atan2" -> atan2(arg(0), arg(1))
                    "min" -> minOf(arg(0), arg(1))
                    "max" -> maxOf(arg(0), arg(1))
                    "if" -> if (arg(0) > 0) arg(1) else arg(2)
                    else -> 0.0
                }
            }
        }
    }

    /** Görünen açıyı (derece, saat yönünde) elipsin parametrik açısına çevirir; [0, 360). */
    private fun circleAngle(wr: Double, hr: Double, deg: Double): Double {
        var a = deg % 360.0
        if (a < 0) a += 360.0
        if (a == 0.0 || a == 90.0 || a == 180.0 || a == 270.0) return a
        val r = Math.toRadians(a)
        var out = Math.toDegrees(atan2(wr * sin(r), hr * cos(r)))
        if (out < 0) out += 360.0
        return out
    }

    /** U komutunun her zaman tam elips çizdiği LibreOffice hazır şekilleri. */
    private val PRESETS_WITH_U = setOf(
        "ellipse", "ring", "smiley", "sun", "forbidden", "flowchart-connector", "flowchart-summing-junction", "flowchart-or", "cloud-callout",
    )

    /**
     * Eski Office şekillerinin dolgu tonları (LibreOffice nColorData): en üst 4 bit renk sayısı, sonraki her 4 bit bir
     * dolgulu alt yolun yüzde on adımlı işaretli parlaklık değişimi. "col-" önekli türler değeri adında taşır.
     */
    fun colorData(type: String?): Long {
        val t = type ?: return 0L
        return when (t) {
            "can" -> 0x20400000L
            "cube" -> 0x302e0000L
            "quad-bevel", "mso-spt189", "col-502ad400" -> 0x502ce400L
            "mso-spt190" -> 0x702ce4ceL
            "mso-spt192" -> 0x702ce4c5L
            "mso-spt198" -> 0x702ce4ecL
            "mso-spt191", "mso-spt193", "mso-spt194", "mso-spt195", "mso-spt196", "mso-spt197", "mso-spt199", "mso-spt200" -> 0x602ce4c0L
            "paper", "smiley" -> 0x20e00000L
            "mso-spt102", "mso-spt103", "mso-spt104", "mso-spt105" -> 0x20d00000L
            "mso-spt53", "mso-spt54", "mso-spt107", "mso-spt108", "vertical-scroll", "horizontal-scroll" -> 0x30ee0000L
            "col-60da8460" -> 0x60ecc240L
            else -> if (t.startsWith("col-")) t.substring(4).toLongOrNull(16) ?: 0L else 0L
        }
    }

    /** [data] içinde [index]. dolgulu alt yolun parlaklık değişimi (yüzde, -80..70). */
    fun luminance(data: Long, index: Int): Int {
        val count = (data ushr 28).toInt() and 0xF
        if (count == 0) return 0
        val i = minOf(index, count - 1)
        val nib = (((data shl ((1 + i) * 4)) and 0xFFFFFFFFL) ushr 28).toInt() and 0xF
        val signed = if (nib >= 8) nib - 16 else nib
        return signed * 10
    }

    /** arcangleto açısı: derece ya da (büyükse) DrawingML'in 1/60000 derecesi. */
    private fun angle(v: Double): Float = (if (abs(v) > 3600.0) v / 60_000.0 else v).toFloat()

    private fun isCommand(t: String): Boolean = t.length == 1 && t[0] in 'A'..'Z'

    /** Yol metni: komut harfleri ve parametreler (boşluk ya da virgülle ayrılmış; harfler bitişik olabilir). */
    private fun tokenize(s: String): List<String> {
        val out = ArrayList<String>()
        var i = 0
        while (i < s.length) {
            val c = s[i]
            when {
                c.isWhitespace() || c == ',' -> i++
                c in 'A'..'Z' -> { out.add(c.toString()); i++ }
                c == '?' || c == '$' || c.isLetter() -> {
                    val start = i
                    i++
                    while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_') && !(c.isLetter() && s[i] in 'A'..'Z')) i++
                    out.add(s.substring(start, i))
                }
                c.isDigit() || c == '-' || c == '+' || c == '.' -> {
                    val start = i
                    i++
                    while (i < s.length && (s[i].isDigit() || s[i] == '.' || ((s[i] == 'e' || s[i] == 'E') && i + 1 < s.length && (s[i + 1].isDigit() || s[i + 1] == '-')) ||
                            ((s[i] == '-' || s[i] == '+') && (s[i - 1] == 'e' || s[i - 1] == 'E')))) i++
                    out.add(s.substring(start, i))
                }
                else -> i++
            }
        }
        return out
    }

    private fun numbers(v: String?): DoubleArray {
        if (v.isNullOrBlank()) return DoubleArray(0)
        return v.trim().split(RX_SPACE).mapNotNull { it.parseDoubleOrNull() }.toDoubleArray()
    }

    private val RX_SPACE = Regex("[\\s,]+")
}
