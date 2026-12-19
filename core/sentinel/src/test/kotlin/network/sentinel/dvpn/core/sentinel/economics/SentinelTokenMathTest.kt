package network.sentinel.dvpn.core.sentinel.economics

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Golden-value tests for the Devnet token arithmetic.
 *
 * The Devnet mint is Token-2022 with 6 decimals: 1 DVPN = 1_000_000 base
 * units. These tests pin that scale — the app previously divided by 1e8,
 * which made every balance read 100× too small.
 */
class SentinelTokenMathTest {

    // ---- constants -------------------------------------------------------

    @Test
    fun `devnet decimals are six`() {
        assertThat(SentinelTokenMath.DEVNET_DECIMALS).isEqualTo(6)
        assertThat(SentinelTokenMath.DEVNET_BASE_UNITS_PER_TOKEN).isEqualTo(1_000_000uL)
    }

    // ---- formatBaseUnits -------------------------------------------------

    @Test
    fun `one whole token formats with four fraction digits`() {
        assertThat(SentinelTokenMath.formatBaseUnits(1_000_000uL))
            .isEqualTo("1.0000")
    }

    @Test
    fun `two million base units is exactly two tokens`() {
        assertThat(SentinelTokenMath.formatBaseUnits(2_000_000uL))
            .isEqualTo("2.0000")
    }

    @Test
    fun `sub-cent amount truncates at display precision`() {
        // 12345 base units = 0.012345 DVPN -> 4 display decimals.
        assertThat(SentinelTokenMath.formatBaseUnits(12_345uL)).isEqualTo("0.0123")
    }

    @Test
    fun `zero formats cleanly`() {
        assertThat(SentinelTokenMath.formatBaseUnits(0uL)).isEqualTo("0.0000")
    }

    @Test
    fun `large supply-scale value keeps whole units`() {
        // The devnet supply is 1_000_000_000_000_000 base units = 1e9 tokens.
        assertThat(SentinelTokenMath.formatBaseUnits(1_000_000_000_000_000uL))
            .isEqualTo("1000000000.0000")
    }

    @Test
    fun `legacy 8-decimals scale can still be requested`() {
        assertThat(SentinelTokenMath.formatBaseUnits(2_000_000uL, decimals = 8))
            .isEqualTo("0.0200")
    }

    // ---- tokensToBaseUnits -----------------------------------------------

    @Test
    fun `whole token amount converts`() {
        assertThat(SentinelTokenMath.tokensToBaseUnits(1.0)).isEqualTo(1_000_000uL)
    }

    @Test
    fun `fractional escrow amount converts`() {
        assertThat(SentinelTokenMath.tokensToBaseUnits(0.2)).isEqualTo(200_000uL)
    }

    @Test
    fun `negative input is rejected`() {
        assertThat(SentinelTokenMath.tokensToBaseUnits(-0.5)).isNull()
    }

    @Test
    fun `nan and infinity are rejected`() {
        assertThat(SentinelTokenMath.tokensToBaseUnits(Double.NaN)).isNull()
        assertThat(SentinelTokenMath.tokensToBaseUnits(Double.POSITIVE_INFINITY)).isNull()
    }

    // ---- cost ------------------------------------------------------------

    @Test
    fun `cost scales price by seconds`() {
        assertThat(SentinelTokenMath.costBaseUnits(pricePerSecond = 5u, seconds = 60u))
            .isEqualTo(300uL)
    }
}
