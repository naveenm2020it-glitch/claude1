package com.nifty.sellerfootprint.model

import java.time.LocalDate
import java.time.LocalDateTime

enum class OptionSide { CE, PE }

enum class StrikeBelt(val label: String) {
    CORE("Core: within 1.2% of spot"),
    WALL("Wall: 1.2% to 3.5% from spot"),
    WING("Wing: beyond 3.5% from spot")
}

// ---------- Raw NSE inputs (produced by the data layer) ----------

data class OptionContractRecord(
    val tradeDate: LocalDate,
    val expiryDate: LocalDate,
    val strikePrice: Double,
    val optionType: OptionSide,
    val openPrice: Double,
    val highPrice: Double,
    val lowPrice: Double,
    val closePrice: Double,
    val prevClosePrice: Double,
    val settlePrice: Double,
    val underlyingPrice: Double,
    val openInterestUnits: Long,
    val changeInOiUnits: Long,
    val totalTradedVolumeUnits: Long,
    val totalTurnoverValue: Double,
    val totalTradesExecuted: Long,
    val lotSize: Int
) {
    val openInterestLots: Double
        get() = if (lotSize > 0) openInterestUnits.toDouble() / lotSize else openInterestUnits.toDouble()

    val changeInOiLots: Double
        get() = if (lotSize > 0) changeInOiUnits.toDouble() / lotSize else changeInOiUnits.toDouble()

    val tradedVolumeLots: Double
        get() = if (lotSize > 0) totalTradedVolumeUnits.toDouble() / lotSize else totalTradedVolumeUnits.toDouble()

    val effectivePrice: Double
        get() = if (settlePrice > 0.0) settlePrice else closePrice
}

data class ParticipantOiRecord(
    val tradeDate: LocalDate,
    val clientType: String,
    val optionIndexCallLong: Long,
    val optionIndexPutLong: Long,
    val optionIndexCallShort: Long,
    val optionIndexPutShort: Long
)

data class IndexSnapshotRecord(
    val tradeDate: LocalDate,
    val niftyOpen: Double,
    val niftyHigh: Double,
    val niftyLow: Double,
    val niftyClose: Double,
    val pointsChange: Double,
    val percentChange: Double,
    val indiaVixClose: Double?
)

data class DailyVolatilityRecord(
    val tradeDate: LocalDate,
    val underlyingClose: Double,
    val dailyVolatility: Double,
    val annualizedVolatility: Double
)

data class SessionMarketData(
    val sessionIndex: Int,
    val tradeDate: LocalDate,
    val contracts: List<OptionContractRecord>,
    val participantOi: List<ParticipantOiRecord>,
    val indexSnapshot: IndexSnapshotRecord?,
    val volatilityRecord: DailyVolatilityRecord?,
    val missingOptionalReports: List<String> = emptyList()
) {
    val underlyingClose: Double
        get() = indexSnapshot?.niftyClose
            ?: contracts.firstOrNull { it.underlyingPrice > 0.0 }?.underlyingPrice
            ?: 0.0

    val underlyingHigh: Double
        get() = indexSnapshot?.niftyHigh?.takeIf { it > 0.0 } ?: underlyingClose

    val underlyingLow: Double
        get() = indexSnapshot?.niftyLow?.takeIf { it > 0.0 } ?: underlyingClose
}

data class ExpiryOption(
    val expiryDate: LocalDate,
    val dteCalendarDays: Long,
    val isMonthly: Boolean,
    val totalActiveContracts: Int,
    val totalOpenInterestLots: Long
) {
    val displayLabel: String
        get() {
            val typeLabel = if (isMonthly) "Monthly" else "Weekly"
            return "$expiryDate ($typeLabel • ${dteCalendarDays}d DTE)"
        }
}

// ---------- Engine outputs ----------

/** Identifies one option contract on one side at one strike. */
data class StrikeKey(val side: OptionSide, val strike: Double)

/** Per-strike seller-behaviour features for one session. All values are computed without look-ahead. */
data class StrikeFeatures(
    val tradeDate: LocalDate,
    val expiryDate: LocalDate,
    val dteDays: Long,
    val strike: Double,
    val side: OptionSide,
    val distancePct: Double,
    val belt: StrikeBelt,
    val oiLots: Double,
    val deltaOiLots: Double,
    val zOi: Double,
    val settlePrice: Double,
    val priceChange: Double,
    val excessDecay: Double,
    val retention: Double,
    val volumeLots: Double,
    val atsRatio: Double,
    val activeDefense: Int,
    val rollFromStrike: Double?,
    val delta: Double,
    val deltaSource: String
) {
    val key: StrikeKey
        get() = StrikeKey(side, strike)
}

enum class SignalId(val title: String, val plain: String) {
    ABSORPTION(
        "Absorption writing",
        "Sellers added positions while the option lost more value than the index move explains. They soaked up the buying."
    ),
    ANCHOR(
        "Multi-day anchor",
        "Sellers kept adding or holding at this strike for several sessions without it being breached."
    ),
    REJECTION(
        "Probe and reject",
        "Price tested the strike intraday, failed to hold beyond it, and sellers added positions the same day."
    ),
    ROLL(
        "Defensive roll",
        "Sellers moved positions outward from a nearer strike into this one."
    ),
    STRANGLE(
        "Two-sided writing",
        "Strong writing on both calls and puts close to spot, at neighbouring strikes."
    )
}

enum class Verdict(val label: String) {
    ACTIVE("Validated"),
    NO_EDGE("No edge"),
    INSUFFICIENT("Not enough data")
}

enum class Outcome(val label: String) {
    HELD("Held"),
    PROBED("Probed, held"),
    BROKE("Broke")
}

data class SignalStat(
    val id: SignalId,
    val firedDays: Int,
    val defendedRate: Double?,
    val expectedRate: Double?,
    val lift: Double?,
    val holdoutDays: Int,
    val holdoutLift: Double?,
    val confidenceLower: Double?,
    val verdict: Verdict,
    val pendingFire: Boolean,
    /** Fired days that had enough earlier history to be judged. Can be lower than firedDays early in a window. */
    val scoredDays: Int = 0
)

enum class ZoneStatus(val label: String) {
    VALIDATED("Validated"),
    CANDIDATE("Candidate"),
    NONE("No zone")
}

enum class ZoneRole(val code: String, val title: String) {
    S1("S1", "S1 · Nearest support"),
    S2("S2", "S2 · Second support"),
    R1("R1", "R1 · Nearest resistance"),
    R2("R2", "R2 · Second resistance")
}

data class FootprintZone(
    val role: ZoneRole,
    val status: ZoneStatus,
    val coreStrike: Double?,
    val lowerBoundary: Double?,
    val upperBoundary: Double?,
    val widthPoints: Double?,
    val evidenceScore: Double?,
    val confidenceLower: Double?,
    val strikes: List<Double>,
    val firedSignals: List<SignalId>,
    val validatedBy: List<SignalId>,
    val oiLots: Long,
    val deltaOiLots: Long,
    val zScore: Double?,
    val retention: Double?,
    val persistenceSessions: Int,
    val premium: Double?,
    val cushionPoints: Double?,
    val explanation: String,
    val rejectionReason: String?,
    /** Chance this zone holds next session (no break beyond the far edge). Null when it is not drawn. */
    val holdProbability: Double? = null,
    val holdLow: Double? = null,
    val holdHigh: Double? = null,
    /** Chance next session's range reaches the core strike. */
    val touchCoreProbability: Double? = null,
    val probabilityBasis: String = ""
)

/**
 * Forward-test record. Only [prospective] predictions count as evidence: those saved before
 * the session they predicted had closed. Backfilled predictions (saved after the fact, or
 * saved before this field existed) are shown separately and never counted.
 */
data class ForwardScoreboard(
    val prospectiveZones: Int,
    val prospectiveHeld: Int,
    val prospectiveProbed: Int,
    val prospectiveBroke: Int,
    val prospectiveValidatedZones: Int,
    val prospectiveValidatedDefended: Int,
    val totalSaved: Int,
    val awaitingNextSession: Int,
    val backfilledPredictions: Int,
    val backfilledZones: Int,
    val backfilledDefended: Int,
    val baselineDefendedRate: Double?,
    val rulesVersionsScored: List<String>
) {
    val defendedRate: Double?
        get() = if (prospectiveZones > 0) (prospectiveHeld + prospectiveProbed).toDouble() / prospectiveZones else null

    val backfilledDefendedRate: Double?
        get() = if (backfilledZones > 0) backfilledDefended.toDouble() / backfilledZones else null
}

data class DataQuality(
    val sessionsUsed: Int,
    val skippedDates: List<LocalDate>,
    val freshDownloads: Int,
    val cachedSessions: Int,
    val sessionsWithChain: Int,
    val outcomeDays: Int,
    val gapBlockedDays: Int,
    val dailyVolSource: String,
    val envelopeLow: Double,
    val envelopeHigh: Double,
    val strikesInExpiry: Int,
    val strikesRetained: Int,
    val participantContext: String,
    val warnings: List<String>
)

data class AnalysisResult(
    val selectedTradingDate: LocalDate,
    val selectedExpiry: ExpiryOption,
    val availableExpiries: List<ExpiryOption>,
    val niftyClose: Double,
    val niftyPointsChange: Double,
    val niftyPercentChange: Double,
    val niftyHigh: Double,
    val niftyLow: Double,
    val indiaVix: Double?,
    val dataStatusMessage: String,
    val lastAnalyzedTimestamp: LocalDateTime,
    val headline: String,
    val headlineDetail: String,
    val s1: FootprintZone,
    val s2: FootprintZone,
    val r1: FootprintZone,
    val r2: FootprintZone,
    val signals: List<SignalStat>,
    val baselineDefendedRate: Double?,
    val forward: ForwardScoreboard,
    val quality: DataQuality,
    val rules: List<String>,
    val limitations: List<String>,
    val rulesVersion: String = ""
)

data class TempStorageStats(
    val fileCount: Int,
    val totalBytes: Long,
    val sessionFoldersCount: Int,
    val storagePathDisplay: String
) {
    val formattedSize: String
        get() = when {
            totalBytes < 1024L -> "$totalBytes B"
            totalBytes < 1024L * 1024L -> String.format("%.1f KB", totalBytes / 1024.0)
            else -> String.format("%.2f MB", totalBytes / (1024.0 * 1024.0))
        }
}
