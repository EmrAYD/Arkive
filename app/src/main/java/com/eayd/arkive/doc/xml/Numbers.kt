package com.eayd.arkive.doc.xml

/**
 * Hızlı sayı okuma. Kotlin'in toDoubleOrNull'ı her çağrıda düzenli ifade denetimi yapar; büyük tablolarda milyonlarca
 * hücrede bu belirgin yavaşlık demektir. Bunlar doğrudan Java çözücüsünü dener; sayıya benzemeyen yazıları istisna
 * atmadan eler. Kabul edilen biçim Java'nınkiyle aynıdır (baştaki ve sondaki boşluklar dahil).
 */
fun String.parseDoubleOrNull(): Double? {
    if (!looksNumeric(this)) return null
    return try {
        java.lang.Double.parseDouble(this)
    } catch (e: NumberFormatException) {
        null
    }
}

/** [parseDoubleOrNull] gibi, Float için. */
fun String.parseFloatOrNull(): Float? {
    if (!looksNumeric(this)) return null
    return try {
        java.lang.Float.parseFloat(this)
    } catch (e: NumberFormatException) {
        null
    }
}

/** İlk boşluk olmayan karakter bir sayı başlatabilir mi (rakam, işaret, nokta, NaN ya da Infinity). */
private fun looksNumeric(s: String): Boolean {
    var i = 0
    while (i < s.length && s[i] <= ' ') i++
    if (i >= s.length) return false
    val c = s[i]
    return c in '0'..'9' || c == '-' || c == '+' || c == '.' || c == 'N' || c == 'I'
}
