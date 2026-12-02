package com.nifty.sellerfootprint.engine

import com.nifty.sellerfootprint.model.OptionSide
import com.nifty.sellerfootprint.model.Outcome
import com.nifty.sellerfootprint.model.SignalId
import com.nifty.sellerfootprint.model.SignalStat
import com.nifty.sellerfootprint.model.StrikeBelt
import com.nifty.sellerfootprint.model.StrikeFeatures
import com.nifty.sellerfootprint.model.StrikeKey
import com.nifty.sellerfootprint.model.Verdict
import java.time.LocalDate
import kotlin.math.abs

/**
 * Tests whether each signal beat ordinary strikes on past sessions.
 *
 * Guarantees:
 * - No look-ahead. The "typical strike" rate used to judge a day comes only from days
 *   whose outcomes were already known when that day closed.
 * - One observation per signal per day (the strongest firing strike), so overlapping
 *   strikes on one day are not counted as independent evidence.
 * - Signals are only counted on strikes that could form a zone (relevant strikes). A signal
 *   on a far strike can no longer drop out silently.
 * - A signal is ACTIVE only if the lower confidence bound of its defence rate, corrected for
 *   testing [Rules.SIGNAL_COUNT] signals, clears the typical rate, and it has not
 *   underperformed in the most recent outcome days.
 */
object ValidationEngine {

    /** Range of the session after a given day. [date] is the trading date of that session. */
    data class NextDay(val high: Double, val low: Double, val close: Double, val date: LocalDate? = null)

    data class DayInput(
        val tradeDate: LocalDate,
        val spot: Double,
        val features: List<StrikeFeatures>,
        val signals: Map<StrikeKey, Set<SignalId>>,
        val next: NextDay?
    )

    data class Evaluation(
        val signalStats: Map<SignalId, SignalStat>,
        /** Defence rate across the whole window. Shown for context only; never used to judge signals. */
        val baselineDefendedRate: Double?,
        val outcomeDays: Int
    )

    private data class Observation(val defended: Boolean, val expected: Double, val holdout: Boolean)

    private class Tally {
        var defended = 0
        var total = 0
    }

    /** Strikes that can be a zone or a signal reference: non-wing, within the zone range, on the correct side of spot. */
    fun isRelevant(f: StrikeFeatures, spot: Double): Boolean {
        if (SignalEngine.isTailFiltered(f)) return false
        if (abs(f.distancePct) > Rules.ZONE_MAX_DISTANCE_PCT) return false
        return when (f.side) {
            OptionSide.PE -> f.strike < spot
            OptionSide.CE -> f.strike > spot
        }
    }

    /** The zone a strike defends: the cushion behind it, using the same cushion rule as trading. */
    fun zoneOf(f: StrikeFeatures): Pair<Double, Double> {
        val buffer = Rules.cushionFor(f.settlePrice, f.dteDays)
        return if (f.side == OptionSide.PE) {
            (f.strike - buffer) to f.strike
        } else {
            f.strike to (f.strike + buffer)
        }
    }

    /**
     * Classifies the next session against a support or resistance band [lower, upper].
     * BROKE: price travelled beyond the far edge of the band.
     * PROBED: price touched the band but stayed on the defended side.
     * HELD: price never reached the band.
     */
    fun classify(isSupport: Boolean, lower: Double, upper: Double, next: NextDay): Outcome =
        if (isSupport) {
            when {
                next.low < lower -> Outcome.BROKE
                next.low <= upper -> Outcome.PROBED
                else -> Outcome.HELD
            }
        } else {
            when {
                next.high > upper -> Outcome.BROKE
                next.high >= lower -> Outcome.PROBED
                else -> Outcome.HELD
            }
        }

    fun evaluate(days: List<DayInput>): Evaluation {
        val usable = days.filter { it.next != null }
        val holdoutStart = usable.size - Rules.HOLDOUT_DAYS

        // Outcome of every relevant strike on each usable day, judged on the next session only.
        val outcomesByDay = HashMap<LocalDate, Map<StrikeKey, Outcome>>()
        for (day in usable) {
            val next = day.next ?: continue
            val map = HashMap<StrikeKey, Outcome>()
            for (f in day.features) {
                if (!isRelevant(f, day.spot)) continue
                val (lower, upper) = zoneOf(f)
                map[f.key] = classify(f.side == OptionSide.PE, lower, upper, next)
            }
            outcomesByDay[day.tradeDate] = map
        }

        // Walk forward in time. When day j is judged, only outcomes from days before j are in
        // the typical-rate pool. Day j-1's outcome became known when day j closed.
        val cells = HashMap<Pair<OptionSide, StrikeBelt>, Tally>()
        val overall = Tally()
        val observations = SignalId.values().associateWith { ArrayList<Observation>() }
        val firedCounts = SignalId.values().associateWith { 0 }.toMutableMap()

        var previousFeatures: List<StrikeFeatures> = emptyList()
        var previousOutcomes: Map<StrikeKey, Outcome> = emptyMap()

        usable.forEachIndexed { index, day ->
            absorb(previousFeatures, previousOutcomes, cells, overall)
            val outcomes = outcomesByDay[day.tradeDate].orEmpty()

            for (id in SignalId.values()) {
                val representative = day.features
                    .filter { f -> isRelevant(f, day.spot) && day.signals[f.key]?.contains(id) == true }
                    .maxByOrNull { it.zOi } ?: continue
                firedCounts[id] = (firedCounts[id] ?: 0) + 1
                val outcome = outcomes[representative.key] ?: continue
                val expected = typicalRate(representative.side, representative.belt, cells, overall) ?: continue
                observations.getValue(id).add(
                    Observation(
                        defended = outcome != Outcome.BROKE,
                        expected = expected,
                        holdout = index >= holdoutStart
                    )
                )
            }

            previousFeatures = day.features
            previousOutcomes = outcomes
        }

        // Display-only window average.
        val windowDefended = usable.sumOf { day ->
            outcomesByDay[day.tradeDate].orEmpty().values.count { it != Outcome.BROKE }
        }
        val windowTotal = usable.sumOf { day -> outcomesByDay[day.tradeDate].orEmpty().size }
        val windowRate = if (windowTotal > 0) windowDefended.toDouble() / windowTotal else null

        val stats = SignalId.values().associateWith { id ->
            buildStat(id, observations.getValue(id), firedCounts[id] ?: 0)
        }

        return Evaluation(
            signalStats = stats,
            baselineDefendedRate = windowRate,
            outcomeDays = usable.size
        )
    }

    /** Adds one day's known outcomes to the typical-rate pool. */
    private fun absorb(
        features: List<StrikeFeatures>,
        outcomes: Map<StrikeKey, Outcome>,
        cells: MutableMap<Pair<OptionSide, StrikeBelt>, Tally>,
        overall: Tally
    ) {
        for (f in features) {
            val outcome = outcomes[f.key] ?: continue
            val cell = cells.getOrPut(f.side to f.belt) { Tally() }
            cell.total++
            overall.total++
            if (outcome != Outcome.BROKE) {
                cell.defended++
                overall.defended++
            }
        }
    }

    /**
     * Typical defence rate for the same side and belt, learned from earlier days only.
     * Returns null until enough history exists, so early days are not judged against a guess.
     */
    private fun typicalRate(
        side: OptionSide,
        belt: StrikeBelt,
        cells: Map<Pair<OptionSide, StrikeBelt>, Tally>,
        overall: Tally
    ): Double? {
        val cell = cells[side to belt]
        if (cell != null && cell.total >= Rules.BASELINE_MIN_OBSERVATIONS) {
            return cell.defended.toDouble() / cell.total
        }
        if (overall.total >= Rules.BASELINE_MIN_OBSERVATIONS) {
            return overall.defended.toDouble() / overall.total
        }
        return null
    }

    private fun buildStat(id: SignalId, observations: List<Observation>, firedDays: Int): SignalStat {
        val n = observations.size
        val defended = if (n > 0) observations.count { it.defended }.toDouble() / n else null
        val expected = if (n > 0) observations.map { it.expected }.average() else null
        val lift = if (defended != null && expected != null) defended - expected else null

        val holdout = observations.filter { it.holdout }
        val holdoutLift = if (holdout.isNotEmpty()) {
            holdout.count { it.defended }.toDouble() / holdout.size - holdout.map { it.expected }.average()
        } else {
            null
        }

        val verdict = when {
            n < Rules.MIN_FIRED_DAYS -> Verdict.INSUFFICIENT
            holdout.size < Rules.MIN_HOLDOUT_FIRED_DAYS -> Verdict.INSUFFICIENT
            defended != null && expected != null && lift != null &&
                lift >= Rules.ACTIVE_MIN_LIFT &&
                (holdoutLift ?: -1.0) >= 0.0 &&
                Rules.wilsonLowerBound(defended, n, Rules.SIGNAL_CONFIDENCE_Z) > expected -> Verdict.ACTIVE
            else -> Verdict.NO_EDGE
        }

        val confidence = if (defended != null && n >= Rules.WILSON_MIN_DAYS) {
            Rules.wilsonLowerBound(defended, n)
        } else {
            null
        }

        return SignalStat(
            id = id,
            firedDays = firedDays,
            defendedRate = defended,
            expectedRate = expected,
            lift = lift,
            holdoutDays = holdout.size,
            holdoutLift = holdoutLift,
            confidenceLower = confidence,
            verdict = verdict,
            pendingFire = false,
            scoredDays = n
        )
    }
}
