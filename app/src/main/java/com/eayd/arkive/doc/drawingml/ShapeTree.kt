package com.eayd.arkive.doc.drawingml

import com.eayd.arkive.doc.ooxml.DrawingColor
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageLum
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull

/** Yerel adla ilk çocuk ("p:spPr", "dsp:spPr", "xdr:spPr" hepsi "spPr"). */
fun XmlNode.kid(local: String): XmlNode? = kids.firstOrNull { it.localName == local }

/** mc:AlternateContent için seçilen dal: istediği ad alanlarının hepsi desteklenen ilk Choice, yoksa Fallback. */
fun alternateOf(ac: XmlNode): XmlNode? {
    for (c in ac.kids) {
        if (c.localName != "Choice") continue
        val req = c["Requires"].orEmpty().split(' ').filter { it.isNotEmpty() }
        if (req.all { it in ShapeHost.SUPPORTED_NAMESPACES }) return c
    }
    return ac.kids.firstOrNull { it.localName == "Fallback" }
}

/** Şekil ağacını çizen belgenin sağladıkları: tema, resimler, yer tutucu mirası, metin stilleri ve özel çerçeveler. */
interface ShapeHost {
    val theme: Theme

    fun image(id: String?): ImageRef?

    /** Çizilmeyecek şekil (ör. düzen ve ana slaytın yer tutucuları). */
    fun skip(n: XmlNode): Boolean = false

    /** Yer tutucu mirası: şeklin düzen ve ana slayttaki karşılıkları, yakından uzağa. */
    fun inherited(sp: XmlNode): List<XmlNode> = emptyList()

    /** Şeklin metin düzeyleri (ana stiller, yer tutucu lstStyle'ları ve kendi lstStyle'ı). */
    fun textLevels(sp: XmlNode, inherited: List<XmlNode>): TextLevels =
        TextLevels.EMPTY.plusOwn(sp.kid("txBody")?.kid("lstStyle"))

    fun textContext(fontRef: XmlNode?): TextContext = TextContext(theme, fontRef, ::image)

    /** Şeklin metin bağlamı; SmartArt'ta renk tanımı şekle göre değişir. */
    fun shapeTextContext(sp: XmlNode, fontRef: XmlNode?): TextContext = textContext(fontRef)

    /** Tablo dışı grafik çerçeveleri (grafik, SmartArt, OLE); bilinmiyorsa null. */
    fun graphic(uri: String, data: XmlNode, w: Float, h: Float): List<Op>? = null

    /** mc:AlternateContent için seçilen dal. */
    fun chooseAlternate(ac: XmlNode): XmlNode? = alternateOf(ac)

    /** Slayt arka planı (useBgFill şekilleri için). */
    val background: FillSpec? get() = null

    /** Tablo stili (tableStyles.xml) kimlikle. */
    fun tableStyle(id: String?): XmlNode? = null

    /** Tablo hücrelerindeki metnin temel düzeyleri. */
    fun tableTextLevels(): TextLevels = TextLevels.EMPTY

    companion object {
        val SUPPORTED_NAMESPACES = setOf("a14", "p14", "p15", "a16", "asvg", "wps", "wpg", "wp14")
    }
}

/**
 * DrawingML şekil ağacı (p:spTree, p:grpSp, dsp:spTree, xdr ağacı): şekiller, gruplar, resimler, bağlayıcılar, tablo ve
 * grafik çerçeveleri. Koordinatlar EMU'dan noktaya; döndürme ve çevirmeler uygulanır.
 */
object ShapeTree {

    /** Ağaç düğümünün çocuklarını çizer. */
    fun render(tree: XmlNode, host: ShapeHost, groupFill: FillSpec? = null): List<Op> {
        val out = ArrayList<Op>()
        for (n in tree.kids) node(n, host, groupFill, out)
        return out
    }

    private fun node(n: XmlNode, host: ShapeHost, groupFill: FillSpec?, out: MutableList<Op>) {
        if (host.skip(n)) return
        when (n.localName) {
            "sp", "cxnSp" -> shape(n, host, groupFill)?.let { out.add(it) }
            "grpSp" -> group(n, host, groupFill)?.let { out.add(it) }
            "pic" -> picture(n, host)?.let { out.add(it) }
            "graphicFrame" -> frame(n, host)?.let { out.add(it) }
            "control" -> for (k in n.kids) node(k, host, groupFill, out)
            "AlternateContent" -> host.chooseAlternate(n)?.let { for (k in it.kids) node(k, host, groupFill, out) }
        }
    }

    private fun hidden(n: XmlNode): Boolean =
        n.kids.firstOrNull { it.localName.startsWith("nv") }?.kids?.firstOrNull { it.localName == "cNvPr" }?.get("hidden").let { it == "1" || it == "true" }

    /** a:xfrm → (kutu, döndürme, yatay çevirme, dikey çevirme). */
    class Placement(val box: Box, val rotation: Float, val flipH: Boolean, val flipV: Boolean) {
        val w: Float get() = box.width
        val h: Float get() = box.height

        /** Yerel (0,0,w,h) koordinatlarından üst koordinatlara; çevirmeler [withFlip] ile. */
        fun transform(withFlip: Boolean): Affine {
            var t = Affine.translate(box.left, box.top)
            if (rotation != 0f) t = t.concat(Affine.rotate(rotation, w / 2, h / 2))
            if (withFlip && (flipH || flipV)) t = t.concat(flip())
            return t
        }

        fun flip(): Affine = Affine(a = if (flipH) -1f else 1f, d = if (flipV) -1f else 1f, e = if (flipH) w else 0f, f = if (flipV) h else 0f)
    }

    fun placement(xfrm: XmlNode?): Placement? {
        xfrm ?: return null
        val off = xfrm.kid("off")
        val ext = xfrm.kid("ext") ?: return null
        val x = (off?.get("x")?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
        val y = (off?.get("y")?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
        val w = (ext["cx"]?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
        val h = (ext["cy"]?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
        val rot = (xfrm["rot"]?.parseFloatOrNull() ?: 0f) / 60_000f
        return Placement(Box(x, y, x + w, y + h), rot, xfrm["flipH"] == "1", xfrm["flipV"] == "1")
    }

    private val FILL_LOCALS = setOf("noFill", "solidFill", "gradFill", "blipFill", "pattFill", "grpFill")

    /** Şekil: geometri, dolgu, çizgi, gölge ve metin; yer tutucuda eksikler mirastan. */
    fun shape(sp: XmlNode, host: ShapeHost, groupFill: FillSpec?): Op? {
        if (hidden(sp)) return null
        val inherited = host.inherited(sp)
        val props = listOfNotNull(sp.kid("spPr")) + inherited.mapNotNull { it.kid("spPr") }
        val place = props.firstNotNullOfOrNull { placement(it.kid("xfrm")) } ?: return null
        val w = place.w
        val h = place.h
        val style = sp.kid("style") ?: inherited.firstNotNullOfOrNull { it.kid("style") }
        val geom = props.firstNotNullOfOrNull { p -> p.kids.firstOrNull { it.localName == "prstGeom" || it.localName == "custGeom" } }
        val outline = when (geom?.localName) {
            "custGeom" -> ShapeGeometry.custom(geom, w, h)
            "prstGeom" -> ShapeGeometry.preset(geom["prst"], w, h, ShapeGeometry.adjustments(geom.kid("avLst")))
            else -> ShapeGeometry.rect(w, h)
        }
        val layers = listOf(sp) + inherited
        val fill = if (sp["useBgFill"] == "1") host.background else fillOf(layers, host, groupFill)
        val line = lineOf(layers, host)
        val shadow = shadowOf(layers, host)
        val shapeOps = DrawingStyle.render(outline, fill, line, w, h, shadow)
        val children = ArrayList<Op>()
        if (shapeOps.isNotEmpty()) children.add(if (place.flipH || place.flipV) Group(shapeOps, place.flip()) else Group(shapeOps))
        val txBody = sp.kid("txBody")
        if (txBody != null) {
            val levels = host.textLevels(sp, inherited)
            val bodyPr = listOfNotNull(txBody.kid("bodyPr")) + inherited.mapNotNull { it.kid("txBody")?.kid("bodyPr") }
            val ctx = host.shapeTextContext(sp, style?.kid("fontRef"))
            val own = placement(sp.kid("txXfrm"))?.takeIf { it.w > 0f && it.h > 0f }
            if (own != null) {
                val textOps = TextBody.render(txBody, own.w.coerceAtLeast(1f), own.h.coerceAtLeast(1f), levels, ctx, bodyPr)
                val shapeGroup = if (children.isEmpty()) null else Group(children, place.transform(withFlip = false))
                if (textOps.isEmpty()) return shapeGroup
                val turned = Placement(own.box, place.rotation + own.rotation, flipH = false, flipV = false)
                return Group(listOfNotNull(shapeGroup, Group(textOps, turned.transform(withFlip = false))))
            }
            val tl = outline.textLeft
            val tt = outline.textTop
            val tw = (outline.textRight - outline.textLeft).coerceAtLeast(1f)
            val th = (outline.textBottom - outline.textTop).coerceAtLeast(1f)
            val textOps = TextBody.render(txBody, tw, th, levels, ctx, bodyPr)
            if (textOps.isNotEmpty()) {
                val upside = if (place.flipV) Affine.rotate(180f, tw / 2, th / 2) else null
                val inner = if (upside != null) listOf(Group(textOps, upside)) else textOps
                children.add(Group(inner, Affine.translate(tl, tt)))
            }
        }
        if (children.isEmpty()) return null
        return Group(children, place.transform(withFlip = false))
    }

    /** Dolgu önceliği: şeklin spPr'si, şeklin stili, sonra mirastaki her katmanın spPr'si ve stili. */
    private fun fillOf(layers: List<XmlNode>, host: ShapeHost, groupFill: FillSpec?): FillSpec? {
        for (n in layers) {
            val pr = n.kid("spPr")
            if (pr != null && pr.kids.any { it.localName in FILL_LOCALS }) return DrawingStyle.fill(pr, host.theme, null, host::image, groupFill)
            n.kid("style")?.kid("fillRef")?.let { return DrawingStyle.fill(null, host.theme, it, host::image, groupFill) }
        }
        return null
    }

    private fun lineOf(layers: List<XmlNode>, host: ShapeHost): LineSpec? {
        for (n in layers) {
            val pr = n.kid("spPr")
            val ref = n.kid("style")?.kid("lnRef")
            if ((pr != null && pr.kid("ln") != null) || ref != null) return DrawingStyle.line(pr, host.theme, ref)
        }
        return null
    }

    private fun shadowOf(layers: List<XmlNode>, host: ShapeHost): DrawingStyle.Shadow? {
        for (n in layers) {
            val pr = n.kid("spPr")
            if (pr != null && pr.kid("effectLst") != null) return DrawingStyle.shadow(pr, host.theme)
            n.kid("style")?.kid("effectRef")?.let { return DrawingStyle.shadow(null, host.theme, it) }
        }
        return null
    }

    /** Grup: alt şekiller çocuk koordinatlarından (chOff, chExt) grubun kutusuna. */
    private fun group(g: XmlNode, host: ShapeHost, parentFill: FillSpec?): Op? {
        if (hidden(g)) return null
        val gp = g.kid("grpSpPr")
        val xfrm = gp?.kid("xfrm")
        val place = placement(xfrm)
        val fill = gp?.let { p -> p.kids.firstOrNull { it.localName in FILL_LOCALS }?.let { DrawingStyle.fillOf(it, host.theme, null, host::image, parentFill) } } ?: parentFill
        val children = render(g, host, fill)
        if (children.isEmpty()) return null
        place ?: return Group(children)
        val chOff = xfrm?.kid("chOff")
        val chExt = xfrm?.kid("chExt")
        val cx = (chOff?.get("x")?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
        val cy = (chOff?.get("y")?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
        val cw = (chExt?.get("cx")?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
        val ch = (chExt?.get("cy")?.parseFloatOrNull() ?: 0f) / EMU_PER_PT
        val sx = if (cw > 0f) place.w / cw else 1f
        val sy = if (ch > 0f) place.h / ch else 1f
        val inner = Affine.scale(sx, sy).concat(Affine.translate(-cx, -cy))
        return Group(children, place.transform(withFlip = true).concat(inner))
    }

    /** Resim: kırpma, saydamlık, gri ton; dikdörtgen olmayan geometride kırpma yolu ve çerçeve çizgisi. */
    private fun picture(pic: XmlNode, host: ShapeHost): Op? {
        if (hidden(pic)) return null
        val inherited = host.inherited(pic)
        val props = listOfNotNull(pic.kid("spPr")) + inherited.mapNotNull { it.kid("spPr") }
        val place = props.firstNotNullOfOrNull { placement(it.kid("xfrm")) } ?: return null
        val w = place.w
        val h = place.h
        val blipFill = pic.kid("blipFill")
        val blip = blipFill?.kid("blip")
        val image = host.image(blip?.get("r:embed")) ?: host.image(blip?.get("r:link"))
        val ops = ArrayList<Op>()
        val geom = props.firstNotNullOfOrNull { p -> p.kids.firstOrNull { it.localName == "prstGeom" || it.localName == "custGeom" } }
        val outline = when (geom?.localName) {
            "custGeom" -> ShapeGeometry.custom(geom, w, h)
            "prstGeom" -> if (geom["prst"] == "rect") null else ShapeGeometry.preset(geom["prst"], w, h, ShapeGeometry.adjustments(geom.kid("avLst")))
            else -> null
        }
        val layers = listOf(pic) + inherited
        val background = fillOf(layers, host, null)
        if (background != null && background !is FillSpec.None) {
            ops.addAll(DrawingStyle.render(outline ?: ShapeGeometry.rect(w, h), background, null, w, h))
        }
        if (image != null) {
            val crop = DrawingStyle.rectOf(blipFill?.kid("srcRect"))
            val alpha = blip?.kid("alphaModFix")?.get("amt")?.toIntOrNull()?.let { it / 100_000f } ?: 1f
            val gray = blip?.kid("grayscl") != null
            val lum = blip?.kid("lum")?.let { ImageLum.of(it["bright"]?.toIntOrNull(), it["contrast"]?.toIntOrNull()) }
            val key = blip?.kid("clrChange")?.let { cc ->
                ImageLum.chromaKey(cc.kid("clrFrom")?.let { DrawingColor.parse(it, host.theme) }, cc.kid("clrTo")?.let { DrawingColor.parse(it, host.theme) })
            }
            val fillRect = blipFill?.kid("stretch")?.kid("fillRect")?.let { DrawingStyle.rectOf(it) }
            val rect = if (fillRect != null) Box(w * fillRect.left, h * fillRect.top, w - w * fillRect.right, h - h * fillRect.bottom) else Box(0f, 0f, w, h)
            val tile = blipFill?.kid("tile")
            val img: Op = if (tile != null) {
                val f = FillSpec.Picture(image, true, null, null, alpha).toFill(Box(0f, 0f, w, h))
                ShapeOp(PathData.rect(0f, 0f, w, h), f)
            } else ImageOp(image, rect, crop, alpha, gray, lum?.first ?: 0f, lum?.second ?: 0f, key)
            val clip = outline?.paths?.firstOrNull()?.path
            ops.add(if (clip != null) Group(listOf(img), clip = clip) else img)
        }
        val line = lineOf(layers, host)
        if (line != null) ops.addAll(DrawingStyle.render(outline ?: ShapeGeometry.rect(w, h), null, line, w, h))
        if (ops.isEmpty()) return null
        return Group(listOf(if (place.flipH || place.flipV) Group(ops, place.flip()) else Group(ops)), place.transform(withFlip = false))
    }

    /** Grafik çerçevesi: tablo burada, diğerleri belgeye sorulur; OLE nesnesinde yedek resim. */
    private fun frame(f: XmlNode, host: ShapeHost): Op? {
        if (hidden(f)) return null
        val inherited = host.inherited(f)
        val place = placement(f.kid("xfrm")) ?: inherited.firstNotNullOfOrNull { placement(it.kid("xfrm")) } ?: return null
        val data = f.kid("graphic")?.kid("graphicData") ?: return null
        val uri = data["uri"].orEmpty()
        val w = place.w
        val h = place.h
        val ops: List<Op> = when {
            uri.endsWith("/table") -> data.kid("tbl")?.let { TableDrawing.render(it, w, h, host) }.orEmpty()
            uri.endsWith("/ole") || uri.endsWith("/presentationml/2006/ole") -> ole(data, w, h, host)
            else -> host.graphic(uri, data, w, h).orEmpty()
        }
        if (ops.isEmpty()) return null
        return Group(ops, place.transform(withFlip = true))
    }

    /** OLE nesnesi: içindeki resim (doğrudan ya da mc:AlternateContent içinde) çerçeveye oturtulur. */
    private fun ole(data: XmlNode, w: Float, h: Float, host: ShapeHost): List<Op> {
        fun findPic(n: XmlNode): XmlNode? {
            if (n.localName == "pic") return n
            if (n.localName == "AlternateContent") return host.chooseAlternate(n)?.let { findPic(it) } ?: n.kids.firstNotNullOfOrNull { findPic(it) }
            for (k in n.kids) findPic(k)?.let { return it }
            return null
        }
        val pic = findPic(data) ?: return emptyList()
        val blip = pic.kid("blipFill")?.kid("blip") ?: return emptyList()
        val image = host.image(blip["r:embed"]) ?: return emptyList()
        return listOf(ImageOp(image, Box(0f, 0f, w, h), DrawingStyle.rectOf(pic.kid("blipFill")?.kid("srcRect"))))
    }
}
