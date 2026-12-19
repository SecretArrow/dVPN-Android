package network.sentinel.dvpn.app.system

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

/**
 * Helpers around Android battery optimization for the paid, metered dVPN
 * session.
 *
 * ## Why this exists
 *
 * The session is a foreground service that must stay alive for hours while
 * real money (channel escrow) is being consumed per byte/second. On many OEM
 * ROMs (and in Doze), a non-exempt app's foreground service can be frozen or
 * killed, which drops the tunnel mid-session — the user keeps paying escrow
 * for a dead channel until the watchdog notices.
 *
 * Android only grants a durable FGS exemption from battery optimization via
 * explicit user action (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` dialog)
 * or by device config. The app therefore shows the request ONCE, when the
 * first session is about to start, and remembers that it asked via
 * `AppSettingsStore.batteryExemptionAsked` — nagging on every connect would
 * just train the user to deny.
 *
 * `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` is a normal permission but Play
 * policy restricts its use to apps whose core function requires it; a VPN
 * client qualifies.
 */
object BatteryOptimizationHelper {

    /** True when the user already exempted this app from battery optimizations. */
    fun isIgnoringOptimizations(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return false
        return pm.isIgnoringBatteryOptimizations(context.packageName)
    }

    /**
     * Intent for the system "exempt this app" dialog, or `null` when the
     * system cannot serve it. The caller MUST launch it with
     * `startActivityForResult` (or an ActivityResult contract) — the dialog
     * answers with `Activity.RESULT_OK` only when the user granted.
     */
    fun requestExemptionIntent(context: Context): Intent? =
        runCatching {
            Intent(
                Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                Uri.parse("package:${context.packageName}"),
            )
        }.getOrNull()

    /** True while the device is in battery saver (sessions may be degraded). */
    fun isPowerSaveMode(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return false
        return pm.isPowerSaveMode
    }

    /**
     * Fallback: opens the global battery-optimimization exemption list where
     * the user can find this app manually. Use when the direct request dialog
     * is unavailable.
     */
    fun openBatterySettings(context: Context): Intent? =
        runCatching { Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS) }
            .getOrNull()
}
