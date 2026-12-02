package com.eayd.arkive.doc.drawingml

import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.xml.Xml
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import com.eayd.arkive.doc.xml.parseFloatOrNull
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

/** Şeklin bir yolu: dolgu türü (normal, açık, koyu ya da yok) ve çizilip çizilmeyeceği. */
class ShapePath(val path: PathData, val fill: FillMode, val stroke: Boolean)

enum class FillMode { Norm, None, Lighten, LightenLess, Darken, DarkenLess }

/** Hesaplanmış şekil: yollar ve metin alanı (şeklin koordinatlarında). */
class ShapeOutline(val paths: List<ShapePath>, val textLeft: Float, val textTop: Float, val textRight: Float, val textBottom: Float)

/**
 * DrawingML şekil geometrisi: hazır şekiller (presetShapeDefinitions.xml, ECMA-376) ve özel geometri (a:custGeom).
 * Kılavuz formülleri (*&#47;, +-, ?:, at2, sin …) hesaplanır, yollar şeklin genişlik ve yüksekliğine ölçeklenir.
 */
object ShapeGeometry {

    private val presets: Map<String, XmlNode> by lazy { loadPresets() }
    private val cache = ConcurrentHashMap<String, Boolean>()

    private fun loadPresets(): Map<String, XmlNode> {
        val stream = ShapeGeometry::class.java.getResourceAsStream("/com/eayd/arkive/doc/drawingml/presetShapeDefinitions.xml")
            ?: return emptyMap()
        val root = try {
            stream.use { Xml.parse(it.readBytes()) }
        } catch (e: Exception) {
            return emptyMap()
        }
        val out = HashMap<String, XmlNode>()
        for (k in root.kids) out[k.name] = k
        return out
    }

    fun hasPreset(name: String): Boolean = cache.getOrPut(name) { presets.containsKey(name) }

    /** Hazır şekil; bilinmeyen adda dikdörtgen. [adjust] şekildeki a:avLst değerleri. */
    fun preset(name: String?, w: Float, h: Float, adjust: Map<String, Float> = emptyMap()): ShapeOutline {
        val def = name?.let { presets[it] } ?: return rect(w, h)
        return evaluate(def, w, h, adjust)
    }

    /** a:custGeom. */
    fun custom(node: XmlNode, w: Float, h: Float): ShapeOutline = evaluate(node, w, h, emptyMap())

    fun rect(w: Float, h: Float): ShapeOutline =
        ShapeOutline(listOf(ShapePath(PathData.rect(0f, 0f, w, h), FillMode.Norm, true)), 0f, 0f, w, h)

    /** a:avLst içindeki a:gd değerleri ("val 50000"). */
    fun adjustments(avLst: XmlNode?): Map<String, Float> {
        avLst ?: return emptyMap()
        val out = HashMap<String, Float>()
        for (gd in avLst.children("a:gd")) {
            val n = gd["name"] ?: continue
            val f = gd["fmla"]?.trim() ?: continue
            if (f.startsWith("val ")) f.substring(4).trim().parseFloatOrNull()?.let { out[n] = it }
        }
        return out
    }

    private fun evaluate(def: XmlNode, w: Float, h: Float, adjust: Map<String, Float>): ShapeOutline {
        val vars = HashMap<String, Double>(64)
        val wd = w.toDouble()
        val hd = h.toDouble()
        vars["w"] = wd; vars["h"] = hd
        vars["l"] = 0.0; vars["t"] = 0.0; vars["r"] = wd; vars["b"] = hd
        vars["hc"] = wd / 2; vars["vc"] = hd / 2
        vars["ls"] = max(wd, hd); vars["ss"] = min(wd, hd)
        for (d in intArrayOf(2, 3, 4, 5, 6, 8, 10, 12, 16, 32)) {
            vars["wd$d"] = wd / d
            vars["hd$d"] = hd / d
            vars["ssd$d"] = min(wd, hd) / d
        }
        vars["cd2"] = 10_800_000.0; vars["cd4"] = 5_400_000.0; vars["cd8"] = 2_700_000.0
        vars["3cd4"] = 16_200_000.0; vars["3cd8"] = 8_100_000.0; vars["5cd8"] = 13_500_000.0; vars["7cd8"] = 18_900_000.0
        def.child("a:avLst")?.let { av ->
            for (gd in av.children("a:gd")) {
                val n = gd["name"] ?: continue
                vars[n] = adjust[n]?.toDouble() ?: formula(gd["fmla"], vars)
            }
        }
        for ((k, v) in adjust) if (!vars.containsKey(k)) vars[k] = v.toDouble()
        def.child("a:gdLst")?.let { gl ->
            for (gd in gl.children("a:gd")) {
                val n = gd["name"] ?: continue
                vars[n] = formula(gd["fmla"], vars)
            }
        }
        fun value(s: String?): Double {
            if (s == null) return 0.0
            return s.parseDoubleOrNull() ?: vars[s] ?: 0.0
        }
        val paths = ArrayList<ShapePath>()
        val list = def.child("a:pathLst")
        if (list != null) for (p in list.children("a:path")) {
            val pw = p["w"]?.parseDoubleOrNull()?.takeIf { it > 0 }
            val ph = p["h"]?.parseDoubleOrNull()?.takeIf { it > 0 }
            val sx = if (pw != null) wd / pw else 1.0
            val sy = if (ph != null) hd / ph else 1.0
            val b = PathBuilder()
            for (cmd in p.kids) {
                val pts = cmd.children("a:pt")
                fun px(i: Int) = (value(pts.getOrNull(i)?.get("x")) * sx).toFloat()
                fun py(i: Int) = (value(pts.getOrNull(i)?.get("y")) * sy).toFloat()
                when (cmd.name) {
                    "a:moveTo" -> b.moveTo(px(0), py(0))
                    "a:lnTo" -> b.lineTo(px(0), py(0))
                    "a:quadBezTo" -> b.quadTo(px(0), py(0), px(1), py(1))
                    "a:cubicBezTo" -> b.cubicTo(px(0), py(0), px(1), py(1), px(2), py(2))
                    "a:arcTo" -> b.arcToOoxml(
                        (value(cmd["wR"]) * sx).toFloat(), (value(cmd["hR"]) * sy).toFloat(),
                        (value(cmd["stAng"]) / 60_000.0).toFloat(), (value(cmd["swAng"]) / 60_000.0).toFloat(),
                    )
                    "a:close" -> b.close()
                }
            }
            val fill = when (p["fill"]) {
                "none" -> FillMode.None
                "lighten" -> FillMode.Lighten
                "lightenLess" -> FillMode.LightenLess
                "darken" -> FillMode.Darken
                "darkenLess" -> FillMode.DarkenLess
                else -> FillMode.Norm
            }
            val stroke = p["stroke"]?.let { it != "0" && it != "false" } ?: true
            paths.add(ShapePath(b.build(), fill, stroke))
        }
        val rect = def.child("a:rect")
        val tl = rect?.let { value(it["l"]) } ?: 0.0
        val tt = rect?.let { value(it["t"]) } ?: 0.0
        val tr = rect?.let { value(it["r"]) } ?: wd
        val tb = rect?.let { value(it["b"]) } ?: hd
        if (paths.isEmpty()) return rect(w, h)
        return ShapeOutline(paths, tl.toFloat(), tt.toFloat(), tr.toFloat(), tb.toFloat())
    }

    /** Kılavuz formülü. Açılar 60000'de bir derece. */
    private fun formula(f: String?, vars: Map<String, Double>): Double {
        if (f == null) return 0.0
        val parts = f.trim().split(RX_SHAPEGEOMETRY_1)
        fun a(i: Int): Double {
            val s = parts.getOrNull(i) ?: return 0.0
            return s.parseDoubleOrNull() ?: vars[s] ?: 0.0
        }
        fun rad(v: Double) = Math.toRadians(v / 60_000.0)
        return when (parts[0]) {
            "val" -> a(1)
            "*/" -> if (a(3) == 0.0) 0.0 else a(1) * a(2) / a(3)
            "+-" -> a(1) + a(2) - a(3)
            "+/" -> if (a(3) == 0.0) 0.0 else (a(1) + a(2)) / a(3)
            "?:" -> if (a(1) > 0) a(2) else a(3)
            "abs" -> abs(a(1))
            "at2" -> Math.toDegrees(atan2(a(2), a(1))) * 60_000.0
            "cat2" -> a(1) * cos(atan2(a(3), a(2)))
            "sat2" -> a(1) * sin(atan2(a(3), a(2)))
            "cos" -> a(1) * cos(rad(a(2)))
            "sin" -> a(1) * sin(rad(a(2)))
            "tan" -> a(1) * tan(rad(a(2)))
            "max" -> max(a(1), a(2))
            "min" -> min(a(1), a(2))
            "mod" -> sqrt(a(1) * a(1) + a(2) * a(2) + a(3) * a(3))
            "pin" -> if (a(2) < a(1)) a(1) else if (a(2) > a(3)) a(3) else a(2)
            "sqrt" -> sqrt(max(0.0, a(1)))
            else -> parts[0].parseDoubleOrNull() ?: 0.0
        }
    }
}

private val RX_SHAPEGEOMETRY_1 = Regex("\\s+")
