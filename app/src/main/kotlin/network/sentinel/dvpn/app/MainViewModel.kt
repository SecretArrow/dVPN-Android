package network.sentinel.dvpn.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import network.sentinel.dvpn.app.settings.AppSettingsStore
import network.sentinel.dvpn.app.session.ActiveSessionState
import network.sentinel.dvpn.app.session.SessionOrchestrator
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import network.sentinel.dvpn.core.wallet.ActiveWallet
import network.sentinel.dvpn.core.wallet.WalletLockState
import network.sentinel.dvpn.core.wallet.WalletManager
import javax.inject.Inject

/**
 * Session-wide ViewModel shared by all tabs: exposes the wallet state, the
 * orchestrator session state and the connect/disconnect entry points so the
 * dashboard, nodes and wallet screens all act on the same single session.
 *
 * Screen-local data (node lists, balances, settings) lives in the dedicated
 * per-screen ViewModels; this class deliberately stays minimal.
 */
@HiltViewModel
class MainViewModel @Inject constructor(
    private val sessionOrchestrator: SessionOrchestrator,
    walletManager: WalletManager,
    appSettingsStore: AppSettingsStore,
) : ViewModel() {

    /** Active wallet or null when none exists / wiped. */
    val wallet: StateFlow<ActiveWallet?> = walletManager.activeWallet
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    /** LOCKED / UNLOCKED state of the in-memory wallet secrets. */
    val lockState: StateFlow<WalletLockState> = walletManager.lockState
        .stateIn(
            viewModelScope,
            SharingStarted.WhileSubscribed(5_000),
            WalletLockState.LOCKED,
        )

    /** Live session state published by the orchestrator (event + node + stats). */
    val sessionState: StateFlow<ActiveSessionState> = sessionOrchestrator.sessionState

    /** Persisted user settings; read-only here, SettingsViewModel owns writes. */
    val settings = appSettingsStore.flow

    /**
     * Starts a paid VPN session on [node]. Failures are reported through the
     * session state's Failed event; the UI surfaces them on the dashboard.
     *
     * The launched job is registered on the orchestrator so a concurrent
     * disconnect() can cancel it (previously a disconnect mid-connect let
     * the connect finish in the background and re-publish Connected +
     * billing) and so a second connect tap is a visible no-op instead of a
     * silent parallel channel (double escrow lock).
     */
    fun connect(node: NodeInfo) {
        sessionOrchestrator.connectJob?.cancel()
        sessionOrchestrator.connectJob = viewModelScope.launch {
            try {
                sessionOrchestrator.connect(node)
            } finally {
                // Leave the reference only when this job is still the
                // registered one (a newer connect may have replaced it).
                if (sessionOrchestrator.connectJob === coroutineContext[kotlinx.coroutines.Job]) {
                    sessionOrchestrator.connectJob = null
                }
            }
        }
    }

    /** Ends the active session (user-initiated by default). */
    fun disconnect(userInitiated: Boolean = true) {
        viewModelScope.launch {
            sessionOrchestrator.disconnect(userInitiated)
        }
    }
}
