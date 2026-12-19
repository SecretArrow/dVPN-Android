package network.sentinel.dvpn.core.sentinel

import com.google.common.truth.Truth.assertThat
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import org.junit.Test
import java.util.Base64

/** Decodes the golden devnet node account from test resources. */
class NodeInfoDecodeTest {

    private val golden: String =
        javaClass.getResource("/node_account_golden.json")!!.readText()

    private fun goldenField(path: String): String =
        Json.parseToJsonElement(golden).jsonObject[path]!!.toString().trim('"')

    @Test
    fun `decode golden node account`() {
        val pda = Pubkey.fromString(goldenField("pda"))
        val data = Base64.getDecoder().decode(goldenField("data_base64"))
        assertThat(data).hasLength(NodeInfo.ACCOUNT_DATA_SIZE)

        val node = NodeInfo.decode(pda, data)
        assertThat(node.pda).isEqualTo(pda)
        assertThat(node.nodeId)
            .isEqualTo(hexToBytes(goldenJson().decoded.node_id))
        assertThat(node.owner.toBase58()).isEqualTo(goldenJson().decoded.owner)
        assertThat(node.status).isEqualTo(goldenJson().decoded.status.toUByte())
        assertThat(node.listedAt).isEqualTo(goldenJson().decoded.listed_at)
        assertThat(node.channelPricePerGb).isEqualTo(goldenJson().decoded.ch_gb.toULong())
        assertThat(node.channelPricePerHour).isEqualTo(goldenJson().decoded.ch_hr.toULong())
        assertThat(node.leasePricePerHour).isEqualTo(goldenJson().decoded.lease_hr.toULong())
        assertThat(node.protocols).isEqualTo(goldenJson().decoded.protocols.toUInt())
        assertThat(node.country).isEqualTo(goldenJson().decoded.country)
        assertThat(node.uri).isEqualTo(goldenJson().decoded.uri)
        assertThat(node.bond).isEqualTo(goldenJson().decoded.bond.toULong())
    }

    @Test
    fun `golden node is listed amneziawg only`() {
        val node = NodeInfo.decode(
            Pubkey.fromString(goldenField("pda")),
            Base64.getDecoder().decode(goldenField("data_base64")),
        )
        assertThat(node.status).isEqualTo(NodeInfo.STATUS_LISTED)
        // protocols == 8 -> AmneziaWG bit only, no WireGuard.
        assertThat(node.supportsWireguard()).isFalse()
        assertThat(node.supports(network.sentinel.dvpn.core.sentinel.model.ProtocolBits.AMNEZIAWG))
            .isTrue()
    }

    // Small typed accessor over the decoded section of the golden JSON.
    private data class Decoded(
        val node_id: String,
        val owner: String,
        val status: Int,
        val listed_at: Long,
        val ch_gb: Long,
        val ch_hr: Long,
        val lease_hr: Long,
        val protocols: Long,
        val country: String,
        val uri: String,
        val bond: Long,
    )

    private val decodedCache by lazy {
        val obj = Json.parseToJsonElement(golden).jsonObject["decoded"]!!.jsonObject
        fun str(key: String) = obj[key]!!.toString().trim('"')
        fun int(key: String) = obj[key]!!.toString().toLong()
        Decoded(
            node_id = str("node_id"),
            owner = str("owner"),
            status = int("status").toInt(),
            listed_at = int("listed_at"),
            ch_gb = int("ch_gb"),
            ch_hr = int("ch_hr"),
            lease_hr = int("lease_hr"),
            protocols = int("protocols"),
            country = str("country"),
            uri = str("uri"),
            bond = int("bond"),
        )
    }

    private fun goldenJson() = decodedCache

    private fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { i ->
            ((Character.digit(hex[i * 2], 16) shl 4) + Character.digit(hex[i * 2 + 1], 16)).toByte()
        }
}
