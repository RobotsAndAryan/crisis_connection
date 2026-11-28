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

data class SectorMapPoint(
    val x: Float,
    val y: Float
)

data class SectorMapNode(
    val id: String,
    val label: String,
    val x: Double,
    val y: Double,
    val campId: String? = null
)

enum class RoadCondition {
    CLEAR,
    DEBRIS,
    FLOODED,
    COMPROMISED
}

data class SectorMapEdge(
    val from: String,
    val to: String,
    val distanceKm: Double,
    val roadCondition: RoadCondition
)

data class SectorHazardZone(
    val id: String,
    val name: String,
    val x: Double,
    val y: Double,
    val radius: Double,
    val dangerLevel: Int
)

/**
 * Shared Crisis Connection offline routing algorithm and Sector Meridian 1000x580 map geometry:
 * Ranks operational camps using `distance * (1 + dangerWeight * dangerLevel)` plus active hazard
 * corridor penalties, excluding DESTROYED camps and honoring Remote Config's `danger_weight`.
 */
object SafePathRouter {
    const val MAP_WIDTH = 1000f
    const val MAP_HEIGHT = 580f
    const val WORKER_X = 450.0
    const val WORKER_Y = 265.0

    val defaultHazards: List<SectorHazardZone> = listOf(
        SectorHazardZone("haz-1", "Collapsed Hwy-4 Overpass", 650.0, 265.0, 78.0, 9),
        SectorHazardZone("haz-2", "Flash Flood: Canal Crossing", 480.0, 360.0, 64.0, 7),
        SectorHazardZone("haz-3", "South Faultline Gas Leak", 750.0, 425.0, 60.0, 8)
    )

    val roadNodes: List<SectorMapNode> = listOf(
        SectorMapNode("camp-hq", "Base HQ", 140.0, 120.0, "camp-hq"),
        SectorMapNode("camp-north", "St. Jude", 520.0, 110.0, "camp-north"),
        SectorMapNode("camp-east", "Harbor Bridge", 830.0, 265.0, "camp-east"),
        SectorMapNode("camp-west", "Highland Ridge", 255.0, 455.0, "camp-west"),
        SectorMapNode("camp-south", "Valley Clinic", 645.0, 485.0, "camp-south"),
        SectorMapNode("j-nw", "Junction NW", 325.0, 135.0),
        SectorMapNode("j-center", "Field Pos (Central)", 450.0, 265.0),
        SectorMapNode("j-west-mid", "West Ridge Rd", 215.0, 290.0),
        SectorMapNode("j-north-east", "North Bypass", 715.0, 135.0),
        SectorMapNode("j-east-direct", "Overpass Corridor", 650.0, 265.0),
        SectorMapNode("j-canal", "Canal Crossing", 485.0, 370.0),
        SectorMapNode("j-south-west", "Foothill Trail", 425.0, 495.0),
        SectorMapNode("j-south-east", "Industrial Spur", 755.0, 415.0)
    )

    val roadEdges: List<SectorMapEdge> = listOf(
        SectorMapEdge("camp-hq", "j-nw", 1.9, RoadCondition.CLEAR),
        SectorMapEdge("camp-hq", "j-west-mid", 2.1, RoadCondition.CLEAR),
        SectorMapEdge("j-nw", "camp-north", 2.0, RoadCondition.CLEAR),
        SectorMapEdge("j-nw", "j-center", 1.8, RoadCondition.CLEAR),
        SectorMapEdge("j-west-mid", "j-center", 2.4, RoadCondition.CLEAR),
        SectorMapEdge("j-west-mid", "camp-west", 1.9, RoadCondition.CLEAR),
        SectorMapEdge("j-center", "camp-north", 1.9, RoadCondition.CLEAR),
        SectorMapEdge("j-center", "j-east-direct", 1.6, RoadCondition.COMPROMISED),
        SectorMapEdge("j-east-direct", "camp-east", 1.5, RoadCondition.COMPROMISED),
        SectorMapEdge("camp-north", "j-north-east", 2.1, RoadCondition.CLEAR),
        SectorMapEdge("j-north-east", "camp-east", 2.2, RoadCondition.DEBRIS),
        SectorMapEdge("j-center", "j-canal", 1.4, RoadCondition.FLOODED),
        SectorMapEdge("j-canal", "camp-west", 2.6, RoadCondition.FLOODED),
        SectorMapEdge("j-canal", "camp-south", 2.1, RoadCondition.FLOODED),
        SectorMapEdge("j-canal", "j-south-west", 1.5, RoadCondition.DEBRIS),
        SectorMapEdge("camp-west", "j-south-west", 1.8, RoadCondition.CLEAR),
        SectorMapEdge("j-south-west", "camp-south", 2.3, RoadCondition.CLEAR),
        SectorMapEdge("camp-east", "j-south-east", 1.9, RoadCondition.COMPROMISED),
        SectorMapEdge("j-south-east", "camp-south", 1.4, RoadCondition.COMPROMISED)
    )

    private val nodeById: Map<String, SectorMapNode> = roadNodes.associateBy { it.id }

    private fun pointToSegmentDistance(
        px: Double,
        py: Double,
        x1: Double,
        y1: Double,
        x2: Double,
        y2: Double
    ): Double {
        val dx = x2 - x1
        val dy = y2 - y1
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 0.001) return hypot(px - x1, py - y1)
        val t = (((px - x1) * dx + (py - y1) * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = x1 + t * dx
        val projY = y1 + t * dy
        return hypot(px - projX, py - projY)
    }

    private fun corridorHazardPenalty(x1: Double, y1: Double, x2: Double, y2: Double): Double {
        var penalty = 1.0
        for (h in defaultHazards) {
            if (pointToSegmentDistance(h.x, h.y, x1, y1, x2, y2) <= h.radius) {
                penalty += 0.45 * (h.dangerLevel / 10.0)
            }
        }
        return penalty
    }

    private fun evaluateEdgeDanger(a: SectorMapNode, b: SectorMapNode, edge: SectorMapEdge): Int {
        var maxHazard = when (edge.roadCondition) {
            RoadCondition.CLEAR -> 1
            RoadCondition.DEBRIS -> 3
            RoadCondition.FLOODED -> 5
            RoadCondition.COMPROMISED -> 7
        }
        for (h in defaultHazards) {
            if (pointToSegmentDistance(h.x, h.y, a.x, a.y, b.x, b.y) <= h.radius) {
                maxHazard = maxOf(maxHazard, h.dangerLevel)
            }
        }
        return maxHazard
    }

    private fun evaluateApproachCost(
        workerX: Double,
        workerY: Double,
        node: SectorMapNode,
        effectiveWeight: Double
    ): Double {
        val pxDist = hypot(node.x - workerX, node.y - workerY)
        if (pxDist <= 0.5) return 0.0
        val distKm = pxDist / 90.0
        var maxHazard = 1
        for (h in defaultHazards) {
            if (pointToSegmentDistance(h.x, h.y, workerX, workerY, node.x, node.y) <= h.radius) {
                maxHazard = maxOf(maxHazard, h.dangerLevel)
            }
        }
        val dangerMult = if (maxHazard >= 7) maxHazard * 2.0 else maxHazard.toDouble()
        // Off-road approach carries a 1.65x factor so routes prefer mapped corridors
        // while avoiding snapping backwards or entering a hazard junction.
        return distKm * 1.65 * (1.0 + effectiveWeight * dangerMult)
    }

    /**
     * Computes safest road-network waypoint coordinates from an arbitrary worker position
     * `(workerX, workerY)` to [targetCampId] by joining the road node that minimizes
     * `approachCost(worker, node) + dijkstra(node, targetCamp)` and following Dijkstra edges.
     */
    fun safestRouteWaypoints(
        workerX: Double,
        workerY: Double,
        targetCampId: String,
        dangerWeight: Double = 0.45
    ): List<SectorMapPoint> {
        val targetNode = nodeById[targetCampId] ?: return emptyList()

        val adj = mutableMapOf<String, MutableList<Pair<String, SectorMapEdge>>>()
        roadNodes.forEach { adj[it.id] = mutableListOf() }
        roadEdges.forEach { edge ->
            adj[edge.from]?.add(edge.to to edge)
            adj[edge.to]?.add(edge.from to edge)
        }

        // Reverse Dijkstra from targetNode on the symmetric undirected road graph
        // yields exact minimum road cost from every reachable node to targetNode.
        val distToTarget = mutableMapOf<String, Double>()
        val nextHop = mutableMapOf<String, String?>()
        val visited = mutableSetOf<String>()
        roadNodes.forEach { node ->
            distToTarget[node.id] = Double.POSITIVE_INFINITY
            nextHop[node.id] = null
        }
        distToTarget[targetNode.id] = 0.0

        val effectiveWeight = maxOf(0.25, dangerWeight)

        while (visited.size < roadNodes.size) {
            var current: String? = null
            var lowest = Double.POSITIVE_INFINITY
            for ((id, cost) in distToTarget) {
                if (id !in visited && cost < lowest) {
                    lowest = cost
                    current = id
                }
            }
            if (current == null || lowest == Double.POSITIVE_INFINITY) break
            visited.add(current)

            val currNode = nodeById[current] ?: continue
            for ((neighborId, edge) in adj[current].orEmpty()) {
                if (neighborId in visited) continue
                val nextNode = nodeById[neighborId] ?: continue
                val edgeDanger = evaluateEdgeDanger(currNode, nextNode, edge)
                val dangerMult = if (edgeDanger >= 7) edgeDanger * 2.0 else edgeDanger.toDouble()
                val edgeWeight = edge.distanceKm * (1.0 + effectiveWeight * dangerMult)
                val candidate = lowest + edgeWeight
                if (candidate < (distToTarget[neighborId] ?: Double.POSITIVE_INFINITY)) {
                    distToTarget[neighborId] = candidate
                    nextHop[neighborId] = current
                }
            }
        }

        val entryNode = roadNodes
            .filter { (distToTarget[it.id] ?: Double.POSITIVE_INFINITY) < Double.POSITIVE_INFINITY }
            .minByOrNull { node ->
                evaluateApproachCost(workerX, workerY, node, effectiveWeight) +
                    (distToTarget[node.id] ?: Double.POSITIVE_INFINITY)
            } ?: return emptyList()

        val pathIds = mutableListOf<String>()
        val seen = mutableSetOf<String>()
        var cursor: String? = entryNode.id
        while (cursor != null && seen.add(cursor)) {
            pathIds.add(cursor)
            if (cursor == targetNode.id) break
            cursor = nextHop[cursor]
        }
        if (pathIds.lastOrNull() != targetNode.id) return emptyList()

        val points = mutableListOf<SectorMapPoint>()
        if (hypot(workerX - entryNode.x, workerY - entryNode.y) > 0.5) {
            points.add(SectorMapPoint(workerX.toFloat(), workerY.toFloat()))
        }
        pathIds.forEach { id ->
            nodeById[id]?.let { n ->
                points.add(SectorMapPoint(n.x.toFloat(), n.y.toFloat()))
            }
        }
        return points
    }

    /**
     * Backward-compatible overload using the default central worker coordinate `(450, 265)`.
     */
    fun safestRouteWaypoints(
        targetCampId: String,
        dangerWeight: Double = 0.45
    ): List<SectorMapPoint> = safestRouteWaypoints(
        workerX = WORKER_X,
        workerY = WORKER_Y,
        targetCampId = targetCampId,
        dangerWeight = dangerWeight
    )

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
