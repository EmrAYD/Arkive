package com.eayd.arkive.doc.drawingml

import com.eayd.arkive.doc.chart.ChartKind
import com.eayd.arkive.doc.chart.ChartPainter
import com.eayd.arkive.doc.chart.ChartReader
import com.eayd.arkive.doc.ooxml.DrawingColor
import com.eayd.arkive.doc.ooxml.OpcPackage
import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.ImageRef
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.xml.XmlNode

/** Grafik ve SmartArt gibi çerçeve içerikleri için çizici; Word, PowerPoint ve Excel ortak kullanır. */
open class GraphicResolver {
    /** Çizilemeyen içerik oldu mu. */
    open var incomplete: Boolean = false

    /** [part] parçasındaki çerçeve verisi ([uri] türünde); çizilemiyorsa null. */
    open fun render(pkg: OpcPackage, part: String, uri: String, data: XmlNode, w: Float, h: Float, theme: Theme): List<Op>? = null

    companion object {
        val NONE = GraphicResolver()
    }
}

/**
 * Office çerçeveleri: SmartArt (hazır çizim parçasından) ve grafikler. [presentation] sunularda grafik alanının
 * varsayılan dolgusu yoktur.
 */
class OfficeGraphics(private val presentation: Boolean = false) : GraphicResolver() {
    override var incomplete: Boolean = false

    override fun render(pkg: OpcPackage, part: String, uri: String, data: XmlNode, w: Float, h: Float, theme: Theme): List<Op>? {
        val ops = when {
            uri.endsWith("/diagram") -> diagram(pkg, part, data, theme)
            uri.endsWith("/chart") -> chart(pkg, part, data, w, h, theme)
            else -> null
        }
        if (ops == null) incomplete = true
        return ops
    }

    /** Grafik parçası (c:chartSpace) ve üzerine çizilmiş şekiller (c:userShapes). */
    private fun chart(pkg: OpcPackage, part: String, data: XmlNode, w: Float, h: Float, theme: Theme): List<Op>? {
        val ref = data.kid("chart") ?: return null
        val path = pkg.target(part, ref["r:id"]) ?: return null
        val root = pkg.xml(path) ?: return null
        val chart = ChartReader.read(root, theme) { id -> pkg.image(path, id) } ?: return null
        if (chart.groups.any { it.kind == ChartKind.Surface }) incomplete = true
        val ops = ArrayList(ChartPainter.render(chart, w, h, presentation))
        val userPath = root.kid("userShapes")?.get("r:id")?.let { pkg.target(path, it) }
        val user = userPath?.let { pkg.xml(it) }
        if (user != null) {
            val host = object : ShapeHost {
                override val theme: Theme = chart.theme
                override fun image(id: String?): ImageRef? = pkg.image(userPath, id)
            }
            for (anchor in user.kids) ops.addAll(ShapeTree.render(anchor, host))
        }
        return ops
    }

    /**
     * SmartArt: PowerPoint/Word'ün kaydettiği hazır çizim (dsp:drawing) şekil ağacı olarak çizilir. Çizim parçası,
     * veri modelinin uzantısındaki ilişki kimliğiyle ya da veriye en yakın diagramDrawing ilişkisiyle bulunur.
     */
    private fun diagram(pkg: OpcPackage, part: String, data: XmlNode, theme: Theme): List<Op>? {
        val relIds = data.kid("relIds") ?: return null
        val dm = pkg.target(part, relIds["r:dm"])
        val model = dm?.let { pkg.xml(it) }
        val extId = model?.kid("extLst")?.kids?.firstNotNullOfOrNull { ext -> ext.kid("dataModelExt")?.get("relId") }
        val drawingPath = extId?.let { pkg.target(part, it) }
            ?: dm?.let { d -> pkg.targetOfType(d, "/diagramDrawing") }
            ?: return null
        val drawing = pkg.xml(drawingPath) ?: return null
        val tree = drawing.kid("spTree") ?: return null
        val labels = labelColors(model, pkg.target(part, relIds["r:cs"])?.let { pkg.xml(it) }, theme)
        val host = object : ShapeHost {
            override val theme: Theme = theme
            override fun image(id: String?): ImageRef? = pkg.image(drawingPath, id)
            override fun shapeTextContext(sp: XmlNode, fontRef: XmlNode?): TextContext =
                TextContext(theme, fontRef, ::image, labelColor = sp["modelId"]?.let { labels[it] })
        }
        return ShapeTree.render(tree, host).ifEmpty { null }
    }

    /**
     * Sunum noktalarının metin rengi: veri modelindeki stil etiketi (presStyleLbl, sırası ve sayısı) renk tanımının
     * txFillClrLst listesinde aranır. Çizim parçasındaki fontRef rengi eski kalabildiği için PowerPoint gibi buna
     * bakılır.
     */
    private fun labelColors(model: XmlNode?, colors: XmlNode?, theme: Theme): Map<String, Int> {
        model ?: return emptyMap()
        colors ?: return emptyMap()
        val lists = HashMap<String, XmlNode>()
        for (lbl in colors.kids) {
            if (lbl.localName != "styleLbl") continue
            val tx = lbl.kid("txFillClrLst") ?: continue
            lbl["name"]?.let { lists[it] = tx }
        }
        if (lists.isEmpty()) return emptyMap()
        val out = HashMap<String, Int>()
        for (pt in model.kid("ptLst")?.kids.orEmpty()) {
            val id = pt["modelId"] ?: continue
            val pr = pt.kid("prSet") ?: continue
            val list = lists[pr["presStyleLbl"] ?: continue] ?: continue
            val colorsIn = list.kids
            if (colorsIn.isEmpty()) continue
            val idx = pr["presStyleIdx"]?.toIntOrNull() ?: 0
            val cnt = pr["presStyleCnt"]?.toIntOrNull() ?: 1
            val pick = when (list["meth"]) {
                "cycle" -> colorsIn[idx.mod(colorsIn.size)]
                "span" -> colorsIn[if (cnt <= 1) 0 else (idx * (colorsIn.size - 1) / (cnt - 1)).coerceIn(0, colorsIn.size - 1)]
                else -> colorsIn[idx.coerceIn(0, colorsIn.size - 1)]
            }
            DrawingColor.parse(pick, theme)?.let { out[id] = it }
        }
        return out
    }
}
