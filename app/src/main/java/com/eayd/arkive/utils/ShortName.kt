package com.eayd.arkive.utils

/**
 * Uzun adı ortasından kısaltır; başı ve sonu (dosya uzantısı) görünür kalır. En çok [max] karakter döner.
 */
fun shortenMiddle(text: String, max: Int = 40): String {
    if (text.length <= max) return text
    var tail = (max - 1) / 2
    var head = max - 1 - tail
    // Emoji gibi iki parçalı karakterler ortadan bölünmesin.
    if (text[head - 1].isHighSurrogate()) head--
    if (text[text.length - tail].isLowSurrogate()) tail--
    return text.take(head) + "…" + text.takeLast(tail)
}
