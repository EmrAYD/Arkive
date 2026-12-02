package com.eayd.arkive.doc

import com.eayd.arkive.doc.page.Affine
import com.eayd.arkive.doc.page.Group
import com.eayd.arkive.doc.page.ImageOp
import com.eayd.arkive.doc.page.Op
import com.eayd.arkive.doc.page.Page
import com.eayd.arkive.doc.page.TextOp

/** Sayfadaki yazı: sayfa koordinatlarında sol, sağ ve taban çizgisi. */
class PlacedText(val text: String, val left: Float, val right: Float, val baseline: Float, val op: TextOp) {
    val center: Float get() = (left + right) / 2f
}

/** Testlerde sayfa içeriğini dolaşma yardımcıları. */
object DocTestPages {

    fun texts(page: Page): List<PlacedText> {
        val out = ArrayList<PlacedText>()
        walk(page.content, Affine()) { op, t ->
            if (op is TextOp) {
                out.add(PlacedText(op.text, t.mapX(op.x, op.y), t.mapX(op.x + op.width, op.y), t.mapY(op.x, op.y), op))
            }
        }
        return out
    }

    fun images(page: Page): List<ImageOp> {
        val out = ArrayList<ImageOp>()
        walk(page.content, Affine()) { op, _ -> if (op is ImageOp) out.add(op) }
        return out
    }

    fun allText(pages: List<Page>): String = pages.joinToString("\n") { p -> texts(p).joinToString(" ") { it.text } }

    /** [prefix] ile başlayan ilk yazı ve sayfa numarası. */
    fun find(pages: List<Page>, prefix: String): Pair<Int, PlacedText>? {
        for ((i, p) in pages.withIndex()) {
            texts(p).firstOrNull { it.text.startsWith(prefix) }?.let { return i to it }
        }
        return null
    }

    private fun walk(op: Op, t: Affine, visit: (Op, Affine) -> Unit) {
        if (op is Group) {
            val inner = op.transform?.let { m -> combine(t, m) } ?: t
            for (c in op.children) walk(c, inner, visit)
        } else visit(op, t)
    }

    /** Önce [m], sonra [t]. */
    private fun combine(t: Affine, m: Affine): Affine = Affine(
        a = t.a * m.a + t.c * m.b,
        b = t.b * m.a + t.d * m.b,
        c = t.a * m.c + t.c * m.d,
        d = t.b * m.c + t.d * m.d,
        e = t.a * m.e + t.c * m.f + t.e,
        f = t.b * m.e + t.d * m.f + t.f,
    )
}
