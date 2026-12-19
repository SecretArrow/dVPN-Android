package network.sentinel.dvpn.core.sentinel.program

/**
 * Anchor account discriminants and account sizes of the Sentinel dVPN
 * program. Discriminants are `sha256("global:<name>")[0..8]` reversed.
 */
object AccountDiscriminants {

    /** Serialized size of a `node` account, discriminator included. */
    const val NODE_DATA_SIZE: Long = 337L

    /** Serialized size of a `channel` account, discriminator included. */
    const val CHANNEL_DATA_SIZE: Long = 297L

    val OPEN_CHANNEL: ByteArray = hexToBytes("6d6ba68c47fd2d5b")
    val FUND_CHANNELS: ByteArray = hexToBytes("3dc3c6f9ba82f3bb")
    val START_CLOSE_CHANNEL: ByteArray = hexToBytes("6dabd3fbc5ca5058")
    val CLOSE_CHANNEL: ByteArray = hexToBytes("9d67004201246800")
    val REDEEM_CHANNEL_VOUCHERS: ByteArray = hexToBytes("7c5ea7b00ff5d574")

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
