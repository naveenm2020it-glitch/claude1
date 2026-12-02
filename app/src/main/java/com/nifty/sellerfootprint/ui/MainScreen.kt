package com.nifty.sellerfootprint.ui

import android.content.Context
import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.nifty.sellerfootprint.data.AnalysisHistoryItem
import com.nifty.sellerfootprint.engine.Narrator
import com.nifty.sellerfootprint.engine.NearbyLevel
import com.nifty.sellerfootprint.engine.NearestLevels
import com.nifty.sellerfootprint.engine.ReportExporter
import com.nifty.sellerfootprint.engine.Rules
import com.nifty.sellerfootprint.model.AnalysisResult
import com.nifty.sellerfootprint.model.DataQuality
import com.nifty.sellerfootprint.model.ExpiryOption
import com.nifty.sellerfootprint.model.FootprintZone
import com.nifty.sellerfootprint.model.ForwardScoreboard
import com.nifty.sellerfootprint.model.SignalStat
import com.nifty.sellerfootprint.model.TempStorageStats
import com.nifty.sellerfootprint.model.Verdict
import com.nifty.sellerfootprint.model.ZoneStatus
import com.nifty.sellerfootprint.ui.components.KeyValue
import com.nifty.sellerfootprint.ui.components.MetricTile
import com.nifty.sellerfootprint.ui.components.Meter
import com.nifty.sellerfootprint.ui.components.Palette
import com.nifty.sellerfootprint.ui.components.PriceLadder
import com.nifty.sellerfootprint.ui.components.SectionCard
import com.nifty.sellerfootprint.ui.components.SegmentBar
import com.nifty.sellerfootprint.ui.components.StatusPill
import com.nifty.sellerfootprint.ui.components.ZoneCard
import com.nifty.sellerfootprint.ui.components.percentText
import com.nifty.sellerfootprint.ui.components.priceText
import com.nifty.sellerfootprint.ui.components.signedPointsText
import com.nifty.sellerfootprint.ui.theme.AppThemeMode
import java.time.format.DateTimeFormatter
import java.util.Locale

private val DateFormatter = DateTimeFormatter.ofPattern("EEE dd MMM yyyy", Locale.ENGLISH)

private enum class Tone { CONFIRMED, WATCH, NOTHING }

private fun toneOf(result: AnalysisResult): Tone {
    val zones = listOf(result.s1, result.s2, result.r1, result.r2)
    return when {
        zones.any { it.status == ZoneStatus.VALIDATED } -> Tone.CONFIRMED
        zones.any { it.status == ZoneStatus.CANDIDATE } -> Tone.WATCH
        else -> Tone.NOTHING
    }
}

private val tabTitles = listOf("Overview", "Zones", "Evidence", "Record")

@Composable
fun MainScreen(viewModel: MainViewModel) {
    val state by viewModel.uiState.collectAsState()
    val result = state.analysisResult
    val context = LocalContext.current
    var tabIndex by rememberSaveable { mutableStateOf(0) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
            .statusBarsPadding()
            .navigationBarsPadding()
    ) {
        AppHeader(result = result, onShare = { shareReport(context, it) })
        TabRow(
            selectedTabIndex = tabIndex,
            containerColor = MaterialTheme.colorScheme.background
        ) {
            tabTitles.forEachIndexed { index, title ->
                Tab(
                    selected = tabIndex == index,
                    onClick = { tabIndex = index },
                    text = { Text(title, fontWeight = FontWeight.SemiBold) }
                )
            }
        }
        when (tabIndex) {
            0 -> OverviewTab(state, viewModel, Modifier.weight(1f))
            1 -> ZonesTab(result, Modifier.weight(1f))
            2 -> EvidenceTab(result, Modifier.weight(1f))
            else -> RecordTab(state, viewModel, Modifier.weight(1f))
        }
    }
}

// ---------------------------------------------------------------------------
// Header
// ---------------------------------------------------------------------------

@Composable
private fun AppHeader(result: AnalysisResult?, onShare: (AnalysisResult) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "NIFTY Seller Footprint",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold
            )
            Text(
                "Where option sellers appear to defend the index, checked against earlier sessions.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (result != null) {
            TextButton(onClick = { onShare(result) }) { Text("Share") }
        }
    }
}

private fun shareReport(context: Context, result: AnalysisResult) {
    val intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "NIFTY seller footprint ${result.selectedTradingDate}")
        putExtra(Intent.EXTRA_TEXT, ReportExporter.toText(result))
    }
    context.startActivity(Intent.createChooser(intent, "Share report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

// ---------------------------------------------------------------------------
// Overview
// ---------------------------------------------------------------------------

@Composable
private fun OverviewTab(state: MainUiState, viewModel: MainViewModel, modifier: Modifier) {
    val result = state.analysisResult
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (result != null) {
            item { MarketCard(result) }
        }
        item {
            SessionControls(
                state = state,
                onShiftDate = viewModel::shiftTradingDate,
                onExpiryChanged = viewModel::onExpiryManuallyChanged,
                onRun = { viewModel.runAnalysis() }
            )
        }
        state.infoBannerMessage?.let { message ->
            item { NoticeCard(message, isError = false, onDismiss = viewModel::dismissInfoBanner) }
        }
        state.errorMessage?.let { message ->
            item { NoticeCard(message, isError = true, onDismiss = null) }
        }
        if (state.isLoading) {
            item { LoadingCard(state.progressMessage) }
        }
        if (result != null) {
            item { NearestLevelsCard(result) }
            item { VerdictCard(result) }
            item { MetricRow(result) }
            item {
                SectionCard(
                    title = "Map for the next session",
                    subtitle = "Drawn to scale. Solid bands are validated, outlined bands are candidates."
                ) {
                    val drawable = listOf(result.s1, result.s2, result.r1, result.r2)
                        .any { it.lowerBoundary != null && it.upperBoundary != null }
                    if (drawable) {
                        PriceLadder(
                            spot = result.niftyClose,
                            zones = listOf(result.r2, result.r1, result.s1, result.s2)
                        )
                        Text(
                            "Support sits below spot (green). Resistance sits above it (red).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Text(
                            "No zone is drawn. No seller footprint met the evidence rules on either side of spot.",
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }
            item { WatchCard(result) }
        } else if (!state.isLoading) {
            item { EmptyCard() }
        }
    }
}

@Composable
private fun MarketCard(result: AnalysisResult) {
    val up = result.niftyPointsChange >= 0
    val changeColor = if (up) Palette.Support else Palette.Resistance
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                "NIFTY 50 close",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    String.format(Locale.US, "%,.2f", result.niftyClose),
                    style = MaterialTheme.typography.displaySmall,
                    fontWeight = FontWeight.Bold
                )
                Spacer(Modifier.width(12.dp))
                Text(
                    "${if (up) "▲" else "▼"} ${String.format(Locale.US, "%+.0f", result.niftyPointsChange)} " +
                        "(${String.format(Locale.US, "%+.2f", result.niftyPercentChange)}%)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = changeColor
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StatusPill("Session ${result.selectedTradingDate.format(DateFormatter)}", Palette.Neutral)
                StatusPill("Expiry ${result.selectedExpiry.expiryDate}", Palette.Neutral)
                StatusPill(
                    "VIX ${result.indiaVix?.let { String.format(Locale.US, "%.2f", it) } ?: "n/a"}",
                    Palette.Neutral
                )
            }
        }
    }
}

@Composable
private fun SessionControls(
    state: MainUiState,
    onShiftDate: (Int) -> Unit,
    onExpiryChanged: (ExpiryOption) -> Unit,
    onRun: () -> Unit
) {
    SectionCard(
        title = "Choose a session",
        subtitle = "The analysis uses the ${com.nifty.sellerfootprint.engine.Rules.WINDOW_SESSIONS} trading sessions (about one year) ending on the selected day. Cached files are reused."
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            OutlinedButton(onClick = { onShiftDate(-1) }, enabled = !state.isLoading) { Text("◀ Prev") }
            Column(
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    state.selectedTradingDate.format(DateFormatter),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold
                )
                if (!state.isDateValid) {
                    Text(
                        state.dateValidationError ?: "Not a trading day",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        textAlign = TextAlign.Center
                    )
                }
            }
            OutlinedButton(onClick = { onShiftDate(1) }, enabled = !state.isLoading) { Text("Next ▶") }
        }

        if (state.availableExpiries.isNotEmpty()) {
            Text("Expiry", style = MaterialTheme.typography.labelLarge)
            Row(
                modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                state.availableExpiries.forEach { expiry ->
                    FilterChip(
                        selected = state.selectedExpiry?.expiryDate == expiry.expiryDate,
                        onClick = { onExpiryChanged(expiry) },
                        enabled = !state.isLoading,
                        label = {
                            Text("${expiry.expiryDate} · ${if (expiry.isMonthly) "Monthly" else "Weekly"}")
                        }
                    )
                }
            }
        }

        Button(
            onClick = onRun,
            enabled = state.isDateValid && !state.isLoading,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(if (state.isLoading) "Analysing…" else "Run analysis")
        }
    }
}

@Composable
private fun NoticeCard(text: String, isError: Boolean, onDismiss: (() -> Unit)?) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.secondaryContainer
        )
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(text, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (onDismiss != null) {
                TextButton(onClick = onDismiss) { Text("Dismiss") }
            }
        }
    }
}

@Composable
private fun LoadingCard(progress: String) {
    SectionCard(title = "Working", subtitle = progress.ifBlank { "Starting…" }) {
        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun EmptyCard() {
    SectionCard(
        title = "No analysis yet",
        subtitle = "Choose a session and expiry, then run the analysis. The first run downloads about a year of NSE files. Later runs use the cache."
    ) {
        Text(
            "You will get a plain-language verdict, a map of zones against spot, the zones themselves, " +
                "the signal tests and a forward record that grows each time you analyse a session.",
            style = MaterialTheme.typography.bodyMedium
        )
    }
}

@Composable
private fun NearestLevelsCard(result: AnalysisResult) {
    val zones = listOf(result.s1, result.s2, result.r1, result.r2)
    val (support, resistance) = NearestLevels.find(result.niftyClose, zones)
    SectionCard(
        title = "Nearest support and resistance to the close",
        subtitle = "Close ${priceText(result.niftyClose)}. Distances are measured from the close to the zone edge."
    ) {
        LevelRow("Support", support, Palette.Support, "below")
        HorizontalDivider()
        LevelRow("Resistance", resistance, Palette.Resistance, "above")
    }
}

@Composable
private fun LevelRow(label: String, level: NearbyLevel?, color: Color, direction: String) {
    if (level == null) {
        Text(
            "No ${label.lowercase()} zone found near the close.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        return
    }
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.weight(1f)) {
            Text(label, style = MaterialTheme.typography.labelLarge, color = color, fontWeight = FontWeight.Bold)
            Text(
                "${priceText(level.lower)} – ${priceText(level.upper)}",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(
                "${String.format(Locale.US, "%.0f", level.distancePoints)} pts $direction",
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            StatusPill(level.status.label, if (level.status == ZoneStatus.VALIDATED) Palette.Validated else Palette.Candidate)
        }
    }
}

@Composable
private fun VerdictCard(result: AnalysisResult) {
    val container = when (toneOf(result)) {
        Tone.CONFIRMED -> MaterialTheme.colorScheme.primaryContainer
        Tone.WATCH -> MaterialTheme.colorScheme.tertiaryContainer
        Tone.NOTHING -> MaterialTheme.colorScheme.surfaceVariant
    }
    SectionCard(title = result.headline, containerColor = container) {
        Text(result.headlineDetail, style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun MetricRow(result: AnalysisResult) {
    val zones = listOf(result.s1, result.s2, result.r1, result.r2)
    val validated = zones.count { it.status == ZoneStatus.VALIDATED }
    val activeSignals = result.signals.count { it.verdict == Verdict.ACTIVE }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
        MetricTile("Validated zones", "$validated of 4", Modifier.weight(1f))
        MetricTile("Signals validated", "$activeSignals of ${result.signals.size}", Modifier.weight(1f))
        MetricTile("Forward defended", percentText(result.forward.defendedRate), Modifier.weight(1f))
    }
}

@Composable
private fun WatchCard(result: AnalysisResult) {
    val zones = listOf(result.s1, result.s2, result.r1, result.r2).filter { it.lowerBoundary != null }
    SectionCard(
        title = "What would break each zone",
        subtitle = "A break is a close beyond the far edge of the zone. Wicks alone do not count."
    ) {
        if (zones.isEmpty()) {
            Text("Nothing to watch. No zone was found for the next session.", style = MaterialTheme.typography.bodyMedium)
        }
        zones.forEachIndexed { index, zone ->
            if (index > 0) HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                StatusPill(
                    zone.role.code,
                    if (zone.role.code.startsWith("S")) Palette.Support else Palette.Resistance
                )
                Text(
                    Narrator.breakLevel(zone) ?: "",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Zones
// ---------------------------------------------------------------------------

@Composable
private fun ZonesTab(result: AnalysisResult?, modifier: Modifier) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (result == null) {
            item { EmptyCard() }
            return@LazyColumn
        }
        item {
            SectionCard(
                title = "Zones for the next session",
                subtitle = "Each zone is one strike plus a premium cushion behind it. " +
                    "Zones apply to the session after the one analysed."
            ) {
                Text(
                    "Status: Validated means a signal that beat typical strikes fired on that strike. " +
                        "Candidate means footprints exist but no validated signal backs them yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(listOf(result.s1, result.s2, result.r1, result.r2)) { zone ->
            ZoneCard(zone = zone, spot = result.niftyClose)
        }
    }
}

// ---------------------------------------------------------------------------
// Evidence
// ---------------------------------------------------------------------------

@Composable
private fun EvidenceTab(result: AnalysisResult?, modifier: Modifier) {
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (result == null) {
            item { EmptyCard() }
            return@LazyColumn
        }
        item {
            SectionCard(
                title = "How a signal earns trust",
                subtitle = "A signal is validated only when it beat typical strikes on earlier sessions " +
                    "by at least ${String.format(Locale.US, "%.0f", Rules.ACTIVE_MIN_LIFT * 100)} points, " +
                    "held up in the last ${Rules.HOLDOUT_DAYS} outcome days, and cleared the typical rate " +
                    "even after correcting for testing ${Rules.SIGNAL_COUNT} signals."
            ) {
                Text(
                    "Typical strikes defended ${percentText(result.baselineDefendedRate)} over this window " +
                        "(average, for context only). Each signal is compared with typical strikes on the same " +
                        "side and distance band, using earlier days only.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        items(result.signals) { stat ->
            SignalCard(stat)
        }
        item {
            Text(
                "Judged days are days where enough earlier history existed to set a typical rate. " +
                    "Fired days are every day the signal appeared.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SignalCard(stat: SignalStat) {
    val verdictColor = when (stat.verdict) {
        Verdict.ACTIVE -> Palette.Validated
        Verdict.NO_EDGE -> Palette.Resistance
        Verdict.INSUFFICIENT -> Palette.Candidate
    }
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    stat.id.title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                StatusPill(stat.verdict.label, verdictColor)
            }
            Text(
                stat.id.plain,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            stat.defendedRate?.let { defended ->
                Row { Text("Defended", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f)); Text(percentText(defended), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
                Meter(defended, Palette.Support)
            }
            stat.expectedRate?.let { typical ->
                Row { Text("Typical strike", style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f)); Text(percentText(typical), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) }
                Meter(typical, Palette.Neutral)
            }

            Text(
                "Fired on ${stat.firedDays} day(s), ${stat.scoredDays} judged. " +
                    "Edge ${signedPointsText(stat.lift)}. Last ${stat.holdoutDays} judged days: " +
                    signedPointsText(stat.holdoutLift) + ".",
                style = MaterialTheme.typography.bodySmall
            )
            if (stat.pendingFire) {
                Text(
                    "Fired on the selected session. Its outcome is not known yet.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Palette.Candidate
                )
            }
            if (stat.verdict == Verdict.INSUFFICIENT) {
                Text(
                    "Not enough judged days yet. Needs ${Rules.MIN_FIRED_DAYS} fired days with a typical rate.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

// ---------------------------------------------------------------------------
// Record
// ---------------------------------------------------------------------------

@Composable
private fun RecordTab(state: MainUiState, viewModel: MainViewModel, modifier: Modifier) {
    val result = state.analysisResult
    LazyColumn(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            if (result != null) {
                VerificationCard(result.forward)
                Spacer(Modifier.height(12.dp))
                ForwardCard(result.forward)
            } else {
                SectionCard(
                    title = "Forward record",
                    subtitle = "Run an analysis to see how earlier zones held up."
                ) {
                    Text(
                        "Each analysis saves its zones once. When the next session closes, its range is checked " +
                            "against them. Only predictions saved before that session count as evidence.",
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        }
        if (result != null) {
            item { DataQualityCard(result.quality, result.dataStatusMessage) }
            item { RulesCard(result.rules, result.limitations, result.rulesVersion) }
        }
        item { HistoryCard(state.historyItems, onOpen = viewModel::loadFromHistoryItem) }
        item { AppearanceCard(state.themeMode, onThemeChanged = viewModel::onThemeModeChanged) }
        item { StorageCard(state.storageStats, onDelete = viewModel::deleteTemporaryFiles) }
    }
}

@Composable
private fun VerificationCard(forward: ForwardScoreboard) {
    val verification = Narrator.verification(forward)
    val color = when (verification.state) {
        Narrator.VerificationState.VERIFIED -> Palette.Validated
        Narrator.VerificationState.NOT_SUPPORTED -> Palette.Resistance
        Narrator.VerificationState.BUILDING -> Palette.Candidate
    }
    SectionCard(
        title = "Verification",
        subtitle = "Levels count as verified only after enough prospective checks beat typical strikes."
    ) {
        StatusPill(
            when (verification.state) {
                Narrator.VerificationState.VERIFIED -> "Verified"
                Narrator.VerificationState.NOT_SUPPORTED -> "Not supported"
                Narrator.VerificationState.BUILDING -> "Building record"
            },
            color
        )
        Text(verification.message, style = MaterialTheme.typography.bodyMedium)
        Meter(
            fraction = verification.checked.toDouble() / verification.needed.toDouble(),
            color = color
        )
        Text(
            "${verification.checked} of ${verification.needed} prospective checks",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }
}

@Composable
private fun ForwardCard(forward: ForwardScoreboard) {
    SectionCard(
        title = "Forward record",
        subtitle = "Zones are saved once and judged after the next session closes. Only predictions saved " +
            "before that session count."
    ) {
        Text(Narrator.forwardLine(forward), style = MaterialTheme.typography.bodyMedium)

        if (forward.prospectiveZones > 0) {
            SegmentBar(
                listOf(
                    forward.prospectiveHeld.toFloat() to Palette.Held,
                    forward.prospectiveProbed.toFloat() to Palette.Probed,
                    forward.prospectiveBroke.toFloat() to Palette.Broke
                )
            )
            Text(
                "Held ${forward.prospectiveHeld} · Probed ${forward.prospectiveProbed} · Broke ${forward.prospectiveBroke}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                MetricTile("Defended", percentText(forward.defendedRate), Modifier.weight(1f))
                MetricTile("Typical strikes", percentText(forward.baselineDefendedRate), Modifier.weight(1f))
                MetricTile("Validated zones", "${forward.prospectiveValidatedDefended} of ${forward.prospectiveValidatedZones}", Modifier.weight(1f))
            }
        }

        Text(
            "Saved ${forward.totalSaved} · awaiting next session ${forward.awaitingNextSession} · " +
                "backfilled ${forward.backfilledPredictions}",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        if (forward.backfilledPredictions > 0) {
            Text(
                "Backfilled records were saved after their session closed, so they are not counted. " +
                    "Defended ${forward.backfilledDefended} of ${forward.backfilledZones} zones in those records.",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Candidate
            )
        }
        if (forward.rulesVersionsScored.isNotEmpty()) {
            Text(
                "Rules versions counted: ${forward.rulesVersionsScored.joinToString()}.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun DataQualityCard(quality: DataQuality, statusMessage: String) {
    SectionCard(title = "Data quality", subtitle = statusMessage) {
        KeyValue("Sessions used", "${quality.sessionsUsed}")
        KeyValue("Downloaded / cached", "${quality.freshDownloads} / ${quality.cachedSessions}")
        KeyValue("Dates that failed to load", if (quality.skippedDates.isEmpty()) "None" else quality.skippedDates.joinToString { it.toString() })
        KeyValue("Sessions with a usable chain", "${quality.sessionsWithChain} of ${quality.sessionsUsed}")
        KeyValue("Outcome days used", "${quality.outcomeDays}")
        KeyValue("Outcome days blocked by gaps", "${quality.gapBlockedDays}")
        KeyValue("Volatility source", quality.dailyVolSource)
        KeyValue(
            "Strike envelope",
            "${priceText(quality.envelopeLow)} – ${priceText(quality.envelopeHigh)}"
        )
        KeyValue("Strikes retained", "${quality.strikesRetained} of ${quality.strikesInExpiry}")
        Text(
            quality.participantContext,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        quality.warnings.forEach { warning ->
            Text(
                "Warning: $warning",
                style = MaterialTheme.typography.bodySmall,
                color = Palette.Candidate
            )
        }
    }
}

@Composable
private fun RulesCard(rules: List<String>, limitations: List<String>, rulesVersion: String) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    SectionCard(
        title = "Rules and limits",
        subtitle = if (rulesVersion.isBlank()) null else "Rules version $rulesVersion"
    ) {
        TextButton(onClick = { expanded = !expanded }) {
            Text(if (expanded) "Hide the rules" else "Show the rules this run used")
        }
        if (expanded) {
            Text("Rules", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            rules.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            HorizontalDivider()
            Text("Limits", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
            limitations.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun HistoryCard(items: List<AnalysisHistoryItem>, onOpen: (AnalysisHistoryItem) -> Unit) {
    SectionCard(title = "Recent analyses", subtitle = "Open re-runs a saved session.") {
        if (items.isEmpty()) {
            Text("Nothing saved yet.", style = MaterialTheme.typography.bodyMedium)
        }
        items.forEachIndexed { index, item ->
            if (index > 0) HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    Text(
                        "${item.tradingDate} · expiry ${item.expiryDate}",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        "Close ${priceText(item.niftyClose)} · S1 ${item.s1Summary} · R1 ${item.r1Summary}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                TextButton(onClick = { onOpen(item) }) { Text("Open") }
            }
        }
    }
}

@Composable
private fun AppearanceCard(themeMode: AppThemeMode, onThemeChanged: (AppThemeMode) -> Unit) {
    SectionCard(title = "Appearance") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            AppThemeMode.values().forEach { mode ->
                FilterChip(
                    selected = themeMode == mode,
                    onClick = { onThemeChanged(mode) },
                    label = { Text(mode.label) }
                )
            }
        }
    }
}

@Composable
private fun StorageCard(stats: TempStorageStats, onDelete: () -> Unit) {
    SectionCard(
        title = "Temporary NSE files",
        subtitle = "Downloaded reports are cached so repeat runs are fast. Saved history and the forward record are kept."
    ) {
        KeyValue("Files", "${stats.fileCount}")
        KeyValue("Size", stats.formattedSize)
        KeyValue("Session folders", "${stats.sessionFoldersCount}")
        Text(
            stats.storagePathDisplay,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        OutlinedButton(onClick = onDelete, modifier = Modifier.fillMaxWidth()) {
            Text("Delete temporary files")
        }
    }
}
