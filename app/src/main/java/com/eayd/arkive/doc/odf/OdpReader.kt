package com.eayd.arkive.doc.odf

import com.eayd.arkive.doc.drawingml.FillMode
import com.eayd.arkive.doc.drawingml.ShapeOutline
import com.eayd.arkive.doc.drawingml.ShapePath
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.Block
import com.eayd.arkive.doc.flow.BlockLayout
import com.eayd.arkive.doc.flow.BorderLine
import com.eayd.arkive.doc.flow.Cell
import com.eayd.arkive.doc.flow.CellBorders
import com.eayd.arkive.doc.flow.HeightRule
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.ParagraphMeasure
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.flow.Row
import com.eayd.arkive.doc.flow.Table
import com.eayd.arkive.doc.flow.TableLayout
import com.eayd.arkive.doc.flow.TextFrame
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.VMerge
import com.eayd.arkive.doc.flow.render
import com.eayd.arkive.doc.graphics.Svg
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageFormat
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.PathBuilder
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.page.TextOp
import com.eayd.arkive.doc.pptx.SlideDeck
import com.eayd.arkive.doc.xml.Base64
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseDoubleOrNull
import com.eayd.arkive.doc.xml.parseFloatOrNull
import com.eayd.arkive.i18n.Txt
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.tan

/**
 * OpenDocument sunusu ve çizimi (.odp, .otp, .odg, .otg): ana sayfalar (arka plan, süsler, alt bilgi, tarih ve slayt
 * numarası), sayfa arka planları, yer tutucuların sunu stilleri ve ana hat düzeyleri, özel şekiller (denklemli
 * geometri), çerçeveler (metin, resim, tablo, nesne yedek resmi), gruplar, dönüşümler, dolgu/çizgi/gölge biçimleri.
 */
object OdpReader {
    fun read(pkg: OpcPackage): SlideDeck {
        val content = pkg.xml("content.xml", keepWhitespace = true) ?: throw DocFormatException(Txt.docs.odfUnreadable)
        val styles = pkg.xml("styles.xml", keepWhitespace = true)
        return OdpConverter(pkg, content, styles).convert()
    }
}

internal class OdpConverter(private val pkg: OpcPackage, private val content: XmlNode, internal val stylesRoot: XmlNode?) {
    private val st = OdfStyles(stylesRoot, content)
    private var incomplete = false

    /** Stil tablosu (e-tablo okuyucusu hücre stilleri için de kullanır). */
    internal val styles: OdfStyles get() = st

    /** Çizimlerden biri tam çizilemedi mi. */
    internal val incompleteDrawing: Boolean get() = incomplete

    /** Şeklin yerel kutusundan sayfaya dönüşümü (draw:transform ya da svg:x/svg:y). */
    internal fun placementOf(n: XmlNode): Affine = placement(n)

    /** E-tablo çizimi: şekli sayfa bağlamı olmadan kendi konumunda çizer. */
    internal fun drawShape(n: XmlNode, forms: XmlNode? = null): List<Op> {
        val map = HashMap<String, XmlNode>()
        forms?.let { collectForms(it, map) }
        val ops = ArrayList<Op>()
        shape(n, Ctx(false, 1, 1, null, null, null, null, Argb.WHITE, "", map), ops)
        return ops
    }
    private val imageCache = HashMap<String, ImageRef?>()
    private val footers = HashMap<String, String>()
    private val headers = HashMap<String, String>()
    private val dates = HashMap<String, XmlNode>()
    private val dataStyles = HashMap<String, XmlNode>()
    private var format = "odp"

    private val settings: String by lazy(LazyThreadSafetyMode.NONE) { pkg.bytes("settings.xml")?.let { String(it, Charsets.UTF_8) }.orEmpty() }

    /** Uyumluluk ayarı: sığdırılan metinde sondaki boş paragraflar dikey hizaya katılır (yoksa yok sayılır). */
    private val trailingLines: Boolean by lazy(LazyThreadSafetyMode.NONE) { setting("UseTrailingEmptyLinesInLayout") }

    /** Paragraf aralıkları toplanır; kapalıysa iki paragraf arasında üst ve alt boşluğun büyüğü kalır. */
    private val summation: Boolean by lazy(LazyThreadSafetyMode.NONE) { setting("ParagraphSummation") }

    private fun setting(name: String): Boolean = Regex("config:name=\"$name\"[^>]*>\\s*true").containsMatchIn(settings)

    /** LibreOffice metin motorunun aralıkları: ilk paragrafın üstü ve sonuncunun altı yok sayılır. */
    private fun spaced(ps: List<Paragraph>): List<Paragraph> = ps.mapIndexed { i, p ->
        val st = p.style
        val before = when {
            i == 0 -> 0f
            summation -> st.spaceBefore
            else -> max(0f, st.spaceBefore - ps[i - 1].style.spaceAfter)
        }
        val after = if (i == ps.lastIndex) 0f else st.spaceAfter
        if (before == st.spaceBefore && after == st.spaceAfter) p else Paragraph(p.inlines, st.withSpacing(before, after), p.mark, p.label, p.frame)
    }

    /** Çizimin bağlamı: ana sayfa mı (stiller styles.xml'de), slayt numarası, alt bilgi ve arka plan rengi. */
    private class Ctx(
        val inStyles: Boolean,
        val number: Int,
        val total: Int,
        val footer: String?,
        val header: String?,
        val date: String?,
        val masterName: String?,
        val background: Int,
        val slideName: String = "",
        val forms: Map<String, XmlNode> = emptyMap(),
    )

    fun convert(): SlideDeck {
        val body = content.child("office:body") ?: throw DocFormatException(Txt.docs.odfUnreadable)
        val root = body.child("office:presentation") ?: body.child("office:drawing")?.also { format = "odg" }
            ?: throw DocFormatException(Txt.docs.odfUnreadable)
        for (r in listOfNotNull(content, stylesRoot)) {
            for (c in listOfNotNull(r.child("office:automatic-styles"), r.child("office:styles"))) {
                for (k in c.kids) if (k.name == "number:date-style" || k.name == "number:time-style") k["style:name"]?.let { dataStyles[it] = k }
            }
        }
        for (k in root.kids) when (k.name) {
            "presentation:footer-decl" -> k["presentation:name"]?.let { footers[it] = k.deepText() }
            "presentation:header-decl" -> k["presentation:name"]?.let { headers[it] = k.deepText() }
            "presentation:date-time-decl" -> k["presentation:name"]?.let { dates[it] = k }
        }
        val pages = root.children("draw:page")
        if (pages.isEmpty()) throw DocFormatException(Txt.docs.odfUnreadable)
        val out = ArrayList<Page>()
        for ((i, p) in pages.withIndex()) {
            out.add(
                try {
                    slide(p, i + 1, pages.size)
                } catch (e: RuntimeException) {
                    incomplete = true
                    val (w, h) = pageSize(master(p))
                    Page(w, h, Group(emptyList()))
                },
            )
        }
        return SlideDeck(out, format, incomplete)
    }

    private fun master(page: XmlNode): XmlNode? = st.masterPages[page["draw:master-page-name"]] ?: st.masterPages.values.firstOrNull()

    private fun pageSize(master: XmlNode?): Pair<Float, Float> {
        val layout = master?.get("style:page-layout-name")?.let { st.pageLayouts[it] }?.child("style:page-layout-properties")
        val w = OdfUnits.length(layout?.get("fo:page-width"))?.takeIf { it > 1f } ?: 793.7f
        val h = OdfUnits.length(layout?.get("fo:page-height"))?.takeIf { it > 1f } ?: 446.5f
        return w to h
    }

    /**
     * Slayt: arka plan (slaydın kendi dolgusu, yoksa ana sayfanın çizim sayfası stili, o da yoksa "<ana sayfa>-background"
     * sunu stili; bu stil dolgu türü yazmamışsa LibreOffice gibi varsayılan renkte düz dolgu), ana sayfa nesneleri
     * (alt bilgi, tarih, slayt numarası slaydın ayarlarına göre) ve slayt nesneleri.
     */
    private fun slide(page: XmlNode, number: Int, total: Int): Page {
        val master = master(page)
        val (w, h) = pageSize(master)
        val dp = st.props("drawing-page", page["draw:style-name"], "drawing-page-properties")
        val pageBox = Box(0f, 0f, w, h)
        val ops = ArrayList<Op>()
        val bgVisible = dp["presentation:background-visible"] != "false"
        val objVisible = dp["presentation:background-objects-visible"] != "false"
        val masterBg = master?.let { m ->
            val mdp = st.props("drawing-page", m["draw:style-name"], "drawing-page-properties", inStyles = true)
            if (mdp["draw:fill"] != null) mdp else {
                val name = "${m["style:name"]}-background"
                if (st.style("presentation", name, inStyles = true) == null) null else {
                    val p = st.props("presentation", name, "graphic-properties", inStyles = true)
                    val size = mdp["draw:background-size"]?.let { mapOf("draw:background-size" to it) }.orEmpty()
                    (if (p["draw:fill"] != null) p else p + ("draw:fill" to "solid")) + size
                }
            }
        }
        val own = dp.takeIf { it["draw:fill"] != null && it["draw:fill"] != "none" }
        val bgProps = own ?: if (bgVisible) masterBg else null
        var bgColor = Argb.WHITE
        var pageColor = Argb.WHITE
        if (bgProps != null && bgProps["draw:fill"] != "none") {
            val paint = OdfPaint(st, bgProps, ::image, shapeDefaults = false)
            val box = if (bgProps["draw:background-size"] == "border") inner(master, pageBox) else pageBox
            val opacity = OdfUnits.percent(bgProps["draw:opacity"])?.coerceIn(0f, 1f)
            if (bgProps["draw:fill"] == "solid" && box == pageBox && opacity == null && bgProps["draw:opacity-name"] == null) {
                bgColor = paint.fillColor
                pageColor = bgColor
            } else {
                if (bgProps["draw:fill"] == "solid") bgColor = Gradient.mix(Argb.WHITE, paint.fillColor, opacity ?: 1f)
                paint.fill(PathData.rect(box), box, FillMode.Norm, ops)
            }
        }
        val footer = page["presentation:use-footer-name"]?.let { footers[it] }
        val header = page["presentation:use-header-name"]?.let { headers[it] }
        val date = page["presentation:use-date-time-name"]?.let { dates[it] }?.let { dateText(it) }
        val masterName = master?.get("style:name")
        val slideName = page["draw:name"]?.takeIf { !it.matches(Regex("page\\d+")) } ?: Txt.docs.slideName(number)
        val forms = HashMap<String, XmlNode>()
        page.child("office:forms")?.let { f -> collectForms(f, forms) }
        if (master != null && objVisible) {
            val ctx = Ctx(true, number, total, footer, header, date, masterName, bgColor, slideName)
            val slideClasses = page.kids.mapNotNull { it["presentation:class"] }.toSet()
            for (k in master.kids) {
                val cls = k["presentation:class"]
                val show = when (cls) {
                    null -> true
                    "footer" -> "footer" !in slideClasses && dp["presentation:display-footer"] != "false" && !footer.isNullOrEmpty()
                    "date-time" -> "date-time" !in slideClasses && dp["presentation:display-date-time"] != "false" && !date.isNullOrEmpty()
                    "page-number" -> "page-number" !in slideClasses && dp["presentation:display-page-number"] == "true"
                    else -> false
                }
                if (show) shape(k, ctx, ops)
            }
        }
        val ctx = Ctx(false, number, total, footer, header, date, masterName, bgColor, slideName, forms)
        for (k in page.kids) shape(k, ctx, ops)
        return Page(w, h, Group(ops, clip = PathData.rect(pageBox)), background = pageColor)
    }

    /** Sayfa düzeninin kenar boşlukları içindeki alan (draw:background-size="border"). */
    private fun inner(master: XmlNode?, page: Box): Box {
        val p = master?.get("style:page-layout-name")?.let { st.pageLayouts[it] }?.child("style:page-layout-properties") ?: return page
        fun m(side: String) = OdfUnits.length(p["fo:margin-$side"]) ?: 0f
        val b = Box(page.left + m("left"), page.top + m("top"), page.right - m("right"), page.bottom - m("bottom"))
        return if (b.width > 1f && b.height > 1f) b else page
    }

    private fun collectForms(n: XmlNode, out: MutableMap<String, XmlNode>) {
        for (k in n.kids) {
            k["form:id"]?.let { out[it] = k }
            k["xml:id"]?.let { out[it] = k }
            if (k.kids.isNotEmpty()) collectForms(k, out)
        }
    }

    /** Tarih alanı: sabit metin ya da bugünün tarihi (veri stiliyle). */
    private fun dateText(decl: XmlNode): String {
        if (decl["presentation:source"] != "current-date") return decl.deepText()
        return formatDate(decl["style:data-style-name"])
    }

    private fun formatDate(styleName: String?): String {
        val ds = styleName?.let { dataStyles[it] }
        val now = Date()
        if (ds == null) return java.text.DateFormat.getDateInstance(java.text.DateFormat.SHORT).format(now)
        val sb = StringBuilder()
        val twelve = ds.kids.any { it.name == "number:am-pm" }
        for (k in ds.kids) {
            val long = k["number:style"] == "long"
            when (k.name) {
                "number:day" -> sb.append(if (long) "dd" else "d")
                "number:month" -> sb.append(if (k["number:textual"] == "true") (if (long) "MMMM" else "MMM") else if (long) "MM" else "M")
                "number:year" -> sb.append(if (long) "yyyy" else "yy")
                "number:day-of-week" -> sb.append(if (long) "EEEE" else "EEE")
                "number:hours" -> sb.append(if (twelve) (if (long) "hh" else "h") else if (long) "HH" else "H")
                "number:minutes" -> sb.append(if (long) "mm" else "m")
                "number:seconds" -> sb.append(if (long) "ss" else "s")
                "number:am-pm" -> sb.append("a")
                "number:text" -> sb.append('\'').append(k.deepText().replace("'", "''")).append('\'')
            }
        }
        val lang = ds["number:language"]
        val locale = if (lang != null) Locale.forLanguageTag(listOfNotNull(lang, ds["number:country"]).joinToString("-")) else Locale.getDefault()
        return try { SimpleDateFormat(sb.toString(), locale).format(now) } catch (e: IllegalArgumentException) { "" }
    }

    private fun image(href: String?): ImageRef? {
        val h = href?.removePrefix("./")?.takeIf { it.isNotEmpty() && !it.contains("://") } ?: return null
        return imageCache.getOrPut(h) {
            val bytes = pkg.bytes(h) ?: return@getOrPut null
            if (bytes.size > 40 * 1024 * 1024) null else ImageRef(bytes)
        }
    }

    /**
     * Ekranda görünmeyen nesne: kendisi ya da katmanı "none" ya da yalnız yazıcıda ("printer"). LibreOffice'in yanlış
     * gizlenmiş kaydettiği sunum sırasında çizim katmanı gösterilir.
     */
    private fun hidden(n: XmlNode): Boolean {
        val own = n["drawooo:display"] ?: n["draw:display"]
        if (own == "none" || own == "printer") return true
        val layer = n["draw:layer"] ?: return false
        if (layer == "DrawnInSlideshow") return false
        val d = st.layers[layer]?.get("draw:display") ?: return false
        return d == "none" || d == "printer"
    }

    private fun styleOf(n: XmlNode): Pair<String, String?> =
        n["presentation:style-name"]?.let { "presentation" to it } ?: ("graphic" to n["draw:style-name"])

    private fun graphic(n: XmlNode, ctx: Ctx): Map<String, String> {
        val (family, name) = styleOf(n)
        val fb = fallback(n, ctx) ?: return st.props(family, name, "graphic-properties", ctx.inStyles)
        val out = HashMap(st.props("presentation", fb, "graphic-properties", ctx.inStyles))
        st.style(family, name, ctx.inStyles)?.props?.get("graphic-properties")?.let { out.putAll(it) }
        return out
    }

    /**
     * Üst stili yazılmamış yer tutucu stilinin temeli: LibreOffice yer tutucuya her zaman ana sayfanın sunu stilini
     * ("<ana sayfa>-title", "-subtitle", "-outline1", "-notes") uygular; nesnenin kendi stili onun üstüne gelir.
     */
    private fun fallback(n: XmlNode, ctx: Ctx): String? {
        val suffix = when (n["presentation:class"]) {
            "title" -> "title"
            "subtitle" -> "subtitle"
            "outline" -> "outline1"
            "notes" -> "notes"
            else -> return null
        }
        val own = n["presentation:style-name"]?.let { st.style("presentation", it, ctx.inStyles) }
        if (own?.parent != null) return null
        val fb = "${ctx.masterName ?: return null}-$suffix"
        return fb.takeIf { st.style("presentation", it, ctx.inStyles) != null }
    }

    /** Şekli çizer; kendi kutusundaki çizim [placed] ile sayfaya taşınır. */
    private fun shape(n: XmlNode, ctx: Ctx, out: MutableList<Op>) {
        if (hidden(n)) return
        try {
            when (n.name) {
                "draw:g" -> {
                    val ops = ArrayList<Op>()
                    for (k in n.kids) shape(k, ctx, ops)
                    if (ops.isNotEmpty()) out.add(Group(ops))
                }
                "draw:a" -> for (k in n.kids) shape(k, ctx, out)
                "draw:frame" -> frame(n, ctx, out)
                "draw:custom-shape" -> custom(n, ctx, out)
                "draw:rect", "draw:ellipse", "draw:circle", "draw:polygon", "draw:polyline", "draw:path", "draw:regular-polygon", "draw:caption" ->
                    simple(n, ctx, out)
                "draw:line", "draw:connector", "draw:measure" -> line(n, ctx, out)
                "draw:control" -> control(n, ctx, out)
                "dr3d:scene" -> incomplete = true
            }
        } catch (e: RuntimeException) {
            incomplete = true
        }
    }

    private fun size(n: XmlNode): Pair<Float, Float> =
        (OdfUnits.length(n["svg:width"]) ?: 0f) to (OdfUnits.length(n["svg:height"]) ?: 0f)

    /** Yerel kutudan (0,0)-(w,h) sayfaya: draw:transform ya da svg:x/svg:y. */
    private fun placement(n: XmlNode): Affine {
        n["draw:transform"]?.let { t -> transform(t)?.let { return it } }
        return Affine.translate(OdfUnits.length(n["svg:x"]) ?: 0f, OdfUnits.length(n["svg:y"]) ?: 0f)
    }

    /** "rotate (0.5) translate (2cm 3cm)": dönüşümler yazıldığı sırayla uygulanır; açılar radyan, saat yönünün tersine. */
    private fun transform(t: String): Affine? {
        var m = Affine()
        var any = false
        val rx = Regex("([a-zA-Z]+)\\s*\\(([^)]*)\\)")
        for (match in rx.findAll(t)) {
            val args = match.groupValues[2].trim().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }
            val step = when (match.groupValues[1]) {
                "rotate" -> Affine.rotate(-Math.toDegrees(args.getOrNull(0)?.parseDoubleOrNull() ?: 0.0).toFloat())
                "translate" -> Affine.translate(OdfUnits.length(args.getOrNull(0)) ?: 0f, OdfUnits.length(args.getOrNull(1)) ?: 0f)
                "scale" -> {
                    val sx = args.getOrNull(0)?.parseFloatOrNull() ?: 1f
                    Affine.scale(sx, args.getOrNull(1)?.parseFloatOrNull() ?: sx)
                }
                "skewX" -> Affine(c = tan(-(args.getOrNull(0)?.parseDoubleOrNull() ?: 0.0)).toFloat())
                "skewY" -> Affine(b = tan(-(args.getOrNull(0)?.parseDoubleOrNull() ?: 0.0)).toFloat())
                "matrix" -> if (args.size == 6) Affine(
                    args[0].parseFloatOrNull() ?: 1f, args[1].parseFloatOrNull() ?: 0f, args[2].parseFloatOrNull() ?: 0f,
                    args[3].parseFloatOrNull() ?: 1f, OdfUnits.length(args[4]) ?: 0f, OdfUnits.length(args[5]) ?: 0f,
                ) else null
                else -> null
            } ?: continue
            m = step.concat(m)
            any = true
        }
        return if (any) m else null
    }

    private fun textBase(n: XmlNode, ctx: Ctx, background: Int): TextBase {
        val (family, name) = styleOf(n)
        val cls = n["presentation:class"]
        val outline = if (cls == "outline" && ctx.masterName != null) { level: Int -> "${ctx.masterName}-outline$level" } else null
        val fb = fallback(n, ctx)
        return TextBase(family, name, outline, listStyle(family, name, ctx, fb), background, defaultSize = 18f, fallback = fb)
    }

    private fun listStyle(family: String, name: String?, ctx: Ctx, fallback: String? = null): XmlNode? {
        val chain = st.styleChain(family, name, ctx.inStyles) + (fallback?.let { st.styleChain("presentation", it, ctx.inStyles) } ?: emptyList())
        for (s in chain) {
            s.listStyle?.let { ls -> st.listStyles[ls]?.let { return it } }
            s.node.child("style:graphic-properties")?.child("text:list-style")?.let { return it }
        }
        return null
    }

    private fun texter(ctx: Ctx) = OdfDrawText(st, ctx.inStyles, ::image) { f -> fieldText(f, ctx) }

    private fun fieldText(f: XmlNode, ctx: Ctx): String? = when (f.name) {
        "text:page-number" -> ctx.number.toString()
        "text:page-count" -> ctx.total.toString()
        "loext:page-name", "text:page-name" -> ctx.slideName
        "presentation:footer" -> ctx.footer.orEmpty()
        "presentation:header" -> ctx.header.orEmpty()
        "presentation:date-time" -> ctx.date.orEmpty()
        "text:date", "text:time" -> if (f["text:fixed"] == "true") null else formatDate(f["style:data-style-name"]).ifEmpty { null }
        else -> null
    }

    /** Arka plan rengi: düz dolgusu varsa o, yoksa sayfanınki (otomatik yazı rengi için). */
    private fun backOf(g: Map<String, String>, ctx: Ctx): Int =
        if (g["draw:fill"] == "solid") OdfUnits.color(g["draw:fill-color"]) ?: ctx.background else ctx.background

    /**
     * Özel şekil. Tek eksende aynalanmış şekillerde LibreOffice aynalamayı döndürmeden sonra (şeklin ortasında)
     * uygular; bu yüzden dönme yönü ters çevrilir.
     */
    private fun custom(n: XmlNode, ctx: Ctx, out: MutableList<Op>) {
        val (w, h) = size(n)
        val g = graphic(n, ctx)
        val paint = OdfPaint(st, g, ::image, shapeDefaults = true)
        val geo = n.child("draw:enhanced-geometry")
        val outline = EnhancedGeometry.outline(geo, w, h, paint.hasFill, paint.stroke != null)
        val ops = ArrayList<Op>()
        val paras = texter(ctx).paragraphs(n, textBase(n, ctx, backOf(g, ctx)))
        if (geo?.get("draw:text-path") == "true") {
            if (paras.isNotEmpty()) fontwork(paras, w, h, paint, ops)
        } else {
            paint.draw(outline, w, h, ops, EnhancedGeometry.colorData(geo?.get("draw:type")))
            if (paras.isNotEmpty()) {
                val area = Box(outline.textLeft, outline.textTop, outline.textRight, outline.textBottom)
                val angle = geo?.get("draw:text-rotate-angle")?.parseFloatOrNull() ?: 0f
                textOps(paras, area, g, wrap = g["fo:wrap-option"] != "no-wrap", PosAlign.Top, angle, ops)
            }
        }
        if (ops.isEmpty()) return
        var m = placement(n)
        if ((geo?.get("draw:mirror-vertical") == "true") != (geo?.get("draw:mirror-horizontal") == "true") && n["draw:transform"] != null) {
            val cx = m.mapX(w / 2, h / 2)
            val cy = m.mapY(w / 2, h / 2)
            m = Affine.translate(cx, cy).concat(Affine(a = m.a, b = m.c, c = m.b, d = m.d)).concat(Affine.translate(-w / 2, -h / 2))
        }
        out.add(Group(ops, m))
    }

    /**
     * Yazı sanatı (Fontwork): metin şeklin kutusuna gerilir, şeklin dolgu rengiyle yazılır; şekil yolunun kendisi
     * çizilmez. Eğri boyunca bükme yapılmaz.
     */
    private fun fontwork(paras: List<Paragraph>, w: Float, h: Float, paint: OdfPaint, ops: MutableList<Op>) {
        val lines = paras.filter { p -> p.inlines.any { it is TextInline && it.text.isNotBlank() } }
        if (lines.isEmpty() || w <= 0f || h <= 0f) return
        val color = if (paint.hasFill) paint.mainColor else paint.strokeColor
        val lineH = h / lines.size
        for ((i, p) in lines.withIndex()) {
            val text = p.inlines.filterIsInstance<TextInline>().joinToString("") { it.text }.trim()
            val style = p.inlines.filterIsInstance<TextInline>().first().style
            val face = style.font
            val size = lineH / (face.ascent + face.descent).coerceAtLeast(0.5f)
            val natural = face.measure(text) * size
            if (natural <= 0f) continue
            val sx = w / natural
            val base = i * lineH + face.ascent * size
            ops.add(Group(listOf(TextOp(0f, base, text, face, size, color, natural)), Affine(a = sx)))
        }
    }

    /** Form denetimi (metin kutusu, düğme, onay kutusu, etiket): basit görünüm, kayıtlı değer ya da etiketiyle. */
    private fun control(n: XmlNode, ctx: Ctx, out: MutableList<Op>) {
        val (w, h) = size(n)
        if (w <= 0f || h <= 0f) return
        val form = n["draw:control"]?.let { ctx.forms[it] }
        val g = graphic(n, ctx)
        val back = OdfUnits.color(g["fo:background-color"])
        val kind = form?.localName ?: "text"
        val label = form?.get("form:label") ?: form?.get("form:current-value") ?: form?.get("form:value") ?: ""
        val ops = ArrayList<Op>()
        val face = com.eayd.arkive.doc.font.FontBook.current.resolve("Liberation Sans", false, false)
        val size = min(10f, h * 0.6f).coerceAtLeast(4f)
        val gray = Argb.rgb(128, 128, 128)
        fun text(s: String, x: Float, center: Boolean) {
            if (s.isEmpty()) return
            val tw = face.measure(s) * size
            val tx = if (center) (w - tw) / 2 else x
            ops.add(TextOp(tx, h / 2 + (face.ascent - face.descent) * size / 2, s, face, size, Argb.BLACK, tw))
        }
        when (kind) {
            "button" -> {
                ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(back ?: Argb.rgb(221, 221, 221)), Stroke(0.75f, gray)))
                text(label, 0f, true)
            }
            "checkbox", "radio" -> {
                val s = min(h, 10f)
                val box = Box(1f, (h - s) / 2, 1f + s, (h + s) / 2)
                ops.add(ShapeOp(if (kind == "radio") PathData.ellipse(box) else PathData.rect(box), SolidFill(Argb.WHITE), Stroke(0.75f, gray)))
                if (form?.get("form:current-state") == "checked" || form?.get("form:selected") == "true") {
                    ops.add(ShapeOp(PathBuilder().moveTo(box.left + s * 0.2f, box.top + s * 0.5f).lineTo(box.left + s * 0.42f, box.bottom - s * 0.2f).lineTo(box.right - s * 0.15f, box.top + s * 0.2f).build(), null, Stroke(1.2f, Argb.BLACK)))
                }
                text(label, s + 5f, false)
            }
            "fixed-text", "frame" -> {
                if (back != null) ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(back)))
                if (kind == "frame") ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), null, Stroke(0.75f, gray)))
                text(label, 2f, false)
            }
            else -> {
                ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(back ?: Argb.WHITE), Stroke(0.75f, gray)))
                text(label, 3f, false)
            }
        }
        out.add(Group(ops, placement(n)))
    }

    /** Dikdörtgen, elips/daire (dilim, kiriş, yay), çokgen, çoklu çizgi, yol, düzgün çokgen ve açıklama balonu. */
    private fun simple(n: XmlNode, ctx: Ctx, out: MutableList<Op>) {
        val (w, h) = size(n)
        val g = graphic(n, ctx)
        val open = n.name == "draw:polyline" || (n.name == "draw:ellipse" || n.name == "draw:circle") && n["draw:kind"] == "arc"
        val paint = OdfPaint(st, g, ::image, shapeDefaults = true)
        val path: PathData = when (n.name) {
            "draw:rect", "draw:caption" -> {
                val r = OdfUnits.length(n["draw:corner-radius"]) ?: 0f
                if (r > 0f) PathBuilder().roundRect(0f, 0f, w, h, min(r, min(w, h) / 2)).build() else PathData.rect(0f, 0f, w, h)
            }
            "draw:ellipse", "draw:circle" -> {
                val kind = n["draw:kind"] ?: "full"
                if (kind == "full") PathData.ellipse(Box(0f, 0f, w, h)) else {
                    val a0 = angle(n["draw:start-angle"])
                    var a1 = angle(n["draw:end-angle"])
                    if (a1 <= a0) a1 += 360f
                    val b = PathBuilder()
                    if (kind == "section") b.moveTo(w / 2, h / 2)
                    b.arc(w / 2, h / 2, w / 2, h / 2, -a0, -(a1 - a0), connect = kind == "section")
                    if (kind != "arc") b.close()
                    b.build()
                }
            }
            "draw:polygon", "draw:polyline" -> {
                val pts = OdfPaint.numbers(n["draw:points"] ?: n["svg:points"])
                val (sx, sy, ox, oy) = viewScale(n, w, h)
                val b = PathBuilder()
                var i = 0
                while (i + 1 < pts.size) {
                    val x = (pts[i] - ox) * sx; val y = (pts[i + 1] - oy) * sy
                    if (i == 0) b.moveTo(x, y) else b.lineTo(x, y)
                    i += 2
                }
                if (n.name == "draw:polygon") b.close()
                b.build()
            }
            "draw:path" -> {
                val d = n["svg:d"] ?: return
                val (sx, sy, ox, oy) = viewScale(n, w, h)
                Svg.path(d).transform(Affine(a = sx, d = sy, e = -ox * sx, f = -oy * sy))
            }
            "draw:regular-polygon" -> regular(n, w, h)
            else -> return
        }
        val closed = path.verbs.any { it == PathData.CLOSE }
        val fill = if (open || (n.name == "draw:path" && !closed)) FillMode.None else FillMode.Norm
        val outline = ShapeOutline(listOf(ShapePath(path, fill, true)), 0f, 0f, w, h)
        val ops = ArrayList<Op>()
        paint.draw(outline, w, h, ops)
        if (n.name == "draw:caption") {
            val px = OdfUnits.length(n["draw:caption-point-x"])
            val py = OdfUnits.length(n["draw:caption-point-y"])
            if (px != null && py != null) {
                val cx = min(max(px, 0f), w); val cy = min(max(py, 0f), h)
                paint.line(PathData.line(if (px < 0f || px > w) cx else w / 2, if (py < 0f || py > h) cy else h / 2, px, py), ops)
            }
        }
        val paras = texter(ctx).paragraphs(n, textBase(n, ctx, backOf(g, ctx)))
        if (paras.isNotEmpty()) {
            textOps(paras, Box(0f, 0f, w, h), g, wrap = true, PosAlign.Center, 0f, ops)
        }
        if (ops.isNotEmpty()) out.add(Group(ops, placement(n)))
    }

    private data class Scale(val sx: Float, val sy: Float, val ox: Float, val oy: Float)

    private fun viewScale(n: XmlNode, w: Float, h: Float): Scale {
        val vb = OdfPaint.numbers(n["svg:viewBox"])
        if (vb.size != 4 || vb[2] == 0f || vb[3] == 0f) return Scale(72f / 2540f, 72f / 2540f, 0f, 0f)
        return Scale(w / vb[2], h / vb[3], vb[0], vb[1])
    }

    private fun angle(v: String?): Float {
        val s = v?.trim() ?: return 0f
        return when {
            s.endsWith("deg") -> s.removeSuffix("deg").parseFloatOrNull() ?: 0f
            s.endsWith("rad") -> Math.toDegrees(s.removeSuffix("rad").parseDoubleOrNull() ?: 0.0).toFloat()
            s.endsWith("grad") -> (s.removeSuffix("grad").parseFloatOrNull() ?: 0f) * 0.9f
            else -> s.parseFloatOrNull() ?: 0f
        }
    }

    private fun regular(n: XmlNode, w: Float, h: Float): PathData {
        val corners = (n["draw:corners"]?.toIntOrNull() ?: 5).coerceIn(3, 100)
        val concave = n["draw:concave"] == "true"
        val sharp = OdfUnits.percent(n["draw:sharpness"]) ?: 0.5f
        val b = PathBuilder()
        val pts = if (concave) corners * 2 else corners
        for (i in 0 until pts) {
            val a = -Math.PI / 2 + i * 2 * Math.PI / pts
            val r = if (concave && i % 2 == 1) 1f - sharp else 1f
            val x = w / 2 + (w / 2 * r * cos(a)).toFloat()
            val y = h / 2 + (h / 2 * r * sin(a)).toFloat()
            if (i == 0) b.moveTo(x, y) else b.lineTo(x, y)
        }
        return b.close().build()
    }

    /** Çizgi, bağlayıcı (yolu varsa o) ve ölçü çizgisi. Koordinatlar sayfanındır. */
    private fun line(n: XmlNode, ctx: Ctx, out: MutableList<Op>) {
        val g = graphic(n, ctx)
        val paint = OdfPaint(st, g, ::image, shapeDefaults = true)
        val x1 = OdfUnits.length(n["svg:x1"]) ?: 0f
        val y1 = OdfUnits.length(n["svg:y1"]) ?: 0f
        val x2 = OdfUnits.length(n["svg:x2"]) ?: 0f
        val y2 = OdfUnits.length(n["svg:y2"]) ?: 0f
        val d = n["svg:d"]
        val path = if (n.name == "draw:connector" && d != null) {
            Svg.path(d).transform(Affine.scale(72f / 2540f))
        } else PathData.line(x1, y1, x2, y2)
        val ops = ArrayList<Op>()
        if (paint.hasShadow) paint.shadow(ShapeOutline(listOf(ShapePath(path, FillMode.None, true)), 0f, 0f, 0f, 0f), ops)
        paint.line(path, ops)
        val t = n["draw:transform"]?.let { transform(it) }
        if (ops.isNotEmpty()) out.add(if (t != null) Group(ops, t) else Group(ops))
    }

    /** Çerçeve: metin kutusu, resim, tablo ya da nesne (grafik, formül...). Boş yer tutucular çizilmez. */
    private fun frame(n: XmlNode, ctx: Ctx, out: MutableList<Op>) {
        if (n["presentation:placeholder"] == "true" && !ctx.inStyles) return
        val (w, h) = size(n)
        val g = graphic(n, ctx)
        val ops = ArrayList<Op>()
        val images = n.children("draw:image")
        val box = n.child("draw:text-box")
        val table = n.child("table:table")
        val obj = n.child("draw:object") ?: n.child("draw:object-ole")
        val paint = OdfPaint(st, g, ::image, shapeDefaults = false)
        val rect = ShapeOutline(listOf(ShapePath(PathData.rect(0f, 0f, w, h), FillMode.Norm, true)), 0f, 0f, w, h)
        when {
            box != null -> {
                paint.draw(rect, w, h, ops)
                val paras = texter(ctx).paragraphs(box, textBase(n, ctx, backOf(g, ctx)))
                if (paras.isNotEmpty()) {
                    val wrap = g["draw:auto-grow-width"] != "true"
                    textOps(paras, Box(0f, 0f, w, h), g, wrap, PosAlign.Top, 0f, ops)
                }
            }
            table != null -> table(table, n, w, h, ctx, ops)
            obj != null -> {
                val ref = images.asSequence().mapNotNull { image(it["xlink:href"]) }.firstOrNull { it.format != ImageFormat.UNKNOWN }
                val href = obj["xlink:href"].orEmpty().removePrefix("./")
                val embedded = href.isNotEmpty() && !href.startsWith("/") && !href.contains(":") && pkg.bytes("$href/content.xml") != null
                if (ref != null) {
                    ops.add(ImageOp(ref, Box(0f, 0f, w, h)))
                } else {
                    incomplete = true
                    if (embedded) ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(Argb.rgb(242, 242, 242)), Stroke(0.5f, Argb.rgb(180, 180, 180))))
                }
            }
            n.child("draw:plugin") != null || n.child("draw:applet") != null || n.child("draw:floating-frame") != null -> {
                val ref = images.asSequence().mapNotNull { image(it["xlink:href"]) }.firstOrNull { it.format != ImageFormat.UNKNOWN }
                if (ref != null) ops.add(ImageOp(ref, Box(0f, 0f, w, h))) else media(w, h, ops)
            }
            images.isNotEmpty() -> picture(n, images, w, h, g, paint, ctx, ops)
        }
        if (ops.isNotEmpty()) out.add(Group(ops, placement(n)))
    }

    private fun picture(n: XmlNode, images: List<XmlNode>, w: Float, h: Float, g: Map<String, String>, paint: OdfPaint, ctx: Ctx, ops: MutableList<Op>) {
        val node = images.firstOrNull { image(it["xlink:href"])?.let { r -> r.format != ImageFormat.UNKNOWN } == true } ?: images.first()
        val ref = image(node["xlink:href"]) ?: node.child("office:binary-data")?.text?.let { Base64.decode(it) }?.let { ImageRef(it) }
        if (paint.hasShadow) paint.shadow(ShapeOutline(listOf(ShapePath(PathData.rect(0f, 0f, w, h), FillMode.Norm, false)), 0f, 0f, w, h), ops, solid = true)
        if (paint.hasFill) paint.fill(PathData.rect(0f, 0f, w, h), Box(0f, 0f, w, h), FillMode.Norm, ops)
        if (ref == null || ref.format == ImageFormat.UNKNOWN) {
            incomplete = true
        } else {
            val mode = g["draw:color-mode"]
            val lum = (OdfUnits.percent(g["draw:luminance"]) ?: 0f)
            val con = (OdfUnits.percent(g["draw:contrast"]) ?: 0f)
            val (bright, contrast) = when (mode) {
                "watermark" -> 0.5f to -0.7f
                "mono" -> lum to 0.9f
                else -> lum to con
            }
            val alpha = (OdfUnits.percent(g["draw:image-opacity"]) ?: (1f - (OdfUnits.percent(g["draw:transparency"]) ?: 0f))).coerceIn(0f, 1f)
            val crop = clip(g, ref)
            val mirror = g["style:mirror"].orEmpty()
            val flipH = mirror.contains("horizontal")
            val flipV = mirror.contains("vertical")
            val img = ImageOp(ref, Box(0f, 0f, w, h), crop, alpha, grayscale = mode == "greyscale" || mode == "mono", brightness = bright, contrast = contrast)
            ops.add(if (flipH || flipV) Group(listOf(img), Affine(a = if (flipH) -1f else 1f, d = if (flipV) -1f else 1f, e = if (flipH) w else 0f, f = if (flipV) h else 0f)) else img)
        }
        val s = paint.stroke
        if (s != null) ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), null, s))
        val paras = texter(ctx).paragraphs(node, textBase(n, ctx, backOf(g, ctx)))
        if (paras.isNotEmpty()) textOps(paras, Box(0f, 0f, w, h), g, wrap = true, PosAlign.Center, 0f, ops)
    }

    /** Önizleme resmi olmayan ses ya da video: açık gri kutuda nota işareti. */
    private fun media(w: Float, h: Float, ops: MutableList<Op>) {
        ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), SolidFill(Argb.rgb(245, 245, 245)), Stroke(0.75f, Argb.rgb(170, 170, 170))))
        val face = com.eayd.arkive.doc.font.FontBook.current.resolve("Liberation Sans", false, false)
        val size = min(w, h) * 0.5f
        val s = "\u266A"
        val tw = face.measure(s) * size
        ops.add(TextOp((w - tw) / 2, h / 2 + (face.ascent - face.descent) * size / 2, s, face, size, Argb.rgb(100, 100, 100), tw))
    }

    private fun clip(g: Map<String, String>, ref: ImageRef): Box? = OdfUnits.crop(g["fo:clip"], ref)

    /**
     * Metin alanı: iç boşluklar, dikey hiza, sarmasız metinde yatay hiza, sığdırma küçültmesi ve metin döndürmesi
     * (90/270 dikey yazı).
     */
    private fun textOps(paras: List<Paragraph>, area: Box, g: Map<String, String>, wrap: Boolean, defaultV: PosAlign, rotate: Float, out: MutableList<Op>) {
        if (paras.all { it.inlines.isEmpty() && it.label == null }) return
        val pl = OdfUnits.length(g["fo:padding-left"] ?: g["fo:padding"]) ?: 7.09f
        val pr = OdfUnits.length(g["fo:padding-right"] ?: g["fo:padding"]) ?: 7.09f
        val pt = OdfUnits.length(g["fo:padding-top"] ?: g["fo:padding"]) ?: 3.54f
        val pb = OdfUnits.length(g["fo:padding-bottom"] ?: g["fo:padding"]) ?: 3.54f
        val vAlign = when (g["draw:textarea-vertical-align"]) {
            "middle" -> PosAlign.Center
            "bottom" -> PosAlign.Bottom
            "top" -> PosAlign.Top
            else -> defaultV
        }
        val wm = (g["loext:writing-mode"] ?: g["style:writing-mode"]).orEmpty()
        val vertical = wm.startsWith("tb") || wm == "bt-lr"
        val rotation = when {
            wm == "bt-lr" -> 270
            vertical -> 90
            ((rotate % 360f + 360f) % 360f).let { abs(it - 90f) < 1f } -> 270
            ((rotate % 360f + 360f) % 360f).let { abs(it - 270f) < 1f } -> 90
            else -> 0
        }
        var w = max(1f, area.width - pl - pr)
        val h = max(1f, area.height - pt - pb)
        val boxW = if (rotation != 0) h else w
        val boxH = if (rotation != 0) w else h
        val shrink = g["style:shrink-to-fit"] == "true" || g["draw:fit-to-size"] == "shrink-to-fit" || g["draw:fit-to-size"] == "all"
        var trimmed = paras
        if (shrink) while (trimmed.size > 1 && trimmed.last().inlines.isEmpty()) trimmed = trimmed.dropLast(1)
        var ps = spaced(if (trailingLines) paras else trimmed)
        if (shrink) {
            val fit = spaced(trimmed)
            if (BlockLayout.layout(fit, boxW).height > boxH) {
                var lo = 0.2f
                var hi = 1f
                repeat(8) {
                    val mid = (lo + hi) / 2
                    if (BlockLayout.layout(OdfDrawText.scaled(fit, mid), boxW).height <= boxH) lo = mid else hi = mid
                }
                ps = OdfDrawText.scaled(ps, lo)
            }
        }
        var dx = 0f
        val hAlign = g["draw:textarea-horizontal-align"]
        if (rotation == 0 && (!wrap || hAlign == "center" || hAlign == "left" || hAlign == "right")) {
            val natural = ps.maxOf { ParagraphMeasure.width(it) + it.style.indentLeft + max(0f, it.style.firstLine) + it.style.indentRight } + 1f
            if (!wrap || natural < w) {
                dx = when (hAlign) {
                    "center" -> (w - natural) / 2
                    "right" -> w - natural
                    "left" -> 0f
                    else -> {
                        val a = ps.firstOrNull { it.inlines.isNotEmpty() }?.style?.align
                        if (natural > w) when (a) { Align.Center -> (w - natural) / 2; Align.Right -> w - natural; else -> 0f } else 0f
                    }
                }
                if (natural > w || hAlign == "center" || hAlign == "right" || hAlign == "left") w = natural
            }
        }
        val frame = TextFrame(ps, 0f, 0f, 0f, 0f, vAlign, rotation = rotation)
        val ops = frame.render(w, h)
        out.add(Group(ops, Affine.translate(area.left + pl + dx, area.top + pt)))
    }

    /**
     * Sunu tablosu: sütun genişlikleri, satır yükseklikleri, birleşik hücreler, hücre stilleri ve tablo şablonu
     * (başlık/son satır, ilk/son sütun, şeritler).
     */
    private fun table(t: XmlNode, frame: XmlNode, w: Float, h: Float, ctx: Ctx, out: MutableList<Op>) {
        val cols = ArrayList<Float>()
        val colDefaults = ArrayList<String?>()
        fun columns(n: XmlNode) {
            for (k in n.kids) when (k.name) {
                "table:table-column" -> {
                    val repeat = (k["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, 256)
                    val cw = OdfUnits.length(st.props("table-column", k["table:style-name"], "table-column-properties", ctx.inStyles)["style:column-width"]) ?: -1f
                    repeat(repeat) { cols.add(cw); colDefaults.add(k["table:default-cell-style-name"]) }
                }
                "table:table-columns", "table:table-header-columns" -> columns(k)
            }
        }
        columns(t)
        val rowsXml = ArrayList<XmlNode>()
        fun rows(n: XmlNode) {
            for (k in n.kids) when (k.name) {
                "table:table-row" -> {
                    val repeat = (k["table:number-rows-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, 256)
                    repeat(repeat) { rowsXml.add(k) }
                }
                "table:table-header-rows", "table:table-rows", "table:table-row-group" -> rows(k)
            }
        }
        rows(t)
        if (rowsXml.isEmpty()) return
        val nCols = max(cols.size, rowsXml.maxOf { r -> r.kids.filter { it.name == "table:table-cell" || it.name == "table:covered-table-cell" }.sumOf { (it["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceAtMost(256) } })
        while (cols.size < nCols) cols.add(-1f)
        val known = cols.filter { it > 0f }.sum()
        val unknown = cols.count { it <= 0f }
        for (i in cols.indices) if (cols[i] <= 0f) cols[i] = if (unknown > 0) max(1f, (w - known) / unknown) else w / nCols
        val template = t["table:template-name"]?.let { name ->
            listOfNotNull(stylesRoot?.child("office:styles"), content.child("office:automatic-styles")).flatMap { it.children("table:table-template") }
                .firstOrNull { it["table:name"] == name || it["text:style-name"] == name }
        }
        fun use(flag: String) = t["table:use-$flag-styles"] == "true"
        val nRows = rowsXml.size
        val rowSpanLeft = IntArray(nCols)
        val spanOf = IntArray(nCols) { 1 }
        val texter = texter(ctx)
        val outRows = ArrayList<Row>()
        val fills = ArrayList<Pair<IntArray, Map<String, String>>>()
        for ((r, row) in rowsXml.withIndex()) {
            val rp = st.props("table-row", row["table:style-name"], "table-row-properties", ctx.inStyles)
            val cells = ArrayList<Cell>()
            var col = 0
            var skip = 0
            for (c in row.kids) {
                if (c.name != "table:table-cell" && c.name != "table:covered-table-cell") continue
                val repeat = (c["table:number-columns-repeated"]?.toIntOrNull() ?: 1).coerceIn(1, 256)
                repeat(repeat) {
                    if (c.name == "table:covered-table-cell" && skip > 0) { skip--; return@repeat }
                    if (col >= nCols) return@repeat
                    if (c.name == "table:covered-table-cell") {
                        if (rowSpanLeft[col] > 0) {
                            val vs = spanOf[col].coerceIn(1, nCols - col)
                            for (k in col until col + vs) rowSpanLeft[k] = max(0, rowSpanLeft[k] - 1)
                            cells.add(Cell(emptyList(), vs, VMerge.Continue))
                            col += vs
                            skip = vs - 1
                        } else {
                            cells.add(Cell(emptyList()))
                            col++
                        }
                        return@repeat
                    }
                    val span = (c["table:number-columns-spanned"]?.toIntOrNull() ?: 1).coerceIn(1, nCols - col)
                    val rowSpan = (c["table:number-rows-spanned"]?.toIntOrNull() ?: 1).coerceAtLeast(1)
                    val tpl = template?.let { templateStyle(it, r, col, nRows, nCols, ::use) }
                    val own = c["table:style-name"] ?: row["table:default-cell-style-name"] ?: colDefaults.getOrNull(col)
                    val gp = HashMap<String, String>()
                    val pp = HashMap<String, String>()
                    val cp = HashMap<String, String>()
                    for (name in listOfNotNull(tpl, own)) {
                        gp.putAll(st.props("table-cell", name, "graphic-properties", ctx.inStyles))
                        pp.putAll(st.props("table-cell", name, "paragraph-properties", ctx.inStyles))
                        cp.putAll(st.props("table-cell", name, "table-cell-properties", ctx.inStyles))
                    }
                    val fillKind = gp["draw:fill"] ?: if (gp["draw:fill-color"] != null) "solid" else null
                    val fillProps = if (fillKind != null && fillKind != "none") gp + ("draw:fill" to fillKind) else null
                    val solid = when {
                        fillProps != null && fillKind == "solid" -> OdfUnits.color(gp["draw:fill-color"])
                        fillKind == null -> OdfUnits.color(cp["fo:background-color"])
                        else -> null
                    }
                    if (fillProps != null) fills.add(intArrayOf(r, col, span, rowSpan) to fillProps)
                    else if (solid != null) fills.add(intArrayOf(r, col, span, rowSpan) to mapOf("draw:fill" to "solid", "draw:fill-color" to (cp["fo:background-color"] ?: "#ffffff")))
                    val back = solid ?: ctx.background
                    val base = TextBase("table-cell", own ?: tpl, null, null, back, defaultSize = 18f)
                    val blocks: List<Block> = spaced(texter.paragraphs(c, base))
                    fun b(side: String): BorderLine? {
                        val v = cp["fo:border-$side"] ?: cp["fo:border"] ?: pp["fo:border-$side"] ?: pp["fo:border"]
                        return OdfUnits.border(v)
                    }
                    fun pad(side: String, def: Float) = OdfUnits.length(gp["fo:padding-$side"] ?: gp["fo:padding"] ?: cp["fo:padding-$side"] ?: cp["fo:padding"]) ?: def
                    val va = when (gp["draw:textarea-vertical-align"] ?: cp["style:vertical-align"]) { "middle" -> PosAlign.Center; "bottom" -> PosAlign.Bottom; else -> PosAlign.Top }
                    cells.add(
                        Cell(
                            blocks, span, if (rowSpan > 1) VMerge.Restart else VMerge.None, null,
                            CellBorders(b("top"), b("left"), b("bottom"), b("right")),
                            pad("left", 7.09f), pad("top", 3.54f), pad("right", 7.09f), pad("bottom", 3.54f), va,
                        ),
                    )
                    if (rowSpan > 1) {
                        for (k in col until min(nCols, col + span)) rowSpanLeft[k] = rowSpan - 1
                        spanOf[col] = span
                    }
                    col += span
                    skip = span - 1
                }
            }
            val minH = OdfUnits.length(rp["style:min-row-height"])
            val exactH = OdfUnits.length(rp["style:row-height"])
            outRows.add(Row(cells, minH ?: exactH ?: 0f, if (minH != null || exactH != null) HeightRule.AtLeast else HeightRule.Auto))
        }
        val tbl = Table(outRows, cols.toFloatArray(), Align.Left, 0f)
        val layout = TableLayout(tbl, w)
        val rowY = FloatArray(layout.rowHeights.size + 1)
        for (i in layout.rowHeights.indices) rowY[i + 1] = rowY[i] + layout.rowHeights[i]
        for ((pos, props) in fills) {
            val (r, c, span, rs) = pos.toList()
            val x0 = layout.offset + layout.columnX.getOrElse(c) { 0f }
            val x1 = layout.offset + layout.columnX.getOrElse(min(c + span, layout.columnX.size - 1)) { w }
            val y0 = rowY.getOrElse(r) { 0f }
            val y1 = rowY.getOrElse(min(r + rs, rowY.size - 1)) { h }
            val box = Box(x0, y0, x1, y1)
            OdfPaint(st, props, ::image, shapeDefaults = false).fill(PathData.rect(box), box, FillMode.Norm, out)
        }
        out.addAll(TextFrame(listOf(tbl), 0f, 0f, 0f, 0f).render(w, h))
    }

    /** Hücrenin şablondaki stili: köşeler, ilk/son satır ve sütun, şeritler, gövde. */
    private fun templateStyle(tpl: XmlNode, r: Int, c: Int, nRows: Int, nCols: Int, use: (String) -> Boolean): String? {
        fun s(name: String) = tpl.child("table:$name")?.get("table:style-name")
        if (use("first-row") && r == 0) s("first-row")?.let { return it }
        if (use("last-row") && r == nRows - 1) s("last-row")?.let { return it }
        if (use("first-column") && c == 0) s("first-column")?.let { return it }
        if (use("last-column") && c == nCols - 1) s("last-column")?.let { return it }
        val bodyRow = r - if (use("first-row")) 1 else 0
        if (use("banding-rows") && bodyRow % 2 == 0) s("odd-rows")?.let { return it }
        val bodyCol = c - if (use("first-column")) 1 else 0
        if (use("banding-columns") && bodyCol % 2 == 0) s("odd-columns")?.let { return it }
        return s("body")
    }
}
