package com.eayd.arkive.doc.wordml

import com.eayd.arkive.doc.drawingml.OfficeGraphics
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.AnchorInline
import com.eayd.arkive.doc.flow.Block
import com.eayd.arkive.doc.flow.BorderLine
import com.eayd.arkive.doc.flow.Borders
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.BreakKind
import com.eayd.arkive.doc.flow.Cell
import com.eayd.arkive.doc.flow.CellBorders
import com.eayd.arkive.doc.flow.Columns
import com.eayd.arkive.doc.flow.FieldInline
import com.eayd.arkive.doc.flow.FieldKind
import com.eayd.arkive.doc.flow.FlowDoc
import com.eayd.arkive.doc.flow.FrameSpec
import com.eayd.arkive.doc.flow.Frames
import com.eayd.arkive.doc.flow.HRel
import com.eayd.arkive.doc.flow.HeaderSet
import com.eayd.arkive.doc.flow.HeightRule
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.LineRule
import com.eayd.arkive.doc.flow.LineSpacing
import com.eayd.arkive.doc.flow.ListLabel
import com.eayd.arkive.doc.flow.NoteRefInline
import com.eayd.arkive.doc.flow.NumberFormat
import com.eayd.arkive.doc.flow.PageSetup
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.flow.Row
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.Section
import com.eayd.arkive.doc.flow.SectionStart
import com.eayd.arkive.doc.flow.TabAlign
import com.eayd.arkive.doc.flow.TabInline
import com.eayd.arkive.doc.flow.TabStop
import com.eayd.arkive.doc.flow.Table
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VMerge
import com.eayd.arkive.doc.flow.VRel
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.flow.Wrap
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.FontGeneric
import com.eayd.arkive.doc.font.SymbolFonts
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.doc.xml.parseFloatOrNull
import com.eayd.arkive.i18n.Txt

/** .docx (WordprocessingML) okuyucusu. */
object DocxReader {
    fun read(pkg: OpcPackage): FlowDoc = DocxConverter(pkg).convert()
}

/** Tablo içindeki paragraflara tablo stilinden gelen katmanlar ve hücre zemini. */
internal class TableCtx(val pLayers: List<XmlNode>, val rLayers: List<XmlNode>, val background: Int?)

internal class DocxConverter(val pkg: OpcPackage) {
    val mainPath: String = pkg.rootTarget("/officeDocument") ?: "word/document.xml"
    val theme: Theme = Theme.parse(pkg.targetOfType(mainPath, "/theme")?.let { pkg.xml(it) })
    val styles: StyleSheet = StyleSheet.parse(pkg.targetOfType(mainPath, "/styles")?.let { pkg.xml(it) })
    private val numbering: Numbering = Numbering.parse(pkg.targetOfType(mainPath, "/numbering")?.let { pkg.xml(it) })
    private val settings: XmlNode? = pkg.targetOfType(mainPath, "/settings")?.let { pkg.xml(it) }
    private val fontHints: Map<String, FontGeneric> = fontTable(pkg.targetOfType(mainPath, "/fontTable")?.let { pkg.xml(it) })
    val defaultTab: Float = twips(settings?.child("w:defaultTabStop")?.get("val")) ?: 36f
    private val compatMode: Int = settings?.child("w:compat")?.children("w:compatSetting")
        ?.firstOrNull { it["name"] == "compatibilityMode" }?.get("val")?.toIntOrNull() ?: 12

    /** İlişkilerin çözüldüğü parça (gövde, üst bilgi, dipnotlar). */
    var part: String = mainPath

    /** Grafik ve SmartArt çizicisi. */
    val graphics = OfficeGraphics()
    var incomplete = false
    var images = 0
    var contentWidth = 451f
    var pageSetup = PageSetup()

    private val footnoteNodes: Map<String, XmlNode> = notes(pkg.targetOfType(mainPath, "/footnotes"), "w:footnote")
    private val endnoteNodes: Map<String, XmlNode> = notes(pkg.targetOfType(mainPath, "/endnotes"), "w:endnote")
    private val footnotesPath = pkg.targetOfType(mainPath, "/footnotes")
    private val endnotesPath = pkg.targetOfType(mainPath, "/endnotes")
    private val footnotes = LinkedHashMap<String, List<Block>>()
    private val endnotes = LinkedHashMap<String, List<Block>>()
    private var footNo = 0
    private var endNo = 0
    private var currentNoteLabel: String? = null
    private var footFormat = "decimal"
    private var endFormat = "lowerRoman"

    private class Field(val instr: StringBuilder = StringBuilder(), var result: Boolean = false, var kind: FieldKind? = null, var format: NumberFormat? = null, val fallback: StringBuilder = StringBuilder(), var style: RunStyle? = null)

    private val fields = ArrayList<Field>()

    /** Önceki paragrafın "otomatik sonra" boşluğu: HTML gibi iki otomatik boşluk toplanmaz, büyüğü alınır. */
    private var previousAfterAuto = false

    private fun notes(path: String?, name: String): Map<String, XmlNode> {
        val root = path?.let { pkg.xml(it) } ?: return emptyMap()
        val out = HashMap<String, XmlNode>()
        for (n in root.children(name)) {
            val t = n["type"]
            if (t == "separator" || t == "continuationSeparator" || t == "continuationNotice") continue
            n["id"]?.let { out[it] = n }
        }
        return out
    }

    private fun fontTable(root: XmlNode?): Map<String, FontGeneric> {
        root ?: return emptyMap()
        val out = HashMap<String, FontGeneric>()
        for (f in root.children("w:font")) {
            val name = f["name"] ?: continue
            val fixed = f.child("w:pitch")?.get("val") == "fixed"
            out[name] = when {
                fixed || f.child("w:family")?.get("val") == "modern" -> FontGeneric.Mono
                f.child("w:family")?.get("val") == "roman" -> FontGeneric.Serif
                else -> FontGeneric.Sans
            }
        }
        return out
    }

    fun convert(): FlowDoc {
        val root = pkg.xml(mainPath) ?: throw DocFormatException(Txt.docs.wordNotDocxOrCorrupt)
        val body = root.child("w:body") ?: throw DocFormatException(Txt.docs.wordNotDocxOrCorrupt)
        settings?.child("w:footnotePr")?.child("w:numFmt")?.get("val")?.let { footFormat = it }
        settings?.child("w:endnotePr")?.child("w:numFmt")?.get("val")?.let { endFormat = it }
        val sectPrs = ArrayList<XmlNode>()
        collectSectPrs(body, sectPrs)
        val sections = ArrayList<Section>()
        var blocks = ArrayList<Block>()
        var index = 0
        pageSetup = setupOf(sectPrs.getOrNull(0))
        contentWidth = pageSetup.contentWidth
        fun finish(sectPr: XmlNode?) {
            sections.add(section(sectPr, blocks))
            blocks = ArrayList()
            index++
            pageSetup = setupOf(sectPrs.getOrNull(index))
            contentWidth = pageSetup.contentWidth
        }
        fun walk(nodes: List<XmlNode>) {
            for (n in nodes) when (n.name) {
                "w:p" -> {
                    val para = paragraph(n, null)
                    if (!vanished(para)) blocks.add(para)
                    n.child("w:pPr")?.child("w:sectPr")?.let { finish(it) }
                }
                "w:tbl" -> blocks.add(table(n, null))
                "w:sdt" -> n.child("w:sdtContent")?.let { walk(it.kids) }
                "w:customXml", "w:ins", "w:moveTo" -> walk(n.kids)
                "w:altChunk" -> incomplete = true
                "mc:AlternateContent" -> chooseAlternate(n)?.let { walk(it.kids) }
            }
        }
        walk(body.kids)
        finish(body.child("w:sectPr"))
        val bg = root.child("w:background")?.let { wordColor(it, theme, "color") }
        return FlowDoc(
            sections = sections,
            footnotes = footnotes,
            endnotes = endnotes,
            evenAndOddHeaders = settings?.child("w:evenAndOddHeaders")?.on() == true,
            background = bg,
            format = "docx",
            incomplete = incomplete,
            imageCount = images,
        )
    }

    private fun collectSectPrs(node: XmlNode, out: MutableList<XmlNode>) {
        for (n in node.kids) when (n.name) {
            "w:p" -> n.child("w:pPr")?.child("w:sectPr")?.let { out.add(it) }
            "w:sdt" -> n.child("w:sdtContent")?.let { collectSectPrs(it, out) }
            "w:customXml" -> collectSectPrs(n, out)
            "w:sectPr" -> out.add(n)
        }
    }

    /** mc:AlternateContent: desteklenen ad alanlarını isteyen mc:Choice, yoksa mc:Fallback. */
    fun chooseAlternate(n: XmlNode): XmlNode? {
        for (c in n.children("mc:Choice")) {
            val req = c["Requires"].orEmpty().split(' ').filter { it.isNotEmpty() }
            if (req.all { it in SUPPORTED }) return c
        }
        return n.child("mc:Fallback")
    }

    fun setupOf(s: XmlNode?): PageSetup {
        s ?: return PageSetup()
        val sz = s.child("w:pgSz")
        val mar = s.child("w:pgMar")
        var w = twips(sz?.get("w")) ?: 595.3f
        var h = twips(sz?.get("h")) ?: 841.9f
        if (sz?.get("orient") == "landscape" && w < h) { val t = w; w = h; h = t }
        val cols = s.child("w:cols")
        val n = cols?.get("num")?.toIntOrNull() ?: 1
        val colWidths = cols?.children("w:col")?.mapNotNull { twips(it["w"]) }?.takeIf { it.size == n && cols["equalWidth"] == "0" }
        val pb = s.child("w:pgBorders")
        val borders = pb?.let {
            Borders(border(it.child("w:top"), theme), border(it.child("w:bottom"), theme), border(it.child("w:left"), theme), border(it.child("w:right"), theme))
        }
        return PageSetup(
            width = w, height = h,
            marginTop = kotlin.math.abs(twips(mar?.get("top")) ?: 72f),
            marginBottom = kotlin.math.abs(twips(mar?.get("bottom")) ?: 72f),
            marginLeft = twips(mar?.get("left")) ?: 72f,
            marginRight = twips(mar?.get("right")) ?: 72f,
            header = twips(mar?.get("header")) ?: 36f,
            footer = twips(mar?.get("footer")) ?: 36f,
            gutter = twips(mar?.get("gutter")) ?: 0f,
            columns = Columns(n.coerceIn(1, 12), twips(cols?.get("space")) ?: 36f, cols?.get("sep").let { it == "1" || it == "true" }, colWidths?.toFloatArray()),
            borders = borders?.takeIf { !it.isEmpty },
            bordersFromText = pb?.get("offsetFrom") == "text",
        )
    }

    private fun section(s: XmlNode?, raw: List<Block>): Section {
        val setup = setupOf(s)
        val blocks = Frames.apply(raw, setup.contentWidth)
        val saved = contentWidth
        val savedSetup = pageSetup
        contentWidth = setup.contentWidth
        pageSetup = setup
        fun refs(name: String): HeaderSet {
            var d: List<Block>? = null
            var f: List<Block>? = null
            var e: List<Block>? = null
            for (r in s?.children(name).orEmpty()) {
                val path = pkg.target(mainPath, r["r:id"]) ?: continue
                val blocksOf = partBlocks(path)
                when (r["type"]) {
                    "first" -> f = blocksOf
                    "even" -> e = blocksOf
                    else -> d = blocksOf
                }
            }
            return HeaderSet(d, f, e)
        }
        val start = when (s?.child("w:type")?.get("val")) {
            "continuous" -> SectionStart.Continuous
            "evenPage" -> SectionStart.EvenPage
            "oddPage" -> SectionStart.OddPage
            "nextColumn" -> SectionStart.NextColumn
            else -> SectionStart.NextPage
        }
        val pg = s?.child("w:pgNumType")
        val fmt = when (pg?.get("fmt")) {
            "upperRoman" -> NumberFormat.UpperRoman
            "lowerRoman" -> NumberFormat.LowerRoman
            "upperLetter" -> NumberFormat.UpperLetter
            "lowerLetter" -> NumberFormat.LowerLetter
            "numberInDash" -> NumberFormat.NumberInDash
            else -> NumberFormat.Decimal
        }
        val result = Section(
            setup, blocks, refs("w:headerReference"), refs("w:footerReference"),
            s?.child("w:titlePg")?.on() == true, start, pg?.get("start")?.toIntOrNull(), fmt,
        )
        contentWidth = saved
        pageSetup = savedSetup
        return result
    }

    /** Üst/alt bilgi parçasının blokları. */
    private fun partBlocks(path: String): List<Block> {
        val root = pkg.xml(path) ?: return emptyList()
        val saved = part
        part = path
        try {
            return blocksOf(root.kids, null)
        } finally {
            part = saved
        }
    }

    /** Gövde benzeri içerik (hücre, metin kutusu, dipnot): paragraflar ve tablolar. */
    fun blocksOf(nodes: List<XmlNode>, ctx: TableCtx?): List<Block> {
        val out = ArrayList<Block>()
        fun walk(list: List<XmlNode>) {
            for (n in list) when (n.name) {
                "w:p" -> out.add(paragraph(n, ctx))
                "w:tbl" -> out.add(table(n, ctx))
                "w:sdt" -> n.child("w:sdtContent")?.let { walk(it.kids) }
                "w:customXml", "w:ins", "w:moveTo" -> walk(n.kids)
                "mc:AlternateContent" -> chooseAlternate(n)?.let { walk(it.kids) }
            }
        }
        walk(nodes)
        val visible = out.filter { it !is Paragraph || !vanished(it) }
        return Frames.apply(if (visible.isEmpty() && out.isNotEmpty()) out.subList(0, 1) else visible, contentWidth)
    }

    /** Paragraf işareti gizli ve görünür içeriği yok: Word bu paragrafı hiç göstermez. */
    private fun vanished(p: Paragraph): Boolean =
        p.mark.hidden && p.label == null && p.inlines.all { it is TextInline && it.style.hidden }

    fun font(r: RProps): String {
        r.asciiTheme?.let { t -> theme.font(t)?.let { return it } }
        return r.ascii ?: theme.minorFont ?: "Calibri"
    }

    /** Yazı katmanından biçim. [background] otomatik rengin siyah mı beyaz mı olacağına karar verir. */
    fun runStyle(r: RProps, background: Int?): RunStyle {
        val name = font(r)
        val bold = r.bold == true
        val italic = r.italic == true
        val face = FontBook.current.resolve(name, bold, italic, fontHints[name])
        val bg = r.highlight ?: r.shading ?: background
        val color = r.color ?: if (bg != null && isDark(bg)) Argb.WHITE else Argb.BLACK
        return RunStyle(
            font = face,
            size = r.size ?: 10f,
            color = color,
            underline = r.underline ?: Underline.None,
            underlineColor = r.underlineColor,
            strike = r.strike == true,
            doubleStrike = r.dstrike == true,
            highlight = r.highlight ?: r.shading,
            vertAlign = r.vertAlign ?: VertAlign.Baseline,
            caps = r.caps == true,
            smallCaps = r.smallCaps == true,
            spacing = r.spacing ?: 0f,
            scale = r.scale ?: 1f,
            raise = r.position ?: 0f,
            hidden = r.hidden == true,
            shadow = r.shadow == true,
            outline = r.outline == true,
        )
    }

    /** Otomatik yazı rengi koyu zeminde beyaz olur. */
    private fun isDark(c: Int): Boolean = (Argb.red(c) * 76 + Argb.green(c) * 151 + Argb.blue(c) * 29) / 256 < 150

    /** Paragrafın katmanları birleştirilmiş özellikleri. */
    private fun paraProps(direct: PProps, styleId: String?, ctx: TableCtx?): PProps {
        val pp = PProps().apply(styles.defaultsP, theme)
        ctx?.pLayers?.forEach { pp.apply(it, theme) }
        pp.mergeFrom(styles.paragraphProps(styleId, theme))
        return pp
    }

    fun paragraph(p: XmlNode, ctx: TableCtx?): Paragraph {
        val pPr = p.child("w:pPr")
        val direct = PProps().apply(pPr, theme)
        val styleId = direct.style ?: styles.defaultParagraph
        val pp = paraProps(direct, styleId, ctx)
        val numId = direct.numId ?: pp.numId
        val ilvl = direct.ilvl ?: pp.ilvl ?: 0
        val level = numbering.level(numId, ilvl)
        level?.pPr?.let { pp.apply(it, theme) }
        pp.mergeFrom(direct)
        val baseR = RProps().apply(styles.defaultsR, theme)
        ctx?.rLayers?.forEach { baseR.apply(it, theme) }
        baseR.mergeFrom(styles.runProps(styleId, theme))
        val background = pp.shading ?: ctx?.background
        val markR = baseR.copy().apply(pPr?.child("w:rPr"), theme)
        val mark = runStyle(markR, background)
        val label = numbering.next(numId, ilvl)?.let { (text, lvl) ->
            val lr = markR.copy().apply(lvl.rPr, theme)
            lr.underline = lr.underline.takeIf { lvl.rPr?.child("w:u") != null }
            lr.highlight = null
            lr.shading = null
            val st = runStyle(lr, background)
            ListLabel(SymbolFonts.map(font(lr), text), st, lvl.suffix, lvl.align)
        }
        val tabs = pp.tabStops().toMutableList()
        val inlines = ArrayList<Inline>()
        collect(p, baseR, background, inlines, tabs)
        val style = ParaStyle(
            align = pp.align ?: Align.Left,
            indentLeft = pp.left ?: 0f,
            indentRight = pp.right ?: 0f,
            firstLine = pp.firstLine ?: 0f,
            spaceBefore = if (pp.beforeAuto == true) (if (previousAfterAuto) 0f else 14f) else pp.before ?: 0f,
            spaceAfter = if (pp.afterAuto == true) 14f else pp.after ?: 0f,
            line = when (pp.lineRule) {
                LineRule.Exact -> LineSpacing(LineRule.Exact, (pp.line ?: 240f) / 20f)
                LineRule.AtLeast -> LineSpacing(LineRule.AtLeast, (pp.line ?: 240f) / 20f)
                else -> LineSpacing(LineRule.Auto, ((pp.line ?: 240f) / 240f).coerceIn(0.25f, 10f))
            },
            keepNext = pp.keepNext == true,
            keepLines = pp.keepLines == true,
            pageBreakBefore = pp.pageBreakBefore == true,
            widowControl = pp.widowControl ?: true,
            tabs = tabs.sortedBy { it.pos },
            borders = if (pp.bordersSet) Borders(pp.borderTop, pp.borderBottom, pp.borderLeft, pp.borderRight, pp.borderBetween).takeIf { !it.isEmpty } else null,
            shading = pp.shading,
            contextualSpacing = pp.contextual == true,
            styleId = styleId,
            outline = headingLevel(styleId, pp.outline),
            rtl = pp.bidi == true,
            defaultTab = defaultTab,
            autoBefore = pp.beforeAuto == true,
            autoAfter = pp.afterAuto == true,
        )
        previousAfterAuto = pp.afterAuto == true
        val framePr = pPr?.child("w:framePr") ?: styles.chain(styleId).asReversed().firstNotNullOfOrNull { it.pPr?.child("w:framePr") }
        return Paragraph(inlines, style, mark, label, if (ctx == null) framePr?.let { frameOf(it) } else null)
    }

    /** w:framePr → konumlu çerçeve; satır içi (yAlign="inline") ya da büyük harf (dropCap) dışındakiler. */
    private fun frameOf(f: XmlNode): FrameSpec? {
        if (f["yAlign"] == "inline") return null
        if (f["dropCap"] == "drop" || f["dropCap"] == "margin") return null
        fun t(name: String) = twips(f[name]) ?: 0f
        val hAlign = when (f["xAlign"]) { "left" -> PosAlign.Left; "center" -> PosAlign.Center; "right" -> PosAlign.Right; "inside" -> PosAlign.Inside; "outside" -> PosAlign.Outside; else -> PosAlign.None }
        val vAlign = when (f["yAlign"]) { "top" -> PosAlign.Top; "center" -> PosAlign.Center; "bottom" -> PosAlign.Bottom; "inside" -> PosAlign.Inside; "outside" -> PosAlign.Outside; else -> PosAlign.None }
        val h = t("h")
        return FrameSpec(
            hRel = when (f["hAnchor"]) { "text" -> HRel.Column; "margin" -> HRel.Margin; else -> HRel.Page },
            hAlign = hAlign, x = t("x"),
            vRel = when (f["vAnchor"]) { "text" -> VRel.Paragraph; "margin" -> VRel.Margin; else -> VRel.Page },
            vAlign = vAlign, y = t("y"),
            width = t("w"), height = h, exactHeight = f["hRule"] == "exact" && h > 0f,
            wrap = when (f["wrap"]) { "notBeside" -> Wrap.TopBottom; "none" -> Wrap.None; "tight" -> Wrap.Tight; "through" -> Wrap.Through; else -> Wrap.Square },
            hSpace = t("hSpace"), vSpace = t("vSpace"),
        )
    }

    private fun headingLevel(styleId: String?, outline: Int?): Int {
        if (outline != null && outline in 0..8) return outline + 1
        val name = styles[styleId]?.name?.lowercase() ?: return 0
        if (name.startsWith("heading ")) return name.removePrefix("heading ").toIntOrNull() ?: 0
        if (name == "title") return 1
        return 0
    }

    /** Paragraf içeriğini (koşular, bağlantılar, alanlar, çizimler) satır içi öğelere çevirir. */
    private fun collect(node: XmlNode, baseR: RProps, background: Int?, out: MutableList<Inline>, tabs: MutableList<TabStop>) {
        for (n in node.kids) when (n.name) {
            "w:r" -> run(n, baseR, background, out, tabs)
            "w:hyperlink", "w:smartTag", "w:customXml", "w:ins", "w:moveTo", "w:dir", "w:bdo", "w:fldSimple" -> {
                if (n.name == "w:fldSimple") simpleField(n, baseR, background, out, tabs) else collect(n, baseR, background, out, tabs)
            }
            "w:sdt" -> n.child("w:sdtContent")?.let { collect(it, baseR, background, out, tabs) }
            "mc:AlternateContent" -> chooseAlternate(n)?.let { collect(it, baseR, background, out, tabs) }
            "m:oMathPara", "m:oMath" -> if (!suppressed()) OfficeMath.inlines(n, runStyle(baseR, background), out)
        }
    }

    private fun simpleField(n: XmlNode, baseR: RProps, background: Int?, out: MutableList<Inline>, tabs: MutableList<TabStop>) {
        val (kind, fmt) = fieldKind(n["instr"].orEmpty())
        if (kind == null) {
            collect(n, baseR, background, out, tabs)
            return
        }
        val firstRun = n.child("w:r")
        val r = baseR.copy().mergeFrom(styles.runProps(firstRun?.child("w:rPr")?.child("w:rStyle")?.get("val"), theme)).apply(firstRun?.child("w:rPr"), theme)
        val text = n.findAll("w:t").joinToString("") { it.text }
        out.add(FieldInline(kind, runStyle(r, background), text.ifEmpty { "1" }, fmt))
    }

    private fun fieldKind(instr: String): Pair<FieldKind?, NumberFormat?> {
        val words = instr.trim().split(RX_DOCXREADER_1)
        val kind = when (words.firstOrNull()?.uppercase()) {
            "PAGE" -> FieldKind.Page
            "NUMPAGES" -> FieldKind.NumPages
            "SECTIONPAGES" -> FieldKind.SectionPages
            else -> null
        }
        val fmtIndex = words.indexOf("\\*")
        val fmt = if (fmtIndex >= 0) when (words.getOrNull(fmtIndex + 1)) {
            "roman" -> NumberFormat.LowerRoman
            "ROMAN" -> NumberFormat.UpperRoman
            "alphabetic" -> NumberFormat.LowerLetter
            "ALPHABETIC" -> NumberFormat.UpperLetter
            "Arabic" -> NumberFormat.Decimal
            else -> null
        } else null
        return kind to fmt
    }

    /** Alan kodunun komut kısmı ya da sayfa numarası gibi dinamik alanın kayıtlı sonucu gösterilmez. */
    private fun suppressed(): Boolean {
        for (f in fields) {
            if (!f.result) return true
            if (f.kind != null) return true
        }
        return false
    }

    private fun run(r: XmlNode, baseR: RProps, background: Int?, out: MutableList<Inline>, tabs: MutableList<TabStop>) {
        val rPr = r.child("w:rPr")
        val props = baseR.copy().mergeFrom(styles.runProps(rPr?.child("w:rStyle")?.get("val") ?: styles.defaultCharacter, theme)).apply(rPr, theme)
        val style by lazy(LazyThreadSafetyMode.NONE) { runStyle(props, background) }
        val fontName by lazy(LazyThreadSafetyMode.NONE) { font(props) }
        fun text(t: String) {
            if (t.isEmpty()) return
            if (suppressed()) {
                fields.lastOrNull()?.let { if (it.result) it.fallback.append(t) }
                return
            }
            val mapped = if (SymbolFonts.isSymbolFont(fontName)) SymbolFonts.map(fontName, t) else t
            val last = out.lastOrNull()
            if (last is TextInline && last.style == style) out[out.size - 1] = TextInline(last.text + mapped, style)
            else out.add(TextInline(mapped, style))
        }
        for (k in r.kids) when (k.name) {
            "w:t" -> text(k.text)
            "w:tab" -> if (!suppressed()) out.add(TabInline(style))
            "w:ptab" -> if (!suppressed()) {
                val align = when (k["alignment"]) { "right" -> TabAlign.Right; "center" -> TabAlign.Center; else -> TabAlign.Left }
                val pos = when (align) { TabAlign.Right -> contentWidth; TabAlign.Center -> contentWidth / 2; else -> 0f }
                if (align != TabAlign.Left) tabs.add(TabStop(pos, align, if (k["leader"] == "dot") '.' else null))
                out.add(TabInline(style))
            }
            "w:br" -> if (!suppressed()) out.add(BreakInline(when (k["type"]) { "page" -> BreakKind.Page; "column" -> BreakKind.Column; else -> BreakKind.Line }, style))
            "w:cr" -> if (!suppressed()) out.add(BreakInline(BreakKind.Line, style))
            "w:noBreakHyphen" -> text("‑")
            "w:softHyphen" -> text("­")
            "w:sym" -> {
                val f = k["font"]
                val c = k["char"]?.toIntOrNull(16) ?: continue
                val s = String(Character.toChars(if (c in 0xF000..0xF0FF && !SymbolFonts.isSymbolFont(f)) c - 0xF000 else c))
                if (!suppressed()) {
                    val st = if (f != null) style.copy(font = FontBook.current.resolve(f, props.bold == true, props.italic == true)) else style
                    out.add(TextInline(if (SymbolFonts.isSymbolFont(f)) SymbolFonts.map(f, s) else s, st))
                }
            }
            "w:fldChar" -> when (k["fldCharType"]) {
                "begin" -> {
                    k.path("w:ffData", "w:checkBox")?.let { cb ->
                        if (!suppressed()) {
                            val checked = (cb.child("w:checked") ?: cb.child("w:default"))?.let { it["val"] != "0" && it["val"] != "false" } == true
                            out.add(TextInline(if (checked) "\u2612" else "\u2610", style))
                        }
                    }
                    fields.add(Field().also { it.style = style })
                }
                "separate" -> fields.lastOrNull()?.let { f ->
                    f.result = true
                    val (kind, fmt) = fieldKind(f.instr.toString())
                    f.kind = kind
                    f.format = fmt
                }
                "end" -> {
                    val f = fields.removeLastOrNull()
                    if (f != null) {
                        if (!f.result) {
                            val (kind, fmt) = fieldKind(f.instr.toString())
                            f.kind = kind
                            f.format = fmt
                        }
                        val kind = f.kind
                        if (kind != null && !suppressed()) out.add(FieldInline(kind, f.style ?: style, f.fallback.toString().ifEmpty { "1" }, f.format))
                    }
                }
            }
            "w:instrText" -> fields.lastOrNull()?.let { if (!it.result) it.instr.append(k.text) }
            "w:pgNum" -> if (!suppressed()) out.add(FieldInline(FieldKind.Page, style))
            "w:footnoteReference", "w:endnoteReference" -> if (!suppressed()) {
                val end = k.name == "w:endnoteReference"
                val id = k["id"] ?: continue
                val custom = k["customMarkFollows"].let { it == "1" || it == "true" }
                val label = if (custom) "" else if (end) Numbering.format(++endNo, endFormat) else Numbering.format(++footNo, footFormat)
                noteContent(id, end, label)
                if (!custom) out.add(NoteRefInline(id, label, style, end))
            }
            "w:footnoteRef", "w:endnoteRef" -> text(currentNoteLabel ?: "")
            "w:drawing" -> if (!suppressed()) DocxDrawing.drawing(this, k, style)?.let { out.add(it); countImage(it) }
            "w:pict", "w:object" -> if (!suppressed()) DocxDrawing.vml(this, k, style)?.let { out.add(it); countImage(it) }
            "mc:AlternateContent" -> chooseAlternate(k)?.let { alt -> run(alt, baseR, background, out, tabs) }
            "w:dayShort", "w:dayLong", "w:monthShort", "w:monthLong", "w:yearShort", "w:yearLong" -> Unit
        }
    }

    private fun countImage(i: Inline) {
        if (i is AnchorInline || i is com.eayd.arkive.doc.flow.ObjectInline) images++
    }

    private fun noteContent(id: String, end: Boolean, label: String) {
        val map = if (end) endnotes else footnotes
        if (map.containsKey(id)) return
        val node = (if (end) endnoteNodes else footnoteNodes)[id] ?: return
        val savedPart = part
        val savedLabel = currentNoteLabel
        val savedFields = ArrayList(fields)
        fields.clear()
        part = (if (end) endnotesPath else footnotesPath) ?: part
        currentNoteLabel = label
        try {
            map[id] = blocksOf(node.kids, null)
        } finally {
            part = savedPart
            currentNoteLabel = savedLabel
            fields.clear()
            fields.addAll(savedFields)
        }
    }

    fun table(tbl: XmlNode, outer: TableCtx?): Table = DocxTables.table(this, tbl, outer, compatMode)

    companion object {
        val SUPPORTED = setOf("wps", "wpg", "wpc", "wp14", "w14", "w15", "a14", "v", "o", "w10", "m", "pic", "a", "w", "wp", "r")
    }
}

/** Tablolar: stil koşullu biçimleri, kenarlıklar, birleşik hücreler. */
internal object DocxTables {

    private class Look(val firstRow: Boolean, val lastRow: Boolean, val firstCol: Boolean, val lastCol: Boolean, val hBand: Boolean, val vBand: Boolean)

    private fun look(n: XmlNode?): Look {
        if (n == null) return Look(true, false, true, false, true, false)
        val hex = n["val"]?.toIntOrNull(16)
        fun flag(name: String, bit: Int, default: Boolean): Boolean {
            n[name]?.let { return it == "1" || it == "true" }
            if (hex != null) return (hex and bit) != 0
            return default
        }
        val noH = n["noHBand"]?.let { it == "1" || it == "true" } ?: (hex?.let { (it and 0x0200) != 0 } ?: false)
        val noV = n["noVBand"]?.let { it == "1" || it == "true" } ?: (hex?.let { (it and 0x0400) != 0 } ?: true)
        return Look(flag("firstRow", 0x0020, true), flag("lastRow", 0x0040, false), flag("firstColumn", 0x0080, true), flag("lastColumn", 0x0100, false), !noH, !noV)
    }

    fun table(c: DocxConverter, tbl: XmlNode, outer: TableCtx?, compatMode: Int): Table {
        val theme = c.theme
        val tblPr = tbl.child("w:tblPr")
        val styleId = tblPr?.child("w:tblStyle")?.get("val") ?: c.styles.defaultTable
        val chain = c.styles.chain(styleId)
        fun tblProp(name: String): XmlNode? {
            tblPr?.child(name)?.let { return it }
            for (s in chain.asReversed()) s.tblPr?.child(name)?.let { return it }
            return null
        }
        val lk = look(tblPr?.child("w:tblLook"))
        val tableBorders = HashMap<String, BorderLine?>()
        for (s in chain) s.tblPr?.child("w:tblBorders")?.let { readBorders(it, theme, tableBorders) }
        tblPr?.child("w:tblBorders")?.let { readBorders(it, theme, tableBorders) }
        val cellMar = HashMap<String, Float>()
        for (s in chain) s.tblPr?.child("w:tblCellMar")?.let { readMargins(it, cellMar) }
        tblPr?.child("w:tblCellMar")?.let { readMargins(it, cellMar) }
        val styleShading = chain.asReversed().firstNotNullOfOrNull { s -> s.tcPr?.child("w:shd")?.let { shading(it, theme) } }
        val rowBand = tblProp("w:tblStyleRowBandSize")?.get("val")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val colBand = tblProp("w:tblStyleColBandSize")?.get("val")?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val grid = tbl.child("w:tblGrid")?.children("w:gridCol")?.map { twips(it["w"]) ?: 0f }?.toFloatArray() ?: FloatArray(0)
        val rowsXml = ArrayList<XmlNode>()
        fun gatherRows(n: XmlNode) {
            for (k in n.kids) when (k.name) {
                "w:tr" -> rowsXml.add(k)
                "w:sdt" -> k.child("w:sdtContent")?.let { gatherRows(it) }
                "w:customXml", "w:ins", "w:moveTo" -> gatherRows(k)
            }
        }
        gatherRows(tbl)
        val rows = ArrayList<Row>()
        val lastRowIndex = rowsXml.size - 1
        for ((ri, tr) in rowsXml.withIndex()) {
            val trPr = tr.child("w:trPr")
            val cellsXml = ArrayList<XmlNode>()
            fun gatherCells(n: XmlNode) {
                for (k in n.kids) when (k.name) {
                    "w:tc" -> cellsXml.add(k)
                    "w:sdt" -> k.child("w:sdtContent")?.let { gatherCells(it) }
                    "w:customXml", "w:ins", "w:moveTo" -> gatherCells(k)
                }
            }
            gatherCells(tr)
            val cells = ArrayList<Cell>()
            val lastCol = cellsXml.size - 1
            for ((ci, tc) in cellsXml.withIndex()) {
                val tcPr = tc.child("w:tcPr")
                if (tcPr?.child("w:hMerge")?.let { it["val"] != "restart" } == true && cells.isNotEmpty()) {
                    val prev = cells.removeAt(cells.size - 1)
                    cells.add(Cell(prev.blocks, prev.gridSpan + (tcPr.child("w:gridSpan")?.get("val")?.toIntOrNull() ?: 1), prev.vMerge, prev.shading, prev.borders, prev.marginLeft, prev.marginTop, prev.marginRight, prev.marginBottom, prev.vAlign, prev.rotation))
                    continue
                }
                val types = ArrayList<String>()
                types.add("wholeTable")
                val firstRow = lk.firstRow && ri == 0
                val lastRowHit = lk.lastRow && ri == lastRowIndex
                if (lk.vBand) {
                    val idx = (ci - (if (lk.firstCol) 1 else 0))
                    if (idx >= 0 && !(lk.lastCol && ci == lastCol)) types.add(if ((idx / colBand) % 2 == 0) "band1Vert" else "band2Vert")
                }
                if (lk.hBand && !firstRow && !lastRowHit) {
                    val idx = ri - (if (lk.firstRow) 1 else 0)
                    if (idx >= 0) types.add(if ((idx / rowBand) % 2 == 0) "band1Horz" else "band2Horz")
                }
                if (lk.firstCol && ci == 0) types.add("firstCol")
                if (lk.lastCol && ci == lastCol) types.add("lastCol")
                if (firstRow) types.add("firstRow")
                if (lastRowHit) types.add("lastRow")
                if (firstRow && ci == 0 && lk.firstCol) types.add("nwCell")
                if (firstRow && ci == lastCol && lk.lastCol) types.add("neCell")
                if (lastRowHit && ci == 0 && lk.firstCol) types.add("swCell")
                if (lastRowHit && ci == lastCol && lk.lastCol) types.add("seCell")
                val conds = ArrayList<XmlNode>()
                for (t in types) for (s in chain) s.conditional[t]?.let { conds.add(it) }
                val pLayers = ArrayList<XmlNode>()
                val rLayers = ArrayList<XmlNode>()
                for (s in chain) { s.pPr?.let { pLayers.add(it) }; s.rPr?.let { rLayers.add(it) } }
                for (cnd in conds) { cnd.child("w:pPr")?.let { pLayers.add(it) }; cnd.child("w:rPr")?.let { rLayers.add(it) } }
                var shade: Int? = styleShading
                val condBorders = HashMap<String, BorderLine?>()
                var vAlign: PosAlign? = null
                for (cnd in conds) {
                    cnd.child("w:tcPr")?.let { t ->
                        t.child("w:shd")?.let { shade = shading(it, theme) }
                        t.child("w:tcBorders")?.let { readBorders(it, theme, condBorders) }
                        t.child("w:vAlign")?.let { vAlign = valign(it["val"]) }
                    }
                    cnd.child("w:tblPr")?.child("w:tblBorders")?.let { readBorders(it, theme, condBorders) }
                }
                tcPr?.child("w:shd")?.let { shade = shading(it, theme) }
                val direct = HashMap<String, BorderLine?>()
                tcPr?.child("w:tcBorders")?.let { readBorders(it, theme, direct) }
                fun edge(side: String, isEdge: Boolean, inside: String): BorderLine? {
                    if (direct.containsKey(side)) return direct[side]
                    if (condBorders.containsKey(side)) return condBorders[side]
                    if (!isEdge && condBorders.containsKey(inside)) return condBorders[inside]
                    return if (isEdge) tableBorders[side] else tableBorders[inside]
                }
                val span = tcPr?.child("w:gridSpan")?.get("val")?.toIntOrNull() ?: 1
                val borders = CellBorders(
                    top = edge("top", ri == 0, "insideH"),
                    left = edge("left", ci == 0, "insideV"),
                    bottom = edge("bottom", ri == lastRowIndex, "insideH"),
                    right = edge("right", ci == lastCol, "insideV"),
                    diagDown = direct["tl2br"],
                    diagUp = direct["tr2bl"],
                )
                val mar = HashMap(cellMar)
                tcPr?.child("w:tcMar")?.let { readMargins(it, mar) }
                val vm = tcPr?.child("w:vMerge")
                val vMerge = when {
                    vm == null -> VMerge.None
                    vm["val"] == "restart" -> VMerge.Restart
                    else -> VMerge.Continue
                }
                val rotation = when (tcPr?.child("w:textDirection")?.get("val")) {
                    "btLr", "tbLrV" -> 270
                    "tbRl", "tbRlV", "tbLr" -> 90
                    else -> 0
                }
                tcPr?.child("w:vAlign")?.let { vAlign = valign(it["val"]) }
                val ctx = TableCtx(pLayers, rLayers, shade)
                val blocks = if (vMerge == VMerge.Continue) emptyList() else trimAfterTable(c.blocksOf(tc.kids, ctx))
                cells.add(
                    Cell(
                        blocks, span.coerceAtLeast(1), vMerge, shade, borders,
                        mar["left"] ?: 5.4f, mar["top"] ?: 0f, mar["right"] ?: 5.4f, mar["bottom"] ?: 0f,
                        vAlign ?: PosAlign.Top, rotation,
                    ),
                )
            }
            val h = trPr?.child("w:trHeight")
            val rule = when (h?.get("hRule")) { "exact" -> HeightRule.Exact; "auto" -> HeightRule.Auto; else -> if (h != null) HeightRule.AtLeast else HeightRule.Auto }
            rows.add(
                Row(
                    cells, twips(h?.get("val")) ?: 0f, rule,
                    header = trPr?.child("w:tblHeader")?.on() == true,
                    cantSplit = trPr?.child("w:cantSplit")?.on() == true,
                    gridBefore = trPr?.child("w:gridBefore")?.get("val")?.toIntOrNull() ?: 0,
                ),
            )
        }
        val gridOrWidths = if (grid.isNotEmpty() && grid.any { it > 0f }) grid else {
            val first = rows.maxByOrNull { it.cells.size }
            val widths = rowsXml.getOrNull(rows.indexOf(first))?.children("w:tc")?.map { twips(it.child("w:tcPr")?.child("w:tcW")?.get("w")) ?: 0f }
            widths?.toFloatArray() ?: FloatArray(0)
        }
        val tblW = tblPr?.child("w:tblW")
        val preferred = when (tblW?.get("type")) {
            "pct" -> tblW["w"]?.removeSuffix("%")?.parseFloatOrNull()?.let { v -> if (tblW["w"]!!.endsWith("%")) v / 100f else v / 5000f }?.let { it * c.contentWidth }
            "dxa" -> twips(tblW["w"])?.takeIf { it > 0f }
            else -> null
        }
        val sum = gridOrWidths.sum()
        val scaled = if (preferred != null && sum > 0f && kotlin.math.abs(preferred - sum) > 1f) FloatArray(gridOrWidths.size) { gridOrWidths[it] * preferred / sum } else gridOrWidths
        val jc = when (tblProp("w:jc")?.get("val")) { "center" -> Align.Center; "right", "end" -> Align.Right; else -> Align.Left }
        var indent = twips(tblProp("w:tblInd")?.get("w")) ?: 0f
        if (compatMode < 15 && jc == Align.Left) indent -= cellMar["left"] ?: 5.4f
        return Table(rows, scaled, jc, indent)
    }

    /**
     * Hücre içeriğinin Word'deki görünümü: iç tablodan sonra gelen zorunlu boş son paragraf yer kaplamaz; ilk
     * paragrafın otomatik üst boşluğu ve son paragrafın otomatik alt boşluğu yok sayılır.
     */
    private fun trimAfterTable(blocks: List<Block>): List<Block> {
        var out = blocks
        if (out.size >= 2) {
            val last = out.last()
            if (last is Paragraph && out[out.size - 2] is Table && last.inlines.isEmpty() && last.label == null) out = out.subList(0, out.size - 1)
        }
        val first = out.firstOrNull() as? Paragraph
        val last = out.lastOrNull() as? Paragraph
        if ((first?.style?.autoBefore != true) && (last?.style?.autoAfter != true)) return out
        val list = out.toMutableList()
        if (first != null && first.style.autoBefore) list[0] = Paragraph(first.inlines, first.style.withSpacing(0f, first.style.spaceAfter), first.mark, first.label, first.frame)
        val l = list.last() as? Paragraph
        if (l != null && l.style.autoAfter) list[list.size - 1] = Paragraph(l.inlines, l.style.withSpacing(l.style.spaceBefore, 0f), l.mark, l.label, l.frame)
        return list
    }

    private fun valign(v: String?): PosAlign = when (v) { "center" -> PosAlign.Center; "bottom" -> PosAlign.Bottom; else -> PosAlign.Top }

    private fun readBorders(n: XmlNode, theme: Theme, out: MutableMap<String, BorderLine?>) {
        for (k in n.kids) {
            val key = when (k.localName) { "start" -> "left"; "end" -> "right"; else -> k.localName }
            out[key] = border(k, theme)
        }
    }

    private fun readMargins(n: XmlNode, out: MutableMap<String, Float>) {
        for (k in n.kids) {
            val key = when (k.localName) { "start" -> "left"; "end" -> "right"; else -> k.localName }
            if (k["type"] == "nil") { out[key] = 0f; continue }
            twips(k["w"])?.let { out[key] = it }
        }
    }
}

private val RX_DOCXREADER_1 = Regex("\\s+")
