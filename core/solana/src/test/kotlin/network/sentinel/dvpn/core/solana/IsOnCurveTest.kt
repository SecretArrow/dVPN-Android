package network.sentinel.dvpn.core.solana

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.solana.model.Pubkey
import org.junit.Test

/** Curve-membership tests for the PDA validity check. */
class IsOnCurveTest {

    @Test
    fun `system program is on curve`() {
        assertThat(Ed25519.isOnCurve(Pubkey.SYSTEM.bytes)).isTrue()
    }

    @Test
    fun `golden config PDA is off curve`() {
        val pda = Pubkey.fromString("Cu5vofxVQgZXRVwfBqApw84ZWy1hjhDmHkznyDr6TRiQ")
        assertThat(Ed25519.isOnCurve(pda.bytes)).isFalse()
    }

    @Test
    fun `golden node PDA is off curve`() {
        val pda = Pubkey.fromString("1PwMkSjnyugAZHdHvDsddETzPUAubPkeyWymT7Ercn6")
        assertThat(Ed25519.isOnCurve(pda.bytes)).isFalse()
    }

    @Test
    fun `rfc8032 public keys are on curve`() {
        val pub = hexToBytes("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
        assertThat(Ed25519.isOnCurve(pub)).isTrue()
    }

    @Test
    fun `wrong length input is not on curve`() {
        assertThat(Ed25519.isOnCurve(ByteArray(31))).isFalse()
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
