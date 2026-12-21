package network.sentinel.dvpn.core.sentinel.economics



/**
 * Client-side voucher economy math, mirroring the official daemon's `Payer`
 * and `PrepayBlock` (protocol doc §6).
 *
 * Owed math: `per_gb` unit = 1_000_000_000 bytes (rx+tx), `per_hour` unit =
 * 3600 seconds; `Owed = ceil(amount × price / unit)` saturating at
 * [ULong.MAX_VALUE].
 */
object PayerMath {

    /** Bytes per 1 GB billing unit. */
    const val BYTES_PER_GB: ULong = 1_000_000_000uL

    /** Seconds per 1 hour billing unit. */
    const val SECONDS_PER_HOUR: ULong = 3_600uL

    /** Billing basis of a channel. */
    enum class Basis(val wire: String, val unit: ULong) {
        PER_GB("per_gb", BYTES_PER_GB),
        PER_HOUR("per_hour", SECONDS_PER_HOUR),
    }

    /**
     * `Owed = ceil(amount × price / unit)`, saturating. [amount] is rx+tx
     * bytes for [Basis.PER_GB] or connected seconds for [Basis.PER_HOUR].
     *
     * Computed with BigInteger so 64-bit products never lose precision (a
     * double starts rounding above 2^53, which real traffic counters reach).
     */
    fun owed(basis: Basis, price: ULong, amount: ULong): ULong {
        if (price == 0uL || amount == 0uL) return 0uL
        val product = java.math.BigInteger(amount.toString()) *
            java.math.BigInteger(price.toString())
        val unit = java.math.BigInteger(basis.unit.toString())
        val value = product.add(unit.subtract(java.math.BigInteger.ONE))
            .divide(unit)
        return if (value.bitLength() > 64) ULong.MAX_VALUE else value.toLong().toULong()
    }

    /**
     * The prepay block: how much consumption is pre-paid per voucher. The
     * daemon floors the block at `unit/price + 1` so one block always costs
     * at least 2 base units (protocol §6.4).
     */
    fun prepayBlock(basis: Basis, price: ULong, configuredAmount: ULong): ULong {
        if (price == 0uL) return configuredAmount
        val minBlock = basis.unit / price + 1uL
        return maxOf(configuredAmount, minBlock)
    }

    /**
     * Cumulative a new voucher should attest:
     * `min(escrow, max(paid, owed + blockOwed))` — never above the escrow,
     * never below what is already paid/promised.
     */
    fun nextCumulative(escrow: ULong, paid: ULong, owed: ULong, blockOwed: ULong): ULong =
        minOf(escrow, maxOf(paid, owed + blockOwed))

    /**
     * Headroom (unspent escrow) of a channel: `escrow − cumulative`.
     */
    fun headroom(escrow: ULong, cumulative: ULong): ULong =
        if (cumulative >= escrow) 0uL else escrow - cumulative

    /**
     * Audits the node-reported consumption against locally sampled WireGuard
     * stats. Tolerance is a fraction, e.g. 0.15 = 15%.
     *
     * @return null when the audit passes, or a human-readable discrepancy.
     */
    fun auditUsage(
        reportedRxBytes: ULong,
        reportedTxBytes: ULong,
        localRxBytes: ULong,
        localTxBytes: ULong,
        toleranceFraction: Double = 0.15,
    ): String? {
        val reported = reportedRxBytes + reportedTxBytes
        val local = localRxBytes + localTxBytes
        if (reported <= local) return null // node reports less than measured: fine
        if (local == 0uL) {
            // Locally nothing has flown yet; allow a small absolute margin.
            return if (reported > 1_048_576uL) { // 1 MiB
                "node reported $reported bytes with no local traffic"
            } else {
                null
            }
        }
        val excess = (reported.toDouble() - local.toDouble()) / local.toDouble()
        return if (excess > toleranceFraction) {
            "node reported $reported bytes vs $local measured locally (+${(excess * 100).toInt()}%)"
        } else {
            null
        }
    }
}
