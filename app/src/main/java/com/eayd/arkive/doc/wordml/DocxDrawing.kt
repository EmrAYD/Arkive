package com.eayd.arkive.doc.wordml

import com.eayd.arkive.doc.drawingml.DrawingStyle
import com.eayd.arkive.doc.drawingml.EMU_PER_PT
import com.eayd.arkive.doc.drawingml.FillSpec
import com.eayd.arkive.doc.drawingml.ShapeGeometry
import com.eayd.arkive.doc.flow.AnchorInline
import com.eayd.arkive.doc.flow.FloatObject
import com.eayd.arkive.doc.flow.HRel
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.ObjectInline
import com.eayd.arkive.doc.flow.PageSetup
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.TextFrame
import com.eayd.arkive.doc.flow.VRel
import com.eayd.arkive.doc.flow.Wrap
import com.eayd.arkive.doc.flow.WrapSide
import com.eayd.arkive.doc.flow.render
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.ooxml.DrawingColor
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.CssColor
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageLum
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.LineCap
import com.eayd.arkive.doc.page.LineJoin
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.page.TextOp
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import kotlin.math.max

/** Word çizimleri: DrawingML (resim, şekil, metin kutusu, grup) ve eski VML. */
internal object DocxDrawing {

    private fun emu(v: String?): Float = (v?.parseFloatOrNull() ?: 0f) / EMU_PER_PT

    fun drawing(c: DocxConverter, d: XmlNode, style: RunStyle): Inline? {
        val inline = d.child("wp:inline")
        val anchor = d.child("wp:anchor")
        val raw = inline ?: anchor ?: return null
        val host = resolved(c, raw)
        val ext = host.child("wp:extent")
        val setup = c.pageSetup
        val ph = host.child("wp:positionH")
        val pv = host.child("wp:positionV")
        val relW = host.child("wp14:sizeRelH")
        val relH = host.child("wp14:sizeRelV")
        val pctW = relW?.child("wp14:pctWidth")?.text?.trim()?.parseFloatOrNull()?.takeIf { it > 0f }
        val pctH = relH?.child("wp14:pctHeight")?.text?.trim()?.parseFloatOrNull()?.takeIf { it > 0f }
        val w = pctW?.let { it / 100_000f * horizontalBase(setup, relW["relativeFrom"]) } ?: emu(ext?.get("cx"))
        val h = pctH?.let { it / 100_000f * verticalBase(setup, relH["relativeFrom"]) } ?: emu(ext?.get("cy"))
        if (w <= 0f && h <= 0f) return null
        val data = host.path("a:graphic", "a:graphicData") ?: return null
        val content = graphic(c, data, w, h) ?: return null
        if (inline != null) {
            val withText = content.text?.let { Group(listOf(content.group) + textOps(it, w, h)) } ?: content.group
            val rotated = if (content.rotation != 0f) Group(listOf(withText), Affine.rotate(content.rotation, w / 2, h / 2)) else withText
            return ObjectInline(w, h, rotated, style)
        }
        val a = host
        val hRel = when (ph?.get("relativeFrom")) {
            "page" -> HRel.Page
            "margin" -> HRel.Margin
            "character" -> HRel.Character
            "leftMargin" -> HRel.LeftMargin
            "rightMargin" -> HRel.RightMargin
            "insideMargin" -> HRel.InsideMargin
            "outsideMargin" -> HRel.OutsideMargin
            else -> HRel.Column
        }
        val vRel = when (pv?.get("relativeFrom")) {
            "page" -> VRel.Page
            "margin" -> VRel.Margin
            "line" -> VRel.Line
            "topMargin" -> VRel.TopMargin
            "bottomMargin" -> VRel.BottomMargin
            "insideMargin" -> VRel.TopMargin
            "outsideMargin" -> VRel.BottomMargin
            else -> VRel.Paragraph
        }
        fun align(n: XmlNode?): PosAlign = when (n?.child("wp:align")?.text?.trim()) {
            "left" -> PosAlign.Left
            "center" -> PosAlign.Center
            "right" -> PosAlign.Right
            "top" -> PosAlign.Top
            "bottom" -> PosAlign.Bottom
            "inside" -> PosAlign.Inside
            "outside" -> PosAlign.Outside
            else -> PosAlign.None
        }
        val wrapNode = a.kids.firstOrNull { it.name.startsWith("wp:wrap") }
        val wrap = when (wrapNode?.name) {
            "wp:wrapSquare" -> Wrap.Square
            "wp:wrapTight" -> Wrap.Tight
            "wp:wrapThrough" -> Wrap.Through
            "wp:wrapTopAndBottom" -> Wrap.TopBottom
            else -> Wrap.None
        }
        val side = when (wrapNode?.get("wrapText")) { "left" -> WrapSide.Left; "right" -> WrapSide.Right; "largest" -> WrapSide.Largest; else -> WrapSide.Both }
        val simple = a["simplePos"] == "1"
        val eff = a.child("wp:effectExtent")
        return AnchorInline(
            FloatObject(
                width = w, height = h, content = content.group, text = content.text,
                hRel = if (simple) HRel.Page else hRel, hAlign = if (simple) PosAlign.None else align(ph),
                x = if (simple) emu(a.child("wp:simplePos")?.get("x")) else offset(ph, "wp14:pctPosHOffset") { horizontalBase(setup, ph?.get("relativeFrom")) },
                vRel = if (simple) VRel.Page else vRel, vAlign = if (simple) PosAlign.None else align(pv),
                y = if (simple) emu(a.child("wp:simplePos")?.get("y")) else offset(pv, "wp14:pctPosVOffset") { verticalBase(setup, pv?.get("relativeFrom")) },
                wrap = wrap, wrapSide = side,
                behind = a["behindDoc"] == "1" || a["behindDoc"] == "true",
                distLeft = emu(a["distL"]) + emu(eff?.get("l")),
                distRight = emu(a["distR"]) + emu(eff?.get("r")),
                distTop = emu(a["distT"]) + emu(eff?.get("t")),
                distBottom = emu(a["distB"]) + emu(eff?.get("b")),
                z = a["relativeHeight"]?.toLongOrNull() ?: 0,
                rotation = content.rotation,
            ),
        )
    }

    /** Yer tutucunun mc:AlternateContent içindeki çocukları seçilen dalla açılmış kopyası. */
    private fun resolved(c: DocxConverter, n: XmlNode): XmlNode {
        if (n.kids.none { it.name == "mc:AlternateContent" }) return n
        val kids = ArrayList<XmlNode>()
        for (k in n.kids) if (k.name == "mc:AlternateContent") c.chooseAlternate(k)?.let { kids.addAll(it.kids) } else kids.add(k)
        return XmlNodeCopy.withKids(n, kids)
    }

    private fun offset(pos: XmlNode?, pctName: String, base: () -> Float): Float {
        pos?.child(pctName)?.text?.trim()?.parseFloatOrNull()?.let { return it / 100_000f * base() }
        return emu(pos?.child("wp:posOffset")?.text?.trim())
    }

    private fun horizontalBase(s: PageSetup, rel: String?): Float = when (rel) {
        "page" -> s.width
        "leftMargin", "insideMargin" -> s.marginLeft
        "rightMargin", "outsideMargin" -> s.marginRight
        else -> s.contentWidth
    }

    private fun verticalBase(s: PageSetup, rel: String?): Float = when (rel) {
        "page" -> s.height
        "topMargin", "insideMargin" -> s.marginTop
        "bottomMargin", "outsideMargin" -> s.marginBottom
        else -> s.height - s.marginTop - s.marginBottom
    }

    private class Content(val group: Group, val text: TextFrame?, val rotation: Float)

    private fun graphic(c: DocxConverter, data: XmlNode, w: Float, h: Float): Content? {
        data.child("pic:pic")?.let { pic -> return Content(Group(picture(c, pic, w, h)), null, 0f) }
        data.child("wps:wsp")?.let { sp -> return shape(c, sp, w, h, standalone = true) }
        val group = data.child("wpg:wgp") ?: data.child("wpc:wpc")
        if (group != null) return Content(Group(groupContent(c, group, w, h)), null, 0f)
        if (data.child("c:chart") != null || data.child("cx:chart") != null || data.child("dgm:relIds") != null) {
            val ops = c.graphics.render(c.pkg, c.part, data["uri"].orEmpty(), data, w, h, c.theme)
            if (ops != null) return Content(Group(ops), null, 0f)
            c.incomplete = true
            return Content(Group(ChartPlaceholder.ops(w, h)), null, 0f)
        }
        c.incomplete = true
        return null
    }

    /** Resim: kırpma, döndürme, çevirme, çerçeve geometrisi ve kenar çizgisi. */
    private fun picture(c: DocxConverter, pic: XmlNode, w: Float, h: Float): List<Op> {
        val blipFill = pic.child("pic:blipFill") ?: pic.child("a:blipFill")
        val blip = blipFill?.child("a:blip")
        val img = c.pkg.image(c.part, blip?.get("r:embed")) ?: return listOf(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(Argb.rgb(230, 230, 230))))
        val crop = DrawingStyle.rectOf(blipFill?.child("a:srcRect"))
        val spPr = pic.child("pic:spPr")
        val alpha = blip?.child("a:alphaModFix")?.get("amt")?.toIntOrNull()?.let { it / 100_000f } ?: 1f
        val gray = blip?.child("a:grayscl") != null
        val lum = blip?.child("a:lum")?.let { ImageLum.of(it["bright"]?.toIntOrNull(), it["contrast"]?.toIntOrNull()) }
        val key = blip?.child("a:clrChange")?.let { cc ->
            ImageLum.chromaKey(cc.child("a:clrFrom")?.let { DrawingColor.parse(it, c.theme) }, cc.child("a:clrTo")?.let { DrawingColor.parse(it, c.theme) })
        }
        val ops = ArrayList<Op>()
        val image = ImageOp(img, Box(0f, 0f, w, h), crop, alpha, gray, lum?.first ?: 0f, lum?.second ?: 0f, key)
        val geom = spPr?.child("a:prstGeom")?.get("prst")
        val clip = if (geom != null && geom != "rect") ShapeGeometry.preset(geom, w, h, ShapeGeometry.adjustments(spPr.path("a:prstGeom", "a:avLst"))).paths.firstOrNull()?.path else null
        ops.add(if (clip != null) Group(listOf(image), clip = clip) else image)
        DrawingStyle.line(spPr, c.theme)?.let { ln ->
            ops.add(ShapeOp(clip ?: PathData.rect(0f, 0f, w, h), null, ln.toStroke()))
        }
        return withXfrm(spPr?.child("a:xfrm"), ops, w, h)
    }

    /** Döndürme ve çevirme kutunun ortası etrafında. */
    private fun withXfrm(xfrm: XmlNode?, ops: List<Op>, w: Float, h: Float): List<Op> {
        xfrm ?: return ops
        val rot = (xfrm["rot"]?.parseFloatOrNull() ?: 0f) / 60_000f
        val flipH = xfrm["flipH"] == "1"
        val flipV = xfrm["flipV"] == "1"
        if (rot == 0f && !flipH && !flipV) return ops
        var t = Affine.IDENTITY
        if (rot != 0f) t = t.concat(Affine.rotate(rot, w / 2, h / 2))
        if (flipH || flipV) t = t.concat(Affine(a = if (flipH) -1f else 1f, d = if (flipV) -1f else 1f, e = if (flipH) w else 0f, f = if (flipV) h else 0f))
        return listOf(Group(ops, t))
    }

    /** Word şekli (wps:wsp): geometri, dolgu, çizgi; metin kutusu içeriği [TextFrame] olarak. */
    private fun shape(c: DocxConverter, sp: XmlNode, w: Float, h: Float, standalone: Boolean, groupFill: FillSpec? = null): Content {
        val spPr = sp.child("wps:spPr")
        val styleNode = sp.child("wps:style")
        val ops = shapeOps(c, spPr, styleNode, w, h, groupFill)
        val txbx = sp.child("wps:txbx")?.child("w:txbxContent")
        val bodyPr = sp.child("wps:bodyPr")
        val rot = (spPr?.child("a:xfrm")?.get("rot")?.parseFloatOrNull() ?: 0f) / 60_000f
        var frame: TextFrame? = null
        if (txbx != null) {
            val fontRef = styleNode?.child("a:fontRef")
            val blocks = c.blocksOf(txbx.kids, fontRef?.let { TableCtx(emptyList(), emptyList(), null) })
            val vert = when (bodyPr?.get("vert")) { "vert", "eaVert" -> 90; "vert270" -> 270; else -> 0 }
            frame = TextFrame(
                blocks,
                insetLeft = bodyPr?.get("lIns")?.let { emu(it) } ?: 7.2f,
                insetTop = bodyPr?.get("tIns")?.let { emu(it) } ?: 3.6f,
                insetRight = bodyPr?.get("rIns")?.let { emu(it) } ?: 7.2f,
                insetBottom = bodyPr?.get("bIns")?.let { emu(it) } ?: 3.6f,
                vAlign = when (bodyPr?.get("anchor")) { "ctr" -> PosAlign.Center; "b" -> PosAlign.Bottom; else -> PosAlign.Top },
                autoGrow = bodyPr?.child("a:spAutoFit") != null,
                rotation = vert,
            )
        }
        val flipped = withXfrm(spPr?.child("a:xfrm")?.let { x -> XmlNodeCopy.withoutRotation(x) }, ops, w, h)
        if (!standalone && frame != null) {
            val all = ArrayList(flipped)
            all.add(Group(textOps(frame, w, h)))
            return Content(Group(withXfrm(spPr?.child("a:xfrm")?.let { XmlNodeCopy.onlyRotation(it) }, all, w, h)), null, 0f)
        }
        if (standalone && frame == null) {
            return Content(Group(withXfrm(spPr?.child("a:xfrm")?.let { XmlNodeCopy.onlyRotation(it) }, flipped, w, h)), null, 0f)
        }
        return Content(Group(flipped), frame, rot)
    }

    private fun textOps(frame: TextFrame, w: Float, h: Float): List<Op> = frame.render(w, h)

    private fun shapeOps(c: DocxConverter, spPr: XmlNode?, styleNode: XmlNode?, w: Float, h: Float, groupFill: FillSpec?): List<Op> {
        val geom = spPr?.child("a:prstGeom")
        val outline = when {
            spPr?.child("a:custGeom") != null -> ShapeGeometry.custom(spPr.child("a:custGeom")!!, w, h)
            geom != null -> ShapeGeometry.preset(geom["prst"], w, h, ShapeGeometry.adjustments(geom.child("a:avLst")))
            else -> ShapeGeometry.rect(w, h)
        }
        val fill = DrawingStyle.fill(spPr, c.theme, styleNode?.child("a:fillRef"), { id -> c.pkg.image(c.part, id) }, groupFill)
        val line = DrawingStyle.line(spPr, c.theme, styleNode?.child("a:lnRef"))
        val shadow = DrawingStyle.shadow(spPr, c.theme)
        return DrawingStyle.render(outline, fill, line, w, h, shadow)
    }

    /** Grup: çocukların konumları grubun çocuk koordinat sisteminde (chOff/chExt). */
    private fun groupContent(c: DocxConverter, g: XmlNode, w: Float, h: Float, parentFill: FillSpec? = null): List<Op> {
        val grpSpPr = g.child("wpg:grpSpPr") ?: g.child("wpc:bg")
        val xfrm = grpSpPr?.child("a:xfrm")
        val chOffX = emu(xfrm?.child("a:chOff")?.get("x"))
        val chOffY = emu(xfrm?.child("a:chOff")?.get("y"))
        val chW = emu(xfrm?.child("a:chExt")?.get("cx")).takeIf { it > 0f } ?: w
        val chH = emu(xfrm?.child("a:chExt")?.get("cy")).takeIf { it > 0f } ?: h
        val sx = if (chW > 0f) w / chW else 1f
        val sy = if (chH > 0f) h / chH else 1f
        val groupFill = DrawingStyle.fill(grpSpPr, c.theme, null, { id -> c.pkg.image(c.part, id) }, parentFill)
        val ops = ArrayList<Op>()
        for (k in g.kids) {
            val (spPr, kind) = when (k.name) {
                "wps:wsp" -> k.child("wps:spPr") to 0
                "pic:pic" -> k.child("pic:spPr") to 1
                "wpg:grpSp" -> k.child("wpg:grpSpPr") to 2
                "w14:contentPart", "wpc:contentPart" -> continue
                else -> continue
            }
            val x = spPr?.child("a:xfrm")
            val cx = emu(x?.child("a:off")?.get("x"))
            val cy = emu(x?.child("a:off")?.get("y"))
            val cw = emu(x?.child("a:ext")?.get("cx"))
            val ch = emu(x?.child("a:ext")?.get("cy"))
            val inner: List<Op> = when (kind) {
                0 -> listOf(shape(c, k, cw, ch, standalone = false, groupFill = groupFill).group)
                1 -> picture(c, k, cw, ch)
                else -> withXfrm(x?.let { XmlNodeCopy.onlyRotation(it) }, groupContent(c, k, cw, ch, groupFill), cw, ch)
            }
            ops.add(Group(inner, Affine(a = sx, d = sy, e = (cx - chOffX) * sx, f = (cy - chOffY) * sy).concat(Affine.scale(1f))))
        }
        return ops
    }

    /** VML (w:pict, w:object): resim, dikdörtgen, oval, çizgi, metin kutusu ve WordArt yazısı. */
    fun vml(c: DocxConverter, node: XmlNode, style: RunStyle): Inline? {
        val shapes = node.kids.filter { it.name.startsWith("v:") && it.name != "v:shapetype" }
        val shape = shapes.firstOrNull() ?: return null
        val css = cssOf(shape["style"])
        var w = length(css["width"]) ?: return null
        var h = length(css["height"]) ?: return null
        if (w <= 0f || h <= 0f) {
            if (shape.name == "v:line") { w = max(w, 1f); h = max(h, 1f) } else return null
        }
        val ops = vmlShape(c, shape, w, h, css)
        if (ops.isEmpty() && shape.child("v:textbox") == null) return null
        val rot = css["rotation"]?.removeSuffix("fd")?.parseFloatOrNull()?.let { if (css["rotation"]!!.endsWith("fd")) it / 65536f else it } ?: 0f
        val textbox = shape.child("v:textbox")?.child("w:txbxContent")?.let { txbx ->
            val inset = (shape.child("v:textbox")?.get("inset") ?: "").split(',').map { length(it.trim()) }
            TextFrame(
                c.blocksOf(txbx.kids, null),
                insetLeft = inset.getOrNull(0) ?: 7.2f, insetTop = inset.getOrNull(1) ?: 3.6f,
                insetRight = inset.getOrNull(2) ?: 7.2f, insetBottom = inset.getOrNull(3) ?: 3.6f,
                autoGrow = css["mso-fit-shape-to-text"] == "t",
            )
        }
        val group = Group(ops)
        if (css["position"] != "absolute") {
            val inline = if (textbox != null) Group(ops + textOps(textbox, w, h)) else group
            return ObjectInline(w, h, if (rot != 0f) Group(listOf(inline), Affine.rotate(rot, w / 2, h / 2)) else inline, style)
        }
        val hRel = when (css["mso-position-horizontal-relative"]) {
            "page" -> HRel.Page
            "margin" -> HRel.Margin
            "char" -> HRel.Character
            "left-margin-area" -> HRel.LeftMargin
            "right-margin-area" -> HRel.RightMargin
            else -> HRel.Column
        }
        val vRel = when (css["mso-position-vertical-relative"]) {
            "page" -> VRel.Page
            "margin" -> VRel.Margin
            "line" -> VRel.Line
            "top-margin-area" -> VRel.TopMargin
            "bottom-margin-area" -> VRel.BottomMargin
            else -> VRel.Paragraph
        }
        fun posAlign(v: String?): PosAlign = when (v) {
            "left" -> PosAlign.Left; "center" -> PosAlign.Center; "right" -> PosAlign.Right
            "top" -> PosAlign.Top; "bottom" -> PosAlign.Bottom; "inside" -> PosAlign.Inside; "outside" -> PosAlign.Outside
            else -> PosAlign.None
        }
        val wrapType = node.findAll("w10:wrap").firstOrNull()?.get("type")
        val z = css["z-index"]?.toLongOrNull() ?: 0
        val wrap = when (wrapType) {
            "square" -> Wrap.Square
            "tight", "through" -> Wrap.Tight
            "topAndBottom" -> Wrap.TopBottom
            else -> if (z < 0 || wrapType == "none") Wrap.None else Wrap.Square
        }
        return AnchorInline(
            FloatObject(
                w, h, group, textbox,
                hRel = hRel, hAlign = posAlign(css["mso-position-horizontal"]),
                x = length(css["margin-left"]) ?: length(css["left"]) ?: 0f,
                vRel = vRel, vAlign = posAlign(css["mso-position-vertical"]),
                y = length(css["margin-top"]) ?: length(css["top"]) ?: 0f,
                wrap = wrap, behind = z < 0, z = z, rotation = rot,
            ),
        )
    }

    private fun vmlShape(c: DocxConverter, shape: XmlNode, w: Float, h: Float, css: Map<String, String>): List<Op> {
        val ops = ArrayList<Op>()
        val filled = shape["filled"]?.let { it != "f" && it != "false" } ?: true
        val stroked = shape["stroked"]?.let { it != "f" && it != "false" } ?: true
        val fillColor = vmlColor(shape["fillcolor"]) ?: vmlColor(shape.child("v:fill")?.get("color")) ?: Argb.WHITE
        val fillOpacity = shape.child("v:fill")?.get("opacity")?.let { vmlFraction(it) } ?: 1f
        val strokeColor = vmlColor(shape["strokecolor"]) ?: vmlColor(shape.child("v:stroke")?.get("color")) ?: Argb.BLACK
        val strokeWeight = length(shape["strokeweight"]) ?: 0.75f
        val imageData = shape.child("v:imagedata")
        val img = imageData?.let { c.pkg.image(c.part, it["r:id"] ?: it["r:pict"]) }
        if (img != null) {
            val crop = Box(vmlFraction(imageData["cropleft"]), vmlFraction(imageData["croptop"]), vmlFraction(imageData["cropright"]), vmlFraction(imageData["cropbottom"]))
            val gray = imageData["grayscale"] == "t"
            ops.add(ImageOp(img, Box(0f, 0f, w, h), crop.takeIf { it.left != 0f || it.top != 0f || it.right != 0f || it.bottom != 0f }, 1f, gray, chromaKey = vmlColor(imageData["chromakey"])))
            return ops
        }
        val textPath = shape.child("v:textpath")
        if (textPath != null) {
            val text = textPath["string"].orEmpty()
            val tcss = cssOf(textPath["style"])
            val face = FontBook.current.resolve(tcss["font-family"]?.trim('"', '\''), tcss["font-weight"] == "bold", tcss["font-style"] == "italic")
            if (text.isNotBlank()) {
                val size = h / (face.ascent + face.descent).coerceAtLeast(0.5f) * 0.95f
                val color = if (filled) Argb.withAlpha(fillColor, fillOpacity) else strokeColor
                ops.add(TextOp(0f, face.ascent * size, text, face, size, color, w))
            }
            return ops
        }
        val path: PathData = when (shape.name) {
            "v:oval" -> PathData.ellipse(Box(0f, 0f, w, h))
            "v:roundrect" -> {
                val arc = vmlFraction(shape["arcsize"]).takeIf { it > 0f } ?: 0.2f
                val r = minOf(w, h) * arc / 2
                PathBuilder().roundRect(0f, 0f, w, h, r, r).build()
            }
            "v:line" -> {
                val from = shape["from"]?.split(',')?.map { length(it.trim()) ?: 0f } ?: listOf(0f, 0f)
                val to = shape["to"]?.split(',')?.map { length(it.trim()) ?: 0f } ?: listOf(w, h)
                PathData.line(from.getOrElse(0) { 0f }, from.getOrElse(1) { 0f }, to.getOrElse(0) { w }, to.getOrElse(1) { h })
            }
            "v:shape" -> shape["path"]?.let { VmlPath.parse(it, w, h, cssOf(null), shape["coordsize"]) } ?: PathData.rect(0f, 0f, w, h)
            else -> PathData.rect(0f, 0f, w, h)
        }
        val isLine = shape.name == "v:line"
        val fill = if (filled && !isLine) SolidFill(Argb.withAlpha(fillColor, fillOpacity)) else null
        val dash = when (shape.child("v:stroke")?.get("dashstyle")) {
            "dash", "longDash" -> floatArrayOf(strokeWeight * 4, strokeWeight * 3)
            "dot", "1 1", "shortdot" -> floatArrayOf(strokeWeight, strokeWeight)
            "dashDot" -> floatArrayOf(strokeWeight * 4, strokeWeight * 3, strokeWeight, strokeWeight * 3)
            else -> null
        }
        val stroke = if (stroked) Stroke(strokeWeight, strokeColor, dash, LineCap.Butt, LineJoin.Miter) else null
        if (fill != null || stroke != null) ops.add(ShapeOp(path, fill, stroke))
        return ops
    }

    fun cssOf(style: String?): Map<String, String> {
        style ?: return emptyMap()
        val out = HashMap<String, String>()
        for (part in style.split(';')) {
            val i = part.indexOf(':')
            if (i <= 0) continue
            out[part.substring(0, i).trim().lowercase()] = part.substring(i + 1).trim()
        }
        return out
    }

    /** CSS/VML uzunluğu: pt, in, cm, mm, px; birimsiz değer EMU sayılmaz (VML'de piksel). */
    fun length(v: String?): Float? {
        val t = v?.trim() ?: return null
        if (t.isEmpty()) return null
        val m = RX_DOCXDRAWING_1.find(t) ?: return null
        val n = m.groupValues[1].parseFloatOrNull() ?: return null
        return when (m.groupValues[2]) {
            "pt" -> n
            "in" -> n * 72f
            "cm" -> n * 72f / 2.54f
            "mm" -> n * 72f / 25.4f
            "pc" -> n * 12f
            "px", "" -> n * 0.75f
            "emu" -> n / EMU_PER_PT
            else -> n
        }
    }

    private fun vmlFraction(v: String?): Float {
        val t = v?.trim() ?: return 0f
        if (t.endsWith("f")) return (t.dropLast(1).parseFloatOrNull() ?: 0f) / 65536f
        if (t.endsWith("%")) return (t.dropLast(1).parseFloatOrNull() ?: 0f) / 100f
        return t.parseFloatOrNull() ?: 0f
    }

    private fun vmlColor(v: String?): Int? {
        val t = v?.trim()?.substringBefore(' ') ?: return null
        if (t.isEmpty()) return null
        return CssColor.parse(t) ?: if (t.startsWith("#") && t.length == 4) CssColor.parse(t) else null
    }
}

/** xfrm'den yalnız döndürmeyi ya da yalnız çevirmeyi ayırmak için küçük kopyalar. */
internal object XmlNodeCopy {
    fun withoutRotation(x: XmlNode): XmlNode {
        val attrs = HashMap(x.attrs)
        attrs.remove("rot")
        return XmlNode(x.name, attrs)
    }

    fun onlyRotation(x: XmlNode): XmlNode {
        val attrs = HashMap<String, String>()
        x["rot"]?.let { attrs["rot"] = it }
        return XmlNode(x.name, attrs)
    }

    fun withKids(x: XmlNode, kids: List<XmlNode>): XmlNode {
        val out = XmlNode(x.name, x.attrs)
        out.items.addAll(kids)
        return out
    }
}

/** VML yol dili (m, l, c, x, e, r, v, t …) → yol; koordinatlar coordsize'a göre ölçeklenir. */
internal object VmlPath {
    fun parse(path: String, w: Float, h: Float, unused: Map<String, String>, coordsize: String?): PathData? {
        val cs = coordsize?.split(',')?.mapNotNull { it.trim().parseFloatOrNull() }
        val cw = cs?.getOrNull(0)?.takeIf { it > 0f } ?: 1000f
        val ch = cs?.getOrNull(1)?.takeIf { it > 0f } ?: 1000f
        val sx = w / cw
        val sy = h / ch
        val b = PathBuilder()
        val tokens = RX_DOCXDRAWING_2.findAll(path).map { it.value }.toList()
        var i = 0
        var cmd = ""
        fun num(): Float {
            while (i < tokens.size && tokens[i].first().isLetter()) return 0f
            val v = tokens.getOrNull(i++)?.let { if (it.startsWith("@")) 0f else it.parseFloatOrNull() } ?: 0f
            return v
        }
        fun hasNum() = i < tokens.size && !tokens[i].first().isLetter()
        while (i < tokens.size) {
            if (tokens[i].first().isLetter()) { cmd = tokens[i]; i++ }
            when (cmd) {
                "m" -> b.moveTo(num() * sx, num() * sy)
                "l" -> { do b.lineTo(num() * sx, num() * sy) while (hasNum()) }
                "c" -> { do b.cubicTo(num() * sx, num() * sy, num() * sx, num() * sy, num() * sx, num() * sy) while (hasNum()) }
                "r" -> { do { val dx = num() * sx; val dy = num() * sy; b.lineTo(b.x + dx, b.y + dy) } while (hasNum()) }
                "t" -> { val dx = num() * sx; val dy = num() * sy; b.moveTo(b.x + dx, b.y + dy) }
                "v" -> { do { val x0 = b.x; val y0 = b.y; b.cubicTo(x0 + num() * sx, y0 + num() * sy, x0 + num() * sx, y0 + num() * sy, x0 + num() * sx, y0 + num() * sy) } while (hasNum()) }
                "x" -> b.close()
                "e", "ns", "nf" -> Unit
                else -> { if (hasNum()) num() }
            }
            if (cmd == "x" || cmd == "e" || cmd == "ns" || cmd == "nf") cmd = ""
        }
        if (b.isEmpty) return null
        return b.build()
    }
}

/** Çizilemeyen grafik ve SmartArt için gri çerçeve. */
internal object ChartPlaceholder {
    fun ops(w: Float, h: Float): List<Op> = listOf(
        ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(Argb.rgb(246, 246, 246)), Stroke(0.75f, Argb.rgb(190, 190, 190))),
    )
}

private val RX_DOCXDRAWING_1 = Regex("^(-?[0-9.]+)\\s*([a-z%]*)$")
private val RX_DOCXDRAWING_2 = Regex("[a-z]+|-?[0-9.]+|@[0-9]+")
