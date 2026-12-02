package com.eayd.arkive.doc.pptx

import com.eayd.arkive.doc.drawingml.DrawingStyle
import com.eayd.arkive.doc.drawingml.FillSpec
import com.eayd.arkive.doc.drawingml.GraphicResolver
import com.eayd.arkive.doc.drawingml.ShapeHost
import com.eayd.arkive.doc.drawingml.ShapeTree
import com.eayd.arkive.doc.drawingml.TextContext
import com.eayd.arkive.doc.drawingml.TextLevels
import com.eayd.arkive.doc.drawingml.kid
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import com.eayd.arkive.i18n.Txt

/** Slaytlara bölünmüş belge: her slayt bir sayfa. */
class SlideDeck(val pages: List<Page>, val format: String, val incomplete: Boolean = false)

/**
 * PowerPoint sunusu (.pptx, .pptm, .ppsx, .potx): slayt, düzen ve ana slayt katmanları; yer tutucuların konum, biçim ve
 * metin stillerini mirası; arka planlar, renk eşlemeleri, temalar, tablolar, grafikler ve SmartArt.
 */
object PptxReader {

    fun read(pkg: OpcPackage, graphics: GraphicResolver = GraphicResolver.NONE): SlideDeck {
        val presPath = pkg.rootTarget("/officeDocument") ?: "ppt/presentation.xml"
        val pres = pkg.xml(presPath) ?: throw DocFormatException(Txt.docs.powerPointUnreadable)
        val size = pres.kid("sldSz")
        val width = (size?.get("cx")?.parseFloatOrNull() ?: 9_144_000f) / 12700f
        val height = (size?.get("cy")?.parseFloatOrNull() ?: 6_858_000f) / 12700f
        val first = pres["firstSlideNum"]?.toIntOrNull() ?: 1
        val defaultText = pres.kid("defaultTextStyle")
        val tableStyles = pkg.targetOfType(presPath, "/tableStyles")?.let { pkg.xml(it) }
        val deck = Deck(pkg, defaultText, tableStyles, graphics)
        val slides = pres.kid("sldIdLst")?.kids?.mapNotNull { pkg.target(presPath, it["r:id"]) }.orEmpty()
        val pages = ArrayList<Page>()
        for ((i, slidePath) in slides.withIndex()) {
            val page = try {
                deck.slide(slidePath, width, height, first + i)
            } catch (e: StackOverflowError) {
                null
            } catch (e: RuntimeException) {
                null
            }
            pages.add(page ?: Page(width, height, Group(emptyList())).also { deck.incomplete = true })
        }
        return SlideDeck(pages, "pptx", deck.incomplete || graphics.incomplete)
    }
}

/** Ana slayt: tema, renk eşlemesi, metin stilleri ve yer tutucuları. */
private class Master(val path: String, val root: XmlNode, val theme: Theme) {
    val tree: XmlNode? = root.kid("cSld")?.kid("spTree")
    val txStyles: XmlNode? = root.kid("txStyles")
    val placeholders: List<XmlNode> = placeholdersOf(tree)
}

/** Düzen: ana slaytı ve yer tutucuları. */
private class Layout(val path: String, val root: XmlNode, val master: Master, val theme: Theme) {
    val tree: XmlNode? = root.kid("cSld")?.kid("spTree")
    val placeholders: List<XmlNode> = placeholdersOf(tree)
}

private fun placeholdersOf(tree: XmlNode?): List<XmlNode> {
    tree ?: return emptyList()
    val out = ArrayList<XmlNode>()
    for (n in tree.kids) if (ph(n) != null) out.add(n)
    return out
}

/** Şeklin p:ph düğümü. */
private fun ph(n: XmlNode): XmlNode? = n.kids.firstOrNull { it.localName.startsWith("nv") }?.kid("nvPr")?.kid("ph")

private class Deck(val pkg: OpcPackage, val defaultText: XmlNode?, val tableStyles: XmlNode?, val graphics: GraphicResolver) {
    var incomplete = false
    private val masters = HashMap<String, Master>()
    private val layouts = HashMap<String, Layout>()

    private fun mapOf(node: XmlNode?): Map<String, String>? {
        node ?: return null
        if (node.attrs.isEmpty()) return null
        return node.attrs.mapKeys { it.key.substringAfter(':') }
    }

    fun master(path: String): Master = masters.getOrPut(path) {
        val root = pkg.xml(path) ?: throw DocFormatException(Txt.docs.powerPointUnreadable)
        val theme = Theme.parse(pkg.targetOfType(path, "/theme")?.let { pkg.xml(it) })
        val map = mapOf(root.kid("clrMap"))
        Master(path, root, if (map != null) theme.withMap(map) else theme)
    }

    fun layout(path: String): Layout = layouts.getOrPut(path) {
        val root = pkg.xml(path) ?: throw DocFormatException(Txt.docs.powerPointUnreadable)
        val master = master(pkg.targetOfType(path, "/slideMaster") ?: throw DocFormatException(Txt.docs.powerPointUnreadable))
        val over = mapOf(root.kid("clrMapOvr")?.kid("overrideClrMapping"))
        Layout(path, root, master, if (over != null) master.theme.withMap(over) else master.theme)
    }

    fun slide(path: String, width: Float, height: Float, number: Int): Page {
        val root = pkg.xml(path) ?: throw DocFormatException(Txt.docs.powerPointUnreadable)
        val layout = pkg.targetOfType(path, "/slideLayout")?.let { layout(it) }
        val master = layout?.master
        val baseTheme = layout?.theme ?: Theme.OFFICE
        val over = mapOf(root.kid("clrMapOvr")?.kid("overrideClrMapping"))
        val theme = if (over != null) baseTheme.withMap(over) else baseTheme
        val ops = ArrayList<Op>()
        background(root, path, layout, theme, width, height)?.let { ops.add(it) }
        val showMaster = root["showMasterSp"] != "0"
        if (master != null && showMaster && layout.root["showMasterSp"] != "0") {
            master.tree?.let { ops.addAll(ShapeTree.render(it, Host(this, master.path, theme, master, null, number, layerFilter = true))) }
        }
        if (layout != null && showMaster) {
            layout.tree?.let { ops.addAll(ShapeTree.render(it, Host(this, layout.path, theme, layout.master, null, number, layerFilter = true, layoutForInherit = null, ownLayout = layout))) }
        }
        val host = Host(this, path, theme, master, layout, number)
        root.kid("cSld")?.kid("spTree")?.let { ops.addAll(ShapeTree.render(it, host)) }
        root.kid("cSld")?.kid("controls")?.let { ops.addAll(ShapeTree.render(it, host)) }
        val clip = PathData.rect(0f, 0f, width, height)
        return Page(width, height, Group(ops, clip = clip))
    }

    /** Arka plan: slayt, düzen, ana slayt sırasıyla ilk tanımlanan. */
    private fun background(slide: XmlNode, slidePath: String, layout: Layout?, theme: Theme, w: Float, h: Float): Op? {
        val candidates = listOfNotNull(
            slide.kid("cSld")?.kid("bg")?.let { it to slidePath },
            layout?.root?.kid("cSld")?.kid("bg")?.let { it to layout.path },
            layout?.master?.root?.kid("cSld")?.kid("bg")?.let { it to layout.master.path },
        )
        val (bg, part) = candidates.firstOrNull() ?: return null
        val fill = backgroundFill(bg, part, theme) ?: return null
        val f = fill.toFill(Box(0f, 0f, w, h)) ?: return null
        return ShapeOp(PathData.rect(0f, 0f, w, h), f)
    }

    fun backgroundFill(bg: XmlNode, part: String, theme: Theme): FillSpec? {
        bg.kid("bgPr")?.let { pr ->
            val f = pr.kids.firstOrNull { it.localName.endsWith("Fill") } ?: return null
            return DrawingStyle.fillOf(f, theme, null, { pkg.image(part, it) }, null)
        }
        bg.kid("bgRef")?.let { return DrawingStyle.fill(null, theme, it, { id -> pkg.image(part, id) }) }
        return null
    }

    fun slideBackground(slidePath: String, layout: Layout?, theme: Theme): FillSpec? {
        val slide = pkg.xml(slidePath)
        val candidates = listOfNotNull(
            slide?.kid("cSld")?.kid("bg")?.let { it to slidePath },
            layout?.root?.kid("cSld")?.kid("bg")?.let { it to layout.path },
            layout?.master?.root?.kid("cSld")?.kid("bg")?.let { it to layout.master.path },
        )
        val (bg, part) = candidates.firstOrNull() ?: return FillSpec.Solid(theme.color("bg1") ?: Argb.WHITE)
        return backgroundFill(bg, part, theme)
    }
}

/**
 * Bir katmanın (slayt, düzen ya da ana slayt) şekil ağacı için bağlam. [layerFilter] true ise yer tutucular çizilmez
 * (düzen ve ana slaytın yer tutucuları slaytta görünmez).
 */
private class Host(
    val deck: Deck,
    val part: String,
    override val theme: Theme,
    val master: Master?,
    val layout: Layout?,
    val number: Int,
    val layerFilter: Boolean = false,
    val layoutForInherit: Layout? = layout,
    val ownLayout: Layout? = null,
) : ShapeHost {

    private val pkg get() = deck.pkg

    override fun image(id: String?): ImageRef? = pkg.image(part, id)

    override fun inherited(sp: XmlNode): List<XmlNode> {
        val p = ph(sp) ?: return emptyList()
        if (layerFilter) return emptyList()
        val out = ArrayList<XmlNode>(2)
        val type = p["type"]
        val idx = p["idx"]
        val lay = layoutForInherit
        val layoutMatch = lay?.let { match(it.placeholders, type, idx) }
        layoutMatch?.let { out.add(it) }
        val masterType = layoutMatch?.let { ph(it)?.get("type") } ?: type
        master?.let { m -> match(m.placeholders, masterType, null, masterOnly = true)?.let { out.add(it) } }
        return out
    }

    /** Yer tutucu eşleştirme: önce idx, sonra tür (ana slaytta tür eşlemesiyle). */
    private fun match(list: List<XmlNode>, type: String?, idx: String?, masterOnly: Boolean = false): XmlNode? {
        if (!masterOnly && idx != null) list.firstOrNull { ph(it)?.get("idx") == idx }?.let { return it }
        val t = normalize(type, masterOnly)
        return list.firstOrNull { normalize(ph(it)?.get("type"), masterOnly) == t }
    }

    private fun normalize(type: String?, master: Boolean): String {
        val t = type ?: "body"
        if (!master) return if (t == "obj") "body" else t
        return when (t) {
            "ctrTitle", "title" -> "title"
            "subTitle", "body", "obj", "chart", "tbl", "clipArt", "dgm", "media", "pic" -> "body"
            else -> t
        }
    }

    override fun textLevels(sp: XmlNode, inherited: List<XmlNode>): TextLevels {
        var levels = TextLevels.EMPTY.plus(deck.defaultText)
        val p = ph(sp)
        val styles = master?.txStyles
        if (p == null || layerFilter) {
            levels = levels.plus(styles?.kid("otherStyle"))
        } else {
            val type = p["type"] ?: inherited.firstNotNullOfOrNull { ph(it)?.get("type") }
            levels = levels.plus(
                when (type) {
                    "title", "ctrTitle" -> styles?.kid("titleStyle")
                    null, "body", "subTitle", "obj" -> styles?.kid("bodyStyle")
                    else -> styles?.kid("otherStyle")
                },
            )
        }
        for (n in inherited.asReversed()) levels = levels.plus(n.kid("txBody")?.kid("lstStyle"))
        return levels.plusOwn(sp.kid("txBody")?.kid("lstStyle"))
    }

    override fun textContext(fontRef: XmlNode?): TextContext = TextContext(theme, fontRef, ::image, number)

    override fun skip(n: XmlNode): Boolean = layerFilter && ph(n) != null

    override fun graphic(uri: String, data: XmlNode, w: Float, h: Float): List<Op>? =
        deck.graphics.render(pkg, part, uri, data, w, h, theme)

    override val background: FillSpec?
        get() = deck.slideBackground(part, layoutForInherit ?: ownLayout, theme)

    override fun tableStyle(id: String?): XmlNode? {
        id ?: return null
        return deck.tableStyles?.kids?.firstOrNull { it.localName == "tblStyle" && it["styleId"].equals(id, ignoreCase = true) }
    }

    override fun tableTextLevels(): TextLevels = TextLevels.EMPTY.plus(deck.defaultText).plus(master?.txStyles?.kid("otherStyle"))
}
