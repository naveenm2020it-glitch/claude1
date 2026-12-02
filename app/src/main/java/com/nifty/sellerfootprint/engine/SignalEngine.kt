package com.nifty.sellerfootprint.engine

import com.nifty.sellerfootprint.model.OptionSide
import com.nifty.sellerfootprint.model.SignalId
import com.nifty.sellerfootprint.model.StrikeBelt
import com.nifty.sellerfootprint.model.StrikeFeatures
import com.nifty.sellerfootprint.model.StrikeKey
import kotlin.math.abs

/**
 * Detects the five pre-registered seller signals on one session. Each rule is a fixed
 * conjunction of thresholds from [Rules]. Nothing is discovered from the data itself.
 */
object SignalEngine {

    /** Far-OTM options trading at a few rupees are margin-reduction wings, not defence. */
    fun isTailFiltered(f: StrikeFeatures): Boolean =
        f.belt == StrikeBelt.WING && f.settlePrice < Rules.TAIL_MAX_PRICE && f.oiLots > 0.0

    /** A breached strike with heavy unwinding and a rising premium is a short-covering rally, not defence. */
    fun isShortCoveringVeto(f: StrikeFeatures, spot: Double): Boolean {
        val breached = when (f.side) {
            OptionSide.CE -> spot > f.strike
            OptionSide.PE -> spot < f.strike
        }
        return breached && f.zOi <= Rules.VETO_Z && f.priceChange > 0.0
    }

    fun detect(
        spot: Double,
        high: Double,
        low: Double,
        features: List<StrikeFeatures>
    ): Map<StrikeKey, Set<SignalId>> {
        val result = LinkedHashMap<StrikeKey, Set<SignalId>>()
        for (f in features) {
            if (isTailFiltered(f) || isShortCoveringVeto(f, spot)) continue
            val fired = mutableSetOf<SignalId>()

            if (f.zOi >= Rules.ABSORPTION_Z &&
                f.retention >= Rules.ABSORPTION_RETENTION &&
                f.excessDecay < 0.0
            ) {
                fired += SignalId.ABSORPTION
            }
            if (f.activeDefense >= Rules.ANCHOR_SESSIONS &&
                f.deltaOiLots > 0.0 &&
                f.retention >= Rules.ANCHOR_RETENTION &&
                f.oiLots > 0.0
            ) {
                fired += SignalId.ANCHOR
            }
            if (f.deltaOiLots > 0.0 &&
                f.zOi >= Rules.REJECTION_Z &&
                f.atsRatio >= Rules.REJECTION_ATS &&
                probedAndRejected(f, spot, high, low)
            ) {
                fired += SignalId.REJECTION
            }
            if (f.rollFromStrike != null && f.zOi >= Rules.ROLL_Z && f.deltaOiLots > 0.0) {
                fired += SignalId.ROLL
            }
            if (f.zOi >= Rules.STRANGLE_Z &&
                f.retention >= Rules.STRANGLE_RETENTION &&
                abs(f.distancePct) <= Rules.STRANGLE_MAX_DISTANCE_PCT &&
                hasStranglePartner(f, features)
            ) {
                fired += SignalId.STRANGLE
            }
            if (fired.isNotEmpty()) result[f.key] = fired
        }
        return result
    }

    /**
     * Price came within a small band of the strike intraday, but the close stayed on the
     * out-of-the-money side. The probe depth is judged by the outcome test, not here.
     */
    private fun probedAndRejected(f: StrikeFeatures, spot: Double, high: Double, low: Double): Boolean {
        val band = spot * Rules.REJECTION_PROBE_FRACTION
        return when (f.side) {
            OptionSide.CE -> spot < f.strike && high >= f.strike - band
            OptionSide.PE -> spot > f.strike && low <= f.strike + band
        }
    }

    /** A matching strong writer on the opposite side, close to this strike. */
    private fun hasStranglePartner(f: StrikeFeatures, features: List<StrikeFeatures>): Boolean =
        features.any { g ->
            g.side != f.side &&
                !isTailFiltered(g) &&
                abs(g.strike - f.strike) <= Rules.STRANGLE_MAX_STRIKE_GAP &&
                abs(g.distancePct) <= Rules.STRANGLE_MAX_DISTANCE_PCT &&
                g.zOi >= Rules.STRANGLE_Z &&
                g.retention >= Rules.STRANGLE_RETENTION
        }
}
