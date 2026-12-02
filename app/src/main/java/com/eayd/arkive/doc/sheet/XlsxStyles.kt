package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.drawingml.alternateOf
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import com.eayd.arkive.doc.xml.parseFloatOrNull

/**
 * Excel stilleri (styles.xml): yazı tipleri, dolgular, kenarlıklar, sayı biçimleri, hücre biçimleri (cellXfs),
 * koşullu biçimlerin farkları (dxfs), özel palet ve kitaptaki tablo stilleri.
 */
internal class XlsxStyles(root: XmlNode?, private val theme: IntArray) {
    /** Dosyanın kendi paleti (indexedColors), yoksa null. */
    val palette: IntArray? = root?.child("x:colors")?.child("x:indexedColors")?.children("x:rgbColor")
        ?.mapNotNull { SheetColors.rgb(it["rgb"]) }?.takeIf { it.isNotEmpty() }?.toIntArray()

    private val formats: Map<Int, String> = root?.child("x:numFmts")?.entries("x:numFmt")
        ?.mapNotNull { n -> n["numFmtId"]?.toIntOrNull()?.let { id -> id to n["formatCode"].orEmpty() } }?.toMap().orEmpty()

    private val fonts: List<CellFont> = root?.child("x:fonts")?.entries("x:font")?.map { font(it, CellFont.DEFAULT) }.orEmpty()
    private val fills: List<CellFill?> = root?.child("x:fills")?.entries("x:fill")?.map { fill(it, dxf = false) }.orEmpty()
    private val borders: List<CellBorders?> = root?.child("x:borders")?.entries("x:border")?.map { borders(it) }.orEmpty()

    /** Normal stilin yazı tipi (kitabın varsayılanı). */
    val defaultFont: CellFont = root?.child("x:cellStyleXfs")?.entries("x:xf")?.firstOrNull()?.get("fontId")?.toIntOrNull()
        ?.let { fonts.getOrNull(it) } ?: fonts.firstOrNull() ?: CellFont.DEFAULT

    val cellStyles: List<CellStyle> = root?.child("x:cellXfs")?.entries("x:xf")?.map { xf(it) }?.ifEmpty { null }
        ?: listOf(CellStyle(font = defaultFont))

    val dxfs: List<DiffStyle> = root?.child("x:dxfs")?.entries("x:dxf")?.map { dxf(it) }.orEmpty()

    /** Kitapta tanımlı tablo stilleri: ad → (öğe türü → fark). */
    val tableStyles: Map<String, Map<String, DiffStyle>> = root?.child("x:tableStyles")?.children("x:tableStyle")?.mapNotNull { ts ->
        val name = ts["name"] ?: return@mapNotNull null
        name to ts.children("x:tableStyleElement").mapNotNull { e ->
            val type = e["type"] ?: return@mapNotNull null
            val d = e["dxfId"]?.toIntOrNull()?.let { dxfs.getOrNull(it) } ?: return@mapNotNull null
            type to d
        }.toMap()
    }?.toMap().orEmpty()

    /**
     * Listenin [name] öğeleri; mc:AlternateContent içindekiler (ör. Hancom yazı tipleri) seçilen dalından alınır ki
     * sıra numaraları kaymasın.
     */
    private fun XmlNode.entries(name: String): List<XmlNode> {
        val direct = children(name)
        if (kids.none { it.localName == "AlternateContent" }) return direct
        val local = name.substringAfter(':')
        val own = direct.toHashSet()
        val out = ArrayList<XmlNode>()
        for (k in kids) {
            if (k in own) out.add(k)
            else if (k.localName == "AlternateContent") alternateOf(k)?.kids?.filter { it.localName == local }?.let { out.addAll(it) }
        }
        return out
    }

    /** numFmtId → biçim kodu (kitabın kendi kodları ya da hazır biçimler); 0 "Genel" null. */
    fun format(id: Int): String? = formats[id] ?: if (id == 0) null else NumberFormat.builtin(id)

    /** Excel renk elemanı (rgb, theme+tint, indexed, auto); otomatikse null. */
    fun color(n: XmlNode?): Int? {
        n ?: return null
        if (n["auto"] == "1" || n["auto"] == "true") return null
        val base = SheetColors.rgb(n["rgb"])
            ?: n["theme"]?.toIntOrNull()?.let { theme.getOrNull(it) }
            ?: n["indexed"]?.toIntOrNull()?.let { if (it == 64) null else IndexedColors.get(it, palette) }
            ?: return null
        val t = n["tint"]?.parseDoubleOrNull() ?: 0.0
        return SheetColors.tint(base, t)
    }

    /** x:font ya da paylaşılan yazı parçasının x:rPr'si; verilmeyen özellikler [base]'den. */
    fun font(n: XmlNode, base: CellFont): CellFont {
        fun flag(name: String, def: Boolean): Boolean {
            val e = n.child(name) ?: return def
            return when (e["val"]) { null, "1", "true", "on" -> true; else -> false }
        }
        val u = n.child("x:u")?.let { e ->
            when (e["val"]) {
                null, "single", "singleAccounting" -> Underline.Single
                "double", "doubleAccounting" -> Underline.Double
                else -> Underline.None
            }
        } ?: base.underline
        val vert = n.child("x:vertAlign")?.let { e ->
            when (e["val"]) { "superscript" -> VertAlign.Super; "subscript" -> VertAlign.Sub; else -> VertAlign.Baseline }
        } ?: base.vertAlign
        return CellFont(
            name = (n.child("x:name") ?: n.child("x:rFont"))?.get("val")?.takeIf { it.isNotEmpty() } ?: base.name,
            size = n.child("x:sz")?.get("val")?.parseFloatOrNull()?.takeIf { it > 0f }?.coerceIn(1f, 409f) ?: base.size,
            bold = flag("x:b", base.bold),
            italic = flag("x:i", base.italic),
            underline = u,
            strike = flag("x:strike", base.strike),
            color = n.child("x:color")?.let { color(it) } ?: base.color,
            vertAlign = vert,
            outline = flag("x:outline", base.outline),
            shadow = flag("x:shadow", base.shadow),
        )
    }

    /**
     * x:fill: desen ya da geçiş. Koşullu biçimlerde ([dxf]) düz dolgunun rengi bgColor'dadır ve desen türü
     * verilmeyebilir.
     */
    fun fill(n: XmlNode, dxf: Boolean): CellFill? {
        n.child("x:gradientFill")?.let { g ->
            val stops = g.children("x:stop").mapNotNull { s ->
                val c = color(s.child("x:color")) ?: return@mapNotNull null
                (s["position"]?.parseFloatOrNull() ?: 0f) to c
            }
            if (stops.isEmpty()) return null
            val path = if (g["type"] == "path") floatArrayOf(
                g["left"]?.parseFloatOrNull() ?: 0f, g["top"]?.parseFloatOrNull() ?: 0f,
                g["right"]?.parseFloatOrNull() ?: 0f, g["bottom"]?.parseFloatOrNull() ?: 0f,
            ) else null
            return CellFill.Gradient(stops, g["degree"]?.parseFloatOrNull() ?: 0f, path)
        }
        val p = n.child("x:patternFill") ?: return null
        val type = p["patternType"] ?: if (dxf) "solid" else "none"
        val fg = color(p.child("x:fgColor"))
        val bg = color(p.child("x:bgColor"))
        return when (type) {
            "none" -> null
            "solid" -> CellFill.Solid((if (dxf) bg ?: fg else fg ?: if (p.child("x:fgColor") == null) bg else null) ?: -0x1000000)
            else -> CellFill.Pattern(type, fg ?: -0x1000000, bg)
        }
    }

    fun borders(n: XmlNode): CellBorders? {
        fun edge(name: String): Edge? {
            val e = n.child(name) ?: return null
            val kind = lineKind(e["style"]) ?: return null
            return Edge(kind, color(e.child("x:color")) ?: -0x1000000)
        }
        val diagonal = edge("x:diagonal")
        val b = CellBorders(
            left = edge("x:left") ?: edge("x:start"),
            right = edge("x:right") ?: edge("x:end"),
            top = edge("x:top"),
            bottom = edge("x:bottom"),
            diagonalUp = diagonal?.takeIf { n["diagonalUp"] == "1" || n["diagonalUp"] == "true" },
            diagonalDown = diagonal?.takeIf { n["diagonalDown"] == "1" || n["diagonalDown"] == "true" },
        )
        return if (b.isEmpty) null else b
    }

    private fun xf(n: XmlNode): CellStyle {
        val a = n.child("x:alignment")
        val rotation = a?.get("textRotation")?.toIntOrNull() ?: 0
        return CellStyle(
            font = n["fontId"]?.toIntOrNull()?.let { fonts.getOrNull(it) } ?: defaultFont,
            fill = n["fillId"]?.toIntOrNull()?.let { fills.getOrNull(it) },
            borders = n["borderId"]?.toIntOrNull()?.let { borders.getOrNull(it) },
            format = n["numFmtId"]?.toIntOrNull()?.let { format(it) },
            hAlign = hAlign(a?.get("horizontal")),
            vAlign = vAlign(a?.get("vertical")),
            wrap = a?.get("wrapText").let { it == "1" || it == "true" },
            indent = a?.get("indent")?.toIntOrNull()?.coerceIn(0, 250) ?: 0,
            rotation = if (rotation in 0..180 || rotation == 255) rotation else 0,
            shrink = a?.get("shrinkToFit").let { it == "1" || it == "true" },
            rtl = a?.get("readingOrder") == "2",
        )
    }

    fun dxf(n: XmlNode): DiffStyle {
        val f = n.child("x:font")
        fun flag(name: String): Boolean? {
            val e = f?.child(name) ?: return null
            return when (e["val"]) { null, "1", "true", "on" -> true; else -> false }
        }
        return DiffStyle(
            bold = flag("x:b"),
            italic = flag("x:i"),
            underline = f?.child("x:u")?.let { e -> if (e["val"] == "none") Underline.None else if (e["val"]?.startsWith("double") == true) Underline.Double else Underline.Single },
            strike = flag("x:strike"),
            color = f?.child("x:color")?.let { color(it) },
            fill = n.child("x:fill")?.let { fill(it, dxf = true) },
            borders = n.child("x:border")?.let { borders(it) },
            format = n.child("x:numFmt")?.get("formatCode"),
        )
    }

    companion object {
        fun lineKind(style: String?): LineKind? = when (style) {
            "thin" -> LineKind.Thin
            "medium" -> LineKind.Medium
            "thick" -> LineKind.Thick
            "hair" -> LineKind.Hair
            "dotted" -> LineKind.Dotted
            "dashed" -> LineKind.Dashed
            "mediumDashed" -> LineKind.MediumDashed
            "dashDot" -> LineKind.DashDot
            "mediumDashDot" -> LineKind.MediumDashDot
            "dashDotDot" -> LineKind.DashDotDot
            "mediumDashDotDot" -> LineKind.MediumDashDotDot
            "slantDashDot" -> LineKind.SlantDashDot
            "double" -> LineKind.Double
            else -> null
        }

        fun hAlign(v: String?): HAlign = when (v) {
            "left" -> HAlign.Left
            "center" -> HAlign.Center
            "right" -> HAlign.Right
            "fill" -> HAlign.Fill
            "justify" -> HAlign.Justify
            "centerContinuous" -> HAlign.CenterAcross
            "distributed" -> HAlign.Distributed
            else -> HAlign.General
        }

        fun vAlign(v: String?): VAlign = when (v) {
            "top" -> VAlign.Top
            "center" -> VAlign.Center
            "justify" -> VAlign.Justify
            "distributed" -> VAlign.Distributed
            else -> VAlign.Bottom
        }
    }
}
