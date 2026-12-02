package com.eayd.arkive.doc.font

import java.util.concurrent.ConcurrentHashMap

/**
 * Çizimde kullanılacak yazı yüzü. [id] gömülü font dosyasının adıdır (assets/fonts/<id>.ttf). [widthScale] ölçüleri
 * uyumlu olmayan bir fontun yerine kullanılan yüzü yatayda daraltır ya da genişletir.
 */
class FontFace internal constructor(
    val id: String,
    val bold: Boolean,
    val italic: Boolean,
    private val metricsSource: () -> FontMetrics?,
    val widthScale: Float = 1f,
) {
    val metrics: FontMetrics? by lazy { metricsSource() }

    /** Tek satır yüksekliği (em). */
    val lineHeight: Float get() = metrics?.lineHeight ?: 1.15f
    val ascent: Float get() = metrics?.ascent ?: 0.9f
    val descent: Float get() = metrics?.descent ?: 0.25f
    val capHeight: Float get() = metrics?.capHeight ?: 0.7f
    val xHeight: Float get() = metrics?.xHeight ?: 0.5f
    val underlinePosition: Float get() = metrics?.underlinePosition ?: 0.1f
    val underlineThickness: Float get() = metrics?.underlineThickness ?: 0.05f
    val strikePosition: Float get() = metrics?.strikePosition ?: 0.26f
    val strikeThickness: Float get() = metrics?.strikeThickness ?: 0.05f

    /** Kod noktasının genişliği (em). Fontta yoksa sistem yedek fontunun yaklaşık genişliği. */
    fun advance(cp: Int): Float {
        val a = metrics?.advance(cp) ?: Float.NaN
        return (if (a.isNaN()) FontBook.fallbackAdvance(cp) else a) * widthScale
    }

    /** [text] içindeki [start]..[end] aralığının genişliği (em). */
    fun measure(text: CharSequence, start: Int = 0, end: Int = text.length): Float {
        var w = 0f
        var i = start
        while (i < end) {
            val ch = text[i]
            val cp = if (ch.isHighSurrogate() && i + 1 < end && text[i + 1].isLowSurrogate()) {
                i++
                Character.toCodePoint(ch, text[i])
            } else ch.code
            w += advance(cp)
            i++
        }
        return w
    }

    fun hasGlyph(cp: Int): Boolean = metrics?.hasGlyph(cp) ?: false

    override fun toString(): String = if (widthScale == 1f) id else "$id×$widthScale"
}

/** Genel font türü; ad tanınmazsa bu türden gömülü font seçilir. */
enum class FontGeneric { Sans, Serif, Mono }

/**
 * Gömülü fontlar ve ad eşlemesi. Office'in fontlarına ölçüce uyumlu açık lisanslı fontlar: Calibri → Carlito,
 * Cambria → Caladea, Arial → Liberation Sans, Times New Roman → Liberation Serif, Courier New → Liberation Mono.
 * Diğer adlar en yakın türe, gerekirse genişlik çarpanıyla eşlenir.
 */
class FontBook(private val loader: (String) -> ByteArray?) {

    private val metrics = ConcurrentHashMap<String, Any>()
    private val faces = ConcurrentHashMap<String, FontFace>()

    private fun load(id: String): FontMetrics? {
        val cached = metrics[id]
        if (cached != null) return cached as? FontMetrics
        val parsed = loader(id)?.let { TrueType.parse(it) }?.let { m ->
            if (id.startsWith("Caladea")) m.withVertical(CAMBRIA_ASCENT, CAMBRIA_DESCENT) else m
        }
        metrics[id] = parsed ?: NONE
        return parsed
    }

    private fun face(family: Family, bold: Boolean, italic: Boolean, scale: Float): FontFace {
        val id = family.file + "-" + when {
            bold && italic -> "BoldItalic"
            bold -> "Bold"
            italic -> "Italic"
            else -> "Regular"
        }
        val key = if (scale == 1f) id else "$id@$scale"
        return faces.getOrPut(key) { FontFace(id, bold, italic, { load(id) }, scale) }
    }

    /** Font adına ve stile göre yüz. [generic] ad tanınmazsa kullanılacak tür. */
    fun resolve(name: String?, bold: Boolean = false, italic: Boolean = false, generic: FontGeneric? = null): FontFace {
        val key = normalize(name)
        val known = KNOWN[key]
        if (known != null) return face(known.first, bold || known.third, italic, known.second)
        val family = when (generic ?: guess(key)) {
            FontGeneric.Serif -> Family.SERIF
            FontGeneric.Mono -> Family.MONO
            FontGeneric.Sans -> Family.SANS
        }
        return face(family, bold, italic, 1f)
    }

    /** Ön tanımlı yüz: Carlito (Calibri). */
    val default: FontFace get() = face(Family.CARLITO, bold = false, italic = false, scale = 1f)

    private enum class Family(val file: String) {
        CARLITO("Carlito"), CALADEA("Caladea"),
        SANS("LiberationSans"), SERIF("LiberationSerif"), MONO("LiberationMono"),
    }

    companion object {
        private val NONE = Any()

        /** Cambria'nın dikey ölçüleri: Caladea genişlikte uyumlu ama satır yüksekliği daha büyük. */
        private const val CAMBRIA_ASCENT = 1946f / 2048f
        private const val CAMBRIA_DESCENT = 455f / 2048f

        /** Uygulama başlarken kurulan kitap; kurulmadıysa ölçüler yaklaşık hesaplanır. */
        @Volatile
        var current: FontBook = FontBook { null }

        private val SUFFIXES = listOf(
            " tur", " cyr", " ce", " baltic", " greek", " hebrew", " arabic", " vietnamese", " (w1)", " (turkish)",
            " (arabic)", " (hebrew)", " (greek)", " (cyrillic)", " (vietnamese)", " (baltic)", " (central european)",
        )

        private val SPACES = Regex("\\s+")
        private val MT_SUFFIX = Regex("(psmt|\\s?mt)$")
        private val STYLE_SUFFIX = Regex("-(bold|italic|oblique|bolditalic|boldoblique|regular|roman)$")
        private val normalized = java.util.concurrent.ConcurrentHashMap<String, String>()

        /** Karşılaştırma için sade font adı ("Arial Tur" → "arial"); sonuçlar önbellekte tutulur. */
        fun normalize(name: String?): String {
            name ?: return ""
            normalized[name]?.let { return it }
            var n = name.lowercase().trim().trim('"', '\'').substringBefore(',').trim()
            n = n.replace('_', ' ').replace(SPACES, " ")
            for (s in SUFFIXES) if (n.endsWith(s)) n = n.removeSuffix(s).trim()
            n = n.replace(MT_SUFFIX, "").trim()
            n = n.replace(STYLE_SUFFIX, "")
            if (normalized.size < 4096) normalized[name] = n
            return n
        }

        private fun guess(key: String): FontGeneric = when {
            key.isEmpty() -> FontGeneric.Sans
            MONO_WORDS.any { it in key } -> FontGeneric.Mono
            "sans" in key || "gothic" in key || "grotesk" in key -> FontGeneric.Sans
            SERIF_WORDS.any { it in key } -> FontGeneric.Serif
            else -> FontGeneric.Sans
        }

        private val MONO_WORDS = listOf("mono", "courier", "consol", "code", "typewriter", "fixed", "terminal", "console")
        private val SERIF_WORDS = listOf(
            "serif", "times", "roman", "georgia", "garamond", "book", "palatino", "century", "minion", "baskerville",
            "bodoni", "didot", "caslon", "cambria", "constantia", "batang", "mincho", "song", "ming", "schoolbook",
            "antiqua", "goudy", "perpetua", "rockwell", "cooper", "charter", "lora", "merriweather", "playfair", "pt serif",
        )

        private val KNOWN: Map<String, Triple<Family, Float, Boolean>> = buildMap {
            fun put(f: Family, scale: Float, vararg names: String, bold: Boolean = false) {
                for (n in names) put(n, Triple(f, scale, bold))
            }
            put(Family.CARLITO, 1f, "calibri", "calibri light", "carlito", "calibri body")
            put(Family.CALADEA, 1f, "cambria", "cambria math", "caladea")
            put(
                Family.SANS, 1f, "arial", "arial unicode ms", "arimo", "helvetica", "helvetica neue", "liberation sans",
                "microsoft sans serif", "ms sans serif", "nimbus sans", "nimbus sans l", "sans-serif", "sans", "swiss",
                "aptos", "aptos display", "aptos narrow",
            )
            put(Family.SANS, 1.13f, "verdana", "dejavu sans", "bitstream vera sans")
            put(Family.SANS, 0.97f, "tahoma", "segoe ui", "segoe ui light", "segoe ui semibold", "candara")
            put(Family.SANS, 0.98f, "trebuchet ms", "roboto", "noto sans", "open sans", "lato", "source sans pro")
            put(Family.SANS, 1.12f, "century gothic", "avant garde", "futura")
            put(Family.SANS, 0.94f, "gill sans", "gill sans mt", "franklin gothic book", "franklin gothic medium", "corbel")
            put(Family.SANS, 1.06f, "lucida sans", "lucida sans unicode", "lucida grande", "comic sans ms")
            put(Family.SANS, 0.82f, "arial narrow", "helvetica narrow", "liberation sans narrow")
            put(Family.SANS, 0.85f, "impact", "haettenschweiler", bold = true)
            put(Family.SANS, 1.18f, "arial black", "helvetica black", bold = true)
            put(Family.SANS, 1f, "arial rounded mt bold", bold = true)
            put(
                Family.SERIF, 1f, "times new roman", "times", "tinos", "liberation serif", "nimbus roman",
                "nimbus roman no9 l", "serif", "ms serif", "roman", "tms rmn",
            )
            put(Family.SERIF, 1.08f, "georgia", "gelasio", "century schoolbook", "new century schoolbook")
            put(Family.SERIF, 0.92f, "garamond", "eb garamond", "adobe garamond pro", "minion pro", "baskerville old face")
            put(Family.SERIF, 1.04f, "book antiqua", "palatino linotype", "palatino", "constantia")
            put(Family.SERIF, 1.15f, "bookman old style", "bookman")
            put(Family.MONO, 1f, "courier new", "courier", "cousine", "liberation mono", "monospace", "modern",
                "lucida console", "dejavu sans mono", "menlo", "source code pro", "monaco")
            put(Family.MONO, 0.917f, "consolas")
        }

        /** Fontta bulunmayan karakter için sistem yedek fontunun yaklaşık genişliği (em). */
        fun fallbackAdvance(cp: Int): Float = when {
            cp == 0x09 || cp == 0x0A || cp == 0x0D -> 0f
            cp in 0x0300..0x036F || cp in 0x1AB0..0x1AFF || cp in 0x1DC0..0x1DFF || cp in 0x20D0..0x20FF ||
                cp in 0xFE00..0xFE0F || cp in 0xFE20..0xFE2F -> 0f
            cp in 0x200B..0x200F || cp in 0x2028..0x202E || cp in 0x2060..0x2064 || cp == 0xFEFF || cp == 0xAD -> 0f
            cp in 0x1100..0x115F || cp in 0x2E80..0xA4CF || cp in 0xAC00..0xD7A3 || cp in 0xF900..0xFAFF ||
                cp in 0xFE30..0xFE4F || cp in 0xFF00..0xFF60 || cp in 0xFFE0..0xFFE6 || cp in 0x1F000..0x1FAFF ||
                cp in 0x20000..0x3FFFD -> 1f
            cp in 0x2190..0x2BFF -> 0.8f
            cp in 0x0590..0x08FF -> 0.5f
            else -> 0.6f
        }
    }
}
