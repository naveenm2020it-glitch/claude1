package com.nifty.sellerfootprint.ui.components

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.nifty.sellerfootprint.engine.Narrator
import com.nifty.sellerfootprint.model.FootprintZone
import com.nifty.sellerfootprint.model.ZoneRole
import com.nifty.sellerfootprint.model.ZoneStatus

/** One zone: range, where it breaks, how strong the evidence is, and which signals back it. */
@Composable
fun ZoneCard(zone: FootprintZone, spot: Double, modifier: Modifier = Modifier) {
    val isSupport = zone.role == ZoneRole.S1 || zone.role == ZoneRole.S2
    val accent = if (isSupport) Palette.Support else Palette.Resistance
    val lower = zone.lowerBoundary
    val upper = zone.upperBoundary

    Card(
        modifier = modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Text(
                    zone.role.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = accent,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(zone.status.label, statusColor(zone.status))
            }

            if (lower == null || upper == null) {
                Text(
                    zone.rejectionReason ?: "No zone on this side of spot.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                return@Card
            }

            Text(
                "${priceText(lower)} – ${priceText(upper)}",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                distanceText(isSupport, lower, upper, spot) +
                    " · core ${zone.coreStrike?.let { priceText(it) } ?: "n/a"}" +
                    " · cushion ${zone.cushionPoints?.let { String.format(java.util.Locale.US, "%.0f", it) } ?: "n/a"} pts",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            Narrator.breakLevel(zone)?.let {
                Text(it, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
            }

            zone.holdProbability?.let { hold ->
                Text(
                    "Chance it holds next session: ${percentText(hold)} " +
                        "(range ${percentText(zone.holdLow)} to ${percentText(zone.holdHigh)})",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Bold
                )
                zone.touchCoreProbability?.let { touch ->
                    Text(
                        "Chance the session range reaches the core strike: ${percentText(touch)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Text(
                    zone.probabilityBasis,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Text(zone.explanation, style = MaterialTheme.typography.bodyMedium)

            zone.evidenceScore?.let { score ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "Evidence",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        "${String.format(java.util.Locale.US, "%.0f", score * 100)} / 100",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold
                    )
                }
                Meter(score, accent)
            }

            if (zone.firedSignals.isNotEmpty()) {
                Row(
                    modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    zone.firedSignals.forEach { signal ->
                        val validated = signal in zone.validatedBy
                        StatusPill(
                            signal.title,
                            if (validated) Palette.Validated else Palette.Neutral
                        )
                    }
                }
            }

            val confidence = zone.confidenceLower
            Text(
                if (confidence != null) {
                    "At least ${String.format(java.util.Locale.US, "%.0f", confidence * 100)}% of past comparable " +
                        "outcomes held (90% lower bound)."
                } else {
                    "No confidence bound yet. It needs at least ${com.nifty.sellerfootprint.engine.Rules.WILSON_MIN_DAYS} " +
                        "judged days where a validated signal fired."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

private fun distanceText(isSupport: Boolean, lower: Double, upper: Double, spot: Double): String {
    return if (isSupport) {
        val gap = spot - upper
        "${String.format(java.util.Locale.US, "%.0f", gap)} pts below spot"
    } else {
        val gap = lower - spot
        "${String.format(java.util.Locale.US, "%.0f", gap)} pts above spot"
    }
}

fun statusColor(status: ZoneStatus): Color = when (status) {
    ZoneStatus.VALIDATED -> Palette.Validated
    ZoneStatus.CANDIDATE -> Palette.Candidate
    ZoneStatus.NONE -> Palette.Neutral
}
