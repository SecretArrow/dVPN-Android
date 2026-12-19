package network.sentinel.dvpn.app.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * User-adjustable session settings, persisted in a Preferences DataStore.
 *
 * Defaults match [SessionOrchestrator]'s economic defaults:
 * [DEFAULT_ESCROW_BASE_UNITS] and the public DNS resolvers.
 */
data class AppSettings(
    val escrowDepositBaseUnits: ULong = DEFAULT_ESCROW_BASE_UNITS,
    val dnsServers: List<String> = DEFAULT_DNS_SERVERS,
    val autoReconnect: Boolean = true,
    val killSwitch: Boolean = true,
)

/**
 * DataStore-backed settings store (`dvpn_settings`).
 *
 * - [escrowDepositBaseUnits] is stored as a signed [Long] because
 *   Preferences DataStore has no unsigned primitive; the value is a token
 *   amount in base units and is always >= 0.
 * - [dnsServers] is stored as a comma-separated string.
 *
 * Every setter is suspending and atomic; [flow] always emits the fully
 * defaulted [AppSettings], never partial data.
 */
@Singleton
class AppSettingsStore @Inject constructor(
    @ApplicationContext context: Context,
) {

    private val prodDataStore: DataStore<Preferences> = context.appSettingsDataStore

    /**
     * Tests swap this to a DataStore backed by a unique temporary directory
     * so parallel test methods never share persisted state. Always null in
     * production, where the process-wide delegate above is used (a single
     * DataStore per process is a DataStore requirement).
     */
    internal var testOverrideDataStore: DataStore<Preferences>? = null

    private val dataStore: DataStore<Preferences>
        get() = testOverrideDataStore ?: prodDataStore

    /** Hot flow of the current settings with defaults applied. */
    val flow: Flow<AppSettings> = dataStore.data.map(::toSettings)

    /** One-shot snapshot of the current settings. */
    suspend fun current(): AppSettings = toSettings(dataStore.data.first())

    /**
     * Sets the channel escrow deposit used when opening a new channel.
     *
     * The Devnet DVPN mint has 6 decimals, so 200_000 base units = 0.2 DVPN.
     */
    suspend fun setEscrowDepositBaseUnits(value: ULong) {
        require(value > 0u) { "escrow deposit must be positive" }
        dataStore.edit { prefs -> prefs[KEY_ESCROW] = value.toLong() }
    }

    /** Sets the DNS resolvers handed to the tunnel interface. */
    suspend fun setDnsServers(servers: List<String>) {
        val cleaned = servers.map(String::trim).filter(String::isNotEmpty).distinct()
        require(cleaned.isNotEmpty()) { "at least one DNS server is required" }
        dataStore.edit { prefs -> prefs[KEY_DNS] = cleaned.joinToString(",") }
    }

    /** Enables/disables the auto-reconnect ladder after tunnel death. */
    suspend fun setAutoReconnect(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_AUTO_RECONNECT] = enabled }
    }

    /** Enables/disables the tunnel kill-switch (block traffic outside the VPN). */
    suspend fun setKillSwitch(enabled: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_KILL_SWITCH] = enabled }
    }

    /**
     * Marks the battery-optimization exemption recommendation as shown, so the
     * UI asks only once per install (remembered across sessions).
     */
    suspend fun setBatteryExemptionAsked(asked: Boolean) {
        dataStore.edit { prefs -> prefs[KEY_BATTERY_ASKED] = asked }
    }

    /** True once the battery exemption recommendation has been shown once. */
    suspend fun batteryExemptionAsked(): Boolean =
        dataStore.data.first()[KEY_BATTERY_ASKED] ?: false

    private fun toSettings(prefs: Preferences): AppSettings = AppSettings(
        escrowDepositBaseUnits = (prefs[KEY_ESCROW] ?: DEFAULT_ESCROW_BASE_UNITS.toLong())
            .let { if (it < 0) DEFAULT_ESCROW_BASE_UNITS.toLong() else it }
            .toULong(),
        dnsServers = prefs[KEY_DNS]
            ?.split(',')
            ?.map(String::trim)
            ?.filter(String::isNotEmpty)
            ?.takeIf(List<String>::isNotEmpty)
            ?: DEFAULT_DNS_SERVERS,
        autoReconnect = prefs[KEY_AUTO_RECONNECT] ?: true,
        killSwitch = prefs[KEY_KILL_SWITCH] ?: true,
    )

    private companion object {
        val KEY_ESCROW = longPreferencesKey("escrow_deposit_base_units")
        val KEY_DNS = stringPreferencesKey("dns_servers")
        val KEY_AUTO_RECONNECT = booleanPreferencesKey("auto_reconnect")
        val KEY_KILL_SWITCH = booleanPreferencesKey("kill_switch")
        val KEY_BATTERY_ASKED = booleanPreferencesKey("battery_exemption_asked")
    }
}

/** Default escrow: 200_000 base units = 0.2 DVPN (Devnet mint, 6 decimals). */
val DEFAULT_ESCROW_BASE_UNITS: ULong = 200_000u

/** Default tunnel DNS resolvers. */
val DEFAULT_DNS_SERVERS: List<String> = listOf("1.1.1.1", "8.8.8.8")

private val Context.appSettingsDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "dvpn_settings",
)
