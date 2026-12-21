package network.sentinel.dvpn.core.sentinel.economics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

/**
 * Tests of the client-side voucher economy math (protocol §6): owed
 * computation, prepay block flooring, next-cumulative clamping, headroom
 * and the node usage audit.
 */
class PayerMathTest {

    @Test
    fun `owed per gb rounds up`() {
        // price 50_000_000 base units/GB, exactly 1 GB -> exactly 50_000_000.
        assertEquals(
            50_000_000uL,
            PayerMath.owed(PayerMath.Basis.PER_GB, 50_000_000uL, 1_000_000_000uL),
        )
        // 1 byte over 1 GB adds one base unit (ceil of the prorated amount).
        assertEquals(
            50_000_001uL,
            PayerMath.owed(PayerMath.Basis.PER_GB, 50_000_000uL, 1_000_000_001uL),
        )
        // Half a GB is billed as exactly half the price.
        assertEquals(
            25_000_000uL,
            PayerMath.owed(PayerMath.Basis.PER_GB, 50_000_000uL, 500_000_000uL),
        )
    }

    @Test
    fun `owed per hour computes by seconds`() {
        // price per hour, 1800 seconds (half an hour) -> half the price.
        assertEquals(
            50_000uL,
            PayerMath.owed(PayerMath.Basis.PER_HOUR, 100_000uL, 1_800uL),
        )
        // 1 second over half an hour: 1801×100000/3600 = 50027.8 -> ceil.
        assertEquals(
            50_028uL,
            PayerMath.owed(PayerMath.Basis.PER_HOUR, 100_000uL, 1_801uL),
        )
    }

    @Test
    fun `owed zero price or amount is zero`() {
        assertEquals(0uL, PayerMath.owed(PayerMath.Basis.PER_GB, 0uL, 1_000_000_000uL))
        assertEquals(0uL, PayerMath.owed(PayerMath.Basis.PER_GB, 50_000_000uL, 0uL))
    }

    @Test
    fun `prepay block floors at unit over price plus one`() {
        // unit/price = 1e9/5e7 = 20 -> min block 21 so a block costs >= 2.
        assertEquals(
            21uL,
            PayerMath.prepayBlock(PayerMath.Basis.PER_GB, 50_000_000uL, configuredAmount = 5uL),
        )
        // Configured larger than the floor wins.
        assertEquals(
            100uL,
            PayerMath.prepayBlock(PayerMath.Basis.PER_GB, 50_000_000uL, configuredAmount = 100uL),
        )
    }

    @Test
    fun `next cumulative is clamped to escrow and never below paid`() {
        assertEquals(
            150uL,
            PayerMath.nextCumulative(escrow = 1_000uL, paid = 100uL, owed = 50uL, blockOwed = 100uL),
        )
        // Escrow clamps the promised amount.
        assertEquals(
            900uL,
            PayerMath.nextCumulative(escrow = 900uL, paid = 100uL, owed = 800uL, blockOwed = 300uL),
        )
        // Already-paid amount never decreases.
        assertEquals(
            100uL,
            PayerMath.nextCumulative(escrow = 1_000uL, paid = 100uL, owed = 10uL, blockOwed = 20uL),
        )
    }

    @Test
    fun `headroom saturates at zero`() {
        assertEquals(400uL, PayerMath.headroom(1_000uL, 600uL))
        assertEquals(0uL, PayerMath.headroom(1_000uL, 1_000uL))
        assertEquals(0uL, PayerMath.headroom(1_000uL, 2_000uL))
    }

    @Test
    fun `audit passes when node reports less than local`() {
        assertNull(
            PayerMath.auditUsage(
                reportedRxBytes = 900uL,
                reportedTxBytes = 100uL,
                localRxBytes = 1_000uL,
                localTxBytes = 200uL,
            ),
        )
    }

    @Test
    fun `audit passes within tolerance`() {
        assertNull(
            PayerMath.auditUsage(
                reportedRxBytes = 1_100uL,
                reportedTxBytes = 100uL,
                localRxBytes = 1_000uL,
                localTxBytes = 100uL,
                toleranceFraction = 0.15,
            ),
        )
    }

    @Test
    fun `audit fails beyond tolerance`() {
        assertNotNull(
            PayerMath.auditUsage(
                reportedRxBytes = 2_000uL,
                reportedTxBytes = 0uL,
                localRxBytes = 1_000uL,
                localTxBytes = 0uL,
                toleranceFraction = 0.15,
            ),
        )
    }

    @Test
    fun `audit allows small absolute noise when local is zero`() {
        assertNull(
            PayerMath.auditUsage(
                reportedRxBytes = 100_000uL,
                reportedTxBytes = 0uL,
                localRxBytes = 0uL,
                localTxBytes = 0uL,
            ),
        )
        assertNotNull(
            PayerMath.auditUsage(
                reportedRxBytes = 2_000_000uL,
                reportedTxBytes = 0uL,
                localRxBytes = 0uL,
                localTxBytes = 0uL,
            ),
        )
    }
}
