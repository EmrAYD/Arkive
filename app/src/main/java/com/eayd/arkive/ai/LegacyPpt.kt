package com.eayd.arkive.ai

import com.eayd.arkive.doc.ole.OleFile
import com.eayd.arkive.doc.ppt.PRecord
import com.eayd.arkive.doc.ppt.PptFile
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt

/**
 * Eski PowerPoint (.ppt, PowerPoint 97-2003; parolalı dahil) sunusundan metin; biçim [OfficeText.powerPoint] ile
 * aynıdır. Sunucudaki legacy_ppt.py ile aynı yolu izler: slayt listesi, yer tutucu yazıları, metin kutuları ve notlar.
 * Kayıtları ön izlemenin okuyucusu ([PptFile]) çözer. Android'e bağlı değil, testlerle denenir.
 */
internal object LegacyPpt {

    private const val SLIDES = 0
    private const val MASTERS = 1
    private const val NOTES_LIST = 2
    private const val NOTES_TEXT = 2
    private const val MAX_DEPTH = 32
    private const val CLIENT_TEXTBOX = 0xF00D

    private val CONTROL = Regex("[\\x00-\\x08\\x0c\\x0e-\\x1f]")

    private class Slide(val texts: MutableList<String> = ArrayList(), val notes: MutableList<String> = ArrayList())

    private class ListEntry(val persistRef: Int, val slideId: Int, val outline: MutableList<String> = ArrayList())

    /** Sunu: slayt sırasıyla "# Slayt N" başlığı, yazılar ve konuşmacı notları. */
    fun text(bytes: ByteArray, english: Boolean, password: String? = null): String = text(OleFile(bytes), english, password)

    fun text(ole: OleFile, english: Boolean, password: String?): String {
        if (!PptFile.isPpt(ole)) throw OfficeTextException()
        val file = try {
            PptFile.open(ole, password)
        } catch (e: DocFormatException) {
            if (e.message != Txt.docs.powerPointUnreadable) throw OfficeTextException(message = e.message, cause = e)
            null
        }
        val slides = file?.let { f -> runCatching { slides(f) }.getOrNull() }.orEmpty()
        val stream = file?.doc ?: ole.stream("PowerPoint Document") ?: throw OfficeTextException()
        val readable = if (slides.any { it.texts.isNotEmpty() || it.notes.isNotEmpty() }) slides else scan(stream)
        if (file == null && readable.isEmpty()) throw OfficeTextException(message = Txt.docs.powerPointUnreadable)
        val slideWord = if (english) "Slide" else "Slayt"
        val notesWord = if (english) "Speaker notes" else "Konuşmacı notu"
        val lines = ArrayList<String>()
        readable.forEachIndexed { index, slide ->
            lines += "# $slideWord ${index + 1}"
            lines += slide.texts
            if (slide.notes.isNotEmpty()) lines += "$notesWord: " + slide.notes.joinToString("\n")
        }
        return lines.joinToString("\n")
    }

    private fun slides(file: PptFile): List<Slide> {
        val document = file.document ?: return emptyList()
        val notesById = slideList(document, NOTES_LIST).associate { it.slideId to it.persistRef }
        val out = ArrayList<Slide>()
        for (entry in slideList(document, SLIDES)) {
            val slide = Slide()
            val used = HashSet<Int>()
            var notesRef: Int? = null
            file.persisted(entry.persistRef)?.takeIf { it.type == PptFile.SLIDE }?.let { container ->
                for (child in container.children) {
                    when {
                        child.type == PptFile.SLIDE_ATOM && child.length >= 20 -> notesRef = notesById[child.i32(16)]
                        child.type == PptFile.DRAWING -> drawingTexts(child, entry.outline, used, 0)
                            .forEach { (_, text) -> if (useful(text)) slide.texts += text }
                    }
                }
            }
            entry.outline.forEachIndexed { i, text -> if (i !in used && useful(text)) slide.texts += text }
            notesRef?.let { file.persisted(it) }?.takeIf { it.type == PptFile.NOTES }?.let { notes ->
                for (child in notes.children) {
                    if (child.type != PptFile.DRAWING) continue
                    drawingTexts(child, emptyList(), HashSet(), 0)
                        .forEach { (kind, text) -> if (kind == NOTES_TEXT && useful(text)) slide.notes += text }
                }
            }
            out += slide
        }
        return out
    }

    /** Yapı okunamazsa yedek yol: akıştaki bütün yazılar sırayla, ana slayt (şablon) yazıları hariç. */
    private fun scan(doc: ByteArray): List<Slide> {
        val texts = ArrayList<String>()
        fun walk(records: List<PRecord>, depth: Int) {
            for (rec in records) {
                if (rec.type == PptFile.TEXT_CHARS || rec.type == PptFile.TEXT_BYTES) {
                    val text = text(rec)
                    if (useful(text)) texts += text
                } else if (rec.isContainer && rec.type != PptFile.MAIN_MASTER && depth < MAX_DEPTH &&
                    !(rec.type == PptFile.SLIDE_LIST_WITH_TEXT && rec.inst == MASTERS)
                ) {
                    walk(rec.children, depth + 1)
                }
            }
        }
        walk(PptFile.records(doc, 0, doc.size), 0)
        return if (texts.isEmpty()) emptyList() else listOf(Slide(texts))
    }

    /** Slayt listesi: kalıcı nesne kimliği, slayt kimliği ve yer tutucu yazıları; sunudaki sırayla. */
    private fun slideList(document: PRecord, instance: Int): List<ListEntry> {
        val out = ArrayList<ListEntry>()
        for (rec in document.children) {
            if (rec.type != PptFile.SLIDE_LIST_WITH_TEXT || rec.inst != instance) continue
            for (child in rec.children) {
                when {
                    child.type == PptFile.SLIDE_PERSIST_ATOM && child.length >= 16 -> out += ListEntry(child.i32(0), child.i32(12))
                    (child.type == PptFile.TEXT_CHARS || child.type == PptFile.TEXT_BYTES) && out.isNotEmpty() ->
                        out.last().outline += text(child)
                }
            }
        }
        return out
    }

    /** Çizimdeki metin kutularının yazıları (yazı türüyle); yer tutucuların yazısı slayt listesinden gelir. */
    private fun drawingTexts(rec: PRecord, outline: List<String>, used: MutableSet<Int>, depth: Int): List<Pair<Int, String>> {
        val out = ArrayList<Pair<Int, String>>()
        if (depth > MAX_DEPTH) return out
        for (child in rec.children) {
            if (child.type == CLIENT_TEXTBOX) {
                var kind = -1
                for (part in child.children) {
                    when {
                        part.type == PptFile.TEXT_HEADER && part.length >= 4 -> kind = part.i32(0)
                        part.type == PptFile.TEXT_CHARS || part.type == PptFile.TEXT_BYTES -> out += kind to text(part)
                        part.type == PptFile.OUTLINE_TEXT_REF && part.length >= 4 -> {
                            val index = part.i32(0)
                            if (index in outline.indices) {
                                used += index
                                out += kind to outline[index]
                            }
                        }
                    }
                }
            } else if (child.isContainer) {
                out += drawingTexts(child, outline, used, depth + 1)
            }
        }
        return out
    }

    private fun text(rec: PRecord): String {
        val raw = if (rec.type == PptFile.TEXT_CHARS) rec.utf16() else rec.latin1()
        return CONTROL.replace(raw.replace('\r', '\n').replace('\u000b', '\n'), "").trim()
    }

    /** Boş ve yalnızca alan işaretinden ("*": slayt numarası, tarih) oluşan yazılar atlanır. */
    private fun useful(text: String): Boolean = text.isNotEmpty() && text != "*"
}
