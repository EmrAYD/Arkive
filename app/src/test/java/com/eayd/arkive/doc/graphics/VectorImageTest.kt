package com.eayd.arkive.doc.graphics

import com.eayd.arkive.doc.AwtRenderer
import com.eayd.arkive.doc.TestFonts
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageFormat
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.TextOp
import java.awt.image.BufferedImage
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.BeforeClass
import org.junit.Test

/** sekil.emf ve sekil.wmf, sekil.svg'nin LibreOffice ile dışa aktarılmış halleridir. */
class VectorImageTest {

    companion object {
        @JvmStatic
        @BeforeClass
        fun fonts() = TestFonts.install()
    }

    private fun bytes(name: String): ByteArray =
        requireNotNull(javaClass.getResourceAsStream("/doc/meta/$name")) { "$name yok" }.use { it.readBytes() }

    private fun render(ref: ImageRef, w: Float, h: Float, scale: Float): BufferedImage =
        AwtRenderer.render(Page(w, h, Group(listOf(ImageOp(ref, Box(0f, 0f, w, h))))), scale)

    private fun near(expected: Int, actual: Int, tolerance: Int = 40): Boolean =
        intArrayOf(0, 8, 16).all { s -> abs(((expected shr s) and 0xFF) - ((actual shr s) and 0xFF)) <= tolerance }

    private fun texts(op: Op): List<String> = when (op) {
        is Group -> op.children.flatMap { texts(it) }
        is TextOp -> listOf(op.text)
        else -> emptyList()
    }

    @Test
    fun metafilesBecomeVectorDrawings() {
        for (name in listOf("sekil.emf", "sekil.wmf")) {
            val ref = ImageRef(bytes(name))
            assertEquals(name, if (name.endsWith("emf")) ImageFormat.EMF else ImageFormat.WMF, ref.format)
            val v = assertNotNull(name, ref.vector).let { ref.vector!! }
            assertEquals(name, 4993f / 2347f, v.width / v.height, 0.02f)
            val img = render(ref, 200f, 100f, 1f)
            assertTrue(name, near(0xFF2A7AE2.toInt(), img.getRGB(50, 50)))
            assertTrue(name, near(0xFFFF8800.toInt(), img.getRGB(150, 50)))
            assertTrue(name, near(-1, img.getRGB(100, 20)))
            assertTrue(name, texts(v.content).joinToString("").contains("Merhaba"))
        }
    }

    @Test
    fun svgFeatures() {
        val ref = ImageRef(bytes("ozellik.svg"))
        assertEquals(ImageFormat.SVG, ref.format)
        val v = ref.vector!!
        assertEquals(300f, v.width, 0.01f)
        assertEquals(225f, v.height, 0.01f)
        val img = render(ref, 300f, 225f, 1f)
        val s = 300f / 800f
        fun px(x: Int, y: Int) = img.getRGB((x * s).toInt(), (y * s).toInt())
        assertTrue("sınıf", near(0xFF2A7AE2.toInt(), px(120, 90)))
        assertTrue("yıldız", near(0xFFFFD700.toInt(), px(120, 280)))
        assertTrue("kırpma içi", near(0xFF800080.toInt(), px(620, 120)))
        assertTrue("kırpma dışı", near(-1, px(750, 250)))
        assertTrue("geçiş", near(0xFFFF0000.toInt(), px(255, 25), 70))
        assertTrue("dönüşüm", near(0xFFFF6347.toInt(), px(600, 300), 60))
        assertEquals(listOf("Merhaba ", "Dünya", " ğüşİ"), texts(v.content))
    }

    @Test
    fun brokenFilesAreIgnored() {
        assertEquals(null, ImageRef(ByteArray(40) { 1 }, ImageFormat.EMF).vector)
        assertEquals(null, ImageRef("<svg><path d='M0 0".toByteArray(), ImageFormat.SVG).vector)
        val truncated = bytes("sekil.wmf").copyOf(300)
        ImageRef(truncated).vector
    }
}
