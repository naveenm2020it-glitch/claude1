package com.nifty.sellerfootprint.engine

import com.nifty.sellerfootprint.model.FootprintZone
import com.nifty.sellerfootprint.model.ForwardScoreboard
import com.nifty.sellerfootprint.model.SignalStat
import com.nifty.sellerfootprint.model.ZoneRole
import com.nifty.sellerfootprint.model.ZoneStatus
import com.nifty.sellerfootprint.model.Verdict
import java.util.Locale

/**
 * Turns engine output into plain-language sentences. Keeping the wording here, rather than in
 * the screen, means the app screen and the shareable report always say the same thing.
 */
object Narrator {

    enum class Tone { CONFIRMED, WATCH, NOTHING }

    /** Minimum prospective zone checks before the forward record is treated as readable. */
    const val FORWARD_READABLE_MIN = 20

    data class Summary(val tone: Tone, val headline: String, val detail: String)

    fun summarise(
        zones: List<FootprintZone>,
        signals: List<SignalStat>,
        forward: ForwardScoreboard,
        outcomeDays: Int
    ): Summary {
        val validated = zones.count { it.status == ZoneStatus.VALIDATED }
        val candidates = zones.count { it.status == ZoneStatus.CANDIDATE }
        val activeSignals = signals.count { it.verdict == Verdict.ACTIVE }

        val (tone, headline) = when {
            validated > 0 -> Tone.CONFIRMED to
                "$validated zone${plural(validated)} backed by a validated signal"
            candidates > 0 -> Tone.WATCH to
                "Seller footprints found, none validated yet"
            else -> Tone.NOTHING to
                "No credible seller footprint within ${Rules.ZONE_MAX_WIDTH.toInt()} points of spot"
        }

        val signalPart = "$activeSignals of ${signals.size} signals beat typical strikes with statistical confidence" +
            " across $outcomeDays past sessions."
        val advice = when (tone) {
            Tone.CONFIRMED -> "Validation is encouraging but still short. Let the forward record confirm it before relying on any zone."
            Tone.WATCH -> "These are hypotheses to watch. None has beaten typical strikes on the evidence so far."
            Tone.NOTHING -> "Nothing stands out on this session. Absence of a zone is also a result."
        }
        return Summary(tone, headline, "$signalPart $advice")
    }

    /** One readable line for the forward test. Honest about sample size. */
    fun forwardLine(forward: ForwardScoreboard): String {
        val prospective = forward.prospectiveZones
        if (prospective == 0) {
            return if (forward.awaitingNextSession > 0) {
                "No prospective predictions scored yet. ${forward.awaitingNextSession} await the next session."
            } else {
                "No prospective predictions yet. Analyse each session on the day it closes to build a clean record."
            }
        }
        val defended = pct(forward.defendedRate)
        val typical = pct(forward.baselineDefendedRate)
        val readable = if (prospective < FORWARD_READABLE_MIN) {
            " Too few checks to judge yet (need $FORWARD_READABLE_MIN)."
        } else {
            ""
        }
        return "Zones defended $defended of $prospective prospective checks. Typical strikes defended $typical.$readable"
    }

    /** Where each zone stops being defended. Support breaks on a close below the lower edge. */
    fun breakLevel(zone: FootprintZone): String? {
        val lower = zone.lowerBoundary ?: return null
        val upper = zone.upperBoundary ?: return null
        return when (zone.role) {
            ZoneRole.S1, ZoneRole.S2 -> "A close below ${num(lower)} would break ${zone.role.code}."
            ZoneRole.R1, ZoneRole.R2 -> "A close above ${num(upper)} would break ${zone.role.code}."
        }
    }

    /** Plain sentence describing what the zone is, for the zone card. */
    fun zoneSentence(zone: FootprintZone): String {
        val lower = zone.lowerBoundary ?: return zone.rejectionReason ?: "No zone on this side of spot."
        val upper = zone.upperBoundary ?: return ""
        val side = if (zone.role == ZoneRole.S1 || zone.role == ZoneRole.S2) "support" else "resistance"
        val status = if (zone.status == ZoneStatus.VALIDATED) "validated" else "a candidate"
        return "${zone.role.code} is $status $side between ${num(lower)} and ${num(upper)}."
    }

    private fun plural(n: Int) = if (n == 1) "" else "s"

    fun num(value: Double): String = String.format(Locale.US, "%,.0f", value)

    fun pct(value: Double?): String =
        value?.let { String.format(Locale.US, "%.0f%%", it * 100.0) } ?: "n/a"

    enum class VerificationState { BUILDING, VERIFIED, NOT_SUPPORTED }

    data class Verification(
        val state: VerificationState,
        val checked: Int,
        val needed: Int,
        val message: String
    )

    /**
     * Whether the model's zones are verified. Verified needs [FORWARD_READABLE_MIN] prospective
     * zone checks AND a defence rate at least [VERIFY_MARGIN] above typical strikes. Until both
     * hold, no zone should be described as verified.
     */
    const val VERIFY_MARGIN = 0.05

    fun verification(forward: ForwardScoreboard): Verification {
        val checked = forward.prospectiveZones
        val needed = FORWARD_READABLE_MIN
        if (checked < needed) {
            return Verification(
                VerificationState.BUILDING,
                checked,
                needed,
                "Not verified yet: $checked of $needed prospective zone checks recorded. " +
                    "Keep analysing each session on the day it closes."
            )
        }
        val defended = forward.defendedRate
        val typical = forward.baselineDefendedRate
        if (defended == null || typical == null) {
            return Verification(
                VerificationState.BUILDING,
                checked,
                needed,
                "Not verified yet: the typical-strike comparison is not available for this window."
            )
        }
        return if (defended >= typical + VERIFY_MARGIN) {
            Verification(
                VerificationState.VERIFIED,
                checked,
                needed,
                "Verified: zones defended ${pct(defended)} of checks against ${pct(typical)} for typical strikes."
            )
        } else {
            Verification(
                VerificationState.NOT_SUPPORTED,
                checked,
                needed,
                "Not supported: zones defended ${pct(defended)} against ${pct(typical)} for typical strikes. " +
                    "Treat these levels as unproven."
            )
        }
    }
}
