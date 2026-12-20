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

    /** Serialized size of a `node` account, discriminator included. */
    const val NODE_DATA_SIZE: Long = 337L

    /** Serialized size of a `channel` account, discriminator included. */
    const val CHANNEL_DATA_SIZE: Long = 297L

    val OPEN_CHANNEL: ByteArray = hexToBytes("5b2dfd478ca66b6d")
    val FUND_CHANNELS: ByteArray = hexToBytes("bbf382baf9c6c33d")
    val START_CLOSE_CHANNEL: ByteArray = hexToBytes("5850cac5fbd3ab6d")
    val CLOSE_CHANNEL: ByteArray = hexToBytes("006824014200679d")
    val REDEEM_CHANNEL_VOUCHERS: ByteArray = hexToBytes("74d5f50fb0a75e7c")

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
