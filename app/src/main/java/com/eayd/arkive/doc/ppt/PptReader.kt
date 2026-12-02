package com.eayd.arkive.doc.ppt

import com.eayd.arkive.doc.escher.Blips
import com.eayd.arkive.doc.escher.EProps
import com.eayd.arkive.doc.escher.ERecord
import com.eayd.arkive.doc.escher.Escher
import com.eayd.arkive.doc.escher.EscherContext
import com.eayd.arkive.doc.escher.EscherShapes
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.ParagraphMeasure
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.flow.TextFrame
import com.eayd.arkive.doc.flow.render
import com.eayd.arkive.doc.ole.OleFile
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.pptx.SlideDeck
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import java.text.DateFormat
import java.util.Date
import kotlin.math.max

/**
 * PowerPoint 97-2003 sunusu (.ppt, .pps, .pot; parolalı dahil): ana slayt ve başlık ana slaytı katmanları, renk
 * şemaları, arka planlar, yer tutucu kalıtımı, metin biçimleri, resimler ve OfficeArt şekilleri.
 */
object PptReader {

    fun isPpt(ole: OleFile): Boolean = PptFile.isPpt(ole)

    fun read(ole: OleFile, password: String?): SlideDeck {
        val file = PptFile.open(ole, password)
        return PptDeck(file).read()
    }
}

private class PptDeck(val f: PptFile) {
    val doc: PRecord = f.document ?: throw DocFormatException(Txt.docs.powerPointUnreadable)
    var incomplete = false
    val width: Float
    val height: Float
    val firstNumber: Int
    val fonts: List<String>
    val documentStyles = HashMap<Int, Array<LevelStyle?>>()
    var defaultPf = TextProps.EMPTY
    var defaultCf = TextProps.EMPTY
    val blips: List<ERecord?>
    val docHeadersFooters: PRecord?

    init {
        val atom = doc.child(PptFile.DOCUMENT_ATOM)
        val w = atom?.i32(0)?.takeIf { it > 0 } ?: 5760
        val h = atom?.i32(4)?.takeIf { it > 0 } ?: 4320
        width = w / 8f
        height = h / 8f
        firstNumber = atom?.u16(32)?.takeIf { it in 1..10_000 } ?: 1
        val env = doc.child(PptFile.ENVIRONMENT)
        fonts = env?.child(PptFile.FONT_COLLECTION)?.childrenOf(PptFile.FONT_ENTITY)?.map { e ->
            val s = String(e.buf, e.start, minOf(64, e.length), Charsets.UTF_16LE)
            s.substringBefore('\u0000')
        }.orEmpty()
        env?.childrenOf(PptFile.TEXT_MASTER_STYLE)?.forEach { documentStyles[it.inst] = readMasterStyle(it) }
        env?.child(PptFile.TEXT_PF_EXCEPTION)?.let { defaultPf = TextProps.paragraph(it, 2).first }
        env?.child(PptFile.TEXT_CF_EXCEPTION)?.let { defaultCf = TextProps.character(it, 0).first }
        val group = doc.child(PptFile.DRAWING_GROUP)
        val dgg = group?.let { g -> Escher.records(g.buf, g.start, g.end).firstOrNull { it.type == Escher.DGG_CONTAINER } }
        blips = dgg?.child(Escher.BSTORE_CONTAINER)?.children?.map { if (it.type == Escher.FBSE) it else null }.orEmpty()
        docHeadersFooters = doc.childrenOf(PptFile.HEADERS_FOOTERS).firstOrNull { it.inst == 3 }
    }

    private val imageCache = HashMap<Int, ImageRef?>()

    fun blip(index: Int): ImageRef? = imageCache.getOrPut(index) {
        val fbse = blips.getOrNull(index - 1) ?: return@getOrPut null
        Blips.fromFbse(fbse, f.pictures)
    }

    /** SlideListWithText girdisi: slaytın kalıcı nesnesi, kimliği ve ana hat metinleri. */
    class Entry(val persistRef: Int, val slideId: Int, val texts: List<TextBlock>)

    fun list(inst: Int): List<Entry> {
        val lst = doc.children.firstOrNull { it.type == PptFile.SLIDE_LIST_WITH_TEXT && it.inst == inst } ?: return emptyList()
        val out = ArrayList<Entry>()
        var persist = -1
        var id = 0
        var texts = ArrayList<TextBlock>()
        var block = ArrayList<PRecord>()
        fun closeBlock() {
            if (block.isNotEmpty()) TextBlock.read(block)?.let { texts.add(it) }
            block = ArrayList()
        }
        fun closeEntry() {
            closeBlock()
            if (persist >= 0) out.add(Entry(persist, id, if (inst == 0) texts.map { t -> outlineNumbering[id to t.type]?.let(t::withNumbering) ?: t } else texts))
            texts = ArrayList()
        }
        for (r in lst.children) {
            when (r.type) {
                PptFile.SLIDE_PERSIST_ATOM -> {
                    closeEntry()
                    persist = r.i32(0)
                    id = r.i32(12)
                }
                PptFile.TEXT_HEADER -> {
                    closeBlock()
                    block.add(r)
                }
                else -> if (block.isNotEmpty()) block.add(r)
            }
        }
        closeEntry()
        return out
    }

    /** Ana slayt ya da başlık ana slaytı. */
    inner class Master(val rec: PRecord, val parent: Master?) {
        val atom = rec.child(PptFile.SLIDE_ATOM)
        val flags = atom?.u16(20) ?: 0
        val styles: Map<Int, Array<LevelStyle?>> = run {
            val own = rec.childrenOf(PptFile.TEXT_MASTER_STYLE).associate { it.inst to readMasterStyle(it) }
            if (own.isEmpty() && parent != null) parent.styles else own
        }
        val scheme: IntArray = rec.child(PptFile.COLOR_SCHEME, 1)?.let { scheme(it) }
            ?: parent?.scheme ?: DEFAULT_SCHEME
        val drawing: ERecord? = drawingOf(rec)
        val placeholders: Map<Int, ERecord> = shapes(drawing).mapNotNull { sp -> placeholderOf(sp)?.let { it to sp } }.toMap()

        fun textStyles(): TextStyles = TextStyles(styles, documentStyles, defaultPf, defaultCf, fonts)

        /** [type] türünde ana slayt yer tutucusu; başlık ana slaytında yoksa ana slayttan. */
        fun placeholder(type: Int): ERecord? = placeholders[type] ?: parent?.placeholder(type)
    }

    fun scheme(r: PRecord): IntArray = IntArray(8) { i -> Argb.rgb(r.u8(i * 4), r.u8(i * 4 + 1), r.u8(i * 4 + 2)) }

    fun drawingOf(rec: PRecord): ERecord? {
        val d = rec.child(PptFile.DRAWING) ?: return null
        return Escher.records(d.buf, d.start, d.end).firstOrNull { it.type == Escher.DG_CONTAINER }
    }

    /** Çizimin üst düzey şekilleri (grup kökü hariç). */
    fun shapes(dg: ERecord?): List<ERecord> {
        val root = dg?.child(Escher.SPGR_CONTAINER) ?: return emptyList()
        return root.children.drop(1).filter { it.type == Escher.SP_CONTAINER || it.type == Escher.SPGR_CONTAINER }
    }

    fun head(shape: ERecord): ERecord? = if (shape.type == Escher.SPGR_CONTAINER) shape.child(Escher.SP_CONTAINER) else shape

    /** Yer tutucu türü (PlaceholderAtom.placementId); yer tutucu değilse null. */
    fun placeholderOf(shape: ERecord): Int? {
        val cd = head(shape)?.child(Escher.CLIENT_DATA) ?: return null
        val ph = PptFile.records(cd.buf, cd.start, cd.end).firstOrNull { it.type == PptFile.PLACEHOLDER_ATOM } ?: return null
        return ph.u8(4).takeIf { it != 0 }
    }

    fun anchor(shape: ERecord): Box? {
        val a = head(shape)?.child(Escher.CLIENT_ANCHOR) ?: return null
        return if (a.length >= 16) {
            Box(a.i32(4) / 8f, a.i32(0) / 8f, a.i32(8) / 8f, a.i32(12) / 8f)
        } else if (a.length >= 8) {
            Box(a.i16(2) / 8f, a.i16(0) / 8f, a.i16(4) / 8f, a.i16(6) / 8f)
        } else null
    }

    val masters: Map<Int, Master> by lazy(LazyThreadSafetyMode.NONE) {
        val entries = list(1)
        val recs = entries.mapNotNull { e -> f.persisted(e.persistRef)?.let { e.slideId to it } }
        val out = HashMap<Int, Master>()
        for ((id, r) in recs) if (r.type == PptFile.MAIN_MASTER) out[id] = Master(r, null)
        for ((id, r) in recs) {
            if (r.type != PptFile.SLIDE) continue
            val parentId = r.child(PptFile.SLIDE_ATOM)?.i32(12) ?: 0
            out[id] = Master(r, out[parentId] ?: out.values.firstOrNull())
        }
        out
    }

    fun read(): SlideDeck {
        val entries = list(0)
        val pages = ArrayList<Page>()
        for ((i, e) in entries.withIndex()) {
            val page = try {
                slide(e, firstNumber + i)
            } catch (ex: StackOverflowError) {
                null
            } catch (ex: RuntimeException) {
                null
            }
            pages.add(page ?: Page(width, height, Group(emptyList())).also { incomplete = true })
        }
        return SlideDeck(pages, "ppt", incomplete)
    }

    /** Alt bilgi ayarları: slaytın kendi kapsayıcısı, yoksa sununun. */
    class Footers(val date: Boolean, val number: Boolean, val footer: Boolean, val dateText: String?, val footerText: String?)

    fun footers(rec: PRecord): Footers {
        val hf = rec.childrenOf(PptFile.HEADERS_FOOTERS).firstOrNull() ?: docHeadersFooters
        val atom = hf?.child(PptFile.HEADERS_FOOTERS_ATOM)
        val flags = atom?.u16(2) ?: 0
        val userDate = hf?.child(PptFile.CSTRING, 0)?.utf16()
        val footer = hf?.child(PptFile.CSTRING, 2)?.utf16()
        val dateText = if (flags and 4 != 0) userDate.orEmpty() else DateFormat.getDateInstance(DateFormat.SHORT).format(Date())
        return Footers(flags and 1 != 0, flags and 8 != 0, flags and 0x20 != 0, dateText, footer)
    }

    fun slide(e: Entry, number: Int): Page? {
        val rec = f.persisted(e.persistRef)?.takeIf { it.type == PptFile.SLIDE } ?: return null
        val atom = rec.child(PptFile.SLIDE_ATOM)
        val masterId = atom?.i32(12) ?: 0
        val flags = atom?.u16(20) ?: 7
        val master = masters[masterId] ?: masters.values.firstOrNull { it.parent == null }
        val ownScheme = rec.child(PptFile.COLOR_SCHEME, 1)?.let { scheme(it) }
        val scheme = if (flags and 2 == 0 && ownScheme != null) ownScheme else master?.scheme ?: ownScheme ?: DEFAULT_SCHEME
        val drawing = drawingOf(rec)
        val foot = footers(rec)
        val ops = ArrayList<Op>()
        val own = shapes(drawing)
        val ownPlaceholders = own.mapNotNull { placeholderOf(it) }.toSet()
        val bg = backgroundShape(drawing, flags and 4 != 0, master)
        val bgColor = bg?.let { EscherShapes.color(EscherShapes.props(it)[0x0181], EscherContext(::blip, { i -> scheme.getOrNull(i) })) } ?: scheme[0]
        ops.addAll(background(bg, scheme))
        if (master != null && flags and 1 != 0) masterObjects(master, scheme, number, foot, ownPlaceholders, ops, bgColor)
        val styles = master?.textStyles() ?: TextStyles(emptyMap(), documentStyles, defaultPf, defaultCf, fonts)
        val ctx = context(scheme, styles, number, foot, e.texts, bgColor) { sp ->
            val type = placeholderOf(sp) ?: return@context null
            val mp = master?.let { m -> MASTER_OF[type]?.firstNotNullOfOrNull { m.placeholder(it) } } ?: return@context null
            head(mp)?.let { EscherShapes.props(it) }
        }
        for (sp in own) drawShape(sp, ctx, ops)
        return Page(width, height, Group(ops, clip = PathData.rect(Box(0f, 0f, width, height))))
    }

    /** Şeklin istemci verisindeki "___PPT9" etiketinden otomatik numara listesi. */
    fun pp9(cd: ERecord?): List<Pp9>? {
        cd ?: return null
        val tags = PptFile.records(cd.buf, cd.start, cd.end).firstOrNull { it.type == PROG_TAGS } ?: return null
        return pp9Of(tags)
    }

    fun pp9Of(tags: PRecord): List<Pp9>? {
        for (tag in tags.childrenOf(PROG_BINARY_TAG)) {
            val name = tag.child(PptFile.CSTRING)?.utf16() ?: continue
            if (name != "___PPT9") continue
            val blob = tag.child(BINARY_TAG_DATA) ?: continue
            val atom = PptFile.records(blob.buf, blob.start, blob.end).firstOrNull { it.type == STYLE_TEXT_PROP9 } ?: continue
            return TextBlock.numbering(atom)
        }
        return null
    }

    /** Ana hat metinlerinin numaraları: sununun "___PPT9" etiketinde slayt kimliği ve metin türüyle. */
    val outlineNumbering: Map<Pair<Int, Int>, List<Pp9>> by lazy(LazyThreadSafetyMode.NONE) {
        val out = HashMap<Pair<Int, Int>, List<Pp9>>()
        val tags = docTags ?: return@lazy out
        for (tag in tags.childrenOf(PROG_BINARY_TAG)) {
            if (tag.child(PptFile.CSTRING)?.utf16() != "___PPT9") continue
            val blob = tag.child(BINARY_TAG_DATA) ?: continue
            val container = PptFile.records(blob.buf, blob.start, blob.end).firstOrNull { it.type == OUTLINE_TEXT_PROPS9 } ?: continue
            var key: Pair<Int, Int>? = null
            for (r in container.children) {
                when (r.type) {
                    OUTLINE_TEXT_PROPS_HEADER -> key = r.i32(0) to r.i32(4)
                    STYLE_TEXT_PROP9 -> key?.let { out[it] = TextBlock.numbering(r) }
                }
            }
        }
        out
    }

    /** Sununun program etiketleri: belge bilgi listesinde (RT_List), eski dosyalarda doğrudan belgede. */
    private val docTags: PRecord? get() = doc.child(DOC_INFO_LIST)?.child(PROG_TAGS) ?: doc.child(PROG_TAGS)

    /** Resimli madde imleri: sununun "___PPT9" etiketindeki BlipCollection9 sırasıyla. */
    private val bulletPictures: List<ImageRef?> by lazy(LazyThreadSafetyMode.NONE) {
        val tags = docTags ?: return@lazy emptyList()
        for (tag in tags.childrenOf(PROG_BINARY_TAG)) {
            if (tag.child(PptFile.CSTRING)?.utf16() != "___PPT9") continue
            val blob = tag.child(BINARY_TAG_DATA) ?: continue
            val list = PptFile.records(blob.buf, blob.start, blob.end).firstOrNull { it.type == BLIP_COLLECTION9 } ?: continue
            return@lazy list.childrenOf(BLIP_ENTITY9).take(256).map { e -> if (e.length > 10) Blips.decode(e.buf, e.start + 2, e.end) else null }
        }
        emptyList()
    }

    fun drawShape(sp: ERecord, ctx: EscherContext, ops: MutableList<Op>) {
        val box = anchor(sp) ?: return
        ops.addAll(EscherShapes.draw(sp, box, ctx))
    }

    /** Arka plan şekli: slaytın kendisininki ya da ana slaytınki. */
    fun backgroundShape(drawing: ERecord?, followMaster: Boolean, master: Master?): ERecord? {
        val ownBg = drawing?.children?.firstOrNull { it.type == Escher.SP_CONTAINER && EscherShapes.flags(it) and EscherShapes.FLAG_BACKGROUND != 0 }
        return if (!followMaster && ownBg != null) ownBg else masterBackground(master) ?: ownBg
    }

    /** Arka plan; şekil yoksa şemanın zemin rengi. */
    fun background(bg: ERecord?, scheme: IntArray): List<Op> {
        val ctx = context(scheme, TextStyles(emptyMap(), documentStyles, defaultPf, defaultCf, fonts), 0, null, emptyList(), scheme[0]) { null }
        val box = Box(0f, 0f, width, height)
        if (bg == null) {
            return listOf(ShapeOp(PathData.rect(box), SolidFill(scheme[0]), null))
        }
        val props = EscherShapes.props(bg).overriddenBy(NO_LINE)
        val ops = EscherShapes.shape(1, props, width, height, ctx)
        return ops.ifEmpty { listOf(ShapeOp(PathData.rect(box), SolidFill(scheme[0]), null)) }
    }

    fun masterBackground(master: Master?): ERecord? {
        var m = master
        var depth = 0
        while (m != null && depth++ < 4) {
            val own = m.drawing?.children?.firstOrNull { it.type == Escher.SP_CONTAINER && EscherShapes.flags(it) and EscherShapes.FLAG_BACKGROUND != 0 }
            val follow = m.parent != null && m.flags and 4 != 0
            if (own != null && !follow) return own
            m = m.parent
        }
        return null
    }

    /** Ana slayt nesneleri: yer tutucu olmayan şekiller ve (açıksa) tarih, numara, alt bilgi. */
    fun masterObjects(master: Master, scheme: IntArray, number: Int, foot: Footers, ownPlaceholders: Set<Int>, ops: MutableList<Op>, bgColor: Int) {
        master.parent?.let { p -> if (master.flags and 1 != 0) masterObjects(p, scheme, number, foot, ownPlaceholders, ops, bgColor) }
        val ctx = context(scheme, master.textStyles(), number, foot, emptyList(), bgColor) { null }
        for (sp in shapes(master.drawing)) {
            val type = placeholderOf(sp)
            if (type != null) {
                val show = when (type) {
                    7 -> foot.date && 7 !in ownPlaceholders
                    8 -> foot.number && 8 !in ownPlaceholders
                    9 -> foot.footer && 9 !in ownPlaceholders
                    else -> false
                }
                if (!show) continue
            }
            drawShape(sp, ctx, ops)
        }
    }

    fun context(
        scheme: IntArray, styles: TextStyles, number: Int, foot: Footers?, outline: List<TextBlock>, bgColor: Int,
        inherited: (ERecord) -> EProps?,
    ): EscherContext = EscherContext(
        blip = ::blip,
        scheme = { i -> scheme.getOrNull(i) },
        text = { sp, props, box -> text(sp, props, box, styles, scheme, number, foot, outline) },
        inherited = inherited,
        background = bgColor,
    )

    fun text(sp: ERecord, p: EProps, box: Box, styles: TextStyles, scheme: IntArray, number: Int, foot: Footers?, outline: List<TextBlock>): List<Op> {
        val tb = sp.child(Escher.CLIENT_TEXTBOX) ?: return emptyList()
        val recs = PptFile.records(tb.buf, tb.start, tb.end)
        var block = recs.firstOrNull { it.type == PptFile.OUTLINE_TEXT_REF }?.let { outline.getOrNull(it.i32(0)) } ?: TextBlock.read(recs) ?: return emptyList()
        if (block.numbering.isEmpty()) pp9(sp.child(Escher.CLIENT_DATA))?.let { block = block.withNumbering(it) }
        if (block.text.isEmpty()) return emptyList()
        if (block.fields.isEmpty() && block.text == "*") {
            val f = when (placeholderOf(sp)) {
                7 -> TextBlock.Field.Date
                8 -> TextBlock.Field.SlideNumber
                9 -> TextBlock.Field.Footer
                else -> null
            }
            if (f != null) block = block.withField(0, f)
        }
        val paras = PptText.paragraphs(block, styles, scheme, { bulletPictures.getOrNull(it) }) { field ->
            when (field) {
                TextBlock.Field.SlideNumber -> number.toString()
                TextBlock.Field.Date -> foot?.dateText
                TextBlock.Field.Footer -> foot?.footerText.orEmpty()
                TextBlock.Field.Header -> ""
            }
        }
        if (paras.all { it.inlines.isEmpty() }) return emptyList()
        val anchorType = p[0x0087] ?: 0
        val vAlign = when (anchorType) {
            1, 4 -> PosAlign.Center
            2, 5, 7, 9 -> PosAlign.Bottom
            else -> PosAlign.Top
        }
        val rotation = when (p[0x0088] ?: 0) {
            1, 3, 5 -> 90
            2 -> 270
            else -> 0
        }
        val noWrap = (p[0x0085] ?: 0) == 2
        val centered = anchorType in setOf(3, 4, 5, 8, 9)
        var w = box.width
        var dx = 0f
        if (noWrap || centered) {
            val natural = paras.maxOf { ParagraphMeasure.width(it) + it.style.indentLeft + max(0f, it.style.firstLine) } + 2f
            if (centered && natural < w) {
                dx = (w - natural) / 2
                w = natural
            } else if (noWrap && natural > w) {
                val align = paras.firstOrNull { it.inlines.isNotEmpty() }?.style?.align
                dx = when {
                    centered || align == Align.Center -> (w - natural) / 2
                    align == Align.Right -> w - natural
                    else -> 0f
                }
                w = natural
            }
        }
        val frame = TextFrame(paras, 0f, 0f, 0f, 0f, vAlign, rotation = rotation)
        val ops = frame.render(max(1f, w), max(1f, box.height))
        return listOf(Group(ops, Affine.translate(box.left + dx, box.top)))
    }

    companion object {
        /** Şema yoksa: beyaz zemin, siyah metin, gri gölge, siyah başlık, mavi dolgu, ana renkler. */
        val DEFAULT_SCHEME = intArrayOf(
            Argb.WHITE, Argb.BLACK, Argb.rgb(128, 128, 128), Argb.BLACK,
            Argb.rgb(0, 204, 153), Argb.rgb(51, 51, 204), Argb.rgb(204, 204, 255), Argb.rgb(178, 178, 178),
        )

        const val PROG_TAGS = 0x1388
        const val PROG_BINARY_TAG = 0x138A
        const val BINARY_TAG_DATA = 0x138B
        const val STYLE_TEXT_PROP9 = 0x0FAC
        const val DOC_INFO_LIST = 0x07D0
        const val BLIP_COLLECTION9 = 0x07F8
        const val BLIP_ENTITY9 = 0x07F9
        const val OUTLINE_TEXT_PROPS9 = 0x0FAE
        const val OUTLINE_TEXT_PROPS_HEADER = 0x0FAF

        /** Çizgi kapalı (arka plan şekli için). */
        val NO_LINE = EProps(mapOf(0x01FF to 0x00080000), emptyMap())

        /** Slayt yer tutucusu → ana slayttaki karşılıkları (öncelik sırasıyla). */
        val MASTER_OF: Map<Int, List<Int>> = mapOf(
            13 to listOf(1), 14 to listOf(2), 15 to listOf(3, 1), 16 to listOf(4, 2), 17 to listOf(1), 18 to listOf(2),
            19 to listOf(2), 20 to listOf(2), 21 to listOf(2), 22 to listOf(2), 23 to listOf(2), 24 to listOf(2),
            25 to listOf(2), 26 to listOf(2), 7 to listOf(7), 8 to listOf(8), 9 to listOf(9), 10 to listOf(10),
        )
    }
}
