package network.sentinel.dvpn.core.sentinel.program

/**
 * Anchor instruction discriminants and account sizes of the Sentinel dVPN
 * program. Instruction discriminants are the FORWARD first 8 bytes of
 * `sha256("global:<snake_case_name>")`.
 *
 * Verified against devnet: the deployed program (J52dyXW…) dispatches on
 * the forward bytes — e.g. `sha256("global:open_channel")[0..8]` =
 * `5b2dfd478ca66b6d`, and live `open_channel` transactions carry exactly
 * that prefix. An earlier revision used the byte-REVERSED discriminants,
 * which the program rejects with `InstructionFallbackNotFound` (error
 * 101) before any account validation runs.
 */
object AccountDiscriminants {

    /**
     * Serialized size of a `user` account per the Anchor IDL:
     * disc 8 + owner 32 + balance u64 8 + open_channels u32 4 +
     * rent_recipient 32 + bump 1 + reserved 32 = 117.
     */
    const val USER_DATA_SIZE: Long = 117L

    /**
     * Serialized size of a `node` account per the Anchor IDL:
     * disc 8 + node_id 32 + owner 32 + status 1 + listed_at 8 +
     * channel_price_per_gb 8 + channel_price_per_hour 8 + lease_price_per_hour 8 +
     * protocols 4 + country 2 + uri_len 1 + uri 128 + bond 8 + revenue 8 +
     * fees_accrued 8 + rent_recipient 32 + opened_at 8 + bump 1 + reserved 32.
     */
    const val NODE_DATA_SIZE: Long = 337L

    /**
     * Serialized size of a `channel` account per the Anchor IDL:
     * disc 8 + channel_id 32 + owner 32 + node 32 + opener 32 + mode 1 +
     * voucher_signer 32 + rate_per_hour 8 + stream_base 8 + stream_started_at 8 +
     * escrow 8 + redeemed 8 + opened_at 8 + close_started_at 8 + status 1 +
     * rent_recipient 32 + node_opened_at 8 + bump 1 + reserved 32 = 299.
     *
     * Live-verified on devnet: the program holds thousands of channel
     * accounts of exactly 299 bytes (and zero of the previously assumed
     * 297) — the old constant made the dataSize filter match nothing.
     */
    const val CHANNEL_DATA_SIZE: Long = 299L

    val OPEN_CHANNEL: ByteArray = hexToBytes("5b2dfd478ca66b6d")
    val FUND_CHANNELS: ByteArray = hexToBytes("bbf382baf9c6c33d")
    val START_CLOSE_CHANNEL: ByteArray = hexToBytes("5850cac5fbd3ab6d")
    val CLOSE_CHANNEL: ByteArray = hexToBytes("006824014200679d")
    val REDEEM_CHANNEL_VOUCHERS: ByteArray = hexToBytes("74d5f50fb0a75e7c")
    val WITHDRAW_USER_BALANCE: ByteArray = hexToBytes("b0d5929a9bc4aba6")

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
