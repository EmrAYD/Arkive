package com.eayd.arkive.doc.view

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PageGeometryTest {

    private fun a4(pages: Int) = PageGeometry(FloatArray(pages) { 595f }, FloatArray(pages) { 842f }, PageViewMode.Document, 2.75f)

    @Test
    fun documentsFitTheWidthAndStackPages() {
        val g = a4(10)
        g.setViewport(1080, 2200)
        val pad = 8f * 2.75f
        assertEquals((1080 - 2 * pad) / 595f, g.scale, 1e-4f)
        assertEquals(g.fitScale, g.minScale, 0f)
        assertEquals(0f, g.offsetY, 0f)
        assertEquals(0, g.currentPage())
        assertTrue(g.pageTop(1) > g.pageTop(0) + 842f)
        assertEquals(0..1, g.pagesBetween(g.visibleTop, g.visibleBottom))
    }

    @Test
    fun panningStopsAtTheEdges() {
        val g = a4(3)
        g.setViewport(1080, 2200)
        assertTrue(!g.panBy(500f, 0f))
        assertTrue(!g.panBy(0f, 500f))
        assertTrue(g.panBy(0f, -1_000_000f))
        assertEquals(2, g.currentPage())
        val bottom = g.offsetY
        assertTrue(!g.panBy(0f, -100f))
        assertEquals(bottom, g.offsetY, 0f)
    }

    @Test
    fun zoomKeepsTheFocusPointAndLimits() {
        val g = a4(2)
        g.setViewport(1080, 2200)
        val before = g.offsetY + 1100f / g.scale
        g.zoomTo(g.scale * 2f, 540f, 1100f)
        val after = g.offsetY + 1100f / g.scale
        assertEquals(before, after, 0.01f)
        g.zoomTo(1000f, 0f, 0f)
        assertEquals(g.maxScale, g.scale, 0f)
        g.zoomTo(0.001f, 0f, 0f)
        assertEquals(g.minScale, g.scale, 0f)
        assertEquals(g.minScale * 2.5f, g.doubleTapTarget(), 1e-4f)
    }

    @Test
    fun tilesCoverTheViewportWithoutGaps() {
        val g = a4(4)
        g.setViewport(1080, 2200)
        g.zoomTo(g.scale * 3f, 300f, 700f)
        val level = g.levelFor()
        assertEquals(2, level)
        val wanted = g.wantedTiles()
        assertTrue(wanted.first().level == level)
        assertTrue(wanted.any { it.level == 0 })
        val visible = wanted.filter { it.level == level && it.page == g.currentPage() }
        val right = HashMap<Pair<Int, Int>, Int>()
        for (k in visible) {
            val (w, h) = g.tileSize(k)
            assertTrue(w in 1..512 && h in 1..512)
            val r = g.tileOnScreen(k, w, h)
            right[k.x to k.y] = r[2]
        }
        for (k in visible) {
            val leftNeighbour = right[(k.x - 1) to k.y] ?: continue
            val (w, h) = g.tileSize(k)
            assertEquals(leftNeighbour, g.tileOnScreen(k, w, h)[0])
        }
    }

    @Test
    fun imagesAreCenteredAndSheetsStartReadable() {
        val img = PageGeometry(floatArrayOf(4000f), floatArrayOf(3000f), PageViewMode.Image, 2.75f)
        img.setViewport(1080, 2200)
        assertEquals(1080f / 4000f, img.scale, 1e-5f)
        assertTrue(img.offsetY < 0f)
        val sheet = PageGeometry(floatArrayOf(5000f), floatArrayOf(800f), PageViewMode.Sheet, 2.75f)
        sheet.setViewport(1080, 2200)
        assertEquals(2.75f, sheet.scale, 1e-5f)
        assertTrue(sheet.minScale < sheet.scale)
    }

    @Test
    fun narrowSheetsStayLeftAlignedAtNaturalSize() {
        val sheet = PageGeometry(floatArrayOf(200f, 120f), floatArrayOf(300f, 300f), PageViewMode.Sheet, 2.75f)
        sheet.setViewport(1080, 2200)
        assertEquals(2.75f, sheet.scale, 1e-5f)
        assertEquals(0f, sheet.offsetX, 1e-5f)
        assertEquals(0f, sheet.pageLeft(0), 1e-5f)
        assertEquals(0f, sheet.pageLeft(1), 1e-5f)
        assertEquals(300f, sheet.pageTop(1), 1e-5f)
        sheet.zoomTo(sheet.minScale, 540f, 1100f)
        assertEquals(0f, sheet.offsetX, 1e-5f)
    }

    @Test
    fun rotationKeepsThePlace() {
        val g = a4(5)
        g.setViewport(1080, 2200)
        g.panBy(0f, -5000f)
        val page = g.currentPage()
        g.setViewport(2200, 1080)
        assertEquals(page, g.currentPage())
    }
}
