package com.eayd.arkive.doc.wordbin

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.ole.OleFile
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt
import java.security.MessageDigest

/** Parolalı eski .doc dosyalarının şifresini çözer: RC4, RC4 CryptoAPI ve XOR karartma (Word 95 ve uyumluluk kipi). */
internal object WordCrypto {

    /** FIB'in şifrelenmemiş kısmının uzunluğu. */
    private const val PLAIN_FIB_BYTES = 68
    private const val BLOCK = 512

    /** Çözülmüş akışlar; normal bir belge gibi okunur. */
    class Decrypted(val wordDocument: ByteArray, val table: ByteArray, val data: ByteArray?)

    /** Parola doğrulama ve blok anahtarı; PowerPoint da aynı şemaları kullanır. */
    internal interface Scheme {
        fun verify(password: ByteArray): Boolean
        fun key(password: ByteArray, block: Int): ByteArray
    }

    /**
     * XOR karartmalı belge (MS-OFFCRYPTO 2.3.7, yöntem 2). Parola tek baytlık dizeye iki yolla çevrilip denenir; FIB'in
     * ilk 68 baytı karartılmamıştır. [table] ve [data] Word 6/95'te yoktur.
     */
    fun decryptXor(wd: ByteArray, table: ByteArray?, data: ByteArray?, password: String?): Decrypted {
        if (password.isNullOrEmpty()) throw DocPasswordException(wrong = false)
        val stored = OleFile.u32(wd, 0x0E)
        val pw = xorCandidates(password).firstOrNull { verifierMethod2(it) == stored } ?: throw DocPasswordException(wrong = true)
        val key = xorArrayMethod2(pw)
        val clearWd = wd.copyOf()
        xorTransform(clearWd, key, PLAIN_FIB_BYTES)
        val flags = OleFile.u16(clearWd, 0x0A) and 0x0100.inv() and 0x8000.inv()
        clearWd[0x0A] = flags.toByte()
        clearWd[0x0B] = (flags shr 8).toByte()
        val clearTable = table?.copyOf()?.also { xorTransform(it, key, 0) } ?: ByteArray(0)
        val clearData = data?.copyOf()?.also { xorTransform(it, key, 0) }
        return Decrypted(clearWd, clearTable, clearData)
    }

    /** Karartma tersine çevrilebilir: 0 ve anahtar baytına eşit baytlar değişmez. */
    internal fun xorTransform(b: ByteArray, key: ByteArray, from: Int) {
        for (i in from until b.size) {
            val v = b[i].toInt() and 0xFF
            val x = v xor (key[i and 15].toInt() and 0xFF)
            if (v != 0 && x != 0) b[i] = x.toByte()
        }
    }

    /** Parolanın tek baytlık biçimleri: her karakterin düşük baytı (sıfırsa yüksek bayt) ve Windows kod sayfaları. */
    internal fun xorCandidates(password: String): List<ByteArray> {
        val out = ArrayList<ByteArray>()
        val low = ByteArray(minOf(password.length, 15)) { i ->
            val c = password[i].code
            (if (c and 0xFF != 0) c and 0xFF else c shr 8).toByte()
        }
        out.add(low)
        for (name in listOf("windows-1254", "windows-1252")) {
            val cs = runCatching { java.nio.charset.Charset.forName(name) }.getOrNull() ?: continue
            val b = password.toByteArray(cs)
            out.add(b.copyOf(minOf(b.size, 15)))
        }
        return out
    }

    internal fun verifierMethod2(pw: ByteArray): Long = (xorKeyMethod1(pw).toLong() shl 16) or verifierMethod1(pw).toLong()

    private fun verifierMethod1(pw: ByteArray): Int {
        var v = 0
        val arr = ByteArray(pw.size + 1)
        arr[0] = pw.size.toByte()
        pw.copyInto(arr, 1)
        for (k in arr.indices.reversed()) {
            val b = arr[k].toInt() and 0xFF
            val i1 = if (v and 0x4000 == 0) 0 else 1
            val i2 = (v * 2) and 0x7FFF
            v = (i1 or i2) xor b
        }
        return (v xor 0xCE4B) and 0xFFFF
    }

    private fun xorKeyMethod1(pw: ByteArray): Int {
        if (pw.isEmpty()) return 0
        var key = INITIAL_CODE[pw.size - 1]
        var element = 0x68
        for (k in pw.indices.reversed()) {
            var c = pw[k].toInt() and 0xFF
            repeat(7) {
                if (c and 0x40 != 0) key = key xor XOR_MATRIX[element]
                c = c shl 1
                element--
            }
        }
        return key and 0xFFFF
    }

    internal fun xorArrayMethod2(pw: ByteArray): ByteArray = xorArray(pw, 7)

    /** XOR anahtar dizisi; Word her baytı 7, Excel 2 bit sola döndürür. */
    internal fun xorArray(pw: ByteArray, rotateLeft: Int): ByteArray {
        val high = (verifierMethod2(pw) ushr 16).toInt() and 0xFFFF
        val keyHigh = high ushr 8
        val keyLow = high and 0xFF
        val arr = ByteArray(16)
        for (i in 0 until 16) arr[i] = if (i < pw.size) pw[i] else PAD[i - pw.size]
        var i = 0
        while (i < 16) {
            arr[i] = rol((arr[i].toInt() and 0xFF) xor keyLow, rotateLeft).toByte()
            arr[i + 1] = rol((arr[i + 1].toInt() and 0xFF) xor keyHigh, rotateLeft).toByte()
            i += 2
        }
        return arr
    }

    internal fun rol(b: Int, n: Int): Int = ((b shl n) or (b ushr (8 - n))) and 0xFF

    private val PAD = byteArrayOf(0xBB.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xBA.toByte(), 0xFF.toByte(), 0xFF.toByte(), 0xB9.toByte(), 0x80.toByte(), 0x00, 0xBE.toByte(), 0x0F, 0x00, 0xBF.toByte(), 0x0F, 0x00)

    private val INITIAL_CODE = intArrayOf(0xE1F0, 0x1D0F, 0xCC9C, 0x84C0, 0x110C, 0x0E10, 0xF1CE, 0x313E, 0x1872, 0xE139, 0xD40F, 0x84F9, 0x280C, 0xA96A, 0x4EC3)

    private val XOR_MATRIX = intArrayOf(
        0xAEFC, 0x4DD9, 0x9BB2, 0x2745, 0x4E8A, 0x9D14, 0x2A09, 0x7B61, 0xF6C2, 0xFDA5, 0xEB6B, 0xC6F7, 0x9DCF, 0x2BBF,
        0x4563, 0x8AC6, 0x05AD, 0x0B5A, 0x16B4, 0x2D68, 0x5AD0, 0x0375, 0x06EA, 0x0DD4, 0x1BA8, 0x3750, 0x6EA0, 0xDD40,
        0xD849, 0xA0B3, 0x5147, 0xA28E, 0x553D, 0xAA7A, 0x44D5, 0x6F45, 0xDE8A, 0xAD35, 0x4A4B, 0x9496, 0x390D, 0x721A,
        0xEB23, 0xC667, 0x9CEF, 0x29FF, 0x53FE, 0xA7FC, 0x5FD9, 0x47D3, 0x8FA6, 0x0F6D, 0x1EDA, 0x3DB4, 0x7B68, 0xF6D0,
        0xB861, 0x60E3, 0xC1C6, 0x93AD, 0x377B, 0x6EF6, 0xDDEC, 0x45A0, 0x8B40, 0x06A1, 0x0D42, 0x1A84, 0x3508, 0x6A10,
        0xAA51, 0x4483, 0x8906, 0x022D, 0x045A, 0x08B4, 0x1168, 0x76B4, 0xED68, 0xCAF1, 0x85C3, 0x1BA7, 0x374E, 0x6E9C,
        0x3730, 0x6E60, 0xDCC0, 0xA9A1, 0x4363, 0x86C6, 0x1DAD, 0x3331, 0x6662, 0xCCC4, 0x89A9, 0x0373, 0x06E6, 0x0DCC,
        0x1021, 0x2042, 0x4084, 0x8108, 0x1231, 0x2462, 0x48C4,
    )

    /** Akışları çözer. Parola yoksa ya da yanlışsa [DocPasswordException] atar. */
    fun decrypt(wd: ByteArray, table: ByteArray, data: ByteArray?, password: String?): Decrypted {
        val headerSize = OleFile.u32(wd, 0x0E)
        if (headerSize < 4 || headerSize > table.size) throw DocFormatException(Txt.docs.encryptedWordCorrupt)
        val scheme = scheme(table, headerSize.toInt())
        if (password.isNullOrEmpty()) throw DocPasswordException(wrong = false)
        val pw = password.toByteArray(Charsets.UTF_16LE)
        if (!scheme.verify(pw)) throw DocPasswordException(wrong = true)

        val clearWd = wd.copyOf()
        crypt(scheme, pw, clearWd, from = PLAIN_FIB_BYTES)
        val flags = OleFile.u16(clearWd, 0x0A) and 0x0100.inv() and 0x8000.inv()
        clearWd[0x0A] = flags.toByte()
        clearWd[0x0B] = (flags shr 8).toByte()
        for (i in 0x0E until 0x12) clearWd[i] = 0

        val clearTable = table.copyOf()
        crypt(scheme, pw, clearTable, from = headerSize.toInt())
        val clearData = data?.copyOf()?.also { crypt(scheme, pw, it, from = 0) }
        return Decrypted(clearWd, clearTable, clearData)
    }

    /** Akışı [from] baytından sonra yerinde çözer. */
    private fun crypt(scheme: Scheme, password: ByteArray, buf: ByteArray, from: Int) {
        var block = from / BLOCK
        var start = block * BLOCK
        while (start < buf.size) {
            val end = minOf(start + BLOCK, buf.size)
            val rc4 = Rc4(scheme.key(password, block))
            for (i in start until end) {
                val k = rc4.next()
                if (i >= from) buf[i] = (buf[i].toInt() xor k).toByte()
            }
            block++
            start = end
        }
    }

    /** Şifreleme bilgisi (sürüm, başlık, doğrulayıcı) [table] başında; RC4 ya da RC4 CryptoAPI. */
    internal fun scheme(table: ByteArray, headerSize: Int): Scheme {
        val major = OleFile.u16(table, 0)
        val minor = OleFile.u16(table, 2)
        return when {
            major == 1 && minor == 1 -> {
                if (headerSize < 4 + 48) throw DocFormatException(Txt.docs.encryptedWordCorrupt)
                Rc4Scheme(
                    salt = table.copyOfRange(4, 20),
                    encryptedVerifier = table.copyOfRange(20, 36),
                    encryptedVerifierHash = table.copyOfRange(36, 52),
                )
            }
            major in 2..4 && minor == 2 -> parseCryptoApi(table, headerSize)
            else -> throw DocFormatException(Txt.docs.docEncryptionUnsupported)
        }
    }

    private fun parseCryptoApi(table: ByteArray, headerSize: Int): Scheme {
        val limit = minOf(headerSize, table.size)
        if (limit < 12 + 32) throw DocFormatException(Txt.docs.encryptedWordCorrupt)
        val flags = OleFile.u32(table, 4)
        val infoSize = OleFile.u32(table, 8)
        if (infoSize < 32 || 12 + infoSize > limit) throw DocFormatException(Txt.docs.encryptedWordCorrupt)
        val info = 12
        val algId = OleFile.u32(table, info + 8)
        var keyBits = OleFile.u32(table, info + 16).toInt()
        if (keyBits == 0) keyBits = 40
        if (flags and 0x04L == 0L || flags and 0x20L != 0L || (algId != 0L && algId != 0x6801L)) {
            throw DocFormatException(Txt.docs.docEncryptionUnsupported)
        }
        if (keyBits < 40 || keyBits > 128 || keyBits % 8 != 0) throw DocFormatException(Txt.docs.encryptedWordCorrupt)

        val v = (info + infoSize).toInt()
        if (v + 4 + 16 + 16 + 4 + 20 > limit) throw DocFormatException(Txt.docs.encryptedWordCorrupt)
        val saltSize = OleFile.u32(table, v)
        if (saltSize != 16L) throw DocFormatException(Txt.docs.encryptedWordCorrupt)
        val salt = table.copyOfRange(v + 4, v + 20)
        val encVerifier = table.copyOfRange(v + 20, v + 36)
        val hashSize = OleFile.u32(table, v + 36)
        if (hashSize != 20L) throw DocFormatException(Txt.docs.encryptedWordCorrupt)
        val encHash = table.copyOfRange(v + 40, v + 60)
        return CryptoApiScheme(salt, keyBits, encVerifier, encHash)
    }

    /** Office 97/2000 RC4 (MD5). */
    private class Rc4Scheme(
        private val salt: ByteArray,
        private val encryptedVerifier: ByteArray,
        private val encryptedVerifierHash: ByteArray,
    ) : Scheme {
        override fun key(password: ByteArray, block: Int): ByteArray {
            val md5 = MessageDigest.getInstance("MD5")
            val h0 = md5.digest(password).copyOf(5)
            val buffer = ByteArray((5 + salt.size) * 16)
            for (r in 0 until 16) {
                h0.copyInto(buffer, r * (5 + salt.size))
                salt.copyInto(buffer, r * (5 + salt.size) + 5)
            }
            val h1 = md5.digest(buffer).copyOf(5)
            md5.update(h1)
            md5.update(le32(block))
            return md5.digest()
        }

        override fun verify(password: ByteArray): Boolean {
            val rc4 = Rc4(key(password, 0))
            val verifier = encryptedVerifier.copyOf().also { rc4.xor(it) }
            val hash = encryptedVerifierHash.copyOf().also { rc4.xor(it) }
            return MessageDigest.isEqual(MessageDigest.getInstance("MD5").digest(verifier), hash)
        }
    }

    /** RC4 CryptoAPI (SHA-1). */
    private class CryptoApiScheme(
        private val salt: ByteArray,
        private val keyBits: Int,
        private val encryptedVerifier: ByteArray,
        private val encryptedVerifierHash: ByteArray,
    ) : Scheme {
        override fun key(password: ByteArray, block: Int): ByteArray {
            val sha1 = MessageDigest.getInstance("SHA-1")
            sha1.update(salt)
            sha1.update(password)
            val h0 = sha1.digest()
            sha1.update(h0)
            sha1.update(le32(block))
            val hfinal = sha1.digest()
            return if (keyBits == 40) hfinal.copyOf(16).also { for (i in 5 until 16) it[i] = 0 } else hfinal.copyOf(keyBits / 8)
        }

        override fun verify(password: ByteArray): Boolean {
            val rc4 = Rc4(key(password, 0))
            val verifier = encryptedVerifier.copyOf().also { rc4.xor(it) }
            val hash = encryptedVerifierHash.copyOf().also { rc4.xor(it) }
            return MessageDigest.isEqual(MessageDigest.getInstance("SHA-1").digest(verifier), hash)
        }
    }

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v shr 8).toByte(), (v shr 16).toByte(), (v shr 24).toByte())

    /** Kendi RC4 gerçeklemesi; her Android sürümünde aynı çalışsın. */
    internal class Rc4(key: ByteArray) {
        private val s = IntArray(256) { it }
        private var i = 0
        private var j = 0

        init {
            var k = 0
            for (n in 0 until 256) {
                k = (k + s[n] + (key[n % key.size].toInt() and 0xFF)) and 0xFF
                val t = s[n]; s[n] = s[k]; s[k] = t
            }
        }

        fun next(): Int {
            i = (i + 1) and 0xFF
            j = (j + s[i]) and 0xFF
            val t = s[i]; s[i] = s[j]; s[j] = t
            return s[(s[i] + s[j]) and 0xFF]
        }

        fun xor(buf: ByteArray) {
            for (n in buf.indices) buf[n] = (buf[n].toInt() xor next()).toByte()
        }
    }
}
