package com.eayd.arkive.doc.html

import com.eayd.arkive.doc.flow.Block
import com.eayd.arkive.doc.flow.FlowDoc
import com.eayd.arkive.doc.flow.PageSetup
import com.eayd.arkive.doc.flow.Paragraph
import com.eayd.arkive.doc.flow.Section
import com.eayd.arkive.doc.flow.SectionStart
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.doc.xml.Xml
import com.eayd.arkive.doc.xml.XmlNode
import com.eayd.arkive.i18n.Txt

/**
 * EPUB e-kitapları: OPF'deki okuma sırasıyla bölümler, bölüm başına yeni sayfa. Sayfa A5 boyutunda, telefonda rahat
 * okunacak kenar boşluklarıyla.
 */
object EpubReader {

    private const val PAGE_W = 419.5f
    private const val PAGE_H = 595.3f
    private const val MARGIN = 36f

    fun read(pkg: OpcPackage): FlowDoc {
        val container = pkg.xml("META-INF/container.xml") ?: throw DocFormatException(Txt.docs.epubUnreadable)
        val opfPath = findRootfile(container) ?: throw DocFormatException(Txt.docs.epubUnreadable)
        val opf = pkg.xml(opfPath) ?: throw DocFormatException(Txt.docs.epubUnreadable)
        val base = OpcPackage.folderOf(opfPath)
        val manifest = HashMap<String, Pair<String, String>>()
        opf.child("manifest")?.let { m ->
            for (item in m.children("item")) {
                val id = item["id"] ?: continue
                val href = item["href"] ?: continue
                manifest[id] = OpcPackage.resolve(base, decode(href)) to item["media-type"].orEmpty()
            }
        }
        val spine = opf.child("spine")?.children("itemref")?.mapNotNull { manifest[it["idref"]]?.first }.orEmpty()
        if (spine.isEmpty()) throw DocFormatException(Txt.docs.epubUnreadable)
        val contentWidth = PAGE_W - 2 * MARGIN
        val blocks = ArrayList<Block>()
        var images = 0
        val imageCache = HashMap<String, ImageRef?>()
        for ((i, path) in spine.withIndex()) {
            val bytes = pkg.bytes(path) ?: continue
            val root = try { Xml.parse(bytes, keepWhitespace = true, html = true) } catch (e: DocFormatException) { HtmlParser.parse(bytes) }
            val folder = OpcPackage.folderOf(path)
            val sheet = CssSheet()
            sheet.add(BASE_CSS)
            collectCss(root, folder, pkg, sheet)
            val flow = HtmlFlow(sheet, contentWidth, { src ->
                val p = OpcPackage.resolve(folder, decode(src.substringBefore('#')))
                imageCache.getOrPut(p) { pkg.bytes(p)?.let { b -> if (b.size > 30 * 1024 * 1024) null else ImageRef(b) } }
            })
            val chapter = flow.convert(root)
            images += flow.images
            if (chapter.isEmpty()) continue
            if (i > 0 && blocks.isNotEmpty()) {
                val first = chapter.first()
                if (first is Paragraph) {
                    blocks.add(Paragraph(first.inlines, first.style.withPageBreak(), first.mark, first.label))
                    blocks.addAll(chapter.drop(1))
                    continue
                }
            }
            blocks.addAll(chapter)
        }
        val setup = PageSetup(PAGE_W, PAGE_H, MARGIN, MARGIN, MARGIN, MARGIN, 18f, 18f)
        return FlowDoc(listOf(Section(setup, blocks, start = SectionStart.NextPage)), format = "epub", imageCount = images)
    }

    private fun decode(href: String): String = try { java.net.URLDecoder.decode(href.replace("+", "%2B"), "UTF-8") } catch (e: Exception) { href }

    private fun findRootfile(container: XmlNode): String? {
        fun walk(n: XmlNode): String? {
            if (n.name.substringAfter(':') == "rootfile") return n["full-path"]
            for (k in n.kids) walk(k)?.let { return it }
            return null
        }
        return walk(container)
    }

    private fun collectCss(n: XmlNode, folder: String, pkg: OpcPackage, sheet: CssSheet) {
        val local = n.name.substringAfter(':').lowercase()
        if (local == "link" && n["rel"]?.contains("stylesheet", true) == true) {
            n["href"]?.let { h -> pkg.bytes(OpcPackage.resolve(folder, h))?.let { sheet.add(String(it, Charsets.UTF_8)) } }
        }
        if (local == "style") sheet.add(n.deepText())
        if (local == "body") return
        for (k in n.kids) collectCss(k, folder, pkg, sheet)
    }

    /** Tarayıcı varsayılanlarına yakın temel biçim. */
    private const val BASE_CSS = "body { font-family: serif; } p { text-align: left; }"
}
