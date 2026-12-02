package com.nifty.sellerfootprint.engine

import kotlin.math.round
import kotlin.math.sqrt

/**
 * Every threshold the engine uses. These are fixed before results are read.
 *
 * Changing any value, or any rule, must bump [RULES_VERSION] and be recorded in
 * docs/CHANGELOG.md. Forward-test records store the version that produced them, so a
 * rule change can never silently mix old and new predictions.
 */
object Rules {

    /** Bump on every rule change. Stored with each forward-test prediction. */
    const val RULES_VERSION = "r5"

    /** Trading sessions in one analysis window: the selected session plus the prior sessions. About one year. */
    const val WINDOW_SESSIONS = 250

    // ----- Strike belts (distance from spot, percent) -----
    const val CORE_BELT_PCT = 1.2
    const val WALL_BELT_PCT = 3.5

    // ----- Signal thresholds -----
    const val ABSORPTION_Z = 1.15
    const val ABSORPTION_RETENTION = 0.14
    const val ANCHOR_SESSIONS = 2
    const val ANCHOR_RETENTION = 0.12
    const val REJECTION_Z = 0.95
    const val REJECTION_ATS = 1.15
    const val REJECTION_PROBE_FRACTION = 0.002
    const val ROLL_Z = 1.20
    const val ROLL_INNER_Z = -1.15
    const val STRANGLE_Z = 1.20
    const val STRANGLE_RETENTION = 0.14
    const val STRANGLE_MAX_DISTANCE_PCT = 2.5
    const val STRANGLE_MAX_STRIKE_GAP = 200.0
    const val VETO_Z = -1.35
    const val TAIL_MAX_PRICE = 18.0
    const val RETENTION_SCALE = 0.45

    // ----- Zone construction -----
    const val ZONE_MIN_SCORE = 0.50
    const val ZONE_MAX_DISTANCE_PCT = 6.0
    const val ZONE_MAX_WIDTH = 50.0
    const val ZONE_MIN_WIDTH = 10.0
    const val ZONE_SEPARATION = 10.0
    const val ZONE_MAX_MEMBERS = 2
    const val CUSHION_MIN = 10.0
    const val CUSHION_MAX = 25.0
    const val SPOT_CLEARANCE = 2.0

    // ----- Validation -----
    /** A signal needs at least this many fired days before it can be called ACTIVE. */
    const val MIN_FIRED_DAYS = 8
    /** The last this-many outcome days must not show the signal underperforming. */
    const val HOLDOUT_DAYS = 7
    const val MIN_HOLDOUT_FIRED_DAYS = 2
    /** Required improvement over the typical strike, in proportion points. */
    const val ACTIVE_MIN_LIFT = 0.05
    /** Number of signals tested. Used for the multiple-comparison correction below. */
    const val SIGNAL_COUNT = 5
    /** Typical rates need at least this many earlier strike-day outcomes before they are used. */
    const val BASELINE_MIN_OBSERVATIONS = 30

    /**
     * One-sided z for the lower confidence bound: 90% overall, Bonferroni-corrected for
     * [SIGNAL_COUNT] tests (0.10 / 5 = 0.02, so z = 2.054). A signal is ACTIVE only when its
     * lower bound clears the typical rate at this level.
     */
    const val SIGNAL_CONFIDENCE_Z = 2.054

    /** Display threshold for showing a confidence bound on a zone. */
    const val WILSON_MIN_DAYS = 8

    /**
     * Premium cushion behind a strike: weight x settlement price, clamped to the zone
     * width limits. Weight is 1.0 near expiry (DTE <= 2) and 0.5 further out.
     * The same function sets the zone width and the outcome buffer, so validation tests
     * exactly what trading uses.
     */
    fun cushionFor(settlePrice: Double, dteDays: Long): Double {
        val weight = if (dteDays <= 2L) 1.0 else 0.5
        return roundToQuarter((weight * settlePrice).coerceIn(CUSHION_MIN, CUSHION_MAX))
    }

    fun roundToQuarter(value: Double): Double = round(value * 4.0) / 4.0

    /** One-sided Wilson lower bound for a proportion at the given z (default 90%). */
    fun wilsonLowerBound(p: Double, n: Int, z: Double = 1.2816): Double {
        if (n <= 0) return 0.0
        val z2 = z * z
        val nd = n.toDouble()
        val denom = 1.0 + z2 / nd
        val center = p + z2 / (2.0 * nd)
        val radius = z * sqrt((p * (1.0 - p) + z2 / (4.0 * nd)) / nd)
        return ((center - radius) / denom).coerceIn(0.0, 1.0)
    }
}
