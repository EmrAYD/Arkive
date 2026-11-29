package com.eayd.arkive.ai

import com.eayd.arkive.word.OleFile

/**
 * Eski PowerPoint (.ppt, PowerPoint 97-2003) sunusundan metin; biçim [OfficeText.powerPoint] ile aynıdır. Sunucudaki
 * legacy_ppt.py ile aynı yolu izler. Android'e bağlı değil, testlerle denenir.
 *
 * Parolalı sunular okunmaz; bunlar sunucuda özetlenir.
 */
internal object LegacyPpt {

    private const val DOCUMENT = 0x03E8
    private const val SLIDE = 0x03EE
    private const val SLIDE_ATOM = 0x03EF
    private const val NOTES = 0x03F0
    private const val SLIDE_PERSIST = 0x03F3
    private const val MAIN_MASTER = 0x03F8
    private const val DRAWING = 0x040C
    private const val OUTLINE_TEXT_REF = 0x0F9E
    private const val TEXT_HEADER = 0x0F9F
    private const val TEXT_CHARS = 0x0FA0
    private const val TEXT_BYTES = 0x0FA8
    private const val SLIDE_LIST = 0x0FF0
    private const val USER_EDIT = 0x0FF5
    private const val CURRENT_USER = 0x0FF6
    private const val PERSIST_DIRECTORY = 0x1772
    private const val CLIENT_TEXTBOX = 0xF00D

    private const val SLIDES = 0
    private const val MASTERS = 1
    private const val NOTES_LIST = 2
    private const val NOTES_TEXT = 2
    private const val MAX_DEPTH = 32

    private val CONTROL = Regex("[\\x00-\\x08\\x0c\\x0e-\\x1f]")

    private class Record(val version: Int, val instance: Int, val type: Int, val body: Int, val end: Int)

    private class Slide(val texts: MutableList<String> = ArrayList(), val notes: MutableList<String> = ArrayList())

    private class ListEntry(val persistRef: Int, val slideId: Int, val outline: MutableList<String> = ArrayList())

    private class BrokenPpt : Exception()

    /** Sunu: slayt sırasıyla "# Slayt N" başlığı, yazılar ve konuşmacı notları. */
    fun text(bytes: ByteArray, english: Boolean): String {
        val ole = OleFile(bytes)
        val doc = ole.stream("PowerPoint Document") ?: throw OfficeTextException()
        val currentUser = ole.stream("Current User")
        val slides = try {
            Reader(doc).slides(currentUser)
        } catch (e: OfficeTextException) {
            throw e
        } catch (e: BrokenPpt) {
            emptyList()
        } catch (e: IndexOutOfBoundsException) {
            emptyList()
        }
        val readable = if (slides.any { it.texts.isNotEmpty() || it.notes.isNotEmpty() }) slides else Reader(doc).scan()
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

    private class Reader(private val doc: ByteArray) {

        fun slides(currentUser: ByteArray?): List<Slide> {
            val (persist, docRef) = persistDirectory(currentUser)
            val document = container(persist, docRef, DOCUMENT) ?: throw BrokenPpt()
            val notesById = slideList(document, NOTES_LIST).associate { it.slideId to it.persistRef }
            val out = ArrayList<Slide>()
            for (entry in slideList(document, SLIDES)) {
                val slide = Slide()
                val used = HashSet<Int>()
                var notesRef: Int? = null
                container(persist, entry.persistRef, SLIDE)?.let { container ->
                    for (child in children(container)) {
                        when {
                            child.type == SLIDE_ATOM && child.end - child.body >= 20 -> notesRef = notesById[u32(child.body + 16)]
                            child.type == DRAWING -> drawingTexts(child, entry.outline, used, 0)
                                .forEach { (_, text) -> if (useful(text)) slide.texts += text }
                        }
                    }
                }
                entry.outline.forEachIndexed { i, text -> if (i !in used && useful(text)) slide.texts += text }
                notesRef?.let { container(persist, it, NOTES) }?.let { notes ->
                    for (child in children(notes)) {
                        if (child.type != DRAWING) continue
                        drawingTexts(child, emptyList(), HashSet(), 0)
                            .forEach { (kind, text) -> if (kind == NOTES_TEXT && useful(text)) slide.notes += text }
                    }
                }
                out += slide
            }
            return out
        }

        /** Yapı okunamazsa yedek yol: akıştaki bütün yazılar sırayla, ana slayt (şablon) yazıları hariç. */
        fun scan(): List<Slide> {
            val texts = ArrayList<String>()
            fun walk(start: Int, end: Int, depth: Int) {
                var pos = start
                while (pos + 8 <= end) {
                    val rec = recordAtOrNull(pos, end) ?: return
                    if (rec.type == TEXT_CHARS || rec.type == TEXT_BYTES) {
                        val text = text(rec)
                        if (useful(text)) texts += text
                    } else if (rec.version == 0x0F && rec.type != MAIN_MASTER && depth < MAX_DEPTH &&
                        !(rec.type == SLIDE_LIST && rec.instance == MASTERS)
                    ) {
                        walk(rec.body, rec.end, depth + 1)
                    }
                    pos = rec.end
                }
            }
            walk(0, doc.size, 0)
            return if (texts.isEmpty()) emptyList() else listOf(Slide(texts))
        }

        /** Kalıcı nesnelerin akıştaki yerleri ve belge kapsayıcısının kimliği; son kaydedişteki hali. */
        private fun persistDirectory(currentUser: ByteArray?): Pair<Map<Int, Int>, Int> {
            if (currentUser == null || currentUser.size < 20) throw BrokenPpt()
            if (u16(currentUser, 2) != CURRENT_USER) throw BrokenPpt()
            var offset = u32(currentUser, 8 + 8)
            val edits = ArrayList<Int>()
            val seen = HashSet<Int>()
            var docRef: Int? = null
            while (offset != 0 && seen.add(offset) && seen.size < 10_000) {
                val rec = recordAt(offset, doc.size)
                if (rec.type != USER_EDIT || rec.end - rec.body < 28) throw BrokenPpt()
                if (docRef == null) {
                    docRef = u32(rec.body + 16)
                    if (rec.end - rec.body >= 32 && u32(rec.body + 28) != 0) throw OfficeTextException(encrypted = true)
                }
                edits += u32(rec.body + 12)
                offset = u32(rec.body + 8)
            }
            val ref = docRef ?: throw BrokenPpt()
            val persist = HashMap<Int, Int>()
            for (directoryOffset in edits.asReversed()) {
                val rec = recordAt(directoryOffset, doc.size)
                if (rec.type != PERSIST_DIRECTORY) throw BrokenPpt()
                var pos = rec.body
                while (pos + 4 <= rec.end) {
                    val entry = u32(pos)
                    val first = entry and 0xFFFFF
                    val count = entry ushr 20
                    if (pos + 4 + 4 * count > rec.end) throw BrokenPpt()
                    for (k in 0 until count) persist[first + k] = u32(pos + 4 + 4 * k)
                    pos += 4 + 4 * count
                }
            }
            return persist to ref
        }

        private fun container(persist: Map<Int, Int>, ref: Int, type: Int): Record? {
            val offset = persist[ref] ?: return null
            return recordAt(offset, doc.size).takeIf { it.type == type }
        }

        /** Slayt listesi: kalıcı nesne kimliği, slayt kimliği ve yer tutucu yazıları; sunudaki sırayla. */
        private fun slideList(document: Record, instance: Int): List<ListEntry> {
            val out = ArrayList<ListEntry>()
            for (rec in children(document)) {
                if (rec.type != SLIDE_LIST || rec.instance != instance) continue
                for (child in children(rec)) {
                    when {
                        child.type == SLIDE_PERSIST && child.end - child.body >= 16 ->
                            out += ListEntry(u32(child.body), u32(child.body + 12))
                        (child.type == TEXT_CHARS || child.type == TEXT_BYTES) && out.isNotEmpty() ->
                            out.last().outline += text(child)
                    }
                }
            }
            return out
        }

        /** Çizimdeki metin kutularının yazıları (yazı türüyle); yer tutucuların yazısı slayt listesinden gelir. */
        private fun drawingTexts(rec: Record, outline: List<String>, used: MutableSet<Int>, depth: Int): List<Pair<Int, String>> {
            val out = ArrayList<Pair<Int, String>>()
            if (depth > MAX_DEPTH) return out
            for (child in children(rec)) {
                if (child.type == CLIENT_TEXTBOX) {
                    var kind = -1
                    for (part in children(child)) {
                        when {
                            part.type == TEXT_HEADER && part.end - part.body >= 4 -> kind = u32(part.body)
                            part.type == TEXT_CHARS || part.type == TEXT_BYTES -> out += kind to text(part)
                            part.type == OUTLINE_TEXT_REF && part.end - part.body >= 4 -> {
                                val index = u32(part.body)
                                if (index in outline.indices) {
                                    used += index
                                    out += kind to outline[index]
                                }
                            }
                        }
                    }
                } else if (child.version == 0x0F) {
                    out += drawingTexts(child, outline, used, depth + 1)
                }
            }
            return out
        }

        private fun children(parent: Record): List<Record> {
            val out = ArrayList<Record>()
            var pos = parent.body
            while (pos + 8 <= parent.end) {
                val rec = recordAt(pos, parent.end)
                out += rec
                pos = rec.end
            }
            return out
        }

        private fun recordAt(offset: Int, end: Int): Record = recordAtOrNull(offset, end) ?: throw BrokenPpt()

        private fun recordAtOrNull(offset: Int, end: Int): Record? {
            if (offset < 0 || offset + 8 > end) return null
            val head = u16(offset)
            val length = u32(offset + 4).toLong() and 0xFFFFFFFFL
            val body = offset + 8
            if (body + length > end) return null
            return Record(head and 0x0F, head ushr 4, u16(offset + 2), body, (body + length).toInt())
        }

        private fun text(rec: Record): String {
            val length = rec.end - rec.body
            val raw = if (rec.type == TEXT_CHARS) {
                String(doc, rec.body, length - length % 2, Charsets.UTF_16LE)
            } else {
                String(doc, rec.body, length, Charsets.ISO_8859_1)
            }
            return CONTROL.replace(raw.replace('\r', '\n').replace('\u000b', '\n'), "").trim()
        }

        private fun u16(o: Int): Int = u16(doc, o)

        private fun u32(o: Int): Int = u32(doc, o)

        private fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

        private fun u32(b: ByteArray, o: Int): Int = u16(b, o) or (u16(b, o + 2) shl 16)
    }

    /** Boş ve yalnızca alan işaretinden ("*": slayt numarası, tarih) oluşan yazılar atlanır. */
    private fun useful(text: String): Boolean = text.isNotEmpty() && text != "*"
}
