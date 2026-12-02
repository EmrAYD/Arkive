package com.eayd.arkive.doc.flow

import kotlin.math.max
import kotlin.math.min

/**
 * Çerçeveli paragrafları (aynı çerçeve ayarlı ardışık paragraflar) yüzen metin kutusuna çevirir; kutu bir sonraki
 * paragrafa bağlanır. Genişlik verilmemişse en uzun satıra göre ölçülür.
 */
object Frames {

    fun apply(blocks: List<Block>, maxWidth: Float): List<Block> {
        if (blocks.none { it is Paragraph && it.frame != null }) return blocks
        val out = ArrayList<Block>(blocks.size)
        val pending = ArrayList<FloatObject>()
        var i = 0
        while (i < blocks.size) {
            val b = blocks[i]
            val f = (b as? Paragraph)?.frame
            if (f == null) {
                if (b is Paragraph && pending.isNotEmpty()) {
                    out.add(Paragraph(pending.map { AnchorInline(it) } + b.inlines, b.style, b.mark, b.label))
                    pending.clear()
                } else out.add(b)
                i++
                continue
            }
            val group = ArrayList<Block>()
            while (i < blocks.size) {
                val p = blocks[i] as? Paragraph ?: break
                if (p.frame != f) break
                group.add(Paragraph(p.inlines, p.style, p.mark, p.label))
                i++
            }
            pending.add(float(group, f, maxWidth))
        }
        if (pending.isNotEmpty()) {
            val lastIndex = out.indexOfLast { it is Paragraph }
            if (lastIndex >= 0) {
                val p = out[lastIndex] as Paragraph
                out[lastIndex] = Paragraph(p.inlines + pending.map { AnchorInline(it) }, p.style, p.mark, p.label)
            } else {
                for (obj in pending) obj.text?.let { out.addAll(it.blocks) }
            }
        }
        return out
    }

    private fun float(blocks: List<Block>, f: FrameSpec, maxWidth: Float): FloatObject {
        var w = f.width
        if (w <= 0f) {
            for (b in blocks) if (b is Paragraph) {
                w = max(w, ParagraphMeasure.width(b) + b.style.indentLeft + b.style.indentRight + max(0f, b.style.firstLine))
            }
            w = min(max(w, 1f), maxWidth)
        }
        val content = BlockLayout.layout(blocks, w).height
        val h = when {
            f.exactHeight && f.height > 0f -> f.height
            else -> max(content, f.height)
        }
        return FloatObject(
            width = w, height = h, content = null,
            text = TextFrame(blocks, 0f, 0f, 0f, 0f, autoGrow = !f.exactHeight),
            hRel = f.hRel, hAlign = f.hAlign, x = f.x,
            vRel = f.vRel, vAlign = f.vAlign, y = f.y,
            wrap = f.wrap, wrapSide = WrapSide.Both,
            distLeft = f.hSpace, distRight = f.hSpace, distTop = f.vSpace, distBottom = f.vSpace,
        )
    }
}
