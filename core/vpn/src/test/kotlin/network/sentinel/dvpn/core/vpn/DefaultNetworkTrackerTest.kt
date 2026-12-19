package network.sentinel.dvpn.core.vpn

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Decision-matrix tests for the default-network tracker that drives the
 * VPN tunnel's Wi-Fi/cellular roaming behaviour. Networks are modeled as
 * simple string handles ("wifi", "cell"); equality is string equality.
 */
class DefaultNetworkTrackerTest {

    private var usableDefault = true

    private fun tracker() = DefaultNetworkTracker(
        isSameNetwork = { a, b -> a == b },
        hasUsableDefault = { usableDefault },
    )

    @Test
    fun `first available event binds without action`() {
        val t = tracker()
        assertThat(t.onDefaultAvailable("wifi", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.NONE)
    }

    @Test
    fun `same network rediscovery is a no-op`() {
        val t = tracker()
        t.onDefaultAvailable("wifi", tunnelUp = true)
        // Duplicate onAvailable (signal flap on the same Wi-Fi).
        assertThat(t.onDefaultAvailable("wifi", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.NONE)
    }

    @Test
    fun `wifi to cellular switch while connected triggers rebind`() {
        val t = tracker()
        t.onDefaultAvailable("wifi", tunnelUp = true)
        // User walks out of Wi-Fi range; cellular takes the default route.
        assertThat(t.onDefaultAvailable("cell", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.REBIND)
    }

    @Test
    fun `cellular to wifi switch while connected triggers rebind`() {
        val t = tracker()
        t.onDefaultAvailable("cell", tunnelUp = true)
        // THE reported bug: Wi-Fi turns on and wins the default route; the
        // socket is still protected against the cellular interface, so the
        // tunnel must be re-established.
        assertThat(t.onDefaultAvailable("wifi", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.REBIND)
    }

    @Test
    fun `network switch while tunnel is down needs no rebind`() {
        val t = tracker()
        t.onDefaultAvailable("cell", tunnelUp = false)
        assertThat(t.onDefaultAvailable("wifi", tunnelUp = false))
            .isEqualTo(NetworkEventDecision.NONE)
    }

    @Test
    fun `lost with replacement available does not fail`() {
        val t = tracker()
        t.onDefaultAvailable("wifi", tunnelUp = true)
        usableDefault = true // cellular already routing
        // Wi-Fi lost mid-handoff; onAvailable("cell") is about to arrive.
        assertThat(t.onDefaultLost("wifi")).isEqualTo(NetworkEventDecision.NONE)
        assertThat(t.onDefaultAvailable("cell", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.REBIND)
    }

    @Test
    fun `lost with no replacement fails the tunnel`() {
        val t = tracker()
        t.onDefaultAvailable("cell", tunnelUp = true)
        usableDefault = false // airplane mode / dead zone
        assertThat(t.onDefaultLost("cell")).isEqualTo(NetworkEventDecision.FAIL)
    }

    @Test
    fun `stale loss of non-bound network is ignored`() {
        val t = tracker()
        t.onDefaultAvailable("cell", tunnelUp = true)
        usableDefault = false
        // Late onLost for a Wi-Fi network that was never the bound default.
        assertThat(t.onDefaultLost("wifi")).isEqualTo(NetworkEventDecision.NONE)
    }

    @Test
    fun `going offline and back rebinds a connected tunnel`() {
        val t = tracker()
        t.onDefaultAvailable("wifi", tunnelUp = true)
        usableDefault = false
        assertThat(t.onDefaultLost("wifi")).isEqualTo(NetworkEventDecision.FAIL)
        // Back online on cellular (e.g. airplane mode toggled off).
        usableDefault = true
        assertThat(t.onDefaultAvailable("cell", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.REBIND)
    }

    @Test
    fun `rapid flap produces at most sequential rebinds`() {
        val t = tracker()
        t.onDefaultAvailable("wifi", tunnelUp = true)
        // Wi-Fi flapping: wifi -> cell -> wifi in quick succession.
        assertThat(t.onDefaultAvailable("cell", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.REBIND)
        assertThat(t.onDefaultAvailable("wifi", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.REBIND)
        // Reaching a stable network always reports REBIND at most once per
        // actual change; the VpnTunnel serializes execution via rebindJob.
        assertThat(t.onDefaultAvailable("wifi", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.NONE)
    }

    @Test
    fun `reset forgets the bound network`() {
        val t = tracker()
        t.onDefaultAvailable("wifi", tunnelUp = true)
        usableDefault = false
        assertThat(t.onDefaultLost("wifi")).isEqualTo(NetworkEventDecision.FAIL)
        t.reset()
        // After reset the next available event is a fresh bind, not a rebind.
        usableDefault = true
        assertThat(t.onDefaultAvailable("cell", tunnelUp = true))
            .isEqualTo(NetworkEventDecision.NONE)
    }
}
