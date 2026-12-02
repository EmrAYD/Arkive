package com.eayd.arkive.utils

import org.junit.Assert.assertEquals
import org.junit.Test

class FileOpeningTest {

    @Test
    fun officeFilesAreOpenedWithTheirRealType() {
        assertEquals(
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            mimeTypeForOpening("application/octet-stream", "Bütçe.XLSX"),
        )
        assertEquals("application/vnd.ms-powerpoint", mimeTypeForOpening(null, "eski.ppt"))
        assertEquals("application/pdf", mimeTypeForOpening("application/pdf", "rapor.pdf"))
        assertEquals("application/octet-stream", mimeTypeForOpening(null, "dosya"))
    }

    @Test
    fun openDocumentPresentationsAndDrawingsArePreviewed() {
        assertEquals(PreviewKind.PowerPoint, previewKind(null, "Sunum.ODP"))
        assertEquals(PreviewKind.PowerPoint, previewKind("application/vnd.oasis.opendocument.presentation", "sunum"))
        assertEquals(PreviewKind.Document, previewKind(null, "çizim.odg"))
        assertEquals(PreviewKind.Document, previewKind("application/vnd.oasis.opendocument.graphics", "çizim"))
        assertEquals("application/vnd.oasis.opendocument.presentation", mimeTypeForOpening(null, "sunum.odp"))
    }

    @Test
    fun openDocumentSpreadsheetsAndBinaryWorkbooksAreExcel() {
        assertEquals(PreviewKind.Excel, previewKind(null, "Tablo.ODS"))
        assertEquals(PreviewKind.Excel, previewKind("application/vnd.oasis.opendocument.spreadsheet", "tablo"))
        assertEquals(PreviewKind.Excel, previewKind(null, "kitap.xlsb"))
        assertEquals(FileKind.Excel, fileKind("application/vnd.oasis.opendocument.spreadsheet-template"))
        assertEquals("application/vnd.oasis.opendocument.spreadsheet", mimeTypeForOpening(null, "tablo.ods"))
        assertEquals(PreviewKind.Text, previewKind("application/vnd.ms-excel", "liste.csv"))
    }

    @Test
    fun sharedCopiesKeepASafeName() {
        assertEquals("Kasım raporu.xlsx", fileNameForSharing("Kasım raporu.xlsx"))
        assertEquals("a_b_c.pptx", fileNameForSharing("a/b\\c.pptx"))
        assertEquals("gizli.xls", fileNameForSharing("..gizli.xls"))
        assertEquals("dosya", fileNameForSharing("  "))
    }
}
