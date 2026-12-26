package com.eayd.arkive.assistant

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class AssistantRepliesTest {

    private fun q(text: String): FileQuery {
        val now = Calendar.getInstance(TimeZone.getTimeZone("Europe/Istanbul")).apply {
            clear()
            set(2026, Calendar.DECEMBER, 19, 15, 30, 0)
        }
        return (AssistantParser.parse(text, now) as AssistantIntent.Files).query
    }

    private fun tr(text: String, total: Int, shown: Int = minOf(total, q(text).limit), size: String = "12 MB") =
        TrReplies.header(q(text), total, shown, size)

    private fun en(text: String, total: Int, shown: Int = minOf(total, q(text).limit), size: String = "12 MB") =
        EnReplies.header(q(text), total, shown, size)

    @Test
    fun `turkce basliklar`() {
        assertEquals("Son yüklediğiniz 5 dosya:", tr("Son yüklediğim 5 dosya", 40))
        assertEquals("12 PDF buldum, en yeni 10 tanesi:", tr("PDF'leri göster", 12))
        assertEquals("3 resim buldum:", tr("resimleri göster", 3))
        assertEquals("Özeti çıkarılmış 4 belge buldum:", tr("özet çıkarılmış dökümanları göster", 4))
        assertEquals("Bu hafta yüklenen 2 dosya buldum:", tr("bu hafta yüklenenler", 2))
        assertEquals("En büyük 3 dosya:", tr("en büyük 3 dosya", 50))
        assertEquals("En büyük dosya:", tr("en büyük dosyam", 50))
        assertEquals("Bu ay yüklenen son 2 PDF:", tr("bu ay yüklediğim son 2 pdf", 9))
        assertEquals("İlk yüklediğiniz 3 dosya:", tr("ilk yüklediğim 3 dosya", 9))
        assertEquals("Toplam 7 PDF var.", tr("Kaç PDF'im var?", 7))
        assertEquals("Özeti çıkarılmış 4 belge var.", tr("kaç tane özeti çıkarılmış belge var", 4))
        assertEquals("15 resim toplam 12 MB yer kaplıyor.", tr("Resimler ne kadar yer kaplıyor?", 15))
        assertEquals("1 video 12 MB yer kaplıyor.", tr("videolar ne kadar yer kaplıyor", 1))
        assertEquals("2 favori dosya buldum:", tr("favori dosyalarım", 2))
        assertEquals("Favori dosya bulamadım.", tr("favori dosyalarım", 0))
        assertEquals("Toplam 3 favori PDF var.", tr("kaç favori pdf var", 3))
        assertEquals("Özeti olmayan 6 PDF buldum:", tr("özeti olmayan PDF'ler", 6))
        assertEquals("Adında ya da içinde “bütçe” geçen 2 belge buldum:", tr("içinde “bütçe” geçen belgeler", 2))
        assertEquals("Mart 2026'da yüklenen 3 dosya buldum:", tr("Mart'ta yüklenenler", 3))
        assertEquals("2025'te yüklenen 3 resim buldum:", tr("2025'te yüklenen resimler", 3))
        assertEquals("Son 7 günde yüklenen 3 dosya buldum:", tr("son 7 günde yüklenenler", 3))
        assertEquals("12 belge, ada göre ilk 10 tanesi:", tr("belgeleri ada göre sırala", 12))
        assertEquals("7 PDF buldum, en yenisi:", tr("bana bir pdf bul", 7))
    }

    @Test
    fun `gorsel aramayla bulunanlar`() {
        val dogs = q("köpek olan fotoğraflar").copy(visual = true)
        assertEquals("“köpek” ile ilgili 3 resim buldum:", TrReplies.header(dogs, 3, 3, ""))
        assertEquals("“köpek” ile ilgili resim bulamadım.", TrReplies.header(dogs, 0, 0, ""))
        val en = q("photos of dogs").copy(visual = true)
        assertEquals("I found 2 images related to “dogs”:", EnReplies.header(en, 2, 2, ""))
    }

    @Test
    fun `turkce bulunamadi`() {
        assertEquals("Bu hafta yüklenen PDF bulamadım.", tr("bu hafta yüklenen PDF'ler", 0))
        assertEquals("Hiç dosya bulamadım.", tr("dosyalarım", 0))
        assertEquals("Adında ya da içinde “fatura” geçen dosya bulamadım.", tr("fatura", 0))
        assertEquals("Özeti çıkarılmış belge bulamadım.", tr("özetlenmiş belgeler", 0))
    }

    @Test
    fun `yil ekleri`() {
        val cases = mapOf(
            2026 to "da", 2025 to "te", 2024 to "te", 2023 to "te", 2022 to "de", 2021 to "de", 2020 to "de",
            2019 to "da", 2010 to "da", 2030 to "da", 2040 to "ta", 2000 to "de", 2100 to "de", 1990 to "da",
        )
        for ((year, suffix) in cases) assertEquals("$year", suffix, TrReplies.locative(year))
    }

    @Test
    fun `ingilizce basliklar`() {
        assertEquals("Your 5 most recent files:", en("My last 5 uploads", 40))
        assertEquals("I found 12 PDFs, here are the 10 newest:", en("Show my PDFs", 12))
        assertEquals("I found 1 image:", en("Show images", 1))
        assertEquals("I found 4 summarized documents:", en("Summarized documents", 4))
        assertEquals("I found 2 files uploaded this week:", en("Uploaded this week", 2))
        assertEquals("Your 5 largest files:", en("5 largest files", 50))
        assertEquals("You have 7 PDFs.", en("How many PDFs do I have?", 7))
        assertEquals("I found 2 favorite files:", en("My favorite files", 2))
        assertEquals("15 images take up 12 MB in total.", en("How much space do images take?", 15))
        assertEquals("I couldn't find any PDFs without a summary.", en("PDFs without a summary", 0))
        assertEquals("I found 3 documents mentioning “budget”:", en("Documents mentioning \"budget\"", 3))
        assertEquals("Your oldest image:", en("oldest photo", 9))
        assertEquals("I found 3 files uploaded in March 2026:", en("uploaded in March", 3))
        assertEquals("I found 3 files uploaded in the last 7 days:", en("last 7 days", 3))
        assertEquals("I found 7 PDFs, here is the newest:", en("find one pdf", 7))
    }

    @Test
    fun `ingilizce cevaplarda turkce harf yok`() {
        val turkish = Regex("[çğıöşüÇĞİÖŞÜ]")
        for (kind in AssistantKind.entries) {
            assertFalse(turkish.containsMatchIn(EnReplies.noun(setOf(kind), 2)))
        }
        assertFalse(turkish.containsMatchIn(EnReplies.textDropped("x")))
    }

    @Test
    fun `tahmin edilen kelime notu`() {
        assertEquals(
            "Adında ya da içinde “köpek” geçen bir şey bulamadım; o kelimeye bakmadan aradım.",
            TrReplies.textDropped("köpek"),
        )
    }
}
