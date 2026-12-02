package com.eayd.arkive.doc.rtf

import com.eayd.arkive.doc.escher.EProps
import com.eayd.arkive.doc.escher.EscherContext
import com.eayd.arkive.doc.escher.EscherShapes
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.AnchorInline
import com.eayd.arkive.doc.flow.Block
import com.eayd.arkive.doc.flow.BlockLayout
import com.eayd.arkive.doc.flow.BorderLine
import com.eayd.arkive.doc.flow.BorderStyle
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
import com.eayd.arkive.doc.flow.TabAlign
import com.eayd.arkive.doc.flow.TabInline
import com.eayd.arkive.doc.flow.TabStop
import com.eayd.arkive.doc.flow.Table
import com.eayd.arkive.doc.flow.TextFrame
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VMerge
import com.eayd.arkive.doc.flow.VRel
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.flow.Wrap
import com.eayd.arkive.doc.flow.WrapSide
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.FontGeneric
import com.eayd.arkive.doc.font.SymbolFonts
import com.eayd.arkive.doc.graphics.Dib
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageFormat
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.wordml.Numbering
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset
import kotlin.math.abs

/** RTF belgelerini akan belge modeline çevirir: biçim, stiller, listeler, tablolar, resimler, şekiller, notlar. */
object RtfReader {

    fun read(bytes: ByteArray): FlowDoc {
        if (bytes.size < 5 || !String(bytes, 0, 5, Charsets.ISO_8859_1).startsWith("{\\rt")) throw DocFormatException(Txt.docs.rtfNotRtf)
        return RtfParser(bytes).parse()
    }

    fun isRtf(bytes: ByteArray): Boolean = bytes.size >= 5 && String(bytes, 0, 5, Charsets.ISO_8859_1) == "{\\rtf"
}

private enum class Dest {
    Text, Skip, FontTable, ColorTable, StyleSheet, Pict, FieldInst, FieldResult, ListTable, ListOverride, PnText,
    Shape, ShapeProp, ShapeName, ShapeValue,
}

/** Karakter biçimi. */
private class RChp {
    var font = -1
    var size = 24
    var bold = false
    var italic = false
    var underline = Underline.None
    var strike = false
    var dstrike = false
    var caps = false
    var smallCaps = false
    var hidden = false
    var color = 0
    var highlight = 0
    var background = 0
    var vert = VertAlign.Baseline
    var raise = 0
    var spacing = 0
    var scale = 100
    var outline = false
    var shadow = false
    var deleted = false

    fun copy(): RChp = RChp().also {
        it.font = font; it.size = size; it.bold = bold; it.italic = italic; it.underline = underline; it.strike = strike
        it.dstrike = dstrike; it.caps = caps; it.smallCaps = smallCaps; it.hidden = hidden; it.color = color
        it.highlight = highlight; it.background = background; it.vert = vert; it.raise = raise; it.spacing = spacing
        it.scale = scale; it.outline = outline; it.shadow = shadow; it.deleted = deleted
    }
}

/** Kenarlık yapımı: tür, kalınlık, renk dizini, boşluk. */
private class RBorder {
    var style: BorderStyle? = BorderStyle.Single
    var width = 0
    var color = 0
    var space = 0
    var none = false
}

/** Paragraf biçimi. */
private class RPap {
    var align = Align.Left
    var li = 0
    var ri = 0
    var fi = 0
    var sb = 0
    var sa = 0
    var sbAuto = false
    var saAuto = false
    var sl = 0
    var slMult = false
    var keep = false
    var keepn = false
    var pagebb = false
    var widow = true
    var contextual = false
    var outline = 0
    var style = 0
    var tabs = ArrayList<TabStop>()
    var tabAlign = TabAlign.Left
    var tabLeader: Char? = null
    var borders = arrayOfNulls<RBorder>(5)
    var shading = 0
    var shadePct = 0
    var inTable = false
    var itap = 1
    var ls = 0
    var ilvl = 0
    var rtl = false
    var framed = false
    var posx = 0
    var posy = 0
    var absw = 0
    var absh = 0
    var phRel = HRel.Column
    var pvRel = VRel.Margin
    var xAlign = PosAlign.None
    var yAlign = PosAlign.None
    var frameWrap = Wrap.Square
    var dxfrtext = 0

    fun copy(): RPap = RPap().also {
        it.align = align; it.li = li; it.ri = ri; it.fi = fi; it.sb = sb; it.sa = sa; it.sbAuto = sbAuto; it.saAuto = saAuto
        it.sl = sl; it.slMult = slMult; it.keep = keep; it.keepn = keepn; it.pagebb = pagebb; it.widow = widow
        it.contextual = contextual; it.outline = outline; it.style = style; it.tabs = ArrayList(tabs)
        it.tabAlign = tabAlign; it.tabLeader = tabLeader; it.borders = borders.copyOf(); it.shading = shading
        it.shadePct = shadePct; it.inTable = inTable; it.itap = itap; it.ls = ls; it.ilvl = ilvl; it.rtl = rtl
        it.framed = framed; it.posx = posx; it.posy = posy; it.absw = absw; it.absh = absh; it.phRel = phRel
        it.pvRel = pvRel; it.xAlign = xAlign; it.yAlign = yAlign; it.frameWrap = frameWrap; it.dxfrtext = dxfrtext
    }
}

/** Tablo hücresi tanımı. */
private class RCellDef {
    var right = 0
    var vMerge = VMerge.None
    var hMergeFirst = false
    var hMerged = false
    val borders = arrayOfNulls<RBorder>(4)
    var shading = 0
    var shadePct = 0
    var vAlign = PosAlign.Top
    var rotation = 0
    var padL: Int? = null
    var padT: Int? = null
    var padR: Int? = null
    var padB: Int? = null
}

/** Tablo satırı tanımı. */
private class RRowDef {
    val cells = ArrayList<RCellDef>()
    var gap = 108
    var left = 0
    var align = Align.Left
    var height = 0
    var header = false
    var cantSplit = false
    var padL: Int? = null
    var padT: Int? = null
    var padR: Int? = null
    var padB: Int? = null
    val tableBorders = arrayOfNulls<RBorder>(6)
}

/** Metin akışı hedefi: gövde, üst/alt bilgi, not, metin kutusu. Paragrafları ve iç içe tabloları kurar. */
private class Sink {
    val blocks = ArrayList<Block>()
    val inlines = ArrayList<Inline>()
    val tables = ArrayList<TableBuild>()
    var pendingLabel: List<Inline>? = null
}

private class TableBuild {
    val rows = ArrayList<Pair<List<List<Block>>, RRowDef>>()
    var cells = ArrayList<List<Block>>()
    var cell = ArrayList<Block>()
}

private class RState(
    var dest: Dest,
    var chp: RChp,
    var pap: RPap,
    var uc: Int,
    var sink: Sink,
    var link: String?,
) {
    var groupKind: String? = null
    /** Alan sonucunun metni gösterilmez (sayfa numarası gibi alanlar kendileri çizilir). */
    var suppress = false
    fun copy(): RState = RState(dest, chp.copy(), pap.copy(), uc, sink, link).also { it.suppress = suppress }
}

private class RStyle(val chp: RChp, val pap: RPap, val name: String)

private class RLevel(
    var nfc: Int = 0,
    var start: Int = 1,
    var text: String = "",
    var follow: Int = 0,
    var li: Int? = null,
    var fi: Int? = null,
    var font: Int = -1,
    var legal: Boolean = false,
    var jc: Int = 0,
)

private class RList(val id: Int, val levels: MutableList<RLevel> = ArrayList())

private class RSectionProps {
    var width = 12240
    var height = 15840
    var left = 1800
    var right = 1800
    var top = 1440
    var bottom = 1440
    var header = 720
    var footer = 720
    var gutter = 0
    var cols = 1
    var colSpace = 720
    var colLine = false
    var titlePage = false
    var start = SectionStart.NextPage
    var pgnStart: Int? = null
    var pgnFormat = NumberFormat.Decimal
    var landscape = false
    val borders = arrayOfNulls<RBorder>(4)

    fun copy(): RSectionProps = RSectionProps().also {
        it.width = width; it.height = height; it.left = left; it.right = right; it.top = top; it.bottom = bottom
        it.header = header; it.footer = footer; it.gutter = gutter; it.cols = cols; it.colSpace = colSpace
        it.colLine = colLine; it.titlePage = titlePage; it.start = start; it.pgnStart = pgnStart
        it.pgnFormat = pgnFormat; it.landscape = landscape
    }
}

/** RTF ayrıştırıcı: tek geçişte belirteçleri okur, durum yığınıyla biçimi izler. */
private class RtfParser(private val b: ByteArray) {
    private var pos = 0
    private var state = RState(Dest.Text, RChp(), RPap(), 1, Sink(), null)
    private val stack = ArrayList<RState>()

    private val fonts = HashMap<Int, Triple<String, Int, FontGeneric?>>()
    private var fontNum = 0
    private var fontName = StringBuilder()
    private var fontCharset = 0
    private var fontGeneric: FontGeneric? = null
    private val colors = ArrayList<Int?>()
    private var cr = 0
    private var cg = 0
    private var cb = 0
    private var colorSet = false
    private val styles = HashMap<Int, RStyle>()
    private var styleNum = 0
    private var styleName = StringBuilder()
    private var defaultFont = 0
    private var docCharset: Charset = CP1252
    private var defaultTab = 720

    private val lists = HashMap<Int, RList>()
    private val overrides = HashMap<Int, Int>()
    private var listCur: RList? = null
    private var levelCur: RLevel? = null
    private var levelTextGroup = false
    private var overrideList = 0
    private var overrideLs = 0
    private val counters = HashMap<Int, IntArray>()

    private val docProps = RSectionProps()
    private var sect = docProps.copy()
    private val sections = ArrayList<Section>()
    private var headers = arrayOfNulls<List<Block>>(6)
    private var facing = false
    private val body = Sink()
    private var rowDef = RRowDef()
    private val nestedRowDefs = HashMap<Int, RRowDef>()
    private var cellDef = RCellDef()
    private var borderTarget: RBorder? = null

    private val footnotes = LinkedHashMap<String, List<Block>>()
    private val endnotes = LinkedHashMap<String, List<Block>>()
    private var footNo = 0
    private var endNo = 0
    private var noteLabel: String? = null

    private val fieldInst = StringBuilder()
    private val pictHex = ByteArrayOutputStream()
    private var pict = PictInfo()
    private var pendingBytes = ByteArrayOutputStream()
    private var images = 0
    private var incomplete = false

    private var shape: ShapeBuild? = null
    private val shapeStack = ArrayList<ShapeBuild?>()
    private val spName = StringBuilder()
    private val spValue = StringBuilder()

    private class PictInfo {
        var format: ImageFormat? = null
        var dib = false
        var w = 0
        var h = 0
        var wGoal = 0
        var hGoal = 0
        var scaleX = 100
        var scaleY = 100
        var cropL = 0
        var cropT = 0
        var cropR = 0
        var cropB = 0
        var binary: ByteArray? = null
    }

    private class ShapeBuild {
        var left = 0
        var top = 0
        var right = 0
        var bottom = 0
        var bx = HRel.Column
        var by = VRel.Paragraph
        var wr = 3
        var wrk = 0
        var below = false
        val props = HashMap<String, String>()
        var picture: ImageRef? = null
        var text: Sink? = null
        var inline = false
        var bxIgnore = false
        var byIgnore = false
        var group = false
        var parent: ShapeBuild? = null
        val children = ArrayList<ShapeBuild>()
    }

    init {
        state.sink = body
    }

    fun parse(): FlowDoc {
        var guard = 0
        while (pos < b.size && guard++ < 50_000_000) {
            val c = b[pos].toInt() and 0xFF
            when (c) {
                '{'.code -> { flushBytes(); pos++; open() }
                '}'.code -> { flushBytes(); pos++; close() }
                '\\'.code -> { pos++; control() }
                '\r'.code, '\n'.code -> pos++
                else -> { pos++; byteChar(c) }
            }
        }
        flushBytes()
        while (stack.isNotEmpty()) close()
        endParagraph(state, force = false)
        finishSection(last = true)
        return FlowDoc(
            sections = sections,
            footnotes = footnotes,
            endnotes = endnotes,
            evenAndOddHeaders = facing,
            format = "rtf",
            incomplete = incomplete,
            imageCount = images,
        )
    }

    private fun open() {
        stack.add(state)
        state = state.copy()
        state.groupKind = null
        shapeStack.add(shape)
    }

    private fun close() {
        if (stack.isEmpty()) return
        val ending = state
        when (ending.dest) {
            Dest.FontTable -> finishFont()
            Dest.StyleSheet -> finishStyle(ending)
            Dest.Pict -> finishPict(ending)
            Dest.ShapeName -> Unit
            Dest.ShapeValue -> Unit
            Dest.ShapeProp -> shape?.props?.set(spName.toString().trim(), spValue.toString().trim())
            else -> Unit
        }
        when (ending.groupKind) {
            "header", "headerr", "headerl", "headerf", "footer", "footerr", "footerl", "footerf" -> finishHeader(ending)
            "footnote" -> finishNote(ending, end = false)
            "endnote" -> finishNote(ending, end = true)
            "fldinst" -> classifyField()
            "listlevel" -> levelCur = null
            "list" -> { listCur?.let { lists[it.id] = it }; listCur = null }
            "listoverride" -> if (overrideLs != 0) overrides[overrideLs] = overrideList
            "leveltext" -> finishLevelText()
            "shp" -> finishShape(ending)
            "shptxt" -> endParagraph(ending, force = false)
            "pntext" -> stack.last().sink.pendingLabel = ending.sink.inlines.toList()
            "field" -> Unit
        }
        state = stack.removeAt(stack.size - 1)
        shape = shapeStack.removeAt(shapeStack.size - 1)
        if (ending.groupKind == "nesttableprops") Unit
    }

    private fun control() {
        if (pos >= b.size) return
        val c = b[pos].toInt() and 0xFF
        if (!isLetter(c)) {
            pos++
            when (c.toChar()) {
                '\'' -> {
                    val v = hex(pos, 2)
                    pos += 2
                    if (v >= 0) hexByte(v)
                }
                '\\', '{', '}' -> { flushBytes(); text(c.toChar().toString()) }
                '~' -> { flushBytes(); text(" ") }
                '-' -> Unit
                '_' -> { flushBytes(); text("‑") }
                '*' -> starPending = true
                '\r', '\n' -> { flushBytes(); par() }
                '\t' -> { flushBytes(); tab() }
            }
            return
        }
        val start = pos
        while (pos < b.size && isLetter(b[pos].toInt() and 0xFF)) pos++
        val word = String(b, start, pos - start, Charsets.ISO_8859_1)
        var param: Int? = null
        if (pos < b.size && (b[pos] == '-'.code.toByte() || isDigit(b[pos].toInt()))) {
            val neg = b[pos] == '-'.code.toByte()
            if (neg) pos++
            var v = 0L
            var digits = 0
            while (pos < b.size && isDigit(b[pos].toInt()) && digits < 10) { v = v * 10 + (b[pos] - '0'.code.toByte()); pos++; digits++ }
            param = (if (neg) -v else v).coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt()
        }
        if (pos < b.size && b[pos] == ' '.code.toByte()) pos++
        if (word != "u" && word != "uc") flushBytes()
        word(word, param)
    }

    private fun isLetter(c: Int) = c in 'a'.code..'z'.code || c in 'A'.code..'Z'.code
    private fun isDigit(c: Int) = c in '0'.code..'9'.code

    private fun hex(at: Int, n: Int): Int {
        var v = 0
        for (i in 0 until n) {
            if (at + i >= b.size) return -1
            val d = Character.digit((b[at + i].toInt() and 0xFF).toChar(), 16)
            if (d < 0) return -1
            v = v * 16 + d
        }
        return v
    }

    private var skipChars = 0

    private fun byteChar(c: Int) {
        when (state.dest) {
            Dest.Pict -> {
                val d = Character.digit(c.toChar(), 16)
                if (d >= 0) hexNibble(d)
                return
            }
            else -> Unit
        }
        if (skipChars > 0) { skipChars--; return }
        if (levelTextGroup) { levelText.append(c.toChar()); return }
        if (c == ';'.code) {
            when (state.dest) {
                Dest.FontTable -> { finishFont(); return }
                Dest.ColorTable -> { colors.add(if (colorSet) Argb.rgb(cr, cg, cb) else null); cr = 0; cg = 0; cb = 0; colorSet = false; return }
                else -> Unit
            }
        }
        if (c == '\t'.code) { flushBytes(); tab(); return }
        pendingBytes.write(c)
    }

    private fun hexByte(v: Int) {
        if (state.dest == Dest.Pict) return
        if (skipChars > 0) { skipChars--; return }
        if (levelTextGroup) { levelText.append(if (v < 9) v.toChar() else String(byteArrayOf(v.toByte()), docCharset).firstOrNull() ?: '?'); return }
        pendingBytes.write(v)
    }

    private var nibble = -1

    private fun hexNibble(d: Int) {
        if (nibble < 0) nibble = d else { pictHex.write(nibble * 16 + d); nibble = -1 }
    }

    /** Biriken 8 bitlik baytları geçerli fontun kod sayfasıyla metne çevirir. */
    private fun flushBytes() {
        if (pendingBytes.size() == 0) return
        val bytes = pendingBytes.toByteArray()
        pendingBytes.reset()
        val cs = fonts[state.chp.font]?.second?.let { charsetFor(it) } ?: docCharset
        text(String(bytes, cs))
    }

    private fun text(s: String) {
        when (state.dest) {
            Dest.FontTable -> { fontName.append(s); return }
            Dest.StyleSheet -> { styleName.append(s); return }
            Dest.FieldInst -> { fieldInst.append(s); return }
            Dest.ShapeName -> { spName.append(s); return }
            Dest.ShapeValue -> { spValue.append(s); return }
            Dest.Text, Dest.FieldResult, Dest.PnText -> Unit
            else -> return
        }
        if (state.suppress) return
        if (levelTextGroup) return
        val c = state.chp
        if (c.hidden || c.deleted) return
        val st = runStyle(c, state.link, state.pap.shading)
        val fname = fonts[c.font]?.first
        val t = if (SymbolFonts.isSymbolFont(fname) || fonts[c.font]?.second == 2) SymbolFonts.map(fname, s) else s
        val list = state.sink.inlines
        val last = list.lastOrNull()
        if (last is TextInline && last.style == st) list[list.size - 1] = TextInline(last.text + t, st) else list.add(TextInline(t, st))
    }

    private fun emit(i: Inline) {
        if (state.dest != Dest.Text && state.dest != Dest.FieldResult && state.dest != Dest.PnText) return
        if (state.suppress) return
        state.sink.inlines.add(i)
    }

    private fun tab() {
        when (state.dest) {
            Dest.Text, Dest.FieldResult, Dest.PnText -> emit(TabInline(runStyle(state.chp, state.link, 0)))
            else -> Unit
        }
    }

    private val styleCache = HashMap<String, RunStyle>()

    private fun runStyle(c: RChp, link: String?, bg: Int): RunStyle {
        val key = "${c.font}|${c.size}|${c.bold}|${c.italic}|${c.underline}|${c.strike}|${c.dstrike}|${c.caps}|${c.smallCaps}|${c.hidden}|${c.color}|${c.highlight}|${c.background}|${c.vert}|${c.raise}|${c.spacing}|${c.scale}|${c.outline}|${c.shadow}|$link|$bg"
        return styleCache.getOrPut(key) {
            val f = fonts[c.font] ?: fonts[defaultFont]
            val face = FontBook.current.resolve(f?.first ?: "Times New Roman", c.bold, c.italic, f?.third)
            val hl = color(c.highlight) ?: color(c.background)
            val back = hl ?: color(bg)
            val fg = color(c.color) ?: if (link != null) Argb.rgb(5, 99, 193) else if (back != null && isDark(back)) Argb.WHITE else Argb.BLACK
            RunStyle(
                font = face, size = c.size / 2f, color = fg, underline = if (link != null && c.underline == Underline.None) Underline.Single else c.underline,
                strike = c.strike, doubleStrike = c.dstrike, highlight = hl, vertAlign = c.vert, caps = c.caps,
                smallCaps = c.smallCaps, spacing = c.spacing / 20f, scale = c.scale / 100f, raise = c.raise / 2f,
                hidden = c.hidden, link = link, shadow = c.shadow, outline = c.outline,
            )
        }
    }

    private fun color(i: Int): Int? = if (i <= 0) null else colors.getOrNull(i)

    private fun isDark(c: Int): Boolean = (Argb.red(c) * 76 + Argb.green(c) * 151 + Argb.blue(c) * 29) / 256 < 150

    private fun par() {
        if (state.dest != Dest.Text && state.dest != Dest.FieldResult) return
        endParagraph(state, force = true)
    }

    private fun paraStyle(p: RPap): ParaStyle {
        val line = when {
            p.sl == 0 -> LineSpacing()
            p.slMult -> LineSpacing(LineRule.Auto, (p.sl / 240f).coerceIn(0.25f, 10f))
            p.sl < 0 -> LineSpacing(LineRule.Exact, -p.sl / 20f)
            else -> LineSpacing(LineRule.AtLeast, p.sl / 20f)
        }
        val bs = p.borders.map { it?.let { b -> border(b) } }
        val borders = Borders(bs[0], bs[2], bs[1], bs[3], bs[4]).takeIf { !it.isEmpty }
        return ParaStyle(
            align = p.align, indentLeft = p.li / 20f, indentRight = p.ri / 20f, firstLine = p.fi / 20f,
            spaceBefore = if (p.sbAuto) 14f else p.sb / 20f, spaceAfter = if (p.saAuto) 14f else p.sa / 20f,
            line = line, keepNext = p.keepn, keepLines = p.keep, pageBreakBefore = p.pagebb, widowControl = p.widow,
            tabs = p.tabs.sortedBy { it.pos }, borders = borders, shading = shade(p.shading, p.shadePct),
            contextualSpacing = p.contextual, styleId = p.style.toString(), outline = p.outline, rtl = p.rtl,
            defaultTab = defaultTab / 20f, autoBefore = p.sbAuto, autoAfter = p.saAuto,
        )
    }

    private fun shade(colorIndex: Int, pct: Int): Int? {
        val c = color(colorIndex) ?: return if (pct > 0) Argb.mix(Argb.WHITE, Argb.BLACK, pct / 10000f) else null
        return if (pct in 1..9999) Argb.mix(Argb.WHITE, c, pct / 10000f) else c
    }

    private fun border(rb: RBorder): BorderLine? {
        if (rb.none || rb.style == null) return null
        val w = (if (rb.width > 0) rb.width / 20f else 0.5f).coerceIn(0.25f, 12f)
        return BorderLine(w, color(rb.color) ?: Argb.BLACK, rb.style!!, rb.space / 20f)
    }

    /** Paragrafı kapatır: tablo içindeyse hücreye, değilse hedefin bloklarına ekler. */
    private fun endParagraph(st: RState, force: Boolean) {
        val sink = st.sink
        if (!force && sink.inlines.isEmpty()) return
        val p = st.pap
        val markStyle = runStyle(st.chp, null, p.shading)
        val label = label(p, st.chp) ?: sink.pendingLabel?.let { pn -> pnLabel(pn) }
        sink.pendingLabel = null
        val frame = if (p.framed && !p.inTable) FrameSpec(
            p.phRel, p.xAlign, p.posx / 20f, p.pvRel, p.yAlign, p.posy / 20f, p.absw / 20f, abs(p.absh) / 20f,
            p.absh < 0, p.frameWrap, p.dxfrtext / 20f, p.dxfrtext / 20f,
        ) else null
        val para = Paragraph(ArrayList(sink.inlines), paraStyle(p), markStyle, label, frame)
        sink.inlines.clear()
        val depth = if (p.inTable) maxOf(1, p.itap) else 0
        adjustTables(sink, depth)
        val target = sink.tables.lastOrNull()?.cell ?: sink.blocks
        target.add(para)
    }

    /** \pntext ile verilen eski liste imi: sekme dahil metin. */
    private fun pnLabel(inl: List<Inline>): ListLabel? {
        val t = inl.filterIsInstance<TextInline>()
        if (t.isEmpty()) return null
        val text = t.joinToString("") { it.text }.trimEnd()
        if (text.isEmpty()) return null
        val suffix = if (inl.any { it is TabInline }) LabelSuffix.Tab else LabelSuffix.Space
        return ListLabel(text, t.first().style, suffix)
    }

    private fun adjustTables(sink: Sink, depth: Int) {
        while (sink.tables.size > depth) closeTable(sink)
        while (sink.tables.size < depth) sink.tables.add(TableBuild())
    }

    private fun closeTable(sink: Sink) {
        val tb = sink.tables.removeAt(sink.tables.size - 1)
        if (tb.cell.isNotEmpty()) { tb.cells.add(tb.cell); tb.cell = ArrayList() }
        if (tb.cells.isNotEmpty()) { tb.rows.add(tb.cells to rowDef); tb.cells = ArrayList() }
        if (tb.rows.isEmpty()) return
        val target = sink.tables.lastOrNull()?.cell ?: sink.blocks
        target.add(table(tb.rows))
    }

    private fun cellEnd(nested: Boolean) {
        val st = state
        val sink = st.sink
        val depth = if (nested) maxOf(2, st.pap.itap) else 1
        if (sink.inlines.isNotEmpty() || (sink.tables.getOrNull(depth - 1)?.cell?.isEmpty() != false)) {
            val saved = st.pap.inTable
            st.pap.inTable = true
            val savedItap = st.pap.itap
            st.pap.itap = depth
            endParagraph(st, force = true)
            st.pap.inTable = saved
            st.pap.itap = savedItap
        }
        adjustTables(sink, depth)
        val tb = sink.tables.last()
        tb.cells.add(tb.cell)
        tb.cell = ArrayList()
    }

    private fun rowEnd(nested: Boolean) {
        val sink = state.sink
        val depth = if (nested) maxOf(2, state.pap.itap) else 1
        if (sink.inlines.isNotEmpty()) endParagraph(state, force = false)
        adjustTables(sink, depth)
        val tb = sink.tables.last()
        if (tb.cell.isNotEmpty()) { tb.cells.add(tb.cell); tb.cell = ArrayList() }
        val def = if (nested) nestedRowDefs[depth] ?: rowDef else rowDef
        tb.rows.add(tb.cells to def)
        tb.cells = ArrayList()
    }

    private fun table(rows: List<Pair<List<List<Block>>, RRowDef>>): Table {
        val edges = java.util.TreeSet<Int>()
        for ((_, def) in rows) {
            var x = def.left
            edges.add(x)
            for (c in def.cells) { x = c.right; edges.add(x) }
        }
        val xs = edges.toList()
        val outRows = ArrayList<Row>()
        for ((ri, pair) in rows.withIndex()) {
            val (cells, def) = pair
            val outCells = ArrayList<Cell>()
            var left = def.left
            val gridBefore = xs.indexOf(def.left).coerceAtLeast(0)
            var k = 0
            while (k < cells.size) {
                val cd = def.cells.getOrNull(k)
                var last = k
                if (cd?.hMergeFirst == true) while (last + 1 < cells.size && def.cells.getOrNull(last + 1)?.hMerged == true) last++
                val right = def.cells.getOrNull(last)?.right ?: (left + 1440)
                val a = xs.indexOf(left)
                val z = xs.indexOf(right)
                val span = if (a >= 0 && z > a) z - a else 1
                fun side(i: Int, edge: Boolean, outer: Int, inner: Int): BorderLine? {
                    val own = cd?.borders?.get(i)
                    if (own != null) return border(own)
                    val tbl = def.tableBorders[if (edge) outer else inner] ?: return null
                    return border(tbl)
                }
                val borders = CellBorders(
                    top = side(0, ri == 0, 0, 4), left = side(1, k == 0, 1, 5),
                    bottom = side(2, ri == rows.size - 1, 2, 4), right = side(3, last == cells.size - 1, 3, 5),
                )
                val gap = def.gap / 20f
                outCells.add(
                    Cell(
                        if (cd?.vMerge == VMerge.Continue) emptyList() else cells[k], span, cd?.vMerge ?: VMerge.None,
                        cd?.let { shade(it.shading, it.shadePct) }, borders,
                        marginLeft = (cd?.padL ?: def.padL)?.let { it / 20f } ?: gap,
                        marginTop = (cd?.padT ?: def.padT)?.let { it / 20f } ?: 0f,
                        marginRight = (cd?.padR ?: def.padR)?.let { it / 20f } ?: gap,
                        marginBottom = (cd?.padB ?: def.padB)?.let { it / 20f } ?: 0f,
                        vAlign = cd?.vAlign ?: PosAlign.Top, rotation = cd?.rotation ?: 0,
                    ),
                )
                left = right
                k = last + 1
            }
            outRows.add(
                Row(
                    outCells, abs(def.height) / 20f,
                    when { def.height > 0 -> HeightRule.AtLeast; def.height < 0 -> HeightRule.Exact; else -> HeightRule.Auto },
                    header = def.header, cantSplit = def.cantSplit, gridBefore = gridBefore,
                ),
            )
        }
        val grid = if (xs.size >= 2) FloatArray(xs.size - 1) { (xs[it + 1] - xs[it]) / 20f } else FloatArray(1) { 432f }
        val first = rows.first().second
        return Table(outRows, grid, first.align, if (first.align == Align.Left) xs.firstOrNull()?.let { it / 20f } ?: 0f else 0f)
    }

    private fun finishSection(last: Boolean) {
        val sink = body
        if (sink.inlines.isNotEmpty()) endParagraph(state.takeIf { it.sink === body } ?: RState(Dest.Text, state.chp, state.pap, 1, body, null), force = false)
        while (sink.tables.isNotEmpty()) closeTable(sink)
        if (last && sink.blocks.isEmpty() && sections.isNotEmpty()) return
        val s = sect
        var w = s.width / 20f
        var h = s.height / 20f
        if (s.landscape && w < h) { val t = w; w = h; h = t }
        val bl = s.borders.map { it?.let { b -> border(b) } }
        val setup = PageSetup(
            width = w, height = h, marginTop = abs(s.top) / 20f, marginBottom = abs(s.bottom) / 20f,
            marginLeft = s.left / 20f, marginRight = s.right / 20f, header = s.header / 20f, footer = s.footer / 20f,
            gutter = s.gutter / 20f, columns = Columns(s.cols.coerceIn(1, 12), s.colSpace / 20f, s.colLine),
            borders = Borders(bl[0], bl[2], bl[1], bl[3]).takeIf { !it.isEmpty },
        )
        sections.add(
            Section(
                setup, Frames.apply(ArrayList(sink.blocks), setup.contentWidth), HeaderSet(headers[0], headers[2], headers[1]), HeaderSet(headers[3], headers[5], headers[4]),
                s.titlePage, s.start, s.pgnStart, s.pgnFormat,
            ),
        )
        sink.blocks.clear()
        headers = arrayOfNulls(6)
        sect = sect.copy().also { it.titlePage = false; it.pgnStart = null }
    }

    private fun finishHeader(st: RState) {
        endParagraph(st, force = false)
        val sink = st.sink
        while (sink.tables.isNotEmpty()) closeTable(sink)
        val idx = when (st.groupKind) {
            "header", "headerr" -> 0
            "headerl" -> 1
            "headerf" -> 2
            "footer", "footerr" -> 3
            "footerl" -> 4
            else -> 5
        }
        headers[idx] = Frames.apply(ArrayList(sink.blocks), (sect.width - sect.left - sect.right).coerceAtLeast(720) / 20f)
        if (st.groupKind == "header" || st.groupKind == "footer") {
            if (headers[idx + 1] == null) headers[idx + 1] = headers[idx]
        }
    }

    private fun startNote(end: Boolean) {
        val label = if (end) PageContext.roman(++endNo).lowercase() else (++footNo).toString()
        val id = if (end) "e$endNo" else "f$footNo"
        val parent = state.sink
        val st = runStyle(state.chp.copy().also { it.vert = VertAlign.Super }, null, 0)
        parent.inlines.add(NoteRefInline(id, label, st, endnote = end))
        state.sink = Sink()
        state.groupKind = if (end) "endnote" else "footnote"
        state.dest = Dest.Text
        state.link = null
        noteLabel = label
    }

    private fun finishNote(st: RState, end: Boolean) {
        endParagraph(st, force = false)
        val sink = st.sink
        while (sink.tables.isNotEmpty()) closeTable(sink)
        val id = if (end) "e$endNo" else "f$footNo"
        if (end) endnotes[id] = ArrayList(sink.blocks) else footnotes[id] = ArrayList(sink.blocks)
        noteLabel = null
    }

    private fun classifyField() {
        val code = fieldInst.toString().trim()
        fieldInst.setLength(0)
        val word = code.substringBefore(' ').uppercase()
        val parent = stack.lastOrNull() ?: return
        val kind = when (word) {
            "PAGE" -> FieldKind.Page
            "NUMPAGES" -> FieldKind.NumPages
            "SECTIONPAGES" -> FieldKind.SectionPages
            else -> null
        }
        parent.groupKind = "field"
        fieldKindPending = kind
        fieldLinkPending = if (word == "HYPERLINK" && !code.contains("\\l")) {
            (RX_RTFREADER_1.find(code)?.groupValues?.get(1)
                ?: RX_RTFREADER_2.find(code)?.groupValues?.get(1))
                ?.takeIf { it.startsWith("http://") || it.startsWith("https://") || it.startsWith("mailto:") }
        } else null
        fieldFormatPending = RX_RTFREADER_3.find(code)?.groupValues?.get(1)?.let {
            when (it) { "ROMAN" -> NumberFormat.UpperRoman; "roman" -> NumberFormat.LowerRoman; "ALPHABETIC" -> NumberFormat.UpperLetter; "alphabetic" -> NumberFormat.LowerLetter; else -> null }
        }
        fieldCheckbox = if (word == "FORMCHECKBOX") 0 else -1
    }

    private var fieldKindPending: FieldKind? = null
    private var fieldLinkPending: String? = null
    private var fieldFormatPending: NumberFormat? = null
    private var fieldCheckbox = -1

    private fun startResult() {
        state.dest = Dest.FieldResult
        val kind = fieldKindPending
        fieldKindPending = null
        if (kind != null) {
            emit(FieldInline(kind, runStyle(state.chp, null, 0), "1", fieldFormatPending))
            state.suppress = true
            return
        }
        fieldLinkPending?.let { state.link = it }
        fieldLinkPending = null
    }

    private fun finishPict(st: RState) {
        if (st.groupKind == "skippict") { pictHex.reset(); nibble = -1; return }
        val bytes = pict.binary ?: pictHex.toByteArray()
        pictHex.reset()
        nibble = -1
        val p = pict
        pict = PictInfo()
        if (bytes.isEmpty()) return
        images++
        val image = try {
            when {
                p.dib -> Dib.toImage(bytes)
                p.format != null -> ImageRef(bytes, p.format)
                else -> ImageRef(bytes)
            }
        } catch (e: RuntimeException) {
            null
        }
        val natW = if (p.wGoal > 0) p.wGoal / 20f else if (p.w > 0) p.w * 72f / 96f else 72f
        val natH = if (p.hGoal > 0) p.hGoal / 20f else if (p.h > 0) p.h * 72f / 96f else 72f
        val cw = ((natW - (p.cropL + p.cropR) / 20f) * p.scaleX / 100f).coerceAtLeast(1f)
        val ch = ((natH - (p.cropT + p.cropB) / 20f) * p.scaleY / 100f).coerceAtLeast(1f)
        val crop = if (p.cropL != 0 || p.cropT != 0 || p.cropR != 0 || p.cropB != 0) {
            Box(p.cropL / 20f / natW, p.cropT / 20f / natH, p.cropR / 20f / natW, p.cropB / 20f / natH)
        } else null
        val sh = shape
        if (sh != null && st.groupKind == "shapepict") {
            sh.picture = image
            return
        }
        val op = if (image != null) ImageOp(image, Box(0f, 0f, cw, ch), crop) else ShapeOp(PathData.rect(0f, 0f, cw, ch), SolidFill(Argb.rgb(230, 230, 230)))
        if (image == null) incomplete = true
        val parentSink = stack.lastOrNull()?.sink ?: body
        parentSink.inlines.add(ObjectInline(cw, ch, Group(listOf(op)), runStyle(st.chp, null, 0)))
    }

    private fun shapeInt(sh: ShapeBuild, name: String): Int? =
        sh.props[name]?.trim()?.let { it.toIntOrNull() ?: it.toLongOrNull()?.toInt() }

    /** Tek şeklin ya da grubun (0,0)-(w,h) kutusundaki çizimi; döndürme ve çevirme dahil. */
    private fun shapeOps(sh: ShapeBuild, w: Float, h: Float): List<Op> {
        fun int(name: String) = shapeInt(sh, name)
        var ops: List<Op>
        if (sh.group) {
            val gl = (int("groupLeft") ?: 0).toFloat()
            val gt = (int("groupTop") ?: 0).toFloat()
            val gr = (int("groupRight") ?: 20000).toFloat()
            val gb = (int("groupBottom") ?: 20000).toFloat()
            val sx = if (gr != gl) w / (gr - gl) else 1f
            val sy = if (gb != gt) h / (gb - gt) else 1f
            val out = ArrayList<Op>()
            for (c in sh.children) {
                val cl = (shapeInt(c, "relLeft") ?: c.left).toFloat()
                val ct = (shapeInt(c, "relTop") ?: c.top).toFloat()
                val cr = (shapeInt(c, "relRight") ?: c.right).toFloat()
                val cb = (shapeInt(c, "relBottom") ?: c.bottom).toFloat()
                val cw = (cr - cl) * sx
                val ch = (cb - ct) * sy
                out.add(Group(shapeOps(c, kotlin.math.abs(cw), kotlin.math.abs(ch)), Affine.translate((minOf(cl, cr) - gl) * sx, (minOf(ct, cb) - gt) * sy)))
            }
            ops = out
        } else {
            val values = HashMap<Int, Int>()
            val complex = HashMap<Int, ByteArray>()
            int("fillColor")?.let { values[0x0181] = it }
            int("fillBackColor")?.let { values[0x0183] = it }
            int("fillOpacity")?.let { values[0x0182] = it }
            int("fillType")?.let { values[0x0180] = it }
            int("fillAngle")?.let { values[0x018B] = it }
            int("lineColor")?.let { values[0x01C0] = it }
            int("lineWidth")?.let { values[0x01CB] = it }
            int("lineDashing")?.let { values[0x01CE] = it }
            int("lineStartArrowhead")?.let { values[0x01D0] = it }
            int("lineEndArrowhead")?.let { values[0x01D1] = it }
            val p = sh.props
            val filled = int("fFilled") ?: if (p.containsKey("fillColor") || p.containsKey("fillType") || p.containsKey("fillBlip")) 1 else 0
            values[0x01BF] = 0x100000 or (if (filled != 0) 0x10 else 0)
            int("fLine")?.let { values[0x01FF] = 0x80000 or (if (it != 0) 0x8 else 0) }
            if (sh.picture != null) values[0x0104] = 1
            p["gtextUNICODE"]?.let { complex[0x00C0] = (it + "\u0000").toByteArray(Charsets.UTF_16LE) }
            p["gtextFont"]?.let { complex[0x00C5] = (it + "\u0000").toByteArray(Charsets.UTF_16LE) }
            var type = int("shapeType") ?: 1
            if (sh.picture != null && type != 75) type = 75
            val image = sh.picture
            ops = EscherShapes.shape(type, EProps(values, complex), w, h, EscherContext(blip = { image }))
            if (sh.parent != null) sh.text?.let { t ->
                closeSink(t)
                if (t.blocks.isNotEmpty()) {
                    val l = (int("dxTextLeft") ?: 91440) / 12700f
                    val tp = (int("dyTextTop") ?: 45720) / 12700f
                    val layout = BlockLayout.layout(t.blocks, maxOf(1f, w - l - (int("dxTextRight") ?: 91440) / 12700f))
                    val textOps = ArrayList<Op>()
                    layout.draw(textOps, l, tp, PageContext.NONE)
                    ops = ops + textOps
                }
            }
        }
        val flipH = int("fFlipH") == 1
        val flipV = int("fFlipV") == 1
        val rot = (int("rotation") ?: 0) / 65536f
        if (flipH || flipV || rot != 0f) {
            var t = Affine.translate(w / 2, h / 2)
            if (rot != 0f && sh.parent != null) t = t.concat(Affine.rotate(rot))
            t = t.concat(Affine.scale(if (flipH) -1f else 1f, if (flipV) -1f else 1f)).concat(Affine.translate(-w / 2, -h / 2))
            ops = listOf(Group(ops, t))
        }
        return ops
    }

    private fun closeSink(t: Sink) {
        if (t.inlines.isNotEmpty()) endParagraph(RState(Dest.Text, state.chp, RPap(), 1, t, null), force = false)
        while (t.tables.isNotEmpty()) closeTable(t)
    }

    private fun finishShape(st: RState) {
        val sh = shape ?: return
        if (sh.inline) return
        val parent = sh.parent
        if (parent != null) {
            parent.children.add(sh)
            return
        }
        val w = (sh.right - sh.left) / 20f
        val h = (sh.bottom - sh.top) / 20f
        if (w <= 0f && h <= 0f) return
        images++
        fun int(name: String) = shapeInt(sh, name)
        val ops = shapeOps(sh, w, h)
        val text = if (sh.group) null else sh.text?.let { t ->
            closeSink(t)
            if (t.blocks.isEmpty()) null else TextFrame(
                t.blocks, (int("dxTextLeft") ?: 91440) / 12700f, (int("dyTextTop") ?: 45720) / 12700f,
                (int("dxTextRight") ?: 91440) / 12700f, (int("dyTextBottom") ?: 45720) / 12700f,
                when (int("anchorText")) { 1, 4 -> PosAlign.Center; 2, 5 -> PosAlign.Bottom; else -> PosAlign.Top },
                autoGrow = int("fFitShapeToText") == 1,
            )
        }
        val hAlign = when (int("posh")) { 1 -> PosAlign.Left; 2 -> PosAlign.Center; 3 -> PosAlign.Right; 4 -> PosAlign.Inside; 5 -> PosAlign.Outside; else -> PosAlign.None }
        val vAlign = when (int("posv")) { 1 -> PosAlign.Top; 2 -> PosAlign.Center; 3 -> PosAlign.Bottom; 4 -> PosAlign.Inside; 5 -> PosAlign.Outside; else -> PosAlign.None }
        var hRel = sh.bx
        var vRel = sh.by
        if (sh.bxIgnore || hAlign != PosAlign.None) int("posrelh")?.let { hRel = when (it) { 0 -> HRel.Margin; 1 -> HRel.Page; 3 -> HRel.Character; else -> HRel.Column } }
        if (sh.byIgnore || vAlign != PosAlign.None) int("posrelv")?.let { vRel = when (it) { 0 -> VRel.Margin; 1 -> VRel.Page; 3 -> VRel.Line; else -> VRel.Paragraph } }
        val obj = FloatObject(
            width = w, height = h, content = Group(ops), text = text,
            hRel = hRel, hAlign = hAlign, x = sh.left / 20f, vRel = vRel, vAlign = vAlign, y = sh.top / 20f,
            wrap = when (sh.wr) { 1 -> Wrap.TopBottom; 2 -> Wrap.Square; 4 -> Wrap.Tight; 5 -> Wrap.Through; else -> Wrap.None },
            wrapSide = when (sh.wrk) { 1 -> WrapSide.Left; 2 -> WrapSide.Right; 3 -> WrapSide.Largest; else -> WrapSide.Both },
            behind = sh.below || int("fBehindDocument") == 1,
            rotation = (int("rotation") ?: 0) / 65536f,
        )
        val parentSink = stack.lastOrNull()?.sink ?: body
        parentSink.inlines.add(AnchorInline(obj))
    }

    private fun label(p: RPap, mark: RChp): ListLabel? {
        if (p.ls <= 0) return null
        val listId = overrides[p.ls] ?: return null
        val list = lists[listId] ?: return null
        if (list.levels.isEmpty()) return null
        val ilvl = p.ilvl.coerceIn(0, list.levels.size - 1)
        val level = list.levels[ilvl]
        val c = counters.getOrPut(listId) { IntArray(9) { Int.MIN_VALUE } }
        c[ilvl] = if (c[ilvl] == Int.MIN_VALUE) level.start else c[ilvl] + 1
        for (l in ilvl + 1 until 9) c[l] = Int.MIN_VALUE
        if (level.nfc == 255 && level.text.none { it.code > 8 }) return null
        val sb = StringBuilder()
        for (ch in level.text) {
            if (ch.code in 0..8) {
                val lv = list.levels.getOrNull(ch.code)
                val v = if (c[ch.code] == Int.MIN_VALUE) (lv?.start ?: 1) else c[ch.code]
                val nfc = if (level.legal && ch.code < ilvl) 0 else lv?.nfc ?: 0
                sb.append(Numbering.format(v, nfcName(nfc)))
            } else sb.append(ch)
        }
        val lc = mark.copy()
        lc.underline = Underline.None
        lc.highlight = 0
        lc.background = 0
        if (level.font >= 0) lc.font = level.font
        val fname = fonts[lc.font]?.first
        val text = if (SymbolFonts.isSymbolFont(fname) || fonts[lc.font]?.second == 2) SymbolFonts.map(fname, sb.toString()) else sb.toString()
        val suffix = when (level.follow) { 1 -> LabelSuffix.Space; 2 -> LabelSuffix.Nothing; else -> LabelSuffix.Tab }
        return ListLabel(text, runStyle(lc, null, 0), suffix, when (level.jc) { 1 -> Align.Center; 2 -> Align.Right; else -> Align.Left })
    }

    private fun nfcName(nfc: Int): String = NumberFormats.nfcName(nfc)

    private fun finishLevelText() {
        val t = levelText.toString()
        levelText.setLength(0)
        levelTextGroup = false
        val lv = levelCur ?: return
        if (t.isEmpty()) return
        val n = t[0].code
        lv.text = t.substring(1).take(n)
    }

    private val levelText = StringBuilder()

    private fun finishFont() {
        val name = fontName.toString().trim().trimEnd(';').trim()
        if (name.isNotEmpty() || !fonts.containsKey(fontNum)) fonts[fontNum] = Triple(name, fontCharset, fontGeneric)
        fontName.setLength(0)
    }

    private fun finishStyle(st: RState) {
        val name = styleName.toString().trim().trimEnd(';')
        styleName.setLength(0)
        if (st.groupKind == "cs") return
        styles[styleNum] = RStyle(st.chp.copy(), st.pap.copy(), name)
    }

    private var starPending = false

    private fun word(w: String, n: Int?) {
        val st = state
        val star = starPending
        starPending = false
        if (st.dest == Dest.Skip) {
            if (w == "bin") pos += (n ?: 0).coerceIn(0, b.size - pos)
            return
        }
        val c = st.chp
        val p = st.pap
        val on = n != 0
        when (w) {
            "rtf", "ansi" -> Unit
            "mac" -> docCharset = charsetFor(77) ?: docCharset
            "pc" -> docCharset = charsetFor(255) ?: docCharset
            "ansicpg" -> n?.let { cp -> docCharset = codepage(cp) ?: docCharset }
            "deff" -> defaultFont = n ?: 0
            "deftab" -> defaultTab = (n ?: 720).coerceIn(36, 14400)
            "uc" -> st.uc = (n ?: 1).coerceIn(0, 10)
            "u" -> {
                flushBytes()
                var v = n ?: 0
                if (v < 0) v += 65536
                if (levelTextGroup) levelText.append(v.toChar()) else text(String(Character.toChars(v.coerceIn(0, 0x10FFFF))))
                skipChars = st.uc
            }
            "fonttbl" -> st.dest = Dest.FontTable
            "colortbl" -> { st.dest = Dest.ColorTable; colors.clear() }
            "stylesheet" -> st.dest = Dest.StyleSheet
            "info", "xmlnstbl", "rsidtbl", "generator", "themedata", "colorschememapping", "latentstyles", "datastore",
            "pgdsctbl", "revtbl", "mmathPr", "fldtype", "datafield", "falt", "panose", "template", "docvar", "userprops",
            "pnseclvl", "pntxta", "pntxtb", "bkmkstart", "bkmkend", "annotation", "atnid", "atnauthor", "atrfstart",
            "atrfend", "atnref", "atndate", "objdata", "objclass", "objname", "wgrffmtfilter", "listpicture",
            "nonshppict", "protusertbl", "ftnsep", "ftnsepc", "ftncn", "aftnsep", "aftnsepc", "aftncn", "xe", "tc",
            "txe", "rxe", "passwordhash", "oleclsid", "pgptbl", "hlinkbase", "background", "defchp", "defpap" -> st.dest = Dest.Skip
            "listtable" -> st.dest = Dest.ListTable
            "listoverridetable" -> st.dest = Dest.ListOverride
            "list" -> if (st.dest == Dest.ListTable) { listCur = RList(0); st.groupKind = "list" }
            "listid" -> when (st.dest) {
                Dest.ListTable -> listCur?.let { listCur = RList(n ?: 0, it.levels) }
                Dest.ListOverride -> overrideList = n ?: 0
                else -> Unit
            }
            "listoverride" -> if (st.dest == Dest.ListOverride) { overrideLs = 0; overrideList = 0; st.groupKind = "listoverride" }
            "listlevel" -> listCur?.let { l -> val lv = RLevel(); l.levels.add(lv); levelCur = lv; st.groupKind = "listlevel" }
            "levelnfc", "levelnfcn" -> levelCur?.nfc = n ?: 0
            "levelstartat" -> levelCur?.start = n ?: 1
            "levelfollow" -> levelCur?.follow = n ?: 0
            "levellegal" -> levelCur?.legal = on
            "leveljc", "leveljcn" -> levelCur?.jc = n ?: 0
            "leveltext" -> if (levelCur != null) { levelTextGroup = true; levelText.setLength(0); st.groupKind = "leveltext" }
            "levelnumbers" -> st.dest = Dest.Skip
            "ls" -> if (st.dest == Dest.ListOverride) overrideLs = n ?: 0 else p.ls = n ?: 0
            "ilvl" -> p.ilvl = (n ?: 0).coerceIn(0, 8)
            "pntext", "listtext" -> { st.dest = Dest.PnText; st.sink = Sink(); st.groupKind = "pntext" }
            "pn", "pnseclvl" -> st.dest = Dest.Skip
            "f" -> when {
                st.dest == Dest.FontTable -> { finishFontIfNamed(); fontNum = n ?: 0; fontCharset = 0; fontGeneric = null }
                levelCur != null && st.dest == Dest.ListTable -> levelCur?.font = n ?: 0
                else -> c.font = n ?: 0
            }
            "froman" -> fontGeneric = FontGeneric.Serif
            "fswiss" -> fontGeneric = FontGeneric.Sans
            "fmodern" -> fontGeneric = FontGeneric.Mono
            "fcharset" -> fontCharset = n ?: 0
            "red" -> { cr = n ?: 0; colorSet = true }
            "green" -> { cg = n ?: 0; colorSet = true }
            "blue" -> { cb = n ?: 0; colorSet = true }
            "s" -> if (st.dest == Dest.StyleSheet) { styleNum = n ?: 0 } else {
                p.style = n ?: 0
                styles[n ?: 0]?.let { s -> applyStyle(st, s) }
            }
            "cs" -> if (st.dest == Dest.StyleSheet) st.groupKind = "cs"
            "ds", "ts" -> if (st.dest == Dest.StyleSheet) st.groupKind = "cs"
            "plain" -> {
                st.chp = RChp().also { it.font = defaultFont }
            }
            "pard" -> {
                val keepTable = false
                st.pap = RPap().also { if (keepTable) it.inTable = p.inTable }
            }
            "b" -> c.bold = on
            "i" -> c.italic = on
            "ul" -> c.underline = if (on) Underline.Single else Underline.None
            "ulnone" -> c.underline = Underline.None
            "uldb" -> c.underline = Underline.Double
            "ulw" -> c.underline = Underline.Words
            "uld", "uldash", "uldashd", "uldashdd", "ulldash" -> c.underline = if (w == "uld") Underline.Dotted else Underline.Dashed
            "ulth" -> c.underline = Underline.Thick
            "ulwave", "ulhwave", "ululdbwave" -> c.underline = Underline.Wave
            "strike" -> c.strike = on
            "striked" -> c.dstrike = on
            "caps" -> c.caps = on
            "scaps" -> c.smallCaps = on
            "v" -> c.hidden = on
            "deleted" -> c.deleted = on
            "outl" -> c.outline = on
            "shad", "embo", "impr" -> c.shadow = on
            "fs" -> c.size = (n ?: 24).coerceIn(2, 3276)
            "cf" -> c.color = n ?: 0
            "highlight" -> c.highlight = n ?: 0
            "cb", "chcbpat" -> c.background = n ?: 0
            "super" -> c.vert = VertAlign.Super
            "sub" -> c.vert = VertAlign.Sub
            "nosupersub" -> c.vert = VertAlign.Baseline
            "up" -> c.raise = n ?: 6
            "dn" -> c.raise = -(n ?: 6)
            "expndtw" -> c.spacing = n ?: 0
            "expnd" -> c.spacing = (n ?: 0) * 5
            "charscalex" -> c.scale = (n ?: 100).coerceIn(1, 600)
            "par" -> par()
            "line" -> emit(BreakInline(BreakKind.Line, runStyle(c, st.link, 0)))
            "page" -> if (st.sink === body) emit(BreakInline(BreakKind.Page, runStyle(c, st.link, 0)))
            "column" -> emit(BreakInline(BreakKind.Column, runStyle(c, st.link, 0)))
            "tab" -> tab()
            "emdash" -> text("—")
            "endash" -> text("–")
            "bullet" -> text("•")
            "lquote" -> text("‘")
            "rquote" -> text("’")
            "ldblquote" -> text("“")
            "rdblquote" -> text("”")
            "enspace" -> text(" ")
            "emspace" -> text(" ")
            "qmspace" -> text(" ")
            "zwj" -> text("‍")
            "zwnj" -> text("‌")
            "chpgn" -> emit(FieldInline(FieldKind.Page, runStyle(c, null, 0)))
            "chftn" -> noteLabel?.let { if (st.sink !== body) text(it) }
            "footnote" -> startNote(end = false)
            "ftnalt" -> if (st.groupKind == "footnote") {
                val sink = stack.lastOrNull()?.sink
                val ref = sink?.inlines?.lastOrNull() as? NoteRefInline
                footNo--
                val label = PageContext.roman(++endNo).lowercase()
                if (ref != null) sink.inlines[sink.inlines.size - 1] = NoteRefInline("e$endNo", label, ref.style, endnote = true)
                st.groupKind = "endnote"
                noteLabel = label
            }
            "ql" -> p.align = Align.Left
            "qc" -> p.align = Align.Center
            "qr" -> p.align = Align.Right
            "qj" -> p.align = Align.Justify
            "qd" -> p.align = Align.Distribute
            "li", "lin" -> p.li = n ?: 0
            "ri", "rin" -> p.ri = n ?: 0
            "fi" -> p.fi = n ?: 0
            "sb" -> p.sb = n ?: 0
            "sa" -> p.sa = n ?: 0
            "sbauto" -> p.sbAuto = on
            "saauto" -> p.saAuto = on
            "sl" -> p.sl = n ?: 0
            "slmult" -> p.slMult = on
            "keep" -> p.keep = on
            "keepn" -> p.keepn = on
            "pagebb" -> p.pagebb = on
            "widctlpar" -> p.widow = true
            "nowidctlpar" -> p.widow = false
            "contextualspace" -> p.contextual = on
            "outlinelevel" -> p.outline = (n ?: 9).let { if (it in 0..8) it + 1 else 0 }
            "posx" -> { p.posx = n ?: 0; p.framed = true }
            "posy" -> { p.posy = n ?: 0; p.framed = true }
            "posnegx" -> { p.posx = n ?: 0; p.framed = true }
            "posnegy" -> { p.posy = n ?: 0; p.framed = true }
            "posxc" -> { p.xAlign = PosAlign.Center; p.framed = true }
            "posxr" -> { p.xAlign = PosAlign.Right; p.framed = true }
            "posxl" -> { p.xAlign = PosAlign.Left; p.framed = true }
            "posxi" -> { p.xAlign = PosAlign.Inside; p.framed = true }
            "posxo" -> { p.xAlign = PosAlign.Outside; p.framed = true }
            "posyc" -> { p.yAlign = PosAlign.Center; p.framed = true }
            "posyb" -> { p.yAlign = PosAlign.Bottom; p.framed = true }
            "posyt" -> { p.yAlign = PosAlign.Top; p.framed = true }
            "posyin" -> { p.yAlign = PosAlign.Inside; p.framed = true }
            "posyout" -> { p.yAlign = PosAlign.Outside; p.framed = true }
            "absw" -> { p.absw = n ?: 0; p.framed = true }
            "absh" -> p.absh = n ?: 0
            "phmrg" -> { p.phRel = HRel.Margin; p.framed = true }
            "phpg" -> { p.phRel = HRel.Page; p.framed = true }
            "phcol" -> { p.phRel = HRel.Column; p.framed = true }
            "pvmrg" -> { p.pvRel = VRel.Margin; p.framed = true }
            "pvpg" -> { p.pvRel = VRel.Page; p.framed = true }
            "pvpara" -> { p.pvRel = VRel.Paragraph; p.framed = true }
            "nowrap" -> p.frameWrap = Wrap.TopBottom
            "overlay" -> p.frameWrap = Wrap.None
            "dxfrtext", "dfrmtxtx" -> p.dxfrtext = n ?: 0
            "rtlpar" -> p.rtl = true
            "ltrpar" -> p.rtl = false
            "tqr" -> p.tabAlign = TabAlign.Right
            "tqc" -> p.tabAlign = TabAlign.Center
            "tqdec" -> p.tabAlign = TabAlign.Decimal
            "tldot" -> p.tabLeader = '.'
            "tlhyph" -> p.tabLeader = '-'
            "tlul", "tlth" -> p.tabLeader = '_'
            "tlmdot" -> p.tabLeader = '·'
            "tx" -> { p.tabs.add(TabStop((n ?: 0) / 20f, p.tabAlign, p.tabLeader)); p.tabAlign = TabAlign.Left; p.tabLeader = null }
            "tb" -> { p.tabs.add(TabStop((n ?: 0) / 20f, TabAlign.Bar, null)); p.tabAlign = TabAlign.Left; p.tabLeader = null }
            "brdrt" -> borderTarget = RBorder().also { p.borders[0] = it }
            "brdrl" -> borderTarget = RBorder().also { p.borders[1] = it }
            "brdrb" -> borderTarget = RBorder().also { p.borders[2] = it }
            "brdrr" -> borderTarget = RBorder().also { p.borders[3] = it }
            "brdrbtw" -> borderTarget = RBorder().also { p.borders[4] = it }
            "box" -> borderTarget = RBorder().also { for (k in 0 until 4) p.borders[k] = it }
            "brdrs", "brdrsh", "brdrhair" -> borderTarget?.style = BorderStyle.Single
            "brdrth" -> borderTarget?.style = BorderStyle.Thick
            "brdrdb", "brdrtriple", "brdrthtnsg", "brdrtnthsg", "brdrtnthtnsg", "brdrthtnmg", "brdrtnthmg", "brdrthtnlg", "brdrtnthlg" -> borderTarget?.style = BorderStyle.Double
            "brdrdot" -> borderTarget?.style = BorderStyle.Dotted
            "brdrdash", "brdrdashsm", "brdrdashd" -> borderTarget?.style = BorderStyle.Dashed
            "brdrdashdd", "brdrdashdotstr" -> borderTarget?.style = BorderStyle.DotDash
            "brdrwavy", "brdrwavydb" -> borderTarget?.style = BorderStyle.Wave
            "brdremboss", "brdrengrave", "brdroutset", "brdrinset" -> borderTarget?.style = BorderStyle.ThreeD
            "brdrnone", "brdrnil", "brdrtbl" -> borderTarget?.none = true
            "brdrw" -> borderTarget?.width = n ?: 0
            "brdrcf" -> borderTarget?.color = n ?: 0
            "brsp" -> borderTarget?.space = n ?: 0
            "cbpat" -> p.shading = n ?: 0
            "shading" -> p.shadePct = n ?: 0
            "intbl" -> p.inTable = true
            "itap" -> { p.itap = n ?: 1; if ((n ?: 1) == 0) p.inTable = false }
            "cell" -> cellEnd(nested = false)
            "nestcell" -> cellEnd(nested = true)
            "row" -> rowEnd(nested = false)
            "nestrow" -> rowEnd(nested = true)
            "nesttableprops" -> st.groupKind = "nesttableprops"
            "trowd" -> {
                val def = RRowDef()
                if (st.groupKind == "nesttableprops" || stack.any { it.groupKind == "nesttableprops" }) nestedRowDefs[maxOf(2, p.itap)] = def else rowDef = def
                currentRow = def
                cellDef = RCellDef()
            }
            "trgaph" -> currentRow.gap = n ?: 108
            "trleft" -> currentRow.left = n ?: 0
            "trqc" -> currentRow.align = Align.Center
            "trqr" -> currentRow.align = Align.Right
            "trql" -> currentRow.align = Align.Left
            "trrh" -> currentRow.height = n ?: 0
            "trhdr" -> currentRow.header = true
            "trkeep" -> currentRow.cantSplit = true
            "trpaddl" -> currentRow.padL = n
            "trpaddt" -> currentRow.padT = n
            "trpaddr" -> currentRow.padR = n
            "trpaddb" -> currentRow.padB = n
            "trbrdrt" -> borderTarget = RBorder().also { currentRow.tableBorders[0] = it }
            "trbrdrl" -> borderTarget = RBorder().also { currentRow.tableBorders[1] = it }
            "trbrdrb" -> borderTarget = RBorder().also { currentRow.tableBorders[2] = it }
            "trbrdrr" -> borderTarget = RBorder().also { currentRow.tableBorders[3] = it }
            "trbrdrh" -> borderTarget = RBorder().also { currentRow.tableBorders[4] = it }
            "trbrdrv" -> borderTarget = RBorder().also { currentRow.tableBorders[5] = it }
            "clbrdrt" -> borderTarget = RBorder().also { cellDef.borders[0] = it }
            "clbrdrl" -> borderTarget = RBorder().also { cellDef.borders[1] = it }
            "clbrdrb" -> borderTarget = RBorder().also { cellDef.borders[2] = it }
            "clbrdrr" -> borderTarget = RBorder().also { cellDef.borders[3] = it }
            "clvmgf" -> cellDef.vMerge = VMerge.Restart
            "clvmrg" -> cellDef.vMerge = VMerge.Continue
            "clmgf" -> cellDef.hMergeFirst = true
            "clmrg" -> cellDef.hMerged = true
            "clcbpat" -> cellDef.shading = n ?: 0
            "clshdng" -> cellDef.shadePct = n ?: 0
            "clvertalt" -> cellDef.vAlign = PosAlign.Top
            "clvertalc" -> cellDef.vAlign = PosAlign.Center
            "clvertalb" -> cellDef.vAlign = PosAlign.Bottom
            "cltxbtlr" -> cellDef.rotation = 270
            "cltxtbrl", "cltxtbrlv" -> cellDef.rotation = 90
            "clpadl" -> cellDef.padL = n
            "clpadt" -> cellDef.padT = n
            "clpadr" -> cellDef.padR = n
            "clpadb" -> cellDef.padB = n
            "cellx" -> { cellDef.right = n ?: 0; currentRow.cells.add(cellDef); cellDef = RCellDef() }
            "paperw" -> { docProps.width = n ?: 12240; sect.width = docProps.width }
            "paperh" -> { docProps.height = n ?: 15840; sect.height = docProps.height }
            "margl" -> { docProps.left = n ?: 1800; sect.left = docProps.left }
            "margr" -> { docProps.right = n ?: 1800; sect.right = docProps.right }
            "margt" -> { docProps.top = n ?: 1440; sect.top = docProps.top }
            "margb" -> { docProps.bottom = n ?: 1440; sect.bottom = docProps.bottom }
            "gutter" -> { docProps.gutter = n ?: 0; sect.gutter = docProps.gutter }
            "landscape" -> { docProps.landscape = true; sect.landscape = true }
            "facingp" -> facing = true
            "titlepg" -> sect.titlePage = true
            "pgwsxn" -> sect.width = n ?: sect.width
            "pghsxn" -> sect.height = n ?: sect.height
            "marglsxn" -> sect.left = n ?: sect.left
            "margrsxn" -> sect.right = n ?: sect.right
            "margtsxn" -> sect.top = n ?: sect.top
            "margbsxn" -> sect.bottom = n ?: sect.bottom
            "guttersxn" -> sect.gutter = n ?: sect.gutter
            "lndscpsxn" -> sect.landscape = true
            "headery" -> sect.header = n ?: 720
            "footery" -> sect.footer = n ?: 720
            "cols" -> sect.cols = n ?: 1
            "colsx" -> sect.colSpace = n ?: 720
            "linebetcol" -> sect.colLine = true
            "sbknone" -> sect.start = SectionStart.Continuous
            "sbkcol" -> sect.start = SectionStart.NextColumn
            "sbkpage" -> sect.start = SectionStart.NextPage
            "sbkeven" -> sect.start = SectionStart.EvenPage
            "sbkodd" -> sect.start = SectionStart.OddPage
            "pgnstarts" -> sect.pgnStart = n
            "pgnrestart" -> if (sect.pgnStart == null) sect.pgnStart = 1
            "pgnucrm" -> sect.pgnFormat = NumberFormat.UpperRoman
            "pgnlcrm" -> sect.pgnFormat = NumberFormat.LowerRoman
            "pgnucltr" -> sect.pgnFormat = NumberFormat.UpperLetter
            "pgnlcltr" -> sect.pgnFormat = NumberFormat.LowerLetter
            "pgnbrdrt" -> borderTarget = RBorder().also { sect.borders[0] = it }
            "pgnbrdrl", "pgbrdrl" -> borderTarget = RBorder().also { sect.borders[1] = it }
            "pgbrdrt" -> borderTarget = RBorder().also { sect.borders[0] = it }
            "pgbrdrb" -> borderTarget = RBorder().also { sect.borders[2] = it }
            "pgbrdrr" -> borderTarget = RBorder().also { sect.borders[3] = it }
            "sectd" -> {
                val keepHeaders = sect
                sect = docProps.copy().also { it.header = keepHeaders.header; it.footer = keepHeaders.footer }
            }
            "sect" -> if (st.sink === body) {
                endParagraph(st, force = false)
                finishSection(last = false)
            }
            "header", "headerr", "headerl", "headerf", "footer", "footerr", "footerl", "footerf" -> {
                st.groupKind = w
                st.sink = Sink()
                st.dest = Dest.Text
                st.pap = RPap()
            }
            "field" -> st.groupKind = "field"
            "fldinst" -> { st.dest = Dest.FieldInst; st.groupKind = "fldinst"; fieldInst.setLength(0) }
            "fldrslt" -> startResult()
            "pict" -> {
                st.dest = Dest.Pict
                pict = PictInfo()
                pictHex.reset()
                nibble = -1
                if (shape != null && stack.any { it.groupKind == "shapeprop" }) st.groupKind = "shapepict"
            }
            "pngblip" -> pict.format = ImageFormat.PNG
            "jpegblip" -> pict.format = ImageFormat.JPEG
            "emfblip" -> pict.format = ImageFormat.EMF
            "wmetafile" -> pict.format = ImageFormat.WMF
            "dibitmap", "wbitmap" -> pict.dib = true
            "macpict", "pmmetafile" -> st.groupKind = "skippict"
            "picw" -> pict.w = n ?: 0
            "pich" -> pict.h = n ?: 0
            "picwgoal" -> pict.wGoal = n ?: 0
            "pichgoal" -> pict.hGoal = n ?: 0
            "picscalex" -> pict.scaleX = (n ?: 100).coerceIn(1, 10000)
            "picscaley" -> pict.scaleY = (n ?: 100).coerceIn(1, 10000)
            "piccropl" -> pict.cropL = n ?: 0
            "piccropt" -> pict.cropT = n ?: 0
            "piccropr" -> pict.cropR = n ?: 0
            "piccropb" -> pict.cropB = n ?: 0
            "bin" -> {
                val len = (n ?: 0).coerceIn(0, b.size - pos)
                if (st.dest == Dest.Pict) pict.binary = b.copyOfRange(pos, pos + len)
                pos += len
            }
            "shppict" -> Unit
            "picprop", "blipuid" -> st.dest = Dest.Skip
            "object" -> st.groupKind = "object"
            "result" -> st.dest = Dest.Text
            "shp" -> { val parent = shape?.takeIf { it.group }; shape = ShapeBuild().also { it.parent = parent }; st.groupKind = "shp" }
            "shpgrp" -> { val parent = shape?.takeIf { it.group }; shape = ShapeBuild().also { it.parent = parent; it.group = true }; st.groupKind = "shp" }
            "shpinst" -> Unit
            "shprslt" -> st.dest = Dest.Skip
            "shpleft" -> shape?.left = n ?: 0
            "shptop" -> shape?.top = n ?: 0
            "shpright" -> shape?.right = n ?: 0
            "shpbottom" -> shape?.bottom = n ?: 0
            "shpbxpage" -> shape?.bx = HRel.Page
            "shpbxmargin" -> shape?.bx = HRel.Margin
            "shpbxcolumn" -> shape?.bx = HRel.Column
            "shpbypage" -> shape?.by = VRel.Page
            "shpbymargin" -> shape?.by = VRel.Margin
            "shpbypara" -> shape?.by = VRel.Paragraph
            "shpbxignore" -> shape?.bxIgnore = true
            "shpbyignore" -> shape?.byIgnore = true
            "shpwr" -> shape?.wr = n ?: 3
            "shpwrk" -> shape?.wrk = n ?: 0
            "shpfblwtxt" -> shape?.below = on
            "sp" -> if (shape != null) { st.groupKind = "shapeprop"; st.dest = Dest.ShapeProp; spName.setLength(0); spValue.setLength(0) }
            "sn" -> if (shape != null) st.dest = Dest.ShapeName
            "sv" -> if (shape != null) st.dest = Dest.ShapeValue
            "shptxt" -> shape?.let { sh ->
                val t = Sink()
                sh.text = t
                st.sink = t
                st.dest = Dest.Text
                st.groupKind = "shptxt"
                st.pap = RPap()
            }
            "do" -> st.dest = Dest.Skip
        }
        if (star && w !in KNOWN_STAR && (st.dest == Dest.Text || st.dest == Dest.FieldResult)) st.dest = Dest.Skip
    }

    private var currentRow = rowDef

    private fun finishFontIfNamed() {
        if (fontName.isNotBlank()) finishFont()
    }

    private fun applyStyle(st: RState, s: RStyle) {
        val keepTable = st.pap.inTable
        val keepItap = st.pap.itap
        val keepLs = st.pap.ls
        val keepIlvl = st.pap.ilvl
        st.pap = s.pap.copy().also {
            it.inTable = keepTable; it.itap = keepItap
            if (it.ls == 0) { it.ls = keepLs; it.ilvl = keepIlvl }
        }
        st.chp = s.chp.copy()
    }

    companion object {
        val CP1252: Charset = Charset.forName("windows-1252")

        private val KNOWN_STAR = setOf(
            "fldinst", "shpinst", "listtable", "listoverridetable", "nesttableprops", "shppict", "pn", "panose",
            "falt", "bkmkstart", "bkmkend", "generator", "rsidtbl", "xmlnstbl", "cs", "ds", "ts", "listpicture",
            "themedata", "colorschememapping", "latentstyles", "datastore", "pgdsctbl", "mmathPr", "fldtype",
            "datafield", "template", "docvar", "userprops", "objdata", "objclass", "oleclsid", "ftnsep", "ftnsepc",
            "ftncn", "aftnsep", "aftnsepc", "aftncn", "do", "revtbl", "protusertbl", "wgrffmtfilter", "background",
            "defchp", "defpap", "passwordhash", "pgptbl", "hlinkbase", "annotation", "atnid", "atnauthor", "atrfstart", "picprop", "blipuid",
            "atrfend", "atnref", "atndate", "levelnumbers", "leveltext", "pnseclvl", "pntxta", "pntxtb", "objname",
        )

        fun charsetFor(cs: Int): Charset? = codepage(
            when (cs) {
                0 -> 1252; 2 -> 1252; 77 -> 10000; 128 -> 932; 129 -> 949; 134 -> 936; 136 -> 950; 161 -> 1253; 162 -> 1254
                163 -> 1258; 177 -> 1255; 178 -> 1256; 186 -> 1257; 204 -> 1251; 222 -> 874; 238 -> 1250; 255 -> 437
                else -> 1252
            },
        )

        fun codepage(cp: Int): Charset? {
            val name = when (cp) {
                437 -> "IBM437"; 850 -> "IBM850"; 852 -> "IBM852"; 866 -> "IBM866"; 874 -> "x-windows-874"; 932 -> "Shift_JIS"
                936 -> "GBK"; 949 -> "MS949"; 950 -> "Big5"; 10000 -> "x-MacRoman"; 65001 -> "UTF-8"
                in 1250..1258 -> "windows-$cp"
                else -> return null
            }
            return try { Charset.forName(name) } catch (e: Exception) { null }
        }
    }
}

private val RX_RTFREADER_1 = Regex("HYPERLINK\\s+\"([^\"]+)\"", RegexOption.IGNORE_CASE)
private val RX_RTFREADER_2 = Regex("HYPERLINK\\s+(\\S+)", RegexOption.IGNORE_CASE)
private val RX_RTFREADER_3 = Regex("\\\\\\*\\s*(\\w+)")
