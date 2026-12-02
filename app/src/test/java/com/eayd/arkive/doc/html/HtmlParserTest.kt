package com.eayd.arkive.doc.html

import com.eayd.arkive.doc.xml.XmlNode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HtmlParserTest {

    private fun find(n: XmlNode, name: String): XmlNode? {
        if (n.name == name) return n
        for (k in n.kids) find(k, name)?.let { return it }
        return null
    }

    private fun all(n: XmlNode, name: String, out: MutableList<XmlNode> = ArrayList()): List<XmlNode> {
        if (n.name == name) out.add(n)
        for (k in n.kids) all(k, name, out)
        return out
    }

    @Test
    fun unclosedParagraphsAndListItemsCloseThemselves() {
        val root = HtmlParser.parse("<body><p>bir<p>iki<ul><li>a<li>b</ul><p>üç</body>")
        val body = find(root, "body")!!
        assertEquals(listOf("p", "p", "ul", "p"), body.kids.map { it.name })
        assertEquals(2, all(root, "li").size)
        assertEquals("b", all(root, "li")[1].deepText())
    }

    @Test
    fun tableCellsAndRowsCloseImplicitly() {
        val root = HtmlParser.parse("<table><tr><td>1<td>2<tr><td>3</table><p>sonra")
        val rows = all(root, "tr")
        assertEquals(2, rows.size)
        assertEquals(listOf("1", "2"), rows[0].kids.map { it.deepText() })
        assertEquals("sonra", find(root, "p")!!.deepText())
    }

    @Test
    fun voidTagsAttributesAndEntities() {
        val root = HtmlParser.parse("<p class=MsoNormal align=\"center\" data-x='1'>A&nbsp;B &amp; C&#252;&#x15f;<br>D &copy &unknown;</p>")
        val p = find(root, "p")!!
        assertEquals("MsoNormal", p["class"])
        assertEquals("center", p["align"])
        assertEquals("1", p["data-x"])
        assertEquals(listOf("br"), p.kids.map { it.name })
        assertEquals("A B & Cüş" + "D © &unknown;", p.deepText())
    }

    @Test
    fun officeMarkupIsHiddenButDownlevelContentStays() {
        val html = """
            <html><head><!--[if gte mso 9]><xml><w:WordDocument>gizli</w:WordDocument></xml><![endif]-->
            <style><!-- p.MsoNormal { margin: 0 } --></style></head>
            <body><p><![if !supportLists]><span>·</span><![endif]>Madde<o:p></o:p></p></body></html>
        """.trimIndent()
        val root = HtmlParser.parse(html)
        val body = find(root, "body")!!
        assertEquals("·Madde", body.deepText().trim())
        assertTrue(find(root, "o-p") != null)
        assertNull(find(root, "o:p"))
        assertTrue("p.MsoNormal" in find(root, "style")!!.deepText())
    }

    @Test
    fun scriptContentIsRawText() {
        val root = HtmlParser.parse("<script>if (a < b && c > d) { x = '<p>' }</script><p>metin</p>")
        assertEquals("if (a < b && c > d) { x = '<p>' }", find(root, "script")!!.deepText())
        assertEquals(1, all(root, "p").size)
    }

    @Test
    fun charsetDetection() {
        val tr = "Çağrı ışık"
        val declared = "<meta charset=windows-1254><p>$tr</p>".toByteArray(charset("windows-1254"))
        assertTrue(tr in HtmlParser.decode(declared))
        assertTrue(tr in HtmlParser.decode("<p>$tr</p>".toByteArray(Charsets.UTF_8)))
        assertTrue("undeclared legacy text falls back to Turkish Windows", tr in HtmlParser.decode("<p>$tr</p>".toByteArray(charset("windows-1254"))))
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + "<p>$tr</p>".toByteArray(Charsets.UTF_8)
        assertEquals("<p>$tr</p>", HtmlParser.decode(bom))
    }

    @Test
    fun deepNestingIsCapped() {
        val html = "<div>".repeat(5000) + "derin" + "</div>".repeat(5000)
        val root = HtmlParser.parse(html)
        assertEquals("derin", root.deepText())
    }

    @Test
    fun cssPageRuleAndAtRulesWithoutBlocks() {
        val sheet = CssSheet()
        sheet.add("@charset \"utf-8\"; @import url(x.css); p { color: red } @page WordSection1 { size: 595.3pt 841.9pt; margin: 70.85pt 56pt }")
        assertEquals(1, sheet.rules.size)
        assertEquals("595.3pt 841.9pt", sheet.page["size"])
        val setup = HtmlReader.pageSetup(sheet.page)
        assertEquals(595.3f, setup.width, 0.01f)
        assertEquals(70.85f, setup.marginTop, 0.01f)
        assertEquals(56f, setup.marginLeft, 0.01f)
    }
}
