package com.eayd.arkive.doc.flow

import com.eayd.arkive.doc.font.FontFace
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.PathData
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.Stroke
import com.eayd.arkive.doc.page.TextOp
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Sayfa bilgisi: alanlar (sayfa numarası) çizim anında doldurulur. */
class PageContext(val number: Int, val total: Int, val sectionPages: Int, val format: NumberFormat) {
    fun text(kind: FieldKind, fmt: NumberFormat?): String {
        val n = when (kind) {
            FieldKind.Page -> number
            FieldKind.NumPages -> total
            FieldKind.SectionPages -> sectionPages
        }
        return formatNumber(n, fmt ?: if (kind == FieldKind.Page) format else NumberFormat.Decimal)
    }

    companion object {
        val NONE = PageContext(1, 1, 1, NumberFormat.Decimal)

        fun formatNumber(n: Int, f: NumberFormat): String = when (f) {
            NumberFormat.Decimal -> n.toString()
            NumberFormat.LowerRoman -> roman(n).lowercase()
            NumberFormat.UpperRoman -> roman(n)
            NumberFormat.LowerLetter -> letters(n).lowercase()
            NumberFormat.UpperLetter -> letters(n)
            NumberFormat.NumberInDash -> "- $n -"
        }

        fun roman(value: Int): String {
            if (value <= 0 || value >= 4000) return value.toString()
            val numerals = listOf(1000 to "M", 900 to "CM", 500 to "D", 400 to "CD", 100 to "C", 90 to "XC", 50 to "L", 40 to "XL", 10 to "X", 9 to "IX", 5 to "V", 4 to "IV", 1 to "I")
            var n = value
            val sb = StringBuilder()
            for ((v, s) in numerals) while (n >= v) { sb.append(s); n -= v }
            return sb.toString()
        }

        /** A, B, … Z, AA, BB, … (Word'ün harf numaralandırması). */
        fun letters(n: Int): String {
            if (n <= 0) return n.toString()
            val ch = 'A' + (n - 1) % 26
            return ch.toString().repeat((n - 1) / 26 + 1)
        }
    }
}

/** Satırdaki yerleşmiş parça. [x] sütunun sol kenarına göre. */
internal sealed class Piece {
    abstract var x: Float
    abstract val width: Float
}

internal class TextPiece(
    override var x: Float,
    val text: String,
    val style: RunStyle,
    val face: FontFace,
    val size: Float,
    override val width: Float,
    /** Taban çizgisinden yukarı kayma (üst/alt simge, yükseltme). */
    val shift: Float,
    val note: NoteRefInline? = null,
) : Piece()

internal class TabPiece(override var x: Float, override var width: Float, val leader: Char?, val style: RunStyle) : Piece()

internal class ObjectPiece(override var x: Float, val obj: ObjectInline) : Piece() {
    override val width: Float get() = obj.width
}

internal class FieldPiece(override var x: Float, val field: FieldInline, override val width: Float) : Piece()

/** Yerleşmiş satır. Yükseklik ve taban çizgisi satır aralığı uygulanmış haldedir. */
internal class Line(
    val pieces: List<Piece>,
    /** Sondaki boşluklar hariç içerik genişliği. */
    val contentRight: Float,
    val ascent: Float,
    val descent: Float,
    val height: Float,
    val baseline: Float,
    val last: Boolean,
    val breakAfter: BreakKind?,
    val notes: List<NoteRefInline>,
    val anchors: List<FloatObject>,
)

/** Satır kırma birimi: boşlukta biten sözcük ya da tek öğe. */
private class Atom(
    val segments: List<Seg>,
    val kind: Int,
    val inline: Inline? = null,
) {
    /** Sözcük genişliği (sondaki boşluklar hariç) ve boşluklar dahil genişlik. */
    var width = 0f
    var fullWidth = 0f

    companion object {
        const val TEXT = 0
        const val TAB = 1
        const val BREAK = 2
        const val OBJECT = 3
        const val FIELD = 4
        const val ANCHOR = 5
    }
}

private class Seg(val text: String, val style: RunStyle, val face: FontFace, val size: Float, val shift: Float, val note: NoteRefInline?) {
    val width: Float = measure(text, 0, text.length)
    val trailingSpaces: Int = text.length - text.trimEnd(' ', '　').length

    fun measure(t: String, from: Int, to: Int): Float {
        if (to <= from) return 0f
        return (face.measure(t, from, to) * size + style.spacing * (to - from)) * style.scale
    }

    val widthWithoutTrailing: Float get() = if (trailingSpaces == 0) width else measure(text, 0, text.length - trailingSpaces)
}

/**
 * Paragrafı satırlara böler. Kırılma boşluklardan, tirelerden ve CJK harflerinden sonra; sığmayan uzun sözcükler
 * harf harf bölünür. Sekme durakları, hizalama ve iki yana yaslama uygulanır.
 */
internal class LineBreaker(private val p: Paragraph) {
    private val style = p.style
    private val atoms: List<Atom> = atomize()
    private var index = 0
    private var splitRemainder: Atom? = null
    var first = true
        private set

    val done: Boolean get() = index >= atoms.size && splitRemainder == null && !first

    private class State(val index: Int, val rest: Atom?, val first: Boolean)

    /** Geri dönülebilecek konum (sayfaya sığmayan satır yeniden kurulurken). */
    fun state(): Any = State(index, splitRemainder, first)

    fun restore(state: Any) {
        val s = state as State
        index = s.index
        splitRemainder = s.rest
        first = s.first
    }

    /** Bir sonraki satırın tahmini yüksekliği (yüzen nesne boşlukları hesaplanırken kullanılır). */
    fun estimateHeight(): Float {
        val a = splitRemainder ?: atoms.getOrNull(index)
        val st = a?.segments?.firstOrNull()?.style ?: p.mark
        return place(st.font.ascent * st.size, st.font.descent * st.size, st.font.lineHeight * st.size).first
    }

    private fun atomize(): List<Atom> {
        val out = ArrayList<Atom>()
        var current = ArrayList<Seg>()
        fun flush() {
            if (current.isNotEmpty()) {
                out.add(Atom(current, Atom.TEXT))
                current = ArrayList()
            }
        }
        val label = p.label
        val image = label?.image
        if (image != null) out.add(Atom(emptyList(), Atom.OBJECT, image).also { it.width = image.width; it.fullWidth = image.width })
        if (label != null && (image != null || label.text.isNotEmpty())) {
            if (image == null) out.add(Atom(segmentsFor(label.text, label.style, null), Atom.TEXT))
            when (label.suffix) {
                LabelSuffix.Tab -> out.add(Atom(emptyList(), Atom.TAB, TabInline(label.style)))
                LabelSuffix.Space -> out.add(Atom(segmentsFor(" ", label.style, null), Atom.TEXT))
                LabelSuffix.Nothing -> Unit
            }
        }
        for (inline in p.inlines) {
            when (inline) {
                is TextInline -> {
                    if (inline.style.hidden || inline.text.isEmpty()) continue
                    val t = inline.text
                    var start = 0
                    var i = 0
                    while (i < t.length) {
                        val c = t[i]
                        val breakAfter = isBreakAfter(t, i)
                        if (breakAfter) {
                            var end = i + 1
                            while (end < t.length && (t[end] == ' ' || t[end] == '　')) end++
                            current.addAll(segmentsFor(t.substring(start, end), inline.style, null))
                            flush()
                            start = end
                            i = end
                            continue
                        }
                        if (c == '­') {
                            if (i > start) current.addAll(segmentsFor(t.substring(start, i), inline.style, null))
                            start = i + 1
                        }
                        i++
                    }
                    if (start < t.length) current.addAll(segmentsFor(t.substring(start), inline.style, null))
                }
                is NoteRefInline -> current.addAll(segmentsFor(inline.label, inline.style.copy(vertAlign = VertAlign.Super), inline))
                is TabInline -> { flush(); out.add(Atom(emptyList(), Atom.TAB, inline)) }
                is BreakInline -> { flush(); out.add(Atom(emptyList(), Atom.BREAK, inline)) }
                is ObjectInline -> { flush(); out.add(Atom(emptyList(), Atom.OBJECT, inline).also { it.width = inline.width; it.fullWidth = inline.width }) }
                is FieldInline -> {
                    val w = measureField(inline)
                    flush()
                    out.add(Atom(emptyList(), Atom.FIELD, inline).also { it.width = w; it.fullWidth = w })
                }
                is AnchorInline -> out.add(Atom(emptyList(), Atom.ANCHOR, inline))
            }
        }
        flush()
        (out.lastOrNull()?.inline as? BreakInline)?.takeIf { it.kind == BreakKind.Line }?.let { out.add(Atom(emptyList(), Atom.TEXT, it)) }
        for (a in out) if (a.kind == Atom.TEXT) {
            var w = 0f
            for (s in a.segments) w += s.width
            a.fullWidth = w
            val last = a.segments.lastOrNull()
            a.width = if (last == null) 0f else w - last.width + last.widthWithoutTrailing
        }
        return out
    }

    private fun isBreakAfter(t: String, i: Int): Boolean {
        val c = t[i]
        if (c == ' ' || c == '　' || c == '​') return i + 1 >= t.length || (t[i + 1] != ' ' && t[i + 1] != '　')
        if (c == '-' || c == '‐' || c == '/') return i > 0 && t[i - 1].isLetterOrDigit() && i + 1 < t.length && t[i + 1].isLetter()
        if (isCjk(c.code)) return true
        return false
    }

    private fun isCjk(cp: Int) = cp in 0x2E80..0x9FFF || cp in 0xAC00..0xD7A3 || cp in 0xF900..0xFAFF || cp in 0xFF00..0xFF60

    private fun effective(st: RunStyle): Pair<Float, Float> {
        val small = st.vertAlign != VertAlign.Baseline
        val size = if (small) st.size * 0.65f else st.size
        val shift = st.raise + when (st.vertAlign) {
            VertAlign.Super -> st.size * 0.35f
            VertAlign.Sub -> -st.size * 0.14f
            VertAlign.Baseline -> 0f
        }
        return size to shift
    }

    private fun segmentsFor(text: String, st: RunStyle, note: NoteRefInline?): List<Seg> {
        val (size, shift) = effective(st)
        if (st.caps) return listOf(Seg(text.uppercase(), st, st.font, size, shift, note))
        if (!st.smallCaps) return listOf(Seg(text, st, st.font, size, shift, note))
        val out = ArrayList<Seg>()
        var i = 0
        while (i < text.length) {
            val lower = text[i].isLowerCase()
            var j = i
            while (j < text.length && text[j].isLowerCase() == lower) j++
            val part = text.substring(i, j)
            out.add(if (lower) Seg(part.uppercase(), st, st.font, size * 0.8f, shift, note) else Seg(part, st, st.font, size, shift, note))
            i = j
        }
        return out
    }

    private fun measureField(f: FieldInline): Float {
        val (size, _) = effective(f.style)
        val sample = if (f.fallback.isNotEmpty()) f.fallback else "00"
        return (f.style.font.measure(sample) * size + f.style.spacing * sample.length) * f.style.scale
    }

    /**
     * Bir sonraki satırı kurar. [left] ve [right] satırın sütun içindeki kullanılabilir sınırları (girintiler
     * henüz uygulanmamış). Paragraf bittiyse null.
     */
    fun next(left: Float, right: Float): Line? {
        if (index >= atoms.size && splitRemainder == null && !first) return null
        val isFirst = first
        first = false
        val startX = left + style.indentLeft + (if (isFirst) style.firstLine else 0f)
        val lineRight = right - style.indentRight
        val pieces = ArrayList<Piece>()
        val notes = ArrayList<NoteRefInline>()
        val anchors = ArrayList<FloatObject>()
        var x = startX
        var contentRight = startX
        var ascent = 0f
        var descent = 0f
        var natural = 0f
        var breakAfter: BreakKind? = null
        var pendingTab: TabPiece? = null
        var pendingAlign = TabAlign.Left
        var pendingStop = 0f
        var pendingStart = 0
        var placedSomething = false

        fun noteMetrics(st: RunStyle, face: FontFace, size: Float, shift: Float) {
            ascent = max(ascent, face.ascent * size + shift)
            descent = max(descent, face.descent * size - shift)
            natural = max(natural, face.lineHeight * st.size)
        }

        fun resolvePending() {
            val tab = pendingTab ?: return
            var segWidth = 0f
            var decimalOffset = -1f
            for (k in pendingStart until pieces.size) {
                val pc = pieces[k]
                if (pendingAlign == TabAlign.Decimal && decimalOffset < 0f && pc is TextPiece) {
                    val dot = pc.text.indexOfFirst { it == '.' || it == ',' }
                    if (dot >= 0) decimalOffset = segWidth + pc.face.measure(pc.text, 0, dot) * pc.size
                }
                segWidth += pc.width
            }
            val tabStart = tab.x
            val target = when (pendingAlign) {
                TabAlign.Right -> pendingStop - segWidth
                TabAlign.Center -> pendingStop - segWidth / 2
                TabAlign.Decimal -> pendingStop - (if (decimalOffset >= 0f) decimalOffset else segWidth)
                else -> tabStart
            }
            val newWidth = max(0f, target - tabStart)
            val delta = newWidth - tab.width
            tab.width = newWidth
            for (k in pendingStart until pieces.size) pieces[k].x += delta
            x += delta
            contentRight += delta
            pendingTab = null
        }

        loop@ while (true) {
            val atom = splitRemainder ?: atoms.getOrNull(index) ?: break
            when (atom.kind) {
                Atom.TEXT -> {
                    val fits = x + atom.width <= lineRight + 0.01f
                    if (!fits && placedSomething) break@loop
                    if (!fits && !placedSomething) {
                        val (head, tail) = splitAtom(atom, lineRight - x)
                        if (head != null) {
                            x = placeText(head, x, pieces, ::noteMetrics, notes)
                            contentRight = x
                            placedSomething = true
                        }
                        if (tail != null) {
                            splitRemainder = tail
                            break@loop
                        }
                        splitRemainder = null
                        index++
                        continue@loop
                    }
                    val before = x
                    x = placeText(atom, x, pieces, ::noteMetrics, notes)
                    (atom.inline as? BreakInline)?.let { noteMetrics(it.style, it.style.font, it.style.size, 0f) }
                    contentRight = before + atom.width
                    placedSomething = true
                }
                Atom.TAB -> {
                    resolvePending()
                    val st = (atom.inline as TabInline).style
                    val (stop, align, leader) = nextTab(x, isFirst && pieces.isEmpty(), startX, left)
                    if (stop > lineRight + 0.5f && placedSomething && align == TabAlign.Left) {
                        break@loop
                    }
                    val tab = TabPiece(x, max(0f, if (align == TabAlign.Left || align == TabAlign.Bar) stop - x else 0f), leader, st)
                    pieces.add(tab)
                    noteMetrics(st, st.font, st.size, 0f)
                    x += tab.width
                    contentRight = x
                    if (align == TabAlign.Right || align == TabAlign.Center || align == TabAlign.Decimal) {
                        pendingTab = tab
                        pendingAlign = align
                        pendingStop = stop
                        pendingStart = pieces.size
                    }
                    placedSomething = true
                }
                Atom.BREAK -> {
                    val b = atom.inline as BreakInline
                    noteMetrics(b.style, b.style.font, b.style.size, 0f)
                    index++
                    breakAfter = b.kind
                    break@loop
                }
                Atom.OBJECT -> {
                    val o = atom.inline as ObjectInline
                    if (x + o.width > lineRight + 0.01f && placedSomething) break@loop
                    pieces.add(ObjectPiece(x, o))
                    ascent = max(ascent, o.height - o.descent)
                    descent = max(descent, o.descent)
                    natural = max(natural, o.height)
                    x += o.width
                    contentRight = x
                    placedSomething = true
                }
                Atom.FIELD -> {
                    val f = atom.inline as FieldInline
                    if (x + atom.width > lineRight + 0.01f && placedSomething) break@loop
                    pieces.add(FieldPiece(x, f, atom.width))
                    val (size, shift) = effective(f.style)
                    noteMetrics(f.style, f.style.font, size, shift)
                    x += atom.width
                    contentRight = x
                    placedSomething = true
                }
                Atom.ANCHOR -> anchors.add((atom.inline as AnchorInline).obj)
            }
            splitRemainder = null
            index++
        }
        resolvePending()
        val last = index >= atoms.size && splitRemainder == null
        if (ascent == 0f && descent == 0f) {
            val m = p.mark
            val (size, _) = effective(m)
            ascent = m.font.ascent * size
            descent = m.font.descent * size
            natural = m.font.lineHeight * m.size
        }
        val (height, baseline) = place(ascent, descent, natural)
        align(pieces, startX, lineRight, contentRight, last || breakAfter != null)
        return Line(pieces, contentRight, ascent, descent, height, baseline, last, breakAfter, notes, anchors)
    }

    private fun place(ascent: Float, descent: Float, natural: Float): Pair<Float, Float> {
        val nat = max(natural, ascent + descent)
        val extraAbove = (nat - ascent - descent).coerceAtLeast(0f)
        val l = style.line
        return when (l.rule) {
            LineRule.Auto -> {
                val h = nat * l.value.coerceIn(0.1f, 20f)
                if (l.above) h to h - descent else h to (extraAbove + ascent).coerceAtMost(max(h - descent, ascent * 0.5f))
            }
            LineRule.Exact -> {
                val h = l.value.coerceAtLeast(1f)
                if (l.above) h to h - descent
                else h to (h - descent - (h - ascent - descent).coerceAtLeast(0f) * 0.2f).coerceAtLeast(min(ascent, h * 0.8f))
            }
            LineRule.AtLeast -> {
                val h = max(l.value, nat)
                h to (h - descent)
            }
        }
    }

    private fun placeText(
        atom: Atom,
        startX: Float,
        out: MutableList<Piece>,
        metrics: (RunStyle, FontFace, Float, Float) -> Unit,
        notes: MutableList<NoteRefInline>,
    ): Float {
        var x = startX
        for (s in atom.segments) {
            if (s.text.isEmpty()) continue
            out.add(TextPiece(x, s.text, s.style, s.face, s.size, s.width, s.shift, s.note))
            metrics(s.style, s.face, s.size, s.shift)
            if (s.note != null && notes.none { it === s.note }) notes.add(s.note)
            x += s.width
        }
        return x
    }

    /** Sığmayan sözcüğü [room] genişliğine sığan baş ve kalan olarak böler. */
    private fun splitAtom(atom: Atom, room: Float): Pair<Atom?, Atom?> {
        val head = ArrayList<Seg>()
        val tail = ArrayList<Seg>()
        var used = 0f
        var full = false
        for (s in atom.segments) {
            if (full) { tail.add(s); continue }
            if (used + s.width <= room) { head.add(s); used += s.width; continue }
            var cut = 0
            while (cut < s.text.length && used + s.measure(s.text, 0, cut + 1) <= room) cut++
            if (cut == 0 && head.isEmpty()) cut = 1
            if (cut > 0) head.add(Seg(s.text.substring(0, cut), s.style, s.face, s.size, s.shift, s.note))
            if (cut < s.text.length) tail.add(Seg(s.text.substring(cut), s.style, s.face, s.size, s.shift, s.note))
            full = true
        }
        fun build(list: List<Seg>): Atom? {
            if (list.isEmpty()) return null
            val a = Atom(list, Atom.TEXT)
            var w = 0f
            for (s in list) w += s.width
            a.fullWidth = w
            val last = list.last()
            a.width = w - last.width + last.widthWithoutTrailing
            return a
        }
        return build(head) to build(tail)
    }

    /** [x]'ten sonraki sekme durağı: durak, hiza, dolgu karakteri. Asılı girintinin konumu sonraki açık duraklardan önce gelir. */
    private fun nextTab(x: Float, firstLineStart: Boolean, startX: Float, left: Float): Triple<Float, TabAlign, Char?> {
        val rel = x - left
        val hanging = style.firstLine < 0f
        val indentPos = style.indentLeft
        for (t in style.tabs) {
            if (t.align == TabAlign.Clear) continue
            if (t.pos > rel + 0.5f) {
                if (hanging && rel < indentPos - 0.5f && indentPos < t.pos - 0.5f) return Triple(left + indentPos, TabAlign.Left, null)
                return Triple(left + t.pos, t.align, t.leader)
            }
        }
        if (hanging && rel < indentPos - 0.5f) return Triple(left + indentPos, TabAlign.Left, null)
        val step = style.defaultTab.coerceAtLeast(1f)
        val next = (kotlin.math.floor(rel / step + 1e-3f) + 1) * step
        return Triple(left + next, TabAlign.Left, null)
    }

    private fun align(pieces: MutableList<Piece>, startX: Float, right: Float, contentRight: Float, lastLine: Boolean) {
        val free = right - contentRight
        if (pieces.isEmpty()) return
        val alignment = style.align
        val lastTab = pieces.indexOfLast { it is TabPiece }
        when {
            alignment == Align.Center -> shift(pieces, free / 2)
            alignment == Align.Right -> shift(pieces, free)
            (alignment == Align.Justify && !lastLine) || alignment == Align.Distribute -> justify(pieces, free, lastTab + 1)
        }
    }

    private fun shift(pieces: List<Piece>, dx: Float) {
        if (dx == 0f) return
        for (pc in pieces) pc.x += dx
    }

    /** Boşluklara ek genişlik dağıtır; [from] son sekmeden sonraki ilk parça. */
    private fun justify(pieces: MutableList<Piece>, free: Float, from: Int) {
        if (free <= 0f) return
        val expanded = ArrayList<Piece>()
        for (k in pieces.indices) {
            val pc = pieces[k]
            if (k < from || pc !is TextPiece || ' ' !in pc.text) { expanded.add(pc); continue }
            var start = 0
            var x = pc.x
            val t = pc.text
            while (start < t.length) {
                var end = t.indexOf(' ', start)
                if (end < 0) end = t.length else {
                    while (end < t.length && t[end] == ' ') end++
                }
                val part = t.substring(start, end)
                val w = (pc.face.measure(part) * pc.size + pc.style.spacing * part.length) * pc.style.scale
                expanded.add(TextPiece(x, part, pc.style, pc.face, pc.size, w, pc.shift, pc.note))
                x += w
                start = end
            }
        }
        var lastContent = expanded.size - 1
        while (lastContent > from && expanded[lastContent] is TextPiece && (expanded[lastContent] as TextPiece).text.isBlank()) lastContent--
        var gaps = 0
        for (k in from until lastContent) {
            val pc = expanded[k]
            if (pc is TextPiece && pc.text.endsWith(' ')) gaps++
        }
        if (gaps == 0) {
            pieces.clear()
            pieces.addAll(expanded)
            return
        }
        val each = free / gaps
        var add = 0f
        for (k in from until expanded.size) {
            val pc = expanded[k]
            pc.x += add
            if (k < lastContent && pc is TextPiece && pc.text.endsWith(' ')) add += each
        }
        pieces.clear()
        pieces.addAll(expanded)
    }
}

/** Satırları çizim komutlarına çevirir. */
internal object LineDrawer {

    /** [line]'ı sütun solu [originX], satır üstü [top] olacak şekilde [out]'a ekler. */
    fun draw(line: Line, originX: Float, top: Float, ctx: PageContext, out: MutableList<Op>) {
        val baseline = top + line.baseline
        for (pc in line.pieces) {
            if (pc is TextPiece) {
                val bg = pc.style.highlight ?: continue
                out.add(ShapeOp(PathData.rect(originX + pc.x, top, pc.width, line.height), SolidFill(bg)))
            }
        }
        var delta = 0f
        val pieces = line.pieces
        var idx = 0
        while (idx < pieces.size) {
            val pc = pieces[idx]
            val x = originX + pc.x + delta
            when (pc) {
                is TextPiece -> {
                    val y = baseline - pc.shift
                    var last = idx
                    var wordGap = Float.NaN
                    if (!pc.text.isBlank()) {
                        while (last + 1 < pieces.size) {
                            val a = pieces[last] as TextPiece
                            val b = pieces[last + 1] as? TextPiece ?: break
                            if (b.text.isBlank() || !sameRun(a, b)) break
                            val gap = b.x - (a.x + a.width)
                            if (a.text.endsWith(' ')) {
                                if (wordGap.isNaN()) {
                                    if (gap < -0.01f) break
                                    wordGap = gap
                                } else if (abs(gap - wordGap) > 0.01f) break
                            } else if (abs(gap) > 0.01f) break
                            last++
                        }
                        val text: String
                        val endPiece = pieces[last] as TextPiece
                        if (last == idx) text = pc.text.trimEnd(' ') else {
                            val sb = StringBuilder()
                            for (k in idx..last) sb.append((pieces[k] as TextPiece).text)
                            text = sb.toString().trimEnd(' ')
                        }
                        val endText = endPiece.text.trimEnd(' ')
                        val endWidth = if (endText.length == endPiece.text.length) endPiece.width else
                            (endPiece.face.measure(endText) * endPiece.size + endPiece.style.spacing * endText.length) * endPiece.style.scale
                        val w = endPiece.x + endWidth - pc.x
                        val ws = if (wordGap.isNaN()) 0f else wordGap
                        if (text.isNotEmpty()) {
                            if (pc.style.shadow) out.add(TextOp(x + pc.size * 0.06f, y + pc.size * 0.06f, text, pc.face, pc.size, Argb.of(110, 0, 0, 0), w, pc.style.spacing, ws))
                            out.add(TextOp(x, y, text, pc.face, pc.size, pc.style.color, w, pc.style.spacing, ws))
                        }
                    }
                    for (k in idx..last) {
                        val p = pieces[k] as TextPiece
                        decorate(p, originX + p.x + delta, baseline - p.shift, out)
                    }
                    idx = last + 1
                    continue
                }
                is TabPiece -> {
                    val tabWidth = (pc.width - delta).coerceAtLeast(0f)
                    delta -= pc.width - tabWidth
                    val leader = pc.leader
                    if (leader != null && tabWidth > 4f) {
                        val st = pc.style
                        val unit = st.font.measure(leader.toString()) * st.size
                        if (unit > 0f) {
                            val n = ((tabWidth - unit) / unit).toInt()
                            if (n > 0) {
                                val s = leader.toString().repeat(n)
                                out.add(TextOp(x + tabWidth - n * unit - unit * 0.5f, baseline, s, st.font, st.size, st.color, n * unit))
                            }
                        }
                    }
                    if (pc.style.underline != Underline.None && pc.style.underline != Underline.Words) {
                        underline(x, tabWidth, baseline, pc.style, pc.style.font, pc.style.size, out)
                    }
                }
                is ObjectPiece -> {
                    out.add(Group(listOf(pc.obj.content), Affine.translate(x, baseline - pc.obj.height + pc.obj.descent)))
                }
                is FieldPiece -> {
                    val f = pc.field
                    val st = f.style
                    val text = ctx.text(f.kind, f.format)
                    val small = st.vertAlign != VertAlign.Baseline
                    val size = if (small) st.size * 0.65f else st.size
                    val w = (st.font.measure(text) * size + st.spacing * text.length) * st.scale
                    out.add(TextOp(x, baseline - st.raise, text, st.font, size, st.color, w, st.spacing))
                    delta += w - pc.width
                }
            }
            idx++
        }
    }

    /** İki parça tek yazı komutunda birleşebilir mi: aynı yüz, boyut, renk ve biçim. */
    private fun sameRun(a: TextPiece, b: TextPiece): Boolean =
        a.face === b.face && a.size == b.size && a.shift == b.shift && a.note == null && b.note == null &&
            a.style.color == b.style.color && a.style.spacing == b.style.spacing && a.style.scale == b.style.scale &&
            a.style.shadow == b.style.shadow

    private fun decorate(pc: TextPiece, x: Float, baseline: Float, out: MutableList<Op>) {
        val st = pc.style
        if (st.underline != Underline.None) {
            val w = if (st.underline == Underline.Words) {
                val t = pc.text.trimEnd(' ')
                (pc.face.measure(t) * pc.size + st.spacing * t.length) * st.scale
            } else pc.width
            underline(x, w, baseline, st, pc.face, pc.size, out)
        }
        if (st.strike || st.doubleStrike) {
            val t = max(pc.face.strikeThickness * pc.size, 0.4f)
            val y = baseline - pc.face.strikePosition * pc.size
            val text = pc.text.trimEnd(' ')
            val w = if (text.length == pc.text.length) pc.width else (pc.face.measure(text) * pc.size + st.spacing * text.length) * st.scale
            if (st.doubleStrike) {
                out.add(ShapeOp(PathData.rect(x, y - t * 1.5f, w, t), SolidFill(st.color)))
                out.add(ShapeOp(PathData.rect(x, y + t * 0.5f, w, t), SolidFill(st.color)))
            } else {
                out.add(ShapeOp(PathData.rect(x, y - t / 2, w, t), SolidFill(st.color)))
            }
        }
    }

    private fun underline(x: Float, width: Float, baseline: Float, st: RunStyle, face: FontFace, size: Float, out: MutableList<Op>) {
        if (width <= 0f) return
        val color = st.underlineColor ?: st.color
        val thick = max(face.underlineThickness * size, 0.5f) * (if (st.underline == Underline.Thick) 2f else 1f)
        val y = baseline + face.underlinePosition * size
        when (st.underline) {
            Underline.Double -> {
                out.add(ShapeOp(PathData.rect(x, y - thick, width, thick), SolidFill(color)))
                out.add(ShapeOp(PathData.rect(x, y + thick, width, thick), SolidFill(color)))
            }
            Underline.Dotted, Underline.Dashed, Underline.Wave -> {
                val dash = if (st.underline == Underline.Dotted) floatArrayOf(thick, thick * 1.5f) else floatArrayOf(thick * 4, thick * 2)
                out.add(ShapeOp(PathData.line(x, y + thick / 2, x + width, y + thick / 2), null, Stroke(thick, color, dash)))
            }
            else -> out.add(ShapeOp(PathData.rect(x, y, width, thick), SolidFill(color)))
        }
    }
}
