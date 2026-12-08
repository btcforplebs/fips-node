package com.havenapp.fipsnode.key

/** Bech32 (BIP-173) as NIP-19 uses it for `nsec1…` and `npub1…`. */
internal object Bech32 {
    class Failure(message: String) : Exception(message)

    private const val ALPHABET = "qpzry9x8gf2tvdw0s3jn54khce6mua7l"
    private val GEN = intArrayOf(0x3b6a57b2, 0x26508e6d, 0x1ea119fa, 0x3d4233dd, 0x2a1462b3)

    fun encode(hrp: String, data: ByteArray): String {
        val values = regroup(data.map { it.toInt() and 0xff }, 8, 5, pad = true)!!
        val checksum = createChecksum(hrp, values)
        return hrp + "1" + (values + checksum).map { ALPHABET[it] }.joinToString("")
    }

    /** The prefix and the bytes, or a [Failure]. */
    fun decode(text: String): Pair<String, ByteArray> {
        if (text.any { it.isLowerCase() } && text.any { it.isUpperCase() }) throw Failure("mixed case")
        val lower = text.lowercase()
        val sep = lower.lastIndexOf('1')
        if (sep < 1) throw Failure("no separator")
        val hrp = lower.substring(0, sep)
        if (hrp.any { it.code < 33 || it.code > 126 }) throw Failure("bad character")
        val values = lower.substring(sep + 1).map {
            val v = ALPHABET.indexOf(it)
            if (v < 0) throw Failure("bad character")
            v
        }
        if (values.size < 6 || polymod(expand(hrp) + values) != 1) throw Failure("bad checksum")
        val bytes = regroup(values.dropLast(6), 5, 8, pad = false) ?: throw Failure("bad padding")
        return hrp to ByteArray(bytes.size) { bytes[it].toByte() }
    }

    private fun polymod(values: List<Int>): Int {
        var chk = 1
        for (v in values) {
            val top = chk ushr 25
            chk = ((chk and 0x1ffffff) shl 5) xor v
            for (i in 0 until 5) if ((top ushr i) and 1 == 1) chk = chk xor GEN[i]
        }
        return chk
    }

    private fun expand(hrp: String): List<Int> =
        hrp.map { it.code ushr 5 } + listOf(0) + hrp.map { it.code and 31 }

    private fun createChecksum(hrp: String, values: List<Int>): List<Int> {
        val mod = polymod(expand(hrp) + values + List(6) { 0 }) xor 1
        return (0 until 6).map { (mod ushr (5 * (5 - it))) and 31 }
    }

    /** Regroups bits. Without [pad], leftover bits must be zero and fewer than [from]. */
    private fun regroup(input: List<Int>, from: Int, to: Int, pad: Boolean): List<Int>? {
        var acc = 0
        var bits = 0
        val out = ArrayList<Int>()
        val maxv = (1 shl to) - 1
        for (value in input) {
            acc = (acc shl from) or value
            bits += from
            while (bits >= to) {
                bits -= to
                out.add((acc ushr bits) and maxv)
            }
            acc = acc and ((1 shl bits) - 1)
        }
        if (pad) {
            if (bits > 0) out.add((acc shl (to - bits)) and maxv)
        } else if (bits >= from || acc != 0) {
            return null
        }
        return out
    }
}
