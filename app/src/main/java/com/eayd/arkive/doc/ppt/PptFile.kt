package com.eayd.arkive.doc.ppt

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.ole.OleFile
import com.eayd.arkive.doc.wordbin.WordCrypto
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt

/** PowerPoint ikili kaydı: [start] gövdenin başı, [length] uzunluğu; kapsayıcıların çocukları ilk istekte okunur. */
internal class PRecord(val buf: ByteArray, val ver: Int, val inst: Int, val type: Int, val start: Int, val length: Int) {
    val end: Int get() = start + length
    val isContainer: Boolean get() = ver == 0xF

    val children: List<PRecord> by lazy(LazyThreadSafetyMode.NONE) {
        if (isContainer) PptFile.records(buf, start, end) else emptyList()
    }

    fun child(type: Int): PRecord? = children.firstOrNull { it.type == type }

    fun child(type: Int, inst: Int): PRecord? = children.firstOrNull { it.type == type && it.inst == inst }

    fun childrenOf(type: Int): List<PRecord> = children.filter { it.type == type }

    /** Alt ağaçta ilk [type] kaydı. */
    fun find(type: Int, depth: Int = 0): PRecord? {
        if (depth > 16) return null
        for (c in children) {
            if (c.type == type) return c
            if (c.isContainer) c.find(type, depth + 1)?.let { return it }
        }
        return null
    }

    fun u8(o: Int): Int = if (o >= 0 && start + o < end) buf[start + o].toInt() and 0xFF else 0
    fun u16(o: Int): Int = u8(o) or (u8(o + 1) shl 8)
    fun i16(o: Int): Int = u16(o).toShort().toInt()
    fun i32(o: Int): Int = u16(o) or (u16(o + 2) shl 16)

    fun bytes(): ByteArray = buf.copyOfRange(start, end)

    /** UTF-16 metin (TextCharsAtom, CString). */
    fun utf16(): String = String(buf, start, length and 1.inv(), Charsets.UTF_16LE)

    /** Tek baytlık metin (TextBytesAtom): her bayt UTF-16'nın alt baytıdır. */
    fun latin1(): String = String(buf, start, length, Charsets.ISO_8859_1)
}

/**
 * "PowerPoint Document" akışı: kullanıcı düzenleme zinciri, kalıcı nesne dizini ve (parolalıysa) RC4 şifresi
 * çözülmüş kayıtlar. [pictures] resim akışıdır.
 */
internal class PptFile private constructor(
    val doc: ByteArray,
    val pictures: ByteArray?,
    private val persist: Map<Int, Int>,
    val documentRef: Int,
) {
    /** Kalıcı nesne [id]'nin kaydı. */
    fun persisted(id: Int): PRecord? {
        val at = persist[id] ?: return null
        return record(doc, at)
    }

    val document: PRecord? by lazy(LazyThreadSafetyMode.NONE) { persisted(documentRef)?.takeIf { it.type == DOCUMENT } }

    companion object {
        const val DOCUMENT = 0x03E8
        const val DOCUMENT_ATOM = 0x03E9
        const val SLIDE = 0x03EE
        const val SLIDE_ATOM = 0x03EF
        const val NOTES = 0x03F0
        const val ENVIRONMENT = 0x03F2
        const val SLIDE_PERSIST_ATOM = 0x03F3
        const val MAIN_MASTER = 0x03F8
        const val DRAWING_GROUP = 0x040B
        const val DRAWING = 0x040C
        const val COLOR_SCHEME = 0x07F0
        const val FONT_COLLECTION = 0x07D5
        const val CSTRING = 0x0FBA
        const val PLACEHOLDER_ATOM = 0x0BC3
        const val OUTLINE_TEXT_REF = 0x0F9E
        const val TEXT_HEADER = 0x0F9F
        const val TEXT_CHARS = 0x0FA0
        const val STYLE_TEXT_PROP = 0x0FA1
        const val TEXT_MASTER_STYLE = 0x0FA3
        const val TEXT_CF_EXCEPTION = 0x0FA4
        const val TEXT_PF_EXCEPTION = 0x0FA5
        const val TEXT_RULER = 0x0FA6
        const val TEXT_BYTES = 0x0FA8
        const val FONT_ENTITY = 0x0FB7
        const val SLIDE_NUMBER_MC = 0x0FD8
        const val HEADERS_FOOTERS = 0x0FD9
        const val HEADERS_FOOTERS_ATOM = 0x0FDA
        const val TX_INTERACTIVE_INFO = 0x0FDF
        const val SLIDE_LIST_WITH_TEXT = 0x0FF0
        const val USER_EDIT = 0x0FF5
        const val CURRENT_USER = 0x0FF6
        const val DATE_TIME_MC = 0x0FF7
        const val GENERIC_DATE_MC = 0x0FF8
        const val HEADER_MC = 0x0FF9
        const val FOOTER_MC = 0x0FFA
        const val PERSIST_DIRECTORY = 0x1772
        const val CRYPT_SESSION = 0x2F14
        const val RTF_DATE_TIME_MC = 0x1015

        private const val ENCRYPTED_TOKEN = 0xF3D1C4DF.toInt()

        /** PowerPoint 95 dosyasının içindeki 97 kopyasının deposu. */
        private const val DUAL_STORAGE = "PP97_DUALSTORAGE"

        /** OLE dosyası PowerPoint 97-2003 sunusu mu. */
        fun isPpt(ole: OleFile): Boolean = ole.hasStream("PowerPoint Document")

        /** Akışları okur; parolalıysa [password] ile çözer. */
        fun open(ole: OleFile, password: String?): PptFile {
            val dual = ole.stream(DUAL_STORAGE, "PowerPoint Document")
            val doc = dual ?: ole.stream("PowerPoint Document") ?: throw DocFormatException(Txt.docs.powerPointUnreadable)
            fun part(name: String) = if (dual != null) ole.stream(DUAL_STORAGE, name) else ole.stream(name)
            val current = part("Current User")
            val pictures = part("Pictures")
            val head = current?.let { record(it, 0) }?.takeIf { it.type == CURRENT_USER && it.length >= 12 }
            if (head != null && head.length >= 17 && head.u8(16) in 1..2) throw DocFormatException(Txt.docs.oldPowerPoint)
            val token = head?.i32(4) ?: 0
            var editAt = head?.i32(8) ?: -1
            if (editAt < 0 || record(doc, editAt)?.type != USER_EDIT) editAt = lastUserEdit(doc)
            if (editAt < 0) throw DocFormatException(if (head == null) Txt.docs.oldPowerPoint else Txt.docs.powerPointUnreadable)
            val persist = HashMap<Int, Int>()
            var docRef = -1
            var cryptRef = 0
            var at = editAt
            val seen = HashSet<Int>()
            while (at > 0 && seen.add(at) && seen.size < 256) {
                val edit = record(doc, at)?.takeIf { it.type == USER_EDIT } ?: break
                if (docRef < 0) {
                    docRef = edit.i32(16)
                    if (edit.length >= 32) cryptRef = edit.i32(28)
                }
                record(doc, edit.i32(12))?.takeIf { it.type == PERSIST_DIRECTORY }?.let { readPersist(it, persist) }
                at = edit.i32(8)
            }
            if (docRef < 0 || persist.isEmpty()) throw DocFormatException(Txt.docs.powerPointUnreadable)
            val encrypted = cryptRef != 0 && persist[cryptRef]?.let { record(doc, it)?.type == CRYPT_SESSION } == true
            if (!encrypted) {
                if (token == ENCRYPTED_TOKEN) throw DocFormatException(Txt.docs.encryptedPowerPointUnreadable)
                return PptFile(doc, pictures, persist, docRef)
            }
            val session = record(doc, persist.getValue(cryptRef))!!
            val scheme = try {
                WordCrypto.scheme(session.bytes(), session.length)
            } catch (e: DocFormatException) {
                throw DocFormatException(Txt.docs.encryptedPowerPointUnreadable, e)
            }
            if (password.isNullOrEmpty()) throw DocPasswordException(wrong = false)
            val pw = password.toByteArray(Charsets.UTF_16LE)
            if (!scheme.verify(pw)) throw DocPasswordException(wrong = true)
            val clear = doc.copyOf()
            for ((id, offset) in persist) {
                if (id == cryptRef) continue
                decryptRecord(clear, offset, scheme.key(pw, id))
            }
            val clearPictures = pictures?.copyOf()?.also { decryptPictures(it, scheme.key(pw, 0)) }
            return PptFile(clear, clearPictures, persist, docRef)
        }

        private fun readPersist(r: PRecord, into: MutableMap<Int, Int>) {
            var o = 0
            while (o + 4 <= r.length) {
                val h = r.i32(o)
                val first = h and 0xFFFFF
                val count = (h ushr 20) and 0xFFF
                o += 4
                for (k in 0 until count) {
                    if (o + 4 > r.length) return
                    into.putIfAbsent(first + k, r.i32(o))
                    o += 4
                }
            }
        }

        /** Current User akışı yoksa ya da bozuksa akıştaki son kullanıcı düzenleme kaydı. */
        private fun lastUserEdit(doc: ByteArray): Int {
            var last = -1
            var pos = 0
            while (pos + 8 <= doc.size) {
                val r = record(doc, pos) ?: break
                if (r.type == USER_EDIT) last = pos
                pos = r.end
            }
            return last
        }

        /** Kalıcı nesne kaydı: başlık ve gövde aynı anahtar akışıyla (blok = kalıcı kimlik). */
        private fun decryptRecord(buf: ByteArray, offset: Int, key: ByteArray) {
            if (offset < 0 || offset + 8 > buf.size) return
            val rc4 = WordCrypto.Rc4(key)
            for (i in offset until offset + 8) buf[i] = (buf[i].toInt() xor rc4.next()).toByte()
            val len = u32(buf, offset + 4)
            val end = if (len < 0 || offset + 8 + len > buf.size) buf.size else offset + 8 + len
            for (i in offset + 8 until end) buf[i] = (buf[i].toInt() xor rc4.next()).toByte()
        }

        /**
         * Resim akışı: her resmin her parçası (başlık, kimlikler, etiket ya da meta dosya başlığı, veri) ayrı ayrı,
         * anahtar akışı baştan başlatılarak çözülür.
         */
        private fun decryptPictures(buf: ByteArray, key: ByteArray) {
            fun seg(from: Int, len: Int) {
                if (len <= 0 || from < 0 || from >= buf.size) return
                val rc4 = WordCrypto.Rc4(key)
                for (i in from until minOf(buf.size, from + len)) buf[i] = (buf[i].toInt() xor rc4.next()).toByte()
            }
            var pos = 0
            while (pos + 8 <= buf.size) {
                seg(pos, 8)
                val inst = u16(buf, pos) ushr 4
                val type = u16(buf, pos + 2)
                val len = u32(buf, pos + 4)
                if (type < 0xF000 || len < 0 || pos + 8 + len > buf.size) break
                var o = pos + 8
                val end = o + len
                if (type == 0xF007) {
                    seg(o, 36)
                    val nameLen = buf[o + 33].toInt() and 0xFF
                    o += 36
                    seg(o, nameLen)
                    o += nameLen
                    if (o + 8 <= end) {
                        seg(o, 8)
                        o += 8
                    }
                }
                val uids = if (inst and 1 == 1) 32 else 16
                seg(o, 16)
                if (uids == 32) seg(o + 16, 16)
                o += uids
                val metafile = type in 0xF01A..0xF01C
                val head = if (metafile) 34 else 1
                seg(o, head)
                o += head
                seg(o, end - o)
                pos = end
            }
        }

        fun records(buf: ByteArray, from: Int, to: Int): List<PRecord> {
            val out = ArrayList<PRecord>()
            var pos = from
            val limit = minOf(to, buf.size)
            while (pos + 8 <= limit) {
                val r = record(buf, pos, limit) ?: break
                out.add(r)
                if (r.end <= pos) break
                pos = r.end
            }
            return out
        }

        fun record(buf: ByteArray, at: Int, limit: Int = buf.size): PRecord? {
            if (at < 0 || at + 8 > minOf(limit, buf.size)) return null
            val verInst = u16(buf, at)
            val type = u16(buf, at + 2)
            val len = u32(buf, at + 4)
            val avail = minOf(limit, buf.size) - (at + 8)
            val length = if (len < 0 || len > avail) avail else len
            return PRecord(buf, verInst and 0xF, verInst ushr 4, type, at + 8, length)
        }

        fun u16(b: ByteArray, o: Int): Int = (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)
        fun u32(b: ByteArray, o: Int): Int = u16(b, o) or (u16(b, o + 2) shl 16)
    }
}
