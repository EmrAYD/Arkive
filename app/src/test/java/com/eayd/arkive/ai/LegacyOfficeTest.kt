package com.eayd.arkive.ai

import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Eski Excel (.xls) ve PowerPoint (.ppt) okuma. Örnek dosyalar LibreOffice ile üretildi (backend'deki make_legacy_office.py). */
class LegacyOfficeTest {

    private fun resource(name: String): ByteArray {
        val stream = requireNotNull(javaClass.getResourceAsStream("/office/$name")) { "$name yok" }
        val bytes = stream.use { it.readBytes() }
        return if (name.endsWith(".gz")) GZIPInputStream(bytes.inputStream()).use { it.readBytes() } else bytes
    }

    @Test
    fun legacyExcelIsReadLikeXlsx() {
        assertEquals(
            "# Satışlar\nÜrün | Adet | Tarih\nKırmızı kalem | 3 | 2026-11-28\nDefter | 0.1 | 0.3\n# Notlar\nKasım sonu sayımı",
            LegacyXls.text(resource("tablo.xls")),
        )
    }

    @Test
    fun passwordProtectedLegacyExcelIsReportedAsEncrypted() {
        try {
            LegacyXls.text(resource("parolali.xls"))
            fail("parolalı dosya okunmamalıydı")
        } catch (e: OfficeTextException) {
            assertTrue(e.encrypted)
        }
    }

    @Test
    fun legacyPowerPointReadsSlidesInOrderWithNotes() {
        assertEquals(
            listOf(
                "# Slayt 1",
                "Veri Yapıları",
                "Dördüncü hafta",
                "Konuşmacı notu: Giriş slaytı",
                "# Slayt 2",
                "Yığınlar",
                "LIFO düzeni\npush ve pop işlemleri",
                "Konuşmacı notu: Örnek kodu tahtada göster",
            ).joinToString("\n"),
            LegacyPpt.text(resource("sunu.ppt.gz"), english = false),
        )
    }

    @Test
    fun excelFileIsNotMistakenForAPresentation() {
        try {
            LegacyPpt.text(resource("tablo.xls"), english = false)
            fail("Excel dosyası sunu gibi okunmamalıydı")
        } catch (e: OfficeTextException) {
            assertTrue(!e.encrypted)
        }
    }

    @Test
    fun htmlSavedAsXlsIsReadAsATable() {
        val page = "<html><head><style>td{color:red}</style></head><body><table>" +
            "<tr><th>Tarih</th><th>Açıklama</th><th>Tutar</th></tr>" +
            "<tr><td>28.11.2026</td><td>Market &amp; fırın</td><td>-125,50</td></tr>" +
            "</table></body></html>"
        assertEquals(
            "Tarih | Açıklama | Tutar\n28.11.2026 | Market & fırın | -125,50",
            OfficeText.markupTable(page.toByteArray()),
        )
        assertEquals(null, OfficeText.markupTable("PK\u0003\u0004".toByteArray()))
    }

    @Test
    fun legacyFormatsAndCsvAreRecognized() {
        for (name in listOf("eski.xls", "SABLON.XLT")) assertEquals(name, SummarizableKind.Xlsx, AiPolicy.kindOf(null, name))
        for (name in listOf("eski.ppt", "gosteri.pps", "sablon.pot")) assertEquals(name, SummarizableKind.Pptx, AiPolicy.kindOf(null, name))
        assertEquals(SummarizableKind.Xlsx, AiPolicy.kindOf("application/vnd.ms-excel", "indirilen"))
        assertEquals(SummarizableKind.Pptx, AiPolicy.kindOf("application/vnd.ms-powerpoint", "indirilen"))
        assertEquals(SummarizableKind.Text, AiPolicy.kindOf("application/vnd.ms-excel", "liste.csv"))
    }
}
