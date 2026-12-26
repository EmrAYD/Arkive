package com.eayd.arkive.ai

import com.eayd.arkive.i18n.AppLanguage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SpeechReadingTest {

    private fun tr(text: String) = SpeechReading.spoken(text, AppLanguage.Turkish)

    @Test
    fun sayilarSozcukOlur() {
        assertEquals("bin iki yüz elli", SpeechReading.words(1250))
        assertEquals("iki bin yirmi yedi", SpeechReading.words(2027))
        assertEquals("yüz", SpeechReading.words(100))
        assertEquals("bir milyon beş yüz bin", SpeechReading.words(1_500_000))
        assertEquals("on dört bin iki yüz doksan beş", SpeechReading.words(14295))
    }

    @Test
    fun paraVeEkler() {
        assertEquals("Aidat bin iki yüz elli liradan bin dört yüz liraya çıkacak.", tr("Aidat 1.250 TL'den 1.400 TL'ye çıkacak."))
        assertEquals("Toplam bin iki yüz elli lira elli kuruş.", tr("Toplam 1.250,50 TL."))
        assertEquals("elli kuruş", tr("0,50 TL"))
        assertEquals("beş yüz dolardan fazla", tr("500 USD'den fazla"))
        assertEquals("on avro", tr("€10"))
        assertEquals("yirmi liralık bilet", tr("20 TL'lik bilet"))
    }

    @Test
    fun tarihVeSaat() {
        assertEquals("on dört ocak iki bin yirmi yedi saat dokuzda", tr("14.01.2027 saat 09.00'da"))
        assertEquals("dokuz ile on yedi arasında", tr("09.00 ile 17.00 arasında"))
        assertEquals("on üç otuzda başlar", tr("13.30'da başlar"))
        assertEquals("saat dokuz otuz", tr("saat 9.30"))
        assertEquals("Python üç nokta on bir", tr("Python 3.11"))
    }

    @Test
    fun yuzdeVeOndalik() {
        assertEquals("yüzde on beşlik artış", tr("%15'lik artış"))
        assertEquals("yüzde iki buçuk", tr("%2,5"))
        assertEquals("yüzde iki virgül birden", tr("%2,1'den"))
        assertEquals("üç virgül yetmiş beş", tr("3,75"))
        assertEquals("iki bin yirmi yedide", tr("2027'de"))
        assertEquals("dörde bölündü", tr("4'e bölündü"))
    }

    @Test
    fun siraSayisiAralikVeKimlik() {
        assertEquals("üçüncü kat ve on üçüncü madde", tr("3. kat ve 13. madde"))
        assertEquals("on ila on beş gün", tr("10-15 gün"))
        assertEquals("iki bin yirmi altı ila iki bin yirmi yedi dönemi", tr("2026-2027 dönemi"))
        assertEquals("iki bin yirmi altı tire sıfır sıfır kırk yedi", tr("2026-0047"))
        assertEquals("iki bin yirmi altı ila iki bin yirmi yedi güz", tr("2026-27 Güz").replace("Güz", "güz"))
        assertEquals("elli bir virgül sekiz ve kırk altı virgül yetmiş", tr("51.8 ve 46.70"))
        assertEquals("iki kırk ila iki kırk beş", tr("02:40-02:45"))
        assertEquals("AES iki yüz elli altı", tr("AES-256"))
        assertEquals("üç bölü on iki taksit", tr("3/12 taksit"))
        assertEquals("sıfır, beş yüz otuz iki, yüz yirmi üç, kırk beş, altmış yedi", tr("05321234567"))
    }

    @Test
    fun kisaltmaVeBirimler() {
        assertEquals("Profesör Doktor Ayşe Yılmaz", tr("Prof. Dr. Ayşe Yılmaz"))
        assertEquals("kitap, defter ve benzeri", tr("kitap, defter vb."))
        assertEquals("beş kilometre ve on altı gigabaytlık", tr("5 km ve 16 GB'lık"))
        assertEquals("yirmi beş derece", tr("25°C"))
        assertEquals("yüz metrekarede", tr("100 m²'de"))
        assertEquals("Gemma dört yirmi altı B", tr("Gemma 4 26B"))
        assertEquals("BİL üç yüz dört dersi", tr("BİL304 dersi"))
        assertEquals("PM iki buçuk ve PM on", tr("PM2.5 ve PM10"))
        assertEquals("kırk iki virgül altı mikrogram bölü metreküp", tr("42,6 µg/m³"))
        assertEquals("on dört bin iki yüz ton karbondioksit eşdeğeri", tr("14.200 ton CO2e"))
    }

    @Test
    fun isaretlerSadelesir() {
        assertEquals("Not, ilk taslak, hazır.", tr("**Not** (ilk taslak) hazır."))
        assertEquals("ve veya", tr("ve/veya"))
        assertEquals("Ekip, bütçe ve plan", tr("- Ekip – bütçe & plan"))
    }

    @Test
    fun ekUyumu() {
        assertEquals("dan", SpeechReading.harmonize("lira", "den"))
        assertEquals("a", SpeechReading.harmonize("dolar", "ye"))
        assertEquals("ın", SpeechReading.harmonize("dolar", "nin"))
        assertEquals("tan", SpeechReading.harmonize("kuruş", "den"))
        assertEquals("te", SpeechReading.harmonize("saat", "de"))
        assertEquals("luk", SpeechReading.harmonize("ton", "lik"))
    }

    @Test
    fun ingilizceDokunulmaz() {
        assertEquals("Revenue rose 15% to $1,250.", SpeechReading.spoken("Revenue rose 15% to $1,250.", AppLanguage.English))
    }

    @Test
    fun ozetteRakamKalmaz() {
        val ozet = "Bu belge, Ocak 2027 dönemine ait bütçe tablosudur. Ocak ayında toplam gelir 71.500 TL, gider ise " +
            "60.750 TL olmuş ve birikime 10.750 TL kalmıştır. 168.000 TL'lik hedef için aylık 14.295 TL gerekir; " +
            "oran %12,5'tir."
        val okunus = tr(ozet)
        assertFalse(okunus, okunus.any { it.isDigit() })
        assertFalse(okunus, "TL" in okunus)
    }
}
