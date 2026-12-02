package com.eayd.arkive.doc.odf

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.xml.Base64
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Parolalı OpenDocument dosyaları. Üç biçim okunur: LibreOffice 3.4 ve sonrası parça parça AES-256-CBC (anahtar
 * PBKDF2-HMAC-SHA1 ile parolanın SHA-256 özetinden), OpenOffice ve eski sürümler Blowfish CFB (SHA-1 özetinden) ve
 * LibreOffice'in yeni "bütün paket" biçimi: tek "encrypted-package" parçası AES-256-GCM, anahtar Argon2id ile.
 * Eski sürümlerin hatalı SHA-1'i ve Windows kod sayfasındaki parolalar da denenir.
 */
object OdfCrypto {

    /** Ön izlemede kullanılmayan parçalar; çözülmezler (her biri ayrı anahtar türetmesi ister). */
    private val UNUSED = setOf("settings.xml", "meta.xml", "manifest.rdf")

    /** Argon2 için kabul edilen en çok bellek (KiB); fazlası telefonda açılamaz. */
    private const val MAX_ARGON2_KIB = 256 * 1024

    private class Entry(
        val iv: ByteArray,
        val salt: ByteArray,
        val iterations: Int,
        val keySize: Int,
        val sha256Start: Boolean,
        val checksum: ByteArray?,
        val checksumSha256: Boolean,
        val blowfish: Boolean,
        val gcm: Boolean,
        val argon2: IntArray?,
    )

    /** Parolanın bayt biçimi ve SHA-1'in eski hatalı hali kullanılsın mı. */
    private class Candidate(val bytes: ByteArray, val legacySha1: Boolean) {
        fun startKey(sha256: Boolean): ByteArray = when {
            sha256 -> MessageDigest.getInstance("SHA-256").digest(bytes)
            legacySha1 -> Sha1.legacy(bytes)
            else -> MessageDigest.getInstance("SHA-1").digest(bytes)
        }
    }

    /** Pakette şifreli parça var mı. */
    fun isEncrypted(pkg: OpcPackage): Boolean {
        val manifest = pkg.xml("META-INF/manifest.xml") ?: return false
        return manifest.kids.any { e -> e.child("manifest:encryption-data") != null }
    }

    /** Şifreli parçaları çözülmüş yeni paket. Parola yanlışsa [DocPasswordException]. */
    fun decrypt(pkg: OpcPackage, password: String): OpcPackage {
        val entries = entries(pkg)
        entries["encrypted-package"]?.takeIf { it.gcm }?.let { return wholesome(pkg, it, password) }
        val first = entries.values.firstOrNull() ?: return pkg
        val tried = ArrayList<ByteArray>()
        var wrong = DocPasswordException(wrong = true)
        for (c in candidates(password)) {
            val probe = c.startKey(first.sha256Start)
            if (tried.any { it.contentEquals(probe) }) continue
            tried.add(probe)
            try {
                return decryptParts(pkg, entries, c)
            } catch (e: DocPasswordException) {
                wrong = e
            }
        }
        throw wrong
    }

    private fun candidates(password: String): List<Candidate> {
        val out = ArrayList<Candidate>()
        val utf8 = password.toByteArray(Charsets.UTF_8)
        out.add(Candidate(utf8, legacySha1 = false))
        out.add(Candidate(utf8, legacySha1 = true))
        if (password.any { it.code > 127 }) {
            for (name in listOf("windows-1254", "windows-1252")) {
                val cs = runCatching { java.nio.charset.Charset.forName(name) }.getOrNull() ?: continue
                if (!cs.newEncoder().canEncode(password)) continue
                val b = password.toByteArray(cs)
                out.add(Candidate(b, legacySha1 = true))
                out.add(Candidate(b, legacySha1 = false))
            }
        }
        return out
    }

    private fun entries(pkg: OpcPackage): HashMap<String, Entry> {
        val manifest = pkg.xml("META-INF/manifest.xml") ?: throw DocFormatException(Txt.docs.odfUnreadable)
        val entries = HashMap<String, Entry>()
        for (fe in manifest.kids) {
            val data = fe.child("manifest:encryption-data") ?: continue
            val path = fe["manifest:full-path"]?.removePrefix("/") ?: continue
            val alg = data.child("manifest:algorithm")
            val kd = data.child("manifest:key-derivation")
            val skg = data.child("manifest:start-key-generation")
            val algName = alg?.get("manifest:algorithm-name").orEmpty()
            val kdName = kd?.get("manifest:key-derivation-name").orEmpty()
            val blowfish = algName.equals("Blowfish CFB", ignoreCase = true) || algName.endsWith("blowfish", ignoreCase = true)
            val gcm = algName.endsWith("aes256-gcm")
            val argon = kdName.endsWith("argon2id")
            if (!(algName.endsWith("aes256-cbc") || blowfish || gcm) || !(kdName == "PBKDF2" || argon)) {
                throw DocFormatException(Txt.docs.odfEncryptionUnsupported)
            }
            val argonParams = if (argon) {
                fun attr(name: String) = (kd?.get("loext:$name") ?: kd?.get("manifest:$name"))?.toIntOrNull()
                val t = attr("argon2-iterations") ?: throw DocFormatException(Txt.docs.odfEncryptionUnsupported)
                val m = attr("argon2-memory") ?: throw DocFormatException(Txt.docs.odfEncryptionUnsupported)
                val p = attr("argon2-lanes") ?: throw DocFormatException(Txt.docs.odfEncryptionUnsupported)
                if (t !in 1..64 || m !in 8..MAX_ARGON2_KIB || p !in 1..64) throw DocFormatException(Txt.docs.odfEncryptionUnsupported)
                intArrayOf(t, m, p)
            } else null
            val checksumType = data["manifest:checksum-type"].orEmpty()
            entries[path] = Entry(
                iv = decode(alg?.get("manifest:initialisation-vector")),
                salt = decode(kd?.get("manifest:salt")),
                iterations = kd?.get("manifest:iteration-count")?.toIntOrNull()?.coerceIn(1, 10_000_000) ?: 1024,
                keySize = kd?.get("manifest:key-size")?.toIntOrNull()?.coerceIn(16, 32) ?: if (blowfish) 16 else 32,
                sha256Start = skg?.get("manifest:start-key-generation-name")?.contains("sha256", ignoreCase = true) ?: false,
                checksum = data["manifest:checksum"]?.let { decode(it) },
                checksumSha256 = checksumType.contains("sha256", ignoreCase = true),
                blowfish = blowfish,
                gcm = gcm,
                argon2 = argonParams,
            )
        }
        return entries
    }

    /** Yeni biçim: tüm paket tek parçada; çözülen içerik (gerekirse açılmış) asıl ODF paketidir. */
    private fun wholesome(pkg: OpcPackage, e: Entry, password: String): OpcPackage {
        val raw = pkg.bytes("encrypted-package") ?: throw DocFormatException(Txt.docs.odfUnreadable)
        val (t, m, p) = e.argon2 ?: throw DocFormatException(Txt.docs.odfEncryptionUnsupported)
        val start = MessageDigest.getInstance("SHA-256").digest(password.toByteArray(Charsets.UTF_8))
        val key = Argon2.hash(start, e.salt, t, m, p, e.keySize)
        val clear = gcm(key, e.iv, raw, 0)
            ?: (if (raw.size > e.iv.size && raw.copyOf(e.iv.size).contentEquals(e.iv)) gcm(key, e.iv, raw, e.iv.size) else null)
            ?: throw DocPasswordException(wrong = true)
        val inner = if (OpcPackage.isZip(clear)) clear else inflate(clear) ?: throw DocFormatException(Txt.docs.odfUnreadable)
        return OpcPackage.open(inner)
    }

    private fun gcm(key: ByteArray, iv: ByteArray, data: ByteArray, offset: Int): ByteArray? = try {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        c.doFinal(data, offset, data.size - offset)
    } catch (ex: java.security.GeneralSecurityException) {
        null
    }

    private fun decryptParts(pkg: OpcPackage, entries: Map<String, Entry>, candidate: Candidate): OpcPackage {
        val startKeys = HashMap<Boolean, ByteArray>()
        val parts = HashMap<String, ByteArray>()
        var checked = false
        for (name in pkg.names) {
            val raw = pkg.bytes(name) ?: continue
            val e = entries[name]
            if (e != null && (name in UNUSED || name.startsWith("Configurations2/") || name.startsWith("Thumbnails/"))) continue
            if (e == null) {
                parts[name] = raw
                continue
            }
            val start = startKeys.getOrPut(e.sha256Start) { candidate.startKey(e.sha256Start) }
            val key = pbkdf2(start, e.salt, e.iterations, e.keySize)
            val clear = if (e.blowfish) Blowfish(key).decryptCfb(e.iv, raw) else try {
                val c = Cipher.getInstance("AES/CBC/NoPadding")
                c.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), IvParameterSpec(e.iv))
                c.doFinal(raw)
            } catch (ex: java.security.GeneralSecurityException) {
                throw DocPasswordException(wrong = true)
            }
            val pad = if (e.blowfish) 0 else clear.lastOrNull()?.toInt()?.and(0xFF) ?: 0
            val body = if (pad in 1..16 && pad <= clear.size) clear.copyOf(clear.size - pad) else clear
            if (e.checksum != null) {
                if (!checksumMatches(e, body) && !checksumMatches(e, clear)) throw DocPasswordException(wrong = true)
                checked = true
            }
            parts[name] = inflate(body) ?: if (checked) body else throw DocPasswordException(wrong = true)
        }
        return OpcPackage(parts)
    }

    private fun checksumMatches(e: Entry, data: ByteArray): Boolean {
        val sample = data.copyOf(minOf(data.size, 1024))
        val expected = e.checksum ?: return true
        if (e.checksumSha256) return MessageDigest.getInstance("SHA-256").digest(sample).contentEquals(expected)
        return MessageDigest.getInstance("SHA-1").digest(sample).contentEquals(expected) || Sha1.legacy(sample).contentEquals(expected)
    }

    private fun decode(v: String?): ByteArray = Base64.decode(v.orEmpty()) ?: throw DocFormatException(Txt.docs.odfUnreadable)

    private fun inflate(data: ByteArray): ByteArray? {
        val inf = Inflater(true)
        return try {
            inf.setInput(data)
            val out = ByteArrayOutputStream(maxOf(64, data.size * 3))
            val buf = ByteArray(16 * 1024)
            while (!inf.finished()) {
                val n = inf.inflate(buf)
                if (n == 0) {
                    if (inf.needsInput() || inf.needsDictionary()) break
                }
                out.write(buf, 0, n)
                if (out.size() > 256 shl 20) return null
            }
            out.toByteArray()
        } catch (e: DataFormatException) {
            null
        } finally {
            inf.end()
        }
    }

    /** PBKDF2-HMAC-SHA1; parola ham bayt olduğu için kendi SHA-1'iyle (tekrarlarda iç ve dış durum saklanır). */
    internal fun pbkdf2(password: ByteArray, salt: ByteArray, iterations: Int, length: Int): ByteArray {
        val key = if (password.size > 64) MessageDigest.getInstance("SHA-1").digest(password) else password
        val ipad = ByteArray(64) { i -> ((if (i < key.size) key[i].toInt() else 0) xor 0x36).toByte() }
        val opad = ByteArray(64) { i -> ((if (i < key.size) key[i].toInt() else 0) xor 0x5c).toByte() }
        val inner = Sha1().apply { update(ipad, 0, 64) }.state()
        val outer = Sha1().apply { update(opad, 0, 64) }.state()
        val out = ByteArray(length)
        var index = 1
        var pos = 0
        val u = ByteArray(20)
        val t = ByteArray(20)
        val block = ByteArray(64)
        val st = IntArray(5)
        val w = IntArray(80)
        while (pos < length) {
            val first = salt + byteArrayOf((index ushr 24).toByte(), (index ushr 16).toByte(), (index ushr 8).toByte(), index.toByte())
            val ih = Sha1(inner, 64).apply { update(first, 0, first.size) }.digest()
            Sha1(outer, 64).apply { update(ih, 0, 20) }.digestInto(u)
            u.copyInto(t)
            for (k in 1 until iterations) {
                Sha1.hmacStep(inner, outer, u, block, st, w)
                for (j in 0 until 20) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
            }
            val n = minOf(20, length - pos)
            t.copyInto(out, pos, 0, n)
            pos += n
            index++
        }
        return out
    }
}

/** Küçük SHA-1: PBKDF2 tekrarlarında ara durumu yeniden kullanabilmek için. */
internal class Sha1(initial: IntArray? = null, private var length: Long = 0) {
    private val h = initial?.copyOf() ?: intArrayOf(0x67452301, 0xEFCDAB89.toInt(), 0x98BADCFE.toInt(), 0x10325476, 0xC3D2E1F0.toInt())
    private val buf = ByteArray(64)
    private var fill = 0
    private val w = IntArray(80)

    fun state(): IntArray = h.copyOf()

    fun update(data: ByteArray, off: Int, len: Int) {
        for (i in off until off + len) {
            buf[fill++] = data[i]
            if (fill == 64) {
                compress(buf, 0, h, w)
                fill = 0
            }
        }
        length += len
    }

    fun digest(): ByteArray = ByteArray(20).also { digestInto(it) }

    fun digestInto(out: ByteArray) {
        val bits = length * 8
        update(byteArrayOf(0x80.toByte()), 0, 1)
        while (fill != 56) update(byteArrayOf(0), 0, 1)
        val lenBytes = ByteArray(8) { i -> (bits ushr (56 - 8 * i)).toByte() }
        update(lenBytes, 0, 8)
        for (i in 0 until 5) {
            out[4 * i] = (h[i] ushr 24).toByte()
            out[4 * i + 1] = (h[i] ushr 16).toByte()
            out[4 * i + 2] = (h[i] ushr 8).toByte()
            out[4 * i + 3] = h[i].toByte()
        }
    }

    companion object {
        /**
         * StarOffice/eski LibreOffice SHA-1'i: ileti uzunluğu 64'e bölümünden 52-55 kalanlıysa fazladan bir dolgu
         * bloğu eklenir (LibreOffice hata kaydı 114939). Diğer uzunluklarda doğru SHA-1 ile aynıdır.
         */
        fun legacy(data: ByteArray): ByteArray {
            val r = data.size % 64
            if (r !in 52..55) return MessageDigest.getInstance("SHA-1").digest(data)
            val bits = data.size.toLong() * 8
            val s = Sha1()
            s.update(data, 0, data.size)
            val pad = ByteArray(64 - r + 64)
            pad[0] = 0x80.toByte()
            for (i in 0 until 8) pad[pad.size - 8 + i] = (bits ushr (56 - 8 * i)).toByte()
            s.update(pad, 0, pad.size)
            val h = s.state()
            val out = ByteArray(20)
            for (i in 0 until 5) {
                out[4 * i] = (h[i] ushr 24).toByte()
                out[4 * i + 1] = (h[i] ushr 16).toByte()
                out[4 * i + 2] = (h[i] ushr 8).toByte()
                out[4 * i + 3] = h[i].toByte()
            }
            return out
        }

        /** u = HMAC(u): iç ve dış ön durumlarla iki sıkıştırma; 20 baytlık ileti tek bloğa sığar. */
        fun hmacStep(inner: IntArray, outer: IntArray, u: ByteArray, block: ByteArray, st: IntArray, w: IntArray) {
            oneBlock(inner, u, block, st, w)
            for (i in 0 until 5) {
                u[4 * i] = (st[i] ushr 24).toByte()
                u[4 * i + 1] = (st[i] ushr 16).toByte()
                u[4 * i + 2] = (st[i] ushr 8).toByte()
                u[4 * i + 3] = st[i].toByte()
            }
            oneBlock(outer, u, block, st, w)
            for (i in 0 until 5) {
                u[4 * i] = (st[i] ushr 24).toByte()
                u[4 * i + 1] = (st[i] ushr 16).toByte()
                u[4 * i + 2] = (st[i] ushr 8).toByte()
                u[4 * i + 3] = st[i].toByte()
            }
        }

        /** 64 baytlık ön durumdan sonra gelen 20 baytlık iletinin özeti [st]'ye. */
        private fun oneBlock(pre: IntArray, msg: ByteArray, block: ByteArray, st: IntArray, w: IntArray) {
            msg.copyInto(block, 0, 0, 20)
            block[20] = 0x80.toByte()
            for (i in 21 until 62) block[i] = 0
            val bits = (64 + 20) * 8
            block[62] = (bits ushr 8).toByte()
            block[63] = bits.toByte()
            pre.copyInto(st)
            compress(block, 0, st, w)
        }

        fun compress(b: ByteArray, off: Int, h: IntArray, w: IntArray) {
            for (i in 0 until 16) {
                val k = off + 4 * i
                w[i] = (b[k].toInt() and 0xFF shl 24) or (b[k + 1].toInt() and 0xFF shl 16) or (b[k + 2].toInt() and 0xFF shl 8) or (b[k + 3].toInt() and 0xFF)
            }
            for (i in 16 until 80) w[i] = Integer.rotateLeft(w[i - 3] xor w[i - 8] xor w[i - 14] xor w[i - 16], 1)
            var a = h[0]
            var bb = h[1]
            var c = h[2]
            var d = h[3]
            var e = h[4]
            for (i in 0 until 80) {
                val f: Int
                val k: Int
                when {
                    i < 20 -> { f = (bb and c) or (bb.inv() and d); k = 0x5A827999 }
                    i < 40 -> { f = bb xor c xor d; k = 0x6ED9EBA1 }
                    i < 60 -> { f = (bb and c) or (bb and d) or (c and d); k = 0x8F1BBCDC.toInt() }
                    else -> { f = bb xor c xor d; k = 0xCA62C1D6.toInt() }
                }
                val t = Integer.rotateLeft(a, 5) + f + e + k + w[i]
                e = d
                d = c
                c = Integer.rotateLeft(bb, 30)
                bb = a
                a = t
            }
            h[0] += a
            h[1] += bb
            h[2] += c
            h[3] += d
            h[4] += e
        }
    }
}

/** Blowfish (yalnızca şifre çözme yönü gereken CFB-64 için şifreleme). Başlangıç tabloları pi'nin onaltılık basamakları. */
internal class Blowfish(key: ByteArray) {
    private val p = IntArray(18)
    private val s0 = IntArray(256)
    private val s1 = IntArray(256)
    private val s2 = IntArray(256)
    private val s3 = IntArray(256)
    private val block = IntArray(2)

    init {
        val pi = PI_WORDS
        pi.copyInto(p, 0, 0, 18)
        pi.copyInto(s0, 0, 18, 274)
        pi.copyInto(s1, 0, 274, 530)
        pi.copyInto(s2, 0, 530, 786)
        pi.copyInto(s3, 0, 786, 1042)
        var j = 0
        for (i in 0 until 18) {
            var data = 0
            repeat(4) {
                data = (data shl 8) or (key[j].toInt() and 0xFF)
                j = (j + 1) % key.size
            }
            p[i] = p[i] xor data
        }
        block[0] = 0
        block[1] = 0
        var i = 0
        while (i < 18) {
            encrypt(block)
            p[i] = block[0]
            p[i + 1] = block[1]
            i += 2
        }
        for (box in arrayOf(s0, s1, s2, s3)) {
            var k = 0
            while (k < 256) {
                encrypt(block)
                box[k] = block[0]
                box[k + 1] = block[1]
                k += 2
            }
        }
    }

    private fun f(x: Int): Int = ((s0[x ushr 24] + s1[(x ushr 16) and 0xFF]) xor s2[(x ushr 8) and 0xFF]) + s3[x and 0xFF]

    fun encrypt(b: IntArray) {
        var l = b[0]
        var r = b[1]
        for (i in 0 until 16) {
            l = l xor p[i]
            r = r xor f(l)
            val t = l
            l = r
            r = t
        }
        val t = l
        l = r
        r = t
        r = r xor p[16]
        l = l xor p[17]
        b[0] = l
        b[1] = r
    }

    /** CFB-64 çözme: anahtar akışı önceki şifreli bloğun şifrelenmesiyle üretilir. */
    fun decryptCfb(iv: ByteArray, data: ByteArray): ByteArray {
        val reg = ByteArray(8)
        iv.copyInto(reg, 0, 0, minOf(8, iv.size))
        val stream = ByteArray(8)
        val out = ByteArray(data.size)
        val b = IntArray(2)
        var k = 0
        for (i in data.indices) {
            if (k == 0) {
                b[0] = word(reg, 0)
                b[1] = word(reg, 4)
                encrypt(b)
                for (n in 0 until 4) {
                    stream[n] = (b[0] ushr (24 - 8 * n)).toByte()
                    stream[4 + n] = (b[1] ushr (24 - 8 * n)).toByte()
                }
            }
            val c = data[i]
            out[i] = (c.toInt() xor stream[k].toInt()).toByte()
            reg[k] = c
            k = (k + 1) and 7
        }
        return out
    }

    private fun word(b: ByteArray, i: Int): Int =
        (b[i].toInt() and 0xFF shl 24) or (b[i + 1].toInt() and 0xFF shl 16) or (b[i + 2].toInt() and 0xFF shl 8) or (b[i + 3].toInt() and 0xFF)

    companion object {
        /** Pi'nin kesir kısmının ilk 1042 sözcüğü (P dizisi ve dört S kutusu); Machin formülüyle bir kez hesaplanır. */
        val PI_WORDS: IntArray by lazy {
            val words = 18 + 4 * 256
            val bits = 32 * words + 64
            fun atanInv(x: Long): java.math.BigInteger {
                val x2 = java.math.BigInteger.valueOf(x * x)
                var term = java.math.BigInteger.ONE.shiftLeft(bits).divide(java.math.BigInteger.valueOf(x))
                var sum = term
                var k = 1L
                while (term.signum() != 0) {
                    term = term.divide(x2)
                    val t = term.divide(java.math.BigInteger.valueOf(2 * k + 1))
                    sum = if (k % 2 == 1L) sum.subtract(t) else sum.add(t)
                    k++
                }
                return sum
            }
            val pi = atanInv(5).shiftLeft(4).subtract(atanInv(239).shiftLeft(2))
            val frac = pi.subtract(java.math.BigInteger.valueOf(3).shiftLeft(bits)).shiftRight(64)
            IntArray(words) { i -> frac.shiftRight(32 * (words - 1 - i)).toInt() }
        }
    }
}
