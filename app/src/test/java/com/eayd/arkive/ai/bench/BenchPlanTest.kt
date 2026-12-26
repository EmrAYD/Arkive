package com.eayd.arkive.ai.bench

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Model ölçümünün Android'e bağlı olmayan kuralları: model adları, plan, sonuç dosyası ve süre hesapları. */
class BenchPlanTest {

    private fun model(fileName: String) = BenchModel("/olcum/modeller/$fileName", fileName, 1L)

    private fun doc(id: String) = BenchDocument(id, "/olcum/belgeler/${id}_belge.txt", "${id}_belge.txt")

    @Test
    fun `model adi ve niceleme dosya adindan okunur`() {
        assertEquals("Gemma 4 E2B", BenchNames.displayName("gemma-4-E2B-it.litertlm"))
        assertEquals("Gemma 4 E4B", BenchNames.displayName("gemma-4-E4B-it.litertlm"))
        assertEquals("Qwen3.5 2B", BenchNames.displayName("Qwen3.5-2B_int8.litertlm"))
        assertEquals("Qwen3.5 4B", BenchNames.displayName("Qwen3.5-4B_mixed_int4.litertlm"))
        assertEquals("Ministral 3 3B", BenchNames.displayName("Ministral-3-3B-Instruct_int4.litertlm"))
        assertEquals("baska-model", BenchNames.displayName("baska-model.litertlm"))
        assertEquals("int8", BenchNames.quantization("Qwen3.5-2B_int8.litertlm"))
        assertEquals("mixed int4", BenchNames.quantization("Qwen3.5-4B_mixed_int4.litertlm"))
        assertEquals("int4", BenchNames.quantization("Ministral-3-3B-Instruct_int4.litertlm"))
        assertEquals("", BenchNames.quantization("gemma-4-E2B-it.litertlm"))
    }

    @Test
    fun `yenilenen gemma dosyasi ayri modeldir ve eski sonuclar onu atlatmaz`() {
        val fresh = model("gemma-4-E2B-it-20261214.litertlm")
        assertEquals("Gemma 4 E2B yeni dosya", fresh.displayName)
        assertEquals("Gemma_4_E2B_yeni_dosya_uygulama.csv", BenchNames.resultFileName(fresh, BenchBackend.App))
        assertEquals("Gemma 4 E2B", BenchNames.displayName("gemma-4-E2B-it.litertlm"))
        val done = mapOf("Gemma_4_E2B_uygulama.csv" to setOf("T01" to 1))
        val runs = BenchPlan.runs(listOf(fresh), listOf(doc("T01")), repeats = 1, backend = BenchBackend.App, done = done)
        assertEquals(1, runs.size)
    }

    @Test
    fun `yalniz qwen3_5 dosyalari her istekte yeniden yuklenir`() {
        assertTrue(BenchNames.prefersFreshEngine("Qwen3.5-2B_int8.litertlm"))
        assertFalse(BenchNames.prefersFreshEngine("gemma-4-E4B-it.litertlm"))
        assertFalse(BenchNames.prefersFreshEngine("Ministral-3-3B-Instruct_int4.litertlm"))
    }

    @Test
    fun `belge kimligi ve sonuc dosyasinin adi`() {
        assertEquals("T01", BenchNames.documentId("T01_apartman_duyurusu.txt"))
        assertEquals("T15", BenchNames.documentId("T15.md"))
        assertEquals("Gemma_4_E4B_uygulama.csv", BenchNames.resultFileName(model("gemma-4-E4B-it.litertlm"), BenchBackend.App))
        assertEquals("Qwen3.5_2B_cpu.csv", BenchNames.resultFileName(model("Qwen3.5-2B_int8.litertlm"), BenchBackend.Cpu))
    }

    @Test
    fun `plan belge sirasiyla gider ve yapilmis olcumleri atlar`() {
        val gemma = model("gemma-4-E2B-it.litertlm")
        val docs = listOf(doc("T02"), doc("T01"))
        val all = BenchPlan.runs(listOf(gemma), docs, repeats = 2, backend = BenchBackend.App, done = emptyMap())
        assertEquals(listOf("T01" to 1, "T01" to 2, "T02" to 1, "T02" to 2), all.map { it.document.id to it.run })

        val done = mapOf("Gemma_4_E2B_uygulama.csv" to setOf("T01" to 1, "T01" to 2, "T02" to 1))
        val rest = BenchPlan.runs(listOf(gemma), docs, repeats = 2, backend = BenchBackend.App, done = done)
        assertEquals(listOf("T02" to 2), rest.map { it.document.id to it.run })

        // Aynı model başka işlemciyle ölçülürse ayrı dosyaya yazılır; eski sonuçlar onu atlatmaz.
        val cpu = BenchPlan.runs(listOf(gemma), docs, repeats = 2, backend = BenchBackend.Cpu, done = done)
        assertEquals(4, cpu.size)
    }

    @Test
    fun `sonuc dosyasinin ilk sutunlari veri setindeki sablonla ayni`() {
        val sablon = "model,model_surumu,niceleme,cihaz,belge_id,calistirma,tarih,ilk_token_sn,toplam_sn,cikti_token," +
            "token_sn,tepe_bellek_mb,ozet,hata,sadakat,kapsam,ozluk,hakem,insan_kontrolu,notlar"
        assertEquals(sablon.split(","), BenchCsv.COLUMNS.take(20))
        assertEquals(BenchCsv.COLUMNS.size, BenchCsv.COLUMNS.toSet().size)
    }

    @Test
    fun `satir yazilir ve geri okunur`() {
        val ozet = "Bu belge, \"Gül Apartmanı\" duyurusudur.\nAidat 1.250 TL'den 1.450 TL'ye çıkıyor, toplantı 25 Ocak'ta."
        val text = BenchCsv.header + BenchCsv.line(
            mapOf("model" to "Gemma 4 E2B", "belge_id" to "T01", "calistirma" to 1, "toplam_sn" to 12.345, "ozet" to ozet,
                "motor_yenileme" to false),
        ) + BenchCsv.line(mapOf("belge_id" to "T02", "calistirma" to 3, "hata" to "Model açılamadı (gpu): bellek"))
        val rows = BenchCsv.parse(text)
        assertEquals(3, rows.size)
        val head = rows[0]
        assertEquals(ozet, rows[1][head.indexOf("ozet")])
        assertEquals("12.35", rows[1][head.indexOf("toplam_sn")])
        assertEquals("0", rows[1][head.indexOf("motor_yenileme")])
        assertEquals("", rows[1][head.indexOf("hata")])
        assertEquals(setOf("T01" to 1, "T02" to 3), BenchCsv.doneKeys(text))
    }

    @Test
    fun `hizli tahmin kapaliysa sonuc ayri dosyaya yazilir`() {
        val gemma = model("gemma-4-E2B-it.litertlm")
        assertEquals("Gemma_4_E2B_uygulama_tahminsiz.csv", BenchNames.resultFileName(gemma, BenchBackend.App, fast = false))
        val done = mapOf("Gemma_4_E2B_uygulama.csv" to setOf("T01" to 1))
        assertEquals(1, BenchPlan.runs(listOf(gemma), listOf(doc("T01")), 1, BenchBackend.App, done, fast = false).size)
        assertEquals(0, BenchPlan.runs(listOf(gemma), listOf(doc("T01")), 1, BenchBackend.App, done).size)
    }

    @Test
    fun `hatali satirlar yeniden olculmek uzere cikarilir`() {
        val text = BenchCsv.header +
            BenchCsv.line(mapOf("belge_id" to "T21", "calistirma" to 1, "ozet" to "Bu belge, \"rapor\", 2026.")) +
            BenchCsv.line(mapOf("belge_id" to "T22", "calistirma" to 1, "hata" to "Input token ids are too long")) +
            BenchCsv.line(mapOf("belge_id" to "T22", "calistirma" to 2, "hata" to "Input token ids are too long"))
        val (clean, removed) = BenchCsv.withoutErrors(text)
        assertEquals(2, removed)
        assertEquals(setOf("T21" to 1), BenchCsv.doneKeys(clean))
        assertEquals(BenchCsv.parse(text).take(2), BenchCsv.parse(clean))
        assertEquals(clean to 0, BenchCsv.withoutErrors(clean))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `bilinmeyen sutun reddedilir`() {
        BenchCsv.line(mapOf("yok_boyle_sutun" to 1))
    }

    @Test
    fun `yarim kalan olcum kaydi`() {
        val marker = BenchMarker("Gemma_4_E2B_uygulama.csv", "gemma-4-E2B-it.litertlm", "T07", 2)
        assertEquals(marker, BenchMarker.decode(marker.encode()))
        assertNull(BenchMarker.decode("bozuk"))
        assertNull(BenchMarker.decode("a|b|c|x"))
    }

    @Test
    fun `soguma beklemesi`() {
        assertTrue(Cooldown.shouldWait(30.0, 1_000))
        assertFalse(Cooldown.shouldWait(30.0, Cooldown.MIN_MS))
        assertTrue(Cooldown.shouldWait(38.0, 60_000))
        assertFalse(Cooldown.shouldWait(38.0, Cooldown.MAX_MS))
        assertFalse(Cooldown.shouldWait(null, Cooldown.MIN_MS))
    }

    @Test
    fun `istek olcumleri toplanir`() {
        val totals = RunTotals.of(
            listOf(
                CallStat(wallMs = 3_000, ttftSec = 0.8, prefillTokens = 2_000, decodeTokens = 200,
                    prefillTokensPerSec = 1_000.0, decodeTokensPerSec = 20.0),
                CallStat(wallMs = 2_000, ttftSec = 0.5, prefillTokens = 500, decodeTokens = 100,
                    prefillTokensPerSec = 500.0, decodeTokensPerSec = 10.0),
            ),
        )
        assertEquals(2, totals.calls)
        assertEquals(0.8, totals.firstTtftSec!!, 1e-9)
        assertEquals(2_500, totals.inputTokens)
        assertEquals(300, totals.outputTokens)
        // Hız, belirteçlerin toplam üretim süresine bölünmesiyle bulunur: 300 / (10 + 10 sn) = 15.
        assertEquals(15.0, totals.decodeTokensPerSec!!, 1e-9)
        assertEquals(2_500 / 3.0, totals.prefillTokensPerSec!!, 1e-9)

        val unknown = RunTotals.of(listOf(CallStat(wallMs = 1_000), CallStat(wallMs = 1_000, decodeTokens = 50)))
        assertNull(unknown.outputTokens)
        assertNull(unknown.decodeTokensPerSec)
    }

    @Test
    fun `sure bicimi ve kalan sure`() {
        assertEquals("1:05", BenchFormat.duration(65_000))
        assertEquals("1:01:01", BenchFormat.duration(3_661_000))
        assertNull(BenchFormat.remainingMs(emptyList(), 10))
        assertEquals(30_000L, BenchFormat.remainingMs(listOf(2_000L, 4_000L), 10))
    }
}
