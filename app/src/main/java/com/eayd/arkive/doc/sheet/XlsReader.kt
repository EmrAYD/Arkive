package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.escher.Blips
import com.eayd.arkive.doc.escher.ERecord
import com.eayd.arkive.doc.escher.Escher
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.ole.OleFile
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import java.io.ByteArrayOutputStream
import kotlin.math.ceil

/**
 * Eski Excel (.xls) okuyucusu: BIFF8 (Excel 97-2003) ve BIFF5/7 (Excel 5/95). Hücreler, biçimler (XF ve XFEXT
 * renkleri, tema), sütun ve satır boyutları, birleştirmeler, koşullu biçimler, notlar, çizimler (resim, şekil, metin
 * kutusu, form denetimi), grafikler ve parolalı dosyalar.
 */
object XlsReader {

    fun read(ole: OleFile, password: String?): Workbook {
        val raw = ole.stream("Workbook") ?: ole.stream("Book") ?: throw DocFormatException(Txt.docs.excelUnreadable)
        return Reader(raw, password).read()
    }

    /** OLE kapsayıcısız BIFF akışı mı (Excel 2-4 sayfaları ya da çıplak Excel 5-2003 akışı). */
    fun isRawBiff(bytes: ByteArray): Boolean {
        if (bytes.size < 8) return false
        val type = BiffStream.u16(bytes, 0)
        val size = BiffStream.u16(bytes, 2)
        if (type !in setOf(0x0009, 0x0209, 0x0409, 0x0809) || size !in 4..20) return false
        val dt = BiffStream.u16(bytes, 6)
        if (dt in setOf(0x0005, 0x0010, 0x0020, 0x0040, 0x0100)) return true
        val next = 4 + size
        return next + 4 <= bytes.size && BiffStream.u16(bytes, next) < 0x1100 && next + 4 + BiffStream.u16(bytes, next + 2) <= bytes.size
    }

    /** Kapsayıcısız BIFF: Excel 5-2003 akışı doğrudan, daha eskileri basit okuyucuyla. */
    fun readRaw(bytes: ByteArray, password: String?): Workbook {
        val vers = BiffStream.u16(bytes, 4)
        return if (BiffStream.u16(bytes, 0) == BOF && vers >= 0x0500) Reader(bytes, password).read() else XlsLegacy.read(bytes)
    }

    internal const val BOF = 0x0809
    internal const val EOF = 0x000A
    private const val FILEPASS = 0x002F
    private const val CODEPAGE = 0x0042
    private const val DATEMODE = 0x0022
    private const val FORMAT = 0x041E
    private const val FONT = 0x0031
    private const val XF = 0x00E0
    private const val XFEXT = 0x087D
    private const val PALETTE = 0x0092
    private const val BOUNDSHEET = 0x0085
    private const val SST = 0x00FC
    private const val EXTERNSHEET = 0x0017
    private const val SUPBOOK = 0x01AE
    private const val MSODRAWINGGROUP = 0x00EB
    private const val THEME = 0x0896
    private const val CONTINUEFRT = 0x0812

    private const val ROW = 0x0208
    private const val COLINFO = 0x007D
    private const val DEFCOLWIDTH = 0x0055
    private const val STANDARDWIDTH = 0x0099
    private const val DEFAULTROWHEIGHT = 0x0225
    private const val WINDOW2 = 0x023E
    private const val SHEETEXT = 0x0862
    private const val MERGEDCELLS = 0x00E5
    private const val BLANK = 0x0201
    private const val MULBLANK = 0x00BE
    private const val NUMBER = 0x0203
    private const val RK = 0x027E
    private const val MULRK = 0x00BD
    private const val LABELSST = 0x00FD
    private const val LABEL = 0x0204
    private const val RSTRING = 0x00D6
    private const val BOOLERR = 0x0205
    private const val FORMULA = 0x0006
    private const val FORMULA_OLD = 0x0406
    private const val STRING = 0x0207
    private const val NOTE = 0x001C
    private const val CONDFMT = 0x01B0
    private const val CF = 0x01B1
    internal const val MSODRAWING = 0x00EC
    internal const val OBJ = 0x005D
    internal const val TXO = 0x01B6

    /** Excel 2007 varsayılan teması (Excel sırası: lt1, dk1, lt2, dk2, vurgu 1-6, köprü, izlenen köprü). */
    private val OFFICE_2007 = intArrayOf(
        0xFFFFFF, 0x000000, 0xEEECE1, 0x1F497D, 0x4F81BD, 0xC0504D, 0x9BBB59, 0x8064A2, 0x4BACC6, 0xF79646, 0x0000FF, 0x800080,
    ).map { it or -0x1000000 }.toIntArray()

    /** XF kaydının ham alanları; renkler palet sırası, XFEXT tam renkleri ayrıca. */
    private class Xf(
        val font: Int, val format: Int, val hAlign: Int, val wrap: Boolean, val vAlign: Int, val rotation: Int,
        val indent: Int, val shrink: Boolean, val rtl: Boolean, val dg: IntArray, val icv: IntArray, val diag: Int,
        val pattern: Int, val fore: Int, val back: Int,
    ) {
        val ext = HashMap<Int, Int>()
    }

    internal class ObjRec(val offset: Int, val type: Int, val id: Int, val checked: Int, val record: BiffRecord) {
        var chart: IntRange? = null

        /** BIFF5 nesnesinin bağlantısı: sütun, 1/1024, satır, 1/256 (iki köşe). */
        var anchor5: IntArray? = null
    }

    internal class TxoRec(val offset: Int, val text: Any, val hAlign: Int, val vAlign: Int)

    internal class NoteRec(val row: Int, val col: Int, val shown: Boolean, val objId: Int)

    internal class Reader(raw: ByteArray, private val password: String?) {
        var s = BiffStream(raw)
        val biff8: Boolean
        var charset = biffCharset(1252)
        var date1904 = false
        val fonts = ArrayList<CellFont>()
        val formats = HashMap<Int, String>()
        private val xfs = ArrayList<Xf>()
        var palette: IntArray? = null
        var theme: IntArray = OFFICE_2007
        val sst = ArrayList<Any>()
        val sheetInfos = ArrayList<Triple<String, Int, Int>>()
        val externSheets = ArrayList<Int>()
        var internalSupbook = -1
        var blips: List<ERecord> = emptyList()
        var cells = 0
        var truncated = false
        var incomplete = false
        lateinit var styles: List<CellStyle>
        lateinit var defaultFont: CellFont
        var mdw = 7

        init {
            val bof = s.records.firstOrNull() ?: throw DocFormatException(Txt.docs.excelUnreadable)
            if (bof.type != BOF) throw DocFormatException(Txt.docs.excelUnreadable)
            biff8 = BiffStream.u16(s.data, bof.start) >= 0x0600
            val eof = s.records.indexOfFirst { it.type == EOF }.let { if (it < 0) s.records.size else it }
            val pass = s.records.subList(0, eof).firstOrNull { it.type == FILEPASS }
            if (pass != null) s = BiffStream(XlsCrypto.decrypt(s, pass, password, biff8))
        }

        val d: ByteArray get() = s.data

        fun read(): Workbook {
            globals()
            val sheets = ArrayList<Sheet>()
            for ((name, pos, flags) in sheetInfos) {
                val kind = flags shr 8
                if (kind == 6) continue
                val idx = recordAt(pos) ?: continue
                val sheet = runCatching { sheet(idx, name, flags and 0x3 != 0, kind == 2) }.getOrElse {
                    if (it is OutOfMemoryError) throw it
                    incomplete = true
                    null
                }
                if (sheet != null) {
                    sheets.add(sheet)
                    sheetsByName.putIfAbsent(name, sheet)
                }
            }
            if (sheets.isEmpty()) throw DocFormatException(Txt.docs.excelUnreadable)
            return Workbook(sheets, styles, date1904, "xls", defaultFont, incomplete = truncated || incomplete, theme = theme)
        }

        /** Akış konumundaki (BOF başlığı) kaydın sırası. */
        fun recordAt(pos: Int): Int? {
            val recs = s.records
            var lo = 0
            var hi = recs.size - 1
            while (lo <= hi) {
                val mid = (lo + hi) ushr 1
                val h = recs[mid].start - 4
                when {
                    h < pos -> lo = mid + 1
                    h > pos -> hi = mid - 1
                    else -> return if (recs[mid].type == BOF) mid else null
                }
            }
            return null
        }

        fun string8(r: BiffReader): String {
            val cch = r.u16()
            return if (biff8) r.chars(cch, r.u8()) else r.narrow(cch)
        }

        fun shortString(r: BiffReader): String {
            val cch = r.u8()
            return if (biff8) r.chars(cch, r.u8()) else r.narrow(cch)
        }

        fun reader(rec: BiffRecord): BiffReader = BiffReader(d, listOf(rec), charset)

        private fun globals() {
            val recs = s.records
            var i = 1
            val drawingGroup = ByteArrayOutputStream()
            var themeData: ByteArrayOutputStream? = null
            while (i < recs.size) {
                val r = recs[i]
                if (r.type == EOF) break
                val o = r.start
                when (r.type) {
                    CODEPAGE -> charset = biffCharset(BiffStream.u16(d, o))
                    PALETTE -> {
                        val n = BiffStream.u16(d, o)
                        val arr = IntArray(64) { IndexedColors.get(it) ?: -0x1000000 }
                        for (k in 0 until minOf(n, 56)) {
                            val p = o + 2 + 4 * k
                            arr[8 + k] = (BiffStream.u8(d, p) shl 16) or (BiffStream.u8(d, p + 1) shl 8) or BiffStream.u8(d, p + 2) or -0x1000000
                        }
                        palette = arr
                    }
                    THEME -> if (r.size > 16) {
                        themeData = ByteArrayOutputStream().also { it.write(d, o + 16, r.size - 16) }
                    }
                    CONTINUEFRT -> themeData?.let { if (recs[i - 1].type == THEME || recs[i - 1].type == CONTINUEFRT) it.write(d, o + 4, maxOf(0, r.size - 4)) }
                }
                i++
            }
            themeData?.let { readTheme(it.toByteArray()) }
            i = 1
            while (i < recs.size) {
                val r = recs[i]
                if (r.type == EOF) break
                val o = r.start
                when (r.type) {
                    DATEMODE -> date1904 = BiffStream.u16(d, o) == 1
                    FORMAT -> {
                        val rd = BiffReader(d, s.segments(r), charset)
                        val id = rd.u16()
                        val text = if (biff8) string8(rd) else shortString(rd)
                        formats[id] = text
                    }
                    FONT -> {
                        fonts.add(font(r))
                        fontCharsets.add(BiffStream.u8(d, r.start + 12))
                    }
                    XF -> xfs.add(if (biff8) xf8(o) else xf5(o))
                    XFEXT -> xfExt(r)
                    BOUNDSHEET -> {
                        val pos = BiffStream.i32(d, o)
                        val flags = BiffStream.u16(d, o + 4)
                        val rd = BiffReader(d, listOf(BiffRecord(r.type, o + 6, r.size - 6, r.index)), charset)
                        sheetInfos.add(Triple(shortString(rd), pos, flags))
                    }
                    SST -> if (biff8) sst(r)
                    SUPBOOK -> {
                        if (BiffStream.u16(d, o + 2) == 0x0401 && internalSupbook < 0) internalSupbook = supbooks
                        supbooks++
                    }
                    EXTERNSHEET -> if (biff8) {
                        val rd = BiffReader(d, s.segments(r), charset)
                        val n = rd.u16()
                        repeat(n) {
                            val book = rd.u16()
                            val first = rd.u16()
                            rd.u16()
                            externSheets.add(if (book == internalSupbook) first else -1)
                        }
                    }
                    MSODRAWINGGROUP -> for (seg in s.segments(r)) drawingGroup.write(d, seg.start, seg.size)
                }
                i++
            }
            if (drawingGroup.size() > 0) {
                val buf = drawingGroup.toByteArray()
                val dgg = Escher.record(buf, 0)
                blips = dgg?.child(Escher.BSTORE_CONTAINER)?.childrenOf(Escher.FBSE).orEmpty()
            }
            if (fonts.isEmpty()) fonts.add(CellFont("Arial", 10f))
            defaultFont = fonts[0]
            mdw = XlsxReader.maxDigitWidth(defaultFont)
            styles = xfs.map { style(it) }.ifEmpty { listOf(CellStyle(font = defaultFont)) }
        }

        private var supbooks = 0

        private fun readTheme(zip: ByteArray) {
            runCatching {
                val pkg = OpcPackage.open(zip)
                val path = pkg.names.firstOrNull { it.endsWith("theme1.xml") } ?: pkg.names.firstOrNull { it.contains("theme/theme") && it.endsWith(".xml") }
                path?.let { pkg.xml(it) }?.let { theme = SheetColors.themeColors(Theme.parse(it)) }
            }
        }

        private val fontCharsets = ArrayList<Int>()

        /** BIFF5 hücre yazısının kodlaması: hücre yazı tipinin karakter kümesi, yoksa kod sayfası. */
        private fun charsetFor(xf: Int): java.nio.charset.Charset {
            val f = xfs.getOrNull(xf)?.font ?: return charset
            val cs = fontCharsets.getOrNull(if (f < 4) f else f - 1) ?: return charset
            val page = when (cs) {
                128 -> 932; 129 -> 949; 134 -> 936; 136 -> 950; 161 -> 1253; 162 -> 1254; 163 -> 1258; 177 -> 1255
                178 -> 1256; 186 -> 1257; 204 -> 1251; 222 -> 874; 238 -> 1250; else -> return charset
            }
            return biffCharset(page)
        }

        /** Yazı tipi sırası (4 hiç kullanılmaz). */
        fun fontAt(ifnt: Int): CellFont = fonts.getOrNull(if (ifnt < 4) ifnt else ifnt - 1) ?: fonts.firstOrNull() ?: CellFont("Arial", 10f)

        fun color(icv: Int): Int? = when (icv) {
            0x40, 0x7FFF, 0x51, 0x4D, 0x4E -> null
            0x41, 0x50 -> -1
            else -> IndexedColors.get(icv, palette)
        }

        private fun font(r: BiffRecord): CellFont {
            val o = r.start
            val height = BiffStream.u16(d, o) / 20f
            val grbit = BiffStream.u16(d, o + 2)
            val icv = BiffStream.u16(d, o + 4)
            val bls = BiffStream.u16(d, o + 6)
            val sss = BiffStream.u16(d, o + 8)
            val uls = BiffStream.u8(d, o + 10)
            val rd = BiffReader(d, listOf(BiffRecord(r.type, o + 14, maxOf(0, r.size - 14), r.index)), charset)
            val name = runCatching { shortString(rd) }.getOrDefault("Arial").ifEmpty { "Arial" }
            return CellFont(
                name, if (height > 0f) height else 10f, bold = bls >= 600, italic = grbit and 0x02 != 0,
                underline = when (uls) { 1, 0x21 -> Underline.Single; 2, 0x22 -> Underline.Double; else -> Underline.None },
                strike = grbit and 0x08 != 0, color = color(icv),
                vertAlign = when (sss) { 1 -> VertAlign.Super; 2 -> VertAlign.Sub; else -> VertAlign.Baseline },
                outline = grbit and 0x10 != 0, shadow = grbit and 0x20 != 0,
            )
        }

        private fun xf8(o: Int): Xf {
            val align = BiffStream.u8(d, o + 6)
            val rot = BiffStream.u8(d, o + 7)
            val ind = BiffStream.u8(d, o + 8)
            val b1 = BiffStream.i32(d, o + 10)
            val b2 = BiffStream.i32(d, o + 14)
            val c = BiffStream.u16(d, o + 18)
            val dg = intArrayOf(b1 and 0xF, (b1 shr 4) and 0xF, (b1 shr 8) and 0xF, (b1 shr 12) and 0xF)
            val icv = intArrayOf((b1 shr 16) and 0x7F, (b1 shr 23) and 0x7F, b2 and 0x7F, (b2 shr 7) and 0x7F, (b2 shr 14) and 0x7F)
            return Xf(
                font = BiffStream.u16(d, o), format = BiffStream.u16(d, o + 2), hAlign = align and 7, wrap = align and 8 != 0,
                vAlign = (align shr 4) and 7, rotation = rot, indent = ind and 0xF, shrink = ind and 0x10 != 0,
                rtl = (ind shr 6) and 3 == 2, dg = dg + intArrayOf((b2 shr 21) and 0xF), icv = icv, diag = (b1 ushr 30) and 3,
                pattern = (b2 ushr 26) and 0x3F, fore = c and 0x7F, back = (c shr 7) and 0x7F,
            )
        }

        private fun xf5(o: Int): Xf {
            val align = BiffStream.u8(d, o + 6)
            val ori = BiffStream.u8(d, o + 7) and 3
            val a = BiffStream.i32(d, o + 8)
            val b = BiffStream.i32(d, o + 12)
            val dg = intArrayOf((b shr 3) and 7, (b shr 6) and 7, b and 7, (a shr 22) and 7, 0)
            val icv = intArrayOf((b shr 16) and 0x7F, (b shr 23) and 0x7F, (b shr 9) and 0x7F, (a ushr 25) and 0x7F, 0)
            return Xf(
                font = BiffStream.u16(d, o), format = BiffStream.u16(d, o + 2), hAlign = align and 7, wrap = align and 8 != 0,
                vAlign = (align shr 4) and 7, rotation = when (ori) { 1 -> 255; 2 -> 90; 3 -> 180; else -> 0 }, indent = 0,
                shrink = false, rtl = false, dg = dg, icv = icv, diag = 0, pattern = (a shr 16) and 0x3F, fore = a and 0x7F,
                back = (a shr 7) and 0x7F,
            )
        }

        private fun xfExt(r: BiffRecord) {
            val o = r.start
            if (r.size < 20) return
            val ixfe = BiffStream.u16(d, o + 14)
            val n = BiffStream.u16(d, o + 18)
            var p = o + 20
            val xf = xfs.getOrNull(ixfe) ?: return
            repeat(n) {
                if (p + 4 > r.end) return
                val type = BiffStream.u16(d, p)
                val cb = BiffStream.u16(d, p + 2)
                if (cb < 4) return
                if (type in 4..13 && type != 6 && type != 12 && cb >= 12) fullColor(p + 4)?.let { xf.ext[type] = it }
                p += cb
            }
        }

        /** FullColorExt: tür (1 palet, 2 RGB, 3 tema), açma/koyulaştırma ve değer. */
        fun fullColor(p: Int): Int? {
            val type = BiffStream.u16(d, p)
            val tint = BiffStream.i16(d, p + 2) / 32767.0
            val v = BiffStream.i32(d, p + 4)
            val base = when (type) {
                1 -> color(v)
                2 -> ((v and 0xFF) shl 16) or (v and 0xFF00) or ((v shr 16) and 0xFF) or -0x1000000
                3 -> theme.getOrNull(v)
                else -> null
            } ?: return null
            return if (tint != 0.0) SheetColors.tint(base, tint) else base
        }

        private fun style(x: Xf): CellStyle {
            var font = fontAt(x.font)
            x.ext[13]?.let { font = font.with(color = it) }
            fun edge(k: Int, ext: Int): Edge? {
                val kind = lineKind(x.dg[k]) ?: return null
                return Edge(kind, x.ext[ext] ?: color(x.icv[k]) ?: -0x1000000)
            }
            val diag = lineKind(x.dg.getOrElse(4) { 0 })?.let { Edge(it, x.ext[11] ?: color(x.icv[4]) ?: -0x1000000) }
            val borders = CellBorders(
                left = edge(0, 9), right = edge(1, 10), top = edge(2, 7), bottom = edge(3, 8),
                diagonalUp = diag?.takeIf { x.diag and 2 != 0 }, diagonalDown = diag?.takeIf { x.diag and 1 != 0 },
            ).takeIf { !it.isEmpty }
            val fore = x.ext[4] ?: color(x.fore)
            val back = x.ext[5] ?: color(x.back)
            val fill = when (x.pattern) {
                0 -> null
                1 -> CellFill.Solid(fore ?: -0x1000000)
                else -> PATTERNS.getOrNull(x.pattern)?.let { CellFill.Pattern(it, fore ?: -0x1000000, back ?: -1) }
            }
            return CellStyle(
                font = font, fill = fill, borders = borders, format = formatCode(x.format),
                hAlign = when (x.hAlign) {
                    1 -> HAlign.Left; 2 -> HAlign.Center; 3 -> HAlign.Right; 4 -> HAlign.Fill; 5 -> HAlign.Justify
                    6 -> HAlign.CenterAcross; 7 -> HAlign.Distributed; else -> HAlign.General
                },
                vAlign = when (x.vAlign) { 0 -> VAlign.Top; 1 -> VAlign.Center; 3 -> VAlign.Justify; 4 -> VAlign.Distributed; else -> VAlign.Bottom },
                wrap = x.wrap, indent = x.indent, rotation = if (x.rotation in 0..180 || x.rotation == 255) x.rotation else 0,
                shrink = x.shrink, rtl = x.rtl,
            )
        }

        /** Hücre biçiminin sayı biçimi. */
        fun styleFormat(xf: Int): String? = styles.getOrNull(xf)?.format

        fun formatCode(id: Int): String? = (formats[id] ?: if (id == 0) null else NumberFormat.builtin(id))?.takeIf { !it.equals("General", true) }

        private fun sst(r: BiffRecord) {
            val rd = BiffReader(d, s.segments(r), charset)
            rd.skip(4)
            val n = rd.i32()
            for (k in 0 until n) {
                if (rd.remaining < 3) break
                sst.add(richString(rd))
            }
        }

        /** XLUnicodeRichExtendedString: düz ya da biçimli yazı. */
        fun richString(rd: BiffReader): Any {
            val cch = rd.u16()
            val flags = rd.u8()
            val runs = if (flags and 8 != 0) rd.u16() else 0
            val ext = if (flags and 4 != 0) rd.i32() else 0
            val text = rd.chars(cch, flags)
            val fmt = ArrayList<Pair<Int, Int>>(runs)
            repeat(runs) { fmt.add(rd.u16() to rd.u16()) }
            if (ext > 0) rd.skip(ext)
            return rich(text, fmt)
        }

        /** (karakter sırası, yazı tipi) parçalarıyla biçimli yazı. */
        fun rich(text: String, runs: List<Pair<Int, Int>>): Any {
            if (runs.isEmpty()) return text
            val out = ArrayList<Pair<String, CellFont?>>()
            val sorted = runs.filter { it.first in 0..text.length }.sortedBy { it.first }
            if (sorted.isEmpty()) return text
            if (sorted[0].first > 0) out.add(text.substring(0, sorted[0].first) to null)
            for ((k, run) in sorted.withIndex()) {
                val end = sorted.getOrNull(k + 1)?.first ?: text.length
                if (end > run.first) out.add(text.substring(run.first, end) to fontAt(run.second))
            }
            return if (out.isEmpty()) text else RichText(out)
        }

        fun columnPoints(chars: Double): Float {
            val px = ((256 * chars + (128 / mdw)) / 256 * mdw).toInt()
            return px * 0.75f
        }

        private val sheetsByName = HashMap<String, Sheet>()

        /** Okunmuş sayfa (grafiklerin hücre başvuruları için; çizim anında hepsi okunmuştur). */
        fun sheetByName(name: String): Sheet? = sheetsByName[name]

        /** Sayfa adı: 3 boyutlu başvurunun EXTERNSHEET sırasından. */
        fun sheetName(ixti: Int): String? = externSheets.getOrNull(ixti)?.takeIf { it >= 0 }?.let { sheetInfos.getOrNull(it)?.first }

        private class RowAcc(val index: Int) {
            var height: Float? = null
            var hidden = false
            var style: Int? = null
            val cells = ArrayList<Cell>()
        }

        private fun sheet(start: Int, name: String, hidden: Boolean, chart: Boolean): Sheet? {
            val recs = s.records
            val dt = BiffStream.u16(d, recs[start].start + 2)
            if (dt == 0x20 || chart) return chartSheet(start, name, hidden)
            if (dt != 0x10 && dt != 0x40 && dt != 0x00) return null
            val rows = HashMap<Int, RowAcc>()
            fun row(r: Int) = rows.getOrPut(r) { RowAcc(r) }
            val columns = ArrayList<ColumnInfo>()
            val merges = ArrayList<CellRange>()
            var defaultWidth: Float? = null
            var standardWidth: Float? = null
            var defaultHeight: Float? = null
            var rowsHidden = false
            var showGrid = true
            var rtl = false
            var showZeros = true
            var gridColor: Int? = null
            var tabColor: Int? = null
            var pending: Triple<Int, Int, Int>? = null
            val notes = ArrayList<NoteRec>()
            val conds = ArrayList<CondFormat>()
            val drawing = ByteArrayOutputStream()
            val objs = ArrayList<ObjRec>()
            val txos = ArrayList<TxoRec>()
            var lastType = 0
            fun add(r: Int, c: Int, xf: Int, v: Any?) {
                if (r !in 0 until SheetLayout.MAX_ROWS || c !in 0 until SheetLayout.MAX_COLS) return
                if (cells >= XlsxReader.MAX_CELLS) {
                    truncated = true
                    return
                }
                cells++
                row(r).cells.add(Cell(c, xf, v))
            }
            var i = start + 1
            while (i < recs.size) {
                val r = recs[i]
                val o = r.start
                when (r.type) {
                    EOF -> break
                    BOF -> {
                        var depth = 1
                        var j = i + 1
                        while (j < recs.size && depth > 0) {
                            when (recs[j].type) { BOF -> depth++; EOF -> depth-- }
                            j++
                        }
                        objs.lastOrNull()?.takeIf { it.type == 5 && it.chart == null }?.chart = i until j
                        i = j
                        lastType = EOF
                        continue
                    }
                    ROW -> {
                        val ra = row(BiffStream.u16(d, o))
                        val h = BiffStream.u16(d, o + 6)
                        val flags = BiffStream.u16(d, o + 12)
                        if (h and 0x8000 == 0) ra.height = (h and 0x7FFF) / 20f
                        ra.hidden = flags and 0x20 != 0
                        if (flags and 0x80 != 0) ra.style = BiffStream.u16(d, o + 14) and 0xFFF
                    }
                    COLINFO -> {
                        val first = BiffStream.u16(d, o)
                        val last = minOf(BiffStream.u16(d, o + 2), SheetLayout.MAX_COLS - 1)
                        val width = BiffStream.u16(d, o + 4)
                        val xf = BiffStream.u16(d, o + 6)
                        val flags = BiffStream.u16(d, o + 8)
                        if (first <= last) columns.add(ColumnInfo(first, last, columnPoints(width / 256.0), flags and 1 != 0, xf.takeIf { it != 15 && it < styles.size }))
                    }
                    DEFCOLWIDTH -> defaultWidth = (ceil((BiffStream.u16(d, o) * mdw + 5) / 8.0) * 8 * 0.75).toFloat()
                    STANDARDWIDTH -> standardWidth = columnPoints(BiffStream.u16(d, o) / 256.0)
                    DEFAULTROWHEIGHT -> {
                        val flags = BiffStream.u16(d, o)
                        val h = BiffStream.u16(d, o + 2)
                        rowsHidden = flags and 2 != 0
                        if (h in 1..8192) defaultHeight = h / 20f
                    }
                    WINDOW2 -> {
                        val g = BiffStream.u16(d, o)
                        showGrid = g and 0x02 != 0
                        showZeros = g and 0x10 != 0
                        rtl = g and 0x40 != 0
                        if (g and 0x20 == 0 && r.size >= 10) {
                            gridColor = if (biff8) color(BiffStream.u16(d, o + 6)) else BiffStream.i32(d, o + 6).let { v ->
                                ((v and 0xFF) shl 16) or (v and 0xFF00) or ((v shr 16) and 0xFF) or -0x1000000
                            }
                        }
                    }
                    SHEETEXT -> if (r.size >= 20) {
                        val icv = BiffStream.i32(d, o + 16) and 0x7F
                        if (icv != 0x7F) tabColor = color(icv)
                    }
                    MERGEDCELLS -> {
                        val n = BiffStream.u16(d, o)
                        for (k in 0 until n) {
                            val p = o + 2 + 8 * k
                            if (p + 8 > r.end) break
                            merges.add(CellRange(BiffStream.u16(d, p), BiffStream.u16(d, p + 4), BiffStream.u16(d, p + 2), BiffStream.u16(d, p + 6)))
                        }
                    }
                    BLANK -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), BiffStream.u16(d, o + 4), null)
                    MULBLANK -> {
                        val rw = BiffStream.u16(d, o)
                        val first = BiffStream.u16(d, o + 2)
                        val n = (r.size - 6) / 2
                        for (k in 0 until n) add(rw, first + k, BiffStream.u16(d, o + 4 + 2 * k), null)
                    }
                    NUMBER -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), BiffStream.u16(d, o + 4), BiffStream.f64(d, o + 6))
                    RK -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), BiffStream.u16(d, o + 4), rk(BiffStream.i32(d, o + 6)))
                    MULRK -> {
                        val rw = BiffStream.u16(d, o)
                        val first = BiffStream.u16(d, o + 2)
                        val n = (r.size - 6) / 6
                        for (k in 0 until n) {
                            val p = o + 4 + 6 * k
                            add(rw, first + k, BiffStream.u16(d, p), rk(BiffStream.i32(d, p + 2)))
                        }
                    }
                    LABELSST -> add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), BiffStream.u16(d, o + 4), sst.getOrNull(BiffStream.i32(d, o + 6)) ?: "")
                    LABEL, RSTRING -> {
                        val rd = BiffReader(d, s.segments(r), charset)
                        val rw = rd.u16()
                        val col = rd.u16()
                        val xf = rd.u16()
                        val text = if (biff8) string8(rd) else String(rd.bytes(rd.u16()), charsetFor(xf))
                        var value: Any = text
                        if (r.type == RSTRING) {
                            val runs = ArrayList<Pair<Int, Int>>()
                            if (biff8) repeat(rd.u16()) { runs.add(rd.u16() to rd.u16()) } else repeat(rd.u8()) { runs.add(rd.u8() to rd.u8()) }
                            value = rich(text, runs)
                        }
                        add(rw, col, xf, value)
                    }
                    BOOLERR -> {
                        val v = BiffStream.u8(d, o + 6)
                        val err = BiffStream.u8(d, o + 7) != 0
                        add(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), BiffStream.u16(d, o + 4), if (err) CellError(XlsFormula.ERRORS[v] ?: "#N/A") else v != 0)
                    }
                    FORMULA, FORMULA_OLD -> {
                        val rw = BiffStream.u16(d, o)
                        val col = BiffStream.u16(d, o + 2)
                        val xf = BiffStream.u16(d, o + 4)
                        pending = null
                        if (BiffStream.u16(d, o + 12) == 0xFFFF) {
                            when (BiffStream.u8(d, o + 6)) {
                                0 -> pending = Triple(rw, col, xf)
                                1 -> add(rw, col, xf, BiffStream.u8(d, o + 8) != 0)
                                2 -> add(rw, col, xf, CellError(XlsFormula.ERRORS[BiffStream.u8(d, o + 8)] ?: "#N/A"))
                                else -> add(rw, col, xf, "")
                            }
                        } else add(rw, col, xf, BiffStream.f64(d, o + 6))
                    }
                    STRING -> pending?.let { (rw, col, xf) ->
                        val rd = BiffReader(d, s.segments(r), charset)
                        add(rw, col, xf, string8(rd))
                        pending = null
                    }
                    NOTE -> if (biff8 && r.size >= 8) {
                        notes.add(NoteRec(BiffStream.u16(d, o), BiffStream.u16(d, o + 2), BiffStream.u16(d, o + 4) and 2 != 0, BiffStream.u16(d, o + 6)))
                    } else if (!biff8) {
                        val rw = BiffStream.u16(d, o)
                        if (rw != 0xFFFF) notes.add(NoteRec(rw, BiffStream.u16(d, o + 2), false, -1))
                    }
                    CONDFMT -> condFormat(i)?.let { conds.add(it) }
                    MSODRAWING -> drawing.write(d, o, r.size)
                    BiffStream.CONTINUE -> if (lastType == MSODRAWING) drawing.write(d, o, r.size)
                    OBJ -> if (biff8) obj(r, drawing.size())?.let { objs.add(it) } else if (r.size >= 26) {
                        objs.add(ObjRec(0, BiffStream.u16(d, o + 4), BiffStream.u16(d, o + 6), 0, r).also { ob ->
                            ob.anchor5 = IntArray(8) { k -> BiffStream.u16(d, o + 10 + 2 * k) }
                        })
                    }
                    TXO -> if (biff8) txo(i, drawing.size())?.let { txos.add(it) }
                }
                if (r.type != BiffStream.CONTINUE) lastType = r.type
                i++
            }
            val list = rows.values.filter { it.cells.isNotEmpty() || it.height != null || it.hidden || it.style != null }.sortedBy { it.index }.map { ra ->
                if (ra.cells.size > 1 && (1 until ra.cells.size).any { ra.cells[it].col <= ra.cells[it - 1].col }) {
                    ra.cells.sortBy { it.col }
                    val dedup = ArrayList<Cell>(ra.cells.size)
                    for (c in ra.cells) if (dedup.isNotEmpty() && dedup.last().col == c.col) dedup[dedup.size - 1] = c else dedup.add(c)
                    Row(ra.index, ra.height, ra.hidden, ra.style, dedup)
                } else Row(ra.index, ra.height, ra.hidden, ra.style, ra.cells)
            }
            val defWidth = standardWidth ?: defaultWidth ?: (ceil((8 * mdw + 5) / 8.0) * 8 * 0.75).toFloat()
            val defHeight = defaultHeight ?: XlsxReader.defaultRowHeight(defaultFont)
            val noteKeys = notes.map { CellRange.key(it.row, it.col) }.toHashSet()
            val colWidth: (Int) -> Float = { c ->
                val info = columns.lastOrNull { c in it.first..it.last }
                if (info?.hidden == true) 0f else info?.width ?: defWidth
            }
            val rowHeight: (Int) -> Float = { rr ->
                val ra = rows[rr]
                if (ra?.hidden == true) 0f else ra?.height ?: if (rowsHidden) 0f else defHeight
            }
            val objects = if (!biff8) {
                objs.mapNotNull { ob ->
                    val a = ob.anchor5 ?: return@mapNotNull null
                    val range = ob.chart?.takeIf { ob.type == 5 } ?: return@mapNotNull null
                    val chart = XlsChart(this, range)
                    val anchor = Anchor.TwoCell(
                        a[0], a[1].coerceIn(0, 1024) / 1024f * colWidth(a[0]), a[2], a[3].coerceIn(0, 256) / 256f * rowHeight(a[2]),
                        a[4], a[5].coerceIn(0, 1024) / 1024f * colWidth(a[4]), a[6], a[7].coerceIn(0, 256) / 256f * rowHeight(a[6]),
                    )
                    SheetObject(anchor) { w, h -> chart.render(w, h) }
                }
            } else if (drawing.size() > 0 || objs.isNotEmpty()) {
                val draw = XlsDrawing(this, drawing.toByteArray(), objs, txos, notes)
                runCatching { draw.objects(colWidth, rowHeight) }.getOrElse {
                    if (it is OutOfMemoryError) throw it
                    incomplete = true
                    emptyList()
                }
            } else emptyList()
            return Sheet(
                name = name, hidden = hidden, rows = list, columns = columns, defaultColumnWidth = defWidth,
                defaultRowHeight = defHeight, merges = merges, showGrid = showGrid, rightToLeft = rtl, objects = objects,
                condFormats = conds, comments = noteKeys, tabColor = tabColor, gridColor = gridColor, showZeros = showZeros,
                defaultRowsHidden = rowsHidden,
            )
        }

        private fun chartSheet(start: Int, name: String, hidden: Boolean): Sheet? {
            val recs = s.records
            var depth = 0
            var j = start
            while (j < recs.size) {
                when (recs[j].type) { BOF -> depth++; EOF -> depth-- }
                j++
                if (depth == 0) break
            }
            val chart = XlsChart(this, start until j)
            val size = chart.size() ?: (648f to 432f)
            val w = size.first.takeIf { it > 36f } ?: 648f
            val h = size.second.takeIf { it > 36f } ?: 432f
            return Sheet(
                name, hidden, emptyList(), emptyList(), defaultColumnWidth = 48f, defaultRowHeight = 15f, showGrid = false,
                chart = SheetObject(Anchor.Absolute(0f, 0f, w, h)) { cw, ch -> chart.render(cw, ch) },
            )
        }

        private fun rk(v: Int): Double {
            val num = if (v and 2 != 0) (v shr 2).toDouble() else java.lang.Double.longBitsToDouble((v.toLong() and 0xFFFFFFFCL) shl 32)
            return if (v and 1 != 0) num / 100 else num
        }

        private fun obj(r: BiffRecord, offset: Int): ObjRec? {
            var p = r.start
            var type = -1
            var id = 0
            var checked = 0
            while (p + 4 <= r.end) {
                val ft = BiffStream.u16(d, p)
                val cb = BiffStream.u16(d, p + 2)
                if (ft == 0x15) {
                    type = BiffStream.u16(d, p + 4)
                    id = BiffStream.u16(d, p + 6)
                } else if (ft == 0x12) {
                    checked = BiffStream.u16(d, p + 4)
                } else if (ft == 0x00 || ft == 0x13) break
                p += 4 + cb
            }
            return if (type < 0) null else ObjRec(offset, type, id, checked, r)
        }

        /** TXO: hizalama, ardından CONTINUE'larda yazı ve biçim parçaları. */
        private fun txo(index: Int, offset: Int): TxoRec? {
            val recs = s.records
            val r = recs[index]
            val o = r.start
            val grbit = BiffStream.u16(d, o)
            val cch = BiffStream.u16(d, o + 10)
            val cbRuns = BiffStream.u16(d, o + 12)
            val conts = ArrayList<BiffRecord>()
            var j = index + 1
            while (j < recs.size && recs[j].type == BiffStream.CONTINUE) conts.add(recs[j++])
            var text = ""
            val runs = ArrayList<Pair<Int, Int>>()
            if (cch > 0 && conts.isNotEmpty()) {
                val rd = BiffReader(d, conts, charset)
                val flags = rd.u8()
                text = rd.chars(cch, flags)
                val n = cbRuns / 8
                for (k in 0 until n) {
                    if (rd.remaining < 8) break
                    val ich = rd.u16()
                    val ifnt = rd.u16()
                    rd.skip(4)
                    if (ich < cch) runs.add(ich to ifnt)
                }
            }
            val value = rich(text, runs)
            return TxoRec(offset, value, (grbit shr 1) and 7, (grbit shr 4) and 7)
        }

        /** CONDFMT ve ardındaki CF kayıtları. */
        private fun condFormat(index: Int): CondFormat? {
            val recs = s.records
            val r = recs[index]
            val o = r.start
            val count = BiffStream.u16(d, o)
            val n = BiffStream.u16(d, o + 12)
            val ranges = ArrayList<CellRange>()
            for (k in 0 until n) {
                val p = o + 14 + 8 * k
                if (p + 8 > r.end) break
                ranges.add(CellRange(BiffStream.u16(d, p), BiffStream.u16(d, p + 4), BiffStream.u16(d, p + 2), BiffStream.u16(d, p + 6)))
            }
            if (ranges.isEmpty()) return null
            val top = ranges.minOf { it.r1 }
            val left = ranges.minOf { it.c1 }
            val rules = ArrayList<CondRule>()
            var j = index + 1
            var priority = 1
            while (j < recs.size && recs[j].type == CF && rules.size < count) {
                cfRule(recs[j], top, left, priority++)?.let { rules.add(it) }
                j++
            }
            return if (rules.isEmpty()) null else CondFormat(ranges, rules)
        }

        private fun cfRule(r: BiffRecord, top: Int, left: Int, priority: Int): CondRule? {
            val o = r.start
            val ct = BiffStream.u8(d, o)
            val cp = BiffStream.u8(d, o + 1)
            val cce1 = BiffStream.u16(d, o + 2)
            val cce2 = BiffStream.u16(d, o + 4)
            val dxfStart = o + 6
            val (dxf, dxfEnd) = dxfn(dxfStart, r.end)
            val f = XlsFormula(::sheetName, top, left)
            val t1 = if (cce1 > 0) f.text(d, dxfEnd, cce1) ?: return null else null
            val t2 = if (cce2 > 0) f.text(d, dxfEnd + cce1, cce2) ?: return null else null
            return when (ct) {
                1 -> CondRule(
                    "cellIs", priority, stop = true, dxf = dxf,
                    operator = when (cp) {
                        1 -> "between"; 2 -> "notBetween"; 3 -> "equal"; 4 -> "notEqual"; 5 -> "greaterThan"; 6 -> "lessThan"
                        7 -> "greaterThanOrEqual"; 8 -> "lessThanOrEqual"; else -> return null
                    },
                    formulas = listOfNotNull(t1, t2),
                )
                2 -> CondRule("expression", priority, stop = true, dxf = dxf, formulas = listOfNotNull(t1))
                else -> null
            }
        }

        /** DXFN: koşullu biçimin farkları (sayı biçimi, yazı, kenarlık, dolgu); bitiş konumuyla. */
        private fun dxfn(o: Int, limit: Int): Pair<DiffStyle, Int> {
            val flags = BiffStream.i32(d, o)
            val flags2 = BiffStream.u16(d, o + 4)
            var p = o + 6
            fun on(bit: Int) = flags and (1 shl bit) != 0
            var format: String? = null
            var bold: Boolean? = null
            var italic: Boolean? = null
            var strike: Boolean? = null
            var underline: Underline? = null
            var color: Int? = null
            var fill: CellFill? = null
            var borders: CellBorders? = null
            if (on(25)) {
                if (flags2 and 1 != 0) {
                    val cb = BiffStream.u16(d, p)
                    val rd = BiffReader(d, listOf(BiffRecord(0, p + 2, maxOf(0, minOf(cb, limit - p) - 2), 0)), charset)
                    format = runCatching { string8(rd) }.getOrNull()
                    p += cb
                } else {
                    format = formatCode(BiffStream.u8(d, p + 1))
                    p += 2
                }
            }
            if (on(26) && p + 118 <= limit) {
                val ts = BiffStream.i32(d, p + 68)
                val bls = BiffStream.u16(d, p + 72)
                val uls = BiffStream.u8(d, p + 76)
                val icv = BiffStream.i32(d, p + 80)
                val tsNinch = BiffStream.i32(d, p + 88)
                val ulsNinch = BiffStream.i32(d, p + 96)
                val blsNinch = BiffStream.i32(d, p + 100)
                if (tsNinch and 2 == 0) italic = ts and 2 != 0
                if (tsNinch and 0x80 == 0) strike = ts and 0x80 != 0
                if (blsNinch == 0) bold = bls >= 600
                if (ulsNinch == 0) underline = when (uls) { 1, 0x21 -> Underline.Single; 2, 0x22 -> Underline.Double; else -> Underline.None }
                if (icv != -1) color = color(icv)
                p += 118
            }
            if (on(27)) p += 8
            if (on(28) && p + 8 <= limit) {
                val a = BiffStream.i32(d, p)
                val b = BiffStream.i32(d, p + 4)
                fun e(dg: Int, icv: Int, ninch: Int): Edge? = if (on(ninch)) null else lineKind(dg)?.let { Edge(it, color(icv) ?: -0x1000000) }
                borders = CellBorders(
                    left = e(a and 0xF, (a shr 16) and 0x7F, 10), right = e((a shr 4) and 0xF, (a shr 23) and 0x7F, 11),
                    top = e((a shr 8) and 0xF, b and 0x7F, 12), bottom = e((a shr 12) and 0xF, (b shr 7) and 0x7F, 13),
                ).takeIf { !it.isEmpty }
                p += 8
            }
            if (on(29) && p + 4 <= limit) {
                val fls = (BiffStream.u16(d, p) shr 10) and 0x3F
                val c = BiffStream.u16(d, p + 2)
                val fore = if (on(17)) null else color(c and 0x7F)
                val back = if (on(18)) null else color((c shr 7) and 0x7F)
                fill = when {
                    !on(16) && fls == 0 -> null
                    on(16) || fls == 1 -> (back ?: fore)?.let { CellFill.Solid(it) }
                    else -> PATTERNS.getOrNull(fls)?.let { CellFill.Pattern(it, fore ?: -0x1000000, back) }
                }
                p += 4
            }
            if (on(30)) p += 2
            return DiffStyle(bold, italic, underline, strike, color, fill, borders, format) to p
        }

        fun image(index: Int): ImageRef? = blips.getOrNull(index - 1)?.let { Blips.fromFbse(it, null) }
    }

    private fun lineKind(dg: Int): LineKind? = when (dg) {
        1 -> LineKind.Thin; 2 -> LineKind.Medium; 3 -> LineKind.Dashed; 4 -> LineKind.Dotted; 5 -> LineKind.Thick
        6 -> LineKind.Double; 7 -> LineKind.Hair; 8 -> LineKind.MediumDashed; 9 -> LineKind.DashDot
        10 -> LineKind.MediumDashDot; 11 -> LineKind.DashDotDot; 12 -> LineKind.MediumDashDotDot; 13 -> LineKind.SlantDashDot
        else -> null
    }

    private val PATTERNS = listOf(
        "none", "solid", "mediumGray", "darkGray", "lightGray", "darkHorizontal", "darkVertical", "darkDown", "darkUp",
        "darkGrid", "darkTrellis", "lightHorizontal", "lightVertical", "lightDown", "lightUp", "lightGrid", "lightTrellis",
        "gray125", "gray0625",
    )
}
