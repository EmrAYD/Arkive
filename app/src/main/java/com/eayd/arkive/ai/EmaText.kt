package com.eayd.arkive.ai

import java.text.Normalizer
import java.util.Random
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Telefonda çalışan doğal sesin ([EmaTts], EMA Lightning) metin adımları: modelin alfabesi, parçalara bölme, harf
 * kimlikleri ve kare planı. Modelin kendi Python kodundaki (ema-lightning: frontend, chunker, engine) kuralların
 * aynısıdır. Android'e bağlı değil, testlerle denenir.
 */
object EmaText {

    private const val TURKISH = "çğıöşüÇĞİÖŞÜ"
    private val TYPOGRAPHY = mapOf(
        '’' to "'", '‘' to "'", 'ʼ' to "'", '´' to "'", '`' to "'", '“' to "\"", '”' to "\"", '„' to "\"",
        '«' to "\"", '»' to "\"", '–' to "-", '—' to "-", '−' to "-", '…' to "...",
    )
    private val SPACES = Regex("\\s+")

    /**
     * Metni modelin alfabesine çevirir: Türkçe küçük harf (I -> ı, İ -> i), diğer dillerin işaretli harfleri
     * sadeleşir ("é" -> "e"), alfabede olmayan her şey boşluk olur. Sayılar önceden [SpeechReading] ile sözcüğe
     * çevrilmiş olmalıdır.
     */
    fun alphabet(text: String, vocab: Set<String>): String {
        val typed = buildString { text.forEach { c -> append(TYPOGRAPHY[c] ?: c.toString()) } }
        val lower = typed.replace("İ", "i").replace("I", "ı").lowercase()
        val out = StringBuilder()
        for (c in lower) {
            val plain = if (c in TURKISH) {
                c.toString()
            } else {
                Normalizer.normalize(c.toString(), Normalizer.Form.NFKD).filter { !isCombining(it) }
            }
            out.append(if (plain.isNotEmpty() && plain.all { it.toString() in vocab }) plain else " ")
        }
        return SPACES.replace(out, " ").trim()
    }

    private fun isCombining(c: Char): Boolean = when (Character.getType(c)) {
        Character.NON_SPACING_MARK.toInt(),
        Character.ENCLOSING_MARK.toInt(),
        Character.COMBINING_SPACING_MARK.toInt(),
        -> true
        else -> false
    }

    /** Bir parça ve ardından gelen sessizlik (saniye). */
    data class Piece(val text: String, val pause: Float)

    private const val LETTERS_PER_SECOND = 18f
    private const val MAX_SECONDS = 10f
    private const val MAX_LETTERS = 250
    const val SENTENCE_PAUSE = 0.25f
    const val CLAUSE_PAUSE = 0.12f
    private val CUTS = listOf(
        Regex("[.!?]+[\"')]*(?= )") to SENTENCE_PAUSE,
        Regex("[,;:](?= )") to CLAUSE_PAUSE,
        Regex("\\S(?= )") to CLAUSE_PAUSE,
    )
    private val LETTER = Regex("\\p{L}")

    /** Metni modelin tek seferde okuyabileceği (yaklaşık 10 saniyelik), cümle sonuyla biten parçalara böler. */
    fun chunk(text: String): List<Piece> {
        val limit = min(MAX_LETTERS, (LETTERS_PER_SECOND * MAX_SECONDS).toInt())
        val pieces = mutableListOf<Piece>()
        var rest = text.trim()
        while (rest.isNotEmpty()) {
            var cut = rest.length
            var pause = 0f
            if (rest.length > limit) {
                cut = limit
                val window = rest.substring(0, min(rest.length, limit + 1))
                for ((pattern, gap) in CUTS) {
                    val last = pattern.findAll(window).lastOrNull()
                    if (last != null) {
                        cut = last.range.last + 1
                        pause = gap
                        break
                    }
                }
            }
            val piece = rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
            if (LETTER.containsMatchIn(piece)) pieces += Piece(finish(piece), pause)
        }
        if (pieces.isNotEmpty()) pieces[pieces.lastIndex] = pieces.last().copy(pause = 0f)
        return pieces
    }

    /** Model cümle sonuyla biten parçalarla eğitildi. */
    private fun finish(piece: String): String {
        val core = piece.trimEnd('"', '\'', ')')
        return if (core.lastOrNull() in setOf('.', '!', '?')) piece else piece.trimEnd(',', ';', ':', '-', ' ') + "."
    }

    /** Harf kimlikleri, her harfin sözcüğü ve o sözcüğün ilk harfi. */
    class Letters(val ids: LongArray, val cw: LongArray, val wstart: LongArray) {
        val size: Int get() = ids.size
    }

    /** [stoi]: tek harflik alfabe girdilerinin sırası; bilinmeyen harf 1 ("<unk>") olur. */
    fun letters(piece: String, stoi: Map<Char, Int>): Letters {
        val ids = LongArray(piece.length) { (stoi[piece[it]] ?: 1).toLong() }
        val starts = piece.indices.filter { i -> piece[i] != ' ' && (i == 0 || piece[i - 1] == ' ') }
            .ifEmpty { listOf(0) }
        val bounds = listOf(0) + starts.drop(1) + listOf(piece.length)
        val cw = LongArray(piece.length)
        val wstart = LongArray(piece.length)
        for (w in 0 until bounds.size - 1) {
            for (i in bounds[w] until bounds[w + 1]) {
                cw[i] = w.toLong()
                wstart[i] = bounds[w].toLong()
            }
        }
        return Letters(ids, cw, wstart)
    }

    /** Kare planı: her karenin sözcüğü ([fw]) ve sözcük içindeki yeri ([fp], 0..1). */
    class Timeline(val fw: LongArray, val fp: FloatArray) {
        val frames: Int get() = fw.size
    }

    private const val MAX_WORD_FRAMES = 250
    private const val MAX_FRAMES = 3000

    /** Harf sürelerinden (kare cinsinden) sözcük başına kare sayısı, oradan kare planı. */
    fun timeline(dur: FloatArray, cw: LongArray): Timeline {
        val words = (cw.lastOrNull() ?: 0L).toInt() + 1
        val totals = DoubleArray(words)
        for (i in dur.indices) totals[cw[i].toInt()] += dur[i].toDouble()
        val counts = IntArray(words) { Math.rint(totals[it].toFloat().toDouble()).toInt().coerceIn(1, MAX_WORD_FRAMES) }
        // Model en az iki kare ister (çok kısa tek sözcüklük parça).
        if (counts.sum() < 2) counts[counts.lastIndex] += 2 - counts.sum()
        val frames = min(counts.sum(), MAX_FRAMES)
        val fw = LongArray(frames)
        val fp = FloatArray(frames)
        var frame = 0
        for (w in 0 until words) {
            for (k in 0 until counts[w]) {
                if (frame >= frames) break
                fw[frame] = w.toLong()
                fp[frame] = (k.toDouble() / counts[w].toDouble()).toFloat()
                frame++
            }
        }
        return Timeline(fw, fp)
    }

    /** Akış eşleme (flow matching) adımlarının başlangıç gürültüsü; aynı tohum aynı sesi verir. */
    fun noise(seed: Long, size: Int): FloatArray {
        val random = Random(seed)
        return FloatArray(size) { random.nextGaussian().toFloat() }
    }

    /** Parça arasındaki sessizliğin örnek sayısı. */
    fun pauseSamples(pause: Float, sampleRate: Int): Int = (pause * sampleRate).roundToInt()
}
