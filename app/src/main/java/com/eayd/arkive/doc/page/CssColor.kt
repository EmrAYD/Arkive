package com.eayd.arkive.doc.page

import com.eayd.arkive.doc.xml.parseFloatOrNull
import kotlin.math.abs

/** CSS renk değerleri: adlar, #rgb, #rrggbb(aa), rgb(a), hsl(a), transparent, currentColor. */
object CssColor {

    /** Çözülemezse null; "none" için de null döner, ayırt etmek çağıranın işidir. */
    fun parse(value: String?, current: Int = Argb.BLACK): Int? {
        val v = value?.trim()?.lowercase() ?: return null
        if (v.isEmpty() || v == "none") return null
        if (v == "transparent") return Argb.TRANSPARENT
        if (v == "currentcolor") return current
        if (v.startsWith("#")) {
            val h = v.substring(1)
            return when (h.length) {
                3 -> Argb.parseHex(h)
                4 -> {
                    val n = h.toIntOrNull(16) ?: return null
                    Argb.of(((n and 0xF) * 17), ((n shr 12) and 0xF) * 17, ((n shr 8) and 0xF) * 17, ((n shr 4) and 0xF) * 17)
                }
                6 -> Argb.parseHex(h)
                8 -> {
                    val n = h.toLongOrNull(16) ?: return null
                    Argb.of((n and 0xFF).toInt(), ((n shr 24) and 0xFF).toInt(), ((n shr 16) and 0xFF).toInt(), ((n shr 8) and 0xFF).toInt())
                }
                else -> null
            }
        }
        val open = v.indexOf('(')
        if (open > 0 && v.endsWith(")")) {
            val fn = v.substring(0, open).trim()
            val args = v.substring(open + 1, v.length - 1).split(',', ' ', '/').map { it.trim() }.filter { it.isNotEmpty() }
            fun channel(s: String): Int = if (s.endsWith("%")) ((s.dropLast(1).parseFloatOrNull() ?: 0f) * 2.55f + 0.5f).toInt()
            else (s.parseFloatOrNull() ?: 0f).toInt()
            fun alphaOf(s: String?): Int = when {
                s == null -> 255
                s.endsWith("%") -> ((s.dropLast(1).parseFloatOrNull() ?: 100f) * 2.55f + 0.5f).toInt()
                else -> ((s.parseFloatOrNull() ?: 1f) * 255f + 0.5f).toInt()
            }
            return when (fn) {
                "rgb", "rgba" -> if (args.size >= 3) Argb.of(alphaOf(args.getOrNull(3)), channel(args[0]), channel(args[1]), channel(args[2])) else null
                "hsl", "hsla" -> if (args.size >= 3) {
                    val h = args[0].removeSuffix("deg").parseFloatOrNull() ?: 0f
                    val s = (args[1].removeSuffix("%").parseFloatOrNull() ?: 0f) / 100f
                    val l = (args[2].removeSuffix("%").parseFloatOrNull() ?: 0f) / 100f
                    hsl(h, s, l, alphaOf(args.getOrNull(3)))
                } else null
                else -> null
            }
        }
        return NAMED[v]
    }

    fun hsl(hDeg: Float, s: Float, l: Float, alpha: Int = 255): Int {
        val c = (1 - abs(2 * l - 1)) * s
        val h = ((hDeg % 360f) + 360f) % 360f / 60f
        val x = c * (1 - abs(h % 2 - 1))
        val (r1, g1, b1) = when {
            h < 1 -> Triple(c, x, 0f)
            h < 2 -> Triple(x, c, 0f)
            h < 3 -> Triple(0f, c, x)
            h < 4 -> Triple(0f, x, c)
            h < 5 -> Triple(x, 0f, c)
            else -> Triple(c, 0f, x)
        }
        val m = l - c / 2
        return Argb.of(alpha, ((r1 + m) * 255 + 0.5f).toInt(), ((g1 + m) * 255 + 0.5f).toInt(), ((b1 + m) * 255 + 0.5f).toInt())
    }

    private val NAMED: Map<String, Int> by lazy {
        val data = "aliceblue f0f8ff antiquewhite faebd7 aqua 00ffff aquamarine 7fffd4 azure f0ffff beige f5f5dc " +
            "bisque ffe4c4 black 000000 blanchedalmond ffebcd blue 0000ff blueviolet 8a2be2 brown a52a2a " +
            "burlywood deb887 cadetblue 5f9ea0 chartreuse 7fff00 chocolate d2691e coral ff7f50 cornflowerblue 6495ed " +
            "cornsilk fff8dc crimson dc143c cyan 00ffff darkblue 00008b darkcyan 008b8b darkgoldenrod b8860b " +
            "darkgray a9a9a9 darkgreen 006400 darkgrey a9a9a9 darkkhaki bdb76b darkmagenta 8b008b " +
            "darkolivegreen 556b2f darkorange ff8c00 darkorchid 9932cc darkred 8b0000 darksalmon e9967a " +
            "darkseagreen 8fbc8f darkslateblue 483d8b darkslategray 2f4f4f darkslategrey 2f4f4f darkturquoise 00ced1 " +
            "darkviolet 9400d3 deeppink ff1493 deepskyblue 00bfff dimgray 696969 dimgrey 696969 dodgerblue 1e90ff " +
            "firebrick b22222 floralwhite fffaf0 forestgreen 228b22 fuchsia ff00ff gainsboro dcdcdc ghostwhite f8f8ff " +
            "gold ffd700 goldenrod daa520 gray 808080 green 008000 greenyellow adff2f grey 808080 honeydew f0fff0 " +
            "hotpink ff69b4 indianred cd5c5c indigo 4b0082 ivory fffff0 khaki f0e68c lavender e6e6fa " +
            "lavenderblush fff0f5 lawngreen 7cfc00 lemonchiffon fffacd lightblue add8e6 lightcoral f08080 " +
            "lightcyan e0ffff lightgoldenrodyellow fafad2 lightgray d3d3d3 lightgreen 90ee90 lightgrey d3d3d3 " +
            "lightpink ffb6c1 lightsalmon ffa07a lightseagreen 20b2aa lightskyblue 87cefa lightslategray 778899 " +
            "lightslategrey 778899 lightsteelblue b0c4de lightyellow ffffe0 lime 00ff00 limegreen 32cd32 linen faf0e6 " +
            "magenta ff00ff maroon 800000 mediumaquamarine 66cdaa mediumblue 0000cd mediumorchid ba55d3 " +
            "mediumpurple 9370db mediumseagreen 3cb371 mediumslateblue 7b68ee mediumspringgreen 00fa9a " +
            "mediumturquoise 48d1cc mediumvioletred c71585 midnightblue 191970 mintcream f5fffa mistyrose ffe4e1 " +
            "moccasin ffe4b5 navajowhite ffdead navy 000080 oldlace fdf5e6 olive 808000 olivedrab 6b8e23 " +
            "orange ffa500 orangered ff4500 orchid da70d6 palegoldenrod eee8aa palegreen 98fb98 paleturquoise afeeee " +
            "palevioletred db7093 papayawhip ffefd5 peachpuff ffdab9 peru cd853f pink ffc0cb plum dda0dd " +
            "powderblue b0e0e6 purple 800080 rebeccapurple 663399 red ff0000 rosybrown bc8f8f royalblue 4169e1 " +
            "saddlebrown 8b4513 salmon fa8072 sandybrown f4a460 seagreen 2e8b57 seashell fff5ee sienna a0522d " +
            "silver c0c0c0 skyblue 87ceeb slateblue 6a5acd slategray 708090 slategrey 708090 snow fffafa " +
            "springgreen 00ff7f steelblue 4682b4 tan d2b48c teal 008080 thistle d8bfd8 tomato ff6347 " +
            "turquoise 40e0d0 violet ee82ee wheat f5deb3 white ffffff whitesmoke f5f5f5 yellow ffff00 yellowgreen 9acd32"
        val parts = data.split(' ')
        val map = HashMap<String, Int>(parts.size)
        var i = 0
        while (i + 1 < parts.size) {
            map[parts[i]] = (0xFF000000L or parts[i + 1].toLong(16)).toInt()
            i += 2
        }
        map
    }
}
