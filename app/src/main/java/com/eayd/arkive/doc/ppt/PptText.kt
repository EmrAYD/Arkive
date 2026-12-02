package com.eayd.arkive.doc.ppt

import com.eayd.arkive.doc.drawingml.TextBody
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.BreakInline
import com.eayd.arkive.doc.flow.BreakKind
import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.LabelSuffix
import com.eayd.arkive.doc.flow.LineRule
import com.eayd.arkive.doc.flow.LineSpacing
import com.eayd.arkive.doc.flow.ListLabel
import com.eayd.arkive.doc.flow.ObjectInline
import com.eayd.arkive.doc.flow.ParaStyle
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.TabAlign
import com.eayd.arkive.doc.flow.TabInline
import com.eayd.arkive.doc.flow.TabStop
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.Underline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.font.SymbolFonts
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import kotlin.math.max

/** Paragraf ya da yazı biçimi özellikleri (TextPFException / TextCFException); yalnızca dosyada olanlar. */
internal class TextProps(val values: Map<Key, Any>) {
    operator fun get(k: Key): Any? = values[k]

    enum class Key {
        HasBullet, BulletHasFont, BulletHasColor, BulletHasSize, BulletChar, BulletFont, BulletSize, BulletColor,
        Align, LineSpacing, SpaceBefore, SpaceAfter, LeftMargin, Indent, DefaultTab, Tabs,
        Bold, Italic, Underline, Shadow, Emboss, Font, Size, Color, Position, Pp9,
    }

    companion object {
        val EMPTY = TextProps(emptyMap())

        /** TextPFException; dönüş: özellikler ve sonraki konum. */
        fun paragraph(r: PRecord, at: Int): Pair<TextProps, Int> {
            val m = HashMap<Key, Any>()
            var o = at
            val masks = r.i32(o)
            o += 4
            fun has(bit: Int) = masks and (1 shl bit) != 0
            if (masks and 0xF != 0) {
                val flags = r.u16(o)
                o += 2
                if (has(0)) m[Key.HasBullet] = flags and 1 != 0
                if (has(1)) m[Key.BulletHasFont] = flags and 2 != 0
                if (has(2)) m[Key.BulletHasColor] = flags and 4 != 0
                if (has(3)) m[Key.BulletHasSize] = flags and 8 != 0
            }
            if (has(7)) { m[Key.BulletChar] = r.u16(o); o += 2 }
            if (has(4)) { m[Key.BulletFont] = r.u16(o); o += 2 }
            if (has(6)) { m[Key.BulletSize] = r.i16(o); o += 2 }
            if (has(5)) { m[Key.BulletColor] = r.i32(o); o += 4 }
            if (has(11)) { m[Key.Align] = r.u16(o); o += 2 }
            if (has(12)) { m[Key.LineSpacing] = r.i16(o); o += 2 }
            if (has(13)) { m[Key.SpaceBefore] = r.i16(o); o += 2 }
            if (has(14)) { m[Key.SpaceAfter] = r.i16(o); o += 2 }
            if (has(8)) { m[Key.LeftMargin] = r.i16(o); o += 2 }
            if (has(10)) { m[Key.Indent] = r.i16(o); o += 2 }
            if (has(15)) { m[Key.DefaultTab] = r.u16(o); o += 2 }
            if (has(20)) {
                val n = r.u16(o).coerceAtMost(64)
                o += 2
                m[Key.Tabs] = (0 until n).map { k -> r.i16(o + 4 * k) to r.u16(o + 4 * k + 2) }
                o += 4 * n
            }
            if (has(16)) o += 2
            if (masks and 0xE0000 != 0) o += 2
            if (has(21)) o += 2
            return TextProps(m) to o
        }

        /** TextCFException; dönüş: özellikler ve sonraki konum. */
        fun character(r: PRecord, at: Int): Pair<TextProps, Int> {
            val m = HashMap<Key, Any>()
            var o = at
            val masks = r.i32(o)
            o += 4
            fun has(bit: Int) = masks and (1 shl bit) != 0
            if (masks and 0xFFFF != 0) {
                val style = r.u16(o)
                o += 2
                if (has(0)) m[Key.Bold] = style and 1 != 0
                if (has(1)) m[Key.Italic] = style and 2 != 0
                if (has(2)) m[Key.Underline] = style and 4 != 0
                if (has(4)) m[Key.Shadow] = style and 0x10 != 0
                if (has(9)) m[Key.Emboss] = style and 0x200 != 0
                if (masks and 0x3C00 != 0) m[Key.Pp9] = (style shr 10) and 0xF
            }
            if (has(16)) { m[Key.Font] = r.u16(o); o += 2 }
            if (has(21)) o += 2
            if (has(22)) o += 2
            if (has(23)) o += 2
            if (has(17)) { m[Key.Size] = r.u16(o); o += 2 }
            if (has(18)) { m[Key.Color] = r.i32(o); o += 4 }
            if (has(19)) { m[Key.Position] = r.i16(o); o += 2 }
            return TextProps(m) to o
        }
    }
}

/** Ana slayt metin düzeyi: paragraf ve yazı biçimi. */
internal class LevelStyle(val pf: TextProps, val cf: TextProps)

/** TextMasterStyleAtom: düzeyler (0-4). Tür 5 ve üstünde her düzeyin önünde düzey numarası vardır. */
internal fun readMasterStyle(r: PRecord): Array<LevelStyle?> {
    val out = arrayOfNulls<LevelStyle>(5)
    val n = r.u16(0).coerceAtMost(5)
    var o = 2
    for (i in 0 until n) {
        var level = i
        if (r.inst >= 5) {
            level = r.u16(o).coerceIn(0, 4)
            o += 2
        }
        val (pf, a) = TextProps.paragraph(r, o)
        val (cf, b) = TextProps.character(r, a)
        o = b
        out[level] = LevelStyle(pf, cf)
        if (o > r.length) break
    }
    return out
}

/** Bir şeklin metni: tür, karakterler, biçim parçaları, cetvel, alanlar ve köprüler. */
/** PowerPoint 2000 paragraf uzantısı: otomatik numara (şema, başlangıç) ve resimli madde iminin sırası. */
internal class Pp9(val number: Pair<Int, Int>?, val picture: Int?)

internal class TextBlock(
    val type: Int,
    val text: String,
    val paragraphs: List<Pair<Int, Pair<Int, TextProps>>>,
    val runs: List<Pair<Int, TextProps>>,
    val ruler: Ruler?,
    val fields: Map<Int, Field>,
    val links: List<IntRange>,
    /** PowerPoint 2000 uzantısı: otomatik numara ve resimli madde imi; yazı biçimindeki pp9rt ile seçilir. */
    val numbering: List<Pp9> = emptyList(),
) {
    enum class Field { SlideNumber, Date, Footer, Header }

    fun withField(pos: Int, f: Field): TextBlock = TextBlock(type, text, paragraphs, runs, ruler, fields + (pos to f), links, numbering)

    fun withNumbering(n: List<Pp9>): TextBlock = if (n.isEmpty()) this else TextBlock(type, text, paragraphs, runs, ruler, fields, links, n)

    /** TextRulerAtom: düzey başına sol kenar ve girinti, sekmeler. */
    class Ruler(val leftMargin: Array<Int?>, val indent: Array<Int?>, val defaultTab: Int?, val tabs: List<Pair<Int, Int>>?)

    companion object {
        /** İstemci metin kutusu ya da SlideListWithText içindeki kayıtlardan. */
        fun read(records: List<PRecord>): TextBlock? {
            val header = records.firstOrNull { it.type == PptFile.TEXT_HEADER } ?: return null
            val chars = records.firstOrNull { it.type == PptFile.TEXT_CHARS }?.utf16()
                ?: records.firstOrNull { it.type == PptFile.TEXT_BYTES }?.latin1()
                ?: ""
            val length = chars.length + 1
            val paragraphs = ArrayList<Pair<Int, Pair<Int, TextProps>>>()
            val runs = ArrayList<Pair<Int, TextProps>>()
            records.firstOrNull { it.type == PptFile.STYLE_TEXT_PROP }?.let { st ->
                var o = 0
                var total = 0
                while (total < length && o + 6 <= st.length) {
                    val count = st.i32(o)
                    val level = st.u16(o + 4)
                    val (pf, next) = TextProps.paragraph(st, o + 6)
                    o = next
                    if (count <= 0) break
                    paragraphs.add(count to (level to pf))
                    total += count
                }
                total = 0
                while (total < length && o + 4 <= st.length) {
                    val count = st.i32(o)
                    val (cf, next) = TextProps.character(st, o + 4)
                    o = next
                    if (count <= 0) break
                    runs.add(count to cf)
                    total += count
                }
            }
            val ruler = records.firstOrNull { it.type == PptFile.TEXT_RULER }?.let { ruler(it) }
            val fields = HashMap<Int, Field>()
            for (r in records) {
                when (r.type) {
                    PptFile.SLIDE_NUMBER_MC -> fields[r.i32(0)] = Field.SlideNumber
                    PptFile.DATE_TIME_MC, PptFile.GENERIC_DATE_MC, PptFile.RTF_DATE_TIME_MC -> fields[r.i32(0)] = Field.Date
                    PptFile.FOOTER_MC -> fields[r.i32(0)] = Field.Footer
                    PptFile.HEADER_MC -> fields[r.i32(0)] = Field.Header
                }
            }
            val links = records.filter { it.type == PptFile.TX_INTERACTIVE_INFO && it.length >= 8 }.map { it.i32(0) until it.i32(4) }
            return TextBlock(header.i32(0), chars, paragraphs, runs, ruler, fields, links)
        }

        /**
         * StyleTextProp9Atom: her öğe TextPFException9 (otomatik numara, resimli madde imi), TextCFException9 ve
         * TextSIException.
         */
        fun numbering(r: PRecord): List<Pp9> {
            val out = ArrayList<Pp9>()
            var o = 0
            while (o + 4 <= r.length && out.size < 256) {
                val pf = r.i32(o)
                o += 4
                var picture: Int? = null
                if (pf and (1 shl 23) != 0) { picture = r.i16(o).takeIf { it >= 0 }; o += 2 }
                var has = false
                if (pf and (1 shl 25) != 0) { has = r.u16(o) != 0; o += 2 }
                var scheme: Pair<Int, Int>? = null
                if (pf and (1 shl 24) != 0) { scheme = r.u16(o) to r.i16(o + 2); o += 4 }
                out.add(Pp9(if (has) scheme ?: (3 to 1) else null, picture))
                if (o + 4 > r.length) break
                val cf = r.i32(o)
                o += 4
                if (cf and (1 shl 20) != 0) o += 4
                if (cf and (1 shl 24) != 0) o += 2
                if (cf and (1 shl 25) != 0) o += 2
                if (cf and (1 shl 26) != 0) o += 4
                if (o + 4 > r.length) break
                val si = r.i32(o)
                o += 4
                if (si and 1 != 0) o += 2
                if (si and 2 != 0) o += 2
                if (si and 4 != 0) o += 2
                if (si and 0x40 != 0) o += 2
                if (si and 0x20 != 0) o += 4
                if (si and 0x200 != 0) {
                    val n = r.i32(o).coerceIn(0, 1024)
                    o += 4 + 4 * n
                }
            }
            return out
        }

        private fun ruler(r: PRecord): Ruler {
            val masks = r.i32(0)
            var o = 4
            fun has(bit: Int) = masks and (1 shl bit) != 0
            if (has(1)) o += 2
            var defTab: Int? = null
            if (has(0)) { defTab = r.u16(o); o += 2 }
            var tabs: List<Pair<Int, Int>>? = null
            if (has(2)) {
                val n = r.u16(o).coerceAtMost(64)
                o += 2
                tabs = (0 until n).map { k -> r.i16(o + 4 * k) to r.u16(o + 4 * k + 2) }
                o += 4 * n
            }
            val left = arrayOfNulls<Int>(5)
            val indent = arrayOfNulls<Int>(5)
            for (i in 0 until 5) {
                if (has(3 + i)) { left[i] = r.i16(o); o += 2 }
                if (has(8 + i)) { indent[i] = r.i16(o); o += 2 }
            }
            return Ruler(left, indent, defTab, tabs)
        }
    }
}

/**
 * Metin biçimlerinin çözüldüğü ortam: ana slaytın düzey biçimleri (tür → 5 düzey), sunu varsayılanları, yazı
 * tipleri ve renk şeması (8 renk).
 */
internal class TextStyles(
    val master: Map<Int, Array<LevelStyle?>>,
    val document: Map<Int, Array<LevelStyle?>>,
    val defaultPf: TextProps,
    val defaultCf: TextProps,
    val fonts: List<String>,
) {
    /** Özellik zinciri: kendi biçim → ana slayt düzeyleri (düzeyden aşağı, sonra temel tür) → sunu varsayılanı. */
    fun value(own: TextProps?, key: TextProps.Key, type: Int, level: Int, character: Boolean): Any? {
        own?.get(key)?.let { return it }
        var t = type
        repeat(3) {
            for (src in if (t == 4) listOf(document, master) else listOf(master, document)) {
                val levels = src[t] ?: continue
                for (l in level.coerceIn(0, 4) downTo 0) {
                    val s = levels[l] ?: continue
                    (if (character) s.cf else s.pf)[key]?.let { return it }
                }
            }
            t = when (t) {
                5, 7, 8 -> 1
                6 -> 0
                2, 3 -> 4
                else -> return (if (character) defaultCf else defaultPf)[key]
            }
        }
        return (if (character) defaultCf else defaultPf)[key]
    }

    fun fontName(index: Int?): String? = index?.let { fonts.getOrNull(it) }
}

/** PowerPoint 97-2003 metnini akış paragraflarına çevirir. */
internal object PptText {

    /**
     * [scheme] 8 renkli şema; [fieldText] alan türüne göre metin (slayt numarası, tarih, alt bilgi). [ruler] şeklin
     * kendi cetvelidir (metin kutusundaki).
     */
    fun paragraphs(
        block: TextBlock, styles: TextStyles, scheme: IntArray, pictures: (Int) -> ImageRef? = { null }, fieldText: (TextBlock.Field) -> String?,
    ): List<Paragraph> {
        val text = StringBuilder(block.text)
        val values = HashMap<Int, String>()
        for ((pos, f) in block.fields) {
            if (pos !in text.indices) continue
            val v = fieldText(f) ?: continue
            text.setCharAt(pos, FIELD_MARK)
            values[pos] = v
        }
        val out = ArrayList<Paragraph>()
        var start = 0
        var pIndex = 0
        var pConsumed = 0
        val counters = IntArray(5)
        val kinds = arrayOfNulls<Int>(5)
        while (start <= text.length) {
            var end = text.indexOf('\r', start)
            if (end < 0) end = text.length
            while (pIndex < block.paragraphs.size && pConsumed + block.paragraphs[pIndex].first <= start) {
                pConsumed += block.paragraphs[pIndex].first
                pIndex++
            }
            val pRun = block.paragraphs.getOrNull(pIndex)?.second
            out.add(paragraph(block, styles, scheme, text, start, end, pRun?.first ?: 0, pRun?.second, values, counters, kinds, pictures))
            if (end >= text.length) break
            start = end + 1
        }
        return out
    }

    private const val FIELD_MARK = '￼'

    private fun paragraph(
        block: TextBlock, styles: TextStyles, scheme: IntArray, text: CharSequence, start: Int, end: Int,
        levelIn: Int, pf: TextProps?, fields: Map<Int, String>, counters: IntArray, kinds: Array<Int?>, pictures: (Int) -> ImageRef?,
    ): Paragraph {
        val type = block.type
        val level = levelIn.coerceIn(0, 4)
        fun pv(k: TextProps.Key): Any? = styles.value(pf, k, type, level, character = false)
        val inlines = ArrayList<Inline>()
        var first: RunStyle? = null
        var pos = start
        var runIndex = 0
        var consumed = 0
        while (pos < end) {
            while (runIndex < block.runs.size && consumed + block.runs[runIndex].first <= pos) {
                consumed += block.runs[runIndex].first
                runIndex++
            }
            val cf = block.runs.getOrNull(runIndex)?.second
            val runEnd = if (runIndex < block.runs.size) minOf(end, consumed + block.runs[runIndex].first) else end
            val link = block.links.firstOrNull { pos in it }
            val segEnd = link?.let { minOf(runEnd, it.last + 1) } ?: block.links.map { it.first }.filter { it > pos && it < runEnd }.minOrNull() ?: runEnd
            val style = runStyle(styles, cf, type, level, scheme, link != null)
            if (first == null) first = style
            val piece = text.subSequence(pos, max(pos + 1, segEnd)).toString()
            emit(piece, pos, style, fields, inlines, styles.fontName(styles.value(cf, TextProps.Key.Font, type, level, true) as? Int))
            pos = max(pos + 1, segEnd)
        }
        val mark = first ?: run {
            while (runIndex < block.runs.size && consumed + block.runs[runIndex].first <= start) {
                consumed += block.runs[runIndex].first
                runIndex++
            }
            runStyle(styles, block.runs.getOrNull(runIndex)?.second, type, level, scheme, false)
        }
        val size = mark.size
        val align = when (pv(TextProps.Key.Align) as? Int) {
            1 -> Align.Center
            2 -> Align.Right
            3, 6 -> Align.Justify
            4, 5 -> Align.Distribute
            else -> Align.Left
        }
        val left = (block.ruler?.leftMargin?.get(level) ?: pv(TextProps.Key.LeftMargin) as? Int ?: 0) / 8f
        val indent = (block.ruler?.indent?.get(level) ?: pv(TextProps.Key.Indent) as? Int ?: 0) / 8f
        val line = (pv(TextProps.Key.LineSpacing) as? Int ?: 100).let {
            if (it >= 0) LineSpacing(LineRule.Auto, max(0.3f, it / 100f), above = true) else LineSpacing(LineRule.Exact, -it / 8f, above = true)
        }
        fun spacing(k: TextProps.Key): Float = (pv(k) as? Int ?: 0).let { if (it >= 0) it / 100f * size * 1.2f else -it / 8f }
        val tabs = (block.ruler?.tabs ?: pv(TextProps.Key.Tabs) as? List<*>)?.mapNotNull { t ->
            val (p, kind) = t as? Pair<*, *> ?: return@mapNotNull null
            TabStop((p as Int) / 8f, when (kind as Int) { 1 -> TabAlign.Center; 2 -> TabAlign.Right; 3 -> TabAlign.Decimal; else -> TabAlign.Left })
        }.orEmpty()
        val defTab = (block.ruler?.defaultTab ?: pv(TextProps.Key.DefaultTab) as? Int)?.let { it / 8f }?.takeIf { it > 0f } ?: 72f
        val style = ParaStyle(
            align = align,
            indentLeft = left,
            firstLine = indent - left,
            spaceBefore = spacing(TextProps.Key.SpaceBefore),
            spaceAfter = spacing(TextProps.Key.SpaceAfter),
            line = line,
            widowControl = false,
            tabs = tabs,
            defaultTab = defTab,
        )
        val pp9 = if (block.numbering.isEmpty()) null else block.numbering.getOrNull(firstRun(block, start)?.get(TextProps.Key.Pp9) as? Int ?: 0)
        val number = pp9?.number
        val bulleted = inlines.isNotEmpty() && pv(TextProps.Key.HasBullet) == true
        val label = when {
            !bulleted -> null
            number != null -> {
                if (kinds[level] != number.first) { kinds[level] = number.first; counters[level] = number.second - 1 }
                counters[level]++
                numbered(number.first, counters[level], ::pv, mark, scheme, indent < left)
            }
            else -> bullet(::pv, mark, styles, scheme, indent < left).let { b ->
                pp9?.picture?.let(pictures)?.let { ListLabel(b.text, b.style, b.suffix, b.align, picture(it, mark, b.style.size)) } ?: b
            }
        }
        if (!bulleted || number == null) { kinds[level] = null; counters[level] = 0 }
        for (d in level + 1 until 5) { kinds[d] = null; counters[d] = 0 }
        return Paragraph(inlines, style, mark, label)
    }

    private fun firstRun(block: TextBlock, at: Int): TextProps? {
        var consumed = 0
        for ((count, cf) in block.runs) {
            if (at < consumed + count) return cf
            consumed += count
        }
        return null
    }

    private val SCHEMES = listOf(
        "alphaLcPeriod", "alphaUcPeriod", "arabicParenR", "arabicPeriod", "romanLcParenBoth", "romanLcParenR",
        "romanLcPeriod", "romanUcPeriod", "alphaLcParenBoth", "alphaLcParenR", "alphaUcParenBoth", "alphaUcParenR",
        "arabicParenBoth", "arabicPlain", "romanUcParenBoth", "romanUcParenR", "ea1ChsPlain", "ea1ChsPeriod",
        "circleNumDbPlain", "circleNumWdWhitePlain", "circleNumWdBlackPlain", "ea1ChtPlain", "ea1ChtPeriod",
        "arabic1Minus", "arabic2Minus", "hebrew2Minus", "ea1JpnKorPlain", "ea1JpnKorPeriod", "arabicDbPlain", "arabicDbPeriod",
        "thaiAlphaPeriod", "thaiAlphaParenR", "thaiAlphaParenBoth", "thaiNumPeriod", "thaiNumParenR", "thaiNumParenBoth",
        "hindiAlphaPeriod", "hindiNumPeriod", "ea1JpnChsDbPeriod", "hindiNumParenR", "hindiAlpha1Period",
    )

    private fun numbered(scheme: Int, n: Int, pv: (TextProps.Key) -> Any?, mark: RunStyle, colors: IntArray, hanging: Boolean): ListLabel {
        val text = TextBody.autoNumber(n, SCHEMES.getOrElse(scheme) { "arabicPeriod" })
        val color = if (pv(TextProps.Key.BulletHasColor) == true) (pv(TextProps.Key.BulletColor) as? Int)?.let { color(it, colors) } else null
        val pct = if (pv(TextProps.Key.BulletHasSize) == true) (pv(TextProps.Key.BulletSize) as? Int) else null
        val size = if (pct != null && pct > 0) mark.size * pct / 100f else mark.size
        return ListLabel(text, RunStyle(mark.font, size, color ?: mark.color), if (hanging) LabelSuffix.Tab else LabelSuffix.Space)
    }

    private fun bullet(pv: (TextProps.Key) -> Any?, mark: RunStyle, styles: TextStyles, scheme: IntArray, hanging: Boolean): ListLabel {
        val code = (pv(TextProps.Key.BulletChar) as? Int)?.takeIf { it > 0 } ?: 0x2022
        val fontName = if (pv(TextProps.Key.BulletHasFont) == true) styles.fontName(pv(TextProps.Key.BulletFont) as? Int) else null
        val color = if (pv(TextProps.Key.BulletHasColor) == true) (pv(TextProps.Key.BulletColor) as? Int)?.let { color(it, scheme) } else null
        val pct = if (pv(TextProps.Key.BulletHasSize) == true) (pv(TextProps.Key.BulletSize) as? Int) else null
        val size = when {
            pct == null || pct == 0 -> mark.size
            pct > 0 -> mark.size * pct / 100f
            else -> -pct.toFloat()
        }
        val ch = code.toChar().toString()
        val textOut = if (fontName != null && SymbolFonts.isSymbolFont(fontName)) SymbolFonts.map(fontName, ch) else ch
        val face = if (fontName != null) FontBook.current.resolve(fontName) else mark.font
        val style = RunStyle(face, size, color ?: mark.color)
        return ListLabel(textOut, style, if (hanging) LabelSuffix.Tab else LabelSuffix.Space)
    }

    /** Resimli madde imi: madde boyutunun 0,72 katı yüksekliğinde (LibreOffice gibi), kendi oranında, yazının ortasına hizalı. */
    private fun picture(ref: ImageRef, mark: RunStyle, size: Float): ObjectInline {
        val h = (size * 0.72f).coerceIn(1f, 400f)
        val w = h * ref.aspect.coerceIn(0.1f, 10f)
        val center = (mark.font.ascent - mark.font.descent) * mark.size / 2
        return ObjectInline(w, h, Group(listOf(ImageOp(ref, Box(0f, 0f, w, h)))), mark, h / 2 - center)
    }

    private fun emit(piece: String, from: Int, style: RunStyle, fields: Map<Int, String>, out: MutableList<Inline>, fontName: String?) {
        val sb = StringBuilder()
        fun flush() {
            if (sb.isEmpty()) return
            val s = if (fontName != null && SymbolFonts.isSymbolFont(fontName)) SymbolFonts.map(fontName, sb.toString()) else sb.toString()
            out.add(TextInline(s, style))
            sb.clear()
        }
        for ((k, c) in piece.withIndex()) {
            when {
                c == FIELD_MARK -> fields[from + k]?.let { sb.append(it) }
                c == '\t' -> { flush(); out.add(TabInline(style)) }
                c == '\u000B' -> { flush(); out.add(BreakInline(BreakKind.Line, style)) }
                c < ' ' -> Unit
                else -> sb.append(c)
            }
        }
        flush()
    }

    fun runStyle(styles: TextStyles, cf: TextProps?, type: Int, level: Int, scheme: IntArray, link: Boolean): RunStyle {
        fun cv(k: TextProps.Key): Any? = styles.value(cf, k, type, level, character = true)
        val bold = cv(TextProps.Key.Bold) == true
        val italic = cv(TextProps.Key.Italic) == true
        val face = FontBook.current.resolve(styles.fontName(cv(TextProps.Key.Font) as? Int) ?: "Arial", bold, italic)
        val size = (cv(TextProps.Key.Size) as? Int)?.takeIf { it in 1..4000 }?.toFloat() ?: 18f
        val colorValue = if (link) null else cv(TextProps.Key.Color) as? Int
        val color = if (link) scheme.getOrElse(6) { Argb.rgb(0, 0, 255) } else colorValue?.let { color(it, scheme) } ?: scheme.getOrElse(1) { Argb.BLACK }
        val position = cv(TextProps.Key.Position) as? Int ?: 0
        return RunStyle(
            font = face,
            size = size,
            color = color,
            underline = if (link || cv(TextProps.Key.Underline) == true) Underline.Single else Underline.None,
            vertAlign = when { position > 0 -> VertAlign.Super; position < 0 -> VertAlign.Sub; else -> VertAlign.Baseline },
            shadow = cv(TextProps.Key.Shadow) == true || cv(TextProps.Key.Emboss) == true,
        )
    }

    /** ColorIndexStruct: dizin 0xFE ise RGB, 0-7 şema rengi. */
    fun color(v: Int, scheme: IntArray): Int? {
        val index = v ushr 24
        return when {
            index == 0xFE -> Argb.rgb(v and 0xFF, (v shr 8) and 0xFF, (v shr 16) and 0xFF)
            index in 0..7 -> scheme.getOrNull(index)
            else -> null
        }
    }
}
