package com.eayd.arkive.doc.html

import com.eayd.arkive.doc.xml.XmlNode

/** CSS bildirimi: özellik ve değer; !important öncelikli. */
class CssDecl(val prop: String, val value: String, val important: Boolean)

/** Basit seçici parçası: etiket, sınıflar ve kimlik. */
class CssCompound(val tag: String?, val classes: List<String>, val id: String?) {
    fun matches(n: XmlNode): Boolean {
        val local = n.name.substringAfter(':').lowercase()
        if (tag != null && tag != "*" && tag != local) return false
        if (id != null && n["id"] != id) return false
        if (classes.isNotEmpty()) {
            val cls = n["class"]?.split(' ', '\t', '\n')?.filter { it.isNotEmpty() } ?: return false
            if (!classes.all { it in cls }) return false
        }
        return true
    }
}

/** Seçici: sağdan sola soy zinciri ([parts] son öğe hedef). */
class CssSelector(val parts: List<CssCompound>, val specificity: Int)

class CssRule(val selector: CssSelector, val decls: List<CssDecl>, val order: Int)

/**
 * Küçük CSS ayrıştırıcı ve eşleyici: kurallar, @media içindekiler (ekran ve tümü), etiket/sınıf/kimlik seçicileri ve
 * soy birleştiricisi. Sözde sınıflı ve öznitelikli seçiciler atlanır.
 */
class CssSheet {
    val rules = ArrayList<CssRule>()
    private var order = 0

    /** @page kurallarının bildirimleri (sayfa boyutu ve kenar boşlukları); sonraki öncekini ezer. */
    val page = LinkedHashMap<String, String>()

    fun add(css: String) {
        val text = css.replace(RX_CSS_1, " ").replace("<!--", " ").replace("-->", " ")
        parseBlock(text)
    }

    private fun parseBlock(text: String) {
        var i = 0
        while (i < text.length) {
            while (i < text.length && text[i].isWhitespace()) i++
            val open = text.indexOf('{', i)
            if (open < 0) break
            if (i < text.length && text[i] == '@') {
                val semi = text.indexOf(';', i)
                if (semi in 0 until open) {
                    i = semi + 1
                    continue
                }
            }
            val head = text.substring(i, open).trim()
            if (head.startsWith("@")) {
                val end = matching(text, open)
                if (head.startsWith("@media", ignoreCase = true)) {
                    val q = head.removePrefix("@media").lowercase()
                    if (q.isBlank() || "screen" in q || "all" in q) parseBlock(text.substring(open + 1, end))
                } else if (head.startsWith("@page", ignoreCase = true) && ':' !in head) {
                    for (d in declarations(text.substring(open + 1, end))) page[d.prop] = d.value
                }
                i = end + 1
                continue
            }
            val close = text.indexOf('}', open)
            if (close < 0) break
            val body = text.substring(open + 1, close)
            val decls = declarations(body)
            for (sel in head.split(',')) {
                val s = selector(sel.trim()) ?: continue
                rules.add(CssRule(s, decls, order++))
            }
            i = close + 1
        }
    }

    private fun matching(text: String, open: Int): Int {
        var depth = 0
        for (k in open until text.length) {
            when (text[k]) {
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return k }
            }
        }
        return text.length - 1
    }

    fun selector(s: String): CssSelector? {
        if (s.isEmpty() || ':' in s || '[' in s || '+' in s || '~' in s) return null
        val parts = ArrayList<CssCompound>()
        var spec = 0
        for (tok in s.replace(">", " ").split(RX_CSS_2).filter { it.isNotEmpty() }) {
            var tag: String? = null
            val classes = ArrayList<String>()
            var id: String? = null
            val m = RX_CSS_3.findAll(tok)
            for (g in m) {
                val kind = g.groupValues[1]
                val name = g.groupValues[2]
                when (kind) {
                    "#" -> { id = name; spec += 100 }
                    "." -> { classes.add(name); spec += 10 }
                    else -> { tag = name.lowercase(); if (name != "*") spec += 1 }
                }
            }
            parts.add(CssCompound(tag, classes, id))
        }
        if (parts.isEmpty()) return null
        return CssSelector(parts, spec)
    }

    /** Öğeye uyan bildirimler, özgüllük ve sıraya göre. */
    fun matched(n: XmlNode, ancestors: List<XmlNode>): List<CssDecl> {
        val hits = ArrayList<CssRule>()
        for (r in rules) if (matches(r.selector, n, ancestors)) hits.add(r)
        hits.sortWith(compareBy({ it.selector.specificity }, { it.order }))
        val out = ArrayList<CssDecl>()
        for (r in hits) out.addAll(r.decls)
        return out
    }

    private fun matches(s: CssSelector, n: XmlNode, ancestors: List<XmlNode>): Boolean {
        val parts = s.parts
        if (!parts.last().matches(n)) return false
        var ai = ancestors.size - 1
        for (k in parts.size - 2 downTo 0) {
            var found = false
            while (ai >= 0) {
                val a = ancestors[ai--]
                if (parts[k].matches(a)) { found = true; break }
            }
            if (!found) return false
        }
        return true
    }

    companion object {
        fun declarations(body: String): List<CssDecl> {
            val out = ArrayList<CssDecl>()
            for (d in body.split(';')) {
                val c = d.indexOf(':')
                if (c <= 0) continue
                val prop = d.substring(0, c).trim().lowercase()
                var value = d.substring(c + 1).trim()
                val important = value.endsWith("!important", ignoreCase = true)
                if (important) value = value.dropLast(10).trim()
                if (prop.isNotEmpty() && value.isNotEmpty()) out.add(CssDecl(prop, value, important))
            }
            return out
        }
    }
}

private val RX_CSS_1 = Regex("/\\*.*?\\*/", RegexOption.DOT_MATCHES_ALL)
private val RX_CSS_2 = Regex("\\s+")
private val RX_CSS_3 = Regex("([#.]?)([A-Za-z0-9_\\-*]+)")
