package network.sentinel.dvpn.core.sentinel.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/**
 * REST API request/response bodies of the Sentinel node HTTP API (`/v1/...`).
 * All amounts are unscaled on-chain base units.
 */
private val lenientJson = Json { ignoreUnknownKeys = true }

/** `GET /v1/health` reply. */
@Serializable
data class HealthResponse(
    val status: String,
    val version: String? = null,
)

/** Byte counters reported for a session. */
@Serializable
data class UsageInfo(
    @SerialName("rx_bytes") val rxBytes: ULong = 0u,
    @SerialName("tx_bytes") val txBytes: ULong = 0u,
    val seconds: ULong = 0u,
)

/** Consumption snapshot reported by the node for a session. */
@Serializable
data class ConsumptionInfo(
    @SerialName("owed_base_units") val owedBaseUnits: ULong = 0u,
    @SerialName("settled_base_units") val settledBaseUnits: ULong = 0u,
    val usage: UsageInfo? = null,
)

/** Channel settlement ledger reported by the node. */
@Serializable
data class LedgerInfo(
    val basis: String? = null,
    val price: ULong? = null,
    @SerialName("escrow_base_units") val escrowBaseUnits: ULong? = null,
    @SerialName("redeemed_base_units") val redeemedBaseUnits: ULong? = null,
    @SerialName("cumulative_base_units") val cumulativeBaseUnits: ULong? = null,
    val openedAt: Long? = null,
    val status: String? = null,
)

/** WireGuard configuration payload returned when opening a session. */
@Serializable
data class WireGuardPeerPayload(
    val addresses: List<String> = emptyList(),
    val mtu: Int = 1420,
    val port: Int = 0,
    @SerialName("public_key") val publicKey: String = "",
)

/** Peer descriptor attached to a session. */
@Serializable
data class PeerInfo(
    val id: String,
    val type: String,
    val payload: JsonObject? = null,
)

/** `POST /v1/sessions` reply. */
@Serializable
data class OpenSessionResponse(
    @SerialName("session_id") val sessionId: String,
    val peer: PeerInfo,
    val consumption: ConsumptionInfo? = null,
    val ledger: LedgerInfo? = null,
    @SerialName("expires_at") val expiresAt: Long? = null,
) {
    /**
     * Decodes [peer] into a [WireGuardPeerPayload] when its type is
     * "wireguard"; returns null otherwise.
     */
    fun wireguardPeer(): WireGuardPeerPayload? {
        if (peer.type != "wireguard") return null
        val payload = peer.payload ?: return null
        return lenientJson.decodeFromJsonElement(WireGuardPeerPayload.serializer(), payload)
    }
}

/** `GET /v1/sessions/{id}` reply. */
@Serializable
data class SessionStatusResponse(
    @SerialName("session_id") val sessionId: String? = null,
    val status: String? = null,
    val consumption: ConsumptionInfo? = null,
    val ledger: LedgerInfo? = null,
    @SerialName("closed_reason") val closedReason: String? = null,
    val peer: PeerInfo? = null,
)

/** Body of `POST /v1/channels/{channel}/vouchers`. */
@Serializable
data class VoucherRequestBody(
    val voucher: VoucherBody,
)

@Serializable
data class VoucherBody(
    val cumulative: ULong,
    val signature: String,
)

/** Body of `POST /v1/sessions`. */
@Serializable
data class OpenSessionRequestBody(
    val credential: CredentialBody,
    val peer: PeerRequestBody,
    /** Present exactly when spending a voucher-mode channel (protocol §3). */
    val terms: SessionTermsBody? = null,
    /** Opening voucher; required together with [terms]. */
    val voucher: VoucherBody? = null,
)

/** `terms` object of `POST /v1/sessions`: pricing basis of the channel. */
@Serializable
data class SessionTermsBody(
    val basis: String,
    val price: ULong,
)

@Serializable
data class CredentialBody(
    val type: String,
    val channel: String? = null,
)

@Serializable
data class PeerRequestBody(
    val type: String,
    val payload: JsonObject,
)

/**
 * `Position` — the node's post-redemption view of a channel/lease, returned
 * by `GET /v1/channels/{channel}`, `POST .../vouchers` and SSE
 * `voucher_request` event payloads.
 */
@Serializable
data class PositionInfo(
    val consumption: ConsumptionInfo? = null,
    val ledger: LedgerInfo? = null,
)

/**
 * Envelope of the `/v1/metadata` endpoint: the metadata document, its ed25519
 * signature (Base64) and the Base58 signer public key.
 */
@Serializable
data class SignedMetadataEnvelope(
    val payload: JsonObject,
    val signature: String? = null,
    val signer: String,
)
