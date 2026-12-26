package com.eayd.arkive.ai

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Beklenen değerler modelin Python kodundan (ema_onnx_aktar.py, ema-lightning ile aynı kurallar) alındı. */
class EmaTextTest {

    private val vocab = listOf("<pad>", "<unk>", " ") + "abcçdefgğhıijklmnoöprsştuüvyzqwx".map { it.toString() } +
        ".,?!'-:;\"".map { it.toString() }
    private val stoi = vocab.withIndex().filter { it.value.length == 1 }.associate { it.value[0] to it.index }

    @Test
    fun `alfabe turkce kucuk harf ve isaretleri sadelestirir`() {
        assertEquals(
            "istanbul'da ışık - cafe \"güzel\" kalem...",
            EmaText.alphabet("İstanbul'da IŞIK — café “güzel” 5 kalem…", vocab.toSet()),
        )
    }

    @Test
    fun `uzun metin cumle sonundan bolunur`() {
        val text = "bu belge, gül apartmanı yönetim kurulu'nun kat malikleri ve kiracılara yönelik duyurusudur ve " +
            "altı ocak iki bin yirmi yedi tarihinde yayınlanmıştır. belgede asansörün yıllık periyodik bakımı " +
            "nedeniyle on dört ocak iki bin yirmi yedi perşembe günü saat dokuz ile on yedi arasında çalışmayacağı " +
            "belirtilmiştir"
        assertEquals(
            listOf(
                EmaText.Piece(
                    "bu belge, gül apartmanı yönetim kurulu'nun kat malikleri ve kiracılara yönelik duyurusudur ve " +
                        "altı ocak iki bin yirmi yedi tarihinde yayınlanmıştır.",
                    0.25f,
                ),
                EmaText.Piece(
                    "belgede asansörün yıllık periyodik bakımı nedeniyle on dört ocak iki bin yirmi yedi perşembe " +
                        "günü saat dokuz ile on yedi arasında çalışmayacağı belirtilmiştir.",
                    0f,
                ),
            ),
            EmaText.chunk(text),
        )
        assertEquals(listOf(EmaText.Piece("kısa cümle, virgüllü.", 0f)), EmaText.chunk("kısa cümle, virgüllü"))
        assertEquals(emptyList<EmaText.Piece>(), EmaText.chunk(" ... "))
    }

    @Test
    fun `harf kimlikleri ve sozcukler`() {
        val letters = EmaText.letters("ben de geldim.", stoi)
        assertArrayEquals(longArrayOf(4, 8, 19, 2, 7, 8, 2, 10, 8, 17, 7, 14, 18, 35), letters.ids)
        assertArrayEquals(longArrayOf(0, 0, 0, 0, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2), letters.cw)
        assertArrayEquals(longArrayOf(0, 0, 0, 0, 4, 4, 4, 7, 7, 7, 7, 7, 7, 7), letters.wstart)
        assertEquals(1L, EmaText.letters("x€", stoi).ids[1])
    }

    @Test
    fun `kare plani harf surelerinden`() {
        val dur = floatArrayOf(1.2f, 2.5f, 0.4f, 0f, 3.1f, 1.6f, 0f, 2.2f, 2.6f, 1.9f, 0.3f, 0.8f, 1.5f, 0.7f)
        val cw = longArrayOf(0, 0, 0, 0, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2)
        val timeline = EmaText.timeline(dur, cw)
        assertArrayEquals(longArrayOf(0, 0, 0, 0, 1, 1, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2), timeline.fw)
        assertArrayEquals(
            floatArrayOf(
                0f, 0.25f, 0.5f, 0.75f,
                0f, 0.2f, 0.4f, 0.6f, 0.8f,
                0f, 0.1f, 0.2f, 0.3f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.9f,
            ),
            timeline.fp,
            1e-6f,
        )
        val short = EmaText.timeline(floatArrayOf(0.2f, 0.1f), longArrayOf(0, 0))
        assertArrayEquals(longArrayOf(0, 0), short.fw)
        assertArrayEquals(floatArrayOf(0f, 0.5f), short.fp, 1e-6f)
    }

    @Test
    fun `ayni tohum ayni gurultu`() {
        assertArrayEquals(EmaText.noise(7, 100), EmaText.noise(7, 100), 0f)
        assertTrue(!EmaText.noise(7, 100).contentEquals(EmaText.noise(8, 100)))
        assertEquals(12_000, EmaText.pauseSamples(EmaText.SENTENCE_PAUSE, 48_000))
    }
}
