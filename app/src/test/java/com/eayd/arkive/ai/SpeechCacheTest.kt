package com.eayd.arkive.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class SpeechCacheTest {

    @Test
    fun `ayni metin ayni dosyaya duser`() {
        val name = SpeechCache.name("Bu belge bir duyurudur.")
        assertEquals(name, SpeechCache.name("Bu belge bir duyurudur."))
        assertNotEquals(name, SpeechCache.name("Bu belge bir rapordur."))
        assertTrue(name.matches(Regex("[0-9a-f]{64}\\.wav")))
    }

    @Test
    fun `tohum ve wav`() {
        assertEquals(SpeechCache.seed("Merhaba."), SpeechCache.seed("Merhaba."))
        assertTrue(SpeechCache.seed("Merhaba.") >= 0)
        val wav = SpeechCache.wav(floatArrayOf(0f, 0.5f, -1f, 2f), 48_000)
        assertEquals(44 + 8, wav.size)
        assertEquals("RIFF", String(wav, 0, 4, Charsets.US_ASCII))
        assertEquals("WAVE", String(wav, 8, 4, Charsets.US_ASCII))
        fun short(at: Int) = ((wav[at + 1].toInt() shl 8) or (wav[at].toInt() and 0xff)).toShort().toInt()
        fun int(at: Int) = (0..3).sumOf { (wav[at + it].toInt() and 0xff) shl (8 * it) }
        assertEquals(48_000, int(24))
        assertEquals(8, int(40))
        assertEquals(listOf(0, 16384, -32767, 32767), (0..3).map { short(44 + 2 * it) })
    }

    @Test
    fun `sinir asilinca en eski sesler silinir`() {
        val dir = Files.createTempDirectory("dogal-ses").toFile()
        try {
            val files = (1..5).map { i ->
                File(dir, "$i.wav").apply {
                    writeBytes(ByteArray(100))
                    setLastModified(1_000_000L * i)
                }
            }
            File(dir, "yarim.tmp").writeBytes(ByteArray(500))
            SpeechCache.prune(dir, maxBytes = 300)
            assertFalse(files[0].exists())
            assertFalse(files[1].exists())
            assertTrue(files.drop(2).all { it.exists() })
            assertTrue(File(dir, "yarim.tmp").exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
