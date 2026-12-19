package network.sentinel.dvpn.app.session

import network.sentinel.dvpn.core.sentinel.model.ConsumptionInfo
import network.sentinel.dvpn.core.sentinel.model.LedgerInfo
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.vpn.TunnelState
import network.sentinel.dvpn.core.vpn.TunnelStats

/**
 * One-shot lifecycle events of a dVPN session, emitted by
 * [SessionOrchestrator] both via [SessionOrchestrator.events] (SharedFlow,
 * fire-and-forget) and embedded in
 * [ActiveSessionState.event].
 *
 * The sequence for a successful connect is:
 * `Idle → ConnectingToNode → OpeningChannel → OpeningSession →
 * StartingTunnel → Connected`,
 * followed eventually by `Disconnected` or `Failed`. `Reconnecting` is emitted
 * between `Connected` and either a new `Connected` (recovery succeeded) or
 * `Failed`/`Disconnected` (attempts exhausted).
 */
sealed interface SessionEvent {

    /** No session has ever been started (initial state). */
    data object Idle : SessionEvent

    /** The connect flow has begun: wallet checks and WireGuard key generation. */
    data object ConnectingToNode : SessionEvent

    /** The `openChannel` on-chain transaction is being signed and confirmed. */
    data object OpeningChannel : SessionEvent

    /** The node REST session (`POST /v1/sessions`) is being opened. */
    data object OpeningSession : SessionEvent

    /** The WireGuard tunnel is being brought up with the node-provided peer. */
    data object StartingTunnel : SessionEvent

    /** Tunnel is UP, egress verified and the session is fully live. */
    data object Connected : SessionEvent

    /** The tunnel died and auto-reconnect attempt [attempt] (1-based) is running. */
    data class Reconnecting(val attempt: Int) : SessionEvent

    /**
     * The session ended cleanly. [reason] is a human-readable cause
     * (`null` for a plain user disconnect).
     */
    data class Disconnected(val reason: String? = null) : SessionEvent

    /** The session failed terminally; see [message] for the user-facing cause. */
    data class Failed(val message: String) : SessionEvent
}

/**
 * Immutable snapshot of everything the UI needs to render the live session
 * screen. Only [SessionOrchestrator] creates instances; consumers read
 * [SessionOrchestrator.sessionState].
 *
 * @param event the latest lifecycle event (drives the big status text).
 * @param node the exit node of the active/last connect attempt.
 * @param sessionId REST session id on the node (`null` until open succeeds).
 * @param channelPda on-chain payment channel funding the session.
 * @param consumption usage + owed/settled base units reported by the node.
 * @param ledger escrow/redeemed/cumulative base units of the channel.
 * @param startedAtMillis wall-clock start of the successful connection.
 * @param egressIp the internet-facing IP observed through the tunnel.
 * @param tunnelState raw [VpnTunnel] state, mapped here for one-stop collection.
 * @param stats live traffic counters of the tunnel.
 */
data class ActiveSessionState(
    val event: SessionEvent = SessionEvent.Idle,
    val node: NodeInfo? = null,
    val sessionId: String? = null,
    val channelPda: Pubkey? = null,
    val consumption: ConsumptionInfo? = null,
    val ledger: LedgerInfo? = null,
    val startedAtMillis: Long? = null,
    val egressIp: String? = null,
    val tunnelState: TunnelState = TunnelState.DISCONNECTED,
    val stats: TunnelStats? = null,
) {
    /** True while the session is fully established and the tunnel is up. */
    val isConnected: Boolean
        get() = event is SessionEvent.Connected

    /** True while any step between [SessionEvent.ConnectingToNode] and
     * [SessionEvent.Connected] is in flight, or a reconnect attempt runs. */
    val isBusy: Boolean
        get() = event is SessionEvent.ConnectingToNode ||
            event is SessionEvent.OpeningChannel ||
            event is SessionEvent.OpeningSession ||
            event is SessionEvent.StartingTunnel ||
            event is SessionEvent.Reconnecting

    /**
     * Total DVPN (8 decimals) consumed so far in base units, from the freshest
     * ledger data available; `0u` before the first node report.
     */
    val cumulativeBaseUnits: ULong
        get() = ledger?.cumulativeBaseUnits ?: 0u
}

/**
 * Coarse progress steps for connect/disconnect progress bars and the
 * notification "what is happening now" line. Unlike [SessionEvent] these
 * include STOPPING and collapse reconnect variants into one step, which is
 * what a linear progress UI needs.
 */
enum class VpnFlowStep {
    /** Nothing running. */
    IDLE,

    /** Wallet checks, WireGuard keypair generation. */
    PREPARING,

    /** On-chain `openChannel` transaction in flight. */
    OPENING_CHANNEL,

    /** Node REST session in flight. */
    OPENING_SESSION,

    /** WireGuard tunnel coming up. */
    STARTING_TUNNEL,

    /** Fully connected. */
    CONNECTED,

    /** Auto-reconnect ladder running. */
    RECONNECTING,

    /** User or system teardown in flight. */
    STOPPING,

    /** Terminal failure. */
    ERROR,
}

/** Maps a [SessionEvent] to the coarser [VpnFlowStep] for progress display. */
fun SessionEvent.toFlowStep(): VpnFlowStep = when (this) {
    SessionEvent.Idle -> VpnFlowStep.IDLE
    SessionEvent.ConnectingToNode -> VpnFlowStep.PREPARING
    SessionEvent.OpeningChannel -> VpnFlowStep.OPENING_CHANNEL
    SessionEvent.OpeningSession -> VpnFlowStep.OPENING_SESSION
    SessionEvent.StartingTunnel -> VpnFlowStep.STARTING_TUNNEL
    SessionEvent.Connected -> VpnFlowStep.CONNECTED
    is SessionEvent.Reconnecting -> VpnFlowStep.RECONNECTING
    is SessionEvent.Disconnected -> VpnFlowStep.STOPPING
    is SessionEvent.Failed -> VpnFlowStep.ERROR
}
