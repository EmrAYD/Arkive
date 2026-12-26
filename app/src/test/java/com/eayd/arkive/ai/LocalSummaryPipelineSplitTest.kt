package com.eayd.arkive.ai

import com.eayd.arkive.i18n.AppLanguage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Modelin belirteç sınırına sığmayan bölümlerin ikiye bölünmesi. */
class LocalSummaryPipelineSplitTest {

    /** LiteRT-LM'in sınırı aşan girdide verdiği hata. */
    private fun tooLong() = IllegalStateException(
        "Failed to call nativeSendMessage: INVALID_ARGUMENT: Input token ids are too long. " +
            "Exceeding the maximum number of tokens allowed: 4632 >= 4096",
    )

    /** İstemin içindeki belge ya da bölüm metni [limit] karakterden uzunsa "çok uzun" diyen sahte model. */
    private class FakeModel(private val limit: Int, private val tooLong: () -> Exception) {
        val prompts = mutableListOf<String>()
        suspend fun ask(prompt: String, @Suppress("UNUSED_PARAMETER") maxTokens: Int): String {
            prompts += prompt
            val body = prompt.substringAfter("\n\n").substringAfter("\n")
            if (body.length > limit) throw tooLong()
            return "Bu belge, deneme belgesidir. Not ${prompts.size}."
        }
    }

    /** Tabloya benzeyen, sayı yoğun deneme metni. */
    private fun text(chars: Int): String = buildString {
        var i = 1
        while (length < chars) append("Satır ${i++}: 1.250 TL | 1.450 TL | 14.01.2027 | ABC-$i.\n")
    }.take(chars)

    @Test
    fun `tek istege sigmayan kisa belge ikiye bolunur`() = runBlocking {
        val model = FakeModel(limit = 2_500, tooLong = ::tooLong)
        val summary = LocalSummaryPipeline(AppLanguage.Turkish, model::ask).summarize(text(4_000))
        assertTrue(summary.startsWith("Bu belge"))
        // 1 başarısız tek istek + her parçanın notu + 1 birleştirme
        assertEquals(1 + LocalSummaryPipeline.halves(text(4_000)).size + 1, model.prompts.size)
        assertTrue(model.prompts.last().contains("BÖLÜM NOTLARI:"))
    }

    @Test
    fun `sigmayan bolum yeniden bolunur, digerleri aynen kalir`() = runBlocking {
        val model = FakeModel(limit = 5_000, tooLong = ::tooLong)
        val summary = LocalSummaryPipeline(AppLanguage.Turkish, model::ask).summarize(text(20_000))
        assertTrue(summary.isNotEmpty())
        // 3 bölüm (7.000'e kadar) sınırı aşar, her biri ikiye bölünür: 3 başarısız + 6 not + birleştirme(ler)
        assertEquals(3, model.prompts.count { it.substringAfter("\n\n").substringAfter("\n").length > 5_000 })
        assertTrue(model.prompts.last().contains("BÖLÜM NOTLARI:"))
    }

    @Test(expected = IllegalStateException::class)
    fun `baska hatalar aynen iletilir`() = runBlocking {
        LocalSummaryPipeline(AppLanguage.Turkish, { _, _ -> throw IllegalStateException("model açılamadı") })
            .summarize(text(3_000))
        Unit
    }

    @Test
    fun `cok kisa metin bolunmez, hata iletilir`() = runBlocking {
        val model = FakeModel(limit = 100, tooLong = ::tooLong)
        val error = runCatching { LocalSummaryPipeline(AppLanguage.Turkish, model::ask).summarize(text(900)) }
        assertTrue(error.isFailure)
        assertTrue(LocalSummaryPipeline.isTooLong(error.exceptionOrNull()!!))
    }

    @Test
    fun `cok uzun hatasi taninir`() {
        assertTrue(LocalSummaryPipeline.isTooLong(tooLong()))
        assertTrue(LocalSummaryPipeline.isTooLong(RuntimeException("sarmal", tooLong())))
        assertFalse(LocalSummaryPipeline.isTooLong(IllegalStateException("Model açılamadı")))
    }

    @Test
    fun `ikiye bolme metni kaybetmez`() {
        val t = text(5_000)
        val parts = LocalSummaryPipeline.halves(t)
        assertTrue(parts.size >= 2)
        assertTrue(parts.all { it.length <= t.length / 2 + 1 })
        assertEquals(t.replace(Regex("\\s"), ""), parts.joinToString("").replace(Regex("\\s"), ""))
    }
}
