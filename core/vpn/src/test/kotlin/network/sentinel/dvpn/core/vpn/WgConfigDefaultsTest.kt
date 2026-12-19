package network.sentinel.dvpn.core.vpn

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/** Pure JVM tests for the defaults of [WgTunnelConfig]. */
class WgConfigDefaultsTest {

    private fun fullConfig(
        allowedIps: List<String> = WgTunnelConfig.DEFAULT_ALLOWED_IPS,
        keepalive: Int = WgTunnelConfig.DEFAULT_KEEPALIVE_SECONDS,
    ) = WgTunnelConfig(
        interfacePrivateKeyBase64 = "6HG1a7c1234567890abcdefghijk=",
        interfaceAddresses = listOf("10.8.0.2/32"),
        dnsServers = listOf("1.1.1.1"),
        mtu = 1420,
        peerPublicKeyBase64 = "peerpubkeybase64==",
        endpointHost = "node.example.com",
        endpointPort = 51820,
        allowedIps = allowedIps,
        persistentKeepaliveSeconds = keepalive,
    )

    @Test
    fun `default allowedIps is full tunnel IPv4 and IPv6`() {
        assertThat(WgTunnelConfig.DEFAULT_ALLOWED_IPS)
            .containsExactly("0.0.0.0/0", "::/0")
            .inOrder()
    }

    @Test
    fun `default persistent keepalive is 25 seconds`() {
        assertThat(WgTunnelConfig.DEFAULT_KEEPALIVE_SECONDS).isEqualTo(25)
    }

    @Test
    fun `config keeps explicit allowed ips and keepalive`() {
        val config = fullConfig(
            allowedIps = listOf("10.8.0.0/24"),
            keepalive = 15,
        )
        assertThat(config.allowedIps).containsExactly("10.8.0.0/24")
        assertThat(config.persistentKeepaliveSeconds).isEqualTo(15)
    }

    @Test
    fun `default allowedIps entries are valid CIDR literals`() {
        WgTunnelConfig.DEFAULT_ALLOWED_IPS.forEach { cidr ->
            val parts = cidr.split("/")
            assertThat(parts).hasSize(2)
            val prefix = parts[1].toInt()
            val isV4 = parts[0].contains('.')
            val isV6 = parts[0].contains(':')
            assertThat(isV4 or isV6).isTrue()
            if (isV4) assertThat(prefix).isAtMost(32)
            if (isV6) assertThat(prefix).isAtMost(128)
        }
    }
}
