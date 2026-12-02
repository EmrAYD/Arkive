package com.eayd.arkive.doc.graphics

import com.eayd.arkive.doc.AwtRenderer
import com.eayd.arkive.doc.page.ImageFormat
import javax.imageio.ImageIO
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Dosyalar Pillow (libtiff) ile üretildi; beklenen pikseller Pillow'un çözdüğü PNG'lerdir. */
class TiffTest {

    private fun bytes(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/doc/tiff/$name")) { "$name yok" }.use { it.readBytes() }

    private fun compare(name: String, tolerance: Int = 0) {
        val tif = bytes("$name.tif")
        assertEquals(ImageFormat.TIFF, ImageFormat.sniff(tif))
        val got = Tiff.decode(tif, jpeg = AwtRenderer::jpeg)
        val want = ImageIO.read(bytes("$name.png").inputStream())
        assertEquals(name, want.width, got.width)
        assertEquals(name, want.height, got.height)
        var worst = 0
        for (y in 0 until want.height) for (x in 0 until want.width) {
            val a = want.getRGB(x, y)
            val b = got.pixels[y * got.width + x]
            for (shift in intArrayOf(0, 8, 16, 24)) {
                worst = maxOf(worst, abs(((a shr shift) and 0xFF) - ((b shr shift) and 0xFF)))
            }
        }
        assertTrue("$name en büyük fark $worst", worst <= tolerance)
    }

    @Test
    fun uncompressedAndLossless() {
        for (name in listOf("rgb_none", "rgb_lzw", "rgb_deflate", "rgb_packbits", "rgb_lzw_pred", "rgba_lzw", "gray_lzw", "pal_packbits", "bw_none")) {
            compare(name)
        }
        compare("gray16", tolerance = 1)
        compare("cmyk_none", tolerance = 1)
    }

    @Test
    fun faxCompressions() {
        compare("bw_g4")
        compare("bw_g3")
        compare("bw_rle")
    }

    @Test
    fun jpegStripsUseThePlatformDecoder() {
        compare("rgb_jpeg", tolerance = 12)
    }

    @Test
    fun pagesAndDownscaling() {
        val multi = bytes("multi.tif")
        val pages = Tiff.pages(multi)
        assertEquals(3, pages.size)
        assertEquals(97, pages[0].width)
        assertEquals(213, pages[1].width)
        val second = Tiff.decode(multi, page = 1)
        assertEquals(213 * 77, second.pixels.size)
        val small = Tiff.decode(bytes("rgb_lzw.tif"), maxPixels = 1000)
        assertTrue(small.width * small.height <= 1000)
        assertEquals(33, small.width)
    }
}
