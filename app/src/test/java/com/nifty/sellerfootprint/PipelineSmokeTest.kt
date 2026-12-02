package com.nifty.sellerfootprint

import com.nifty.sellerfootprint.engine.Narrator
import com.nifty.sellerfootprint.engine.ReportExporter
import com.nifty.sellerfootprint.engine.Rules
import com.nifty.sellerfootprint.engine.SignalEngine
import com.nifty.sellerfootprint.engine.StrikeFeatureEngine
import com.nifty.sellerfootprint.engine.ValidationEngine
import com.nifty.sellerfootprint.engine.ZoneEngine
import com.nifty.sellerfootprint.model.AnalysisResult
import com.nifty.sellerfootprint.model.DataQuality
import com.nifty.sellerfootprint.model.ExpiryOption
import com.nifty.sellerfootprint.model.ForwardScoreboard
import com.nifty.sellerfootprint.model.IndexSnapshotRecord
import com.nifty.sellerfootprint.model.OptionContractRecord
import com.nifty.sellerfootprint.model.OptionSide
import com.nifty.sellerfootprint.model.SessionMarketData
import com.nifty.sellerfootprint.model.SignalId
import com.nifty.sellerfootprint.model.DailyVolatilityRecord
import com.nifty.sellerfootprint.model.ZoneRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.exp
import kotlin.math.sin

/** Runs the whole engine on 22 synthetic sessions and checks the output shape. No network. */
class PipelineSmokeTest {

    private val expiry: LocalDate = LocalDate.of(2026, 2, 26)

    private fun tradingDays(count: Int): List<LocalDate> {
        val out = mutableListOf<LocalDate>()
        var d = LocalDate.of(2026, 1, 2)
        while (out.size < count) {
            if (d.dayOfWeek.value <= 5) out.add(d)
            d = d.plusDays(1)
        }
        return out
    }

    private fun session(index: Int, date: LocalDate): SessionMarketData {
        val spot = 24000.0 + 150.0 * sin(index / 3.0)
        val lot = 65
        val contracts = mutableListOf<OptionContractRecord>()
        var strike = 23000.0
        while (strike <= 25000.0) {
            for (side in OptionSide.values()) {
                val dist = kotlin.math.abs(strike - spot)
                val intrinsic = if (side == OptionSide.CE) maxOf(0.0, spot - strike) else maxOf(0.0, strike - spot)
                val settle = maxOf(intrinsic, 60.0 * exp(-dist / 150.0)) + 2.0
                val oi = lot * (1000.0 + 800.0 * exp(-dist / 100.0))
                val change = lot * (((index * 37 + strike.toInt() / 50 * 13 + side.ordinal * 7) % 200) - 100).toDouble()
                contracts.add(
                    OptionContractRecord(
                        tradeDate = date,
                        expiryDate = expiry,
                        strikePrice = strike,
                        optionType = side,
                        openPrice = settle,
                        highPrice = settle * 1.05,
                        lowPrice = settle * 0.95,
                        closePrice = settle,
                        prevClosePrice = settle * 0.98,
                        settlePrice = settle,
                        underlyingPrice = spot,
                        openInterestUnits = oi.toLong(),
                        changeInOiUnits = change.toLong(),
                        totalTradedVolumeUnits = (lot * 300).toLong(),
                        totalTurnoverValue = settle * lot * 300,
                        totalTradesExecuted = 500,
                        lotSize = lot
                    )
                )
            }
            strike += 50.0
        }
        return SessionMarketData(
            sessionIndex = index + 1,
            tradeDate = date,
            contracts = contracts,
            participantOi = emptyList(),
            indexSnapshot = IndexSnapshotRecord(
                tradeDate = date,
                niftyOpen = spot,
                niftyHigh = spot + 60.0,
                niftyLow = spot - 60.0,
                niftyClose = spot,
                pointsChange = 10.0,
                percentChange = 0.04,
                indiaVixClose = 13.5
            ),
            volatilityRecord = DailyVolatilityRecord(date, spot, 0.009, 0.14),
            missingOptionalReports = emptyList()
        )
    }

    @Test
    fun endToEndRunProducesZonesSignalsAndReport() {
        val dates = tradingDays(22)
        val sessions = dates.mapIndexed { i, d -> session(i, d) }

        val chains = sessions.mapIndexed { i, s ->
            StrikeFeatureEngine.buildChain(s, expiry, sessions.subList(0, i))
        }
        assertTrue(chains.all { it != null })

        val days = sessions.mapIndexed { i, s ->
            val features = chains[i]!!.features
            ValidationEngine.DayInput(
                tradeDate = s.tradeDate,
                spot = s.underlyingClose,
                features = features,
                signals = SignalEngine.detect(s.underlyingClose, s.underlyingHigh, s.underlyingLow, features),
                next = if (i + 1 < sessions.size) {
                    ValidationEngine.NextDay(
                        high = sessions[i + 1].underlyingHigh,
                        low = sessions[i + 1].underlyingLow,
                        close = sessions[i + 1].underlyingClose,
                        date = sessions[i + 1].tradeDate
                    )
                } else {
                    null
                }
            )
        }

        val evaluation = ValidationEngine.evaluate(days.dropLast(1))
        assertEquals(SignalId.values().size, evaluation.signalStats.size)

        val last = days.last()
        val bundle = ZoneEngine.build(
            spot = sessions.last().underlyingClose,
            dteDays = 56L,
            features = last.features,
            signals = last.signals,
            stats = evaluation.signalStats
        )
        // Zones, when present, must respect the geometry rules.
        listOf(bundle.s1, bundle.s2, bundle.r1, bundle.r2).forEach { z ->
            val lower = z.lowerBoundary
            val upper = z.upperBoundary
            if (lower != null && upper != null) {
                assertTrue(upper - lower <= Rules.ZONE_MAX_WIDTH + 1e-9)
                assertTrue(upper - lower >= Rules.ZONE_MIN_WIDTH - 1e-9)
            }
        }
        assertEquals(ZoneRole.S1, bundle.s1.role)
        assertEquals(ZoneRole.R2, bundle.r2.role)

        val zones = listOf(bundle.s1, bundle.s2, bundle.r1, bundle.r2)
        val summary = Narrator.summarise(zones, evaluation.signalStats.values.toList(), emptyForward(), evaluation.outcomeDays)
        assertTrue(summary.headline.isNotBlank())

        val result = AnalysisResult(
            selectedTradingDate = dates.last(),
            selectedExpiry = ExpiryOption(expiry, 56L, true, 100, 1000L),
            availableExpiries = emptyList(),
            niftyClose = sessions.last().underlyingClose,
            niftyPointsChange = 10.0,
            niftyPercentChange = 0.04,
            niftyHigh = sessions.last().underlyingHigh,
            niftyLow = sessions.last().underlyingLow,
            indiaVix = 13.5,
            dataStatusMessage = "test",
            lastAnalyzedTimestamp = LocalDateTime.of(2026, 2, 1, 18, 0),
            headline = summary.headline,
            headlineDetail = summary.detail,
            s1 = bundle.s1,
            s2 = bundle.s2,
            r1 = bundle.r1,
            r2 = bundle.r2,
            signals = evaluation.signalStats.values.toList(),
            baselineDefendedRate = evaluation.baselineDefendedRate,
            forward = emptyForward(),
            quality = DataQuality(
                sessionsUsed = 22, skippedDates = emptyList(), freshDownloads = 22, cachedSessions = 0,
                sessionsWithChain = 22, outcomeDays = evaluation.outcomeDays, gapBlockedDays = 0,
                dailyVolSource = "NSE FOVOLT", envelopeLow = 0.0, envelopeHigh = 0.0,
                strikesInExpiry = 81, strikesRetained = 40, participantContext = "n/a", warnings = emptyList()
            ),
            rules = emptyList(),
            limitations = emptyList(),
            rulesVersion = Rules.RULES_VERSION
        )
        val text = ReportExporter.toText(result)
        assertTrue(text.contains("NIFTY SELLER FOOTPRINT"))
        assertTrue(text.contains("Rules version: ${Rules.RULES_VERSION}"))
        assertTrue(text.contains("S1 · Nearest support") || text.contains("S1"))
    }

    private fun emptyForward() = ForwardScoreboard(
        prospectiveZones = 0, prospectiveHeld = 0, prospectiveProbed = 0, prospectiveBroke = 0,
        prospectiveValidatedZones = 0, prospectiveValidatedDefended = 0, totalSaved = 0,
        awaitingNextSession = 0, backfilledPredictions = 0, backfilledZones = 0, backfilledDefended = 0,
        baselineDefendedRate = null, rulesVersionsScored = emptyList()
    )

    @Test
    fun fullYearWindowRunsWithinTimeBudget() {
        val dates = tradingDays(Rules.WINDOW_SESSIONS)
        val sessions = dates.mapIndexed { i, d -> session(i, d) }
        val started = System.nanoTime()
        val indexes = sessions.map { StrikeFeatureEngine.indexSession(it, expiry) }
        val chains = sessions.mapIndexed { i, s ->
            StrikeFeatureEngine.buildChain(s, expiry, sessions.subList(0, i), indexes.subList(0, i))
        }
        val days = sessions.mapIndexed { i, s ->
            val features = chains[i]?.features.orEmpty()
            ValidationEngine.DayInput(
                tradeDate = s.tradeDate,
                spot = s.underlyingClose,
                features = features,
                signals = SignalEngine.detect(s.underlyingClose, s.underlyingHigh, s.underlyingLow, features),
                next = if (i + 1 < sessions.size) {
                    ValidationEngine.NextDay(
                        high = sessions[i + 1].underlyingHigh,
                        low = sessions[i + 1].underlyingLow,
                        close = sessions[i + 1].underlyingClose,
                        date = sessions[i + 1].tradeDate
                    )
                } else {
                    null
                }
            )
        }
        ValidationEngine.evaluate(days.dropLast(1))
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertEquals(Rules.WINDOW_SESSIONS, sessions.size)
        assertTrue("full-year run took $elapsedMs ms", elapsedMs < 30_000)
    }
}
