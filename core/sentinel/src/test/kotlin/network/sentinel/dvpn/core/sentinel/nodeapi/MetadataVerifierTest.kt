package network.sentinel.dvpn.core.sentinel.nodeapi

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.sentinel.model.SignedMetadataEnvelope
import network.sentinel.dvpn.core.solana.model.Pubkey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * Tests of [MetadataVerifier] against the protocol rules (§2):
 * signature over `domain ‖ sha256(payload)`, claim matching, time window
 * and the on-chain price cross-check.
 */
class MetadataVerifierTest {

    private val programId = Pubkey.fromString("J52dyXW3a6mkatvrQct3fo6dA9vqUtcsdBt5gGqrTBXs")
    private val ownerSeed = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val owner = Pubkey.fromBytes(Ed25519.derivePublicKey(ownerSeed))

    private lateinit var node: NodeInfo

    private val json = Json { encodeDefaults = false }

    @Before
    fun setUp() {
        node = NodeInfo(
            pda = Pubkey.fromString("Cu5vofxVQgZXRVwfBqApw84ZWy1hjhDmHkznyDr6TRiQ"),
            nodeId = ByteArray(32),
            owner = owner,
            status = NodeInfo.STATUS_LISTED,
            listedAt = 1_700_000_000L,
            channelPricePerGb = 50_000_000uL,
            channelPricePerHour = 100_000uL,
            leasePricePerHour = 80_000uL,
            protocols = 3u, // wireguard + v2ray
            country = "DE",
            uri = "https://node.example.com:443",
            bond = 10_000_000uL,
        )
    }

    /** Builds a signed envelope with overridable payload fields. */
    private fun signedEnvelope(
        operatorSeed: ByteArray = ownerSeed,
        now: Long = 1_700_000_500L,
        payloadMutator: (kotlinx.serialization.json.JsonObjectBuilder.() -> Unit)? = null,
    ): SignedMetadataEnvelope {
        val payload = buildJsonObject {
            put("version", 1)
            put("program_id", programId.toBase58())
            put("node", node.pda.toBase58())
            put("owner", node.owner.toBase58())
            put("operator", Pubkey.fromBytes(Ed25519.derivePublicKey(operatorSeed)).toBase58())
            put("issued_at", now - 60)
            put("expires_at", now + 600)
            putJsonObject("api") {
                put(
                    "urls",
                    kotlinx.serialization.json.buildJsonArray {
                        add(
                            kotlinx.serialization.json.JsonPrimitive(
                                "https://node.example.com:443",
                            ),
                        )
                    },
                )
            }
            putJsonObject("settlement") {
                putJsonObject("prices") {
                    put("channel_price_per_gb", node.channelPricePerGb.toLong())
                    put("channel_price_per_hour", node.channelPricePerHour.toLong())
                    put("lease_price_per_hour", node.leasePricePerHour.toLong())
                }
            }
            payloadMutator?.invoke(this)
        }
        val payloadBytes = json.encodeToString(
            kotlinx.serialization.json.JsonObject.serializer(),
            payload,
        ).toByteArray()
        val message = MetadataVerifier.NODE_METADATA_DOMAIN +
            MessageDigest.getInstance("SHA-256").digest(payloadBytes)
        val signature = Ed25519.sign(operatorSeed, message)
        return SignedMetadataEnvelope(
            payload = payload,
            signature = Base64.getEncoder().encodeToString(signature),
            signer = Pubkey.fromBytes(Ed25519.derivePublicKey(operatorSeed)).toBase58(),
        )
    }

    private fun verifyAt(
        envelope: SignedMetadataEnvelope,
        now: Long = 1_700_000_500L,
    ) = MetadataVerifier.verify(envelope, node, programId, nowUnixSeconds = now)

    @Test
    fun `valid metadata verifies and reports operator-is-owner`() {
        val result = verifyAt(signedEnvelope())
        assertTrue(result.toString(), result.isSuccess)
        val verified = result.getOrThrow()
        assertEquals(node.owner, verified.signerPublicKey)
        assertTrue(verified.operatorIsOwner)
        assertEquals(listOf("https://node.example.com:443"), verified.apiUrls)
    }

    @Test
    fun `wrong key signature is rejected`() {
        val envelope = signedEnvelope().let { it.copy(signer = programId.toBase58()) }
        val result = verifyAt(envelope)
        assertTrue(result.isFailure)
        assertTrue(
            result.exceptionOrNull() is MetadataVerificationException &&
                (result.exceptionOrNull() as MetadataVerificationException)
                    .reason is MetadataVerifier.Rejection.BadSignature,
        )
    }

    @Test
    fun `claim mismatch node is rejected`() {
        val envelope = signedEnvelope(
            payloadMutator = { put("node", Pubkey.fromString("11111111111111111111111111111111").toBase58()) },
        )
        val result = verifyAt(envelope)
        assertTrue(
            (result.exceptionOrNull() as? MetadataVerificationException)
                ?.reason is MetadataVerifier.Rejection.ClaimMismatch,
        )
    }

    @Test
    fun `claim mismatch program id is rejected`() {
        val envelope = signedEnvelope(
            payloadMutator = { put("program_id", "11111111111111111111111111111111") },
        )
        val result = verifyAt(envelope)
        assertTrue(
            (result.exceptionOrNull() as? MetadataVerificationException)
                ?.reason is MetadataVerifier.Rejection.ClaimMismatch,
        )
    }

    @Test
    fun `expired metadata is rejected`() {
        val envelope = signedEnvelope(now = 1_700_000_000L)
        val result = verifyAt(envelope, now = 1_700_001_000L)
        assertTrue(
            (result.exceptionOrNull() as? MetadataVerificationException)
                ?.reason is MetadataVerifier.Rejection.TimeWindow,
        )
    }

    @Test
    fun `validity window longer than 1h is rejected`() {
        val envelope = signedEnvelope(
            payloadMutator = {
                put("issued_at", 1_700_000_000L)
                put("expires_at", 1_700_000_000L + 7_200L)
            },
        )
        val result = verifyAt(envelope, now = 1_700_000_500L)
        assertTrue(
            (result.exceptionOrNull() as? MetadataVerificationException)
                ?.reason is MetadataVerifier.Rejection.TimeWindow,
        )
    }

    @Test
    fun `price mismatch is rejected`() {
        val envelope = signedEnvelope(
            payloadMutator = {
                putJsonObject("settlement") {
                    putJsonObject("prices") {
                        put("channel_price_per_gb", 123L)
                    }
                }
            },
        )
        val result = verifyAt(envelope)
        val reason = (result.exceptionOrNull() as? MetadataVerificationException)?.reason
        assertTrue(reason is MetadataVerifier.Rejection.PriceMismatch)
    }

    @Test
    fun `delegated operator is reported but not rejected`() {
        val operatorSeed = ByteArray(32).also { SecureRandom().nextBytes(it) }
        val result = verifyAt(signedEnvelope(operatorSeed = operatorSeed))
        assertTrue(result.isSuccess)
        assertTrue(!result.getOrThrow().operatorIsOwner)
    }

    @Test
    fun `unsigned envelope is rejected`() {
        val envelope = signedEnvelope().copy(signature = null)
        val result = verifyAt(envelope)
        assertTrue(
            (result.exceptionOrNull() as? MetadataVerificationException)
                ?.reason is MetadataVerifier.Rejection.BadSignature,
        )
    }

    @Test
    fun `wrong version is rejected`() {
        val envelope = signedEnvelope(payloadMutator = { put("version", 2) })
        val result = verifyAt(envelope)
        assertTrue(
            (result.exceptionOrNull() as? MetadataVerificationException)
                ?.reason is MetadataVerifier.Rejection.ClaimMismatch,
        )
    }
}
