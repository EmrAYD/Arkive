package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.xml.parseDoubleOrNull

/**
 * Excel'in hazır tablo stilleri (TableStyleLight1-21, Medium1-28, Dark1-11): ECMA-376 tanımlarından üretilmiş kısa
 * kaynak dosyası. Satırlar "öğe[/bant] belirteçler": b (kalın), fc= (yazı rengi), fill=, bl/br/bt/bb/bv/bh= kenarlık
 * ("thin:T4:0.4" tür:renk). Renk "T<tema sırası>[:tint]" ya da altı haneli RGB.
 */
internal object TableStyles {

    private val specs: Map<String, Map<String, Pair<String, Int>>> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) { load() }

    /** Stil adının öğeleri: öğe türü → (belirteçler, bant genişliği). */
    fun spec(name: String): Map<String, Pair<String, Int>>? = specs[name]

    fun color(v: String, theme: IntArray): Int? {
        if (v.startsWith("T")) {
            val idx = v.substring(1).substringBefore(':').toIntOrNull() ?: return null
            val base = theme.getOrNull(idx) ?: return null
            val tint = v.substringAfter(':', "").parseDoubleOrNull() ?: 0.0
            return SheetColors.tint(base, tint)
        }
        if (v.startsWith("I")) return v.substring(1).toIntOrNull()?.let { IndexedColors.get(it) }
        return SheetColors.rgb(v)
    }

    private fun load(): Map<String, Map<String, Pair<String, Int>>> {
        val stream = TableStyles::class.java.getResourceAsStream("/com/eayd/arkive/doc/sheet/tableStyles.txt") ?: return emptyMap()
        val out = HashMap<String, Map<String, Pair<String, Int>>>()
        var name: String? = null
        var current = HashMap<String, Pair<String, Int>>()
        stream.bufferedReader(Charsets.UTF_8).useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                if (line.startsWith("#")) {
                    name?.let { out[it] = current }
                    name = line.substring(1).trim()
                    current = HashMap()
                    continue
                }
                val head = line.substringBefore(' ')
                val tokens = line.substringAfter(' ', "")
                val type = head.substringBefore('/')
                val size = head.substringAfter('/', "").toIntOrNull() ?: 1
                current[type] = tokens to size
            }
        }
        name?.let { out[it] = current }
        return out
    }
}
