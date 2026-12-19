package network.sentinel.dvpn.core.sentinel.crypto

import network.sentinel.dvpn.core.solana.base58.Base58
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.solana.model.Pubkey
import java.util.Base64

/**
 * An ed25519 keypair held as a raw 32-byte seed.
 *
 * The seed stays in memory in plain form; call [zeroize] as soon as signing is
 * no longer needed. [toString] never exposes secret material.
 */
class Ed25519KeyPair(seed: ByteArray) : network.sentinel.dvpn.core.solana.transaction.TxSigner {

    /** Raw 32-byte ed25519 seed. Do not log or serialize. */
    val seed: ByteArray = seed.copyOf().also {
        require(it.size == 32) { "ed25519 seed must be 32 bytes, was ${it.size}" }
    }

    override val publicKey: Pubkey = Pubkey.fromBytes(Ed25519.derivePublicKey(seed))

    override fun sign(message: ByteArray): ByteArray = Ed25519.sign(seed, message)

    /** Signs [message] and returns the standard Base64-encoded signature. */
    fun signBase64(message: ByteArray): String =
        Base64.getEncoder().encodeToString(sign(message))

    override fun toString(): String = "Ed25519KeyPair(${publicKey.toBase58()})"

    /** Overwrites the seed with zeros. The keypair is unusable afterwards. */
    fun zeroize() {
        seed.fill(0)
    }
}
