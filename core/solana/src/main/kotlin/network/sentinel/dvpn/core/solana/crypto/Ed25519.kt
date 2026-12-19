package network.sentinel.dvpn.core.solana.crypto

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.math.BigInteger

/**
 * Ed25519 signing, verification and public-key derivation backed by
 * BouncyCastle, plus the Solana-specific curve-membership check used for
 * Program Derived Addresses (PDAs must be OFF the ed25519 curve).
 */
object Ed25519 {

    private val P: BigInteger = BigInteger.TWO.pow(255).subtract(BigInteger.valueOf(19))
    private val D: BigInteger = BigInteger.valueOf(-121665)
        .multiply(BigInteger.valueOf(121666).modInverse(P))
        .mod(P)

    /** Signs [message] with the 32-byte ed25519 [seed] (private key). */
    fun sign(seed: ByteArray, message: ByteArray): ByteArray {
        require(seed.size == 32) { "ed25519 seed must be 32 bytes, was ${seed.size}" }
        val signer = Ed25519Signer()
        signer.init(true, Ed25519PrivateKeyParameters(seed, 0))
        signer.update(message, 0, message.size)
        return signer.generateSignature()
    }

    /**
     * Verifies a 64-byte ed25519 [signature] over [message] against the raw
     * 32-byte compressed [publicKey].
     */
    fun verify(publicKey: ByteArray, message: ByteArray, signature: ByteArray): Boolean {
        if (publicKey.size != 32 || signature.size != 64) return false
        return try {
            val verifier = Ed25519Signer()
            verifier.init(false, Ed25519PublicKeyParameters(publicKey, 0))
            verifier.update(message, 0, message.size)
            verifier.verifySignature(signature)
        } catch (e: Exception) {
            false
        }
    }

    /** Derives the raw 32-byte compressed public key from a 32-byte [seed]. */
    fun derivePublicKey(seed: ByteArray): ByteArray {
        require(seed.size == 32) { "ed25519 seed must be 32 bytes, was ${seed.size}" }
        return Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded
    }

    /**
     * Checks whether 32 raw bytes can be interpreted as a point on the ed25519
     * curve. Solana PDAs are found by iterating bump seeds until the resulting
     * address is NOT on the curve, so this check must match Solana's exact
     * semantics:
     *
     *  - interpret the little-endian bytes as the y coordinate, clearing the
     *    top bit of byte 31 (the sign bit),
     *  - reject non-canonical encodings (y >= p),
     *  - recover x via x^2 = (y^2 - 1) / (d*y^2 + 1) and require the result to
     *    be a quadratic residue (x^((p-1)/2) == 1), which includes x == 0,
     *  - but reject the special case x == 0 with the sign bit set (Solana
     *    treats that encoding as invalid, not on curve).
     */
    fun isOnCurve(bytes: ByteArray): Boolean {
        if (bytes.size != 32) return false
        // Little-endian y with bit 255 (sign bit, MSB of byte 31) cleared.
        val yBytes = bytes.copyOf()
        yBytes[31] = (yBytes[31].toInt() and 0x7f).toByte()
        val y = BigInteger(1, yBytes.reversedArray())
        if (y >= P) return false // non-canonical encoding
        val y2 = y.multiply(y).mod(P)
        val u = y2.subtract(BigInteger.ONE).mod(P) // y^2 - 1
        val v = D.multiply(y2).add(BigInteger.ONE).mod(P) // d*y^2 + 1
        val x2 = u.multiply(v.modPow(P.subtract(BigInteger.TWO), P)).mod(P)
        // x exists iff x2 is a quadratic residue (or zero).
        val exponent = P.subtract(BigInteger.ONE).divide(BigInteger.TWO)
        val residue = x2.modPow(exponent, P)
        if (residue != BigInteger.ONE) return false
        if (x2.signum() == 0) {
            // x == 0 is only a valid point when the sign bit is not set.
            val signBitSet = (bytes[31].toInt() and 0x80) != 0
            return !signBitSet
        }
        return true
    }
}
