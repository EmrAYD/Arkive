package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.xml.parseDoubleOrNull
import java.time.LocalDate
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Küçük formül hesaplayıcı: koşullu biçim kuralları ve kayıtlı sonucu olmayan hücreler için. İşleçler, hücre ve
 * aralık başvuruları (göreli ve mutlak, başka sayfa), sık kullanılan işlevler. Bilinmeyen işlev #NAME? verir.
 */
internal class Formula private constructor(private val root: Node) {

    /** Hesaplama bağlamı: [dr]/[dc] göreli başvuruların kayması, [r]/[c] formülün hesaplandığı hücre. */
    class Context(val book: Workbook, val sheet: Sheet, val r: Int, val c: Int, val dr: Int, val dc: Int, val depth: Int = 0)

    fun eval(ctx: Context): Any? = try {
        scalar(root.eval(ctx), ctx)
    } catch (e: StackOverflowError) {
        CellError("#NUM!")
    } catch (e: RuntimeException) {
        CellError("#VALUE!")
    }

    /** Aralık: hesaplanan değerleri satır satır verir. */
    class Area(val sheet: Sheet, val range: CellRange, val ctx: Context) {
        fun values(): Sequence<Any?> = sequence {
            for (row in sheet.rows) {
                if (row.index < range.r1) continue
                if (row.index > range.r2) break
                for (cell in row.cells) {
                    if (cell.col < range.c1) continue
                    if (cell.col > range.c2) break
                    yield(value(sheet, cell, row.index, ctx))
                }
            }
        }

        fun at(r: Int, c: Int): Any? {
            val cell = sheet.cell(r, c) ?: return null
            return value(sheet, cell, r, ctx)
        }
    }

    private abstract class Node {
        abstract fun eval(ctx: Context): Any?
    }

    private class Const(val v: Any?) : Node() {
        override fun eval(ctx: Context): Any? = v
    }

    private class Ref(val sheet: String?, val r1: Int, val c1: Int, val absR1: Boolean, val absC1: Boolean, val r2: Int, val c2: Int, val absR2: Boolean, val absC2: Boolean, val area: Boolean) : Node() {
        override fun eval(ctx: Context): Any? {
            val sh = if (sheet == null) ctx.sheet else ctx.book.sheets.firstOrNull { it.name.equals(sheet, ignoreCase = true) } ?: return CellError("#REF!")
            fun rr(v: Int, abs: Boolean) = if (abs || v < 0) v else v + ctx.dr
            fun cc(v: Int, abs: Boolean) = if (abs || v < 0) v else v + ctx.dc
            val a1 = rr(r1, absR1)
            val b1 = cc(c1, absC1)
            if (!area) {
                if (a1 < 0 || b1 < 0) return CellError("#REF!")
                return Area(sh, CellRange(a1, b1, a1, b1), ctx)
            }
            val a2 = rr(r2, absR2)
            val b2 = cc(c2, absC2)
            val range = CellRange(
                if (a1 < 0) 0 else minOf(a1, a2), if (b1 < 0) 0 else minOf(b1, b2),
                if (a1 < 0) SheetLayout.MAX_ROWS - 1 else maxOf(a1, a2), if (b1 < 0) SheetLayout.MAX_COLS - 1 else maxOf(b1, b2),
            )
            return Area(sh, range, ctx)
        }
    }

    private class Unary(val op: Char, val a: Node) : Node() {
        override fun eval(ctx: Context): Any? {
            val v = scalar(a.eval(ctx), ctx)
            if (v is CellError) return v
            val n = num(v) ?: return CellError("#VALUE!")
            return when (op) { '-' -> -n; '%' -> n / 100; else -> n }
        }
    }

    private class Binary(val op: String, val a: Node, val b: Node) : Node() {
        override fun eval(ctx: Context): Any? {
            val x = scalar(a.eval(ctx), ctx)
            val y = scalar(b.eval(ctx), ctx)
            if (x is CellError) return x
            if (y is CellError) return y
            return when (op) {
                "&" -> text(x) + text(y)
                "=", "<>", "<", ">", "<=", ">=" -> {
                    val c = compare(x, y)
                    when (op) { "=" -> c == 0; "<>" -> c != 0; "<" -> c < 0; ">" -> c > 0; "<=" -> c <= 0; else -> c >= 0 }
                }
                else -> {
                    val p = num(x) ?: return CellError("#VALUE!")
                    val q = num(y) ?: return CellError("#VALUE!")
                    when (op) {
                        "+" -> p + q
                        "-" -> p - q
                        "*" -> p * q
                        "/" -> if (q == 0.0) CellError("#DIV/0!") else p / q
                        "^" -> p.pow(q)
                        else -> CellError("#VALUE!")
                    }
                }
            }
        }
    }

    private class Call(val name: String, val args: List<Node>) : Node() {
        override fun eval(ctx: Context): Any? = Functions.call(name, args.map { Lazy(it, ctx) }, ctx)
    }

    /** İşleve giden bağımsız değişken: gerektiğinde hesaplanır (IF'in kullanılmayan dalı hesaplanmasın). */
    class Lazy internal constructor(private val node: Any, private val ctx: Context) {
        val raw: Any? by lazy(LazyThreadSafetyMode.NONE) { (node as Node).eval(ctx) }
        val value: Any? get() = scalar(raw, ctx)

        /** Aralıksa tüm değerleri, değilse tek değeri. */
        fun flat(): Sequence<Any?> = (raw as? Area)?.values() ?: sequenceOf(value)
    }

    companion object {
        private val cache = HashMap<String, Formula?>()

        /** Formülü çözer; çözülemezse null. Sonuç saklanır. */
        fun parse(text: String): Formula? = synchronized(cache) {
            cache.getOrPut(text) {
                try {
                    Parser(text.trim().removePrefix("=")).parse()?.let { Formula(it) }
                } catch (e: RuntimeException) {
                    null
                }
            }
        }

        /** Hücrenin değeri: kayıtlıysa o, yoksa formülü (en çok 8 düzey derinliğe kadar) hesaplanır. */
        fun value(sheet: Sheet, cell: Cell, r: Int, ctx: Context): Any? {
            val v = cell.value
            if (v != null) return if (v is RichText) v.text else v
            val f = cell.formula ?: return null
            if (ctx.depth > 8) return CellError("#VALUE!")
            return parse(f)?.eval(Context(ctx.book, sheet, r, cell.col, 0, 0, ctx.depth + 1))
        }

        fun scalar(v: Any?, ctx: Context): Any? = when (v) {
            is Area -> if (v.range.single) v.at(v.range.r1, v.range.c1)
            else if (v.range.c1 == v.range.c2 && ctx.r in v.range.r1..v.range.r2) v.at(ctx.r, v.range.c1)
            else if (v.range.r1 == v.range.r2 && ctx.c in v.range.c1..v.range.c2) v.at(v.range.r1, ctx.c)
            else CellError("#VALUE!")
            else -> v
        }

        fun num(v: Any?): Double? = when (v) {
            null -> 0.0
            is Double -> v
            is Boolean -> if (v) 1.0 else 0.0
            is String -> v.trim().replace(',', '.').parseDoubleOrNull()
            else -> null
        }

        fun text(v: Any?): String = when (v) {
            null -> ""
            is Double -> NumberFormat.general(v)
            is Boolean -> if (v) "TRUE" else "FALSE"
            else -> v.toString()
        }

        fun truthy(v: Any?): Boolean = when (v) {
            is Boolean -> v
            is Double -> v != 0.0
            is String -> v.equals("TRUE", ignoreCase = true)
            else -> false
        }

        /** Excel karşılaştırması: sayı < yazı < mantıksal; yazılar büyük/küçük harf duyarsız; boş 0 ya da "" gibi. */
        fun compare(x: Any?, y: Any?): Int {
            fun rank(v: Any?) = when (v) { is Double -> 0; is String -> 1; is Boolean -> 2; else -> 0 }
            val a = x ?: if (y is String) "" else if (y is Boolean) false else 0.0
            val b = y ?: if (a is String) "" else if (a is Boolean) false else 0.0
            if (a is RichText || b is RichText) return compare(a.toString(), b.toString())
            val ra = rank(a)
            val rb = rank(b)
            if (ra != rb) return ra.compareTo(rb)
            return when (a) {
                is Double -> a.compareTo(b as Double)
                is String -> a.lowercase().compareTo((b as String).lowercase())
                is Boolean -> a.compareTo(b as Boolean)
                else -> 0
            }
        }
    }

    /** Excel formül sözdizimi (A1 başvurulu). */
    private class Parser(val s: String) {
        var i = 0

        fun parse(): Node? {
            val n = compareExpr()
            skip()
            return if (i == s.length) n else null
        }

        fun skip() { while (i < s.length && s[i].isWhitespace()) i++ }

        fun peek(t: String): Boolean { skip(); return s.startsWith(t, i) }

        fun eat(t: String): Boolean { if (peek(t)) { i += t.length; return true }; return false }

        fun compareExpr(): Node {
            var a = concat()
            while (true) {
                val op = listOf("<=", ">=", "<>", "=", "<", ">").firstOrNull { peek(it) } ?: return a
                i += op.length
                a = Binary(op, a, concat())
            }
        }

        fun concat(): Node {
            var a = additive()
            while (eat("&")) a = Binary("&", a, additive())
            return a
        }

        fun additive(): Node {
            var a = term()
            while (true) {
                a = when {
                    eat("+") -> Binary("+", a, term())
                    eat("-") -> Binary("-", a, term())
                    else -> return a
                }
            }
        }

        fun term(): Node {
            var a = power()
            while (true) {
                a = when {
                    eat("*") -> Binary("*", a, power())
                    eat("/") -> Binary("/", a, power())
                    else -> return a
                }
            }
        }

        fun power(): Node {
            var a = unary()
            while (eat("^")) a = Binary("^", a, unary())
            return a
        }

        fun unary(): Node {
            if (eat("-")) return Unary('-', unary())
            if (eat("+")) return unary()
            var a = primary()
            while (eat("%")) a = Unary('%', a)
            return a
        }

        fun primary(): Node {
            skip()
            if (i >= s.length) throw IllegalArgumentException()
            val ch = s[i]
            if (ch == '(') {
                i++
                val n = compareExpr()
                if (!eat(")")) throw IllegalArgumentException()
                return n
            }
            if (ch == '"') {
                val sb = StringBuilder()
                i++
                while (i < s.length) {
                    if (s[i] == '"') {
                        if (i + 1 < s.length && s[i + 1] == '"') { sb.append('"'); i += 2; continue }
                        i++
                        return Const(sb.toString())
                    }
                    sb.append(s[i++])
                }
                throw IllegalArgumentException()
            }
            if (ch == '#') {
                val m = Regex("#(NULL!|DIV/0!|VALUE!|REF!|NAME\\?|NUM!|N/A)").find(s, i)?.takeIf { it.range.first == i } ?: throw IllegalArgumentException()
                i = m.range.last + 1
                return Const(CellError(m.value))
            }
            if (ch.isDigit() || ch == '.') {
                val m = Regex("""\d*\.?\d+(?:[eE][+-]?\d+)?""").find(s, i)!!
                if (m.range.first == i) {
                    val after = m.range.last + 1
                    if (!(after < s.length && (s[after] == ':' || s[after].isLetter()))) {
                        i = after
                        return Const(m.value.toDouble())
                    }
                }
            }
            if (ch == '{') throw IllegalArgumentException()
            var sheet: String? = null
            if (ch == '\'') {
                val end = s.indexOf("'!", i + 1)
                if (end < 0) throw IllegalArgumentException()
                sheet = s.substring(i + 1, end).replace("''", "'")
                i = end + 2
            }
            val start = i
            while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '_' || s[i] == '.' || s[i] == '$')) i++
            var word = s.substring(start, i)
            if (sheet == null && i < s.length && s[i] == '!') {
                sheet = word
                i++
                val st = i
                while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '$')) i++
                word = s.substring(st, i)
            }
            if (sheet == null && peek("(")) {
                i++
                val args = ArrayList<Node>()
                skip()
                if (!eat(")")) {
                    while (true) {
                        skip()
                        args.add(if (peek(",") || peek(")")) Const(null) else compareExpr())
                        if (eat(",") || eat(";")) continue
                        if (eat(")")) break
                        throw IllegalArgumentException()
                    }
                }
                return Call(word.uppercase().removePrefix("_XLFN."), args)
            }
            when (word.uppercase()) {
                "TRUE" -> if (sheet == null) return Const(true)
                "FALSE" -> if (sheet == null) return Const(false)
            }
            val first = ref(word) ?: throw IllegalArgumentException()
            if (peek(":")) {
                i++
                skip()
                val st = i
                while (i < s.length && (s[i].isLetterOrDigit() || s[i] == '$')) i++
                val second = ref(s.substring(st, i)) ?: throw IllegalArgumentException()
                return Ref(sheet, first[0], first[1], first[2] == 1, first[3] == 1, second[0], second[1], second[2] == 1, second[3] == 1, true)
            }
            if (first[0] < 0 || first[1] < 0) throw IllegalArgumentException()
            return Ref(sheet, first[0], first[1], first[2] == 1, first[3] == 1, 0, 0, false, false, false)
        }

        /** "$B$3", "B3", "B" (sütun), "3" (satır) → [satır, sütun, satır mutlak, sütun mutlak]; eksik bileşen -1. */
        fun ref(t: String): IntArray? {
            val m = Regex("""^(\$?)([A-Za-z]{0,3})(\$?)(\d*)$""").find(t) ?: return null
            val letters = m.groupValues[2]
            val digits = m.groupValues[4]
            if (letters.isEmpty() && digits.isEmpty()) return null
            var col = -1
            if (letters.isNotEmpty()) {
                col = 0
                for (ch in letters.uppercase()) col = col * 26 + (ch - 'A' + 1)
                col -= 1
            }
            val row = digits.toIntOrNull()?.minus(1) ?: -1
            if (letters.isEmpty() && m.groupValues[3].isEmpty() && m.groupValues[1].isNotEmpty()) return intArrayOf(row, -1, 1, 0)
            return intArrayOf(row, col, if (letters.isEmpty()) (if (m.groupValues[1] == "$") 1 else 0) else (if (m.groupValues[3] == "$") 1 else 0), if (m.groupValues[1] == "$" && letters.isNotEmpty()) 1 else 0)
        }
    }

    /** Desteklenen işlevler. */
    private object Functions {
        fun call(name: String, a: List<Lazy>, ctx: Context): Any? {
            fun n(i: Int): Double? = num(a.getOrNull(i)?.value)
            fun t(i: Int): String = text(a.getOrNull(i)?.value)
            fun nums(): List<Double> = a.flatMap { arg ->
                if (arg.raw is Area) arg.flat().filterIsInstance<Double>().toList() else listOfNotNull(num(arg.value))
            }
            for (arg in a) {
                if (name !in LAZY_ERRORS) {
                    val v = arg.value
                    if (v is CellError && name !in ERROR_TOLERANT) return v
                }
                break
            }
            return when (name) {
                "IF" -> if (truthy(a.getOrNull(0)?.value)) a.getOrNull(1)?.value ?: true else a.getOrNull(2)?.value ?: false
                "IFERROR" -> a.getOrNull(0)?.value.let { if (it is CellError) a.getOrNull(1)?.value else it }
                "IFNA" -> a.getOrNull(0)?.value.let { if (it is CellError && it.code == "#N/A") a.getOrNull(1)?.value else it }
                "AND" -> a.all { arg -> arg.flat().all { truthy(it) || it == null } }
                "OR" -> a.any { arg -> arg.flat().any { truthy(it) } }
                "NOT" -> !truthy(a.getOrNull(0)?.value)
                "XOR" -> a.flatMap { it.flat().toList() }.count { truthy(it) } % 2 == 1
                "TRUE" -> true
                "FALSE" -> false
                "ISBLANK" -> a.getOrNull(0)?.value.let { it == null || it == "" }
                "ISNUMBER" -> a.getOrNull(0)?.value is Double
                "ISTEXT" -> a.getOrNull(0)?.value.let { it is String || it is RichText }
                "ISNONTEXT" -> a.getOrNull(0)?.value.let { it !is String && it !is RichText }
                "ISLOGICAL" -> a.getOrNull(0)?.value is Boolean
                "ISERROR" -> a.getOrNull(0)?.value is CellError
                "ISERR" -> a.getOrNull(0)?.value.let { it is CellError && it.code != "#N/A" }
                "ISNA" -> a.getOrNull(0)?.value.let { it is CellError && it.code == "#N/A" }
                "ISEVEN" -> n(0)?.let { floor(abs(it)).toLong() % 2 == 0L }
                "ISODD" -> n(0)?.let { floor(abs(it)).toLong() % 2 == 1L }
                "NA" -> CellError("#N/A")
                "ROW" -> ((a.getOrNull(0)?.raw as? Area)?.range?.r1 ?: ctx.r) + 1.0
                "COLUMN" -> ((a.getOrNull(0)?.raw as? Area)?.range?.c1 ?: ctx.c) + 1.0
                "ROWS" -> (a.getOrNull(0)?.raw as? Area)?.range?.let { it.r2 - it.r1 + 1.0 } ?: 1.0
                "COLUMNS" -> (a.getOrNull(0)?.raw as? Area)?.range?.let { it.c2 - it.c1 + 1.0 } ?: 1.0
                "MOD" -> { val x = n(0); val y = n(1); if (x == null || y == null) CellError("#VALUE!") else if (y == 0.0) CellError("#DIV/0!") else x - y * floor(x / y) }
                "ABS" -> n(0)?.let { abs(it) }
                "INT" -> n(0)?.let { floor(it) }
                "TRUNC" -> n(0)?.let { v -> val d = n(1)?.toInt() ?: 0; val k = 10.0.pow(d); (if (v < 0) -floor(-v * k) else floor(v * k)) / k }
                "ROUND" -> n(0)?.let { v -> round(v, n(1)?.toInt() ?: 0) }
                "ROUNDUP" -> n(0)?.let { v -> val k = 10.0.pow(n(1)?.toInt() ?: 0); val x = abs(v) * k; (if (x == floor(x)) x else floor(x) + 1) / k * (if (v < 0) -1 else 1) }
                "ROUNDDOWN" -> n(0)?.let { v -> val k = 10.0.pow(n(1)?.toInt() ?: 0); floor(abs(v) * k) / k * (if (v < 0) -1 else 1) }
                "SQRT" -> n(0)?.let { if (it < 0) CellError("#NUM!") else sqrt(it) }
                "POWER" -> { val x = n(0); val y = n(1); if (x == null || y == null) CellError("#VALUE!") else x.pow(y) }
                "SIGN" -> n(0)?.let { kotlin.math.sign(it) }
                "PI" -> Math.PI
                "SUM" -> nums().sum()
                "PRODUCT" -> nums().fold(1.0) { x, y -> x * y }
                "AVERAGE" -> nums().let { if (it.isEmpty()) CellError("#DIV/0!") else it.average() }
                "MIN" -> nums().minOrNull() ?: 0.0
                "MAX" -> nums().maxOrNull() ?: 0.0
                "MEDIAN" -> nums().sorted().let { if (it.isEmpty()) CellError("#NUM!") else if (it.size % 2 == 1) it[it.size / 2] else (it[it.size / 2 - 1] + it[it.size / 2]) / 2 }
                "LARGE" -> { val v = (a.getOrNull(0)?.flat()?.filterIsInstance<Double>()?.sortedDescending()?.toList()).orEmpty(); val k = n(1)?.toInt() ?: 1; v.getOrNull(k - 1) ?: CellError("#NUM!") }
                "SMALL" -> { val v = (a.getOrNull(0)?.flat()?.filterIsInstance<Double>()?.sorted()?.toList()).orEmpty(); val k = n(1)?.toInt() ?: 1; v.getOrNull(k - 1) ?: CellError("#NUM!") }
                "COUNT" -> a.sumOf { arg -> arg.flat().count { it is Double } }.toDouble()
                "COUNTA" -> a.sumOf { arg -> arg.flat().count { it != null && it != "" } }.toDouble()
                "COUNTBLANK" -> (a.getOrNull(0)?.raw as? Area)?.let { area ->
                    val r = area.range
                    val total = (minOf(r.r2, 100_000) - r.r1 + 1).toDouble() * (minOf(r.c2, r.c1 + 1000) - r.c1 + 1)
                    total - area.values().count { it != null && it != "" }
                } ?: 0.0
                "COUNTIF" -> a.getOrNull(0)?.flat()?.count { criteria(it, a.getOrNull(1)?.value) }?.toDouble() ?: 0.0
                "SUMIF" -> sumIf(a, ctx)
                "AVERAGEIF" -> sumIf(a, ctx, average = true)
                "LEN" -> t(0).length.toDouble()
                "LEFT" -> t(0).take((n(1) ?: 1.0).toInt().coerceAtLeast(0))
                "RIGHT" -> t(0).takeLast((n(1) ?: 1.0).toInt().coerceAtLeast(0))
                "MID" -> { val s = t(0); val st = ((n(1) ?: 1.0).toInt() - 1).coerceAtLeast(0); s.drop(st).take((n(2) ?: 0.0).toInt().coerceAtLeast(0)) }
                "UPPER" -> t(0).uppercase()
                "LOWER" -> t(0).lowercase()
                "PROPER" -> t(0).lowercase().split(' ').joinToString(" ") { w -> w.replaceFirstChar { it.uppercase() } }
                "TRIM" -> t(0).trim().replace(Regex(" +"), " ")
                "EXACT" -> t(0) == t(1)
                "CONCATENATE", "CONCAT" -> a.joinToString("") { arg -> arg.flat().joinToString("") { text(it) } }
                "REPT" -> t(0).repeat((n(1) ?: 0.0).toInt().coerceIn(0, 1000))
                "FIND", "SEARCH" -> {
                    val hay = t(1)
                    val needle = t(0)
                    val from = ((n(2) ?: 1.0).toInt() - 1).coerceAtLeast(0)
                    val idx = if (name == "FIND") hay.indexOf(needle, from) else hay.indexOf(needle, from, ignoreCase = true)
                    if (idx < 0) CellError("#VALUE!") else idx + 1.0
                }
                "VALUE" -> num(t(0)) ?: CellError("#VALUE!")
                "TODAY" -> today()
                "NOW" -> today() + (System.currentTimeMillis() % 86_400_000L) / 86_400_000.0
                "DATE" -> { val y = n(0); val m = n(1); val d = n(2); if (y == null || m == null || d == null) CellError("#VALUE!") else serial(y.toInt(), m.toInt(), d.toInt()) }
                "YEAR", "MONTH", "DAY", "WEEKDAY" -> n(0)?.let { v ->
                    val c = NumberFormat.civil(floor(v).toLong(), ctx.book.date1904)
                    when (name) {
                        "YEAR" -> c[0].toDouble()
                        "MONTH" -> c[1].toDouble()
                        "DAY" -> c[2].toDouble()
                        else -> when ((n(1) ?: 1.0).toInt()) {
                            2 -> ((c[3] + 6) % 7 + 1).toDouble()
                            3 -> ((c[3] + 6) % 7).toDouble()
                            else -> (c[3] + 1).toDouble()
                        }
                    }
                }
                "MATCH" -> match(a)
                "INDEX" -> (a.getOrNull(0)?.raw as? Area)?.let { area ->
                    val r = (n(1) ?: 1.0).toInt()
                    val c = (n(2) ?: 1.0).toInt()
                    val single = area.range.r1 == area.range.r2
                    val rr = if (single && a.size == 2) area.range.r1 else area.range.r1 + r - 1
                    val cc = if (single && a.size == 2) area.range.c1 + r - 1 else area.range.c1 + maxOf(c, 1) - 1
                    if (rr > area.range.r2 || cc > area.range.c2) CellError("#REF!") else area.at(rr, cc)
                } ?: CellError("#VALUE!")
                "VLOOKUP" -> vlookup(a)
                else -> CellError("#NAME?")
            }
        }

        private val ERROR_TOLERANT = setOf("IFERROR", "IFNA", "ISERROR", "ISERR", "ISNA", "ISBLANK", "ISNUMBER", "ISTEXT", "ISNONTEXT", "ISLOGICAL", "IF", "COUNT", "COUNTA", "COUNTIF")
        private val LAZY_ERRORS = setOf("IF", "IFERROR", "IFNA", "AND", "OR")

        private fun round(v: Double, d: Int): Double {
            val k = 10.0.pow(d)
            val x = abs(v) * k
            val r = floor(x + 0.5 + 1e-9)
            return (if (v < 0) -r else r) / k
        }

        fun today(): Double = (LocalDate.now().toEpochDay() + 25569).toDouble()

        fun serial(y: Int, m: Int, d: Int): Double {
            val base = LocalDate.of(y + Math.floorDiv(m - 1, 12), Math.floorMod(m - 1, 12) + 1, 1).plusDays((d - 1).toLong())
            return (base.toEpochDay() + 25569).toDouble()
        }

        /** COUNTIF ölçütü: ">5", "<>x", "=a", "a*" (joker) ya da değer. */
        fun criteria(v: Any?, c: Any?): Boolean {
            if (c !is String) return compare(v ?: return c == null, c) == 0
            val m = Regex("^(<=|>=|<>|=|<|>)?(.*)$").find(c)!!
            val op = m.groupValues[1]
            val rest = m.groupValues[2]
            val target: Any = rest.parseDoubleOrNull() ?: rest
            if (target is String && op.isEmpty() || op == "=" && target is String) {
                if (rest.contains('*') || rest.contains('?')) {
                    val rx = Regex(rest.split('*').joinToString(".*") { p -> p.split('?').joinToString(".") { Regex.escape(it) } }, RegexOption.IGNORE_CASE)
                    return rx.matches(text(v))
                }
            }
            if (v == null) return op == "<>" && rest.isNotEmpty() || (op.isEmpty() || op == "=") && rest.isEmpty()
            val cmp = compare(v, target)
            return when (op) { "<>" -> cmp != 0; "<" -> cmp < 0; ">" -> cmp > 0; "<=" -> cmp <= 0; ">=" -> cmp >= 0; else -> cmp == 0 }
        }

        private fun sumIf(a: List<Lazy>, ctx: Context, average: Boolean = false): Any {
            val range = a.getOrNull(0)?.raw as? Area ?: return 0.0
            val sumArea = a.getOrNull(2)?.raw as? Area ?: range
            val c = a.getOrNull(1)?.value
            var sum = 0.0
            var count = 0
            for (r in range.range.r1..minOf(range.range.r2, range.range.r1 + 100_000)) {
                if (range.sheet.row(r) == null) continue
                for (k in range.range.c1..minOf(range.range.c2, range.range.c1 + 1000)) {
                    if (!criteria(range.at(r, k), c)) continue
                    val v = sumArea.at(sumArea.range.r1 + (r - range.range.r1), sumArea.range.c1 + (k - range.range.c1))
                    if (v is Double) { sum += v; count++ }
                }
            }
            return if (average) (if (count == 0) CellError("#DIV/0!") else sum / count) else sum
        }

        private fun match(a: List<Lazy>): Any {
            val key = a.getOrNull(0)?.value
            val area = a.getOrNull(1)?.raw as? Area ?: return CellError("#N/A")
            val type = num(a.getOrNull(2)?.value ?: 1.0)?.toInt() ?: 1
            val r = area.range
            val vertical = r.c1 == r.c2
            val n = if (vertical) minOf(r.r2, r.r1 + 100_000) - r.r1 + 1 else minOf(r.c2, r.c1 + 16_384) - r.c1 + 1
            var best = -1
            for (k in 0 until n) {
                val v = if (vertical) area.at(r.r1 + k, r.c1) else area.at(r.r1, r.c1 + k)
                if (type == 0) { if (v != null && criteria(v, key)) return k + 1.0 } else {
                    val cmp = compare(v, key)
                    if (type > 0 && cmp <= 0) best = k else if (type < 0 && cmp >= 0) best = k else if (v != null) break
                }
            }
            return if (best >= 0) best + 1.0 else CellError("#N/A")
        }

        private fun vlookup(a: List<Lazy>): Any? {
            val key = a.getOrNull(0)?.value
            val area = a.getOrNull(1)?.raw as? Area ?: return CellError("#N/A")
            val col = num(a.getOrNull(2)?.value)?.toInt() ?: return CellError("#VALUE!")
            val exact = a.getOrNull(3)?.value?.let { !truthy(it) } ?: false
            val r = area.range
            var best = -1
            for (row in r.r1..minOf(r.r2, r.r1 + 100_000)) {
                val v = area.at(row, r.c1)
                if (exact) { if (v != null && compare(v, key) == 0) return area.at(row, r.c1 + col - 1) } else {
                    if (v != null && compare(v, key) <= 0) best = row else if (v != null) break
                }
            }
            return if (best >= 0) area.at(best, r.c1 + col - 1) else CellError("#N/A")
        }
    }
}
