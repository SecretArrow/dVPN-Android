package network.sentinel.dvpn.core.sentinel

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.sentinel.crypto.Ed25519KeyPair
import network.sentinel.dvpn.core.sentinel.nodeapi.NodeApiClient
import network.sentinel.dvpn.core.sentinel.nodeapi.SentinelApiException
import network.sentinel.dvpn.core.sentinel.voucher.SignedVoucher
import network.sentinel.dvpn.core.sentinel.voucher.VoucherSigner
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.util.Base64

/** MockWebServer-driven tests for the Sentinel node REST client. */
class NodeApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: NodeApiClient
    private lateinit var signer: Ed25519KeyPair
    private val channel = Pubkey.fromString("1PwMkSjnyugAZHdHvDsddETzPUAubPkeyWymT7Ercn6")

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = NodeApiClient()
        signer = Ed25519KeyPair(
            hexToBytes("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60")
        )
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun uri() = server.url("/").toString().trimEnd('/')

    @Test
    fun `health parses ok status`() = runTest {
        server.enqueue(
            MockResponse().setBody("""{"status":"ok","version":"1.2.3"}""")
        )
        val result = client.health(uri())
        assertThat(result.isSuccess).isTrue()
        val health = result.getOrThrow()
        assertThat(health.status).isEqualTo("ok")
        assertThat(health.version).isEqualTo("1.2.3")
        val recorded = server.takeRequest()
        assertThat(recorded.method).isEqualTo("GET")
        assertThat(recorded.path).isEqualTo("/v1/health")
    }

    @Test
    fun `openSession posts signed body with credential channel`() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """
                {"session_id":"abc","peer":{"id":"wg1","type":"wireguard",
                 "payload":{"addresses":["10.8.0.2/32"],"mtu":1420,"port":51820,
                 "public_key":"pk"}}}
                """.trimIndent()
            )
        )
        val result = client.openSession(
            uri = uri(),
            credentialType = "channel",
            channel = channel,
            peerPublicKeyBase64 = "cGF5bG9hZA==",
            signer = signer,
        )
        assertThat(result.isSuccess).isTrue()
        val response = result.getOrThrow()
        assertThat(response.sessionId).isEqualTo("abc")
        assertThat(response.peer.type).isEqualTo("wireguard")
        assertThat(response.wireguardPeer()!!.port).isEqualTo(51820)

        val recorded = server.takeRequest()
        assertThat(recorded.method).isEqualTo("POST")
        assertThat(recorded.path).isEqualTo("/v1/sessions")
        assertThat(recorded.getHeader("X-Sentinel-Signer")).isNotEmpty()
        assertThat(recorded.getHeader("X-Sentinel-Nonce")).isNotEmpty()
        assertThat(recorded.getHeader("X-Sentinel-Signature")).isNotEmpty()
        val body = recorded.body.readUtf8()
        assertThat(body).contains("\"channel\":\"${channel.toBase58()}\"")
        assertThat(body).contains("\"public_key\":\"cGF5bG9hZA==\"")
    }

    @Test
    fun `error responses map to SentinelApiException`() = runTest {
        server.enqueue(
            MockResponse().setResponseCode(402)
                .setBody("""{"error":{"code":"insufficient_escrow","message":"need more"}}""")
        )
        val result = client.openSession(
            uri = uri(),
            credentialType = "channel",
            channel = channel,
            peerPublicKeyBase64 = "cGF5bG9hZA==",
            signer = signer,
        )
        assertThat(result.isFailure).isTrue()
        val exception = result.exceptionOrNull() as SentinelApiException
        assertThat(exception.httpStatus).isEqualTo(402)
        assertThat(exception.code).isEqualTo("insufficient_escrow")
        assertThat(exception.message).isEqualTo("need more")
    }

    @Test
    fun `closeSession issues DELETE with auth`() = runTest {
        server.enqueue(MockResponse().setResponseCode(204))
        val result = client.closeSession(uri(), "abc", signer)
        assertThat(result.isSuccess).isTrue()
        val recorded = server.takeRequest()
        assertThat(recorded.method).isEqualTo("DELETE")
        assertThat(recorded.path).isEqualTo("/v1/sessions/abc")
        assertThat(recorded.getHeader("X-Sentinel-Signer")).isNotEmpty()
    }

    @Test
    fun `postVoucher sends cumulative and base64 signature`() = runTest {
        server.enqueue(MockResponse().setResponseCode(200).setBody("{}"))
        val voucher: SignedVoucher = VoucherSigner.signChannelVoucher(
            keyPair = signer,
            channelPda = channel,
            openedAt = 1_700_000_000L,
            cumulative = 500u,
        )
        val result = client.postVoucher(uri(), channel, voucher, signer)
        assertThat(result.isSuccess).isTrue()
        val recorded = server.takeRequest()
        assertThat(recorded.method).isEqualTo("POST")
        assertThat(recorded.path).isEqualTo("/v1/channels/${channel.toBase58()}/vouchers")
        val body = recorded.body.readUtf8()
        assertThat(body).contains("\"cumulative\":500")
        assertThat(body).contains(
            "\"signature\":\"${Base64.getEncoder().encodeToString(voucher.signature)}\""
        )
    }

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
