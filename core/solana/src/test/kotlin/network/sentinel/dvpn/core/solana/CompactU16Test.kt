package network.sentinel.dvpn.core.solana

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.borsh.BorshReader
import network.sentinel.dvpn.core.solana.transaction.CompactU16
import org.junit.Test

/** Round-trip and golden tests for compact-u16 (short-vec) encoding. */
class CompactU16Test {

    @Test
    fun `zero encodes as single zero byte`() {
        assertThat(CompactU16.encode(0)).isEqualTo(byteArrayOf(0))
    }

    @Test
    fun `one encodes as single byte`() {
        assertThat(CompactU16.encode(1)).isEqualTo(byteArrayOf(1))
    }

    @Test
    fun `127 encodes as single 0x7f`() {
        assertThat(CompactU16.encode(127)).isEqualTo(byteArrayOf(0x7f))
    }

    @Test
    fun `128 encodes as two bytes`() {
        assertThat(CompactU16.encode(128)).isEqualTo(byteArrayOf(0x80.toByte(), 0x01))
    }

    @Test
    fun `16384 encodes as three bytes`() {
        assertThat(CompactU16.encode(16384))
            .isEqualTo(byteArrayOf(0x80.toByte(), 0x80.toByte(), 0x01))
    }

    @Test
    fun `round trips all boundary values`() {
        listOf(0, 1, 127, 128, 129, 255, 256, 16383, 16384, 16385, 32767, 65535)
            .forEach { value ->
                val encoded = CompactU16.encode(value)
                val decoded = CompactU16.decode(BorshReader(encoded))
                assertThat(decoded).isEqualTo(value)
            }
    }

    @Test
    fun `decode consumes exactly encoded bytes`() {
        val encoded = CompactU16.encode(300)
        val reader = BorshReader(encoded)
        val decoded = CompactU16.decode(reader)
        assertThat(decoded).isEqualTo(300)
        assertThat(reader.remaining()).isEqualTo(0)
    }
}
