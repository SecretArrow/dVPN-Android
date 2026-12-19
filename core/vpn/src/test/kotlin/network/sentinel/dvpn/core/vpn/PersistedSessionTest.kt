package network.sentinel.dvpn.core.vpn

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Pure JVM tests for the address-list (de)serialization convention used by
 * [ActiveSessionStore]: interface addresses are joined with commas on save and split
 * with trim + empty-filter on load. The DataStore plumbing itself needs Android
 * Robolectric and is intentionally not covered here.
 */
class PersistedSessionTest {

    @Test
    fun `address list round trips through the comma convention`() {
        val addresses = listOf("10.8.0.2/32", "fd86:ea04:1115::2/128")
        val joined = addresses.joinToString(",")
        val split = joined.split(',').map(String::trim).filter(String::isNotEmpty)
        assertThat(split).isEqualTo(addresses)
    }

    @Test
    fun `single address round trips`() {
        val addresses = listOf("10.8.0.2/32")
        val joined = addresses.joinToString(",")
        val split = joined.split(',').map(String::trim).filter(String::isNotEmpty)
        assertThat(split).containsExactly("10.8.0.2/32")
    }

    @Test
    fun `split tolerates whitespace around entries`() {
        val split = " 10.8.0.2/32 , fd86:ea04:1115::2/128 "
            .split(',').map(String::trim).filter(String::isNotEmpty)
        assertThat(split).containsExactly("10.8.0.2/32", "fd86:ea04:1115::2/128").inOrder()
    }

    @Test
    fun `empty and blank entries are dropped`() {
        val split = "10.8.0.2/32,,   ,fd86:ea04:1115::2/128"
            .split(',').map(String::trim).filter(String::isNotEmpty)
        assertThat(split).containsExactly("10.8.0.2/32", "fd86:ea04:1115::2/128").inOrder()
    }

    @Test
    fun `persisted session exposes all metadata fields`() {
        val session = PersistedSession(
            nodePda = "NodePda11111111111111111111111111111111",
            sessionId = "SessionId11111111111111111111111111111",
            channelPda = "ChannelPda1111111111111111111111111111",
            startedAtMillis = 1_760_000_000_000,
            peerPublicKey = "peerPublicKeyBase64==",
            endpointHost = "node.example.com",
            endpointPort = 51820,
            interfaceAddresses = listOf("10.8.0.2/32"),
            mtu = 1420,
        )
        assertThat(session.nodePda).startsWith("NodePda")
        assertThat(session.sessionId).startsWith("SessionId")
        assertThat(session.channelPda).startsWith("ChannelPda")
        assertThat(session.startedAtMillis).isEqualTo(1_760_000_000_000)
        assertThat(session.endpointPort).isEqualTo(51820)
        assertThat(session.mtu).isEqualTo(1420)
        assertThat(session.interfaceAddresses).hasSize(1)
        // Sanity: no private key material exists on this type at all.
        assertThat(session.toString()).doesNotContain("PrivateKey")
    }
}
