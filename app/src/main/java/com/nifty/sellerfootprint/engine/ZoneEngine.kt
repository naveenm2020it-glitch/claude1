package com.nifty.sellerfootprint.engine

import com.nifty.sellerfootprint.model.FootprintZone
import com.nifty.sellerfootprint.model.OptionSide
import com.nifty.sellerfootprint.model.SignalId
import com.nifty.sellerfootprint.model.SignalStat
import com.nifty.sellerfootprint.model.StrikeFeatures
import com.nifty.sellerfootprint.model.StrikeKey
import com.nifty.sellerfootprint.model.ZoneRole
import com.nifty.sellerfootprint.model.ZoneStatus
import com.nifty.sellerfootprint.model.Verdict
import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Builds S1, S2, R1 and R2 from the selected session's footprints.
 *
 * Geometry: each zone is ONE strike plus a premium cushion behind it. Two strikes 50 points
 * apart already span 50 points before the cushion is added, so merging neighbours could never
 * fit the 50-point ceiling. Neighbouring writing is therefore reported as corroboration in the
 * zone's explanation rather than widening the zone.
 *
 * - S1 and R1 are the nearest credible footprints; S2 and R2 are the next ones that do not overlap.
 * - Zone bounds use the same cushion rule the validation test uses.
 * - Status is VALIDATED only if a signal that beat typical strikes fired on the zone's strike.
 * - Participant data is not part of the score.
 */
object ZoneEngine {

    data class ZoneBundle(
        val s1: FootprintZone,
        val s2: FootprintZone,
        val r1: FootprintZone,
        val r2: FootprintZone
    )

    private data class Scored(val feature: StrikeFeatures, val score: Double, val fired: Set<SignalId>)

    private data class Candidate(
        val side: OptionSide,
        val members: List<Scored>,
        val core: Scored,
        val lower: Double,
        val upper: Double,
        val cushion: Double,
        val fired: Set<SignalId>,
        val validatedBy: Set<SignalId>,
        val neighbourNote: String?
    ) {
        val width: Double
            get() = upper - lower
    }

    fun build(
        spot: Double,
        dteDays: Long,
        features: List<StrikeFeatures>,
        signals: Map<StrikeKey, Set<SignalId>>,
        stats: Map<SignalId, SignalStat>
    ): ZoneBundle {
        val active: Set<SignalId> = stats.filterValues { it.verdict == Verdict.ACTIVE }.keys
        val byKey = features.associateBy { it.key }

        val scored = features
            .filter { ValidationEngine.isRelevant(it, spot) }
            .map { f ->
                val fired = signals[f.key].orEmpty()
                Scored(f, scoreOf(f, fired, byKey), fired)
            }
            .filter { it.score >= Rules.ZONE_MIN_SCORE }

        val supports = singles(
            scored.filter { it.feature.side == OptionSide.PE }.sortedByDescending { it.feature.strike },
            OptionSide.PE, spot, dteDays, active, byKey
        )
        val resistances = singles(
            scored.filter { it.feature.side == OptionSide.CE }.sortedBy { it.feature.strike },
            OptionSide.CE, spot, dteDays, active, byKey
        )

        val s1 = supports.firstOrNull()
        val s2 = s1?.let { first -> supports.firstOrNull { it.upper <= first.lower - Rules.ZONE_SEPARATION } }
        val r1 = resistances.firstOrNull()
        val r2 = r1?.let { first -> resistances.firstOrNull { it.lower >= first.upper + Rules.ZONE_SEPARATION } }

        return ZoneBundle(
            s1 = toZone(ZoneRole.S1, s1, stats),
            s2 = toZone(ZoneRole.S2, s2, stats),
            r1 = toZone(ZoneRole.R1, r1, stats),
            r2 = toZone(ZoneRole.R2, r2, stats)
        )
    }

    /**
     * Evidence score in 0..1. Weights are fixed, not learned from the window.
     * Open-interest impulse 30%, retention 20%, multi-day persistence 20%,
     * premium absorption 15%, signal support 15%. Penalties apply for distance beyond 2.5%
     * and for strong opposite-side writing at the same strike.
     */
    private fun scoreOf(f: StrikeFeatures, fired: Set<SignalId>, byKey: Map<StrikeKey, StrikeFeatures>): Double {
        val oi = (f.zOi / 3.0).coerceIn(0.0, 1.0)
        val retention = (f.retention / Rules.RETENTION_SCALE).coerceIn(0.0, 1.0)
        val persistence = (f.activeDefense / 4.0).coerceIn(0.0, 1.0)
        val absorption = (-f.excessDecay / max(10.0, f.settlePrice * 0.35)).coerceIn(0.0, 1.0)
        val signalSupport = min(1.0, fired.size / 2.0)
        val base = 0.30 * oi + 0.20 * retention + 0.20 * persistence + 0.15 * absorption + 0.15 * signalSupport

        val distancePenalty = min(0.15, max(0.0, kotlin.math.abs(f.distancePct) - 2.5) * 0.05)
        val opposite = byKey[StrikeKey(if (f.side == OptionSide.PE) OptionSide.CE else OptionSide.PE, f.strike)]
        val conflictPenalty = if (opposite != null && opposite.zOi >= 1.25 && opposite.retention >= 0.14) 0.10 else 0.0

        return (base - distancePenalty - conflictPenalty).coerceIn(0.0, 1.0)
    }

    /**
     * One candidate per eligible strike, in order of distance from spot. A candidate is kept only
     * if its width (strike plus cushion) fits the ceiling.
     */
    private fun singles(
        ordered: List<Scored>,
        side: OptionSide,
        spot: Double,
        dteDays: Long,
        active: Set<SignalId>,
        byKey: Map<StrikeKey, StrikeFeatures>
    ): List<Candidate> =
        ordered.map { makeCandidate(listOf(it), side, spot, dteDays, active, byKey) }
            .filter { it.width <= Rules.ZONE_MAX_WIDTH }

    private fun makeCandidate(
        members: List<Scored>,
        side: OptionSide,
        spot: Double,
        dteDays: Long,
        active: Set<SignalId>,
        byKey: Map<StrikeKey, StrikeFeatures>
    ): Candidate {
        val core = members.maxByOrNull { it.score } ?: members.first()
        val cushion = Rules.cushionFor(core.feature.settlePrice, dteDays)
        val strikes = members.map { it.feature.strike }
        val lowStrike = strikes.minOrNull() ?: core.feature.strike
        val highStrike = strikes.maxOrNull() ?: core.feature.strike

        val lower: Double
        val upper: Double
        if (side == OptionSide.PE) {
            upper = min(highStrike, spot - Rules.SPOT_CLEARANCE)
            var low = lowStrike - cushion
            if (upper - low < Rules.ZONE_MIN_WIDTH) low = upper - Rules.ZONE_MIN_WIDTH
            lower = low
        } else {
            lower = max(lowStrike, spot + Rules.SPOT_CLEARANCE)
            var up = highStrike + cushion
            if (up - lower < Rules.ZONE_MIN_WIDTH) up = lower + Rules.ZONE_MIN_WIDTH
            upper = up
        }

        val fired = members.flatMap { it.fired }.toSet()
        return Candidate(
            side = side,
            members = members,
            core = core,
            lower = Rules.roundToQuarter(lower),
            upper = Rules.roundToQuarter(upper),
            cushion = cushion,
            fired = fired,
            validatedBy = fired.intersect(active),
            neighbourNote = neighbourNote(core.feature, byKey)
        )
    }

    /** Notes writing at the adjacent strikes on the same side, as corroboration only. */
    private fun neighbourNote(f: StrikeFeatures, byKey: Map<StrikeKey, StrikeFeatures>): String? {
        val adjacent = listOfNotNull(
            byKey[StrikeKey(f.side, f.strike - 50.0)],
            byKey[StrikeKey(f.side, f.strike + 50.0)]
        ).filter { it.zOi >= Rules.ABSORPTION_Z && it.deltaOiLots > 0.0 }
        if (adjacent.isEmpty()) return null
        val names = adjacent.joinToString(" and ") { "${it.strike.toInt()}" }
        return "neighbouring ${if (adjacent.size == 1) "strike" else "strikes"} $names also gained positions"
    }

    private fun toZone(role: ZoneRole, candidate: Candidate?, stats: Map<SignalId, SignalStat>): FootprintZone {
        if (candidate == null) {
            return FootprintZone(
                role = role,
                status = ZoneStatus.NONE,
                coreStrike = null,
                lowerBoundary = null,
                upperBoundary = null,
                widthPoints = null,
                evidenceScore = null,
                confidenceLower = null,
                strikes = emptyList(),
                firedSignals = emptyList(),
                validatedBy = emptyList(),
                oiLots = 0L,
                deltaOiLots = 0L,
                zScore = null,
                retention = null,
                persistenceSessions = 0,
                premium = null,
                cushionPoints = null,
                explanation = "",
                rejectionReason = "No seller footprint scored at least ${String.format(Locale.US, "%.2f", Rules.ZONE_MIN_SCORE)} and fitted inside the ${Rules.ZONE_MAX_WIDTH.toInt()}-point ceiling on this side of spot.",
            )
        }
        val f = candidate.core.feature
        val status = if (candidate.validatedBy.isEmpty()) ZoneStatus.CANDIDATE else ZoneStatus.VALIDATED
        val confidence = candidate.validatedBy
            .mapNotNull { stats[it] }
            .maxByOrNull { it.firedDays }
            ?.confidenceLower

        return FootprintZone(
            role = role,
            status = status,
            coreStrike = f.strike,
            lowerBoundary = candidate.lower,
            upperBoundary = candidate.upper,
            widthPoints = candidate.width,
            evidenceScore = candidate.core.score,
            confidenceLower = confidence,
            strikes = candidate.members.map { it.feature.strike }.sorted(),
            firedSignals = candidate.fired.sortedBy { it.ordinal },
            validatedBy = candidate.validatedBy.sortedBy { it.ordinal },
            oiLots = candidate.members.sumOf { max(0.0, it.feature.oiLots) }.toLong(),
            deltaOiLots = candidate.members.sumOf { it.feature.deltaOiLots }.toLong(),
            zScore = f.zOi,
            retention = f.retention,
            persistenceSessions = candidate.members.maxOf { it.feature.activeDefense },
            premium = f.settlePrice,
            cushionPoints = candidate.cushion,
            explanation = explain(candidate),
            rejectionReason = null
        )
    }

    private fun explain(candidate: Candidate): String {
        val f = candidate.core.feature
        val points = mutableListOf<String>()
        points.add("open interest rose by ${f.deltaOiLots.toLong()} lots at ${f.strike.toInt()} ${f.side} (z-score ${fmt(f.zOi, 1)})")
        if (f.retention >= 0.14) {
            points.add("${fmt(f.retention * 100.0, 0)}% of traded volume stayed as new positions")
        }
        if (f.excessDecay < 0.0) {
            points.add("the premium fell faster than the index move explains")
        }
        if (f.activeDefense >= 2) {
            points.add("sellers held this strike through ${f.activeDefense} earlier sessions")
        }
        f.rollFromStrike?.let { points.add("positions were rolled in from ${it.toInt()}") }
        candidate.neighbourNote?.let { points.add(it) }
        if (candidate.validatedBy.isNotEmpty()) {
            points.add("validated by ${candidate.validatedBy.sortedBy { it.ordinal }.joinToString { it.title }}")
        } else {
            points.add("no signal has validated yet, so this is a candidate to watch")
        }
        val sentence = points.joinToString("; ")
        return sentence.replaceFirstChar { it.uppercase() } + "."
    }

    private fun fmt(value: Double, digits: Int): String = String.format(Locale.US, "%.${digits}f", value)
}
