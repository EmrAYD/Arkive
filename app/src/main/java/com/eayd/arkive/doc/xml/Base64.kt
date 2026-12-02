package com.eayd.arkive.doc.xml

/** Base64 çözücü; boşlukları ve satır sonlarını yok sayar, bozuk girişte null. */
object Base64 {
    private val TABLE = IntArray(128) { -1 }.also { t ->
        "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/".forEachIndexed { i, c -> t[c.code] = i }
        t['-'.code] = 62
        t['_'.code] = 63
    }

    fun decode(text: CharSequence): ByteArray? {
        val out = java.io.ByteArrayOutputStream(text.length * 3 / 4)
        var acc = 0
        var bits = 0
        for (ch in text) {
            if (ch == '=') break
            if (ch.isWhitespace()) continue
            val v = if (ch.code < 128) TABLE[ch.code] else -1
            if (v < 0) return null
            acc = (acc shl 6) or v
            bits += 6
            if (bits >= 8) {
                bits -= 8
                out.write((acc shr bits) and 0xFF)
            }
        }
        return out.toByteArray()
    }

    /** "data:image/png;base64,...." adresinin baytları; data adresi değilse null. */
    fun dataUri(uri: String): ByteArray? {
        val u = uri.trim()
        if (!u.startsWith("data:", ignoreCase = true)) return null
        val comma = u.indexOf(',')
        if (comma < 0) return null
        val meta = u.substring(5, comma)
        val payload = u.substring(comma + 1)
        return if (meta.endsWith(";base64", ignoreCase = true)) decode(payload)
        else java.net.URLDecoder.decode(payload, "UTF-8").toByteArray(Charsets.UTF_8)
    }
}
