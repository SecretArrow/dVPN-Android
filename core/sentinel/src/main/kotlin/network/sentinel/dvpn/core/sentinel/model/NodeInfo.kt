package network.sentinel.dvpn.core.sentinel.model

import network.sentinel.dvpn.core.solana.borsh.BorshReader
import network.sentinel.dvpn.core.solana.model.Pubkey

/**
 * Bit flags of the `protocols` field of an on-chain Sentinel node account.
 * Values mirror the on-chain bitmask (docs /solana/node-operators/on-chain).
 */
object ProtocolBits {
    const val WIREGUARD: UInt = 1u
    const val V2RAY: UInt = 2u
    const val OPENVPN: UInt = 4u
    const val AMNEZIAWG: UInt = 8u
    const val XRAY: UInt = 16u
    const val HYSTERIA2: UInt = 32u

    /** Display names of all known bits, ordered by bit value. */
    val ALL: List<Pair<UInt, String>> = listOf(
        WIREGUARD to "WireGuard",
        V2RAY to "V2Ray",
        OPENVPN to "OpenVPN",
        AMNEZIAWG to "AmneziaWG",
        XRAY to "Xray",
        HYSTERIA2 to "Hysteria2",
    )
}

/**
 * Decoded Sentinel `node` account (Anchor account data, 337 bytes total).
 *
 * Layout after the 8-byte Anchor discriminator:
 * `node_id[32] || owner[32] || status u8 || listed_at i64 ||
 *  channel_price_per_gb u64 || channel_price_per_hour u64 ||
 *  lease_price_per_hour u64 || protocols u32 || country[2] ||
 *  uri_len u8 || uri[128] || bond u64`.
 */
data class NodeInfo(
    val pda: Pubkey,
    val nodeId: ByteArray,
    val owner: Pubkey,
    val status: UByte,
    val listedAt: Long,
    val channelPricePerGb: ULong,
    val channelPricePerHour: ULong,
    val leasePricePerHour: ULong,
    val protocols: UInt,
    val country: String,
    val uri: String,
    val bond: ULong,
) {
    /** True when the node has the WireGuard protocol bit set. */
    fun supportsWireguard(): Boolean = supports(ProtocolBits.WIREGUARD)

    /** True when the node has [bit] among its supported protocols. */
    fun supports(bit: UInt): Boolean = (protocols and bit) != 0u

    /** Display names of every supported protocol, ordered by bit value. */
    fun protocolNames(): List<String> =
        ProtocolBits.ALL.filter { (bit, _) -> supports(bit) }.map { it.second }

    override fun equals(other: Any?): Boolean =
        other is NodeInfo &&
            pda == other.pda &&
            nodeId.contentEquals(other.nodeId) &&
            owner == other.owner &&
            status == other.status &&
            listedAt == other.listedAt &&
            channelPricePerGb == other.channelPricePerGb &&
            channelPricePerHour == other.channelPricePerHour &&
            leasePricePerHour == other.leasePricePerHour &&
            protocols == other.protocols &&
            country == other.country &&
            uri == other.uri &&
            bond == other.bond

    override fun hashCode(): Int {
        var result = pda.hashCode()
        result = 31 * result + nodeId.contentHashCode()
        result = 31 * result + owner.hashCode()
        result = 31 * result + status.hashCode()
        result = 31 * result + listedAt.hashCode()
        result = 31 * result + channelPricePerGb.hashCode()
        result = 31 * result + channelPricePerHour.hashCode()
        result = 31 * result + leasePricePerHour.hashCode()
        result = 31 * result + protocols.hashCode()
        result = 31 * result + country.hashCode()
        result = 31 * result + uri.hashCode()
        result = 31 * result + bond.hashCode()
        return result
    }

    companion object {
        /** Total serialized account size including the Anchor discriminator. */
        const val ACCOUNT_DATA_SIZE = 337

        const val STATUS_LISTED: UByte = 1u

        /**
         * Decodes a Sentinel node account.
         *
         * @param pda the account address.
         * @param data raw account bytes (337 expected; the discriminator is
         * validated for size only, not compared, so the caller can filter by
         * program owner first).
         * @throws IllegalArgumentException when the data is too short for the
         * fixed node layout.
         */
        fun decode(pda: Pubkey, data: ByteArray): NodeInfo {
            require(data.size >= ACCOUNT_DATA_SIZE) {
                "node account data must be $ACCOUNT_DATA_SIZE bytes, was ${data.size}"
            }
            val reader = BorshReader(data)
            reader.bytes(8) // Anchor discriminator (sha256("global:node")[0..8] reversed)
            val nodeId = reader.bytes(32)
            val owner = Pubkey.fromBytes(reader.bytes(32))
            val status = reader.u8().toUByte()
            val listedAt = reader.i64()
            val channelPricePerGb = reader.u64()
            val channelPricePerHour = reader.u64()
            val leasePricePerHour = reader.u64()
            val protocols = reader.u32().toUInt()
            val country = String(reader.bytes(2), Charsets.US_ASCII)
            val uriLen = reader.u8()
            val uri = reader.fixedString(128, uriLen)
            val bond = reader.u64()
            return NodeInfo(
                pda = pda,
                nodeId = nodeId,
                owner = owner,
                status = status,
                listedAt = listedAt,
                channelPricePerGb = channelPricePerGb,
                channelPricePerHour = channelPricePerHour,
                leasePricePerHour = leasePricePerHour,
                protocols = protocols,
                country = country,
                uri = uri,
                bond = bond,
            )
        }
    }
}
