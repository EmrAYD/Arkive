package com.eayd.arkive.doc.ooxml

import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.xml.XmlNode
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Office teması: renk şeması, başlık/gövde yazı tipleri ve biçim şeması (dolgu, çizgi, arka plan stilleri).
 * [map] sunularda bg1/tx1 gibi adları şemadaki renklere eşler.
 */
class Theme(
    val colors: Map<String, Int>,
    val majorFont: String?,
    val minorFont: String?,
    val majorEastAsia: String? = null,
    val minorEastAsia: String? = null,
    val fillStyles: List<XmlNode> = emptyList(),
    val lineStyles: List<XmlNode> = emptyList(),
    val backgroundStyles: List<XmlNode> = emptyList(),
    val map: Map<String, String> = DEFAULT_MAP,
    val effectStyles: List<XmlNode> = emptyList(),
) {
    /** Şema adı ya da eşlenmiş ad (bg1, tx1, accent1, dk1 …) → renk. */
    fun color(name: String): Int? {
        colors[name]?.let { return it }
        val mapped = map[name] ?: when (name) {
            "dark1", "text1" -> "dk1"
            "light1", "background1" -> "lt1"
            "dark2", "text2" -> "dk2"
            "light2", "background2" -> "lt2"
            "hyperlink" -> "hlink"
            "followedHyperlink" -> "folHlink"
            else -> null
        } ?: return null
        return colors[mapped] ?: colors[map[mapped] ?: return null]
    }

    /** Tema yazı tipi başvurusu (+mj-lt, +mn-lt, majorHAnsi …) → yazı tipi adı. */
    fun font(ref: String?): String? {
        val r = ref ?: return null
        return when {
            r == "+mj-lt" || r.startsWith("major") && !r.contains("EastAsia") && !r.contains("Bidi") -> majorFont
            r == "+mn-lt" || r.startsWith("minor") && !r.contains("EastAsia") && !r.contains("Bidi") -> minorFont
            r == "+mj-ea" || r == "majorEastAsia" -> majorEastAsia ?: majorFont
            r == "+mn-ea" || r == "minorEastAsia" -> minorEastAsia ?: minorFont
            r.startsWith("+mj") -> majorFont
            r.startsWith("+mn") -> minorFont
            else -> r
        }
    }

    fun withMap(newMap: Map<String, String>): Theme =
        Theme(colors, majorFont, minorFont, majorEastAsia, minorEastAsia, fillStyles, lineStyles, backgroundStyles, newMap, effectStyles)

    companion object {
        val DEFAULT_MAP = mapOf(
            "bg1" to "lt1", "tx1" to "dk1", "bg2" to "lt2", "tx2" to "dk2",
            "accent1" to "accent1", "accent2" to "accent2", "accent3" to "accent3", "accent4" to "accent4",
            "accent5" to "accent5", "accent6" to "accent6", "hlink" to "hlink", "folHlink" to "folHlink",
        )

        /** Office 2013-2022 varsayılan teması. */
        val OFFICE = Theme(
            colors = mapOf(
                "dk1" to Argb.BLACK, "lt1" to Argb.WHITE, "dk2" to 0xFF44546A.toInt(), "lt2" to 0xFFE7E6E6.toInt(),
                "accent1" to 0xFF4472C4.toInt(), "accent2" to 0xFFED7D31.toInt(), "accent3" to 0xFFA5A5A5.toInt(),
                "accent4" to 0xFFFFC000.toInt(), "accent5" to 0xFF5B9BD5.toInt(), "accent6" to 0xFF70AD47.toInt(),
                "hlink" to 0xFF0563C1.toInt(), "folHlink" to 0xFF954F72.toInt(),
            ),
            majorFont = "Calibri Light",
            minorFont = "Calibri",
        )

        fun parse(root: XmlNode?): Theme {
            root ?: return OFFICE
            val elements = root.child("a:themeElements") ?: return OFFICE
            val colors = HashMap<String, Int>()
            elements.child("a:clrScheme")?.let { scheme ->
                for (c in scheme.kids) {
                    val inner = c.kids.firstOrNull() ?: continue
                    val v = when (inner.name) {
                        "a:sysClr" -> Argb.parseHex(inner["lastClr"]) ?: if (inner["val"] == "window") Argb.WHITE else Argb.BLACK
                        "a:srgbClr" -> Argb.parseHex(inner["val"])
                        else -> DrawingColor.parse(inner, OFFICE)
                    }
                    if (v != null) colors[c.localName] = v
                }
            }
            val fonts = elements.child("a:fontScheme")
            val fmt = elements.child("a:fmtScheme")
            return Theme(
                colors = if (colors.isEmpty()) OFFICE.colors else colors,
                majorFont = fonts?.path("a:majorFont", "a:latin")?.get("typeface")?.takeIf { it.isNotEmpty() } ?: "Calibri Light",
                minorFont = fonts?.path("a:minorFont", "a:latin")?.get("typeface")?.takeIf { it.isNotEmpty() } ?: "Calibri",
                majorEastAsia = fonts?.path("a:majorFont", "a:ea")?.get("typeface")?.takeIf { it.isNotEmpty() },
                minorEastAsia = fonts?.path("a:minorFont", "a:ea")?.get("typeface")?.takeIf { it.isNotEmpty() },
                fillStyles = fmt?.child("a:fillStyleLst")?.kids.orEmpty(),
                lineStyles = fmt?.child("a:lnStyleLst")?.kids.orEmpty(),
                backgroundStyles = fmt?.child("a:bgFillStyleLst")?.kids.orEmpty(),
                effectStyles = fmt?.child("a:effectStyleLst")?.kids.orEmpty(),
            )
        }
    }
}

/** DrawingML renkleri: srgbClr, schemeClr, sysClr, prstClr, scrgbClr, hslClr ve değiştiricileri. */
object DrawingColor {

    private val COLOR_ELEMENTS = setOf("a:srgbClr", "a:schemeClr", "a:sysClr", "a:prstClr", "a:scrgbClr", "a:hslClr")

    /** [node] bir dolgu (a:solidFill gibi) ya da doğrudan renk elemanı; [placeholder] phClr yerine geçecek renk. */
    fun parse(node: XmlNode?, theme: Theme, placeholder: Int? = null): Int? {
        node ?: return null
        val el = if (node.name in COLOR_ELEMENTS) node else node.kids.firstOrNull { it.name in COLOR_ELEMENTS } ?: return null
        val base = when (el.name) {
            "a:srgbClr" -> Argb.parseHex(el["val"])
            "a:schemeClr" -> {
                val v = el["val"] ?: return null
                if (v == "phClr") placeholder ?: Argb.BLACK else theme.color(v)
            }
            "a:sysClr" -> Argb.parseHex(el["lastClr"]) ?: SYSTEM[el["val"]] ?: Argb.BLACK
            "a:prstClr" -> PRESET[el["val"]] ?: com.eayd.arkive.doc.page.CssColor.parse(el["val"])
            "a:scrgbClr" -> {
                fun ch(k: String) = toSrgb((el[k]?.toIntOrNull() ?: 0) / 100_000f)
                Argb.rgb(ch("r"), ch("g"), ch("b"))
            }
            "a:hslClr" -> {
                val h = (el["hue"]?.toIntOrNull() ?: 0) / 60_000f
                val s = (el["sat"]?.toIntOrNull() ?: 0) / 100_000f
                val l = (el["lum"]?.toIntOrNull() ?: 0) / 100_000f
                com.eayd.arkive.doc.page.CssColor.hsl(h, s, l)
            }
            else -> null
        } ?: return null
        return modify(base, el)
    }

    /** Renk elemanının çocukları olan değiştiricileri sırayla uygular. */
    fun modify(color: Int, el: XmlNode): Int {
        var c = color
        for (m in el.kids) {
            val raw = m["val"]?.toIntOrNull()
            val v = (raw ?: 0) / 100_000f
            c = when (m.name) {
                "a:lumMod" -> hsl(c) { h, s, l -> Triple(h, s, l * v) }
                "a:lumOff" -> hsl(c) { h, s, l -> Triple(h, s, l + v) }
                "a:satMod" -> hsl(c) { h, s, l -> Triple(h, s * v, l) }
                "a:satOff" -> hsl(c) { h, s, l -> Triple(h, s + v, l) }
                "a:hueMod" -> hsl(c) { h, s, l -> Triple((h * v) % 1f, s, l) }
                "a:hueOff" -> hsl(c) { h, s, l -> Triple(((h + (raw ?: 0) / 21_600_000f) % 1f + 1f) % 1f, s, l) }
                "a:tint" -> linear(c) { it * v + (1 - v) }
                "a:shade" -> linear(c) { it * v }
                "a:alpha" -> (c and 0x00FFFFFF) or ((v.coerceIn(0f, 1f) * 255).roundToInt() shl 24)
                "a:alphaMod" -> Argb.withAlpha(c, v)
                "a:alphaOff" -> (c and 0x00FFFFFF) or (((Argb.alpha(c) / 255f + v).coerceIn(0f, 1f) * 255).roundToInt() shl 24)
                "a:comp" -> hsl(c) { h, s, l -> Triple((h + 0.5f) % 1f, s, l) }
                "a:inv" -> (c and -0x1000000) or (c.inv() and 0x00FFFFFF)
                "a:gray" -> Argb.gray(c)
                "a:gamma", "a:invGamma" -> c
                "a:red" -> (c and -0xff0001) or ((v * 255).roundToInt().coerceIn(0, 255) shl 16)
                "a:green" -> (c and -0xff01) or ((v * 255).roundToInt().coerceIn(0, 255) shl 8)
                "a:blue" -> (c and -0x100) or (v * 255).roundToInt().coerceIn(0, 255)
                "a:redMod" -> channel(c, 16) { it * v }
                "a:greenMod" -> channel(c, 8) { it * v }
                "a:blueMod" -> channel(c, 0) { it * v }
                else -> c
            }
        }
        return c
    }

    /** Word'ün tema rengi açma/koyulaştırması (w:themeTint / w:themeShade, 0-255): HSL parlaklığında. */
    fun wordTint(color: Int, tint: Int?, shade: Int?): Int {
        var c = color
        if (shade != null) c = hsl(c) { h, s, l -> Triple(h, s, l * shade / 255f) }
        if (tint != null) c = hsl(c) { h, s, l -> Triple(h, s, l * tint / 255f + (1 - tint / 255f)) }
        return c
    }

    private fun channel(c: Int, shift: Int, f: (Float) -> Float): Int {
        val v = ((c shr shift) and 0xFF) / 255f
        val out = (f(v) * 255).roundToInt().coerceIn(0, 255)
        return (c and (0xFF shl shift).inv()) or (out shl shift)
    }

    private fun toSrgb(lin: Float): Int {
        val v = lin.coerceIn(0f, 1f)
        val s = if (v <= 0.0031308f) v * 12.92f else (1.055 * Math.pow(v.toDouble(), 1 / 2.4) - 0.055).toFloat()
        return (s * 255).roundToInt().coerceIn(0, 255)
    }

    /** PowerPoint açma ve koyulaştırmayı doğrusal renk uzayında yapar. */
    fun linear(color: Int, f: (Float) -> Float): Int {
        fun ch(shift: Int): Int {
            val c = ((color shr shift) and 0xFF) / 255f
            val lin = if (c <= 0.04045f) c / 12.92f else Math.pow(((c + 0.055f) / 1.055f).toDouble(), 2.4).toFloat()
            return toSrgb(f(lin))
        }
        return (color and -0x1000000) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    inline fun hsl(color: Int, f: (Float, Float, Float) -> Triple<Float, Float, Float>): Int {
        val v = toHsl(color)
        val (h, s, l) = f(v[0], v[1], v[2])
        return fromHsl(h, s.coerceIn(0f, 1f), l.coerceIn(0f, 1f), color ushr 24)
    }

    fun toHsl(color: Int): FloatArray {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        val max = maxOf(r, g, b)
        val min = minOf(r, g, b)
        val l = (max + min) / 2
        if (max == min) return floatArrayOf(0f, 0f, l)
        val d = max - min
        val s = if (l > 0.5f) d / (2 - max - min) else d / (max + min)
        val h = when (max) {
            r -> ((g - b) / d + (if (g < b) 6 else 0))
            g -> ((b - r) / d + 2)
            else -> ((r - g) / d + 4)
        } / 6
        return floatArrayOf(h, s, l)
    }

    fun fromHsl(h: Float, s: Float, l: Float, alpha: Int): Int {
        fun channel(t0: Float, p: Float, q: Float): Float {
            var t = t0
            if (t < 0) t += 1
            if (t > 1) t -= 1
            return when {
                t < 1f / 6 -> p + (q - p) * 6 * t
                t < 1f / 2 -> q
                t < 2f / 3 -> p + (q - p) * (2f / 3 - t) * 6
                else -> p
            }
        }
        val (r, g, b) = if (abs(s) < 1e-6f) Triple(l, l, l) else {
            val q = if (l < 0.5f) l * (1 + s) else l + s - l * s
            val p = 2 * l - q
            Triple(channel(h + 1f / 3, p, q), channel(h, p, q), channel(h - 1f / 3, p, q))
        }
        fun byte(v: Float) = (v * 255).roundToInt().coerceIn(0, 255)
        return (alpha shl 24) or (byte(r) shl 16) or (byte(g) shl 8) or byte(b)
    }

    private val SYSTEM = mapOf(
        "window" to Argb.WHITE, "windowText" to Argb.BLACK, "btnFace" to 0xFFF0F0F0.toInt(), "btnText" to Argb.BLACK,
        "highlight" to 0xFF0078D7.toInt(), "highlightText" to Argb.WHITE, "grayText" to 0xFF6D6D6D.toInt(),
        "menu" to 0xFFF0F0F0.toInt(), "menuText" to Argb.BLACK, "infoBk" to 0xFFFFFFE1.toInt(), "infoText" to Argb.BLACK,
        "3dDkShadow" to 0xFF696969.toInt(), "3dLight" to 0xFFE3E3E3.toInt(), "btnShadow" to 0xFFA0A0A0.toInt(),
    )

    private val PRESET: Map<String, Int> = mapOf(
        "dkBlue" to 0xFF00008B.toInt(), "dkGray" to 0xFFA9A9A9.toInt(), "dkGreen" to 0xFF006400.toInt(),
        "dkRed" to 0xFF8B0000.toInt(), "ltGray" to 0xFFD3D3D3.toInt(), "ltBlue" to 0xFFADD8E6.toInt(),
        "dkCyan" to 0xFF008B8B.toInt(), "dkMagenta" to 0xFF8B008B.toInt(), "dkOrange" to 0xFFFF8C00.toInt(),
        "dkYellow" to 0xFF808000.toInt(), "medBlue" to 0xFF0000CD.toInt(), "ltGreen" to 0xFF90EE90.toInt(),
    )
}
