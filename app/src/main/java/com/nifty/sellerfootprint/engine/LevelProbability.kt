package com.nifty.sellerfootprint.engine

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Probability that a zone holds through the next session, from two sources that are blended:
 *
 * 1. A volatility model. For a driftless move with daily volatility sigma, the chance the
 *    session's high or low reaches a level a distance d away is 2 * (1 - N(d / sigma)). This is
 *    the reflection principle, so it applies to intraday range, not only to the close.
 * 2. The zone's own track record: how often the same kind of footprint defended, with a Beta
 *    posterior centred on the typical strike rate.
 *
 * The blend weights each source by its evidence: n judged days for history, and a fixed
 * [MODEL_WEIGHT] pseudo-observations for the model. The range is the wider of the history
 * interval and the volatility uncertainty band (sigma x 0.8 to x 1.2).
 */
object LevelProbability {

    const val MODEL_WEIGHT = 20.0
    const val PRIOR_STRENGTH = 20.0
    const val VOL_LOW_FACTOR = 0.8
    const val VOL_HIGH_FACTOR = 1.2
    private const val Z90 = 1.645

    /** Past judged outcomes for the zone's strongest fired signal. */
    data class History(val defended: Int, val judged: Int, val typicalRate: Double)

    data class Estimate(
        /** Chance the zone holds, i.e. the session does not travel beyond its far edge. */
        val holdProbability: Double,
        val holdLow: Double,
        val holdHigh: Double,
        /** Chance the session's range reaches the core strike. */
        val touchCoreProbability: Double,
        val basis: String
    )

    /** Reflection-principle chance that a one-session range reaches a level [distanceFraction] away. */
    fun touchProbability(distanceFraction: Double, dailyVol: Double): Double? {
        if (!dailyVol.isFinite() || dailyVol <= 0.0 || !distanceFraction.isFinite()) return null
        if (distanceFraction <= 0.0) return 1.0
        val z = distanceFraction / dailyVol
        return (2.0 * (1.0 - Pricing.normCdf(z))).coerceIn(0.0, 1.0)
    }

    /** Model chance the zone holds, using the given volatility. */
    fun holdFromVolatility(distanceToBreakFraction: Double, dailyVol: Double): Double? =
        touchProbability(distanceToBreakFraction, dailyVol)?.let { 1.0 - it }

    fun estimate(
        distanceToBreakFraction: Double,
        distanceToCoreFraction: Double,
        dailyVol: Double,
        history: History?
    ): Estimate? {
        val modelHold = holdFromVolatility(distanceToBreakFraction, dailyVol) ?: return null
        val modelHoldLow = holdFromVolatility(distanceToBreakFraction, dailyVol * VOL_HIGH_FACTOR) ?: modelHold
        val modelHoldHigh = holdFromVolatility(distanceToBreakFraction, dailyVol * VOL_LOW_FACTOR) ?: modelHold
        val touchCore = touchProbability(distanceToCoreFraction, dailyVol) ?: 0.0

        if (history == null || history.judged <= 0) {
            return Estimate(
                holdProbability = modelHold,
                holdLow = min(modelHoldLow, modelHold),
                holdHigh = max(modelHoldHigh, modelHold),
                touchCoreProbability = touchCore,
                basis = "Volatility model only (no judged history for this footprint)"
            )
        }

        val n = history.judged.toDouble()
        val defended = history.defended.coerceIn(0, history.judged).toDouble()
        val prior = history.typicalRate.coerceIn(0.0, 1.0)

        // Beta posterior for the history, centred on the typical rate.
        val a = defended + PRIOR_STRENGTH * prior
        val b = (n - defended) + PRIOR_STRENGTH * (1.0 - prior)
        val histMean = a / (a + b)

        // Blend: history carries n judged days, the model carries MODEL_WEIGHT.
        val blended = (n * histMean + MODEL_WEIGHT * modelHold) / (n + MODEL_WEIGHT)
        val effectiveN = n + MODEL_WEIGHT
        val sd = sqrt(max(blended * (1.0 - blended), 1e-9) / effectiveN)
        val statLow = blended - Z90 * sd
        val statHigh = blended + Z90 * sd

        return Estimate(
            holdProbability = blended.coerceIn(0.0, 1.0),
            holdLow = min(statLow, modelHoldLow).coerceIn(0.0, 1.0),
            holdHigh = max(statHigh, modelHoldHigh).coerceIn(0.0, 1.0),
            touchCoreProbability = touchCore,
            basis = "Blend of volatility model and ${history.judged} judged days"
        )
    }

    /** Helper for callers that only have a width, to keep the interval readable. */
    fun width(estimate: Estimate): Double = abs(estimate.holdHigh - estimate.holdLow)
}
