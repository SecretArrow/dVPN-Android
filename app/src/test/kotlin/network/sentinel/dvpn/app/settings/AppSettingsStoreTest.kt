package network.sentinel.dvpn.app.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import network.sentinel.dvpn.app.session.SessionOrchestrator
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Robolectric test of [AppSettingsStore] against a real Preferences DataStore
 * in the application's files dir.
 *
 * Each test swaps in its own DataStore file (unique per test method) via
 * [AppSettingsStore.testOverrideDataStore] so parallel test methods never
 * share persisted state.
 */
@RunWith(RobolectricTestRunner::class)
class AppSettingsStoreTest {

    private val testName: String by lazy {
        Throwable().stackTrace.first { it.className == javaClass.name }.methodName
    }

    private fun newStore(): AppSettingsStore {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val dir = java.io.File(context.filesDir, "test-dstore-${testName}-${System.nanoTime()}")
        dir.mkdirs()
        val store = AppSettingsStore(context)
        store.testOverrideDataStore =
            androidx.datastore.preferences.core.PreferenceDataStoreFactory.create {
                java.io.File(dir, "dvpn_settings.preferences_pb")
            }
        return store
    }

    @Test
    fun `defaults match the documented economics`() = runBlocking {
        val store = newStore()
        val settings = store.current()
        assertThat(settings.escrowDepositBaseUnits).isEqualTo(200_000uL)
        assertThat(settings.dnsServers).containsExactly("1.1.1.1", "8.8.8.8").inOrder()
        assertThat(settings.autoReconnect).isTrue()
        assertThat(settings.killSwitch).isTrue()
        assertThat(store.batteryExemptionAsked()).isFalse()
    }

    @Test
    fun `setters round-trip through the datastore`() = runBlocking {
        val store = newStore()
        store.setEscrowDepositBaseUnits(500_000u)
        store.setDnsServers(listOf("9.9.9.9", " 8.8.4.4 ", "9.9.9.9"))
        store.setAutoReconnect(false)
        store.setKillSwitch(false)
        store.setBatteryExemptionAsked(true)

        val settings = store.current()
        assertThat(settings.escrowDepositBaseUnits).isEqualTo(500_000uL)
        // Trimmed and de-duplicated.
        assertThat(settings.dnsServers).containsExactly("9.9.9.9", "8.8.4.4").inOrder()
        assertThat(settings.autoReconnect).isFalse()
        assertThat(settings.killSwitch).isFalse()
        assertThat(store.batteryExemptionAsked()).isTrue()
    }

    @Test
    fun `empty dns list is rejected`() = runBlocking {
        val store = newStore()
        val result = runCatching { store.setDnsServers(listOf("  ")) }
        assertThat(result.isFailure).isTrue()
    }

    @Test
    fun `zero escrow is rejected`() = runBlocking {
        val store = newStore()
        val result = runCatching { store.setEscrowDepositBaseUnits(0u) }
        assertThat(result.isFailure).isTrue()
    }

    @Test
    fun `writes are visible to later reads`() = runBlocking {
        val store = newStore()
        store.setEscrowDepositBaseUnits(7_777_777u)
        assertThat(store.current().escrowDepositBaseUnits).isEqualTo(7_777_777uL)
    }

    @Test
    fun `orchestrator default constant stays aligned with settings default`() {
        // 0.2 DVPN == 200_000 base units (6-decimals Devnet mint) in both places.
        assertThat(SessionOrchestrator.ESCROW_DEFAULT_BASE_UNITS.toLong())
            .isEqualTo(DEFAULT_ESCROW_BASE_UNITS.toLong())
    }
}
