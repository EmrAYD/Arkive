package com.eayd.arkive.ai

import android.content.Context
import com.eayd.arkive.data.AppSettings
import com.eayd.arkive.doc.android.AndroidFonts
import com.eayd.arkive.i18n.AppLanguage
import com.eayd.arkive.i18n.Txt
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Küçük dosyalardan metni ve kelime, sayfa, görsel sayısını çıkarır. */
object DocumentReader {

    /** Dosyayı okur. Parola gerekiyorsa ya da yanlışsa [PasswordException] atar. */
    suspend fun read(context: Context, file: File, kind: SummarizableKind, password: String? = null): ReadDocument =
        withContext(Dispatchers.IO) {
            try {
                when (kind) {
                    SummarizableKind.Text -> readText(file)
                    SummarizableKind.Pdf -> readPdf(context, file, password)
                    SummarizableKind.Docx -> {
                        AndroidFonts.ensure(context)
                        readWord(file.readBytes(), password)
                    }
                    SummarizableKind.Xlsx, SummarizableKind.Pptx -> {
                        AndroidFonts.ensure(context)
                        readOffice(file.readBytes(), kind, password)
                    }
                    // Ses telefonda okunmaz; AiPolicy.localPrecheck buraya gelmeden sunucuya yönlendirir.
                    SummarizableKind.Audio -> throw UnreadableDocumentException(Txt.ai.rejectAudio)
                }
            } catch (e: IOException) {
                throw UnreadableDocumentException(Txt.docs.unreadableMaybeCorrupt, e)
            } catch (e: OutOfMemoryError) {
                throw UnreadableDocumentException(Txt.docs.officeTooBig)
            }
        }

    /** Parolalı PDF'in parolasız kopyasını [out]'a yazar; kopyayı silmek çağıranın işidir. */
    suspend fun unlockPdf(context: Context, source: File, password: String, out: File) = withContext(Dispatchers.IO) {
        PDFBoxResourceLoader.init(context.applicationContext)
        try {
            loadPdf(source, password).use { doc ->
                doc.setAllSecurityToBeRemoved(true)
                doc.save(out)
            }
        } catch (e: IOException) {
            out.delete()
            throw UnreadableDocumentException(Txt.docs.pdfOpenFailed, e)
        } catch (e: OutOfMemoryError) {
            out.delete()
            throw UnreadableDocumentException(Txt.docs.pdfTooBigForPassword, e)
        }
    }

    private fun loadPdf(file: File, password: String?): PDDocument = try {
        PDDocument.load(file, password.orEmpty())
    } catch (e: InvalidPasswordException) {
        throw PasswordException(wrong = !password.isNullOrEmpty())
    }

    fun countWords(text: String): Int = text.split(Regex("\\s+")).count { it.isNotEmpty() }

    private fun readText(file: File): ReadDocument {
        val bytes = file.readBytes()
        val text = decode(bytes).trim()
        return ReadDocument(text, DocumentStats(words = countWords(text), pages = null, images = 0))
    }

    /** UTF-8 değilse windows-1254 olarak okur. */
    private fun decode(bytes: ByteArray): String {
        val strictUtf8 = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            strictUtf8.decode(ByteBuffer.wrap(bytes)).toString().removePrefix("﻿")
        } catch (e: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1254"))
        }
    }

    private fun readPdf(context: Context, file: File, password: String?): ReadDocument {
        PDFBoxResourceLoader.init(context.applicationContext)
        val document = try {
            loadPdf(file, password)
        } catch (e: IOException) {
            throw UnreadableDocumentException(Txt.docs.pdfOpenFailed, e)
        }
        document.use { doc ->
            val pages = doc.numberOfPages
            if (pages > AiPolicy.LOCAL_MAX_PDF_PAGES) return ReadDocument("", DocumentStats(words = 0, pages = pages, images = 0))
            val text = PDFTextStripper().getText(doc).trim()
            var images = 0
            for (page in doc.pages) {
                val resources = page.resources ?: continue
                for (name in resources.xObjectNames) {
                    if (runCatching { resources.getXObject(name) }.getOrNull() is PDImageXObject) images++
                }
            }
            return ReadDocument(text, DocumentStats(words = countWords(text), pages = pages, images = images))
        }
    }

    /** Word belgesini okur (.docx, .doc, parolalıları; uzantısı yanlış RTF ve web sayfaları da); türü içerikten anlar. */
    private fun readWord(bytes: ByteArray, password: String?): ReadDocument {
        val doc = try {
            OfficeText.word(bytes, password)
        } catch (e: OfficeTextException) {
            throw unreadable(e, Txt.docs.wordUnreadableMaybeCorrupt)
        }
        val text = OfficeText.wordText(doc)
        return ReadDocument(text, DocumentStats(words = countWords(text), pages = null, images = doc.imageCount))
    }

    /**
     * Excel ya da PowerPoint dosyasını okur; türü içerikten anlar (.xlsx/.pptx, eski .xls/.ppt, parolalıları ya da .xls
     * adlı HTML).
     */
    private fun readOffice(bytes: ByteArray, kind: SummarizableKind, password: String?): ReadDocument {
        val excel = kind == SummarizableKind.Xlsx
        val english = AppSettings.summaryLanguage.value == AppLanguage.English
        val text = try {
            when {
                !excel -> OfficeText.powerPoint(bytes, english, password)
                else -> OfficeText.markupTable(bytes) ?: OfficeText.excel(bytes, password)
            }
        } catch (e: OfficeTextException) {
            throw unreadable(e, if (excel) Txt.docs.excelUnreadable else Txt.docs.powerPointUnreadable)
        }
        val clean = text.lines().joinToString("\n") { it.trim() }.replace(Regex("\n{3,}"), "\n\n").trim()
        return ReadDocument(clean, DocumentStats(words = countWords(clean), pages = null, images = 0))
    }

    private fun unreadable(e: OfficeTextException, fallback: String): UnreadableDocumentException =
        UnreadableDocumentException(if (e.tooBig) Txt.docs.officeTooBig else e.message ?: fallback, e)
}
