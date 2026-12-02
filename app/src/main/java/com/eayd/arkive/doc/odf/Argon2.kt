package com.eayd.arkive.doc.odf

/** BLAKE2b (RFC 7693), anahtarsız; çıktı 1-64 bayt. */
internal class Blake2b(private val outLen: Int) {
    private val h = LongArray(8)
    private val buf = ByteArray(128)
    private var fill = 0
    private var counter = 0L
    private val m = LongArray(16)
    private val v = LongArray(16)

    init {
        require(outLen in 1..64)
        IV.copyInto(h)
        h[0] = h[0] xor (0x01010000L or outLen.toLong())
    }

    fun update(data: ByteArray, off: Int = 0, len: Int = data.size) {
        var i = off
        val end = off + len
        while (i < end) {
            if (fill == 128) {
                counter += 128
                compress(false)
                fill = 0
            }
            val n = minOf(128 - fill, end - i)
            System.arraycopy(data, i, buf, fill, n)
            fill += n
            i += n
        }
    }

    fun updateInt(value: Int) {
        update(byteArrayOf(value.toByte(), (value ushr 8).toByte(), (value ushr 16).toByte(), (value ushr 24).toByte()))
    }

    fun digest(): ByteArray {
        counter += fill
        for (k in fill until 128) buf[k] = 0
        compress(true)
        val out = ByteArray(outLen)
        for (k in 0 until outLen) out[k] = (h[k / 8] ushr (8 * (k % 8))).toByte()
        return out
    }

    private fun compress(last: Boolean) {
        for (k in 0 until 16) m[k] = le64(buf, k * 8)
        h.copyInto(v, 0)
        IV.copyInto(v, 8)
        v[12] = v[12] xor counter
        if (last) v[14] = v[14].inv()
        for (r in 0 until 12) {
            val s = SIGMA[r % 10]
            g(0, 4, 8, 12, m[s[0]], m[s[1]])
            g(1, 5, 9, 13, m[s[2]], m[s[3]])
            g(2, 6, 10, 14, m[s[4]], m[s[5]])
            g(3, 7, 11, 15, m[s[6]], m[s[7]])
            g(0, 5, 10, 15, m[s[8]], m[s[9]])
            g(1, 6, 11, 12, m[s[10]], m[s[11]])
            g(2, 7, 8, 13, m[s[12]], m[s[13]])
            g(3, 4, 9, 14, m[s[14]], m[s[15]])
        }
        for (k in 0 until 8) h[k] = h[k] xor v[k] xor v[k + 8]
    }

    private fun g(a: Int, b: Int, c: Int, d: Int, x: Long, y: Long) {
        v[a] = v[a] + v[b] + x
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 32)
        v[c] = v[c] + v[d]
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 24)
        v[a] = v[a] + v[b] + y
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 16)
        v[c] = v[c] + v[d]
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 63)
    }

    companion object {
        private val IV = longArrayOf(
            0x6a09e667f3bcc908L, -0x4498517a7b3558c5L, 0x3c6ef372fe94f82bL, -0x5ab00ac5a0e2c90fL,
            0x510e527fade682d1L, -0x64fa9773d4c193e1L, 0x1f83d9abfb41bd6bL, 0x5be0cd19137e2179L,
        )
        private val SIGMA = arrayOf(
            intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15),
            intArrayOf(14, 10, 4, 8, 9, 15, 13, 6, 1, 12, 0, 2, 11, 7, 5, 3),
            intArrayOf(11, 8, 12, 0, 5, 2, 15, 13, 10, 14, 3, 6, 7, 1, 9, 4),
            intArrayOf(7, 9, 3, 1, 13, 12, 11, 14, 2, 6, 5, 10, 4, 0, 15, 8),
            intArrayOf(9, 0, 5, 7, 2, 4, 10, 15, 14, 1, 11, 12, 6, 8, 3, 13),
            intArrayOf(2, 12, 6, 10, 0, 11, 8, 3, 4, 13, 7, 5, 15, 14, 1, 9),
            intArrayOf(12, 5, 1, 15, 14, 13, 4, 10, 0, 7, 6, 3, 9, 2, 8, 11),
            intArrayOf(13, 11, 7, 14, 12, 1, 3, 9, 5, 0, 15, 4, 8, 6, 2, 10),
            intArrayOf(6, 15, 14, 9, 11, 3, 0, 8, 12, 2, 13, 7, 1, 4, 10, 5),
            intArrayOf(10, 2, 8, 4, 7, 6, 1, 5, 15, 11, 9, 14, 3, 12, 13, 0),
        )

        fun le64(b: ByteArray, i: Int): Long {
            var r = 0L
            for (k in 7 downTo 0) r = (r shl 8) or (b[i + k].toLong() and 0xFF)
            return r
        }

        fun hash(outLen: Int, vararg parts: ByteArray): ByteArray {
            val b = Blake2b(outLen)
            for (p in parts) b.update(p)
            return b.digest()
        }
    }
}

/**
 * Argon2id (RFC 9106, sürüm 0x13). LibreOffice'in yeni ODF şifrelemesinde anahtar türetmek için. Bellek [memoryKiB]
 * kibibayt kadar ayrılır (LibreOffice'te 64 MiB); şeritler sırayla işlenir.
 */
internal object Argon2 {
    private const val BLOCK_WORDS = 128
    private const val SYNC_POINTS = 4

    fun hash(
        password: ByteArray,
        salt: ByteArray,
        iterations: Int,
        memoryKiB: Int,
        lanes: Int,
        tagLength: Int,
        secret: ByteArray = ByteArray(0),
        associated: ByteArray = ByteArray(0),
    ): ByteArray {
        require(lanes in 1..64 && iterations in 1..64 && tagLength >= 4)
        val mPrime = maxOf(memoryKiB, 8 * lanes) / (SYNC_POINTS * lanes) * (SYNC_POINTS * lanes)
        val q = mPrime / lanes
        val segment = q / SYNC_POINTS
        val h0 = Blake2b(64).run {
            updateInt(lanes); updateInt(tagLength); updateInt(memoryKiB); updateInt(iterations); updateInt(0x13); updateInt(2)
            updateInt(password.size); update(password)
            updateInt(salt.size); update(salt)
            updateInt(secret.size); update(secret)
            updateInt(associated.size); update(associated)
            digest()
        }
        val mem = LongArray(mPrime * BLOCK_WORDS)
        val tmp = ByteArray(1024)
        for (l in 0 until lanes) {
            for (c in 0..1) {
                variableHash(tmp, 1024, h0 + le32(c) + le32(l))
                for (w in 0 until BLOCK_WORDS) mem[(l * q + c) * BLOCK_WORDS + w] = Blake2b.le64(tmp, w * 8)
            }
        }
        val r = LongArray(BLOCK_WORDS)
        val z = LongArray(BLOCK_WORDS)
        val address = LongArray(BLOCK_WORDS)
        val input = LongArray(BLOCK_WORDS)
        val zero = LongArray(BLOCK_WORDS)
        for (pass in 0 until iterations) {
            for (slice in 0 until SYNC_POINTS) {
                for (lane in 0 until lanes) {
                    val independent = pass == 0 && slice < 2
                    if (independent) {
                        input.fill(0)
                        input[0] = pass.toLong(); input[1] = lane.toLong(); input[2] = slice.toLong()
                        input[3] = mPrime.toLong(); input[4] = iterations.toLong(); input[5] = 2
                    }
                    val startIndex = if (pass == 0 && slice == 0) 2 else 0
                    if (independent && startIndex != 0) nextAddresses(input, address, zero, r, z)
                    for (index in startIndex until segment) {
                        val col = slice * segment + index
                        val cur = lane * q + col
                        val prev = if (col == 0) lane * q + q - 1 else cur - 1
                        val pseudo = if (independent) {
                            if (index % BLOCK_WORDS == 0) nextAddresses(input, address, zero, r, z)
                            address[index % BLOCK_WORDS]
                        } else mem[prev * BLOCK_WORDS]
                        val j1 = pseudo and 0xFFFFFFFFL
                        val j2 = pseudo ushr 32
                        val refLane = if (pass == 0 && slice == 0) lane else (j2 % lanes).toInt()
                        val sameLane = refLane == lane
                        val area: Long = if (pass == 0) {
                            if (sameLane) (slice * segment + index - 1).toLong()
                            else (slice * segment + if (index == 0) -1 else 0).toLong()
                        } else {
                            if (sameLane) (q - segment + index - 1).toLong()
                            else (q - segment + if (index == 0) -1 else 0).toLong()
                        }
                        val x = (j1 * j1) ushr 32
                        val y = (area * x) ushr 32
                        val rel = area - 1 - y
                        val start = if (pass == 0) 0L else ((slice + 1) * segment % q).toLong()
                        val refCol = ((start + rel) % q).toInt()
                        val ref = refLane * q + refCol
                        compress(mem, prev, ref, cur, pass > 0, r, z)
                    }
                }
            }
        }
        val c = LongArray(BLOCK_WORDS)
        for (l in 0 until lanes) {
            val base = (l * q + q - 1) * BLOCK_WORDS
            for (w in 0 until BLOCK_WORDS) c[w] = c[w] xor mem[base + w]
        }
        val cBytes = ByteArray(1024)
        for (w in 0 until BLOCK_WORDS) putLe64(cBytes, w * 8, c[w])
        val out = ByteArray(tagLength)
        variableHash(out, tagLength, cBytes)
        return out
    }

    private fun nextAddresses(input: LongArray, address: LongArray, zero: LongArray, r: LongArray, z: LongArray) {
        input[6]++
        val tmp = LongArray(BLOCK_WORDS)
        fillBlock(zero, input, tmp, r, z)
        fillBlock(zero, tmp, address, r, z)
    }

    /** out = G(x, y) (önceki içerikle XOR'suz). */
    private fun fillBlock(x: LongArray, y: LongArray, out: LongArray, r: LongArray, z: LongArray) {
        for (w in 0 until BLOCK_WORDS) r[w] = x[w] xor y[w]
        r.copyInto(z)
        permuteAll(z)
        for (w in 0 until BLOCK_WORDS) out[w] = z[w] xor r[w]
    }

    private fun compress(mem: LongArray, prev: Int, ref: Int, cur: Int, xorInto: Boolean, r: LongArray, z: LongArray) {
        val p = prev * BLOCK_WORDS
        val f = ref * BLOCK_WORDS
        val c = cur * BLOCK_WORDS
        for (w in 0 until BLOCK_WORDS) r[w] = mem[p + w] xor mem[f + w]
        r.copyInto(z)
        permuteAll(z)
        if (xorInto) for (w in 0 until BLOCK_WORDS) mem[c + w] = mem[c + w] xor z[w] xor r[w]
        else for (w in 0 until BLOCK_WORDS) mem[c + w] = z[w] xor r[w]
    }

    private fun permuteAll(z: LongArray) {
        for (i in 0 until 8) {
            val b = 16 * i
            permute(z, b, b + 1, b + 2, b + 3, b + 4, b + 5, b + 6, b + 7, b + 8, b + 9, b + 10, b + 11, b + 12, b + 13, b + 14, b + 15)
        }
        for (i in 0 until 8) {
            val b = 2 * i
            permute(z, b, b + 1, b + 16, b + 17, b + 32, b + 33, b + 48, b + 49, b + 64, b + 65, b + 80, b + 81, b + 96, b + 97, b + 112, b + 113)
        }
    }

    private fun permute(
        v: LongArray, v0: Int, v1: Int, v2: Int, v3: Int, v4: Int, v5: Int, v6: Int, v7: Int,
        v8: Int, v9: Int, v10: Int, v11: Int, v12: Int, v13: Int, v14: Int, v15: Int,
    ) {
        gb(v, v0, v4, v8, v12)
        gb(v, v1, v5, v9, v13)
        gb(v, v2, v6, v10, v14)
        gb(v, v3, v7, v11, v15)
        gb(v, v0, v5, v10, v15)
        gb(v, v1, v6, v11, v12)
        gb(v, v2, v7, v8, v13)
        gb(v, v3, v4, v9, v14)
    }

    private fun gb(v: LongArray, a: Int, b: Int, c: Int, d: Int) {
        v[a] = v[a] + v[b] + 2 * (v[a] and 0xFFFFFFFFL) * (v[b] and 0xFFFFFFFFL)
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 32)
        v[c] = v[c] + v[d] + 2 * (v[c] and 0xFFFFFFFFL) * (v[d] and 0xFFFFFFFFL)
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 24)
        v[a] = v[a] + v[b] + 2 * (v[a] and 0xFFFFFFFFL) * (v[b] and 0xFFFFFFFFL)
        v[d] = java.lang.Long.rotateRight(v[d] xor v[a], 16)
        v[c] = v[c] + v[d] + 2 * (v[c] and 0xFFFFFFFFL) * (v[d] and 0xFFFFFFFFL)
        v[b] = java.lang.Long.rotateRight(v[b] xor v[c], 63)
    }

    /** H' (RFC 9106 3.3): [length] baytlık değişken uzunluklu özet [out]'a. */
    private fun variableHash(out: ByteArray, length: Int, input: ByteArray) {
        val prefixed = le32(length) + input
        if (length <= 64) {
            Blake2b.hash(length, prefixed).copyInto(out)
            return
        }
        val r = (length + 31) / 32 - 2
        var v = Blake2b.hash(64, prefixed)
        v.copyInto(out, 0, 0, 32)
        for (i in 1 until r) {
            v = Blake2b.hash(64, v)
            v.copyInto(out, i * 32, 0, 32)
        }
        val last = Blake2b.hash(length - 32 * r, v)
        last.copyInto(out, r * 32)
    }

    private fun le32(v: Int) = byteArrayOf(v.toByte(), (v ushr 8).toByte(), (v ushr 16).toByte(), (v ushr 24).toByte())

    private fun putLe64(b: ByteArray, i: Int, v: Long) {
        for (k in 0 until 8) b[i + k] = (v ushr (8 * k)).toByte()
    }
}
