package network.sentinel.dvpn.core.solana

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.base58.Base58
import org.junit.Assert.assertThrows
import org.junit.Test

/** Golden-vector tests for the Base58 codec. */
class Base58Test {

    @Test
    fun `empty input encodes to empty string`() {
        assertThat(Base58.encode(ByteArray(0))).isEmpty()
    }

    @Test
    fun `single leading zero byte encodes to 1`() {
        assertThat(Base58.encode(byteArrayOf(0))).isEqualTo("1")
    }

    @Test
    fun `all-zero bytes encode to all ones`() {
        assertThat(Base58.encode(ByteArray(4) { 0 })).isEqualTo("1111")
    }

    @Test
    fun `decode 1 yields single zero byte`() {
        assertThat(Base58.decode("1")).isEqualTo(byteArrayOf(0))
    }

    @Test
    fun `round trips program id`() {
        val programId = "J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs"
        val decoded = Base58.decode(programId)
        assertThat(decoded).hasLength(32)
        assertThat(Base58.encode(decoded)).isEqualTo(programId)
    }

    @Test
    fun `round trips arbitrary bytes`() {
        val bytes = ByteArray(64) { (it * 7 + 3).toByte() }
        assertThat(Base58.decode(Base58.encode(bytes))).isEqualTo(bytes)
    }

    @Test
    fun `decode rejects invalid character`() {
        assertThrows(IllegalArgumentException::class.java) {
            Base58.decode("0OIl")
        }
    }

    @Test
    fun `decode rejects character outside alphabet`() {
        assertThrows(IllegalArgumentException::class.java) {
            Base58.decode("J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs!")
        }
    }
}
