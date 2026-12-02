package com.nifty.sellerfootprint.engine

import com.nifty.sellerfootprint.model.FootprintZone
import com.nifty.sellerfootprint.model.ZoneRole
import com.nifty.sellerfootprint.model.ZoneStatus

/** A zone edge nearest to the NIFTY close, with its distance in points. */
data class NearbyLevel(
    val role: ZoneRole,
    val lower: Double,
    val upper: Double,
    val edge: Double,
    val distancePoints: Double,
    val status: ZoneStatus
)

/**
 * Picks the support just below the close and the resistance just above it.
 * A support's nearest edge is its upper boundary; a resistance's is its lower boundary.
 * Zones that are not drawn (no bounds) are ignored.
 */
object NearestLevels {

    fun find(close: Double, zones: List<FootprintZone>): Pair<NearbyLevel?, NearbyLevel?> {
        val supports = zones.mapNotNull { z ->
            val lower = z.lowerBoundary ?: return@mapNotNull null
            val upper = z.upperBoundary ?: return@mapNotNull null
            if (z.role != ZoneRole.S1 && z.role != ZoneRole.S2) return@mapNotNull null
            if (upper >= close) return@mapNotNull null
            NearbyLevel(z.role, lower, upper, upper, close - upper, z.status)
        }
        val resistances = zones.mapNotNull { z ->
            val lower = z.lowerBoundary ?: return@mapNotNull null
            val upper = z.upperBoundary ?: return@mapNotNull null
            if (z.role != ZoneRole.R1 && z.role != ZoneRole.R2) return@mapNotNull null
            if (lower <= close) return@mapNotNull null
            NearbyLevel(z.role, lower, upper, lower, lower - close, z.status)
        }
        return supports.minByOrNull { it.distancePoints } to resistances.minByOrNull { it.distancePoints }
    }
}
