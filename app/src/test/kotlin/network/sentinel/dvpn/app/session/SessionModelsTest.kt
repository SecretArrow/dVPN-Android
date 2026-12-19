package network.sentinel.dvpn.app.session

import com.google.common.truth.Truth.assertThat
import network.sentinel.dvpn.core.sentinel.model.ConsumptionInfo
import network.sentinel.dvpn.core.sentinel.model.LedgerInfo
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.vpn.TunnelState
import network.sentinel.dvpn.core.vpn.TunnelStats
import org.junit.Test
import kotlin.random.Random

/**
 * Pure-JVM tests for the session state model: event-to-flow-step mapping and
 * the derived properties of [ActiveSessionState].
 */
class SessionModelsTest {

    private fun fakeNode(): NodeInfo = NodeInfo(
        pda = Pubkey.fromBytes(Random.nextBytes(32)),
        nodeId = Random.nextBytes(32),
        owner = Pubkey.fromBytes(Random.nextBytes(32)),
        status = 1u,
        listedAt = 0L,
        channelPricePerGb = 10_000uL,
        channelPricePerHour = 1_000uL,
        leasePricePerHour = 1_000uL,
        protocols = 1u,
        country = "DE",
        uri = "https://node.example.com",
        bond = 100uL,
    )

    @Test
    fun `every session event maps to a flow step without gaps`() {
        val allEvents: List<SessionEvent> = listOf(
            SessionEvent.Idle,
            SessionEvent.ConnectingToNode,
            SessionEvent.OpeningChannel,
            SessionEvent.OpeningSession,
            SessionEvent.StartingTunnel,
            SessionEvent.Connected,
            SessionEvent.Reconnecting(1),
            SessionEvent.Disconnected(null),
            SessionEvent.Failed("boom"),
        )
        val steps = allEvents.map { it.toFlowStep() }
        // All nine distinct steps are covered by nine distinct events.
        assertThat(steps.toSet()).containsExactlyElementsIn(VpnFlowStep.entries)
    }

    @Test
    fun `default state is idle and not busy`() {
        val state = ActiveSessionState()
        assertThat(state.event).isEqualTo(SessionEvent.Idle)
        assertThat(state.isConnected).isFalse()
        assertThat(state.isBusy).isFalse()
        assertThat(state.cumulativeBaseUnits).isEqualTo(0uL)
        assertThat(state.tunnelState).isEqualTo(TunnelState.DISCONNECTED)
    }

    @Test
    fun `connected state reports connected and cumulative from ledger`() {
        val state = ActiveSessionState(
            event = SessionEvent.Connected,
            ledger = LedgerInfo(
                escrowBaseUnits = 2_000_000uL,
                redeemedBaseUnits = 100uL,
                cumulativeBaseUnits = 123_456u,
            ),
            tunnelState = TunnelState.CONNECTED,
            stats = TunnelStats(rxBytes = 10, txBytes = 20, startedAtMillis = 1L),
        )
        assertThat(state.isConnected).isTrue()
        assertThat(state.isBusy).isFalse()
        assertThat(state.cumulativeBaseUnits).isEqualTo(123_456uL)
    }

    @Test
    fun `all intermediate events are busy`() {
        val busyEvents = listOf(
            SessionEvent.ConnectingToNode,
            SessionEvent.OpeningChannel,
            SessionEvent.OpeningSession,
            SessionEvent.StartingTunnel,
            SessionEvent.Reconnecting(3),
        )
        busyEvents.forEach { event ->
            assertThat(ActiveSessionState(event = event).isBusy).isTrue()
        }
    }

    @Test
    fun `terminal events are neither connected nor busy`() {
        val terminal = listOf(
            SessionEvent.Idle,
            SessionEvent.Disconnected("node closed session"),
            SessionEvent.Failed("Wallet is locked"),
        )
        terminal.forEach { event ->
            val state = ActiveSessionState(event = event)
            assertThat(state.isConnected).isFalse()
            assertThat(state.isBusy).isFalse()
        }
    }

    @Test
    fun `cumulative falls back to zero without ledger`() {
        val state = ActiveSessionState(
            consumption = ConsumptionInfo(owedBaseUnits = 5u, settledBaseUnits = 1u),
        )
        assertThat(state.cumulativeBaseUnits).isEqualTo(0uL)
    }
}
