package com.crisisconnection.android

import kotlin.math.hypot
import kotlin.math.round

data class AidCampRecord(
    val id: String,
    val code: String,
    val name: String,
    val sector: String,
    val x: Double,
    val y: Double,
    val availableBeds: Int,
    val totalBeds: Int,
    val safetyLevel: Int, // 1..10 (higher = safer)
    val status: String,   // ACTIVE | OVERCROWDED | DAMAGED | DESTROYED
    val uncertaintyScore: Int,
    val uncertaintyNotes: String = "",
    val waterLiters: Int = 0,
    val traumaKits: Int = 0,
    val powerHoursLeft: Int = 0,
    val version: Int = 1,
    val lastUpdatedMs: Long = 0L,
    val isMainBase: Boolean = false,
    val bedHistory6h: List<Int> = emptyList(),
    val latestChangeNote: String = ""
)

data class EmergencyProtocolRecord(
    val id: String,
    val category: String,
    val title: String,
    val severity: String, // CRITICAL | HIGH | STANDARD
    val summary: String,
    val steps: List<String>,
    val warnings: List<String>,
    val keywords: List<String>
)

data class RankedCampRoute(
    val camp: AidCampRecord,
    val distanceKm: Double,
    val dangerLevel: Int,
    val weightedScore: Double,
    val etaMinutes: Int
)

private data class SectorHazard(val x: Double, val y: Double, val radius: Double, val danger: Int)

/**
 * Shared Crisis Connection offline routing algorithm:
 * Ranks operational camps using `distance * (1 + dangerWeight * dangerLevel)` plus active hazard
 * corridor penalties, excluding DESTROYED camps and honoring Remote Config's `danger_weight`.
 */
object SafePathRouter {
    private val activeHazards = listOf(
        SectorHazard(650.0, 265.0, 76.0, 9),
        SectorHazard(480.0, 360.0, 62.0, 8),
        SectorHazard(750.0, 425.0, 58.0, 8)
    )

    private fun corridorHazardPenalty(x1: Double, y1: Double, x2: Double, y2: Double): Double {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 0.001) return 1.0

        var penalty = 1.0
        for (h in activeHazards) {
            val t = (((h.x - x1) * dx + (h.y - y1) * dy) / lenSq).coerceIn(0.0, 1.0)
            val px = x1 + t * dx
            val py = y1 + t * dy
            if (hypot(h.x - px, h.y - py) <= h.radius) {
                penalty += 0.45 * (h.danger / 10.0)
            }
        }
        return penalty
    }

    fun rankOperationalCamps(
        workerX: Double,
        workerY: Double,
        camps: List<AidCampRecord>,
        dangerWeight: Double = 0.45,
        minBeds: Int = 1
    ): List<RankedCampRoute> {
        return camps
            .filter { it.status != "DESTROYED" && it.availableBeds >= minBeds }
            .map { camp ->
                val distKm = hypot(camp.x - workerX, camp.y - workerY) / 110.0
                val danger = (11 - camp.safetyLevel).coerceIn(1, 10)
                val dangerMult = if (danger >= 7) danger * 2.0 else danger.toDouble()
                val damagedPenalty = if (camp.status == "DAMAGED") 1.5 else 1.0
                val hazardPenalty = corridorHazardPenalty(workerX, workerY, camp.x, camp.y)
                val score = distKm * (1.0 + dangerWeight * dangerMult) * damagedPenalty * hazardPenalty
                val roundedDist = round(distKm * 10.0) / 10.0
                val eta = round((distKm / 18.0) * 60.0).toInt().coerceAtLeast(3)
                RankedCampRoute(
                    camp = camp,
                    distanceKm = roundedDist,
                    dangerLevel = danger,
                    weightedScore = round(score * 100.0) / 100.0,
                    etaMinutes = eta
                )
            }
            .sortedBy { it.weightedScore }
    }
}
