package com.nifty.sellerfootprint.engine

import com.nifty.sellerfootprint.model.AnalysisResult
import com.nifty.sellerfootprint.model.FootprintZone
import com.nifty.sellerfootprint.model.ZoneStatus
import java.util.Locale

/**
 * Builds the plain-text report that the share button sends. It is pure Kotlin so it can be
 * unit-tested, and it uses the same wording as the screen via [Narrator].
 */
object ReportExporter {

    fun toText(result: AnalysisResult): String {
        val sb = StringBuilder()
        fun line(text: String = "") {
            sb.append(text).append('\n')
        }

        val summary = Narrator.summarise(
            zones = listOf(result.s1, result.s2, result.r1, result.r2),
            signals = result.signals,
            forward = result.forward,
            outcomeDays = result.quality.outcomeDays
        )

        line("NIFTY SELLER FOOTPRINT")
        line("Session: ${result.selectedTradingDate}  |  Expiry: ${result.selectedExpiry.expiryDate}")
        line(
            "NIFTY close ${Narrator.num(result.niftyClose)} " +
                "(${signed(result.niftyPointsChange, 0)} pts, ${signed(result.niftyPercentChange, 2)}%)  |  " +
                "India VIX ${result.indiaVix?.let { String.format(Locale.US, "%.2f", it) } ?: "n/a"}"
        )
        line("Rules version: ${result.rulesVersion.ifBlank { "unknown" }}")
        line()

        line("SUMMARY")
        line(summary.headline)
        line(summary.detail)
        line()

        line("ZONES FOR THE NEXT SESSION")
        listOf(result.s1, result.s2, result.r1, result.r2).forEach { zone ->
            line(zoneBlock(zone))
        }
        line()

        line("SIGNAL TESTS")
        result.signals.forEach { s ->
            val verdict = s.verdict.label
            val defended = Narrator.pct(s.defendedRate)
            val expected = Narrator.pct(s.expectedRate)
            line("- ${s.id.title}: $verdict. Fired on ${s.firedDays} day(s), ${s.scoredDays} judged. " +
                "Defended $defended vs typical $expected.")
        }
        line()

        line("FORWARD TEST")
        line(Narrator.forwardLine(result.forward))
        line(
            "Backfilled records (not counted): ${result.forward.backfilledPredictions}. " +
                "Predictions saved: ${result.forward.totalSaved}."
        )
        line()

        line("DATA QUALITY")
        line("Sessions used: ${result.quality.sessionsUsed}. Outcome days: ${result.quality.outcomeDays}.")
        line("Volatility source: ${result.quality.dailyVolSource}.")
        if (result.quality.warnings.isEmpty()) {
            line("No warnings.")
        } else {
            result.quality.warnings.forEach { line("Warning: $it") }
        }
        line()

        line("LIMITS")
        result.limitations.forEach { line("- $it") }
        line()
        line("Research output, not a trading recommendation.")
        return sb.toString()
    }

    private fun zoneBlock(zone: FootprintZone): String {
        val title = zone.role.title
        val lower = zone.lowerBoundary
        val upper = zone.upperBoundary
        if (lower == null || upper == null) {
            return "$title: no zone. ${zone.rejectionReason ?: ""}".trimEnd()
        }
        val status = if (zone.status == ZoneStatus.VALIDATED) "VALIDATED" else "CANDIDATE"
        val breakText = Narrator.breakLevel(zone) ?: ""
        val score = zone.evidenceScore?.let { String.format(Locale.US, "%.0f/100", it * 100) } ?: "n/a"
        return buildString {
            append("$title: ${Narrator.num(lower)} to ${Narrator.num(upper)} [$status]. ")
            append("Core ${zone.coreStrike?.let { Narrator.num(it) } ?: "n/a"}, evidence $score. ")
            append(breakText)
            append('\n')
            append("   ").append(zone.explanation)
        }
    }

    private fun signed(value: Double, digits: Int): String {
        val fmt = "%+.${digits}f"
        return String.format(Locale.US, fmt, value)
    }
}
