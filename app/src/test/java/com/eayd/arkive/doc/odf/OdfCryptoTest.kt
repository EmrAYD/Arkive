package com.eayd.arkive.doc.odf

import java.security.MessageDigest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OdfCryptoTest {

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

    @Test
    fun pbkdf2MatchesRfc6070() {
        val p = "password".toByteArray()
        val s = "salt".toByteArray()
        assertEquals("0c60c80f961f0e71f3a9b524af6012062fe037a6", hex(OdfCrypto.pbkdf2(p, s, 1, 20)))
        assertEquals("ea6c014dc72d6f8ccd1ed92ace1d41f0d8de8957", hex(OdfCrypto.pbkdf2(p, s, 2, 20)))
        assertEquals("4b007901b765489abead49d926f721d065a429c1", hex(OdfCrypto.pbkdf2(p, s, 4096, 20)))
        assertEquals(
            "3d2eec4fe41c849b80c8d83662c0e44a8b291a964cf2f07038",
            hex(OdfCrypto.pbkdf2("passwordPASSWORDpassword".toByteArray(), "saltSALTsaltSALTsaltSALTsaltSALTsalt".toByteArray(), 4096, 25)),
        )
    }

    @Test
    fun sha1MatchesPlatformDigest() {
        for (len in listOf(0, 1, 55, 56, 63, 64, 65, 200, 1000)) {
            val data = ByteArray(len) { (it * 13 + 7).toByte() }
            val ours = Sha1().apply { update(data, 0, data.size) }.digest()
            assertArrayEquals("uzunluk $len", MessageDigest.getInstance("SHA-1").digest(data), ours)
        }
    }

    @Test
    fun blowfishTablesAndKnownVector() {
        val pi = Blowfish.PI_WORDS
        assertEquals(0x243F6A88, pi[0])
        assertEquals(0x8979FB1B.toInt(), pi[17])
        assertEquals(0xD1310BA6.toInt(), pi[18])
        assertEquals(0x3AC372E6, pi[1041])
        val b = intArrayOf(0, 0)
        Blowfish(ByteArray(8)).encrypt(b)
        assertEquals(0x4EF99745, b[0])
        assertEquals(0x6198DD78, b[1])
        val c = intArrayOf(0x01234567, 0x89ABCDEF.toInt())
        Blowfish(byteArrayOf(0xFE.toByte(), 0xDC.toByte(), 0xBA.toByte(), 0x98.toByte(), 0x76, 0x54, 0x32, 0x10)).encrypt(c)
        assertEquals(0x0ACEAB0F, c[0])
        assertEquals(0xC6A0A28D.toInt(), c[1])
    }

    @Test
    fun blowfishCfbMatchesPlatformCipher() {
        val key = ByteArray(16) { (it * 17 + 3).toByte() }
        val iv = ByteArray(8) { (it * 5 + 1).toByte() }
        val plain = ByteArray(1000) { (it * 7).toByte() }
        val enc = javax.crypto.Cipher.getInstance("Blowfish/CFB/NoPadding").apply {
            init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec(key, "Blowfish"), javax.crypto.spec.IvParameterSpec(iv))
        }.doFinal(plain)
        assertArrayEquals(plain, Blowfish(key).decryptCfb(iv, enc))
    }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(2 * it, 2 * it + 2).toInt(16).toByte() }

    @Test
    fun blake2bMatchesReference() {
        assertEquals(
            "ba80a53f981c4d0d6a2797b69f12f6e94c212f14685ac4b74b12bb6fdbffa2d17d87c5392aab792dc252d5de4533cc9518d38aa8dbf1925ab92386edd4009923",
            hex(Blake2b.hash(64, "abc".toByteArray())),
        )
        assertEquals(
            "786a02f742015903c6c6fd852552d272912f4740e15847618a86e217f71f5419d25e1031afee585313896444934eb04b903a685b1448b755d56f701afe9be2ce",
            hex(Blake2b.hash(64, ByteArray(0))),
        )
        val long = ByteArray(1000) { it.toByte() }
        val split = Blake2b(64).apply { update(long, 0, 300); update(long, 300, 700) }.digest()
        assertArrayEquals(Blake2b.hash(64, long), split)
    }

    @Test
    fun argon2idMatchesRfc9106() {
        val tag = Argon2.hash(
            password = ByteArray(32) { 1 }, salt = ByteArray(16) { 2 }, iterations = 3, memoryKiB = 32, lanes = 4, tagLength = 32,
            secret = ByteArray(8) { 3 }, associated = ByteArray(12) { 4 },
        )
        assertEquals("0d640df58d78766c08c037a34a8b53c9d01ef0452d75b65eb52520e96b01e659", hex(tag))
    }

    @Test
    fun legacyStarOfficeSha1DiffersOnlyForLengths52To55() {
        for (len in 0..130) {
            val data = ByteArray(len) { (it + 1).toByte() }
            val correct = MessageDigest.getInstance("SHA-1").digest(data)
            val legacy = Sha1.legacy(data)
            if (len % 64 in 52..55) assertTrue("uzunluk $len", !correct.contentEquals(legacy)) else assertArrayEquals(correct, legacy)
        }
    }
}
