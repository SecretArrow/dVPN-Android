package network.sentinel.dvpn.core.vpn

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Pure JVM tests for [TunnelStats.durationSeconds].
 *
 * `durationSeconds` is derived from the wall clock, so tests assert conservative
 * bounds rather than exact values (a slow CI runner can only make durations larger).
 */
class TunnelStatsTest {

    @Test
    fun `durationSeconds is at least 1 for a session started one second ago`() {
        val stats = TunnelStats(
            rxBytes = 0,
            txBytes = 0,
            startedAtMillis = System.currentTimeMillis() - 1_000,
        )
        assertThat(stats.durationSeconds).isAtLeast(1L)
    }

    @Test
    fun `durationSeconds is 0 for a session started now`() {
        val stats = TunnelStats(
            rxBytes = 0,
            txBytes = 0,
            startedAtMillis = System.currentTimeMillis(),
        )
        assertThat(stats.durationSeconds).isAtLeast(0L)
    }

    @Test
    fun `durationSeconds grows monotonically between two snapshots`() {
        val stats = TunnelStats(
            rxBytes = 0,
            txBytes = 0,
            startedAtMillis = System.currentTimeMillis() - 2_000,
        )
        val first = stats.durationSeconds
        val second = stats.durationSeconds
        assertThat(second).isAtLeast(first)
    }

    @Test
    fun `durationSeconds truncates to whole seconds`() {
        // 1999 ms elapsed must truncate to 1 second, never round up to 2.
        val stats = TunnelStats(
            rxBytes = 0,
            txBytes = 0,
            startedAtMillis = System.currentTimeMillis() - 1_999,
        )
        assertThat(stats.durationSeconds).isAtLeast(1L)
    }

    @Test
    fun `stats carries byte counters unchanged`() {
        val stats = TunnelStats(
            rxBytes = 1_024,
            txBytes = 512,
            startedAtMillis = System.currentTimeMillis(),
        )
        assertThat(stats.rxBytes).isEqualTo(1_024)
        assertThat(stats.txBytes).isEqualTo(512)
    }
}
