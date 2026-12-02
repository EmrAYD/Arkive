package com.eayd.arkive.doc.chart

import com.eayd.arkive.doc.ooxml.Theme
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.ShapeOp
import com.eayd.arkive.doc.page.SolidFill
import com.eayd.arkive.doc.page.TextOp
import com.eayd.arkive.doc.xml.Xml
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartTest {

    private val ns = """xmlns:c="http://schemas.openxmlformats.org/drawingml/2006/chart" xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main""""

    private fun chart(plot: String, extra: String = ""): Chart {
        val xml = """<?xml version="1.0"?><c:chartSpace $ns><c:chart>$extra<c:plotArea><c:layout/>$plot</c:plotArea><c:legend><c:legendPos val="b"/></c:legend></c:chart></c:chartSpace>"""
        return ChartReader.read(Xml.parse(xml.toByteArray()), Theme.OFFICE)!!
    }

    private fun ser(idx: Int, name: String, values: List<Double>, extra: String = ""): String {
        val cats = listOf("Pzt", "Sal", "Çar")
        return """<c:ser><c:idx val="$idx"/><c:order val="$idx"/><c:tx><c:strRef><c:strCache><c:ptCount val="1"/><c:pt idx="0"><c:v>$name</c:v></c:pt></c:strCache></c:strRef></c:tx>$extra
            <c:cat><c:strRef><c:strCache><c:ptCount val="3"/>${cats.mapIndexed { i, c -> """<c:pt idx="$i"><c:v>$c</c:v></c:pt>""" }.joinToString("")}</c:strCache></c:strRef></c:cat>
            <c:val><c:numRef><c:numCache><c:formatCode>0.0</c:formatCode><c:ptCount val="3"/>${values.mapIndexed { i, v -> """<c:pt idx="$i"><c:v>$v</c:v></c:pt>""" }.joinToString("")}</c:numCache></c:numRef></c:val></c:ser>"""
    }

    private fun ops(c: Chart): List<Op> {
        val out = ArrayList<Op>()
        fun walk(op: Op) { if (op is Group) op.children.forEach { walk(it) } else out.add(op) }
        ChartPainter.render(c, 400f, 300f, presentation = false).forEach { walk(it) }
        return out
    }

    private fun texts(c: Chart): List<String> = ops(c).filterIsInstance<TextOp>().map { it.text }

    @Test
    fun readsBarChartWithAxes() {
        val c = chart(
            """<c:barChart><c:barDir val="col"/><c:grouping val="clustered"/><c:varyColors val="0"/>${ser(0, "Gelir", listOf(10.0, 20.0, 30.0))}${ser(1, "Gider", listOf(5.0, 15.0, 12.5))}
               <c:dLbls><c:showVal val="1"/></c:dLbls><c:gapWidth val="100"/><c:axId val="1"/><c:axId val="2"/></c:barChart>
               <c:catAx><c:axId val="1"/><c:axPos val="b"/><c:crossAx val="2"/></c:catAx>
               <c:valAx><c:axId val="2"/><c:axPos val="l"/><c:majorGridlines/><c:numFmt formatCode="General" sourceLinked="1"/><c:crossAx val="1"/><c:crossBetween val="between"/></c:valAx>""",
            """<c:title><c:tx><c:rich><a:bodyPr/><a:p><a:r><a:t>Haftalık</a:t></a:r></a:p></c:rich></c:tx></c:title><c:autoTitleDeleted val="0"/>""",
        )
        val g = c.groups.single()
        assertEquals(ChartKind.Bar, g.kind)
        assertEquals(2, g.series.size)
        assertEquals(100f, g.gapWidth)
        assertEquals("Gider", g.series[1].name)
        assertEquals(listOf("Pzt", "Sal", "Çar"), g.series[0].categories)
        assertEquals(12.5, g.series[1].values[2], 0.0)
        val t = texts(c)
        for (s in listOf("Haftalık", "Pzt", "Sal", "Çar", "Gelir", "Gider", "30,0", "12,5", "0,0", "35,0")) assertTrue("$s: $t", t.contains(s))
        val accent1 = Theme.OFFICE.color("accent1")
        assertEquals(4, ops(c).count { it is ShapeOp && (it.fill as? SolidFill)?.color == accent1 })
    }

    @Test
    fun pieUsesPointColorsAndPercentLabels() {
        val c = chart(
            """<c:pieChart><c:varyColors val="1"/>${ser(0, "Pay", listOf(1.0, 1.0, 2.0))}<c:dLbls><c:showPercent val="1"/></c:dLbls><c:firstSliceAng val="0"/></c:pieChart>""",
        )
        val t = texts(c)
        assertTrue(t.toString(), t.containsAll(listOf("25%", "50%", "Pzt", "Sal", "Çar")))
        val colors = ops(c).filterIsInstance<ShapeOp>().mapNotNull { (it.fill as? SolidFill)?.color }.toSet()
        for (k in 1..3) assertTrue(colors.contains(Theme.OFFICE.color("accent$k")))
    }

    @Test
    fun lineScatterAndAutoTitle() {
        val line = chart(
            """<c:lineChart><c:grouping val="standard"/>${ser(0, "Sıcaklık", listOf(3.0, Double.NaN, 9.0))}<c:marker val="1"/><c:axId val="1"/><c:axId val="2"/></c:lineChart>
               <c:catAx><c:axId val="1"/><c:axPos val="b"/><c:crossAx val="2"/></c:catAx><c:valAx><c:axId val="2"/><c:axPos val="l"/><c:crossAx val="1"/></c:valAx>""",
            """<c:autoTitleDeleted val="0"/>""",
        )
        assertEquals("Sıcaklık", line.autoTitle)
        assertTrue(texts(line).contains("Sıcaklık"))
        assertTrue(line.groups.single().series.single().values[1].isNaN())
        val scatter = chart(
            """<c:scatterChart><c:scatterStyle val="lineMarker"/><c:ser><c:idx val="0"/><c:order val="0"/>
               <c:xVal><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>1</c:v></c:pt><c:pt idx="1"><c:v>4</c:v></c:pt></c:numLit></c:xVal>
               <c:yVal><c:numLit><c:ptCount val="2"/><c:pt idx="0"><c:v>2</c:v></c:pt><c:pt idx="1"><c:v>8</c:v></c:pt></c:numLit></c:yVal></c:ser>
               <c:axId val="1"/><c:axId val="2"/></c:scatterChart>
               <c:valAx><c:axId val="1"/><c:axPos val="b"/><c:crossAx val="2"/></c:valAx><c:valAx><c:axId val="2"/><c:axPos val="l"/><c:crossAx val="1"/></c:valAx>""",
        )
        val s = scatter.groups.single().series.single()
        assertNotNull(s.categoryNumbers)
        assertEquals(4.0, s.categoryNumbers!![1], 0.0)
        assertTrue(texts(scatter).containsAll(listOf("0", "4", "8")))
    }
}
