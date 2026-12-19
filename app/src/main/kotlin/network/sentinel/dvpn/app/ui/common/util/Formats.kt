package network.sentinel.dvpn.app.ui.common.util

import java.util.Locale
import kotlin.math.abs

/**
 * Pure formatting helpers for the UI layer. All functions are JVM-only so
 * they are directly unit-testable (see `FormatsTest`).
 *
 * DVPN decimals come from the active Sentinel environment: the Devnet
 * Token-2022 mint (`Hen2LV…`) has **6** decimals — NOT the legacy 8 — so the
 * default here is 6 and callers may override it per call when a future
 * environment needs a different scale.
 */
object Formats {

    /** Devnet DVPN mint decimals (Token-2022 mint `Hen2LV…`). */
    const val DVPN_DECIMALS: Int = 6

    private const val SOL_DECIMALS = 9

    /** Scaled decimal string of an unscaled integer amount, e.g. `2_000_000u @ 6dp -> "2.0000"`. */
    fun formatScaled(baseUnits: ULong, decimals: Int, displayDecimals: Int): String {
        val whole = baseUnits / 10uL.powSafe(decimals)
        val fraction = baseUnits % 10uL.powSafe(decimals)
        val fractionDigits = fraction.toString()
            .padStart(decimals, '0')
            .take(displayDecimals)
        return if (displayDecimals <= 0) {
            whole.toString()
        } else {
            "$whole.$fractionDigits"
        }
    }

    /** DVPN base units to a 4-decimal display string, e.g. `2_000_000u @ 6dp -> "2.0000 DVPN"`. */
    fun formatDvpn(baseUnits: ULong, decimals: Int = DVPN_DECIMALS): String =
        "${formatScaled(baseUnits, decimals, 4)} DVPN"

    /** SOL lamports (9 decimals) to a 4-decimal display string, e.g. `1_000_000_000u -> "1.0000"`. */
    fun formatSol(lamports: ULong): String =
        "${formatScaled(lamports, SOL_DECIMALS, 4)} SOL"

    /** Raw DVPN number without the symbol (for compact stat cards). */
    fun dvpnNumber(baseUnits: ULong, decimals: Int = DVPN_DECIMALS): String =
        formatScaled(baseUnits, decimals, 4)

    /** Raw SOL number without the symbol. */
    fun solNumber(lamports: ULong): String =
        formatScaled(lamports, SOL_DECIMALS, 4)

    /** Human-readable byte count: `1500 -> "1.5 KB"`, `1536 -> "1.5 KB"`, `1_234_567 -> "1.2 MB"`. */
    fun formatBytes(bytes: Long): String {
        if (bytes < 0) return "0 B"
        if (bytes < 1_024L) return "$bytes B"
        val kb = bytes / 1_024.0
        if (kb < 1_024.0) return String.format(Locale.US, "%.1f KB", kb)
        val mb = kb / 1_024.0
        if (mb < 1_024.0) return String.format(Locale.US, "%.1f MB", mb)
        val gb = mb / 1_024.0
        return String.format(Locale.US, "%.1f GB", gb)
    }

    /** Compact duration: `59 -> "59s"`, `4923 -> "1h 22m"`, `86400 -> "1d 0h"`. */
    fun formatDuration(seconds: Long): String {
        if (seconds < 0) return "0s"
        if (seconds < 60) return "${seconds}s"
        val totalMinutes = seconds / 60
        if (totalMinutes < 60) {
            return "${totalMinutes}m ${seconds % 60}s"
        }
        val totalHours = totalMinutes / 60
        if (totalHours < 24) {
            return "${totalHours}h ${totalMinutes % 60}m"
        }
        val days = totalHours / 24
        return "${days}d ${totalHours % 24}h"
    }

    /** Shortened base58 key: `"1PwM7Y…cn6Kx" -> "1PwM…n6Kx"` style, 4+4 chars. */
    fun shortKey(key: String): String {
        if (key.length <= 9) return key
        return key.take(4) + "…" + key.takeLast(4)
    }

    /** Clock time of a wall-clock millis timestamp in the device locale, or null. */
    fun formatTime(millis: Long?): String? =
        millis?.let {
            java.text.SimpleDateFormat.getTimeInstance(java.text.SimpleDateFormat.SHORT)
                .format(java.util.Date(it))
        }

    /** Percent 0..100 for a fraction clamped to that range (used by the escrow bar). */
    fun percentFraction(numerator: ULong, denominator: ULong): Float {
        if (denominator == 0uL) return 0f
        val ratio = numerator.toDouble() / denominator.toDouble()
        return (ratio.coerceIn(0.0, 1.0)).toFloat()
    }

    /** Unsigned integer power that stays in ULong range for our fixed exponents. */
    private fun ULong.powSafe(exponent: Int): ULong {
        var result = 1uL
        repeat(exponent) { result *= this }
        return result
    }
}
