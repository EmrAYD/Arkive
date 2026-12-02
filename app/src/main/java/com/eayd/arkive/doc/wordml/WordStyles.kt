package com.eayd.arkive.doc.wordml

import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.LabelSuffix
import com.eayd.arkive.doc.flow.NumberFormats
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.xml.XmlNode

/** word/styles.xml'deki stil. */
internal class StyleDef(
    val id: String,
    val type: String,
    val basedOn: String?,
    val pPr: XmlNode?,
    val rPr: XmlNode?,
    val tblPr: XmlNode?,
    val trPr: XmlNode?,
    val tcPr: XmlNode?,
    val conditional: Map<String, XmlNode>,
    val name: String,
)

/** Stil sayfası: varsayılanlar ve stiller; zincirler (basedOn) önbellekli. */
internal class StyleSheet(
    val defaultsP: XmlNode?,
    val defaultsR: XmlNode?,
    private val byId: Map<String, StyleDef>,
    val defaultParagraph: String?,
    val defaultTable: String?,
    val defaultCharacter: String?,
) {
    private val chains = HashMap<String, List<StyleDef>>()
    private val pCache = HashMap<String, PProps>()
    private val rCache = HashMap<String, RProps>()

    operator fun get(id: String?): StyleDef? = id?.let { byId[it] }

    /** En temelden başlayarak stil zinciri. */
    fun chain(id: String?): List<StyleDef> {
        if (id == null) return emptyList()
        return chains.getOrPut(id) {
            val out = ArrayList<StyleDef>()
            val seen = HashSet<String>()
            var cur: String? = id
            while (cur != null && seen.add(cur) && out.size < 30) {
                val def = byId[cur] ?: break
                out.add(def)
                cur = def.basedOn
            }
            out.reverse()
            out
        }
    }

    /** Paragraf stilinin (zinciriyle) paragraf özellikleri. */
    fun paragraphProps(id: String?, theme: Theme): PProps {
        val key = id ?: ""
        pCache[key]?.let { return it }
        val out = PProps()
        for (s in chain(id)) out.apply(s.pPr, theme)
        pCache[key] = out
        return out
    }

    /** Stil zincirinin yazı özellikleri (paragraf ya da karakter stili). */
    fun runProps(id: String?, theme: Theme): RProps {
        val key = id ?: ""
        rCache[key]?.let { return it }
        val out = RProps()
        for (s in chain(id)) out.apply(s.rPr, theme)
        rCache[key] = out
        return out
    }

    companion object {
        val EMPTY = StyleSheet(null, null, emptyMap(), null, null, null)

        fun parse(root: XmlNode?): StyleSheet {
            root ?: return EMPTY
            val defaults = root.child("w:docDefaults")
            val map = LinkedHashMap<String, StyleDef>()
            var dp: String? = null
            var dt: String? = null
            var dc: String? = null
            for (s in root.children("w:style")) {
                val id = s["styleId"] ?: s.child("w:name")?.get("val") ?: continue
                val type = s["type"] ?: "paragraph"
                val cond = HashMap<String, XmlNode>()
                for (c in s.children("w:tblStylePr")) c["type"]?.let { cond[it] = c }
                map[id] = StyleDef(
                    id, type, s.child("w:basedOn")?.get("val"), s.child("w:pPr"), s.child("w:rPr"), s.child("w:tblPr"),
                    s.child("w:trPr"), s.child("w:tcPr"), cond, s.child("w:name")?.get("val").orEmpty(),
                )
                val isDefault = s["default"] == "1" || s["default"] == "true"
                if (isDefault) when (type) {
                    "paragraph" -> if (dp == null) dp = id
                    "table" -> if (dt == null) dt = id
                    "character" -> if (dc == null) dc = id
                }
            }
            return StyleSheet(
                defaults?.path("w:pPrDefault", "w:pPr"), defaults?.path("w:rPrDefault", "w:rPr"), map, dp, dt, dc,
            )
        }
    }
}

/** Numaralandırma düzeyi. */
internal class NumLevel(
    val start: Int,
    val format: String,
    val text: String,
    val suffix: LabelSuffix,
    val align: Align,
    val pPr: XmlNode?,
    val rPr: XmlNode?,
    val restart: Int?,
    val legal: Boolean,
)

/**
 * word/numbering.xml: soyut numaralandırmalar, numId'ler, düzey geçersiz kılmaları ve sayaçlar. Sayaçlar
 * belge sırasıyla ilerler; üst düzey artınca alt düzeyler sıfırlanır.
 */
internal class Numbering(private val abstracts: Map<String, Map<Int, NumLevel>>, private val nums: Map<String, Num>) {

    class Num(val abstractId: String, val overrides: Map<Int, NumLevel>, val startOverrides: Map<Int, Int>)

    private val counters = HashMap<String, IntArray>()
    private val started = HashSet<String>()

    fun level(numId: String?, ilvl: Int): NumLevel? {
        val num = nums[numId ?: return null] ?: return null
        return num.overrides[ilvl] ?: abstracts[num.abstractId]?.get(ilvl)
    }

    /** Paragrafın numara metni ("1.2.", "a)", "•"); sayaçlar ilerletilir. Numarasızsa null. */
    fun next(numId: String?, ilvl: Int): Pair<String, NumLevel>? {
        val id = numId ?: return null
        if (id == "0") return null
        val num = nums[id] ?: return null
        val lvl = level(id, ilvl) ?: return null
        val key = num.abstractId
        val counter = counters.getOrPut(key) { IntArray(9) { Int.MIN_VALUE } }
        if (started.add("$id#$ilvl")) {
            num.startOverrides[ilvl]?.let { counter[ilvl] = it - 1 }
        }
        val current = if (counter[ilvl] == Int.MIN_VALUE) lvl.start else counter[ilvl] + 1
        counter[ilvl] = current
        for (k in ilvl + 1 until 9) {
            val sub = level(id, k)
            if (sub?.restart == 0) continue
            counter[k] = Int.MIN_VALUE
        }
        if (lvl.format == "bullet") return lvl.text to lvl
        var text = lvl.text
        for (k in 0..ilvl) {
            val l = level(id, k) ?: continue
            val v = if (counter[k] == Int.MIN_VALUE) l.start else counter[k]
            val fmt = if (lvl.legal && k < ilvl) "decimal" else l.format
            text = text.replace("%${k + 1}", format(v, fmt))
        }
        return text to lvl
    }

    companion object {
        val EMPTY = Numbering(emptyMap(), emptyMap())

        /** Word numaralandırma biçimiyle sayı ([NumberFormats.word]). */
        fun format(n: Int, fmt: String): String = NumberFormats.word(n, fmt)

        fun parse(root: XmlNode?): Numbering {
            root ?: return EMPTY
            fun levelOf(l: XmlNode): Pair<Int, NumLevel>? {
                val ilvl = l["ilvl"]?.toIntOrNull() ?: return null
                val fmt = l.child("w:numFmt")?.get("val") ?: "decimal"
                val bulletPicture = l.child("w:lvlPicBulletId") != null
                var text = l.child("w:lvlText")?.get("val") ?: ""
                if (fmt == "bullet" && (text.isEmpty() || bulletPicture)) text = "•"
                val suffix = when (l.child("w:suff")?.get("val")) {
                    "space" -> LabelSuffix.Space
                    "nothing" -> LabelSuffix.Nothing
                    else -> LabelSuffix.Tab
                }
                val align = when (l.child("w:lvlJc")?.get("val")) { "center" -> Align.Center; "right", "end" -> Align.Right; else -> Align.Left }
                return ilvl to NumLevel(
                    l.child("w:start")?.get("val")?.toIntOrNull() ?: 1, fmt, text, suffix, align,
                    l.child("w:pPr"), l.child("w:rPr"), l.child("w:lvlRestart")?.get("val")?.toIntOrNull(),
                    l.child("w:isLgl") != null,
                )
            }
            val abstracts = HashMap<String, Map<Int, NumLevel>>()
            val links = HashMap<String, String>()
            for (a in root.children("w:abstractNum")) {
                val id = a["abstractNumId"] ?: continue
                val levels = HashMap<Int, NumLevel>()
                for (l in a.children("w:lvl")) levelOf(l)?.let { levels[it.first] = it.second }
                abstracts[id] = levels
                a.child("w:numStyleLink")?.get("val")?.let { links[id] = it }
            }
            val nums = HashMap<String, Num>()
            for (n in root.children("w:num")) {
                val id = n["numId"] ?: continue
                val abs = n.child("w:abstractNumId")?.get("val") ?: continue
                val overrides = HashMap<Int, NumLevel>()
                val starts = HashMap<Int, Int>()
                for (o in n.children("w:lvlOverride")) {
                    val ilvl = o["ilvl"]?.toIntOrNull() ?: continue
                    o.child("w:startOverride")?.get("val")?.toIntOrNull()?.let { starts[ilvl] = it }
                    o.child("w:lvl")?.let { l -> levelOf(l)?.let { overrides[ilvl] = it.second } }
                }
                nums[id] = Num(abs, overrides, starts)
            }
            return Numbering(abstracts, nums)
        }
    }
}
