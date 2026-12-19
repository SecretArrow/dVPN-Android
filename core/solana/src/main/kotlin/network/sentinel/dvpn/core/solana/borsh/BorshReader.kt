package network.sentinel.dvpn.core.solana.borsh

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Little-endian Borsh deserialization reader over a fixed byte array.
 *
 * All Solana on-chain account data is serialized with Borsh, which uses
 * little-endian integers and length-prefixed strings.
 */
class BorshReader(private val data: ByteArray) {

    /** Current read position in [data]. */
    var offset: Int = 0
        private set

    /** Reads a single unsigned byte. */
    fun u8(): Int {
        checkRemaining(1)
        return data[offset++].toInt() and 0xff
    }

    /** Reads a 16-bit unsigned little-endian integer. */
    fun u16(): Int {
        checkRemaining(2)
        val value = (data[offset].toInt() and 0xff) or
            ((data[offset + 1].toInt() and 0xff) shl 8)
        offset += 2
        return value
    }

    /** Reads a 32-bit unsigned little-endian integer (widened to Long). */
    fun u32(): Long {
        checkRemaining(4)
        val buffer = ByteBuffer.wrap(data, offset, 4).order(ByteOrder.LITTLE_ENDIAN)
        val value = buffer.int.toLong() and 0xffffffffL
        offset += 4
        return value
    }

    /** Reads a 64-bit unsigned little-endian integer. */
    fun u64(): ULong {
        checkRemaining(8)
        val buffer = ByteBuffer.wrap(data, offset, 8).order(ByteOrder.LITTLE_ENDIAN)
        val value = buffer.long.toLong().toULong()
        offset += 8
        return value
    }

    /** Reads a 64-bit signed little-endian integer. */
    fun i64(): Long {
        checkRemaining(8)
        val buffer = ByteBuffer.wrap(data, offset, 8).order(ByteOrder.LITTLE_ENDIAN)
        val value = buffer.long
        offset += 8
        return value
    }

    /** Reads [n] raw bytes. */
    fun bytes(n: Int): ByteArray {
        require(n >= 0) { "negative byte count $n" }
        checkRemaining(n)
        val out = data.copyOfRange(offset, offset + n)
        offset += n
        return out
    }

    /**
     * Reads a fixed-size string field of [n] bytes. When [len] is given only
     * the first [len] bytes are used as the string content (Solana account
     * layouts store the length in a preceding u8 and pad the rest with zeros);
     * otherwise the field is trimmed at the first NUL byte.
     */
    fun fixedString(n: Int, len: Int? = null): String {
        val raw = bytes(n)
        val effective = when {
            len != null -> len.coerceIn(0, n)
            else -> raw.indexOf(0.toByte()).let { if (it < 0) n else it }
        }
        return String(raw, 0, effective, Charsets.UTF_8)
    }

    /** Number of bytes not yet consumed. */
    fun remaining(): Int = data.size - offset

    private fun checkRemaining(n: Int) {
        require(offset + n <= data.size) {
            "buffer underflow: need $n byte(s) at offset $offset, only ${data.size - offset} left"
        }
    }
}
