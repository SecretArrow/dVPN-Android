package network.sentinel.dvpn.core.sentinel.model

import network.sentinel.dvpn.core.solana.borsh.BorshReader
import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * Decoded Sentinel `channel` account (Anchor account data, 297 bytes total).
 *
 * Layout after the 8-byte Anchor discriminator:
 * `channel_id[32] || owner[32] || node[32] || opener[32] || mode u8 ||
 *  voucher_signer[32] || rate_per_hour u64 || stream_base u64 ||
 *  stream_started_at i64 || escrow u64 || redeemed u64 || opened_at i64 ||
 *  close_started_at i64 || status u8 || rent_recipient[32] ||
 *  node_opened_at i64 || bump u8 || reserved[32]`.
 */
data class ChannelInfo(
    val pda: Pubkey,
    val channelId: ByteArray,
    val owner: Pubkey,
    val node: Pubkey,
    val opener: Pubkey,
    val mode: UByte,
    val voucherSigner: Pubkey,
    val ratePerHour: ULong,
    val streamBase: ULong,
    val streamStartedAt: Long,
    val escrow: ULong,
    val redeemed: ULong,
    val openedAt: Long,
    val closeStartedAt: Long,
    val status: UByte,
    val rentRecipient: Pubkey,
    val nodeOpenedAt: Long,
) {
    /** True while the channel is open and usable for sessions. */
    val isOpen: Boolean
        get() = status == STATUS_OPEN

    /** True while the channel is in the delayed closing state. */
    val isClosing: Boolean
        get() = status == STATUS_CLOSING

    override fun equals(other: Any?): Boolean =
        other is ChannelInfo &&
            pda == other.pda &&
            channelId.contentEquals(other.channelId) &&
            owner == other.owner &&
            node == other.node &&
            opener == other.opener &&
            mode == other.mode &&
            voucherSigner == other.voucherSigner &&
            ratePerHour == other.ratePerHour &&
            streamBase == other.streamBase &&
            streamStartedAt == other.streamStartedAt &&
            escrow == other.escrow &&
            redeemed == other.redeemed &&
            openedAt == other.openedAt &&
            closeStartedAt == other.closeStartedAt &&
            status == other.status &&
            rentRecipient == other.rentRecipient &&
            nodeOpenedAt == other.nodeOpenedAt

    override fun hashCode(): Int {
        var result = pda.hashCode()
        result = 31 * result + channelId.contentHashCode()
        result = 31 * result + owner.hashCode()
        result = 31 * result + node.hashCode()
        result = 31 * result + opener.hashCode()
        result = 31 * result + mode.hashCode()
        result = 31 * result + voucherSigner.hashCode()
        result = 31 * result + ratePerHour.hashCode()
        result = 31 * result + streamBase.hashCode()
        result = 31 * result + streamStartedAt.hashCode()
        result = 31 * result + escrow.hashCode()
        result = 31 * result + redeemed.hashCode()
        result = 31 * result + openedAt.hashCode()
        result = 31 * result + closeStartedAt.hashCode()
        result = 31 * result + status.hashCode()
        result = 31 * result + rentRecipient.hashCode()
        result = 31 * result + nodeOpenedAt.hashCode()
        return result
    }

    companion object {
        /** Total serialized account size including the Anchor discriminator. */
        const val ACCOUNT_DATA_SIZE = 297

        const val STATUS_OPEN: UByte = 0u
        const val STATUS_CLOSING: UByte = 1u

        /**
         * Decodes a Sentinel channel account.
         *
         * @throws IllegalArgumentException when the data is too short for the
         * fixed channel layout.
         */
        fun decode(pda: Pubkey, data: ByteArray): ChannelInfo {
            require(data.size >= ACCOUNT_DATA_SIZE) {
                "channel account data must be $ACCOUNT_DATA_SIZE bytes, was ${data.size}"
            }
            val reader = BorshReader(data)
            reader.bytes(8) // Anchor discriminator
            val channelId = reader.bytes(32)
            val owner = Pubkey.fromBytes(reader.bytes(32))
            val node = Pubkey.fromBytes(reader.bytes(32))
            val opener = Pubkey.fromBytes(reader.bytes(32))
            val mode = reader.u8().toUByte()
            val voucherSigner = Pubkey.fromBytes(reader.bytes(32))
            val ratePerHour = reader.u64()
            val streamBase = reader.u64()
            val streamStartedAt = reader.i64()
            val escrow = reader.u64()
            val redeemed = reader.u64()
            val openedAt = reader.i64()
            val closeStartedAt = reader.i64()
            val status = reader.u8().toUByte()
            val rentRecipient = Pubkey.fromBytes(reader.bytes(32))
            val nodeOpenedAt = reader.i64()
            val bump = reader.u8()
            val reserved = reader.bytes(32)
            // Trailing fields (bump, reserved) are validated for presence by
            // the size check above; values are not used by the client.
            require(bump in 0..255)
            require(reserved.size == 32)
            return ChannelInfo(
                pda = pda,
                channelId = channelId,
                owner = owner,
                node = node,
                opener = opener,
                mode = mode,
                voucherSigner = voucherSigner,
                ratePerHour = ratePerHour,
                streamBase = streamBase,
                streamStartedAt = streamStartedAt,
                escrow = escrow,
                redeemed = redeemed,
                openedAt = openedAt,
                closeStartedAt = closeStartedAt,
                status = status,
                rentRecipient = rentRecipient,
                nodeOpenedAt = nodeOpenedAt,
            )
        }
    }
}
