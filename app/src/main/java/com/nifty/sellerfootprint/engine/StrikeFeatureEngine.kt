package com.nifty.sellerfootprint.engine

import com.nifty.sellerfootprint.model.OptionContractRecord
import com.nifty.sellerfootprint.model.OptionSide
import com.nifty.sellerfootprint.model.SessionMarketData
import com.nifty.sellerfootprint.model.StrikeBelt
import com.nifty.sellerfootprint.model.StrikeFeatures
import java.time.LocalDate
import java.time.temporal.ChronoUnit
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Turns one session's option chain into per-strike seller features.
 *
 * Fixes versus the previous version:
 * - Every session uses the SAME expiry the user selected (no silent switch to another contract).
 * - Z-scores are computed per side (calls and puts are not pooled).
 * - Retention counts only ADDED positions, so unwinding no longer looks like retention.
 * - Delta comes from Black-Scholes implied volatility, not a hand-tuned formula.
 * - Persistence and cushions use the same expiry and the same buffer rule as the outcome test.
 */
object StrikeFeatureEngine {

    data class Chain(
        val tradeDate: LocalDate,
        val expiryDate: LocalDate,
        val spot: Double,
        val dailyVol: Double,
        val volSource: String,
        val envelopeLow: Double,
        val envelopeHigh: Double,
        val strikesInExpiry: Int,
        val strikesRetained: Int,
        val features: List<StrikeFeatures>
    )

    private val ROLL_STEPS = listOf(50.0, 100.0, 150.0, 200.0, 250.0)

    /**
     * One session's contracts for one expiry, keyed by side and strike. Built once per session so
     * the persistence check is a lookup instead of a rescan of every prior session on every day.
     */
    class SessionIndex(
        val tradeDate: LocalDate,
        val underlyingClose: Double,
        val byKey: Map<Pair<OptionSide, Double>, OptionContractRecord>,
        val topThreshold: Map<OptionSide, Double>
    )

    fun indexSession(session: SessionMarketData, expiry: LocalDate): SessionIndex {
        val reliable = session.contracts.filter { it.expiryDate == expiry && isReliable(it) }
        val byKey = HashMap<Pair<OptionSide, Double>, OptionContractRecord>()
        for (c in reliable) {
            // First occurrence wins, matching the earlier firstOrNull lookup.
            byKey.putIfAbsent(c.optionType to c.strikePrice, c)
        }
        val thresholds = HashMap<OptionSide, Double>()
        for (side in OptionSide.values()) {
            val oi = reliable.filter { it.optionType == side }.map { it.openInterestLots }.sortedDescending()
            if (oi.isNotEmpty()) {
                val topIndex = max(0, (oi.size * 0.20).toInt() - 1)
                thresholds[side] = oi[topIndex]
            }
        }
        return SessionIndex(session.tradeDate, session.underlyingClose, byKey, thresholds)
    }

    fun buildChain(
        session: SessionMarketData,
        expiry: LocalDate,
        prior: List<SessionMarketData>,
        priorIndex: List<SessionIndex> = prior.map { indexSession(it, expiry) }
    ): Chain? {
        val spot = session.underlyingClose
        if (!spot.isFinite() || spot <= 0.0) return null

        val contracts = session.contracts.filter { it.expiryDate == expiry && isReliable(it) }
        if (contracts.isEmpty()) return null

        val strikes = contracts.map { it.strikePrice }.distinct().sorted()
        val oiByStrike = contracts.groupBy { it.strikePrice }
            .mapValues { (_, list) -> list.sumOf { max(0.0, it.openInterestLots) } }
        val totalOi = oiByStrike.values.sum()
        if (totalOi <= 0.0) return null

        // Strikes holding 95% of open interest, widened to the volatility horizon.
        var cumulative = 0.0
        val massStrikes = mutableListOf<Double>()
        for (k in strikes.sortedBy { abs(it - spot) }) {
            massStrikes.add(k)
            cumulative += oiByStrike[k] ?: 0.0
            if (cumulative / totalOi >= 0.95) break
        }
        val (dailyVol, volSource) = resolveDailyVolatility(session, prior)
        val envelopeDays = max(1L, ChronoUnit.DAYS.between(session.tradeDate, expiry))
        val horizon = max(spot * dailyVol * sqrt(envelopeDays.toDouble()) * 2.5, spot * 0.025)
        val envLow = max(min(massStrikes.minOrNull() ?: spot, spot - horizon), strikes.first())
        val envHigh = min(max(massStrikes.maxOrNull() ?: spot, spot + horizon), strikes.last())
        val retained = contracts.filter { it.strikePrice in envLow..envHigh }
        if (retained.isEmpty()) return null

        // Side-specific mean and standard deviation of open-interest change.
        val zStats: Map<OptionSide, Pair<Double, Double>> = OptionSide.values().associateWith { side ->
            val values = retained.filter { it.optionType == side }.map { it.changeInOiLots }
            val mean = if (values.isEmpty()) 0.0 else values.average()
            mean to max(1.0, standardDeviation(values, mean))
        }
        val zMap: Map<Pair<OptionSide, Double>, Double> = retained.associate {
            (it.optionType to it.strikePrice) to zScore(it, zStats)
        }

        val atsValues = retained.mapNotNull { ats(it) }.filter { it > 0.0 }.sorted()
        val atsMedian = if (atsValues.isEmpty()) 1.0 else atsValues[atsValues.size / 2]

        val prevSession = prior.lastOrNull()
        val spotMove = if (prevSession != null && prevSession.underlyingClose > 0.0) {
            spot - prevSession.underlyingClose
        } else {
            session.indexSnapshot?.pointsChange ?: 0.0
        }

        val dte = max(0L, ChronoUnit.DAYS.between(session.tradeDate, expiry))
        val years = max(1L, dte).toDouble() / 365.0

        val features = retained.map { c ->
            val price = c.effectivePrice
            val iv = Pricing.impliedVol(c.optionType, spot, c.strikePrice, years, price)
            val delta = if (iv != null) {
                Pricing.delta(c.optionType, spot, c.strikePrice, years, iv)
            } else {
                approximateDelta(c.optionType, spot, c.strikePrice)
            }
            val deltaSource = if (iv != null) "Black-Scholes implied volatility" else "Approximation (IV not solvable)"

            val actualChange = if (c.prevClosePrice > 0.0) price - c.prevClosePrice else 0.0
            val excessDecay = actualChange - spotMove * delta
            val volume = c.tradedVolumeLots
            val retention = if (volume > 0.0) max(0.0, c.changeInOiLots) / volume else 0.0
            val atsRatio = (ats(c) ?: 0.0) / atsMedian
            val distance = (c.strikePrice - spot) / spot * 100.0
            val belt = when {
                abs(distance) <= com.nifty.sellerfootprint.engine.Rules.CORE_BELT_PCT -> StrikeBelt.CORE
                abs(distance) <= com.nifty.sellerfootprint.engine.Rules.WALL_BELT_PCT -> StrikeBelt.WALL
                else -> StrikeBelt.WING
            }
            val z = zMap[c.optionType to c.strikePrice] ?: 0.0

            StrikeFeatures(
                tradeDate = session.tradeDate,
                expiryDate = expiry,
                dteDays = dte,
                strike = c.strikePrice,
                side = c.optionType,
                distancePct = distance,
                belt = belt,
                oiLots = c.openInterestLots,
                deltaOiLots = c.changeInOiLots,
                zOi = z,
                settlePrice = price,
                priceChange = actualChange,
                excessDecay = excessDecay,
                retention = retention,
                volumeLots = volume,
                atsRatio = atsRatio,
                activeDefense = persistence(c.strikePrice, c.optionType, expiry, priorIndex).second,
                rollFromStrike = rollSource(c.strikePrice, c.optionType, z, spot, zMap),
                delta = delta,
                deltaSource = deltaSource
            )
        }.sortedWith(compareBy({ it.strike }, { it.side }))

        return Chain(
            tradeDate = session.tradeDate,
            expiryDate = expiry,
            spot = spot,
            dailyVol = dailyVol,
            volSource = volSource,
            envelopeLow = envLow,
            envelopeHigh = envHigh,
            strikesInExpiry = strikes.size,
            strikesRetained = retained.map { it.strikePrice }.distinct().size,
            features = features
        )
    }

    fun isReliable(c: OptionContractRecord): Boolean {
        if (!c.strikePrice.isFinite() || c.strikePrice <= 0.0) return false
        if (c.lotSize <= 0 || c.openInterestUnits < 0L) return false
        if (!c.effectivePrice.isFinite() || c.effectivePrice <= 0.0) return false
        if (c.highPrice > 0.0 && c.lowPrice > 0.0 && c.highPrice < c.lowPrice) return false
        return true
    }

    private fun ats(c: OptionContractRecord): Double? =
        if (c.totalTradesExecuted > 0 && c.tradedVolumeLots > 0.0) {
            c.tradedVolumeLots / c.totalTradesExecuted.toDouble()
        } else {
            null
        }

    private fun zScore(c: OptionContractRecord, stats: Map<OptionSide, Pair<Double, Double>>): Double {
        val (mean, sd) = stats.getValue(c.optionType)
        return (c.changeInOiLots - mean) / sd
    }

    /** Only used when implied volatility cannot be solved. Kept explicit so it is visible in the audit. */
    private fun approximateDelta(side: OptionSide, spot: Double, strike: Double): Double {
        val distPct = abs(strike - spot) / spot * 100.0
        val decay = exp(-0.22 * distPct)
        return when (side) {
            OptionSide.CE -> if (strike <= spot) min(0.95, 0.5 + 0.45 * (1.0 - decay)) else 0.5 * decay
            OptionSide.PE -> if (strike >= spot) -min(0.95, 0.5 + 0.45 * (1.0 - decay)) else -0.5 * decay
        }
    }

    /**
     * Counts consecutive prior sessions where this strike stayed in the top 20% of open interest
     * without a breach. Returns (streak, defendedSessions). A defended session also needs added
     * positions and a premium that did not expand. Only the target expiry is used.
     */
    private fun persistence(
        strike: Double,
        side: OptionSide,
        expiry: LocalDate,
        priorIndex: List<SessionIndex>
    ): Pair<Int, Int> {
        var streak = 0
        var defended = 0
        for (past in priorIndex.asReversed()) {
            val match = past.byKey[side to strike] ?: break
            val topThreshold = past.topThreshold[side] ?: break
            val dteThen = max(0L, ChronoUnit.DAYS.between(past.tradeDate, expiry))
            val buffer = Rules.cushionFor(match.effectivePrice, dteThen)
            val breached = when (side) {
                OptionSide.CE -> past.underlyingClose > strike + buffer
                OptionSide.PE -> past.underlyingClose < strike - buffer
            }
            if (breached || match.openInterestLots <= 0.0 || match.openInterestLots < topThreshold) break
            streak++
            val retention = if (match.tradedVolumeLots > 0.0) max(0.0, match.changeInOiLots) / match.tradedVolumeLots else 0.0
            val notExpanding = match.prevClosePrice <= 0.0 || match.effectivePrice <= match.prevClosePrice * 1.03
            if (match.changeInOiLots > 0.0 && retention >= Rules.ANCHOR_RETENTION && notExpanding) defended++
        }
        return streak to defended
    }

    /** Finds a neighbouring inner strike where sellers were covered while this strike gained positions. */
    private fun rollSource(
        strike: Double,
        side: OptionSide,
        z: Double,
        spot: Double,
        zMap: Map<Pair<OptionSide, Double>, Double>
    ): Double? {
        if (z < Rules.ROLL_Z) return null
        for (step in ROLL_STEPS) {
            val inner = if (side == OptionSide.CE) strike - step else strike + step
            val onCorrectSide = if (side == OptionSide.CE) inner >= spot - 100.0 else inner <= spot + 100.0
            if (!onCorrectSide) continue
            val innerZ = zMap[side to inner] ?: continue
            if (innerZ <= Rules.ROLL_INNER_Z) return inner
        }
        return null
    }

    /** Volatility from NSE FOVOLT, else realised 15-session volatility, else a flagged constant. */
    private fun resolveDailyVolatility(
        current: SessionMarketData,
        prior: List<SessionMarketData>
    ): Pair<Double, String> {
        current.volatilityRecord?.dailyVolatility
            ?.takeIf { it.isFinite() && it in 0.002..0.10 }
            ?.let { return it to "NSE FOVOLT" }

        val closes = (prior.takeLast(15) + current).map { it.underlyingClose }.filter { it.isFinite() && it > 0.0 }
        if (closes.size >= 4) {
            val logReturns = (1 until closes.size).map { ln(closes[it] / closes[it - 1]) }
            val sd = standardDeviation(logReturns, logReturns.average())
            if (sd.isFinite() && sd in 0.002..0.10) return sd to "Realised 15-session volatility"
        }
        return 0.0095 to "Fallback constant 0.95% (no volatility data)"
    }

    private fun standardDeviation(values: List<Double>, mean: Double): Double {
        if (values.size < 2) return 0.0
        val variance = values.sumOf { (it - mean) * (it - mean) } / (values.size - 1)
        return sqrt(max(0.0, variance))
    }
}
