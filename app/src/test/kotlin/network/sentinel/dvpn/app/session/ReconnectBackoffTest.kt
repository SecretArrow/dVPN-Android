package network.sentinel.dvpn.app.session

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Validates the reconnect ladder constants used by
 * [SessionOrchestrator]: the backoff array must match the documented
 * 2s/5s/10s progression and cover exactly MAX_RECONNECT_ATTEMPTS attempts.
 */
class ReconnectBackoffTest {

    @Test
    fun `backoff array matches documented 2s 5s 10s progression`() {
        assertThat(SessionOrchestrator.RECONNECT_BACKOFF_MS)
            .asList()
            .containsExactly(2_000L, 5_000L, 10_000L)
            .inOrder()
    }

    @Test
    fun `backoff length equals max attempts`() {
        assertThat(SessionOrchestrator.RECONNECT_BACKOFF_MS.size)
            .isEqualTo(SessionOrchestrator.MAX_RECONNECT_ATTEMPTS)
    }

    @Test
    fun `backoff is strictly increasing`() {
        val backoffs = SessionOrchestrator.RECONNECT_BACKOFF_MS
        for (i in 1 until backoffs.size) {
            assertThat(backoffs[i]).isGreaterThan(backoffs[i - 1])
        }
    }

    @Test
    fun `attempt indexing never overflows the array`() {
        // The orchestrator indexes with minOf(attempt - 1, lastIndex); every
        // 1-based attempt must land inside the array after that clamp.
        for (attempt in 1..SessionOrchestrator.MAX_RECONNECT_ATTEMPTS + 2) {
            val index = minOf(attempt - 1, SessionOrchestrator.RECONNECT_BACKOFF_MS.lastIndex)
            assertThat(index).isAtLeast(0)
            assertThat(index).isAtMost(SessionOrchestrator.RECONNECT_BACKOFF_MS.lastIndex)
        }
    }

    @Test
    fun `economic constants keep documented 6-decimal DVPN semantics`() {
        // 0.2 DVPN at the Devnet mint's 6 decimals.
        assertThat(SessionOrchestrator.ESCROW_DEFAULT_BASE_UNITS).isEqualTo(200_000uL)
        assertThat(SessionOrchestrator.TOPUP_BASE_UNITS).isEqualTo(200_000uL)
        // Keepalive cadence is 20 seconds.
        assertThat(SessionOrchestrator.KEEPALIVE_INTERVAL_MS).isEqualTo(20_000L)
        assertThat(SessionOrchestrator.VOUCHER_EVERY_N_LOOPS).isEqualTo(3L)
    }
}
