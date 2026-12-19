package network.sentinel.dvpn.core.solana.pda

import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.solana.model.Pubkey
import java.security.MessageDigest

/**
 * Solana Program Derived Address helpers.
 *
 * A PDA is `sha256(seeds… || programId || bump)` found by iterating the bump
 * seed from 255 downwards until the resulting hash is NOT a valid ed25519
 * curve point (off-curve), which guarantees no private key can sign for it.
 */
object Pda {

    private const val MAX_SEED_LENGTH = 32

    /**
     * Finds the canonical PDA for [seeds] under [programId] together with its
     * bump seed.
     *
     * @throws IllegalArgumentException if any seed is longer than 32 bytes or
     * the concatenated seeds exceed Solana's limits.
     */
    fun findProgramAddress(seeds: List<ByteArray>, programId: Pubkey): Pair<Pubkey, Int> {
        seeds.forEach { seed ->
            require(seed.size <= MAX_SEED_LENGTH) {
                "seed too long: ${seed.size} bytes (max $MAX_SEED_LENGTH)"
            }
        }
        val digest = MessageDigest.getInstance("SHA-256")
        for (bump in 255 downTo 0) {
            val hash = digest.digest {
                seeds.forEach { seed -> update(seed) }
                update(programId.bytes)
                update(byteArrayOf(bump.toByte()))
            }
            if (!Ed25519.isOnCurve(hash)) {
                return Pair(Pubkey.fromBytes(hash), bump)
            }
        }
        throw IllegalStateException(
            "unable to find program derived address for seeds under $programId"
        )
    }

    /** Computes `sha256(seeds || programId || bumpSeed)` for a known [bump]. */
    fun createProgramAddress(seeds: List<ByteArray>, programId: Pubkey, bump: Int): Pubkey {
        require(bump in 0..255) { "bump must be in 0..255, was $bump" }
        val digest = MessageDigest.getInstance("SHA-256")
        seeds.forEach { digest.update(it) }
        digest.update(programId.bytes)
        digest.update(byteArrayOf(bump.toByte()))
        return Pubkey.fromBytes(digest.digest())
    }
}

private fun MessageDigest.digest(block: MessageDigest.() -> Unit): ByteArray {
    block()
    return digest()
}
