package network.sentinel.dvpn.core.solana.transaction

import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * A transaction signer: something that owns an ed25519 keypair and can sign
 * raw message bytes, such as a wallet keypair or a remote signer.
 */
interface TxSigner {
    /** Public key whose signature this signer produces. */
    val publicKey: Pubkey

    /** Signs [message] and returns the 64-byte ed25519 signature. */
    fun sign(message: ByteArray): ByteArray
}
