package network.sentinel.dvpn.app.screens.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import network.sentinel.dvpn.app.settings.AppSettings
import network.sentinel.dvpn.app.settings.AppSettingsStore
import network.sentinel.dvpn.app.system.BatteryOptimizationHelper
import javax.inject.Inject

/**
 * Settings tab ViewModel: exposes the persisted [AppSettings] flow and wraps
 * every setter with viewModel-scope coroutines. System permission states
 * (notifications, battery exemption) are queried by the screen directly
 * because they need a fresh [android.content.Context] at render time.
 */
@HiltViewModel
class SettingsViewModel @Inject constructor(
    private val settingsStore: AppSettingsStore,
) : ViewModel() {

    /** Persisted app settings; updates land here after every setter call. */
    val settings: StateFlow<AppSettings?> = settingsStore.flow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = null,
        )

    /** Escrow deposit for new channels, in on-chain base units. */
    fun setEscrowDepositBaseUnits(baseUnits: ULong) {
        viewModelScope.launch { settingsStore.setEscrowDepositBaseUnits(baseUnits) }
    }

    /** DNS servers applied inside the tunnel interface. */
    fun setDnsServers(servers: List<String>) {
        viewModelScope.launch { settingsStore.setDnsServers(servers) }
    }

    /** Automatic reconnection when the tunnel drops. */
    fun setAutoReconnect(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setAutoReconnect(enabled) }
    }

    /** Kill switch: block all traffic when the tunnel is down. */
    fun setKillSwitch(enabled: Boolean) {
        viewModelScope.launch { settingsStore.setKillSwitch(enabled) }
    }

    /** Marks the battery-exemption prompt as shown (user chose "Not now"). */
    fun setBatteryExemptionAsked() {
        viewModelScope.launch { settingsStore.setBatteryExemptionAsked(true) }
    }
}
