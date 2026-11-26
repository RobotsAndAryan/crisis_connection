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
}
