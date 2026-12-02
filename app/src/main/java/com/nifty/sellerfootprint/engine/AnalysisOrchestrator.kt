package com.nifty.sellerfootprint.engine

import com.nifty.sellerfootprint.data.ExpiryResolver
import com.nifty.sellerfootprint.data.ForwardTestStore
import com.nifty.sellerfootprint.data.NseDataRepository
import com.nifty.sellerfootprint.data.TradingCalendarEngine
import com.nifty.sellerfootprint.model.AnalysisResult
import com.nifty.sellerfootprint.model.DataQuality
import com.nifty.sellerfootprint.model.ExpiryOption
import com.nifty.sellerfootprint.model.FootprintZone
import com.nifty.sellerfootprint.model.SignalStat
import com.nifty.sellerfootprint.model.ZoneRole
import com.nifty.sellerfootprint.model.ForwardScoreboard
import com.nifty.sellerfootprint.model.Outcome
import com.nifty.sellerfootprint.model.SessionMarketData
import com.nifty.sellerfootprint.model.SignalId
import com.nifty.sellerfootprint.model.ZoneStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt

/**
 * Runs the full pipeline for one selected session:
 * data -> features -> signals -> validation -> zones -> forward-test record.
 */
class AnalysisOrchestrator(
    private val repository: NseDataRepository,
    private val forwardStore: ForwardTestStore
) {

    suspend fun executeAnalysis(
        selectedTradingDate: LocalDate,
        manualExpiryOverride: LocalDate? = null,
        onProgress: (String) -> Unit
    ): Result<AnalysisResult> {
        val datasetResult = repository.fetchTwentyTwoSessionDataset(selectedTradingDate, onProgress)
        if (datasetResult.isFailure) {
            return Result.failure(datasetResult.exceptionOrNull()!!)
        }
        val dataset = datasetResult.getOrThrow()
        val sessions = dataset.sessions
        if (sessions.size < Rules.WINDOW_SESSIONS) {
            return Result.failure(
                IllegalStateException("Expected ${Rules.WINDOW_SESSIONS} sessions, found ${sessions.size}.")
            )
        }
        val session22 = sessions.last()
        val session21 = sessions[sessions.size - 2]

        onProgress("Resolving listed NIFTY expiries from the selected session...")
        val availableExpiries = ExpiryResolver.resolveFromContracts(
            selectedTradingDate = selectedTradingDate,
            contracts = session22.contracts
        )
        if (availableExpiries.isEmpty()) {
            return Result.failure(
                IllegalStateException("No active NIFTY option expiries found in NSE Bhavcopy for $selectedTradingDate.")
            )
        }
        val chosenExpiry: ExpiryOption = if (manualExpiryOverride != null) {
            availableExpiries.firstOrNull { it.expiryDate == manualExpiryOverride }
                ?: return Result.failure(
                    IllegalArgumentException(
                        "Selected expiry $manualExpiryOverride is not listed in NSE contracts for $selectedTradingDate."
                    )
                )
        } else {
            ExpiryResolver.selectNearestExpiry(availableExpiries)!!
        }
        val expiry = chosenExpiry.expiryDate
        val gapDates = dataset.skippedNonTradingDates.toSet()

        onProgress("Measuring seller footprints for ${sessions.size} sessions ($expiry)...")
        val indexes = sessions.map { StrikeFeatureEngine.indexSession(it, expiry) }
        val chains = sessions.mapIndexed { i, s ->
            StrikeFeatureEngine.buildChain(s, expiry, sessions.subList(0, i), indexes.subList(0, i))
        }

        val dayInputs = sessions.mapIndexed { i, s ->
            val features = chains[i]?.features.orEmpty()
            ValidationEngine.DayInput(
                tradeDate = s.tradeDate,
                spot = s.underlyingClose,
                features = features,
                signals = SignalEngine.detect(s.underlyingClose, s.underlyingHigh, s.underlyingLow, features),
                next = nextDayOf(sessions, i, gapDates)
            )
        }

        onProgress("Testing each signal against typical strikes on earlier sessions...")
        val evaluation = ValidationEngine.evaluate(dayInputs.dropLast(1))
        val today = dayInputs.last()
        val pendingSignals = today.signals.values.flatten().toSet()
        val stats = evaluation.signalStats.mapValues { (id, stat) ->
            stat.copy(pendingFire = id in pendingSignals)
        }

        onProgress("Deriving S1, S2, R1 and R2 zones...")
        val dteDays = ChronoUnit.DAYS.between(session22.tradeDate, expiry).coerceAtLeast(0L)
        val rawBundle = ZoneEngine.build(
            spot = session22.underlyingClose,
            dteDays = dteDays,
            features = today.features,
            signals = today.signals,
            stats = stats
        )
        val dailyVolForProbability = chains.last()?.dailyVol ?: FALLBACK_DAILY_VOL
        val bundle = rawBundle.copy(
            s1 = withProbability(rawBundle.s1, session22.underlyingClose, dailyVolForProbability, stats),
            s2 = withProbability(rawBundle.s2, session22.underlyingClose, dailyVolForProbability, stats),
            r1 = withProbability(rawBundle.r1, session22.underlyingClose, dailyVolForProbability, stats),
            r2 = withProbability(rawBundle.r2, session22.underlyingClose, dailyVolForProbability, stats)
        )

        onProgress("Updating the forward-test record...")
        val recordDate = LocalDate.now(TradingCalendarEngine.IST_ZONE)
        val zones = listOf(bundle.s1, bundle.s2, bundle.r1, bundle.r2)
        val prediction = ForwardTestStore.Prediction(
            tradeDate = session22.tradeDate,
            expiry = expiry,
            spot = session22.underlyingClose,
            bands = zones.mapNotNull { z ->
                val lower = z.lowerBoundary
                val upper = z.upperBoundary
                if (lower == null || upper == null) {
                    null
                } else {
                    ForwardTestStore.Band(z.role.code, lower, upper, z.status == ZoneStatus.VALIDATED)
                }
            },
            recordedOn = recordDate,
            rulesVersion = Rules.RULES_VERSION
        )
        val forward = withContext(Dispatchers.IO) {
            forwardStore.saveFirst(prediction)
            attachKnownOutcomes(sessions, expiry, gapDates)
            scoreForward(forwardStore.load(), evaluation.baselineDefendedRate)
        }

        val prevClose = session21.underlyingClose
        val close = session22.underlyingClose
        val pointsChange = session22.indexSnapshot?.pointsChange
            ?: if (prevClose > 0.0) close - prevClose else 0.0
        val percentChange = session22.indexSnapshot?.percentChange
            ?: if (prevClose > 0.0) (pointsChange / prevClose) * 100.0 else 0.0

        val envelopeChain = chains.last()
        val gapBlocked = (0 until sessions.size - 1).count { nextDayOf(sessions, it, gapDates) == null }
        val summary = Narrator.summarise(zones, stats.values.toList(), forward, evaluation.outcomeDays)

        val quality = DataQuality(
            sessionsUsed = sessions.size,
            skippedDates = dataset.skippedNonTradingDates,
            freshDownloads = dataset.freshlyDownloadedSessions,
            cachedSessions = dataset.cachedSessionsUsed,
            sessionsWithChain = chains.count { it != null },
            outcomeDays = evaluation.outcomeDays,
            gapBlockedDays = gapBlocked,
            dailyVolSource = envelopeChain?.volSource ?: "n/a",
            envelopeLow = envelopeChain?.envelopeLow ?: 0.0,
            envelopeHigh = envelopeChain?.envelopeHigh ?: 0.0,
            strikesInExpiry = envelopeChain?.strikesInExpiry ?: 0,
            strikesRetained = envelopeChain?.strikesRetained ?: 0,
            participantContext = participantContext(session22, session21),
            warnings = buildWarnings(
                skipped = dataset.skippedNonTradingDates,
                sessionsWithChain = chains.count { it != null },
                outcomeDays = evaluation.outcomeDays,
                volSource = envelopeChain?.volSource ?: "n/a",
                backfilled = forward.backfilledPredictions,
                dteDays = dteDays
            )
        )

        return Result.success(
            AnalysisResult(
                selectedTradingDate = selectedTradingDate,
                selectedExpiry = chosenExpiry,
                availableExpiries = availableExpiries,
                niftyClose = close,
                niftyPointsChange = pointsChange,
                niftyPercentChange = percentChange,
                niftyHigh = session22.underlyingHigh,
                niftyLow = session22.underlyingLow,
                indiaVix = session22.indexSnapshot?.indiaVixClose,
                dataStatusMessage = "Verified ${sessions.size} NSE sessions " +
                    "(${dataset.freshlyDownloadedSessions} downloaded, ${dataset.cachedSessionsUsed} cached)",
                lastAnalyzedTimestamp = LocalDateTime.now(TradingCalendarEngine.IST_ZONE),
                headline = summary.headline,
                headlineDetail = summary.detail,
                s1 = bundle.s1,
                s2 = bundle.s2,
                r1 = bundle.r1,
                r2 = bundle.r2,
                signals = SignalId.values().map { id -> stats.getValue(id) },
                baselineDefendedRate = evaluation.baselineDefendedRate,
                forward = forward,
                quality = quality,
                rules = RULES,
                limitations = LIMITATIONS,
                rulesVersion = Rules.RULES_VERSION
            )
        )
    }

    /** Next session's range, or null when the next session is missing or separated by a failed download. */
    private fun nextDayOf(sessions: List<SessionMarketData>, index: Int, gaps: Set<LocalDate>): ValidationEngine.NextDay? {
        if (index < 0 || index + 1 >= sessions.size) return null
        val current = sessions[index]
        val next = sessions[index + 1]
        if (gaps.any { it.isAfter(current.tradeDate) && it.isBefore(next.tradeDate) }) return null
        if (next.underlyingClose <= 0.0) return null
        return ValidationEngine.NextDay(
            high = next.underlyingHigh,
            low = next.underlyingLow,
            close = next.underlyingClose,
            date = next.tradeDate
        )
    }

    /** Writes the actual next-session range onto any stored prediction whose session is now closed. */
    private fun attachKnownOutcomes(sessions: List<SessionMarketData>, expiry: LocalDate, gaps: Set<LocalDate>) {
        for (i in 0 until sessions.size - 1) {
            val next = nextDayOf(sessions, i, gaps) ?: continue
            val date = next.date ?: continue
            forwardStore.attachOutcome(
                sessions[i].tradeDate,
                expiry,
                ForwardTestStore.Range(date = date, high = next.high, low = next.low)
            )
        }
    }

    /**
     * Scores every stored prediction whose next session has closed. A prediction counts as
     * prospective only if it was saved before that session date. Everything else is backfilled.
     */
    private fun scoreForward(all: List<ForwardTestStore.Prediction>, baseline: Double?): ForwardScoreboard {
        var prospectiveZones = 0
        var held = 0
        var probed = 0
        var broke = 0
        var validatedZones = 0
        var validatedDefended = 0
        var backfilledPredictions = 0
        var backfilledZones = 0
        var backfilledDefended = 0
        var awaiting = 0
        val versions = sortedSetOf<String>()

        for (p in all) {
            val outcome = p.outcome
            if (outcome == null) {
                awaiting++
                continue
            }
            val prospective = p.recordedOn != null && p.recordedOn.isBefore(outcome.date)
            if (!prospective) {
                backfilledPredictions++
            } else {
                versions.add(p.rulesVersion)
            }

            val next = ValidationEngine.NextDay(high = outcome.high, low = outcome.low, close = 0.0, date = outcome.date)
            for (band in p.bands) {
                val result = ValidationEngine.classify(
                    isSupport = band.role.startsWith("S"),
                    lower = band.lower,
                    upper = band.upper,
                    next = next
                )
                val defended = result != Outcome.BROKE
                if (prospective) {
                    prospectiveZones++
                    when (result) {
                        Outcome.HELD -> held++
                        Outcome.PROBED -> probed++
                        Outcome.BROKE -> broke++
                    }
                    if (band.validated) {
                        validatedZones++
                        if (defended) validatedDefended++
                    }
                } else {
                    backfilledZones++
                    if (defended) backfilledDefended++
                }
            }
        }

        return ForwardScoreboard(
            prospectiveZones = prospectiveZones,
            prospectiveHeld = held,
            prospectiveProbed = probed,
            prospectiveBroke = broke,
            prospectiveValidatedZones = validatedZones,
            prospectiveValidatedDefended = validatedDefended,
            totalSaved = all.size,
            awaitingNextSession = awaiting,
            backfilledPredictions = backfilledPredictions,
            backfilledZones = backfilledZones,
            backfilledDefended = backfilledDefended,
            baselineDefendedRate = baseline,
            rulesVersionsScored = versions.toList()
        )
    }

    private fun buildWarnings(
        skipped: List<LocalDate>,
        sessionsWithChain: Int,
        outcomeDays: Int,
        volSource: String,
        backfilled: Int,
        dteDays: Long
    ): List<String> {
        val warnings = mutableListOf<String>()
        if (skipped.isNotEmpty()) {
            warnings.add("${skipped.size} date(s) could not be loaded. Outcomes spanning them were excluded.")
        }
        if (sessionsWithChain < Rules.WINDOW_SESSIONS) {
            warnings.add("Only $sessionsWithChain of ${Rules.WINDOW_SESSIONS} sessions have a usable option chain for this expiry.")
        }
        if (outcomeDays < 12) {
            warnings.add("Only $outcomeDays outcome days are available, so signal validation is weak.")
        }
        if (volSource.startsWith("Fallback")) {
            warnings.add("No volatility data was available. A fixed 0.95% daily move was used for the envelope.")
        }
        if (dteDays == 0L) {
            warnings.add("This is expiry day. Zones use the expiry-day cushion and are less reliable for the next session.")
        }
        if (backfilled > 0) {
            warnings.add(
                "$backfilled earlier analysis record(s) were saved after their session closed. " +
                    "They are shown but not counted as forward evidence."
            )
        }
        return warnings
    }

    private fun participantContext(s22: SessionMarketData, s21: SessionMarketData): String {
        val pro22 = s22.participantOi.firstOrNull { it.clientType.equals("Pro", ignoreCase = true) }
        val pro21 = s21.participantOi.firstOrNull { it.clientType.equals("Pro", ignoreCase = true) }
        val fii22 = s22.participantOi.firstOrNull { it.clientType.equals("FII", ignoreCase = true) }
        val fii21 = s21.participantOi.firstOrNull { it.clientType.equals("FII", ignoreCase = true) }
        if (pro22 == null || pro21 == null || fii22 == null || fii21 == null) {
            return "Participant-wise open interest is unavailable for this session."
        }
        return "Index short positions vs prior day. Pro: calls ${signed(pro22.optionIndexCallShort - pro21.optionIndexCallShort)}, " +
            "puts ${signed(pro22.optionIndexPutShort - pro21.optionIndexPutShort)}. FII: calls " +
            "${signed(fii22.optionIndexCallShort - fii21.optionIndexCallShort)}, " +
            "puts ${signed(fii22.optionIndexPutShort - fii21.optionIndexPutShort)}. Context only, not scored."
    }

    private fun signed(v: Long): String = if (v >= 0) "+$v" else "$v"

    /**
     * Attaches the probability that the zone holds next session. Uses the reflection-principle
     * volatility model, blended with the track record of the zone's strongest fired signal.
     */
    private fun withProbability(
        zone: FootprintZone,
        spot: Double,
        dailyVol: Double,
        stats: Map<SignalId, SignalStat>
    ): FootprintZone {
        val lower = zone.lowerBoundary ?: return zone
        val upper = zone.upperBoundary ?: return zone
        val core = zone.coreStrike ?: return zone
        if (spot <= 0.0) return zone
        val isSupport = zone.role == ZoneRole.S1 || zone.role == ZoneRole.S2
        val distanceToBreak = if (isSupport) (spot - lower) / spot else (upper - spot) / spot
        val distanceToCore = if (isSupport) (spot - core) / spot else (core - spot) / spot
        val best = zone.firedSignals.mapNotNull { stats[it] }
            .filter { it.scoredDays > 0 && it.defendedRate != null && it.expectedRate != null }
            .maxByOrNull { it.scoredDays }
        val history = best?.let {
            LevelProbability.History(
                defended = (it.defendedRate!! * it.scoredDays).roundToInt(),
                judged = it.scoredDays,
                typicalRate = it.expectedRate!!
            )
        }
        val estimate = LevelProbability.estimate(distanceToBreak, distanceToCore, dailyVol, history)
            ?: return zone
        return zone.copy(
            holdProbability = estimate.holdProbability,
            holdLow = estimate.holdLow,
            holdHigh = estimate.holdHigh,
            touchCoreProbability = estimate.touchCoreProbability,
            probabilityBasis = estimate.basis
        )
    }

    companion object {
        private const val FALLBACK_DAILY_VOL = 0.0095
        val RULES: List<String> = listOf(
            "Rules version ${Rules.RULES_VERSION}. Every threshold is fixed in code and recorded in the changelog before results are read.",
            "Open-interest z-scores are computed separately for calls and puts across the retained strike range.",
            "Option delta comes from Black-Scholes using the implied volatility of each settlement price (rate 6.5%).",
            "A zone's premium cushion is the settlement price times 1.0 (2 days or less to expiry) or 0.5 (further out), limited to 10 to 25 points.",
            "The next session is BROKE if it travels beyond the far edge of the cushion, PROBED if it touches the strike, otherwise HELD.",
            "A signal's typical rate comes only from earlier sessions. Early sessions without enough history are not judged.",
            "A signal is VALIDATED only if it fired on at least 8 judged days, beat the typical rate by 5 points, its 98%-confidence lower bound (corrected for 5 signals) clears the typical rate, and it did not underperform in the last 7 outcome days.",
            "Zones are VALIDATED only when a validated signal fired on the zone's strikes. Otherwise they are CANDIDATES.",
            "A forward prediction is saved once, the first time it is analysed, and only prospective predictions count as evidence.",
            "Participant-wise open interest is shown as context and never affects the score."
        )

        val LIMITATIONS: List<String> = listOf(
            "End-of-day data only. Absorption and rejection are inferred from daily highs, lows and closes, not from order flow.",
            "Open interest does not show who owns a position. Hedges, spreads and stale positions can look like seller defence.",
            "A single window of about one month cannot establish a durable edge. Treat outputs as a structured research view, not trade signals.",
            "The forward record is the only out-of-sample check on the zones. It grows one session at a time, so early results are thin.",
            "The signal rules were chosen before this window was read, but the window is still the only data they have been tested on.",
            "No transaction costs, slippage or position sizing are modelled, because the output is not a trading strategy.",
            "Lot sizes come from the bhavcopy where present. The legacy-format fallback still uses a fixed lot size of 65."
        )
    }
}
