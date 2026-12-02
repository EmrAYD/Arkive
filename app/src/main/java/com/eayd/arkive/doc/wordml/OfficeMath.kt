package com.eayd.arkive.doc.wordml

import com.eayd.arkive.doc.flow.Inline
import com.eayd.arkive.doc.flow.RunStyle
import com.eayd.arkive.doc.flow.TextInline
import com.eayd.arkive.doc.flow.VertAlign
import com.eayd.arkive.doc.font.FontBook
import com.eayd.arkive.doc.xml.XmlNode

/**
 * Office Math (m:oMath) denklemlerini tek satır metne çevirir: kesirler "a/b", üst ve alt simgeler küçük yazı,
 * kökler √(…), toplam/integral işaretleri, ayraçlar ve matrisler satır satır.
 */
internal object OfficeMath {

    /** [runProps] verilirse sunu denklemlerindeki a:rPr biçimleri buradan çözülür. */
    fun inlines(node: XmlNode, base: RunStyle, out: MutableList<Inline>, runProps: ((XmlNode) -> RunStyle)? = null) {
        val style = base.copy(font = FontBook.current.resolve("Cambria Math", base.font.bold, true))
        Walker(runProps).walk(node, style, out)
    }

    private fun text(s: String, style: RunStyle, out: MutableList<Inline>) {
        if (s.isEmpty()) return
        var i = 0
        val plain = StringBuilder()
        while (i < s.length) {
            val cp = s.codePointAt(i)
            val mapped = if (cp in 0x1D400..0x1D7FF) alphanumeric(cp) else null
            if (mapped == null) {
                plain.appendCodePoint(cp)
            } else {
                append(plain.toString(), style, out)
                plain.setLength(0)
                val font = FontBook.current.resolve("Cambria Math", mapped.second || style.font.bold, mapped.third)
                append(mapped.first.toString(), style.copy(font = font), out)
            }
            i += Character.charCount(cp)
        }
        append(plain.toString(), style, out)
    }

    private fun append(s: String, style: RunStyle, out: MutableList<Inline>) {
        if (s.isEmpty()) return
        val last = out.lastOrNull()
        if (last is TextInline && last.style == style) out[out.size - 1] = TextInline(last.text + s, style) else out.add(TextInline(s, style))
    }

    private const val GREEK_UPPER = "ΑΒΓΔΕΖΗΘΙΚΛΜΝΞΟΠΡϴΣΤΥΦΧΨΩ∇"
    private const val GREEK_LOWER = "αβγδεζηθικλμνξοπρςστυφχψω∂ϵϑϰϕϱϖ"

    /**
     * Matematiksel harf ve rakamlar (U+1D400-U+1D7FF) düz karakter, kalın ve eğik bilgisine çevrilir; yazı
     * tiplerinde bu bölge çoğu zaman yoktur.
     */
    internal fun alphanumeric(cp: Int): Triple<Char, Boolean, Boolean>? {
        if (cp in 0x1D400 until 0x1D400 + 13 * 52) {
            val style = (cp - 0x1D400) / 52
            val k = (cp - 0x1D400) % 52
            val c = if (k < 26) 'A' + k else 'a' + (k - 26)
            val bold = style in setOf(0, 2, 4, 7, 9, 11)
            val italic = style in setOf(1, 2, 10, 11)
            return Triple(c, bold, italic)
        }
        if (cp in 0x1D6A8..0x1D7C9) {
            val style = (cp - 0x1D6A8) / 58
            val k = (cp - 0x1D6A8) % 58
            val all = GREEK_UPPER + GREEK_LOWER
            if (k >= all.length) return null
            return Triple(all[k], style == 0 || style == 2 || style == 3 || style == 4, style == 1 || style == 2 || style == 4)
        }
        if (cp in 0x1D7CE..0x1D7FF) return Triple('0' + (cp - 0x1D7CE) % 10, (cp - 0x1D7CE) / 10 in setOf(0, 3), false)
        return null
    }

    private class Walker(val runProps: ((XmlNode) -> RunStyle)?) {

    fun group(n: XmlNode?, style: RunStyle, out: MutableList<Inline>, wrap: Boolean = false) {
        n ?: return
        val simple = n.kids.size <= 1 && n.deepText().length <= 1
        if (wrap && !simple) text("(", style, out)
        walk(n, style, out)
        if (wrap && !simple) text(")", style, out)
    }

    fun walk(n: XmlNode, style: RunStyle, out: MutableList<Inline>) {
        for (k in n.kids) when (k.name) {
            "m:r" -> {
                val plain = k.child("m:rPr")?.child("m:nor") != null || k.child("m:rPr")?.child("m:sty")?.get("val") == "p"
                val own = k.child("a:rPr")?.let { r -> runProps?.invoke(r)?.copy(vertAlign = style.vertAlign) } ?: style
                val st = if (plain) own.copy(font = FontBook.current.resolve("Cambria Math", own.font.bold, false)) else own
                for (t in k.children("m:t")) text(t.text, st, out)
                for (t in k.children("w:t")) text(t.text, st, out)
            }
            "m:f" -> {
                group(k.child("m:num"), style, out, wrap = true)
                text("/", style, out)
                group(k.child("m:den"), style, out, wrap = true)
            }
            "m:sSup" -> {
                group(k.child("m:e"), style, out)
                group(k.child("m:sup"), style.copy(vertAlign = VertAlign.Super), out)
            }
            "m:sSub" -> {
                group(k.child("m:e"), style, out)
                group(k.child("m:sub"), style.copy(vertAlign = VertAlign.Sub), out)
            }
            "m:sSubSup" -> {
                group(k.child("m:e"), style, out)
                group(k.child("m:sub"), style.copy(vertAlign = VertAlign.Sub), out)
                group(k.child("m:sup"), style.copy(vertAlign = VertAlign.Super), out)
            }
            "m:sPre" -> {
                group(k.child("m:sub"), style.copy(vertAlign = VertAlign.Sub), out)
                group(k.child("m:sup"), style.copy(vertAlign = VertAlign.Super), out)
                group(k.child("m:e"), style, out)
            }
            "m:rad" -> {
                val deg = k.child("m:deg")
                if (deg != null && deg.deepText().isNotBlank()) group(deg, style.copy(vertAlign = VertAlign.Super), out)
                text("√", style, out)
                group(k.child("m:e"), style, out, wrap = true)
            }
            "m:d" -> {
                val pr = k.child("m:dPr")
                val beg = pr?.child("m:begChr")?.get("val") ?: "("
                val end = pr?.child("m:endChr")?.get("val") ?: ")"
                val sep = pr?.child("m:sepChr")?.get("val") ?: "|"
                text(beg, style, out)
                k.children("m:e").forEachIndexed { i, e ->
                    if (i > 0) text(sep, style, out)
                    walk(e, style, out)
                }
                text(end, style, out)
            }
            "m:nary" -> {
                val chr = k.child("m:naryPr")?.child("m:chr")?.get("val") ?: "∫"
                text(chr, style, out)
                group(k.child("m:sub"), style.copy(vertAlign = VertAlign.Sub), out)
                group(k.child("m:sup"), style.copy(vertAlign = VertAlign.Super), out)
                group(k.child("m:e"), style, out)
            }
            "m:func" -> {
                group(k.child("m:fName"), style, out)
                text(" ", style, out)
                group(k.child("m:e"), style, out)
            }
            "m:acc" -> {
                group(k.child("m:e"), style, out)
                text(k.child("m:accPr")?.child("m:chr")?.get("val") ?: "̂", style, out)
            }
            "m:bar" -> {
                group(k.child("m:e"), style, out)
                text("̅", style, out)
            }
            "m:limLow", "m:limUpp" -> {
                group(k.child("m:e"), style, out)
                group(k.child("m:lim"), style.copy(vertAlign = if (k.name == "m:limLow") VertAlign.Sub else VertAlign.Super), out)
            }
            "m:eqArr" -> k.children("m:e").forEachIndexed { i, e ->
                if (i > 0) text("; ", style, out)
                walk(e, style, out)
            }
            "m:m" -> {
                text("[", style, out)
                k.children("m:mr").forEachIndexed { r, row ->
                    if (r > 0) text("; ", style, out)
                    row.children("m:e").forEachIndexed { c, e ->
                        if (c > 0) text(" ", style, out)
                        walk(e, style, out)
                    }
                }
                text("]", style, out)
            }
            "m:groupChr", "m:box", "m:borderBox", "m:phant", "m:e", "m:num", "m:den", "m:oMath", "m:oMathPara", "m:argPr" -> walk(k, style, out)
            "w:r" -> for (t in k.children("w:t")) text(t.text, style, out)
            else -> if (!k.name.endsWith("Pr")) walk(k, style, out)
        }
    }
}
}
