package com.bench.tanaw.net

/** G.711 µ-law decode table (byte -> PCM16), matching the host encoder. */
object Mulaw {
    val table = ShortArray(256).also { t ->
        for (i in 0..255) {
            val u = i.inv() and 0xff
            val sign = u and 0x80
            val exp = (u shr 4) and 0x07
            val mant = u and 0x0f
            var v = ((mant shl 3) + 0x84) shl exp
            v -= 0x84
            t[i] = (if (sign != 0) -v else v).toShort()
        }
    }

    /** Decode a µ-law byte buffer into PCM16 samples. */
    fun decode(data: ByteArray, offset: Int): ShortArray {
        val n = data.size - offset
        val out = ShortArray(n)
        for (i in 0 until n) out[i] = table[data[offset + i].toInt() and 0xff]
        return out
    }
}
