package network.sentinel.dvpn.core.sentinel

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.sentinel.crypto.Ed25519KeyPair
import network.sentinel.dvpn.core.sentinel.voucher.SignedVoucher
import network.sentinel.dvpn.core.sentinel.voucher.VoucherSigner
import org.junit.Test
import java.security.MessageDigest

/** Byte-layout and signature tests for channel voucher signing. */
class VoucherSignerTest {

    private val seed =
        hexToBytes("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    private val keyPair = Ed25519KeyPair(seed)
    private val channelPda = Pubkey.fromString("1PwMkSjnyugAZHdHvDsddETzPUAubPkeyWymT7Ercn6")

    @Test
    fun `message is eighty bytes`() {
        val message = VoucherSigner.channelMessage(channelPda, 1_700_000_000L, 123456uL)
        assertThat(message).hasLength(80)
    }

    @Test
    fun `message layout is domain, pda, openedAt, cumulative`() {
        val message = VoucherSigner.channelMessage(channelPda, 1_700_000_000L, 123456uL)
        val domain = MessageDigest.getInstance("SHA-256")
            .digest("sentinel-dvpn/channel-voucher/v1".toByteArray())
        assertThat(message.copyOfRange(0, 32)).isEqualTo(domain)
        assertThat(message.copyOfRange(32, 64)).isEqualTo(channelPda.bytes)
        // LE u64 openedAt = 1700000000
        assertThat(message.copyOfRange(64, 72))
            .isEqualTo(byteArrayOf(0x00, 0xf1.toByte(), 0x53, 0x65, 0, 0, 0, 0))
        // LE u64 cumulative = 123456 = 0x01E240
        assertThat(message.copyOfRange(72, 80))
            .isEqualTo(byteArrayOf(0x40, 0xe2.toByte(), 0x01, 0, 0, 0, 0, 0))
    }

    @Test
    fun `voucher signature verifies`() {
        val voucher: SignedVoucher = VoucherSigner.signChannelVoucher(
            keyPair = keyPair,
            channelPda = channelPda,
            openedAt = 1_700_000_000L,
            cumulative = 123456uL,
        )
        assertThat(voucher.cumulative).isEqualTo(123456uL)
        assertThat(voucher.signature).hasLength(64)
        val message = VoucherSigner.channelMessage(channelPda, 1_700_000_000L, 123456uL)
        assertThat(Ed25519.verify(keyPair.publicKey.bytes, message, voucher.signature)).isTrue()
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
