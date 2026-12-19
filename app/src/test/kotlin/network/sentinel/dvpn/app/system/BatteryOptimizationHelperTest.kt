package network.sentinel.dvpn.app.system

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Robolectric tests for [BatteryOptimizationHelper] intents and defaults.
 *
 * Pinned to SDK 34 so the tests resolve against the cached android-all 34
 * image; Robolectric's fallback default SDK is not guaranteed to match the
 * compile target.
 */
@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class BatteryOptimizationHelperTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun `fresh app is not ignoring optimizations`() {
        assertThat(BatteryOptimizationHelper.isIgnoringOptimizations(context)).isFalse()
    }

    @Test
    fun `exemption intent targets this package`() {
        val intent = BatteryOptimizationHelper.requestExemptionIntent(context)
        assertThat(intent).isNotNull()
        assertThat(intent!!.action).isEqualTo(
            android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
        )
        assertThat(intent.data.toString()).isEqualTo("package:${context.packageName}")
    }

    @Test
    fun `fallback opens the battery optimization list`() {
        val intent = BatteryOptimizationHelper.openBatterySettings(context)
        assertThat(intent).isNotNull()
        assertThat(intent!!.action).isEqualTo(
            android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS,
        )
    }

    @Test
    fun `power save mode reads the power manager`() {
        // Robolectric's default PowerManager shadow reports power save off.
        assertThat(BatteryOptimizationHelper.isPowerSaveMode(context)).isFalse()
    }
}
