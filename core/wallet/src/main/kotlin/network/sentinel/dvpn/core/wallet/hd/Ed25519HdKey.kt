package network.sentinel.dvpn.core.wallet.hd

import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.solana.model.Pubkey

import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * SLIP-10 hierarchical deterministic derivation for the ed25519 curve
 * (hardened-only, as required by the curve spec).
 *
 * Solana uses the path `m/44'/501'/0'/0'` by convention ( slip-44 coin 501 ).
 */
object Ed25519HdKey {

    /** SLIP-10 ed25519 master key generation key material. */
    private const val MASTER_HMAC_KEY = "ed25519 seed"

    /** BIP32/SLIP-10 hardened index offset. */
    private const val HARDENED_OFFSET = 0x80000000L

    /** Solana default derivation path (all levels hardened). */
    const val SOLANA_PATH = "m/44'/501'/0'/0'"

    /** Ed25519 private key (seed) length in bytes. */
    private const val KEY_LEN = 32

    /** HMAC-SHA512 output length in bytes. */
    private const val HMAC_LEN = 512 / 8

    /**
     * Computes the SLIP-10 ed25519 master key from a BIP39 seed.
     *
     * @return (master private key 32 bytes, master chain code 32 bytes).
     */
    fun masterKeyFromSeed(seed: ByteArray): Pair<ByteArray, ByteArray> {
        val i = hmacSha512(MASTER_HMAC_KEY.toByteArray(Charsets.US_ASCII), seed)
        return Pair(i.copyOfRange(0, KEY_LEN), i.copyOfRange(KEY_LEN, HMAC_LEN))
    }

    /**
     * Derives the private key at [path] (e.g. `"m/44'/501'/0'/0'"`).
     *
     * Every level must be hardened (`'`); ed25519 SLIP-10 does not support
     * non-hardened derivation.
     *
     * @throws IllegalArgumentException if the path is malformed or contains a
     * non-hardened step.
     */
    fun derivePath(seed: ByteArray, path: String): ByteArray {
        var (key, chainCode) = masterKeyFromSeed(seed)
        val steps = parsePath(path)
        if (steps.isEmpty()) {
            throw IllegalArgumentException("derivation path must have at least one step: '$path'")
        }
        for (index in steps) {
            val child = hmacSha512(
                chainCode,
                byteArrayOf(0) + key + uint32Be(index)
            )
            key = child.copyOfRange(0, KEY_LEN)
            chainCode = child.copyOfRange(KEY_LEN, HMAC_LEN)
            // SLIP-10 ed25519: unlike secp256k1, no validity check is required —
            // every 512-bit HMAC output yields a valid child scalar.
        }
        return key
    }

    /**
     * Derives the Solana keypair at [path] from a BIP39 [seed].
     *
     * @return (32-byte ed25519 private key, [Pubkey] public key).
     */
    fun deriveSolanaKeypair(seed: ByteArray, path: String = SOLANA_PATH): Pair<ByteArray, Pubkey> {
        val priv = derivePath(seed, path)
        val pub = Ed25519.derivePublicKey(priv)
        return Pair(priv, Pubkey.fromBytes(pub))
    }

    /**
     * Parses a derivation path like `m/44'/501'/0'/0'` into hardened indexes.
     *
     * @throws IllegalArgumentException for malformed paths or non-hardened
     * steps.
     */
    private fun parsePath(path: String): List<Long> {
        val trimmed = path.trim()
        require(trimmed.startsWith("m/") || trimmed == "m") { "path must start with 'm/': '$path'" }
        if (trimmed == "m") return emptyList()
        val parts = trimmed.removePrefix("m/").split('/')
        val indices = ArrayList<Long>(parts.size)
        for (part in parts) {
            if (part.isEmpty()) {
                throw IllegalArgumentException("empty step in derivation path '$path'")
            }
            val hardened = part.endsWith("'") || part.endsWith("h") || part.endsWith("H")
            if (!hardened) {
                throw IllegalArgumentException(
                    "ed25519 requires hardened derivation (missing '): '$path'"
                )
            }
            val number = part.dropLast(1)
            val index = number.toLongOrNull()
                ?: throw IllegalArgumentException("invalid index in derivation path '$path'")
            if (index < 0 || index > 0xFFFFFFFFL) {
                throw IllegalArgumentException("index out of range in derivation path '$path'")
            }
            indices.add(index)
        }
       return indices.map { it or HARDENED_OFFSET }
    }

    private fun uint32Be(value: Long): ByteArray = byteArrayOf(
        ((value ushr 24) and 0xFF).toByte(),
        ((value ushr 16) and 0xFF).toByte(),
        ((value ushr 8) and 0xFF).toByte(),
        (value and 0xFF).toByte()
    )

    private fun hmacSha512(key: ByteArray, data: ByteArray): ByteArray {
        val mac = Mac.getInstance("HmacSHA512")
        mac.init(SecretKeySpec(key, "HmacSHA512"))
        return mac.doFinal(data)
    }
}
