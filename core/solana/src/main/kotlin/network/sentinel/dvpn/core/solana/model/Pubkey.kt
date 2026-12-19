package network.sentinel.dvpn.core.solana.model

import network.sentinel.dvpn.core.solana.base58.Base58
import java.util.Arrays

/**
 * A 32-byte Solana public key (account address).
 *
 * Equality, hashing and [toString] are based on the key content, so Pubkeys can
 * be used safely as map keys. [toString] returns the Base58 representation.
 */
class Pubkey private constructor(val bytes: ByteArray) {

    init {
        require(bytes.size == BYTES) { "Pubkey must be $BYTES bytes, was ${bytes.size}" }
    }

    override fun equals(other: Any?): Boolean =
        other is Pubkey && bytes.contentEquals(other.bytes)

    override fun hashCode(): Int = Arrays.hashCode(bytes)

    override fun toString(): String = Base58.encode(bytes)

    fun toBase58(): String = Base58.encode(bytes)

    companion object {
        const val BYTES = 32

        /** The Solana System Program account. */
        val SYSTEM = fromString("11111111111111111111111111111111")

        /**
         * Parses a Base58-encoded public key.
         *
         * @throws IllegalArgumentException if [value] is not valid Base58 or does
         * not decode to exactly 32 bytes.
         */
        fun fromString(value: String): Pubkey {
            val decoded = try {
                Base58.decode(value)
            } catch (e: IllegalArgumentException) {
                throw IllegalArgumentException("invalid base58 pubkey '$value': ${e.message}", e)
            }
            require(decoded.size == BYTES) {
                "pubkey '$value' must decode to $BYTES bytes, was ${decoded.size}"
            }
            return Pubkey(decoded)
        }

        /** Wraps 32 raw bytes into a Pubkey. */
        fun fromBytes(bytes: ByteArray): Pubkey {
            require(bytes.size == BYTES) {
                "pubkey must be $BYTES bytes, was ${bytes.size}"
            }
            return Pubkey(bytes.copyOf())
        }
    }
}
