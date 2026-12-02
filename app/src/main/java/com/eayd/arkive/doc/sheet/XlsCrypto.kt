package com.eayd.arkive.doc.sheet

import com.eayd.arkive.doc.DocPasswordException
import com.eayd.arkive.doc.wordbin.WordCrypto
import com.eayd.arkive.doc.xml.DocFormatException
import com.eayd.arkive.i18n.Txt

/**
 * Parolalı .xls (FILEPASS): XOR karartma, RC4 ve RC4 CryptoAPI. Kayıt başlıkları ile BOF, FILEPASS gibi bazı
 * kayıtlar ve BOUNDSHEET'in akış konumu şifresizdir. Parola verilmemişse Excel'in yazma koruması parolası
 * ("VelvetSweatshop") denenir.
 */
internal object XlsCrypto {
    private const val BLOCK = 1024
    private const val DEFAULT_PASSWORD = "VelvetSweatshop"
    private val PLAIN = setOf(0x0809, 0x002F, 0x00E1, 0x0194, 0x0195, 0x0196, 0x0138)
    private const val BOUNDSHEET = 0x0085

    /** Akışın çözülmüş kopyası; [filepass] FILEPASS kaydı (BIFF5'te yalnız XOR, tür alanı yok). */
    fun decrypt(stream: BiffStream, filepass: BiffRecord, password: String?, biff8: Boolean): ByteArray {
        val d = stream.data
        val type = if (biff8) BiffStream.u16(d, filepass.start) else 0
        val head = if (biff8) filepass.start + 2 else filepass.start
        val candidates = listOfNotNull(password?.takeIf { it.isNotEmpty() }, DEFAULT_PASSWORD).distinct()
        val transform: (ByteArray, Int, Int, Int) -> Unit = when (type) {
            0 -> {
                val key = BiffStream.u16(d, head)
                val verifier = BiffStream.u16(d, head + 2)
                val stored = (key.toLong() shl 16) or verifier.toLong()
                val pw = candidates.firstNotNullOfOrNull { c -> WordCrypto.xorCandidates(c).firstOrNull { WordCrypto.verifierMethod2(it) == stored } }
                    ?: throw DocPasswordException(wrong = !password.isNullOrEmpty())
                val arr = WordCrypto.xorArray(pw, 2)
                xor(arr)
            }
            1 -> {
                val info = d.copyOfRange(filepass.start + 2, filepass.end)
                val scheme = WordCrypto.scheme(info, info.size)
                val pw = candidates.map { it.toByteArray(Charsets.UTF_16LE) }.firstOrNull { scheme.verify(it) }
                    ?: throw DocPasswordException(wrong = !password.isNullOrEmpty())
                rc4(scheme, pw)
            }
            else -> throw DocFormatException(Txt.docs.unreadableMaybeCorrupt)
        }
        val out = d.copyOf()
        for (r in stream.records) {
            if (r.index <= filepass.index || r.type in PLAIN || r.size == 0) continue
            val from = if (r.type == BOUNDSHEET) r.start + 4 else r.start
            if (from < r.end) transform(out, from, r.end, r.size)
        }
        return out
    }

    /** XOR (yöntem 1): bayt konumu q için anahtar sırası (q + kayıt boyu) mod 16; önce 3 bit sola döndürülür. */
    private fun xor(key: ByteArray): (ByteArray, Int, Int, Int) -> Unit = { b, from, to, size ->
        for (q in from until to) {
            val v = WordCrypto.rol(b[q].toInt() and 0xFF, 3)
            b[q] = (v xor (key[(q + size) and 15].toInt() and 0xFF)).toByte()
        }
    }

    /** RC4: her 1024 baytlık blok kendi anahtarıyla; anahtar akışı akış konumuna göre. */
    private fun rc4(scheme: WordCrypto.Scheme, pw: ByteArray): (ByteArray, Int, Int, Int) -> Unit {
        var block = -1
        val stream = ByteArray(BLOCK)
        return { b, from, to, _ ->
            for (q in from until to) {
                val blk = q / BLOCK
                if (blk != block) {
                    val r = WordCrypto.Rc4(scheme.key(pw, blk))
                    for (k in 0 until BLOCK) stream[k] = r.next().toByte()
                    block = blk
                }
                b[q] = (b[q].toInt() xor stream[q % BLOCK].toInt()).toByte()
            }
        }
    }
}
