package com.eayd.arkive.doc.ooxml

import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.Xml
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.i18n.Txt
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipException
import java.util.zip.ZipInputStream

/** Paket ilişkisi: hedef parça yolu, türü ve dış bağlantı olup olmadığı. */
class Rel(val id: String, val target: String, val type: String, val external: Boolean)

/** Belge zip bombası sınırlarını aştı. */
class DocTooBigException : Exception()

/**
 * OOXML paketi (docx, xlsx, pptx): zip içindeki parçalar, ilişkiler ve resimler. Parçalar ilk istendiğinde
 * ayrıştırılır ve tutulur.
 */
class OpcPackage(private val parts: Map<String, ByteArray>) {
    private val xmlCache = HashMap<String, XmlNode?>()
    private val relCache = HashMap<String, Map<String, Rel>>()
    private val images = HashMap<String, ImageRef>()

    val names: Set<String> get() = parts.keys

    fun bytes(path: String): ByteArray? = parts[path] ?: parts.entries.firstOrNull { it.key.equals(path, ignoreCase = true) }?.value

    /** Parçanın XML ağacı; yoksa ya da bozuksa null. [keepWhitespace] metin parçaları için. */
    fun xml(path: String, keepWhitespace: Boolean = false): XmlNode? = synchronized(xmlCache) {
        val key = if (keepWhitespace) "$path#ws" else path
        if (xmlCache.containsKey(key)) return xmlCache[key]
        val node = bytes(path)?.let { runCatching { Xml.parse(it, keepWhitespace) }.getOrNull() }
        xmlCache[key] = node
        node
    }

    /** Parçanın ilişkileri: kimlik → ilişki. */
    fun rels(path: String): Map<String, Rel> = synchronized(relCache) {
        relCache.getOrPut(path) {
            val root = xml(relsPathOf(path)) ?: return@getOrPut emptyMap()
            val base = folderOf(path)
            val out = LinkedHashMap<String, Rel>()
            for (rel in root.children("Relationship")) {
                val id = rel["Id"] ?: continue
                val target = rel["Target"] ?: continue
                val external = rel["TargetMode"].equals("External", ignoreCase = true)
                out[id] = Rel(id, if (external) target else resolve(base, target), rel["Type"].orEmpty(), external)
            }
            out
        }
    }

    fun target(path: String, id: String?): String? {
        if (id == null) return null
        val r = rels(path)[id] ?: return null
        return if (r.external) null else r.target
    }

    /** Türü [typeSuffix] ile biten ilk ilişkinin hedefi. */
    fun targetOfType(path: String, typeSuffix: String): String? =
        rels(path).values.firstOrNull { !it.external && it.type.endsWith(typeSuffix) }?.target

    /** Paketin kökünden ilişki (ör. ana belge). */
    fun rootTarget(typeSuffix: String): String? = targetOfType("", typeSuffix)

    /** İlişkinin gösterdiği resim; aynı parça için aynı nesne döner. */
    fun image(path: String, id: String?): ImageRef? {
        val target = target(path, id) ?: return null
        return imageAt(target)
    }

    fun imageAt(target: String): ImageRef? = synchronized(images) {
        images[target] ?: bytes(target)?.takeIf { it.isNotEmpty() }?.let { ImageRef(it).also { r -> images[target] = r } }
    }

    companion object {
        private const val MAX_ENTRIES = 20_000

        fun isZip(bytes: ByteArray): Boolean = bytes.size > 4 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()

        /**
         * Zip'i açar. Bir parça [maxPart], toplam [maxTotal] baytı aşarsa [DocTooBigException]. [wanted] false dönen
         * parçalar okunmaz. Önce merkez dizinden okunur (saklanmış ve veri tanımlayıcılı girdiler de açılır),
         * olmazsa sırayla akıştan.
         */
        fun open(bytes: ByteArray, maxPart: Int = 64 shl 20, maxTotal: Long = 256L shl 20, wanted: (String) -> Boolean = { true }): OpcPackage {
            val want: (String) -> Boolean = { wanted(it.replace('\\', '/').removePrefix("/")) }
            val raw = try {
                ZipDirectory.read(bytes, maxPart, maxTotal, MAX_ENTRIES, want) ?: stream(bytes, maxPart, maxTotal, want)
            } catch (e: ZipException) {
                throw DocFormatException(Txt.docs.unreadableMaybeCorrupt, e)
            } catch (e: java.io.IOException) {
                throw DocFormatException(Txt.docs.unreadableMaybeCorrupt, e)
            } catch (e: IllegalArgumentException) {
                throw DocFormatException(Txt.docs.unreadableMaybeCorrupt, e)
            } catch (e: java.util.zip.DataFormatException) {
                throw DocFormatException(Txt.docs.unreadableMaybeCorrupt, e)
            }
            if (raw.isEmpty()) throw DocFormatException(Txt.docs.unreadableMaybeCorrupt)
            val parts = if (raw.keys.none { '\\' in it }) raw else raw.mapKeys { it.key.replace('\\', '/').removePrefix("/") }
            return OpcPackage(parts)
        }

        private fun stream(bytes: ByteArray, maxPart: Int, maxTotal: Long, wanted: (String) -> Boolean): HashMap<String, ByteArray> {
            val parts = HashMap<String, ByteArray>()
            var total = 0L
            var count = 0
            ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
                val buffer = ByteArray(32 * 1024)
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (++count > MAX_ENTRIES) throw DocTooBigException()
                    val name = entry.name.removePrefix("/")
                    if (entry.isDirectory || !wanted(name)) continue
                    val out = ByteArrayOutputStream(if (entry.size in 1..maxPart.toLong()) entry.size.toInt() else 8192)
                    while (true) {
                        val n = zip.read(buffer)
                        if (n < 0) break
                        if (out.size() + n > maxPart || total + out.size() + n > maxTotal) throw DocTooBigException()
                        out.write(buffer, 0, n)
                    }
                    total += out.size()
                    parts[name] = out.toByteArray()
                }
            }
            return parts
        }

        /** "ppt/slides/" ve "../media/a.png" → "ppt/media/a.png". */
        fun resolve(base: String, target: String): String {
            val path = if (target.startsWith("/")) target.removePrefix("/") else base + target
            val out = ArrayList<String>()
            for (part in path.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (out.isNotEmpty()) out.removeAt(out.lastIndex)
                    else -> out += java.net.URLDecoder.decode(part.replace("+", "%2B"), "UTF-8")
                }
            }
            return out.joinToString("/")
        }

        fun folderOf(path: String): String = if ('/' in path) path.substringBeforeLast('/') + "/" else ""

        fun relsPathOf(path: String): String =
            if (path.isEmpty()) "_rels/.rels" else folderOf(path) + "_rels/" + path.substringAfterLast('/') + ".rels"
    }
}

/** Zip'i merkez dizininden okur; dizin bulunamaz ya da tutarsızsa null (akıştan okumaya düşülür). */
internal object ZipDirectory {
    private const val EOCD = 0x06054b50
    private const val CENTRAL = 0x02014b50
    private const val LOCAL = 0x04034b50

    fun read(bytes: ByteArray, maxPart: Int, maxTotal: Long, maxEntries: Int, wanted: (String) -> Boolean): HashMap<String, ByteArray>? {
        val end = findEnd(bytes) ?: return null
        val count = u16(bytes, end + 10)
        val cdOffset = u32(bytes, end + 16)
        if (count == 0xFFFF || cdOffset == 0xFFFFFFFFL || cdOffset >= bytes.size) return null
        if (count > maxEntries) throw DocTooBigException()
        val parts = HashMap<String, ByteArray>()
        var total = 0L
        var p = cdOffset.toInt()
        for (i in 0 until count) {
            if (p + 46 > bytes.size || u32(bytes, p) != CENTRAL.toLong()) return null
            val flags = u16(bytes, p + 8)
            val method = u16(bytes, p + 10)
            val csize = u32(bytes, p + 20)
            val usize = u32(bytes, p + 24)
            val nameLen = u16(bytes, p + 28)
            val extraLen = u16(bytes, p + 30)
            val commentLen = u16(bytes, p + 32)
            val local = u32(bytes, p + 42)
            if (p + 46 + nameLen > bytes.size) return null
            val name = String(bytes, p + 46, nameLen, Charsets.UTF_8).removePrefix("/")
            p += 46 + nameLen + extraLen + commentLen
            if (name.isEmpty() || name.endsWith("/") || !wanted(name) || flags and 1 != 0) continue
            if (csize == 0xFFFFFFFFL || usize == 0xFFFFFFFFL || local == 0xFFFFFFFFL) return null
            val l = local.toInt()
            if (l < 0 || l + 30 > bytes.size || u32(bytes, l) != LOCAL.toLong()) return null
            val start = l + 30 + u16(bytes, l + 26) + u16(bytes, l + 28)
            if (start < 0 || start + csize > bytes.size) return null
            if (usize > maxPart || total + usize > maxTotal) throw DocTooBigException()
            val data = when (method) {
                0 -> bytes.copyOfRange(start, start + csize.toInt())
                8 -> inflate(bytes, start, csize.toInt(), usize.toInt(), maxPart)
                else -> continue
            }
            total += data.size
            if (total > maxTotal) throw DocTooBigException()
            parts[name] = data
        }
        return parts
    }

    private fun inflate(bytes: ByteArray, start: Int, length: Int, expected: Int, maxPart: Int): ByteArray {
        val inf = java.util.zip.Inflater(true)
        try {
            inf.setInput(bytes, start, length)
            val out = ByteArrayOutputStream(if (expected in 1..maxPart) expected else 8192)
            val buf = ByteArray(32 * 1024)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break
                if (out.size() + n > maxPart) throw DocTooBigException()
                out.write(buf, 0, n)
            }
            return out.toByteArray()
        } finally {
            inf.end()
        }
    }

    private fun findEnd(bytes: ByteArray): Int? {
        val last = bytes.size - 22
        val first = maxOf(0, last - 65535)
        for (i in last downTo first) {
            if (u32(bytes, i) == EOCD.toLong()) return i
        }
        return null
    }

    private fun u16(b: ByteArray, i: Int): Int = (b[i].toInt() and 0xFF) or ((b[i + 1].toInt() and 0xFF) shl 8)

    private fun u32(b: ByteArray, i: Int): Long =
        (b[i].toLong() and 0xFF) or ((b[i + 1].toLong() and 0xFF) shl 8) or ((b[i + 2].toLong() and 0xFF) shl 16) or ((b[i + 3].toLong() and 0xFF) shl 24)
}
