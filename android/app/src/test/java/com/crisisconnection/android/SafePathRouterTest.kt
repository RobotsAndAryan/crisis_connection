package com.crisisconnection.android

import com.crisisconnection.android.data.CrisisSeedData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SafePathRouterTest {
    @Test
    fun excludesDestroyedCampsFromOptimalRanking() {
        val modified = CrisisSeedData.initialCamps.map { camp ->
            if (camp.id == "camp-north") camp.copy(status = "DESTROYED", availableBeds = 0) else camp
        }
        val ranked = SafePathRouter.rankOperationalCamps(520.0, 115.0, modified)
        assertTrue(ranked.isNotEmpty())
        assertTrue(ranked.none { it.camp.id == "camp-north" })
    }

    @Test
    fun penalizesDamagedLowSafetyCampsBelowSafeActiveCamps() {
        val ranked = SafePathRouter.rankOperationalCamps(450.0, 265.0, CrisisSeedData.initialCamps)
        assertEquals("camp-north", ranked.first().camp.id)
        assertTrue(ranked.last().camp.id == "camp-south" || ranked.last().camp.status == "DAMAGED")
    }

    @Test
    fun safestRouteToCampEastBypassesCollapsedHwy4Overpass() {
        val waypoints = SafePathRouter.safestRouteWaypoints("camp-east")
        assertTrue(waypoints.size >= 4)
        assertEquals(SafePathRouter.WORKER_X.toFloat(), waypoints.first().x, 0.01f)
        assertEquals(SafePathRouter.WORKER_Y.toFloat(), waypoints.first().y, 0.01f)
        assertEquals(830f, waypoints.last().x, 0.01f)
        assertEquals(265f, waypoints.last().y, 0.01f)
        // Must route via North Bypass (715, 135) rather than Overpass Corridor (650, 265)
        assertTrue(waypoints.any { it.x == 715f && it.y == 135f })
        assertTrue(waypoints.none { it.x == 650f && it.y == 265f })
    }

    @Test
    fun safestRouteToCampWestAvoidsFloodedCanalCrossing() {
        val waypoints = SafePathRouter.safestRouteWaypoints("camp-west")
        assertTrue(waypoints.any { it.x == 215f && it.y == 290f })
        assertTrue(waypoints.none { it.x == 485f && it.y == 370f })
    }

    @Test
    fun safestRouteToCampNorthUsesDirectClearCorridor() {
        val waypoints = SafePathRouter.safestRouteWaypoints("camp-north")
        assertEquals(2, waypoints.size)
        assertEquals(450f, waypoints[0].x, 0.01f)
        assertEquals(265f, waypoints[0].y, 0.01f)
        assertEquals(520f, waypoints[1].x, 0.01f)
        assertEquals(110f, waypoints[1].y, 0.01f)
    }
}
