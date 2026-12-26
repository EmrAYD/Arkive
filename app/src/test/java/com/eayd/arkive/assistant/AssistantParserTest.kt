package com.eayd.arkive.assistant

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AssistantParserTest {

    private val zone = TimeZone.getTimeZone("Europe/Istanbul")

    /** 19 Aralık 2026 cumartesi 15:30, İstanbul. */
    private fun now(): Calendar = Calendar.getInstance(zone).apply {
        clear()
        set(2026, Calendar.DECEMBER, 19, 15, 30, 0)
    }

    private fun query(text: String): FileQuery {
        val intent = AssistantParser.parse(text, now())
        assertTrue("$text -> $intent", intent is AssistantIntent.Files)
        return (intent as AssistantIntent.Files).query
    }

    private fun at(year: Int, month: Int, day: Int, hour: Int = 0, minute: Int = 0): Long =
        Calendar.getInstance(zone).apply {
            clear()
            set(year, month - 1, day, hour, minute, 0)
        }.timeInMillis

    @Test
    fun `hocanin ornekleri`() {
        query("Son yüklediğim 5 dosya").let {
            assertEquals(AssistantSort.Newest, it.sort)
            assertTrue(it.sortAsked)
            assertEquals(5, it.limit)
            assertTrue(it.kinds.isEmpty())
            assertNull(it.text)
        }
        assertEquals(setOf(AssistantKind.Pdf), query("PDF'leri göster").kinds)
        assertEquals(setOf(AssistantKind.Image), query("resimleri göster").kinds)
        query("özet çıkarılmış dökümanları göster").let {
            assertEquals(true, it.hasSummary)
            assertEquals(setOf(AssistantKind.Document), it.kinds)
            assertNull(it.text)
        }
    }

    @Test
    fun `turkce harf ve buyuk harf fark etmez`() {
        assertEquals(query("ÖZET ÇIKARILMIŞ PDF'LER"), query("ozet cikarilmis pdfler"))
        assertEquals(setOf(AssistantKind.Image), query("FOTOĞRAFLARIM").kinds)
        assertEquals(setOf(AssistantKind.Image), query("IMAGES").kinds)
    }

    @Test
    fun `turler`() {
        val cases = mapOf(
            "videolarım" to AssistantKind.Video,
            "ses kayıtlarım" to AssistantKind.Audio,
            "şarkılar" to AssistantKind.Audio,
            "word belgeleri" to AssistantKind.Word,
            "excel tabloları" to AssistantKind.Excel,
            "sunumlarım" to AssistantKind.Presentation,
            "slaytlar" to AssistantKind.Presentation,
            "metin dosyaları" to AssistantKind.Text,
            "zip arşivleri" to AssistantKind.Archive,
            "belgelerim" to AssistantKind.Document,
            "resmim" to AssistantKind.Image,
            "ekran görüntüleri" to AssistantKind.Image,
            "show my videos" to AssistantKind.Video,
            "presentations" to AssistantKind.Presentation,
        )
        for ((text, kind) in cases) assertEquals(text, setOf(kind), query(text).kinds)
    }

    @Test
    fun `belge ile birlikte belirli tur yazilirsa belirli tur kalir`() {
        assertEquals(setOf(AssistantKind.Pdf), query("PDF belgeleri").kinds)
        assertEquals(setOf(AssistantKind.Pdf, AssistantKind.Word), query("PDF ve Word belgeleri").kinds)
        assertEquals(setOf(AssistantKind.Image, AssistantKind.Document), query("resimler ve belgeler").kinds)
    }

    @Test
    fun `ozeti olmayanlar`() {
        assertEquals(false, query("özeti olmayan PDF'ler").hasSummary)
        assertEquals(false, query("özetsiz belgeler").hasSummary)
        assertEquals(false, query("özeti çıkarılmamış dosyalar").hasSummary)
        assertEquals(false, query("özetlenmemiş belgeler").hasSummary)
        assertEquals(false, query("PDFs without a summary").hasSummary)
        assertEquals(false, query("unsummarized documents").hasSummary)
        assertEquals(true, query("özetlenmiş belgeler").hasSummary)
        assertEquals(true, query("summarized documents").hasSummary)
    }

    @Test
    fun `tarihler`() {
        val today = at(2026, 12, 19)
        assertEquals(TimeRange(today, null), query("bugün yüklenenler").period!!.range(now()))
        assertEquals(TimeRange(at(2026, 12, 18), today), query("dün yüklediğim dosyalar").period!!.range(now()))
        // Hafta pazartesi başlar: 19 Aralık cumartesi, haftanın başı 14 Aralık.
        assertEquals(TimeRange(at(2026, 12, 14), null), query("bu hafta yüklenenler").period!!.range(now()))
        assertEquals(TimeRange(at(2026, 12, 7), at(2026, 12, 14)), query("geçen hafta").period!!.range(now()))
        assertEquals(TimeRange(at(2026, 12, 1), null), query("bu ay yüklenen PDF'ler").period!!.range(now()))
        assertEquals(TimeRange(at(2026, 11, 1), at(2026, 12, 1)), query("geçen ay yüklenenler").period!!.range(now()))
        assertEquals(TimeRange(at(2026, 1, 1), null), query("bu yıl").period!!.range(now()))
        assertEquals(TimeRange(at(2025, 1, 1), at(2026, 1, 1)), query("geçen sene yüklediklerim").period!!.range(now()))
        assertEquals(TimeRange(at(2026, 12, 12, 15, 30), null), query("son 7 günde yüklenenler").period!!.range(now()))
        assertEquals(Period.Recent(1, PeriodUnit.Week), query("son bir haftada yüklenen resimler").period)
        assertEquals(Period.Recent(3, PeriodUnit.Month), query("last 3 months").period)
        assertEquals(Period.ThisWeek, query("Uploaded this week").period)
        assertEquals(Period.LastMonth, query("files from last month").period)
        query("geçen gün yüklediğim dosyalar").let {
            assertNull(it.period)
            assertNull(it.text)
            assertEquals(AssistantSort.Newest, it.sort)
        }
        assertNull(query("son zamanlarda yüklediğim resimler").text)
    }

    @Test
    fun `ay ve yil`() {
        assertEquals(Period.Month(2026, 3), query("Mart'ta yüklenenler").period)
        assertEquals(TimeRange(at(2026, 3, 1), at(2026, 4, 1)), Period.Month(2026, 3).range(now()))
        // Henüz gelmemiş ay geçen yılındır.
        val now = now().apply { set(Calendar.MONTH, Calendar.FEBRUARY) }
        assertEquals(Period.Month(2025, 11), (AssistantParser.parse("kasım ayında yüklenenler", now) as AssistantIntent.Files).query.period)
        assertEquals(Period.Month(2025, 8), query("2025 ağustos PDF'leri").period)
        assertEquals(Period.Year(2025), query("2025'te yüklenen resimler").period)
        assertEquals(Period.Year(2024), query("2024 yılında yüklediğim belgeler").period)
        assertEquals(Period.Month(2026, 3), query("uploaded in March").period)
    }

    @Test
    fun `yil gibi yazilan sayi dosya adindaki kelime olabilir`() {
        query("2026 bütçe").let {
            assertNull(it.period)
            assertEquals("2026 butc", it.text)
            assertEquals("2026 bütçe", it.textLabel)
            assertFalse(it.textGuessed)
        }
    }

    @Test
    fun `siralama ve sayi`() {
        query("en büyük 3 dosya").let {
            assertEquals(AssistantSort.Largest, it.sort)
            assertEquals(3, it.limit)
            assertTrue(it.limitAsked)
        }
        query("en çok yer kaplayan dosyalar").let {
            assertEquals(AssistantSort.Largest, it.sort)
            assertEquals(AssistantAsk.List, it.ask)
        }
        assertEquals(AssistantSort.Smallest, query("en küçük resimler").sort)
        assertEquals(AssistantSort.Oldest, query("ilk yüklediğim dosyalar").sort)
        assertEquals(AssistantSort.Name, query("belgeleri ada göre sırala").sort)
        assertEquals(AssistantSort.Name, query("PDF'ler alfabetik").sort)
        assertEquals(5, query("son beş dosya").limit)
        assertEquals(15, query("son on beş fotoğraf").limit)
        assertEquals(5, query("My last 5 uploads").limit)
        assertEquals(AssistantSort.Largest, query("5 largest files").sort)
    }

    @Test
    fun `tekil sorulursa tek dosya`() {
        assertEquals(1, query("en büyük dosyam").limit)
        assertEquals(1, query("son yüklediğim PDF").limit)
        assertEquals(1, query("en eski fotoğraf").limit)
        assertEquals(1, query("oldest photo").limit)
        assertEquals(FileQuery.DEFAULT_LIMIT, query("en büyük dosyalar").limit)
        assertEquals(FileQuery.DEFAULT_LIMIT, query("PDF'leri göster").limit)
        assertEquals(FileQuery.MAX_LIMIT, query("bütün PDF'leri göster").limit)
    }

    @Test
    fun `kac tane ve ne kadar yer`() {
        query("Kaç PDF'im var?").let {
            assertEquals(AssistantAsk.Count, it.ask)
            assertEquals(setOf(AssistantKind.Pdf), it.kinds)
            assertEquals(FileQuery.COUNT_LIMIT, it.limit)
        }
        assertEquals(AssistantAsk.Count, query("kaç tane resmim var").ask)
        assertEquals(AssistantAsk.Count, query("How many PDFs do I have?").ask)
        query("Resimler ne kadar yer kaplıyor?").let {
            assertEquals(AssistantAsk.Size, it.ask)
            assertEquals(setOf(AssistantKind.Image), it.kinds)
            assertNull(it.text)
        }
        assertEquals(AssistantAsk.Size, query("videolarım kaç GB").ask)
        query("How much space do images take?").let {
            assertEquals(AssistantAsk.Size, it.ask)
            assertNull(it.text)
        }
        assertEquals(AssistantAsk.Count, query("toplam kaç dosyam var").ask)
    }

    @Test
    fun `favoriler`() {
        assertEquals(true, query("favorilerim").favorite)
        assertEquals(true, query("yıldızlı dosyalar").favorite)
        assertEquals(true, query("My favorite files").favorite)
    }

    @Test
    fun `icinde gecen kelime`() {
        query("içinde “bütçe” geçen belgeler").let {
            assertEquals("bütçe", it.text)
            assertEquals("bütçe", it.textLabel)
            assertFalse(it.textGuessed)
            assertTrue(it.textOnly)
            assertEquals(setOf(AssistantKind.Document), it.kinds)
        }
        query("adında rapor geçen PDF'ler").let {
            assertEquals("rapor", it.text)
            assertFalse(it.textGuessed)
            assertTrue(it.textOnly)
            assertEquals(setOf(AssistantKind.Pdf), it.kinds)
        }
        query("bütçeyle ilgili belgeler").let {
            assertEquals("butce", it.text)
            assertEquals("bütçeyle", it.textLabel)
            assertFalse(it.textGuessed)
            assertFalse(it.textOnly)
        }
        query("Documents mentioning \"budget\"").let {
            assertEquals("budget", it.text)
            assertEquals(setOf(AssistantKind.Document), it.kinds)
        }
        // "geçen" zaman sözcüğünden önce gelirse zamandır.
        query("geçen hafta yüklenen raporlar").let {
            assertEquals(Period.LastWeek, it.period)
            assertEquals("rapor", it.text)
            assertTrue(it.textGuessed)
        }
    }

    @Test
    fun `gorselde aranacak sorular`() {
        query("köpek olan fotoğraflar").let {
            assertEquals("köpek", it.textLabel)
            assertEquals(setOf(AssistantKind.Image), it.kinds)
            assertTrue(it.textGuessed)
            assertFalse(it.textOnly)
        }
        query("içinde kedi olan belgeler").let {
            assertEquals("kedi", it.textLabel)
            assertFalse(it.textOnly)
        }
        query("plaj").let {
            assertEquals("plaj", it.textLabel)
            assertFalse(it.textOnly)
        }
        assertTrue(query("içinde fatura yazan resimler").textOnly)
        assertTrue(query("\"köpek\"").textOnly)
        assertTrue(query("files named report").textOnly)
        assertFalse(query("photos of dogs").textOnly)
    }

    @Test
    fun `yalnizca kelime yazilirsa adinda ve icinde aranir`() {
        query("fatura").let {
            assertEquals("fatur", it.text)
            assertEquals("fatura", it.textLabel)
            assertFalse(it.textGuessed)
            assertTrue(it.kinds.isEmpty())
        }
    }

    @Test
    fun `belirtilmeden yazilan kelime tahmindir`() {
        query("fatura PDF'leri").let {
            assertEquals("fatur", it.text)
            assertTrue(it.textGuessed)
        }
        query("PDF'leri göstersene lütfen").let {
            assertNull(it.text)
            assertFalse(it.textGuessed)
        }
    }

    @Test
    fun `selam yardim tesekkur`() {
        assertEquals(AssistantIntent.Greeting, AssistantParser.parse("Merhaba", now()))
        assertEquals(AssistantIntent.Greeting, AssistantParser.parse("selam!", now()))
        assertEquals(AssistantIntent.Thanks, AssistantParser.parse("teşekkürler", now()))
        assertEquals(AssistantIntent.Thanks, AssistantParser.parse("sağol", now()))
        assertEquals(AssistantIntent.Help, AssistantParser.parse("ne yapabilirsin?", now()))
        assertEquals(AssistantIntent.Help, AssistantParser.parse("yardım", now()))
        assertEquals(AssistantIntent.Help, AssistantParser.parse("", now()))
        assertEquals(AssistantIntent.Help, AssistantParser.parse("   ?! ", now()))
        assertEquals(AssistantIntent.Help, AssistantParser.parse("what can you do", now()))
        assertEquals(AssistantIntent.Files(FileQuery()), AssistantParser.parse("dosyalarım", now()))
        assertEquals(AssistantIntent.Files(FileQuery()), AssistantParser.parse("Dosyaları göster", now()))
    }

    @Test
    fun `onerilerin hepsi dosya sorusu`() {
        val tr = com.eayd.arkive.i18n.TrStrings.assistant.suggestions
        val en = com.eayd.arkive.i18n.EnStrings.assistant.suggestions
        for (s in tr + en) {
            val q = query(s)
            // Konu içeren öneri ("Köpek olan fotoğraflar") görsellerde aranır; diğerlerinde kelime yok.
            assertTrue("$s -> ${q.text}", q.text == null || (!q.textOnly && q.kinds == setOf(AssistantKind.Image)))
        }
        assertEquals(1, tr.count { query(it).text != null })
        assertEquals(1, en.count { query(it).text != null })
        assertEquals(tr.size, en.size)
        en.forEach { assertFalse(it, Regex("[çğıöşüÇĞİÖŞÜ]").containsMatchIn(it)) }
    }

    @Test
    fun `yardim metnindeki ornekler anlasiliyor`() {
        val examples = listOf(
            "Son yüklediğim 5 dosya", "PDF'leri, resimleri ya da videoları göster", "Özeti olmayan PDF'ler",
            "Mart'ta yüklenenler", "En büyük 3 dosya", "en eski fotoğraf", "Kaç PDF'im var?",
            "Resimler ne kadar yer kaplıyor?", "İçinde “bütçe” geçen belgeler", "Köpek olan fotoğraflar",
            "plaj resimleri",
        )
        for (e in examples) {
            val q = query(e)
            assertTrue(e, q.text == null || q.text in setOf("bütçe", "kopek", "plaj"))
        }
        assertEquals(
            setOf(AssistantKind.Pdf, AssistantKind.Image, AssistantKind.Video),
            query("PDF'leri, resimleri ya da videoları göster").kinds,
        )
    }

    @Test
    fun `kok bulma`() {
        assertEquals("rapor", AssistantParser.stem("raporlari"))
        assertEquals("butce", AssistantParser.stem("butceyle"))
        assertEquals("kedi", AssistantParser.stem("kedi"))
        assertEquals("fatur", AssistantParser.stem("fatura"))
        assertEquals("report", AssistantParser.stem("reports"))
        assertEquals("2026", AssistantParser.stem("2026"))
        assertEquals("ss", AssistantParser.stem("ss"))
    }
}
