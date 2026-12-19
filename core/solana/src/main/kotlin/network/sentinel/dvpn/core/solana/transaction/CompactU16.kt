package network.sentinel.dvpn.core.solana.transaction

import network.sentinel.dvpn.core.solana.borsh.BorshReader

/**
 * Solana's "compact-u16" (short-vec) encoding used for signature counts,
 * account key counts, instruction counts and data lengths in the transaction
 * wire format.
 *
 * Values 0..127 fit in one byte; larger values continue in 7-bit groups with
 * the continuation bit (0x80) set on all but the last byte.
 */
object CompactU16 {

    /** Encodes [n] as a compact-u16 byte sequence. */
    fun encode(n: Int): ByteArray {
        require(n in 0..0xffff) { "compact-u16 value out of range: $n" }
        val out = mutableListOf<Byte>()
        var value = n
        while (value >= 0x80) {
            out.add(((value and 0x7f) or 0x80).toByte())
            value = value shr 7
        }
        out.add(value.toByte())
        return out.toByteArray()
    }

    /** Decodes one compact-u16 from [reader], advancing its offset. */
    fun decode(reader: BorshReader): Int {
        var value = 0
        var shift = 0
        while (true) {
            val byte = reader.u8()
            value = value or ((byte and 0x7f) shl shift)
            if (byte and 0x80 == 0) break
            shift += 7
        }
        return value
    }
}
