package network.sentinel.dvpn.core.sentinel

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.solana.base58.Base58
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.sentinel.auth.SentinelAuth
import network.sentinel.dvpn.core.sentinel.crypto.Ed25519KeyPair
import org.junit.Test
import java.security.MessageDigest
import java.util.Base64

/**
 * Byte-layout and signature tests for the Sentinel request auth scheme,
 * mirroring the Go SDK's `auth/request.go`.
 */
class SentinelAuthTest {

    /** RFC 8032 vector 1 keypair. */
    private val seed =
        hexToBytes("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
    private val keyPair = Ed25519KeyPair(seed)
    private val publicKey = Pubkey.fromBytes(
        hexToBytes("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a")
    )

    @Test
    fun `signedHeaders returns the four sentinel headers`() {
        val headers = SentinelAuth.signedHeaders(
            keyPair = keyPair,
            method = "POST",
            pathAndQuery = "/v1/sessions?x=1",
            body = ByteArray(0),
            nowMillis = 1_700_000_000_000,
        )
        assertThat(headers).containsKey("X-Sentinel-Signer")
        assertThat(headers).containsKey("X-Sentinel-Nonce")
        assertThat(headers).containsKey("X-Sentinel-Signature")
        assertThat(headers).containsKey("X-Sentinel-Timestamp")
        assertThat(headers).hasSize(4)
        assertThat(headers["X-Sentinel-Timestamp"]).isEqualTo("1700000000")
    }

    @Test
    fun `signedHeaders nonce decodes to sixteen bytes`() {
        val headers = SentinelAuth.signedHeaders(
            keyPair = keyPair,
            method = "POST",
            pathAndQuery = "/v1/sessions?x=1",
            body = ByteArray(0),
            nowMillis = 1_700_000_000_000,
        )
        val nonce = Base64.getDecoder().decode(headers.getValue("X-Sentinel-Nonce"))
        assertThat(nonce).hasLength(16)
    }

    @Test
    fun `signedHeaders signer is base58 public key`() {
        val headers = SentinelAuth.signedHeaders(
            keyPair = keyPair,
            method = "POST",
            pathAndQuery = "/v1/sessions?x=1",
            body = ByteArray(0),
            nowMillis = 1_700_000_000_000,
        )
        assertThat(headers.getValue("X-Sentinel-Signer"))
            .isEqualTo(Base58.encode(publicKey.bytes))
    }

    @Test
    fun `signature verifies against rebuilt message with query stripped`() {
        val headers = SentinelAuth.signedHeaders(
            keyPair = keyPair,
            method = "POST",
            pathAndQuery = "/v1/sessions?x=1",
            body = ByteArray(0),
            nowMillis = 1_700_000_000_000,
        )
        val nonce = Base64.getDecoder().decode(headers.getValue("X-Sentinel-Nonce"))
        // Rebuild: path WITHOUT the query string.
        val message = SentinelAuth.buildRequestMessage(
            method = "POST",
            path = "/v1/sessions",
            body = ByteArray(0),
            timestampSeconds = 1_700_000_000L,
            nonce = nonce,
        )
        val signature = Base64.getDecoder().decode(headers.getValue("X-Sentinel-Signature"))
        assertThat(
            Ed25519.verify(publicKey.bytes, SentinelAuth.REQUEST_DOMAIN + message, signature),
        ).isTrue()
    }

    @Test
    fun `buildRequestMessage golden layout`() {
        val nonce = ByteArray(16)
        val message = SentinelAuth.buildRequestMessage(
            method = "GET",
            path = "/v1/sessions",
            body = ByteArray(0),
            timestampSeconds = 1_700_000_000L,
            nonce = nonce,
        )
        // 1 + 3 + 2 + 12 + 8 + 16 + 32 = 74
        assertThat(message).hasLength(74)
        // u8 method length, "GET"
        assertThat(message[0].toInt() and 0xff).isEqualTo(3)
        assertThat(message.copyOfRange(1, 4)).isEqualTo("GET".toByteArray(Charsets.US_ASCII))
        // LE u16 path length = 12
        assertThat(message[4].toInt() and 0xff).isEqualTo(12)
        assertThat(message[5].toInt() and 0xff).isEqualTo(0)
        // path bytes
        assertThat(message.copyOfRange(6, 18))
            .isEqualTo("/v1/sessions".toByteArray(Charsets.US_ASCII))
        // LE u64 timestamp 1700000000 = 0x6553F100
        assertThat(message.copyOfRange(18, 26))
            .isEqualTo(
                byteArrayOf(0x00, 0xf1.toByte(), 0x53, 0x66, 0, 0, 0, 0)
            )
        // 16 zero nonce bytes
        assertThat(message.copyOfRange(26, 42)).isEqualTo(ByteArray(16))
        // sha256 of empty body
        val emptySha256 = MessageDigest.getInstance("SHA-256").digest(ByteArray(0))
        assertThat(message.copyOfRange(42, 74)).isEqualTo(emptySha256)
        assertThat(
            emptySha256.joinToString("") { "%02x".format(it) },
        ).isEqualTo(
            "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855"
        )
    }

    @Test
    fun `request domain is sha256 of the api-request domain string`() {
        val expected = MessageDigest.getInstance("SHA-256")
            .digest("sentinel-dvpn/api-request/v1".toByteArray())
        assertThat(SentinelAuth.REQUEST_DOMAIN).isEqualTo(expected)
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
