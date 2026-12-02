package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.escher.ERecord
import com.eayd.arkive.doc.escher.Escher
import com.eayd.arkive.doc.escher.EscherContext
import com.eayd.arkive.doc.escher.EscherShapes
import com.eayd.arkive.doc.flow.Align
import com.eayd.arkive.doc.flow.PosAlign
import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Box
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.Op

/**
 * .xls sayfa çizimi: MSODRAWING kayıtlarından birleştirilmiş OfficeArt ağacı; her şeklin OBJ (tür, kimlik, işaret)
 * ve TXO (yazı) kayıtları ağaçtaki ClientData / ClientTextbox konumlarıyla eşlenir. Şekiller hücre kesirli
 * bağlantılarla (sütunun 1/1024'ü, satırın 1/256'sı) yerleşir.
 */
internal class XlsDrawing(
    private val r: XlsReader.Reader,
    private val buf: ByteArray,
    objs: List<XlsReader.ObjRec>,
    txos: List<XlsReader.TxoRec>,
    private val notes: List<XlsReader.NoteRec>,
) {
    private val objAt = HashMap<Int, XlsReader.ObjRec>().apply { for (o in objs) putIfAbsent(o.offset, o) }
    private val txoAt = HashMap<Int, XlsReader.TxoRec>().apply { for (t in txos) putIfAbsent(t.offset, t) }

    private val ctx = EscherContext(blip = { r.image(it) }, text = { sp, _, box -> shapeText(sp, box) })

    fun objects(colWidth: (Int) -> Float, rowHeight: (Int) -> Float): List<SheetObject> {
        val dg = Escher.records(buf, 0, buf.size).firstOrNull { it.type == Escher.DG_CONTAINER } ?: return emptyList()
        val patriarch = dg.child(Escher.SPGR_CONTAINER) ?: return emptyList()
        val out = ArrayList<SheetObject>()
        for ((k, shape) in patriarch.children.withIndex()) {
            if (k == 0 && shape.type == Escher.SP_CONTAINER) continue
            val head = when (shape.type) {
                Escher.SP_CONTAINER -> shape
                Escher.SPGR_CONTAINER -> shape.child(Escher.SP_CONTAINER)
                else -> null
            } ?: continue
            val a = head.child(Escher.CLIENT_ANCHOR) ?: continue
            if (a.length < 18) continue
            val c1 = a.u16(2)
            val r1 = a.u16(6)
            val c2 = a.u16(10)
            val r2 = a.u16(14)
            val anchor = Anchor.TwoCell(
                c1, a.i16(4).coerceIn(0, 1024) / 1024f * colWidth(c1), r1, a.i16(8).coerceIn(0, 256) / 256f * rowHeight(r1),
                c2, a.i16(12).coerceIn(0, 1024) / 1024f * colWidth(c2), r2, a.i16(16).coerceIn(0, 256) / 256f * rowHeight(r2),
            )
            val obj = head.child(Escher.CLIENT_DATA)?.let { objAt[it.end] }
            sheetObject(shape, head, obj, anchor)?.let { out.add(it) }
        }
        return out
    }

    private fun sheetObject(shape: ERecord, head: ERecord, obj: XlsReader.ObjRec?, anchor: Anchor.TwoCell): SheetObject? {
        val text = txo(head)
        val runs = text?.let { SheetVml.runsOf(it.text, r.fontAt(0)) }.orEmpty()
        return when (obj?.type) {
            0x19 -> {
                val note = notes.firstOrNull { it.objId == obj.id } ?: return null
                if (!note.shown) return null
                SheetObject(anchor, callout = CellRange.key(note.row, note.col)) { w, h -> SheetVml.note(text?.text, SheetVml.NOTE_FILL, true, w, h) }
            }
            5 -> {
                val range = obj.chart ?: return null
                val chart = XlsChart(r, range)
                SheetObject(anchor) { w, h -> chart.render(w, h) }
            }
            0x0B, 0x0C -> SheetObject(anchor) { w, h -> SheetVml.toggle(obj.type == 0x0C, obj.checked, runs, w, h, hAlign(text), vAlign(text, PosAlign.Center)) }
            7 -> SheetObject(anchor) { w, h -> SheetVml.button(runs, w, h) }
            0x0E -> SheetObject(anchor) { w, h -> SheetVml.text(runs, w, h, hAlign(text), vAlign(text, PosAlign.Top), 2f) }
            0x13 -> SheetObject(anchor) { w, h -> SheetVml.groupBox(runs, w, h) }
            0x0D, 0x12, 0x14 -> SheetObject(anchor) { w, h -> SheetVml.field(obj.type == 0x14, w, h) }
            0x10, 0x11 -> SheetObject(anchor) { w, h -> SheetVml.spinner(obj.type == 0x11 && w > h, w, h) }
            else -> SheetObject(anchor) { w, h -> EscherShapes.draw(shape, Box(0f, 0f, w, h), ctx) }
        }
    }

    private fun txo(sp: ERecord): XlsReader.TxoRec? = sp.child(Escher.CLIENT_TEXTBOX)?.let { txoAt[it.end] }

    private fun hAlign(t: XlsReader.TxoRec?): Align = when (t?.hAlign) {
        2 -> Align.Center
        3 -> Align.Right
        4 -> Align.Justify
        7 -> Align.Distribute
        else -> Align.Left
    }

    private fun vAlign(t: XlsReader.TxoRec?, default: PosAlign): PosAlign = when (t?.vAlign) {
        1 -> PosAlign.Top
        2 -> PosAlign.Center
        3 -> PosAlign.Bottom
        null -> default
        else -> PosAlign.Top
    }

    /** Şeklin metin kutusu (TXO) [box] içine. */
    private fun shapeText(sp: ERecord, box: Box): List<Op> {
        val t = txo(sp) ?: return emptyList()
        val runs = SheetVml.runsOf(t.text, r.fontAt(0))
        if (runs.isEmpty()) return emptyList()
        val ops = SheetVml.text(runs, box.width, box.height, hAlign(t), vAlign(t, PosAlign.Top), 0f)
        return if (ops.isEmpty()) ops else listOf(Group(ops, Affine.translate(box.left, box.top)))
    }
}
