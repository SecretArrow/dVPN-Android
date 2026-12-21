package network.sentinel.dvpn.core.sentinel.nodeapi

import kotlinx.serialization.json.Json
import network.sentinel.dvpn.core.solana.crypto.Ed25519
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.sentinel.model.SignedMetadataEnvelope
import network.sentinel.dvpn.core.solana.model.Pubkey
import java.security.MessageDigest
import java.util.Base64

/**
 * Verifies a Sentinel node's signed metadata document against the on-chain
 * node account, implementing the `VerifyMetadata` rules of the official Go
 * SDK (protocol doc §2, auth/auth.go):
 *
 * 1. ed25519 signature over `domain ‖ sha256(payload)` must verify under the
 *    envelope's `signer` key (domain = sha256("sentinel-dvpn/node-metadata/v1")).
 * 2. Claims must match: version == 1, `node` == the node PDA, `owner` == the
 *    on-chain node owner, `program_id` == the dVPN program id, `operator` ==
 *    the signer (the operator key is the key that signed).
 * 3. Time window: `now < expires_at`, `issued_at <= now + 60s`,
 *    `expires_at − issued_at <= 1h`.
 * 4. Price cross-check: `settlement.prices` (when present) must equal the
 *    on-chain `channel_price_per_gb` / `channel_price_per_hour` /
 *    `lease_price_per_hour` — a mismatch means the node changed prices and
 *    the channel would fail with `NodePriceChanged`.
 *
 * Grant authorization (signer != owner requires an on-chain Grant PDA with
 * PermUpdateNode) is reported via [VerificationResult.needsGrantCheck] so the
 * caller can decide; the app only connects to nodes it discovered on-chain
 * and shows a warning for delegated operators.
 */
object MetadataVerifier {

    /** sha256("sentinel-dvpn/node-metadata/v1"). */
    val NODE_METADATA_DOMAIN: ByteArray =
        MessageDigest.getInstance("SHA-256").digest("sentinel-dvpn/node-metadata/v1".toByteArray())

    /** Maximum metadata validity window (MetadataTTL of the Go SDK). */
    private const val METADATA_TTL_SECONDS: Long = 3_600L

    /** Allowed clock skew for issued_at (MaxRequestSkew). */
    private const val MAX_SKEW_SECONDS: Long = 60L

    private val lenientJson = Json { ignoreUnknownKeys = true }

    /** Why a metadata document failed verification. */
    sealed interface Rejection {
        /** Signature missing/malformed or did not verify under `signer`. */
        data class BadSignature(val detail: String) : Rejection

        /** A claim mismatched the on-chain node account. */
        data class ClaimMismatch(val field: String, val expected: String, val actual: String) : Rejection

        /** Time window violations (expired / issued in the future / too long). */
        data class TimeWindow(val detail: String) : Rejection

        /** Settlement prices differ from the on-chain node prices. */
        data class PriceMismatch(val detail: String) : Rejection
    }

    /**
     * Outcome of verification.
     *
     * @param signerPublicKey the verified signer (== operator claim).
     * @param operatorIsOwner true when the operator key IS the node owner;
     *   false means a delegated operator — the Go SDK would then require an
     *   on-chain Grant PDA with PermUpdateNode for the signer.
     * @param apiUrls verified API URL list from the metadata.
     * @param tlsSha256 optional certificate pin for subsequent TLS-pinned calls.
     */
    data class VerificationResult(
        val signerPublicKey: Pubkey,
        val operatorIsOwner: Boolean,
        val apiUrls: List<String>,
        val tlsSha256: String?,
    )

    /**
     * Verifies [envelope] against the on-chain [node] for [programId].
     *
     * @param nowUnixSeconds current time; injected for tests.
     */
    fun verify(
        envelope: SignedMetadataEnvelope,
        node: NodeInfo,
        programId: Pubkey,
        nowUnixSeconds: Long = System.currentTimeMillis() / 1000,
    ): Result<VerificationResult> {
        // --- 1. Signature ---
        val signatureB64 = envelope.signature
            ?: return rejected(Rejection.BadSignature("metadata is unsigned"))
        val signature = try {
            Base64.getDecoder().decode(signatureB64)
        } catch (e: IllegalArgumentException) {
            return rejected(Rejection.BadSignature("signature is not valid base64"))
        }
        if (signature.size != 64) {
            return rejected(Rejection.BadSignature("signature must be 64 bytes, was ${signature.size}"))
        }
        val signerPubkey = try {
            Pubkey.fromString(envelope.signer)
        } catch (e: IllegalArgumentException) {
            return rejected(Rejection.BadSignature("signer is not a base58 pubkey"))
        }
        val payloadBytes = lenientJson
            .encodeToString(kotlinx.serialization.json.JsonObject.serializer(), envelope.payload)
            .toByteArray()
        val payloadHash = MessageDigest.getInstance("SHA-256").digest(payloadBytes)
        val message = NODE_METADATA_DOMAIN + payloadHash
        if (!Ed25519.verify(signerPubkey.bytes, message, signature)) {
            return rejected(Rejection.BadSignature("signature does not verify under signer key"))
        }

        // --- 2. Claims ---
        val payload = envelope.payload
        val version = payload.int("version") ?: return rejected(
            Rejection.ClaimMismatch("version", "1", "missing"),
        )
        if (version != 1) {
            return rejected(Rejection.ClaimMismatch("version", "1", version.toString()))
        }
        val subject = payload.str("node")
            ?: return rejected(Rejection.ClaimMismatch("node", node.pda.toBase58(), "missing"))
        if (!pubkeysEqual(subject, node.pda)) {
            return rejected(Rejection.ClaimMismatch("node", node.pda.toBase58(), subject))
        }
        val owner = payload.str("owner")
            ?: return rejected(Rejection.ClaimMismatch("owner", node.owner.toBase58(), "missing"))
        if (!pubkeysEqual(owner, node.owner)) {
            return rejected(Rejection.ClaimMismatch("owner", node.owner.toBase58(), owner))
        }
        val programIdClaim = payload.str("program_id")
            ?: return rejected(Rejection.ClaimMismatch("program_id", programId.toBase58(), "missing"))
        if (!pubkeysEqual(programIdClaim, programId)) {
            return rejected(Rejection.ClaimMismatch("program_id", programId.toBase58(), programIdClaim))
        }
        val operator = payload.str("operator")
            ?: return rejected(Rejection.ClaimMismatch("operator", envelope.signer, "missing"))
        if (!pubkeysEqual(operator, signerPubkey)) {
            return rejected(Rejection.ClaimMismatch("operator", signerPubkey.toBase58(), operator))
        }

        // --- 3. Time window ---
        val issuedAt = payload.long("issued_at")
            ?: return rejected(Rejection.TimeWindow("issued_at missing"))
        val expiresAt = payload.long("expires_at")
            ?: return rejected(Rejection.TimeWindow("expires_at missing"))
        if (nowUnixSeconds >= expiresAt) return rejected(Rejection.TimeWindow("metadata expired"))
        if (issuedAt > nowUnixSeconds + MAX_SKEW_SECONDS) {
            return rejected(Rejection.TimeWindow("metadata issued in the future"))
        }
        if (expiresAt - issuedAt > METADATA_TTL_SECONDS) {
            return rejected(Rejection.TimeWindow("validity window longer than 1h"))
        }

        // --- 4. Price cross-check (only when the node publishes prices) ---
        val prices = payload.obj("settlement")?.obj("prices")
        if (prices != null) {
            prices.ulong("channel_price_per_gb")?.let { claim ->
                if (claim != node.channelPricePerGb) {
                    return rejected(
                        Rejection.PriceMismatch(
                            "channel_price_per_gb: on-chain ${node.channelPricePerGb}, metadata $claim",
                        ),
                    )
                }
            }
            prices.ulong("channel_price_per_hour")?.let { claim ->
                if (claim != node.channelPricePerHour) {
                    return rejected(
                        Rejection.PriceMismatch(
                            "channel_price_per_hour: on-chain ${node.channelPricePerHour}, metadata $claim",
                        ),
                    )
                }
            }
            prices.ulong("lease_price_per_hour")?.let { claim ->
                if (claim != node.leasePricePerHour) {
                    return rejected(
                        Rejection.PriceMismatch(
                            "lease_price_per_hour: on-chain ${node.leasePricePerHour}, metadata $claim",
                        ),
                    )
                }
            }
        }

        val api = payload.obj("api")
        val urls = api?.array("urls")?.mapNotNull { element ->
            (element as? kotlinx.serialization.json.JsonPrimitive)?.content
        }.orEmpty()
        if (urls.isEmpty()) {
            return rejected(Rejection.ClaimMismatch("api.urls", "non-empty", "empty"))
        }
        val tlsSha256 = api?.str("tls_sha256")

        return Result.success(
            VerificationResult(
                signerPublicKey = signerPubkey,
                operatorIsOwner = signerPubkey == node.owner,
                apiUrls = urls,
                tlsSha256 = tlsSha256,
            ),
        )
    }

    /** True when both strings parse to the same 32-byte pubkey. */
    private fun pubkeysEqual(claimed: String, expected: Pubkey): Boolean =
        runCatching { Pubkey.fromString(claimed) }.getOrNull() == expected

    private fun <T> rejected(rejection: Rejection): Result<T> =
        Result.failure(MetadataVerificationException(rejection))

    // -- tiny JsonObject accessors (lenient) --

    private fun kotlinx.serialization.json.JsonObject.str(name: String): String? =
        (this[name] as? kotlinx.serialization.json.JsonPrimitive)
            ?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content

    private fun kotlinx.serialization.json.JsonObject.int(name: String): Int? =
        str(name)?.toIntOrNull()

    private fun kotlinx.serialization.json.JsonObject.long(name: String): Long? =
        str(name)?.toLongOrNull()

    private fun kotlinx.serialization.json.JsonObject.ulong(name: String): ULong? =
        str(name)?.toULongOrNull()

    private fun kotlinx.serialization.json.JsonObject.obj(name: String): kotlinx.serialization.json.JsonObject? =
        this[name] as? kotlinx.serialization.json.JsonObject

    private fun kotlinx.serialization.json.JsonObject.array(name: String): kotlinx.serialization.json.JsonArray? =
        this[name] as? kotlinx.serialization.json.JsonArray
}

/** Raised when metadata verification fails; carries the typed [reason]. */
class MetadataVerificationException(
    val reason: MetadataVerifier.Rejection,
) : Exception(describe(reason)) {
    companion object {
        fun describe(reason: MetadataVerifier.Rejection): String = when (reason) {
            is MetadataVerifier.Rejection.BadSignature -> "Node metadata signature invalid: ${reason.detail}"
            is MetadataVerifier.Rejection.ClaimMismatch ->
                "Node metadata claim '${reason.field}' mismatch: expected ${reason.expected}, got ${reason.actual}"
            is MetadataVerifier.Rejection.TimeWindow -> "Node metadata time window invalid: ${reason.detail}"
            is MetadataVerifier.Rejection.PriceMismatch -> "Node prices changed: ${reason.detail}"
        }
    }
}
