package network.sentinel.dvpn.core.sentinel.economics

/**
 * Pure DVPN token arithmetic. Kept free of any framework dependency so it is
 * trivially unit-testable and reusable from every module.
 *
 * The Devnet mint (`Hen2LVP6KooGaXEvdSyCHWghsEY4gLLn7wix8z6zHFSa`, Token-2022)
 * has **6 decimals** — NOT the 8 decimals of the legacy Mainnet DVPN SPL
 * token. One whole DVPN is therefore 1_000_000 base units on Devnet, and
 * every UI figure must scale by this factor.
 */
object SentinelTokenMath {

    /** Base units per one whole DVPN on the Devnet Token-2022 mint. */
    const val DEVNET_DECIMALS: Int = 6

    /** 10^6 — base units per whole token on Devnet. */
    const val DEVNET_BASE_UNITS_PER_TOKEN: ULong = 1_000_000uL

    /** Display precision for token figures (4 fraction digits). */
    const val DISPLAY_DECIMALS: Int = 4

    /**
     * Converts whole-token fractional input typed by a user (e.g. "0.02")
     * into base units. Returns null for blank or malformed input.
     */
    fun tokensToBaseUnits(tokens: Double, decimals: Int = DEVNET_DECIMALS): ULong? {
        if (tokens < 0.0 || tokens.isNaN() || tokens.isInfinite()) return null
        val factor = 10.0.powSafe(decimals)
        val raw = tokens * factor
        if (raw >= ULong.MAX_VALUE.toDouble()) return null
        return raw.toULong()
    }

    /**
     * Scaled decimal string of an unscaled integer amount.
     * `2_000_000u @ 6dp -> "2.0000"`, `12345u -> "0.0123"`, `3u -> "0.000003"`.
     */
    fun formatBaseUnits(
        baseUnits: ULong,
        decimals: Int = DEVNET_DECIMALS,
        displayDecimals: Int = DISPLAY_DECIMALS,
    ): String {
        val factor = 10uL.powSafe(decimals)
        val whole = baseUnits / factor
        val fraction = (baseUnits % factor)
            .toString()
            .padStart(decimals, '0')
            .take(displayDecimals)
        return if (displayDecimals <= 0) {
            whole.toString()
        } else {
            "$whole.$fraction"
        }
    }

    /** Token-seconds from a per-second price and an elapsed time window. */
    fun costBaseUnits(pricePerSecond: ULong, seconds: ULong): ULong =
        pricePerSecond * seconds

    /** Unsigned integer power for the small fixed exponents used here. */
    private fun Double.powSafe(exponent: Int): Double {
        var result = 1.0
        repeat(exponent) { result *= this }
        return result
    }

    private fun ULong.powSafe(exponent: Int): ULong {
        var result = 1uL
        repeat(exponent) { result *= this }
        return result
    }
}
