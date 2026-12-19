package network.sentinel.dvpn.app.ui.common.util

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Golden-value tests for the pure JVM formatting helpers.
 *
 * DVPN uses the Devnet Token-2022 mint's 6 decimals (base unit 1e-6), SOL
 * uses 9 (lamport 1e-9).
 */
class FormatsTest {

    // ---- formatDvpn ------------------------------------------------------

    @Test
    fun `dvpn 2 million base units is 2 whole tokens`() {
        assertThat(Formats.formatDvpn(2_000_000uL)).isEqualTo("2.0000 DVPN")
    }

    @Test
    fun `dvpn zero`() {
        assertThat(Formats.formatDvpn(0uL)).isEqualTo("0.0000 DVPN")
    }

    @Test
    fun `dvpn one whole token`() {
        assertThat(Formats.formatDvpn(1_000_000uL)).isEqualTo("1.0000 DVPN")
    }

    @Test
    fun `dvpn large value keeps whole units`() {
        assertThat(Formats.formatDvpn(123_450_000_000_000uL)).isEqualTo("123450000.0000 DVPN")
    }

    @Test
    fun `dvpn fraction truncates to 4 display decimals`() {
        assertThat(Formats.formatDvpn(12_345uL)).isEqualTo("0.0123 DVPN")
    }

    @Test
    fun `dvpn legacy 8-decimals override still works`() {
        // A future Mainnet environment may use the classic SPL 8-decimals
        // mint; callers can pass the scale explicitly.
        assertThat(Formats.formatDvpn(2_000_000uL, decimals = 8)).isEqualTo("0.0200 DVPN")
    }

    @Test
    fun `dvpnNumber has no symbol`() {
        assertThat(Formats.dvpnNumber(2_500_000uL)).isEqualTo("2.5000")
        assertThat(Formats.dvpnNumber(1_234uL)).isEqualTo("0.0012")
    }

    // ---- formatSol -------------------------------------------------------

    @Test
    fun `sol one SOL`() {
        assertThat(Formats.formatSol(1_000_000_000uL)).isEqualTo("1.0000 SOL")
    }

    @Test
    fun `sol half SOL`() {
        assertThat(Formats.formatSol(500_000_000uL)).isEqualTo("0.5000 SOL")
    }

    @Test
    fun `sol zero`() {
        assertThat(Formats.formatSol(0uL)).isEqualTo("0.0000 SOL")
    }

    @Test
    fun `sol 1_5 lamport-scale`() {
        assertThat(Formats.formatSol(1_500_000_000uL)).isEqualTo("1.5000 SOL")
    }

    // ---- formatBytes -----------------------------------------------------

    @Test
    fun `bytes below 1 KiB`() {
        assertThat(Formats.formatBytes(0)).isEqualTo("0 B")
        assertThat(Formats.formatBytes(512)).isEqualTo("512 B")
        assertThat(Formats.formatBytes(1023)).isEqualTo("1023 B")
    }

    @Test
    fun `bytes kilobyte scale`() {
        assertThat(Formats.formatBytes(1_500)).isEqualTo("1.5 KB")
        assertThat(Formats.formatBytes(1_536)).isEqualTo("1.5 KB")
        assertThat(Formats.formatBytes(10_240)).isEqualTo("10.0 KB")
    }

    @Test
    fun `bytes megabyte scale`() {
        assertThat(Formats.formatBytes(1_234_567)).isEqualTo("1.2 MB")
        assertThat(Formats.formatBytes(5_242_880)).isEqualTo("5.0 MB")
    }

    @Test
    fun `bytes gigabyte scale`() {
        assertThat(Formats.formatBytes(1_073_741_824)).isEqualTo("1.0 GB")
        assertThat(Formats.formatBytes(2_684_354_560)).isEqualTo("2.5 GB")
    }

    @Test
    fun `bytes negative clamps to zero`() {
        assertThat(Formats.formatBytes(-5)).isEqualTo("0 B")
    }

    // ---- formatDuration --------------------------------------------------

    @Test
    fun `duration seconds`() {
        assertThat(Formats.formatDuration(0)).isEqualTo("0s")
        assertThat(Formats.formatDuration(59)).isEqualTo("59s")
    }

    @Test
    fun `duration minutes`() {
        assertThat(Formats.formatDuration(60)).isEqualTo("1m 0s")
        assertThat(Formats.formatDuration(119)).isEqualTo("1m 59s")
    }

    @Test
    fun `duration hours`() {
        assertThat(Formats.formatDuration(4_923)).isEqualTo("1h 22m")
        assertThat(Formats.formatDuration(3_600)).isEqualTo("1h 0m")
        assertThat(Formats.formatDuration(86_399)).isEqualTo("23h 59m")
    }

    @Test
    fun `duration days`() {
        assertThat(Formats.formatDuration(86_400)).isEqualTo("1d 0h")
        assertThat(Formats.formatDuration(97_200)).isEqualTo("1d 3h")
    }

    @Test
    fun `duration negative clamps to zero`() {
        assertThat(Formats.formatDuration(-10)).isEqualTo("0s")
    }

    // ---- shortKey --------------------------------------------------------

    @Test
    fun `shortKey keeps short keys intact`() {
        assertThat(Formats.shortKey("abc")).isEqualTo("abc")
        assertThat(Formats.shortKey("123456789")).isEqualTo("123456789")
    }

    @Test
    fun `shortKey truncates long keys to 4+4`() {
        assertThat(Formats.shortKey("1PwM7Y4jD9sT2vBnQ8xKzL3cF6hJ5mN7bn6Kx"))
            .isEqualTo("1PwM…n6Kx")
    }

    @Test
    fun `shortKey ten char boundary truncates`() {
        assertThat(Formats.shortKey("abcdefghij")).isEqualTo("abcd…ghij")
    }

    // ---- percentFraction -------------------------------------------------

    @Test
    fun `percentFraction basic ratio`() {
        assertThat(Formats.percentFraction(25uL, 100uL)).isWithin(0.001f).of(0.25f)
    }

    @Test
    fun `percentFraction zero denominator`() {
        assertThat(Formats.percentFraction(5uL, 0uL)).isEqualTo(0f)
    }

    @Test
    fun `percentFraction clamps above one`() {
        assertThat(Formats.percentFraction(150uL, 100uL)).isEqualTo(1f)
    }
}
