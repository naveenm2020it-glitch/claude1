package com.nifty.sellerfootprint

import com.nifty.sellerfootprint.data.ForwardTestStore
import com.nifty.sellerfootprint.engine.Pricing
import com.nifty.sellerfootprint.engine.Rules
import com.nifty.sellerfootprint.engine.SignalEngine
import com.nifty.sellerfootprint.engine.StrikeFeatureEngine
import com.nifty.sellerfootprint.model.OptionContractRecord
import com.nifty.sellerfootprint.model.SessionMarketData
import com.nifty.sellerfootprint.engine.ValidationEngine
import com.nifty.sellerfootprint.engine.ZoneEngine
import com.nifty.sellerfootprint.engine.NearestLevels
import com.nifty.sellerfootprint.model.Outcome
import com.nifty.sellerfootprint.model.OptionSide
import com.nifty.sellerfootprint.model.SignalId
import com.nifty.sellerfootprint.model.StrikeBelt
import com.nifty.sellerfootprint.model.StrikeFeatures
import com.nifty.sellerfootprint.model.StrikeKey
import com.nifty.sellerfootprint.model.ZoneStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class EngineRulesTest {

    private fun feature(
        side: OptionSide = OptionSide.PE,
        strike: Double = 23900.0,
        spot: Double = 24000.0,
        belt: StrikeBelt = StrikeBelt.WALL,
        settle: Double = 40.0,
        zOi: Double = 0.0,
        deltaOi: Double = 0.0,
        retention: Double = 0.2,
        excess: Double = 0.0,
        priceChange: Double = 0.0,
        activeDefense: Int = 0,
        dte: Long = 1L
    ): StrikeFeatures = StrikeFeatures(
        tradeDate = LocalDate.of(2026, 3, 9),
        expiryDate = LocalDate.of(2026, 3, 10),
        dteDays = dte,
        strike = strike,
        side = side,
        distancePct = (strike - spot) / spot * 100.0,
        belt = belt,
        oiLots = 1000.0,
        deltaOiLots = deltaOi,
        zOi = zOi,
        settlePrice = settle,
        priceChange = priceChange,
        excessDecay = excess,
        retention = retention,
        volumeLots = 500.0,
        atsRatio = 1.2,
        activeDefense = activeDefense,
        rollFromStrike = null,
        delta = -0.3,
        deltaSource = "test"
    )

    @Test
    fun impliedVolatilityRecoversInputVolatility() {
        val years = 7.0 / 365.0
        val market = Pricing.price(OptionSide.CE, 24000.0, 24100.0, years, 0.14)
        val iv = Pricing.impliedVol(OptionSide.CE, 24000.0, 24100.0, years, market)
        assertNotNull(iv)
        assertEquals(0.14, iv!!, 1e-4)
    }

    @Test
    fun cushionStaysWithinZoneLimitsAndWeightsByDays() {
        assertEquals(10.0, Rules.cushionFor(1.0, 1L), 1e-9)
        assertEquals(25.0, Rules.cushionFor(200.0, 1L), 1e-9)
        assertEquals(20.0, Rules.cushionFor(40.0, 5L), 1e-9)
    }

    @Test
    fun supportOutcomeDistinguishesProbeFromBreak() {
        val next = { low: Double -> ValidationEngine.NextDay(high = 24100.0, low = low, close = 24050.0) }
        assertEquals(Outcome.PROBED, ValidationEngine.classify(true, 23900.0, 24000.0, next(23950.0)))
        assertEquals(Outcome.BROKE, ValidationEngine.classify(true, 23900.0, 24000.0, next(23850.0)))
        assertEquals(Outcome.HELD, ValidationEngine.classify(true, 23900.0, 24000.0, next(24010.0)))
    }

    @Test
    fun resistanceOutcomeMirrorsSupport() {
        val next = { high: Double -> ValidationEngine.NextDay(high = high, low = 23900.0, close = 23950.0) }
        assertEquals(Outcome.BROKE, ValidationEngine.classify(false, 24000.0, 24025.0, next(24030.0)))
        assertEquals(Outcome.PROBED, ValidationEngine.classify(false, 24000.0, 24025.0, next(24010.0)))
        assertEquals(Outcome.HELD, ValidationEngine.classify(false, 24000.0, 24025.0, next(23990.0)))
    }

    @Test
    fun wilsonLowerBoundIsConservative() {
        val bound = Rules.wilsonLowerBound(0.8, 20)
        assertTrue("bound was $bound", bound > 0.55 && bound < 0.80)
    }

    @Test
    fun tailWingsAndShortCoveringVetoAreFiltered() {
        val wing = feature(belt = StrikeBelt.WING, settle = 10.0)
        assertTrue(SignalEngine.isTailFiltered(wing))

        // Put strike 23900 with spot 23850 is breached, heavy unwinding, premium rising -> veto
        val breached = feature(strike = 23900.0, spot = 23850.0, zOi = -2.0, priceChange = 5.0)
        assertTrue(SignalEngine.isShortCoveringVeto(breached, 23850.0))
    }

    @Test
    fun absorptionSignalFiresOnlyWhenPremiumFellFasterThanMove() {
        val f = feature(zOi = 1.5, deltaOi = 1000.0, retention = 0.2, excess = -5.0)
        val fired = SignalEngine.detect(24000.0, 24010.0, 23990.0, listOf(f))
        assertTrue(fired[f.key]?.contains(SignalId.ABSORPTION) == true)

        val notAbsorbed = feature(zOi = 1.5, deltaOi = 1000.0, retention = 0.2, excess = 5.0)
        val none = SignalEngine.detect(24000.0, 24010.0, 23990.0, listOf(notAbsorbed))
        assertTrue(none[notAbsorbed.key]?.contains(SignalId.ABSORPTION) != true)
    }

    @Test
    fun strongFootprintBecomesCandidateZoneWhenNoSignalIsValidated() {
        val f = feature(zOi = 2.0, retention = 0.3, activeDefense = 3, excess = -6.0, settle = 50.0)
        val signals = mapOf(StrikeKey(OptionSide.PE, 23900.0) to setOf(SignalId.ABSORPTION))
        val bundle = ZoneEngine.build(
            spot = 24000.0,
            dteDays = 1L,
            features = listOf(f),
            signals = signals,
            stats = emptyMap()
        )
        assertEquals(ZoneStatus.CANDIDATE, bundle.s1.status)
        assertEquals(23875.0, bundle.s1.lowerBoundary!!, 1e-9)
        assertEquals(23900.0, bundle.s1.upperBoundary!!, 1e-9)
        assertNull(bundle.r1.lowerBoundary)
    }

    @Test
    fun forwardStoreKeepsTheFirstPredictionAndNeverReplacesIt() {
        val dir = createTempDir()
        try {
            val store = ForwardTestStore(dir)
            val prediction = ForwardTestStore.Prediction(
                tradeDate = LocalDate.of(2026, 3, 9),
                expiry = LocalDate.of(2026, 3, 10),
                spot = 24000.0,
                bands = listOf(ForwardTestStore.Band("S1", 23875.0, 23900.0, true)),
                recordedOn = LocalDate.of(2026, 3, 9),
                rulesVersion = "r3"
            )
            assertTrue(store.saveFirst(prediction))
            // A later re-run with different numbers must not overwrite the saved prediction.
            assertTrue(!store.saveFirst(prediction.copy(spot = 24010.0, recordedOn = LocalDate.of(2026, 3, 20))))
            val loaded = store.load()
            assertEquals(1, loaded.size)
            assertEquals(24000.0, loaded[0].spot, 1e-9)
            assertEquals(LocalDate.of(2026, 3, 9), loaded[0].recordedOn)
            assertEquals("S1", loaded[0].bands[0].role)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun outcomeIsAttachedOnceAndSurvivesReload() {
        val dir = createTempDir()
        try {
            val store = ForwardTestStore(dir)
            store.saveFirst(
                ForwardTestStore.Prediction(
                    tradeDate = LocalDate.of(2026, 3, 9),
                    expiry = LocalDate.of(2026, 3, 10),
                    spot = 24000.0,
                    bands = listOf(ForwardTestStore.Band("S1", 23875.0, 23900.0, false)),
                    recordedOn = LocalDate.of(2026, 3, 9),
                    rulesVersion = "r3"
                )
            )
            val range = ForwardTestStore.Range(LocalDate.of(2026, 3, 10), 24050.0, 23950.0)
            assertTrue(store.attachOutcome(LocalDate.of(2026, 3, 9), LocalDate.of(2026, 3, 10), range))
            assertTrue(!store.attachOutcome(LocalDate.of(2026, 3, 9), LocalDate.of(2026, 3, 10), range.copy(low = 1.0)))
            val reloaded = ForwardTestStore(dir).load()
            assertEquals(23950.0, reloaded[0].outcome!!.low, 1e-9)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun signalIsNotActiveWhenItMatchesTheTypicalRate() {
        // Every day the signal fires and every outcome is HELD, so the signal adds no lift.
        val days = (0 until 45).map { i ->
            val date = LocalDate.of(2026, 1, 1).plusDays(i.toLong())
            val f = feature(zOi = 2.0, retention = 0.3, excess = -6.0)
                .copy(tradeDate = date)
            ValidationEngine.DayInput(
                tradeDate = date,
                spot = 24000.0,
                features = listOf(f),
                signals = mapOf(f.key to setOf(SignalId.ABSORPTION)),
                next = ValidationEngine.NextDay(high = 23990.0, low = 23990.0, close = 23990.0, date = date.plusDays(1))
            )
        }
        val stat = ValidationEngine.evaluate(days).signalStats.getValue(SignalId.ABSORPTION)
        assertTrue(stat.verdict != com.nifty.sellerfootprint.model.Verdict.ACTIVE)
    }

    @Test
    fun earlyDaysAreFiredButNotJudgedWithoutHistory() {
        // One relevant strike per day. The typical rate needs 30 earlier outcomes, so the first
        // 30 fired days must not be scored against a guess.
        val days = (0 until 40).map { i ->
            val date = LocalDate.of(2026, 1, 1).plusDays(i.toLong())
            val f = feature(zOi = 2.0, retention = 0.3, excess = -6.0).copy(tradeDate = date)
            ValidationEngine.DayInput(
                tradeDate = date,
                spot = 24000.0,
                features = listOf(f),
                signals = mapOf(f.key to setOf(SignalId.ABSORPTION)),
                next = ValidationEngine.NextDay(high = 24010.0, low = 23990.0, close = 24000.0, date = date.plusDays(1))
            )
        }
        val stat = ValidationEngine.evaluate(days).signalStats.getValue(SignalId.ABSORPTION)
        assertEquals(40, stat.firedDays)
        assertEquals(10, stat.scoredDays)
    }

    @Test
    fun singleStrikeZonesAreTheOnlyZoneShape() {
        // Two adjacent strikes with footprints: each becomes its own candidate, neither is merged.
        val a = feature(strike = 23900.0, zOi = 2.0, retention = 0.3, activeDefense = 3, excess = -6.0, settle = 50.0)
        val b = feature(strike = 23850.0, zOi = 2.0, retention = 0.3, activeDefense = 3, excess = -6.0, settle = 50.0)
        val bundle = ZoneEngine.build(
            spot = 24000.0,
            dteDays = 1L,
            features = listOf(a, b),
            signals = mapOf(
                a.key to setOf(SignalId.ABSORPTION),
                b.key to setOf(SignalId.ABSORPTION)
            ),
            stats = emptyMap()
        )
        assertEquals(listOf(23900.0), bundle.s1.strikes)
        assertEquals(listOf(23850.0), bundle.s2.strikes)
    }

    @Test
    fun nearestLevelsPickClosestSupportAndResistanceToClose() {
        val close = 24000.0
        fun zone(role: com.nifty.sellerfootprint.model.ZoneRole, lo: Double?, hi: Double?) =
            com.nifty.sellerfootprint.model.FootprintZone(
                role = role, status = ZoneStatus.CANDIDATE, coreStrike = null,
                lowerBoundary = lo, upperBoundary = hi, widthPoints = null, evidenceScore = null,
                confidenceLower = null, strikes = emptyList(), firedSignals = emptyList(),
                validatedBy = emptyList(), oiLots = 0L, deltaOiLots = 0L, zScore = null, retention = null,
                persistenceSessions = 0, premium = null, cushionPoints = null, explanation = "",
                rejectionReason = null
            )
        val zones = listOf(
            zone(com.nifty.sellerfootprint.model.ZoneRole.S1, 23875.0, 23900.0),
            zone(com.nifty.sellerfootprint.model.ZoneRole.S2, 23800.0, 23825.0),
            zone(com.nifty.sellerfootprint.model.ZoneRole.R1, 24025.0, 24050.0),
            zone(com.nifty.sellerfootprint.model.ZoneRole.R2, 24100.0, 24125.0)
        )
        val (support, resistance) = NearestLevels.find(close, zones)
        assertEquals(23900.0, support!!.edge, 1e-9)
        assertEquals(100.0, support.distancePoints, 1e-9)
        assertEquals(24025.0, resistance!!.edge, 1e-9)
        assertEquals(25.0, resistance.distancePoints, 1e-9)
    }

    private fun forwardWith(zones: Int, held: Int, probed: Int, baseline: Double?) =
        com.nifty.sellerfootprint.model.ForwardScoreboard(
            prospectiveZones = zones, prospectiveHeld = held, prospectiveProbed = probed,
            prospectiveBroke = zones - held - probed, prospectiveValidatedZones = 0,
            prospectiveValidatedDefended = 0, totalSaved = zones, awaitingNextSession = 0,
            backfilledPredictions = 0, backfilledZones = 0, backfilledDefended = 0,
            baselineDefendedRate = baseline, rulesVersionsScored = emptyList()
        )

    @Test
    fun verificationStaysBuildingUntilEnoughProspectiveChecks() {
        val v = com.nifty.sellerfootprint.engine.Narrator.verification(forwardWith(5, 5, 0, 0.8))
        assertTrue(v.state == com.nifty.sellerfootprint.engine.Narrator.VerificationState.BUILDING)
    }

    @Test
    fun verificationNeedsBeatingTypicalStrikesByTheMargin() {
        val beats = com.nifty.sellerfootprint.engine.Narrator.verification(forwardWith(20, 19, 0, 0.8))
        assertTrue(beats.state == com.nifty.sellerfootprint.engine.Narrator.VerificationState.VERIFIED)
        val notBeating = com.nifty.sellerfootprint.engine.Narrator.verification(forwardWith(20, 16, 0, 0.85))
        assertTrue(notBeating.state == com.nifty.sellerfootprint.engine.Narrator.VerificationState.NOT_SUPPORTED)
    }

    @Test
    fun indexedSessionKeepsFirstContractPerSideAndStrike() {
        val date = LocalDate.of(2026, 3, 9)
        val expiry = LocalDate.of(2026, 3, 26)
        fun rec(side: OptionSide, strike: Double, oi: Long) = OptionContractRecord(
            tradeDate = date, expiryDate = expiry, strikePrice = strike, optionType = side,
            openPrice = 10.0, highPrice = 12.0, lowPrice = 9.0, closePrice = 11.0, prevClosePrice = 10.0,
            settlePrice = 11.0, underlyingPrice = 24000.0, openInterestUnits = oi * 65, changeInOiUnits = 0L,
            totalTradedVolumeUnits = 6500L, totalTurnoverValue = 1.0, totalTradesExecuted = 10, lotSize = 65
        )
        val session = SessionMarketData(
            sessionIndex = 1, tradeDate = date,
            contracts = listOf(rec(OptionSide.PE, 24000.0, 100), rec(OptionSide.PE, 24000.0, 999), rec(OptionSide.CE, 24000.0, 50)),
            participantOi = emptyList(),
            indexSnapshot = null,
            volatilityRecord = null,
            missingOptionalReports = emptyList()
        )
        val index = StrikeFeatureEngine.indexSession(session, expiry)
        assertEquals(100L, index.byKey.getValue(OptionSide.PE to 24000.0).openInterestLots.toLong())
        assertEquals(50L, index.byKey.getValue(OptionSide.CE to 24000.0).openInterestLots.toLong())
    }

    @Test
    fun touchProbabilityFollowsTheReflectionFormula() {
        // A level one daily sigma away: 2 * (1 - N(1)) is about 0.3173.
        val touch = com.nifty.sellerfootprint.engine.LevelProbability.touchProbability(0.01, 0.01)!!
        assertEquals(0.3173, touch, 0.001)
        assertEquals(1.0, com.nifty.sellerfootprint.engine.LevelProbability.touchProbability(0.0, 0.01)!!, 1e-9)
        val near = com.nifty.sellerfootprint.engine.LevelProbability.touchProbability(0.005, 0.01)!!
        val far = com.nifty.sellerfootprint.engine.LevelProbability.touchProbability(0.02, 0.01)!!
        assertTrue(near > far)
    }

    @Test
    fun holdWithoutHistoryEqualsOneMinusTouch() {
        val est = com.nifty.sellerfootprint.engine.LevelProbability.estimate(0.01, 0.005, 0.01, null)!!
        val touch = com.nifty.sellerfootprint.engine.LevelProbability.touchProbability(0.01, 0.01)!!
        assertEquals(1.0 - touch, est.holdProbability, 1e-9)
        assertTrue(est.holdLow <= est.holdProbability && est.holdProbability <= est.holdHigh)
    }

    @Test
    fun strongHistoryPullsHoldProbabilityTowardItsRecord() {
        val history = com.nifty.sellerfootprint.engine.LevelProbability.History(defended = 95, judged = 100, typicalRate = 0.6)
        val est = com.nifty.sellerfootprint.engine.LevelProbability.estimate(0.01, 0.005, 0.01, history)!!
        assertTrue(est.holdProbability > 0.8)
        assertTrue(est.holdLow <= est.holdProbability && est.holdProbability <= est.holdHigh)
        assertTrue(est.holdHigh <= 1.0 && est.holdLow >= 0.0)
    }
}
