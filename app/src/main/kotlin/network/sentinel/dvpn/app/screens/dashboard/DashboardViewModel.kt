package network.sentinel.dvpn.app.screens.dashboard

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import network.sentinel.dvpn.app.session.ActiveSessionState
import network.sentinel.dvpn.app.session.SessionEvent
import network.sentinel.dvpn.app.session.SessionOrchestrator
import network.sentinel.dvpn.core.sentinel.environment.SentinelEnvironment
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.sentinel.program.SentinelProgramClient
import network.sentinel.dvpn.core.wallet.ActiveWallet
import network.sentinel.dvpn.core.wallet.WalletManager
import javax.inject.Inject

/** Balance pair shown on the dashboard stat row; null while loading/failed. */
data class Balances(
    val solLamports: ULong?,
    val dvpnBaseUnits: ULong?,
)

/**
 * Everything the dashboard renders, derived from session + wallet + balances.
 *
 * @param session live orchestrator state (event, node, stats, ledger).
 * @param balances wallet balances or null when not fetched yet.
 * @param balancesError non-null when the balance refresh failed.
 * @param balancesRefreshing true while a refresh is in flight.
 */
data class DashboardUiState(
    val session: ActiveSessionState,
    val balances: Balances?,
    val balancesError: String?,
    val balancesRefreshing: Boolean,
) {
    val isConnected: Boolean get() = session.event is SessionEvent.Connected
    val isConnecting: Boolean
        get() = session.event is SessionEvent.ConnectingToNode ||
            session.event is SessionEvent.OpeningChannel ||
            session.event is SessionEvent.OpeningSession ||
            session.event is SessionEvent.StartingTunnel ||
            session.event is SessionEvent.Reconnecting
    val hasFailed: Boolean get() = session.event is SessionEvent.Failed
}

/**
 * Dashboard tab ViewModel: combines the session state published by
 * [SessionOrchestrator] with wallet balances fetched from the Solana RPC
 * via [SentinelProgramClient], and delegates connect/disconnect to the
 * orchestrator (the actual VPN permission gate runs in MainActivity before
 * [connect] is reached).
 */
@HiltViewModel
class DashboardViewModel @Inject constructor(
    private val sessionOrchestrator: SessionOrchestrator,
    walletManager: WalletManager,
    private val programClient: SentinelProgramClient,
    private val environment: SentinelEnvironment,
) : ViewModel() {

    private val balances = MutableStateFlow<Balances?>(null)
    private val balancesError = MutableStateFlow<String?>(null)
    private val balancesRefreshing = MutableStateFlow(false)

    /** Wallet reference; used to re-fetch balances whenever it changes. */
    val wallet: StateFlow<ActiveWallet?> = walletManager.activeWallet
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val uiState: StateFlow<DashboardUiState> = combine(
        sessionOrchestrator.sessionState,
        balances,
        combine(balancesError, balancesRefreshing) { e, r -> e to r },
    ) { session, bal, (err, refreshing) ->
        DashboardUiState(
            session = session,
            balances = bal,
            balancesError = err,
            balancesRefreshing = refreshing,
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = DashboardUiState(
            session = ActiveSessionState(),
            balances = null,
            balancesError = null,
            balancesRefreshing = false,
        ),
    )

    init {
        // Refresh balances whenever a wallet becomes active (create/import/unlock).
        viewModelScope.launch {
            wallet.collect { activeWallet ->
                if (activeWallet != null) refreshBalances() else balances.value = null
            }
        }
    }

    /** Re-queries SOL and DVPN balances for the active wallet. */
    fun refreshBalances() {
        val owner = wallet.value?.publicKey ?: return
        viewModelScope.launch {
            balancesRefreshing.value = true
            balancesError.value = null
            val sol = programClient.solBalance(owner)
            val dvpn = programClient.dvpnTokenBalance(environment, owner)
            if (sol.isFailure && dvpn.isFailure) {
                balancesError.value = sol.exceptionOrNull()?.message
                    ?: dvpn.exceptionOrNull()?.message
                    ?: "Balance query failed"
            } else {
                balances.value = Balances(
                    solLamports = sol.getOrNull(),
                    dvpnBaseUnits = dvpn.getOrNull(),
                )
            }
            balancesRefreshing.value = false
        }
    }

    /** Starts a session on [node]; VPN consent was already handled upstream. */
    fun connect(node: NodeInfo) {
        viewModelScope.launch { sessionOrchestrator.connect(node) }
    }

    /** Ends the active session. */
    fun disconnect() {
        viewModelScope.launch { sessionOrchestrator.disconnect(userInitiated = true) }
    }
}
