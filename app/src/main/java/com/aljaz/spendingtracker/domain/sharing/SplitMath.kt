package com.aljaz.spendingtracker.domain.sharing

/**
 * The arithmetic of splitting one expense.
 *
 * Kept in one place so the form preview, the summary and the settlement
 * always round the same way.
 *
 * An expense is split in one of two ways:
 * - **by percent**: only [payerSharePercent] is set; the parts are rounded to cents
 * - **by amount**: the payer typed an exact share in cents ([payerShareMinor]);
 *   it wins over the percentage, which is then only a rounded description
 */
object SplitMath {

    /**
     * What the partner owes for an expense.
     *
     * Example by percent: 12.35 € with a payer share of 50 % → the partner owes
     * 6.18 € (half a cent rounds up).
     * Example by amount: 100 € with a payer share of 30.00 € → the partner owes 70 €.
     *
     * @param amountMinor the whole expense in minor units (cents)
     * @param payerSharePercent the payer's share, 0–100
     * @param payerShareMinor the payer's exact share in cents, or null to use the percent.
     *        A value outside 0..amount (bad server data) is clamped instead of crashing.
     */
    fun partnerShareMinor(
        amountMinor: Long,
        payerSharePercent: Int,
        payerShareMinor: Long? = null
    ): Long {
        if (payerShareMinor != null) {
            return amountMinor - payerShareMinor.coerceIn(0L, amountMinor)
        }
        require(payerSharePercent in 0..100) { "Share must be 0..100, was $payerSharePercent" }
        return (amountMinor * (100 - payerSharePercent) + 50) / 100
    }

    /** The payer's own part: the rest, so both parts always add up to the amount. */
    fun payerShareMinor(
        amountMinor: Long,
        payerSharePercent: Int,
        payerShareMinor: Long? = null
    ): Long = amountMinor - partnerShareMinor(amountMinor, payerSharePercent, payerShareMinor)

    /**
     * The whole-number percentage closest to [shareMinor] of [amountMinor],
     * e.g. 30.00 € of 90.00 € → 33. Used to describe an exact amount as a percent.
     *
     * @return 0–100; 0 when the amount is zero
     */
    fun percentOf(amountMinor: Long, shareMinor: Long): Int {
        if (amountMinor <= 0L) return 0
        val share = shareMinor.coerceIn(0L, amountMinor)
        return ((share * 100 + amountMinor / 2) / amountMinor).toInt()
    }
}