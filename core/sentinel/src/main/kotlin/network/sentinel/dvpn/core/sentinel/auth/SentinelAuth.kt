package network.sentinel.dvpn.core.sentinel.auth

import network.sentinel.dvpn.core.solana.base58.Base58
import network.sentinel.dvpn.core.sentinel.crypto.Ed25519KeyPair
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Request signing for the Sentinel node HTTP API, byte-compatible with the
 * official Go SDK (`auth/request.go`).
 *
 * The pre-domain message is:
 * ```
 * u8(len(method)) || method.ascii
 * || LE u16(len(path)) || path.ascii
 * || LE u64(timestamp)
 * || nonce[16]
 * || sha256(body)[32]
 * ```
 * The signed bytes are `domain32 || message` where
 * `domain32 = sha256("sentinel-dvpn/api-request/v1")`.
 *
 * Note: the Go SDK signs the PATH WITHOUT the query string.
 */
object SentinelAuth {

    /** sha256("sentinel-dvpn/api-request/v1"). */
    val REQUEST_DOMAIN: ByteArray =
        MessageDigest.getInstance("SHA-256").digest("sentinel-dvpn/api-request/v1".toByteArray())

    /**
     * Builds the pre-domain message bytes for an authenticated request.
     *
     * @param method HTTP method, for example "POST".
     * @param path URL path only, without query string.
     * @param body raw request body bytes (empty for GET/DELETE).
     * @param timestampSeconds unix timestamp in seconds.
     * @param nonce exactly 16 random bytes.
     */
    fun buildRequestMessage(
        method: String,
        path: String,
        body: ByteArray,
        timestampSeconds: Long,
        nonce: ByteArray,
    ): ByteArray {
        require(nonce.size == 16) { "nonce must be 16 bytes, was ${nonce.size}" }
        val methodBytes = method.toByteArray(Charsets.US_ASCII)
        val pathBytes = path.toByteArray(Charsets.US_ASCII)
        require(methodBytes.size <= 255) { "method too long" }
        require(pathBytes.size <= 0xffff) { "path too long" }

        val out = ByteArrayOutputStream(
            1 + methodBytes.size + 2 + pathBytes.size + 8 + 16 + 32,
        )
        out.write(methodBytes.size)
        out.write(methodBytes)
        // LE u16 path length.
        out.write(pathBytes.size and 0xff)
        out.write((pathBytes.size shr 8) and 0xff)
        out.write(pathBytes)
        // LE u64 timestamp.
        var timestamp = timestampSeconds
        repeat(8) {
            out.write((timestamp and 0xff).toInt())
            timestamp = timestamp shr 8
        }
        out.write(nonce)
        out.write(MessageDigest.getInstance("SHA-256").digest(body))
        return out.toByteArray()
    }

    /**
     * Produces the `X-Sentinel-*` authentication headers for a request.
     *
     * @param keyPair the wallet keypair authenticating the request.
     * @param method HTTP method of the request.
     * @param pathAndQuery path with optional query string; the query is
     * stripped before signing (Go SDK behavior).
     * @param body raw request body bytes.
     * @param nowMillis current wall clock in milliseconds; the signed
     * timestamp is `nowMillis / 1000` in seconds.
     */
    fun signedHeaders(
        keyPair: Ed25519KeyPair,
        method: String,
        pathAndQuery: String,
        body: ByteArray,
        nowMillis: Long = System.currentTimeMillis(),
    ): Map<String, String> {
        val path = pathAndQuery.substringBefore('?')
        val timestampSeconds = nowMillis / 1000
        val nonce = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val message = buildRequestMessage(method, path, body, timestampSeconds, nonce)
        val signedBytes = REQUEST_DOMAIN + message
        val signature = keyPair.sign(signedBytes)
        return mapOf(
            "X-Sentinel-Signer" to keyPair.publicKey.toBase58(),
            "X-Sentinel-Nonce" to Base64.getEncoder().encodeToString(nonce),
            "X-Sentinel-Signature" to Base64.getEncoder().encodeToString(signature),
            "X-Sentinel-Timestamp" to timestampSeconds.toString(),
        )
    }
}
