package com.eayd.arkive.doc.flow

import com.eayd.arkive.doc.font.FontFace
import com.eayd.arkive.doc.page.Argb
import com.eayd.arkive.doc.page.Group

/**
 * Akan belge modeli (Word, RTF, ODT, EPUB). Ölçüler nokta (pt), renkler ARGB. Okuyucular stilleri çözerek bu modele
 * çevirir; [Paginator] sayfalara böler.
 */
class FlowDoc(
    val sections: List<Section>,
    val footnotes: Map<String, List<Block>> = emptyMap(),
    val endnotes: Map<String, List<Block>> = emptyMap(),
    /** Tek ve çift sayfalar için ayrı üst/alt bilgi. */
    val evenAndOddHeaders: Boolean = false,
    /** Sayfa arka plan rengi; null ise beyaz. */
    val background: Int? = null,
    val format: String = "",
    /** Gösterilemeyen öğe var (ör. desteklenmeyen gömülü nesne). */
    val incomplete: Boolean = false,
    val imageCount: Int = 0,
) {
    /** Özet ve arama için düz metin: her paragraf bir satır, tablolar hücre hücre. */
    fun plainText(): String {
        val out = StringBuilder()
        fun walk(blocks: List<Block>) {
            for (b in blocks) when (b) {
                is Paragraph -> {
                    for (i in b.inlines) when (i) {
                        is TextInline -> out.append(i.text)
                        is TabInline -> out.append(' ')
                        is BreakInline -> out.append('\n')
                        is FieldInline -> out.append(i.fallback)
                        is AnchorInline -> i.obj.text?.let { walk(it.blocks) }
                        else -> Unit
                    }
                    out.append('\n')
                }
                is Table -> for (row in b.rows) {
                    for (cell in row.cells) if (cell.vMerge != VMerge.Continue) walk(cell.blocks)
                }
            }
        }
        for (s in sections) walk(s.blocks)
        for (n in footnotes.values) walk(n)
        for (n in endnotes.values) walk(n)
        return out.toString()
    }

    fun isBlank(): Boolean = imageCount == 0 && plainText().isBlank()
}

enum class SectionStart { NextPage, Continuous, EvenPage, OddPage, NextColumn }

enum class NumberFormat { Decimal, LowerRoman, UpperRoman, LowerLetter, UpperLetter, NumberInDash }

/** Bölüm: sayfa ayarı, içerik ve üst/alt bilgiler. */
class Section(
    val setup: PageSetup,
    val blocks: List<Block>,
    val headers: HeaderSet = HeaderSet(),
    val footers: HeaderSet = HeaderSet(),
    val titlePage: Boolean = false,
    val start: SectionStart = SectionStart.NextPage,
    val pageNumberStart: Int? = null,
    val pageNumberFormat: NumberFormat = NumberFormat.Decimal,
)

/** Varsayılan, ilk sayfa ve çift sayfa üst (ya da alt) bilgileri; null olanlar bir önceki bölümden devralınır. */
class HeaderSet(
    val default: List<Block>? = null,
    val first: List<Block>? = null,
    val even: List<Block>? = null,
)

class Columns(val count: Int = 1, val space: Float = 36f, val separator: Boolean = false, val widths: FloatArray? = null)

/** Sayfa boyutu ve kenar boşlukları; [header]/[footer] kağıt kenarından üst/alt bilgiye uzaklık. */
class PageSetup(
    val width: Float = 595.3f,
    val height: Float = 841.9f,
    val marginTop: Float = 72f,
    val marginBottom: Float = 72f,
    val marginLeft: Float = 72f,
    val marginRight: Float = 72f,
    val header: Float = 36f,
    val footer: Float = 36f,
    val gutter: Float = 0f,
    val columns: Columns = Columns(),
    val borders: Borders? = null,
    /** Sayfa kenarlığının ölçüldüğü yer: true ise metinden, false ise kağıt kenarından. */
    val bordersFromText: Boolean = false,
) {
    val contentWidth: Float get() = width - marginLeft - marginRight - gutter
}

sealed class Block

enum class Align { Left, Center, Right, Justify, Distribute }

enum class TabAlign { Left, Center, Right, Decimal, Bar, Clear }

/** Sekme durağı; [pos] sütunun sol kenarından uzaklık. */
data class TabStop(val pos: Float, val align: TabAlign = TabAlign.Left, val leader: Char? = null)

enum class LineRule { Auto, Exact, AtLeast }

/**
 * Satır aralığı: [LineRule.Auto]'da [value] katsayı (1 = tek), diğerlerinde nokta. [above] açıksa fazlalık ya da
 * eksiklik satırın üstünden alınır (LibreOffice metin motoru); kapalıysa Word gibi altta kalır.
 */
data class LineSpacing(val rule: LineRule = LineRule.Auto, val value: Float = 1f, val above: Boolean = false)

enum class BorderStyle { Single, Double, Dotted, Dashed, DotDash, Thick, Wave, ThreeD }

data class BorderLine(val width: Float, val color: Int, val style: BorderStyle = BorderStyle.Single, val space: Float = 0f)

class Borders(
    val top: BorderLine? = null,
    val bottom: BorderLine? = null,
    val left: BorderLine? = null,
    val right: BorderLine? = null,
    /** Aynı kenarlıklı ardışık paragraflar arasındaki çizgi. */
    val between: BorderLine? = null,
) {
    val isEmpty: Boolean get() = top == null && bottom == null && left == null && right == null && between == null

    fun sameAs(other: Borders?): Boolean =
        other != null && top == other.top && bottom == other.bottom && left == other.left && right == other.right
}

/** Paragraf biçimi. [firstLine] eksiyse asılı girintidir. */
class ParaStyle(
    val align: Align = Align.Left,
    val indentLeft: Float = 0f,
    val indentRight: Float = 0f,
    val firstLine: Float = 0f,
    val spaceBefore: Float = 0f,
    val spaceAfter: Float = 0f,
    val line: LineSpacing = LineSpacing(),
    val keepNext: Boolean = false,
    val keepLines: Boolean = false,
    val pageBreakBefore: Boolean = false,
    val widowControl: Boolean = true,
    val tabs: List<TabStop> = emptyList(),
    val borders: Borders? = null,
    val shading: Int? = null,
    val contextualSpacing: Boolean = false,
    val styleId: String? = null,
    /** Başlık düzeyi (0 = gövde); EPUB/ODT içindekiler ve özet için. */
    val outline: Int = 0,
    val rtl: Boolean = false,
    /** Varsayılan sekme aralığı. */
    val defaultTab: Float = 36f,
    /** Üst ve alt boşluk "otomatik" (HTML tarzı); tablo hücresinin ilk/son paragrafında yok sayılır. */
    val autoBefore: Boolean = false,
    val autoAfter: Boolean = false,
) {
    fun withPageBreak() = ParaStyle(
        align, indentLeft, indentRight, firstLine, spaceBefore, spaceAfter, line, keepNext, keepLines, true,
        widowControl, tabs, borders, shading, contextualSpacing, styleId, outline, rtl, defaultTab, autoBefore, autoAfter,
    )

    fun withSpacing(before: Float, after: Float) = ParaStyle(
        align, indentLeft, indentRight, firstLine, before, after, line, keepNext, keepLines, pageBreakBefore,
        widowControl, tabs, borders, shading, contextualSpacing, styleId, outline, rtl, defaultTab, autoBefore, autoAfter,
    )
}

enum class Underline { None, Single, Double, Thick, Dotted, Dashed, Wave, Words }

enum class VertAlign { Baseline, Super, Sub }

/** Yazı biçimi; [font] kalınlık ve eğikliği de taşır. */
data class RunStyle(
    val font: FontFace,
    val size: Float = 11f,
    val color: Int = Argb.BLACK,
    val underline: Underline = Underline.None,
    val underlineColor: Int? = null,
    val strike: Boolean = false,
    val doubleStrike: Boolean = false,
    val highlight: Int? = null,
    val vertAlign: VertAlign = VertAlign.Baseline,
    val caps: Boolean = false,
    val smallCaps: Boolean = false,
    /** Harf aralığına eklenen nokta. */
    val spacing: Float = 0f,
    /** Yatay ölçek (1 = %100). */
    val scale: Float = 1f,
    /** Taban çizgisinden yukarı kaydırma (nokta). */
    val raise: Float = 0f,
    val hidden: Boolean = false,
    val link: String? = null,
    /** Taslak gölge ve kabartma etkileri için basit gölge. */
    val shadow: Boolean = false,
    val outline: Boolean = false,
)

/**
 * Paragraf: satır içi öğeler, biçim, liste imi ve paragraf işaretinin yazı biçimi (boş paragraf yüksekliği için).
 * [frame] varsa paragraf metin akışından çıkarılıp konumlu çerçeveye konur (Word framePr).
 */
class Paragraph(
    val inlines: List<Inline>,
    val style: ParaStyle,
    val mark: RunStyle,
    val label: ListLabel? = null,
    val frame: FrameSpec? = null,
) : Block()

/** Konumlu çerçeve (Word framePr): yer, genişlik (0 ise metne göre), yükseklik ve metin kaydırma. */
data class FrameSpec(
    val hRel: HRel,
    val hAlign: PosAlign,
    val x: Float,
    val vRel: VRel,
    val vAlign: PosAlign,
    val y: Float,
    val width: Float,
    val height: Float,
    val exactHeight: Boolean,
    val wrap: Wrap,
    val hSpace: Float,
    val vSpace: Float,
)

enum class LabelSuffix { Tab, Space, Nothing }

/** Liste imi ("1.", "•"); kendi yazı biçimiyle. Resimli madde iminde [image] yazının yerine çizilir. */
class ListLabel(
    val text: String,
    val style: RunStyle,
    val suffix: LabelSuffix = LabelSuffix.Tab,
    val align: Align = Align.Left,
    val image: ObjectInline? = null,
)

sealed class Inline

class TextInline(val text: String, val style: RunStyle) : Inline()

class TabInline(val style: RunStyle) : Inline()

enum class BreakKind { Line, Page, Column }

class BreakInline(val kind: BreakKind, val style: RunStyle) : Inline()

/**
 * Satır içindeki resim ya da çizim; taban çizgisine oturur, [descent] kadarı çizginin altına sarkar. [content]
 * (0,0)-(width,height) içine çizilir.
 */
class ObjectInline(val width: Float, val height: Float, val content: Group, val style: RunStyle, val descent: Float = 0f) : Inline()

enum class FieldKind { Page, NumPages, SectionPages }

/** Sayfa numarası gibi sayfalamada dolan alan; [fallback] belgede kayıtlı son değer. */
class FieldInline(val kind: FieldKind, val style: RunStyle, val fallback: String = "1", val format: NumberFormat? = null) : Inline()

/** Dipnot ya da son not işareti; not içeriği [FlowDoc.footnotes]/[FlowDoc.endnotes] içinde. */
class NoteRefInline(val id: String, val label: String, val style: RunStyle, val endnote: Boolean = false) : Inline()

/** Paragrafa bağlı yüzen nesne (resim, şekil, metin kutusu); metinde yer kaplamaz. */
class AnchorInline(val obj: FloatObject) : Inline()

enum class HRel { Page, Margin, Column, Character, LeftMargin, RightMargin, InsideMargin, OutsideMargin }

enum class VRel { Page, Margin, Paragraph, Line, TopMargin, BottomMargin }

enum class PosAlign { Left, Center, Right, Inside, Outside, Top, Bottom, None }

enum class Wrap { None, Square, Tight, Through, TopBottom }

enum class WrapSide { Both, Left, Right, Largest }

/** Kutudaki metin: iç boşluklar ve dikey hiza. */
class TextFrame(
    val blocks: List<Block>,
    val insetLeft: Float = 7.2f,
    val insetTop: Float = 3.6f,
    val insetRight: Float = 7.2f,
    val insetBottom: Float = 3.6f,
    val vAlign: PosAlign = PosAlign.Top,
    /** Kutu yüksekliği metne göre büyür. */
    val autoGrow: Boolean = false,
    /** Metin döndürmesi (derece): 90 ya da 270 dikey yazı. */
    val rotation: Int = 0,
)

/**
 * Yüzen nesne. Yer: yatayda [hRel]'e göre [hAlign] ya da [x], dikeyde [vRel]'e göre [vAlign] ya da [y].
 * [content] (0,0)-(width,height) kutusuna çizilir; [text] varsa üstüne yerleştirilir.
 */
class FloatObject(
    val width: Float,
    val height: Float,
    val content: Group?,
    val text: TextFrame? = null,
    val hRel: HRel = HRel.Column,
    val hAlign: PosAlign = PosAlign.None,
    val x: Float = 0f,
    val vRel: VRel = VRel.Paragraph,
    val vAlign: PosAlign = PosAlign.None,
    val y: Float = 0f,
    val wrap: Wrap = Wrap.Square,
    val wrapSide: WrapSide = WrapSide.Both,
    val behind: Boolean = false,
    val distLeft: Float = 9f,
    val distRight: Float = 9f,
    val distTop: Float = 0f,
    val distBottom: Float = 0f,
    val z: Long = 0,
    /** Döndürme (derece, saat yönü); yer ölçüsü döndürülmemiş kutuya göredir. */
    val rotation: Float = 0f,
)

enum class VMerge { None, Restart, Continue }

enum class HeightRule { Auto, AtLeast, Exact }

class CellBorders(
    val top: BorderLine? = null,
    val left: BorderLine? = null,
    val bottom: BorderLine? = null,
    val right: BorderLine? = null,
    val diagDown: BorderLine? = null,
    val diagUp: BorderLine? = null,
)

class Cell(
    val blocks: List<Block>,
    val gridSpan: Int = 1,
    val vMerge: VMerge = VMerge.None,
    val shading: Int? = null,
    val borders: CellBorders = CellBorders(),
    val marginLeft: Float = 5.4f,
    val marginTop: Float = 0f,
    val marginRight: Float = 5.4f,
    val marginBottom: Float = 0f,
    val vAlign: PosAlign = PosAlign.Top,
    /** 90 ya da 270: metin dikey. */
    val rotation: Int = 0,
)

class Row(
    val cells: List<Cell>,
    val height: Float = 0f,
    val heightRule: HeightRule = HeightRule.Auto,
    val header: Boolean = false,
    val cantSplit: Boolean = false,
    /** Satırdan önce atlanan ızgara sütunu sayısı (w:gridBefore). */
    val gridBefore: Int = 0,
)

/** Tablo; [grid] sütun genişlikleri. */
class Table(
    val rows: List<Row>,
    val grid: FloatArray,
    val align: Align = Align.Left,
    val indent: Float = 0f,
) : Block()
