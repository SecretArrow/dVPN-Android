package network.sentinel.dvpn.core.sentinel.voucher

import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.sentinel.crypto.Ed25519KeyPair
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

/**
 * A channel voucher and its ed25519 signature.
 *
 * @param cumulative total consumed base units the voucher attests to.
 * @param signature 64-byte ed25519 signature over the domain-prefixed message.
 */
data class SignedVoucher(
    val cumulative: ULong,
    val signature: ByteArray,
) {
    override fun equals(other: Any?): Boolean =
        other is SignedVoucher &&
            cumulative == other.cumulative &&
            signature.contentEquals(other.signature)

    override fun hashCode(): Int = 31 * cumulative.hashCode() + signature.contentHashCode()
}

/**
 * Signing of Sentinel channel vouchers, byte-compatible with the official Go
 * SDK (`voucher` module).
 */
object VoucherSigner {

    /** sha256("sentinel-dvpn/channel-voucher/v1"). */
    val CHANNEL_DOMAIN: ByteArray =
        MessageDigest.getInstance("SHA-256").digest("sentinel-dvpn/channel-voucher/v1".toByteArray())

    /**
     * Builds the 80-byte voucher message:
     * `domain[32] || channelPda[32] || LE u64(openedAt) || LE u64(cumulative)`.
     */
    fun channelMessage(channelPda: Pubkey, openedAt: Long, cumulative: ULong): ByteArray {
        val out = ByteArrayOutputStream(80)
        out.write(CHANNEL_DOMAIN)
        out.write(channelPda.bytes)
        var opened = openedAt
        repeat(8) {
            out.write((opened and 0xff).toInt())
            opened = opened shr 8
        }
        var value = cumulative
        repeat(8) {
            out.write((value and 0xffu).toInt())
            value = value shr 8
        }
        val message = out.toByteArray()
        require(message.size == 80) { "voucher message must be 80 bytes" }
        return message
    }

    /**
     * Signs a channel voucher for [channelPda] attesting the new [cumulative]
     * consumed amount, using the wallet [keyPair].
     */
    fun signChannelVoucher(
        keyPair: Ed25519KeyPair,
        channelPda: Pubkey,
        openedAt: Long,
        cumulative: ULong,
    ): SignedVoucher = SignedVoucher(
        cumulative = cumulative,
        signature = keyPair.sign(channelMessage(channelPda, openedAt, cumulative)),
    )
}
