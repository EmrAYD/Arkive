package com.eayd.arkive.doc.wordbin

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.escher.Blips
import com.eayd.arkive.doc.escher.EProps
import com.eayd.arkive.doc.escher.ERecord
import com.eayd.arkive.doc.escher.Escher
import com.eayd.arkive.doc.escher.EscherContext
import com.eayd.arkive.doc.escher.EscherShapes
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.AnchorInline
import com.eayd.arkive.doc.flow.Block
import com.eayd.arkive.doc.flow.BlockLayout
import com.eayd.arkive.doc.flow.Borders
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.BreakKind
import com.eayd.arkive.doc.flow.Cell
import com.eayd.arkive.doc.flow.CellBorders
import com.eayd.arkive.doc.flow.Columns
import com.eayd.arkive.doc.flow.FieldInline
import com.eayd.arkive.doc.flow.FieldKind
import com.eayd.arkive.doc.flow.FloatObject
import com.eayd.arkive.doc.flow.FlowDoc
import com.eayd.arkive.doc.flow.FrameSpec
import com.eayd.arkive.doc.flow.Frames
import com.eayd.arkive.doc.flow.HRel
import com.eayd.arkive.doc.flow.HeaderSet
import com.eayd.arkive.doc.flow.HeightRule
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.LabelSuffix
import com.eayd.arkive.doc.flow.LineRule
import com.eayd.arkive.doc.flow.LineSpacing
import com.eayd.arkive.doc.flow.ListLabel
import com.eayd.arkive.doc.flow.NoteRefInline
import com.eayd.arkive.doc.flow.NumberFormat
import com.eayd.arkive.doc.flow.NumberFormats
import com.eayd.arkive.doc.flow.ObjectInline
import com.eayd.arkive.doc.flow.PageContext
import com.eayd.arkive.doc.flow.PageSetup
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.flow.Row
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.Section
import com.eayd.arkive.doc.flow.SectionStart
import com.eayd.arkive.doc.flow.TabInline
import com.eayd.arkive.doc.flow.Table
import com.eayd.arkive.doc.flow.TextFrame
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.VMerge
import com.eayd.arkive.doc.flow.VRel
import com.eayd.arkive.doc.flow.Wrap
import com.eayd.arkive.doc.flow.WrapSide
import com.eayd.arkive.doc.flow.render
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.FontGeneric
import com.eayd.arkive.doc.font.SymbolFonts
import com.eayd.arkive.doc.ole.OleFile
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.wordml.Numbering
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import java.nio.charset.Charset
import kotlin.math.abs
import kotlin.math.max

/** Word 97-2003 (.doc) belgelerini akan belge modeline çevirir. */
object DocReader {

    /** [password] parolalı belge içindir; gerekiyorsa ya da yanlışsa [DocPasswordException] atılır. */
    fun read(ole: OleFile, password: String? = null): FlowDoc {
        var wd = ole.stream("WordDocument") ?: throw DocFormatException(Txt.docs.wordUnreadable)
        if (wd.size < 0x100) throw DocFormatException(Txt.docs.wordUnreadableCorrupt)
        val nFib = u16(wd, 2)
        val flags = u16(wd, 0x0A)
        val encrypted = flags and 0x0100 != 0
        val obfuscated = encrypted && (nFib < 0xC1 || flags and 0x8000 != 0)
        if (nFib < 0xC1) return legacy(if (obfuscated) WordCrypto.decryptXor(wd, null, null, password).wordDocument else wd)
        if (u16(wd, 0) != 0xA5EC) throw DocFormatException(Txt.docs.wordUnreadableCorrupt)
        var table = ole.stream(if (flags and 0x0200 != 0) "1Table" else "0Table") ?: throw DocFormatException(Txt.docs.wordNoTableStream)
        var data: ByteArray? = runCatching { ole.stream("Data") }.getOrNull()
        if (encrypted) {
            val clear = if (obfuscated) WordCrypto.decryptXor(wd, table, data, password) else WordCrypto.decrypt(wd, table, data, password)
            wd = clear.wordDocument
            table = clear.table
            data = clear.data
        }
        val file = DocFile(wd, table, data)
        return DocConverter(file).convert()
    }

    /** Word 6/95 ve OLE olmayan Word 1/2 dosyaları: yalnızca düz metin. Türkçe belgede Windows-1254. */
    fun legacy(wd: ByteArray): FlowDoc {
        if (wd.size < 0x20) throw DocFormatException(Txt.docs.wordOldVersion)
        val fcMin = i32(wd, 0x18)
        val fcMac = i32(wd, 0x1C)
        if (fcMin < 0 || fcMac <= fcMin || fcMac > wd.size) throw DocFormatException(Txt.docs.wordOldVersion)
        val charset = if (u16(wd, 6) == 0x041F) TURKISH else DocFile.CP1252
        return plain(String(wd, fcMin, fcMac - fcMin, charset), "doc")
    }

    /** Word 1/2 (Windows) dosyası mı. */
    fun isLegacy(bytes: ByteArray): Boolean = bytes.size >= 0x20 && u16(bytes, 0) in LEGACY_IDENTS

    private val LEGACY_IDENTS = setOf(0xA5DB, 0xA59B, 0xA59C)

    private val TURKISH: Charset by lazy { runCatching { Charset.forName("windows-1254") }.getOrDefault(DocFile.CP1252) }

    /**
     * Biçimsiz metinden A4 belge (okunamayan ayrıntılar için son çare). Alan kodları (0x13 ile 0x14 arası) atılır,
     * sonuçları kalır. [incomplete] belgede gösterilemeyen biçim olduğunu bildirir.
     */
    fun plain(text: String, format: String, incomplete: Boolean = true): FlowDoc {
        val face = FontBook.current.resolve("Times New Roman")
        val style = RunStyle(face, 12f)
        val sb = StringBuilder(text.length)
        var depth = 0
        for (c in text) {
            when (c) {
                '\u0013' -> depth++
                '\u0014', '\u0015' -> if (depth > 0) depth-- else Unit
                else -> if (depth == 0) sb.append(c)
            }
        }
        val blocks = sb.split('\r', '\u0007', '\n', '\u000C').map { line ->
            val clean = line.filter { it >= ' ' || it == '\t' }
            Paragraph(if (clean.isEmpty()) emptyList() else listOf(TextInline(clean, style)), ParaStyle(spaceAfter = 6f), style)
        }
        return FlowDoc(listOf(Section(PageSetup(595.3f, 841.9f, 72f, 72f, 72f, 72f), blocks)), format = format, incomplete = incomplete)
    }
}

internal class Fspa(val spid: Int, val left: Int, val top: Int, val right: Int, val bottom: Int, val flags: Int)

internal class DocConverter(private val f: DocFile) {
    private val text = f.text
    private val data = f.data
    var incomplete = false
    private var images = 0

    private val dop = f.fib.pair(Fib.DOP)?.let { (fc, lcb) -> if (fc + minOf(lcb, 12) <= f.table.size) f.table.copyOfRange(fc, fc + minOf(lcb, 64)) else null }
    private val defaultTab: Float = dop?.let { u16(it, 10).takeIf { v -> v in 36..14400 } }?.let { it / 20f } ?: 36f
    private val facingPages = dop?.let { u8(it, 0) and 1 != 0 } ?: false

    private val sedCps: IntArray
    private val seps: List<Sep>

    private val fieldStack = ArrayList<FieldState>()
    private val counters = HashMap<Int, IntArray>()
    private val startedLfo = HashSet<Long>()

    private val footRefs = TreeMapList(f.fib.pair(Fib.PLCF_FND_REF), 2)
    private val footTxt = cps(f.fib.pair(Fib.PLCF_FND_TXT))
    private val endRefs = TreeMapList(f.fib.pair(Fib.PLCF_END_REF), 2)
    private val endTxt = cps(f.fib.pair(Fib.PLCF_END_TXT))
    private val footnotes = LinkedHashMap<String, List<Block>>()
    private val endnotes = LinkedHashMap<String, List<Block>>()
    private var noteLabel: String? = null

    private val spaMain = spas(f.fib.pair(Fib.PLC_SPA_MOM))
    private val spaHdr = spas(f.fib.pair(Fib.PLC_SPA_HDR))
    private var bstore: List<ERecord> = emptyList()
    private var dgMain: ERecord? = null
    private var dgHeader: ERecord? = null
    private val txbx = textboxes(f.fib.pair(Fib.PLCF_TXBX_TXT), f.txbxStart)
    private val hdrTxbx = textboxes(f.fib.pair(Fib.PLCF_HDR_TXBX_TXT), f.hdrTxbxStart)
    private val blipCache = HashMap<Int, ImageRef?>()

    /** Şu an işlenen alt belge: anchor CP'lerini ve çizim kümesini seçer. */
    private var inHeader = false
    private var storyBase = 0
    private var contentWidth = 432f
    private var depth = 0

    init {
        val sed = f.fib.pair(Fib.PLCF_SED)
        val cpList = ArrayList<Int>()
        val sepList = ArrayList<Sep>()
        if (sed != null) {
            val (fc, lcb) = sed
            val n = (lcb - 4) / 16
            for (i in 0..n) cpList.add(i32(f.table, fc + 4 * i))
            for (i in 0 until n) {
                val sp = Sep()
                val fcSepx = i32(f.table, fc + 4 * (n + 1) + 12 * i + 2)
                if (fcSepx >= 0 && fcSepx + 2 <= f.wd.size) {
                    val cb = u16(f.wd, fcSepx)
                    if (fcSepx + 2 + cb <= f.wd.size) sp.apply(f.wd.copyOfRange(fcSepx + 2, fcSepx + 2 + cb))
                }
                sepList.add(sp)
            }
        }
        if (sepList.isEmpty()) { cpList.clear(); cpList.add(0); cpList.add(f.mainEnd); sepList.add(Sep()) }
        sedCps = cpList.toIntArray()
        seps = sepList
        readDrawings()
    }

    private class FieldState(val chp: Chp) {
        val code = StringBuilder()
        var separated = false
        var kind: FieldKind? = null
        var format: NumberFormat? = null
        var link: String? = null
        var checkbox = false
    }

    /** CP dizisi ve her girdinin [size] baytlık verisi. */
    private inner class TreeMapList(plc: Pair<Int, Int>?, size: Int) {
        val cps: IntArray
        val values: IntArray

        init {
            if (plc == null) { cps = IntArray(0); values = IntArray(0) } else {
                val (fc, lcb) = plc
                val n = ((lcb - 4) / (4 + size)).coerceAtLeast(0)
                cps = IntArray(n) { i32(f.table, fc + 4 * it) }
                values = IntArray(n) { u16(f.table, fc + 4 * (n + 1) + size * it) }
            }
        }

        fun indexOf(cp: Int): Int = cps.indexOf(cp)
    }

    private fun cps(plc: Pair<Int, Int>?): IntArray {
        plc ?: return IntArray(0)
        val (fc, lcb) = plc
        val n = lcb / 4
        return IntArray(n) { i32(f.table, fc + 4 * it) }
    }

    private fun spas(plc: Pair<Int, Int>?): Map<Int, Fspa> {
        plc ?: return emptyMap()
        val (fc, lcb) = plc
        val n = ((lcb - 4) / 30).coerceAtLeast(0)
        val out = HashMap<Int, Fspa>()
        for (i in 0 until n) {
            val cp = i32(f.table, fc + 4 * i)
            val o = fc + 4 * (n + 1) + 26 * i
            if (o + 26 > f.table.size) break
            out[cp] = Fspa(i32(f.table, o), i32(f.table, o + 4), i32(f.table, o + 8), i32(f.table, o + 12), i32(f.table, o + 16), u16(f.table, o + 20))
        }
        return out
    }

    /** Metin kutusu öyküleri: şekil kimliği → (başlangıç, bitiş) CP; ayrıca sıra numarasıyla. */
    private class Textboxes(val byId: Map<Int, IntRange>, val byIndex: List<IntRange>)

    private fun textboxes(plc: Pair<Int, Int>?, base: Int): Textboxes {
        plc ?: return Textboxes(emptyMap(), emptyList())
        val (fc, lcb) = plc
        val n = ((lcb - 4) / 26).coerceAtLeast(0)
        val byId = HashMap<Int, IntRange>()
        val byIndex = ArrayList<IntRange>()
        for (i in 0 until n) {
            val s = i32(f.table, fc + 4 * i)
            val e = i32(f.table, fc + 4 * (i + 1))
            val o = fc + 4 * (n + 1) + 22 * i
            val range = (base + s) until (base + e)
            byIndex.add(range)
            if (o + 22 <= f.table.size && u16(f.table, o + 8) == 0) byId[i32(f.table, o + 14)] = range
        }
        return Textboxes(byId, byIndex)
    }

    private fun readDrawings() {
        val (fc, lcb) = f.fib.pair(Fib.DGG_INFO) ?: return
        val end = minOf(fc + lcb, f.table.size)
        val dgg = Escher.record(f.table, fc, end) ?: return
        bstore = dgg.child(Escher.BSTORE_CONTAINER)?.childrenOf(Escher.FBSE).orEmpty()
        var pos = dgg.end
        while (pos + 9 <= end) {
            val label = u8(f.table, pos)
            val dg = Escher.record(f.table, pos + 1, end) ?: break
            if (label == 0 && dgMain == null) dgMain = dg
            if (label == 1 && dgHeader == null) dgHeader = dg
            if (dg.end <= pos) break
            pos = dg.end
        }
    }

    private fun blip(pib: Int): ImageRef? = blipCache.getOrPut(pib) {
        val fbse = bstore.getOrNull(pib - 1) ?: return@getOrPut null
        Blips.fromFbse(fbse, f.wd)
    }

    fun convert(): FlowDoc {
        val sections = ArrayList<Section>()
        val inherited = arrayOfNulls<List<Block>>(6)
        for (i in seps.indices) {
            val from = sedCps[i].coerceIn(0, f.mainEnd)
            val to = sedCps.getOrElse(i + 1) { f.mainEnd }.coerceIn(from, f.mainEnd)
            storyBase = 0
            inHeader = false
            val sep = seps[i]
            contentWidth = ((if (sep.landscape && sep.width < sep.height) sep.height else sep.width) - sep.left - sep.right - sep.gutter).coerceAtLeast(720) / 20f
            val blocks = story(from, to)
            val hdr = headerStories(i)
            for (k in 0 until 6) if (hdr[k] != null) inherited[k] = hdr[k]
            sections.add(section(sep, blocks, inherited))
            if (sections.size > 2000) break
        }
        return FlowDoc(
            sections = sections,
            footnotes = footnotes,
            endnotes = endnotes,
            evenAndOddHeaders = facingPages,
            format = "doc",
            incomplete = incomplete,
            imageCount = images,
        )
    }

    private fun section(sep: Sep, blocks: List<Block>, h: Array<List<Block>?>): Section {
        var w = sep.width / 20f
        var ht = sep.height / 20f
        if (sep.landscape && w < ht) { val t = w; w = ht; ht = t }
        val borders = sep.borders.takeIf { b -> b.any { it != null } }?.let { Borders(it[0], it[2], it[1], it[3]) }
        val setup = PageSetup(
            width = w, height = ht,
            marginTop = abs(sep.top) / 20f, marginBottom = abs(sep.bottom) / 20f,
            marginLeft = sep.left / 20f, marginRight = sep.right / 20f,
            header = sep.header / 20f, footer = sep.footer / 20f, gutter = sep.gutter / 20f,
            columns = Columns(sep.cols.coerceIn(1, 12), sep.colSpace / 20f, sep.colLine),
            borders = borders, bordersFromText = sep.borderFromText,
        )
        val start = when (sep.bkc) { 0 -> SectionStart.Continuous; 1 -> SectionStart.NextColumn; 3 -> SectionStart.EvenPage; 4 -> SectionStart.OddPage; else -> SectionStart.NextPage }
        val fmt = when (sep.nfcPgn) { 1 -> NumberFormat.UpperRoman; 2 -> NumberFormat.LowerRoman; 3 -> NumberFormat.UpperLetter; 4 -> NumberFormat.LowerLetter; 48 -> NumberFormat.NumberInDash; else -> NumberFormat.Decimal }
        return Section(
            setup, blocks,
            HeaderSet(h[1], h[4], h[0]), HeaderSet(h[3], h[5], h[2]),
            sep.titlePage, start, if (sep.pgnRestart) sep.pgnStart ?: 1 else null, fmt,
        )
    }

    /** Bölümün altı üst/alt bilgi öyküsü: çift üst, tek üst, çift alt, tek alt, ilk üst, ilk alt. Boşsa null. */
    private fun headerStories(index: Int): Array<List<Block>?> {
        val out = arrayOfNulls<List<Block>>(6)
        val (fc, lcb) = f.fib.pair(Fib.PLCF_HDD) ?: return out
        val n = lcb / 4
        val base = f.hddStart
        for (k in 0 until 6) {
            val i = 6 + index * 6 + k
            if (i + 1 >= n) break
            val s = i32(f.table, fc + 4 * i)
            val e = i32(f.table, fc + 4 * (i + 1))
            if (e <= s) continue
            inHeader = true
            storyBase = base
            val savedFields = ArrayList(fieldStack)
            fieldStack.clear()
            val blocks = story(base + s, minOf(base + e, f.atnStart))
            fieldStack.clear()
            fieldStack.addAll(savedFields)
            inHeader = false
            storyBase = 0
            out[k] = trimGuard(blocks)
        }
        return out
    }

    /** Öykünün sonundaki boş koruma paragrafı. */
    private fun trimGuard(blocks: List<Block>): List<Block> {
        if (blocks.size > 1) {
            val last = blocks.last()
            if (last is Paragraph && last.inlines.isEmpty() && last.label == null) return blocks.subList(0, blocks.size - 1)
        }
        return blocks
    }

    private class TableBuilder {
        val rows = ArrayList<Pair<List<List<Block>>, Tap?>>()
        var cells = ArrayList<List<Block>>()
        var cell = ArrayList<Block>()
    }

    /** [from]..[to] CP aralığındaki bloklar. */
    private fun story(from: Int, to: Int): List<Block> {
        if (depth > 3) return emptyList()
        depth++
        try {
            val out = ArrayList<Block>()
            val stack = ArrayList<TableBuilder>()
            fun target(): MutableList<Block> = stack.lastOrNull()?.cell ?: out
            fun closeTable() {
                val tb = stack.removeAt(stack.size - 1)
                if (tb.cell.isNotEmpty()) { tb.cells.add(tb.cell); tb.cell = ArrayList() }
                if (tb.cells.isNotEmpty()) { tb.rows.add(tb.cells to null); tb.cells = ArrayList() }
                if (tb.rows.isNotEmpty()) target().add(table(tb.rows))
            }
            var cp = from
            var guard = 0
            while (cp < to && guard++ < 2_000_000) {
                var e = cp
                while (e < to) {
                    val ch = text[e]
                    if (ch == '\r' || ch == '\u0007') break
                    if (ch == '\u000C' && isSectionEnd(e)) break
                    e++
                }
                val end = minOf(e, to - 1).coerceAtLeast(cp)
                val endChar = if (e < to) text[e] else '\r'
                val pap = papAt(end)
                val tableDepth = if (pap.inTable) max(1, pap.itap) else 0
                while (stack.size > tableDepth) closeTable()
                while (stack.size < tableDepth) stack.add(TableBuilder())
                val rowEnd = when {
                    tableDepth == 1 -> endChar == '\u0007' && pap.ttp
                    tableDepth > 1 -> pap.innerTtp
                    else -> false
                }
                if (rowEnd) {
                    val tb = stack.last()
                    if (tb.cell.isNotEmpty()) { tb.cells.add(tb.cell); tb.cell = ArrayList() }
                    tb.rows.add(tb.cells to pap.tap)
                    tb.cells = ArrayList()
                } else {
                    val para = paragraph(cp, e.coerceAtMost(to), pap, endChar)
                    target().addAll(para)
                    val cellEnd = when {
                        tableDepth == 1 -> endChar == '\u0007'
                        tableDepth > 1 -> pap.innerCell
                        else -> false
                    }
                    if (cellEnd) {
                        val tb = stack.last()
                        tb.cells.add(tb.cell)
                        tb.cell = ArrayList()
                    }
                }
                cp = e + 1
            }
            while (stack.isNotEmpty()) closeTable()
            return Frames.apply(out, contentWidth)
        } finally {
            depth--
        }
    }

    private fun isSectionEnd(cp: Int): Boolean {
        if (inHeader || cp >= f.mainEnd) return false
        return sedCps.binarySearch(cp + 1) >= 0
    }

    private val papCache = HashMap<PapKey, Pap>()
    private data class PapKey(val range: Any?, val piece: Any?)

    private fun styleChain(istd: Int): List<DocStyle> {
        val out = ArrayList<DocStyle>()
        var cur = istd
        var guard = 0
        while (cur in f.styles.indices && guard++ < 30) {
            val s = f.styles[cur] ?: break
            out.add(s)
            if (s.basedOn == 0x0FFF || s.basedOn == cur) break
            cur = s.basedOn
        }
        out.reverse()
        return out
    }

    private fun papAt(cp: Int): Pap {
        val range = f.rangeAt(f.pap, cp)
        val piece = f.pieceSprms(cp)
        return papCache.getOrPut(PapKey(range, piece)) {
            val istd = range?.istd ?: 0
            val first = Pap()
            for (s in styleChain(istd)) Pap.apply(first, s.pap, data)
            first.istd = istd
            range?.let { Pap.apply(first, it.grpprl, data) }
            piece?.let { Pap.apply(first, it, data) }
            val level = levelOf(first)
            if (level == null) first else {
                val p = Pap()
                for (s in styleChain(istd)) Pap.apply(p, s.pap, data)
                Pap.apply(p, level.papx, data)
                p.istd = istd
                range?.let { Pap.apply(p, it.grpprl, data) }
                piece?.let { Pap.apply(p, it, data) }
                p.tap = first.tap
                p
            }
        }
    }

    private val chpCache = HashMap<Triple<Any?, Int, Any?>, Chp>()

    private fun baseChp(): Chp = Chp().also { it.ftc = f.defaultFtc }

    private fun chpAt(cp: Int, paraIstd: Int): Chp {
        val range = f.rangeAt(f.chp, cp)
        val piece = f.pieceSprms(cp)
        return chpCache.getOrPut(Triple(range, paraIstd, piece)) {
            val c = baseChp()
            for (s in styleChain(paraIstd)) Chp.apply(c, s.chp, data)
            val direct = range?.grpprl
            if (direct != null) {
                var charStyle = -1
                DocFile.forEachSprm(direct) { sprm, o, _ -> if (sprm == 0x4A30) charStyle = u16(direct, o) }
                if (charStyle > 0) for (s in styleChain(charStyle)) Chp.apply(c, s.chp, data)
                Chp.apply(c, direct, data)
            }
            piece?.let { Chp.apply(c, it, data) }
            c
        }
    }

    private val styleCache = HashMap<Pair<Chp, String?>, RunStyle>()

    private fun fontName(ftc: Int): String? = f.fonts.getOrNull(ftc)?.name

    private fun runStyle(c: Chp, link: String?, background: Int?): RunStyle = styleCache.getOrPut(c to link) {
        val font = f.fonts.getOrNull(c.ftc)
        val generic = when (font?.family) { 1 -> FontGeneric.Serif; 3 -> FontGeneric.Mono; 2 -> FontGeneric.Sans; else -> null }
        val face = FontBook.current.resolve(font?.name ?: "Times New Roman", c.bold, c.italic, generic)
        val bg = c.highlight ?: c.shading ?: background
        val color = c.color ?: if (link != null) Argb.rgb(5, 99, 193) else if (bg != null && isDark(bg)) Argb.WHITE else Argb.BLACK
        RunStyle(
            font = face,
            size = c.hps / 2f,
            color = color,
            underline = c.underlineStyle(),
            strike = c.strike,
            doubleStrike = c.dstrike,
            highlight = c.highlight ?: c.shading,
            vertAlign = c.vertAlign(),
            caps = c.caps,
            smallCaps = c.smallCaps,
            spacing = c.spacing / 20f,
            scale = c.scale / 100f,
            raise = c.position / 2f,
            hidden = c.vanish,
            link = link,
            shadow = c.shadow || c.emboss || c.imprint,
            outline = c.outline,
        )
    }

    private fun isDark(c: Int): Boolean = (Argb.red(c) * 76 + Argb.green(c) * 151 + Argb.blue(c) * 29) / 256 < 150

    private fun paragraph(start: Int, endIndex: Int, pap: Pap, endChar: Char): List<Block> {
        val inlines = ArrayList<Inline>()
        val end = minOf(endIndex, text.length)
        runs(start, end, pap, inlines)
        val markChp = chpAt(minOf(end, text.length - 1).coerceAtLeast(0), pap.istd)
        val mark = runStyle(markChp, null, pap.shading)
        val label = label(pap, markChp)
        val style = paraStyle(pap)
        val out = ArrayList<Block>()
        val para = Paragraph(inlines, style, mark, label, if (pap.framed && !pap.inTable) frameOf(pap) else null)
        if ((markChp.vanish || markChp.deleted) && inlines.all { it is TextInline && it.style.hidden } && label == null && endChar != '\u0007') return out
        out.add(para)
        return out
    }

    private fun frameOf(p: Pap): FrameSpec {
        val horz = (p.pc shr 6) and 3
        val vert = (p.pc shr 4) and 3
        val hAlign = when (p.dxaAbs) { -4 -> PosAlign.Center; -8 -> PosAlign.Right; -12 -> PosAlign.Inside; -16 -> PosAlign.Outside; else -> PosAlign.None }
        val vAlign = when (p.dyaAbs) { -4 -> PosAlign.Top; -8 -> PosAlign.Center; -12 -> PosAlign.Bottom; -16 -> PosAlign.Inside; -20 -> PosAlign.Outside; else -> PosAlign.None }
        val h = (p.heightAbs and 0x7FFF) / 20f
        return FrameSpec(
            hRel = when (horz) { 1 -> HRel.Margin; 2 -> HRel.Page; else -> HRel.Column },
            hAlign = hAlign, x = if (hAlign == PosAlign.None) p.dxaAbs / 20f else 0f,
            vRel = when (vert) { 0 -> VRel.Margin; 1 -> VRel.Page; else -> VRel.Paragraph },
            vAlign = vAlign, y = if (vAlign == PosAlign.None) p.dyaAbs / 20f else 0f,
            width = p.dxaWidth / 20f, height = h, exactHeight = h > 0f && p.heightAbs and 0x8000 == 0,
            wrap = when (p.wr) { 1 -> Wrap.TopBottom; 3 -> Wrap.None; 4 -> Wrap.Tight; 5 -> Wrap.Through; else -> Wrap.Square },
            hSpace = p.dxaFromText / 20f, vSpace = p.dyaFromText / 20f,
        )
    }

    private fun paraStyle(p: Pap): ParaStyle {
        val st = f.styles.getOrNull(p.istd)
        val sti = st?.sti ?: 0
        val outline = when {
            p.outline in 0..8 -> p.outline + 1
            sti in 1..9 -> sti
            else -> 0
        }
        val line = when {
            p.lineMult -> LineSpacing(LineRule.Auto, (p.lineValue / 240f).coerceIn(0.25f, 10f))
            p.lineValue < 0 -> LineSpacing(LineRule.Exact, -p.lineValue / 20f)
            p.lineValue > 0 -> LineSpacing(LineRule.AtLeast, p.lineValue / 20f)
            else -> LineSpacing()
        }
        val borders = Borders(p.borderTop, p.borderBottom, p.borderLeft, p.borderRight, p.borderBetween).takeIf { !it.isEmpty }
        return ParaStyle(
            align = when (p.jc) { 1 -> Align.Center; 2 -> Align.Right; 3 -> Align.Justify; 4 -> Align.Distribute; else -> Align.Left },
            indentLeft = p.left / 20f,
            indentRight = p.right / 20f,
            firstLine = p.firstLine / 20f,
            spaceBefore = if (p.beforeAuto) 14f else p.before / 20f,
            spaceAfter = if (p.afterAuto) 14f else p.after / 20f,
            line = line,
            keepNext = p.keepNext,
            keepLines = p.keep,
            pageBreakBefore = p.pageBreakBefore,
            widowControl = p.widowControl,
            tabs = p.tabs.values.toList(),
            borders = borders,
            shading = p.shading,
            contextualSpacing = p.contextual,
            styleId = p.istd.toString(),
            outline = outline,
            rtl = p.bidi,
            defaultTab = defaultTab,
            autoBefore = p.beforeAuto,
            autoAfter = p.afterAuto,
        )
    }

    private fun levelOf(p: Pap): DocLevel? {
        if (p.ilfo <= 0 || p.ilfo > f.lfos.size) return null
        val lfo = f.lfos[p.ilfo - 1]
        lfo.levels[p.ilvl]?.let { return it }
        val list = f.lists[lfo.lsid] ?: return null
        return list.levels.getOrNull(minOf(p.ilvl, list.levels.size - 1))
    }

    private fun label(p: Pap, mark: Chp): ListLabel? {
        if (p.ilfo <= 0 || p.ilfo > f.lfos.size) return null
        val lfo = f.lfos[p.ilfo - 1]
        val list = f.lists[lfo.lsid] ?: return null
        val levels = list.levels
        if (levels.isEmpty()) return null
        val ilvl = minOf(p.ilvl, levels.size - 1)
        val level = lfo.levels[ilvl] ?: levels[ilvl]
        val c = counters.getOrPut(lfo.lsid) { IntArray(9) { Int.MIN_VALUE } }
        val key = (p.ilfo.toLong() shl 8) or ilvl.toLong()
        if (startedLfo.add(key)) lfo.startAt[ilvl]?.let { c[ilvl] = it - 1 }
        c[ilvl] = if (c[ilvl] == Int.MIN_VALUE) level.start else c[ilvl] + 1
        for (l in ilvl + 1 until 9) c[l] = Int.MIN_VALUE
        if (level.nfc == 0xFF && level.text.none { it.code > 8 }) return null
        val sb = StringBuilder()
        for (ch in level.text) {
            if (ch.code in 0..8) {
                val li = ch.code
                val lv = lfo.levels[li] ?: levels.getOrNull(li)
                val value = if (c[li] == Int.MIN_VALUE) (lv?.start ?: 1) else c[li]
                val nfc = if (level.legal && li < ilvl) 0 else lv?.nfc ?: 0
                sb.append(Numbering.format(value, nfcName(nfc)))
            } else sb.append(ch)
        }
        val lc = mark.copy()
        lc.underline = 0
        lc.highlight = null
        lc.shading = null
        Chp.apply(lc, level.chpx, data)
        val name = fontName(lc.ftc)
        val textOut = if (level.nfc == 23 || SymbolFonts.isSymbolFont(name) || f.fonts.getOrNull(lc.ftc)?.charset == 2) SymbolFonts.map(name, sb.toString()) else sb.toString()
        if (textOut.isEmpty() && level.follow == 2) return null
        val style = runStyle(lc, null, null)
        val suffix = when (level.follow) { 1 -> LabelSuffix.Space; 2 -> LabelSuffix.Nothing; else -> LabelSuffix.Tab }
        val align = when (level.jc) { 1 -> Align.Center; 2 -> Align.Right; else -> Align.Left }
        return ListLabel(textOut, style, suffix, align)
    }

    private fun nfcName(nfc: Int): String = NumberFormats.nfcName(nfc)

    /** Şeklin dolgu ya da çizgi biçimi açıkça verilmiş mi (resimsiz satır içi şekiller yalnızca o zaman çizilir). */
    private val SHAPE_LOOK_PROPS = intArrayOf(0x0180, 0x0181, 0x01BF, 0x01C0, 0x01CB, 0x01FF, 0x0186)

    private fun display(): Boolean = fieldStack.all { it.separated }

    private fun currentLink(): String? = fieldStack.lastOrNull { it.separated && it.link != null }?.link

    private fun runs(start: Int, end: Int, pap: Pap, out: MutableList<Inline>) {
        val sb = StringBuilder()
        var runChp: Chp? = null
        var runLink: String? = null
        fun flush() {
            val c = runChp
            if (sb.isNotEmpty() && c != null) {
                val st = runStyle(c, runLink, pap.shading)
                val name = fontName(c.ftc)
                val s = if (SymbolFonts.isSymbolFont(name) || f.fonts.getOrNull(c.ftc)?.charset == 2) SymbolFonts.map(name, sb.toString()) else sb.toString()
                val last = out.lastOrNull()
                if (last is TextInline && last.style == st) out[out.size - 1] = TextInline(last.text + s, st) else out.add(TextInline(s, st))
            }
            sb.setLength(0)
        }
        fun put(ch: Char, chp: Chp) {
            val link = currentLink()
            if (runChp == null || !(chp === runChp || chp.sameLook(runChp!!)) || link != runLink) { flush(); runChp = chp; runLink = link }
            sb.append(ch)
        }
        var i = start
        while (i < end) {
            val range = f.rangeAt(f.chp, i)
            val segEnd = minOf(end, range?.end ?: (f.nextStart(f.chp, i) ?: end)).coerceAtLeast(i + 1)
            val chp = chpAt(i, pap.istd)
            for (j in i until segEnd) {
                val ch = text[j]
                when (ch) {
                    '\u0013' -> {
                        flush()
                        val fs = FieldState(chp)
                        if (display() && chp.fData && data != null) fs.checkbox = checkbox(chp.picLoc)?.let { checked ->
                            out.add(TextInline(if (checked) "☒" else "☐", runStyle(chp, null, pap.shading)))
                            true
                        } ?: false
                        fieldStack.add(fs)
                    }
                    '\u0014' -> {
                        flush()
                        fieldStack.lastOrNull()?.let { fs ->
                            fs.separated = true
                            classify(fs)
                            val kind = fs.kind
                            if (kind != null && fieldStack.dropLast(1).all { it.separated }) {
                                out.add(FieldInline(kind, runStyle(chp, null, pap.shading), "1", fs.format))
                            }
                        }
                    }
                    '\u0015' -> {
                        flush()
                        val fs = fieldStack.removeLastOrNull()
                        if (fs != null && !fs.separated && display()) {
                            classify(fs)
                            fs.kind?.let { out.add(FieldInline(it, runStyle(fs.chp, null, pap.shading), "1", fs.format)) }
                        }
                    }
                    else -> {
                        val top = fieldStack.lastOrNull()
                        if (top != null && !top.separated) {
                            if (fieldStack.dropLast(1).all { it.separated }) top.code.append(ch)
                            continue
                        }
                        if (!display()) continue
                        if (top != null && (top.kind != null || top.checkbox)) continue
                        if (chp.vanish || chp.deleted) continue
                        when {
                            ch == '\u0001' -> { flush(); if (chp.fSpec) picture(chp, pap)?.let { out.add(it) } }
                            ch == '\u0002' -> { flush(); if (chp.fSpec) noteRef(j, chp, pap, out) else put(ch, chp) }
                            ch == '\u0008' -> { flush(); if (chp.fSpec) anchor(j)?.let { out.add(it) } }
                            ch == '\t' -> { flush(); out.add(TabInline(runStyle(chp, currentLink(), pap.shading))) }
                            ch == '\u000B' -> { flush(); out.add(BreakInline(BreakKind.Line, runStyle(chp, null, pap.shading))) }
                            ch == '\u000C' -> { flush(); if (!inHeader) out.add(BreakInline(BreakKind.Page, runStyle(chp, null, pap.shading))) }
                            ch == '\u000E' -> { flush(); out.add(BreakInline(BreakKind.Column, runStyle(chp, null, pap.shading))) }
                            ch == '\u001E' -> put('‑', chp)
                            ch == '\u001F' -> Unit
                            ch == '(' && chp.symbolChar >= 0 -> {
                                flush()
                                val name = fontName(chp.symbolFtc)
                                val sym = SymbolFonts.map(name, chp.symbolChar.toChar().toString())
                                val st = runStyle(chp, currentLink(), pap.shading)
                                val face = if (SymbolFonts.isSymbolFont(name)) st.font else FontBook.current.resolve(name, chp.bold, chp.italic)
                                out.add(TextInline(sym, st.copy(font = face)))
                            }
                            ch < ' ' -> Unit
                            else -> put(ch, chp)
                        }
                    }
                }
            }
            i = segEnd
        }
        flush()
    }

    private fun classify(fs: FieldState) {
        val code = fs.code.toString().trim()
        val word = code.substringBefore(' ').uppercase()
        fs.kind = when (word) {
            "PAGE" -> FieldKind.Page
            "NUMPAGES" -> FieldKind.NumPages
            "SECTIONPAGES" -> FieldKind.SectionPages
            else -> null
        }
        if (fs.kind != null) {
            val fmt = RX_DOCREADER_4.find(code)?.groupValues?.get(1)?.lowercase()
            fs.format = when (fmt) {
                "roman" -> if (RX_DOCREADER_1.containsMatchIn(code)) NumberFormat.UpperRoman else NumberFormat.LowerRoman
                "alphabetic" -> if (RX_DOCREADER_2.containsMatchIn(code)) NumberFormat.UpperLetter else NumberFormat.LowerLetter
                else -> null
            }
        }
        if (word == "HYPERLINK" && !code.contains("\\l")) {
            val url = RX_DOCREADER_5.find(code)?.groupValues?.get(1)
                ?: RX_DOCREADER_3.find(code)?.groupValues?.get(1)
            fs.link = url?.takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("mailto:") }
        }
    }

    /** Form alanı onay kutusu (FFData): işaretli mi; onay kutusu değilse null. */
    private fun checkbox(loc: Int): Boolean? {
        val d = data ?: return null
        if (loc < 0 || loc + 10 > d.size) return null
        val bits = u16(d, loc + 4)
        if (bits and 3 != 1) return null
        val res = (bits shr 2) and 0x1F
        var q = loc + 10
        val cch = u16(d, q)
        q += 2 + cch * 2 + 2
        val def = if (q + 2 <= d.size) u16(d, q) else 0
        return if (res == 25) def != 0 else res == 1
    }

    private fun noteRef(cp: Int, chp: Chp, pap: Pap, out: MutableList<Inline>) {
        val st = runStyle(chp, null, pap.shading)
        noteLabel?.let { out.add(TextInline(it, st)); return }
        if (inHeader || cp >= f.mainEnd) return
        val fi = footRefs.indexOf(cp)
        if (fi >= 0) {
            val label = (fi + 1).toString()
            val id = "f$fi"
            if (!footnotes.containsKey(id)) footnotes[id] = noteBlocks(f.ftnStart, footTxt, fi, label)
            out.add(NoteRefInline(id, label, st))
            return
        }
        val ei = endRefs.indexOf(cp)
        if (ei >= 0) {
            val label = PageContext.roman(ei + 1).lowercase()
            val id = "e$ei"
            if (!endnotes.containsKey(id)) endnotes[id] = noteBlocks(f.ednStart, endTxt, ei, label)
            out.add(NoteRefInline(id, label, st, endnote = true))
        }
    }

    private fun noteBlocks(base: Int, cps: IntArray, i: Int, label: String): List<Block> {
        if (i + 1 >= cps.size) return emptyList()
        val s = base + cps[i]
        val e = base + cps[i + 1]
        if (e <= s) return emptyList()
        val savedLabel = noteLabel
        val savedFields = ArrayList(fieldStack)
        fieldStack.clear()
        noteLabel = label
        try {
            return trimGuard(story(s, minOf(e, text.length)))
        } finally {
            noteLabel = savedLabel
            fieldStack.clear()
            fieldStack.addAll(savedFields)
        }
    }

    private fun picture(chp: Chp, pap: Pap): Inline? {
        images++
        val d = data ?: return null
        val loc = chp.picLoc
        if (loc < 0 || loc + 68 > d.size) return null
        val lcb = i32(d, loc)
        val cbHeader = u16(d, loc + 4)
        if (lcb < cbHeader || cbHeader < 68) return null
        val end = minOf(d.size.toLong(), loc.toLong() + lcb).toInt()
        val mm = u16(d, loc + 6)
        val dxaGoal = i16(d, loc + 0x1C)
        val dyaGoal = i16(d, loc + 0x1E)
        val mx = u16(d, loc + 0x20).takeIf { it > 0 } ?: 1000
        val my = u16(d, loc + 0x22).takeIf { it > 0 } ?: 1000
        val cl = i16(d, loc + 0x24)
        val ct = i16(d, loc + 0x26)
        val cr = i16(d, loc + 0x28)
        val cb = i16(d, loc + 0x2A)
        var from = loc + cbHeader
        var image: ImageRef? = null
        var props: EProps? = null
        var shape: ERecord? = null
        var wantsPicture = true
        if (mm == 0x64 || mm == 0x66) {
            if (mm == 0x66 && from < end) from += 1 + u8(d, from)
            val recs = Escher.records(d, from, end)
            val sp = recs.firstOrNull { it.type == Escher.SP_CONTAINER }
            shape = sp
            props = sp?.let { EProps.of(it) }
            val inlineBlips = recs.filter { it.type == Escher.FBSE }
            val explicitPib = props?.get(0x0104)
            wantsPicture = mm == 0x66 || explicitPib != null || inlineBlips.isNotEmpty()
            val pib = explicitPib ?: 1
            if (wantsPicture) {
                image = inlineBlips.getOrNull(pib - 1)?.let { Blips.fromFbse(it, null) }
                    ?: inlineBlips.firstNotNullOfOrNull { Blips.fromFbse(it, null) }
                    ?: if (pib > 0) blip(pib) else null
            }
        } else if (from < end) {
            image = ImageRef(d.copyOfRange(from, end))
        }
        val goalW = if (dxaGoal > 0) dxaGoal else 1440
        val goalH = if (dyaGoal > 0) dyaGoal else 1440
        val w = ((goalW - cl - cr) * mx / 1000f / 20f).coerceAtLeast(1f)
        val h = ((goalH - ct - cb) * my / 1000f / 20f).coerceAtLeast(1f)
        var crop: Box? = if (cl != 0 || ct != 0 || cr != 0 || cb != 0) Box(cl / goalW.toFloat(), ct / goalH.toFloat(), cr / goalW.toFloat(), cb / goalH.toFloat()) else null
        if (crop == null && props != null) {
            val t = props.fixed(0x0100) ?: 0f
            val b = props.fixed(0x0101) ?: 0f
            val l = props.fixed(0x0102) ?: 0f
            val r = props.fixed(0x0103) ?: 0f
            if (t != 0f || b != 0f || l != 0f || r != 0f) crop = Box(l, t, r, b)
        }
        val ops = ArrayList<Op>()
        val sp = shape
        val p = props
        when {
            image != null -> ops.add(ImageOp(image, Box(0f, 0f, w, h), crop))
            !wantsPicture && sp != null && p != null -> {
                if (SHAPE_LOOK_PROPS.any { p[it] != null }) ops.addAll(EscherShapes.draw(sp, Box(0f, 0f, w, h), EscherContext(blip = { blip(it) })))
                val txid = p[0x0080]
                if (txid != null) textFrame(EscherShapes.spid(sp), txid, p, if (inHeader) hdrTxbx else txbx)?.let { ops.addAll(it.render(w, h)) }
            }
            else -> ops.add(ShapeOp(PathData.rect(0f, 0f, w, h), null, Stroke(0.75f, Argb.rgb(170, 170, 170))))
        }
        val sides = intArrayOf(0x2C, 0x30, 0x34, 0x38).map { Brc.of80(d, loc + it) }
        sides[0]?.let { ops.add(ShapeOp(PathData.line(0f, it.width / 2, w, it.width / 2), null, Stroke(it.width, it.color))) }
        sides[1]?.let { ops.add(ShapeOp(PathData.line(it.width / 2, 0f, it.width / 2, h), null, Stroke(it.width, it.color))) }
        sides[2]?.let { ops.add(ShapeOp(PathData.line(0f, h - it.width / 2, w, h - it.width / 2), null, Stroke(it.width, it.color))) }
        sides[3]?.let { ops.add(ShapeOp(PathData.line(w - it.width / 2, 0f, w - it.width / 2, h), null, Stroke(it.width, it.color))) }
        if (image == null && wantsPicture) incomplete = true
        return ObjectInline(w, h, Group(ops), runStyle(chp, null, pap.shading))
    }

    private fun anchor(cp: Int): Inline? {
        val spa = (if (inHeader) spaHdr[cp - storyBase] else spaMain[cp]) ?: return null
        val dg = (if (inHeader) dgHeader else dgMain) ?: return null
        val shape = EscherShapes.find(dg, spa.spid) ?: return null
        val head = if (shape.type == Escher.SPGR_CONTAINER) shape.child(Escher.SP_CONTAINER) ?: return null else shape
        val p = EProps.of(head)
        val w = (spa.right - spa.left) / 20f
        val h = (spa.bottom - spa.top) / 20f
        if (w <= 0f && h <= 0f) return null
        images++
        val boxes = if (inHeader) hdrTxbx else txbx
        var frame: TextFrame? = null
        val single = shape.type == Escher.SP_CONTAINER
        val txid = p[0x0080]
        if (single && txid != null) {
            frame = textFrame(EscherShapes.spid(head), txid, p, boxes)
        }
        val ctx = EscherContext(
            blip = { blip(it) },
            text = if (single) null else { sp, props, box -> groupText(sp, props, box, boxes) },
        )
        val content = EscherShapes.draw(shape, Box(0f, 0f, w, h), ctx)
        val bx = (spa.flags shr 1) and 3
        val by = (spa.flags shr 3) and 3
        val wr = (spa.flags shr 5) and 0xF
        val wrk = (spa.flags shr 9) and 0xF
        val below = spa.flags and 0x4000 != 0
        var hRel = when (bx) { 1 -> HRel.Page; 2 -> HRel.Column; else -> HRel.Margin }
        var vRel = when (by) { 1 -> VRel.Page; 2 -> VRel.Paragraph; else -> VRel.Margin }
        var hAlign = PosAlign.None
        var vAlign = PosAlign.None
        p[0x038F]?.let { hAlign = when (it) { 1 -> PosAlign.Left; 2 -> PosAlign.Center; 3 -> PosAlign.Right; 4 -> PosAlign.Inside; 5 -> PosAlign.Outside; else -> PosAlign.None } }
        p[0x0391]?.let { vAlign = when (it) { 1 -> PosAlign.Top; 2 -> PosAlign.Center; 3 -> PosAlign.Bottom; 4 -> PosAlign.Inside; 5 -> PosAlign.Outside; else -> PosAlign.None } }
        if (hAlign != PosAlign.None) p[0x0390]?.let { hRel = when (it) { 0 -> HRel.Margin; 1 -> HRel.Page; 2 -> HRel.Column; 3 -> HRel.Character; else -> hRel } }
        if (vAlign != PosAlign.None) p[0x0392]?.let { vRel = when (it) { 0 -> VRel.Margin; 1 -> VRel.Page; 2 -> VRel.Paragraph; 3 -> VRel.Line; else -> vRel } }
        val wrap = when (wr) { 1 -> Wrap.TopBottom; 3 -> Wrap.None; 4 -> Wrap.Tight; 5 -> Wrap.Through; else -> Wrap.Square }
        val side = when (wrk) { 1 -> WrapSide.Left; 2 -> WrapSide.Right; 3 -> WrapSide.Largest; else -> WrapSide.Both }
        return AnchorInline(
            FloatObject(
                width = w, height = h, content = Group(content), text = frame,
                hRel = hRel, hAlign = hAlign, x = spa.left / 20f,
                vRel = vRel, vAlign = vAlign, y = spa.top / 20f,
                wrap = wrap, wrapSide = side, behind = below,
                distLeft = (p[0x0384] ?: 114300) / 12700f, distTop = (p[0x0385] ?: 0) / 12700f,
                distRight = (p[0x0386] ?: 114300) / 12700f, distBottom = (p[0x0387] ?: 0) / 12700f,
            ),
        )
    }

    private fun storyOf(spid: Int, txid: Int, boxes: Textboxes): IntRange? =
        boxes.byId[spid] ?: boxes.byIndex.getOrNull((txid ushr 16) - 1)

    private fun textFrame(spid: Int, txid: Int, p: EProps, boxes: Textboxes): TextFrame? {
        val range = storyOf(spid, txid, boxes) ?: return null
        val blocks = boxBlocks(range)
        if (blocks.isEmpty()) return null
        val v = when (p[0x0087] ?: 0) { 1, 4, 7 -> PosAlign.Center; 2, 5, 8 -> PosAlign.Bottom; else -> PosAlign.Top }
        val flow = p[0x0088] ?: 0
        return TextFrame(
            blocks,
            insetLeft = (p[0x0081] ?: 91440) / 12700f, insetTop = (p[0x0082] ?: 45720) / 12700f,
            insetRight = (p[0x0083] ?: 91440) / 12700f, insetBottom = (p[0x0084] ?: 45720) / 12700f,
            vAlign = v,
            rotation = when (flow) { 1, 3, 5 -> 90; 2 -> 270; else -> 0 },
        )
    }

    private fun boxBlocks(range: IntRange): List<Block> {
        val savedHeader = inHeader
        val savedBase = storyBase
        val savedFields = ArrayList(fieldStack)
        fieldStack.clear()
        try {
            return trimGuard(story(range.first, minOf(range.last + 1, text.length)))
        } finally {
            inHeader = savedHeader
            storyBase = savedBase
            fieldStack.clear()
            fieldStack.addAll(savedFields)
        }
    }

    /** Grup içindeki metin kutusunun metni, kutuya çizilmiş halde. */
    private fun groupText(sp: ERecord, p: EProps, box: Box, boxes: Textboxes): List<Op> {
        val txid = p[0x0080] ?: return emptyList()
        val range = storyOf(EscherShapes.spid(sp), txid, boxes) ?: return emptyList()
        val blocks = boxBlocks(range)
        if (blocks.isEmpty()) return emptyList()
        val layout = BlockLayout.layout(blocks, max(1f, box.width))
        val ops = ArrayList<Op>()
        val dy = when (p[0x0087] ?: 0) { 1, 4, 7 -> (box.height - layout.height) / 2; 2, 5, 8 -> box.height - layout.height; else -> 0f }
        layout.draw(ops, box.left, box.top + dy, PageContext.NONE)
        return ops
    }

    private fun table(rows: List<Pair<List<List<Block>>, Tap?>>): Table {
        val snap = { v: Int -> Math.round(v / 10f) * 10 }
        val edges = java.util.TreeSet<Int>()
        for ((_, tap) in rows) {
            val c = tap?.centers
            if (c != null && c.size >= 2) c.forEach { edges.add(snap(it)) }
        }
        val xs = edges.toList()
        val firstTap = rows.firstNotNullOfOrNull { it.second }
        val outRows = ArrayList<Row>()
        for ((ri, pair) in rows.withIndex()) {
            val (cells, tap) = pair
            val centers = tap?.centers
            val outCells = ArrayList<Cell>()
            var gridBefore = 0
            if (centers != null && centers.isNotEmpty() && xs.isNotEmpty()) gridBefore = xs.indexOf(snap(centers[0])).coerceAtLeast(0)
            var k = 0
            while (k < cells.size) {
                val flags = tap?.tcFlags?.getOrElse(k) { 0 } ?: 0
                var last = k
                if (flags and 1 != 0) while (last + 1 < cells.size && (tap?.tcFlags?.getOrElse(last + 1) { 0 } ?: 0) and 2 != 0) last++
                val span = if (centers != null && last + 1 < centers.size && xs.size >= 2) {
                    val a = xs.indexOf(snap(centers[k]))
                    val z = xs.indexOf(snap(centers[last + 1]))
                    if (a >= 0 && z > a) z - a else last - k + 1
                } else last - k + 1
                val vm = tap?.vMerge?.getOrElse(k) { 0 } ?: 0
                val vMerge = when {
                    flags and 0x20 != 0 && flags and 0x40 == 0 -> VMerge.Continue
                    flags and 0x40 != 0 -> VMerge.Restart
                    vm == 1 -> VMerge.Continue
                    vm == 3 -> VMerge.Restart
                    else -> VMerge.None
                }
                val firstRow = ri == 0
                val lastRow = ri == rows.size - 1
                fun side(s: Int, edge: Boolean, outer: Int, inner: Int) =
                    if (tap == null) null
                    else if (tap.tcUnset.getOrNull(k)?.get(s) != false) tap.tableBorders[if (edge) outer else inner]
                    else tap.tcBorders.getOrNull(k)?.get(s)
                val borders = CellBorders(
                    top = side(0, firstRow, 0, 4),
                    left = side(1, k == 0, 1, 5),
                    bottom = side(2, lastRow, 2, 4),
                    right = side(3, last == cells.size - 1, 3, 5),
                )
                val va = tap?.vAlign?.getOrElse(k) { 0 } ?: 0
                val gap = (tap?.gapHalf ?: 108) / 20f
                val rotation = if (flags and 0x4 != 0 || flags and 0x8 != 0) (if (flags and 0x8 != 0) 270 else 90) else 0
                outCells.add(
                    Cell(
                        if (vMerge == VMerge.Continue) emptyList() else cells[k],
                        span.coerceAtLeast(1), vMerge, tap?.shades?.getOrNull(k), borders,
                        marginLeft = tap?.padLeft ?: gap, marginTop = tap?.padTop ?: 0f,
                        marginRight = tap?.padRight ?: gap, marginBottom = tap?.padBottom ?: 0f,
                        vAlign = when (va) { 1 -> PosAlign.Center; 2 -> PosAlign.Bottom; else -> PosAlign.Top },
                        rotation = rotation,
                    ),
                )
                k = last + 1
            }
            val rh = tap?.rowHeight ?: 0
            outRows.add(
                Row(
                    outCells, abs(rh) / 20f,
                    when { rh > 0 -> HeightRule.AtLeast; rh < 0 -> HeightRule.Exact; else -> HeightRule.Auto },
                    header = tap?.header == true, cantSplit = tap?.cantSplit == true, gridBefore = gridBefore,
                ),
            )
        }
        val grid = if (xs.size >= 2) FloatArray(xs.size - 1) { (xs[it + 1] - xs[it]) / 20f } else {
            val n = rows.maxOfOrNull { it.first.size } ?: 1
            FloatArray(n) { 432f / n }
        }
        val align = when (firstTap?.jc) { 1 -> Align.Center; 2 -> Align.Right; else -> Align.Left }
        val indent = if (align == Align.Left) (xs.firstOrNull() ?: 0) / 20f else 0f
        return Table(outRows, grid, align, indent)
    }
}

private val RX_DOCREADER_1 = Regex("\\\\\\*\\s*ROMAN")
private val RX_DOCREADER_2 = Regex("\\\\\\*\\s*ALPHABETIC")
private val RX_DOCREADER_3 = Regex("HYPERLINK\\s+(\\S+)", RegexOption.IGNORE_CASE)
private val RX_DOCREADER_4 = Regex("\\\\\\*\\s*(\\w+)")
private val RX_DOCREADER_5 = Regex("HYPERLINK\\s+\"([^\"]+)\"", RegexOption.IGNORE_CASE)
