package network.sentinel.dvpn.core.sentinel.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * Signed node metadata document served by a Sentinel node's `/v1/metadata`
 * endpoint. Public keys stay as Base58 strings; they are validated into
 * [network.sentinel.dvpn.core.solana.model.Pubkey] separately by the caller.
 */
@Serializable
data class NodeMetadata(
    val version: Int,
    @SerialName("program_id") val programId: String,
    val node: String,
    val owner: String,
    val operator: String,
    @SerialName("issued_at") val issuedAt: Long,
    @SerialName("expires_at") val expiresAt: Long,
    val service: ServiceMetadata,
    val settlement: Settlement? = null,
    val api: ApiInfo,
    val location: LocationInfo? = null,
    val peers: PeersInfo? = null,
) {
    /** Description of the VPN service type the node offers. */
    @Serializable
    data class ServiceMetadata(
        val type: String,
        val payload: JsonObject? = null,
    )

    /** Optional per-node settlement configuration. */
    @Serializable
    data class Settlement(
        val heartbeatSeconds: Long? = null,
        val minChannelPrepayBytes: Long? = null,
        @SerialName("prices") val prices: JsonObject? = null,
    )

    /** Node REST API endpoints; `tls_sha256` optionally pins the certificate. */
    @Serializable
    data class ApiInfo(
        val urls: List<String>,
        @SerialName("tls_sha256") val tlsSha256: String? = null,
    )

    /** Geographic placement of the node. */
    @Serializable
    data class LocationInfo(
        val country: String,
        val city: String? = null,
        val latitude: Double? = null,
        val longitude: Double? = null,
    )

    /** Peer capacity reported by the node. */
    @Serializable
    data class PeersInfo(
        val current: Int,
        val max: Int,
    )
}
