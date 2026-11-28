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

    @Test
    fun freeMoveNearWestPicksCampWestAndStartsFromExactWorkerPoint() {
        val ranked = SafePathRouter.rankOperationalCamps(220.0, 440.0, CrisisSeedData.initialCamps)
        assertEquals("camp-west", ranked.first().camp.id)

        val waypoints = SafePathRouter.safestRouteWaypoints(220.0, 440.0, "camp-west")
        assertTrue(waypoints.size >= 2)
        assertEquals(220f, waypoints.first().x, 0.01f)
        assertEquals(440f, waypoints.first().y, 0.01f)
        assertEquals(255f, waypoints.last().x, 0.01f)
        assertEquals(455f, waypoints.last().y, 0.01f)
        assertTrue(waypoints.none { it.x == 485f && it.y == 370f })
        assertTrue(waypoints.none { it.x == 650f && it.y == 265f })
    }

    @Test
    fun freeMoveNearEastPicksCampEastAndAvoidsCollapsedOverpass() {
        val ranked = SafePathRouter.rankOperationalCamps(790.0, 140.0, CrisisSeedData.initialCamps)
        assertEquals("camp-east", ranked.first().camp.id)

        val waypoints = SafePathRouter.safestRouteWaypoints(790.0, 140.0, "camp-east")
        assertTrue(waypoints.size >= 2)
        assertEquals(790f, waypoints.first().x, 0.01f)
        assertEquals(140f, waypoints.first().y, 0.01f)
        assertEquals(830f, waypoints.last().x, 0.01f)
        assertEquals(265f, waypoints.last().y, 0.01f)
        assertTrue(waypoints.none { it.x == 650f && it.y == 265f })
    }

    @Test
    fun freeMoveNearOverpassHazardAvoidsSnappingIntoHazardJunction() {
        // (610, 180) is closer by raw Euclidean distance to j-east-direct (650, 265) than to j-north-east (715, 135),
        // yet routing must bypass Overpass Corridor via North Bypass instead of snapping into the hazard.
        val waypoints = SafePathRouter.safestRouteWaypoints(610.0, 180.0, "camp-east")
        assertTrue(waypoints.size >= 3)
        assertEquals(610f, waypoints.first().x, 0.01f)
        assertEquals(180f, waypoints.first().y, 0.01f)
        assertEquals(830f, waypoints.last().x, 0.01f)
        assertEquals(265f, waypoints.last().y, 0.01f)
        assertTrue(waypoints.any { it.x == 715f && it.y == 135f })
        assertTrue(waypoints.none { it.x == 650f && it.y == 265f })
    }

    @Test
    fun freeMoveWestOfOverpassReroutesNorthWithoutSnappingBackwards() {
        val waypoints = SafePathRouter.safestRouteWaypoints(540.0, 265.0, "camp-east")
        assertTrue(waypoints.size >= 4)
        assertEquals(540f, waypoints.first().x, 0.01f)
        assertEquals(265f, waypoints.first().y, 0.01f)
        assertEquals(830f, waypoints.last().x, 0.01f)
        assertEquals(265f, waypoints.last().y, 0.01f)
        assertTrue(waypoints.any { it.x == 520f && it.y == 110f })
        assertTrue(waypoints.any { it.x == 715f && it.y == 135f })
        assertTrue(waypoints.none { it.x == 450f && it.y == 265f })
        assertTrue(waypoints.none { it.x == 650f && it.y == 265f })
    }

    @Test
    fun hybridCloudCandidatesIncludeOrderedUniqueFallbacks() {
        val candidates = HybridAiRepository.cloudModelCandidates("gemini-3.5-flash-lite")
        assertEquals(
            listOf("gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-2.5-flash-lite", "gemini-2.5-flash"),
            candidates
        )
        val deduped = HybridAiRepository.cloudModelCandidates("gemini-3.8-flash")
        assertEquals("gemini-3.8-flash", deduped.first())
        assertEquals(deduped.size, deduped.toSet().size)
    }

    @Test
    fun hybridErrorClassifiersDetectAppCheckAndNetworkFailures() {
        assertTrue(HybridAiRepository.isAppCheckOrPermissionError("HTTP 403 App attestation failed"))
        assertTrue(HybridAiRepository.isAppCheckOrPermissionError("Firebase App Check debug token rejected"))
        assertTrue(HybridAiRepository.isNetworkUnavailableError("Unable to resolve host generativelanguage.googleapis.com"))
    }

    @Test
    fun narrowCampMetricQueryReturnsFocusedFactWhileBroadQueryReturnsFullBriefing() {
        val repo = HybridAiRepository()
        val camps = CrisisSeedData.initialCamps
        val ranked = SafePathRouter.rankOperationalCamps(450.0, 265.0, camps)

        val narrow = repo.buildLocalFallback("what is the number of trauma kits in camp 1", ranked, camps)
        assertTrue(narrow.contains("24 trauma kits"))
        assertTrue(narrow.contains("CAMP-01"))
        assertTrue(!narrow.contains("backup power"))
        assertTrue(!narrow.contains("Field note:"))
        assertTrue(HybridAiRepository.isNarrowFactQuery("what is the number of trauma kits in camp 1", camps))

        val broad = repo.buildLocalFallback("Status of St. Jude Field Hospital?", ranked, camps)
        assertTrue(broad.contains("24 trauma kits"))
        assertTrue(broad.contains("backup power"))
        assertTrue(broad.contains("Route:"))
        assertTrue(!HybridAiRepository.isNarrowFactQuery("Status of St. Jude Field Hospital?", camps))
    }

    @Test
    fun networkPolicyStaysOnlineOnMobileDataAndSwitchesOfflineWhenSignalLostOrDeadWifi() {
        // 1. Online on Wi-Fi with verified live signal
        var state = NetworkOfflinePolicy.onNetworkChanged(
            current = OfflineModeState(),
            snapshot = NetworkSnapshot(hasWifiTransport = true, hasCellularTransport = false, hasUsableSignal = true)
        )
        assertTrue(!state.offlineMode)

        // 2. Wi-Fi turned OFF while mobile data has a live signal -> MUST stay Online
        state = NetworkOfflinePolicy.onNetworkChanged(
            current = state,
            snapshot = NetworkSnapshot(hasWifiTransport = false, hasCellularTransport = true, hasUsableSignal = true)
        )
        assertTrue(!state.offlineMode)
        assertEquals(null, state.autoOfflineReason)

        // 3. Both Wi-Fi and mobile data turned OFF -> automatically switches to Offline
        state = NetworkOfflinePolicy.onNetworkChanged(
            current = state,
            snapshot = NetworkSnapshot(hasWifiTransport = false, hasCellularTransport = false, hasUsableSignal = false)
        )
        assertTrue(state.offlineMode)
        assertEquals("No Wi-Fi or mobile signal", state.autoOfflineReason)

        // 4. Wi-Fi turned ON to dead router (connected transport, NO live internet signal) -> stays Offline with Wi-Fi no-signal reason
        state = NetworkOfflinePolicy.onNetworkChanged(
            current = state,
            snapshot = NetworkSnapshot(hasWifiTransport = true, hasCellularTransport = false, hasUsableSignal = false)
        )
        assertTrue(state.offlineMode)
        assertEquals("Wi-Fi has no internet signal", state.autoOfflineReason)

        // 5. Real signal returns on Wi-Fi -> automatically returns Online
        state = NetworkOfflinePolicy.onNetworkChanged(
            current = state,
            snapshot = NetworkSnapshot(hasWifiTransport = true, hasCellularTransport = false, hasUsableSignal = true)
        )
        assertTrue(!state.offlineMode)
        assertEquals(null, state.autoOfflineReason)

        // 6. Manual Offline override stays Offline even when signal is healthy
        state = NetworkOfflinePolicy.onSwitchToOffline(state)
        assertTrue(state.offlineMode)
        assertTrue(state.manualOffline)
        state = NetworkOfflinePolicy.onNetworkChanged(
            current = state,
            snapshot = NetworkSnapshot(hasWifiTransport = true, hasCellularTransport = false, hasUsableSignal = true)
        )
        assertTrue(state.offlineMode)
    }

    @Test
    fun switchFromOfflineToOnlineBlocksWithoutSignalAndWarnsWhenWeakOrFlapping() {
        val offlineState = OfflineModeState(offlineMode = true, manualOffline = true)

        // 1. Both Wi-Fi and mobile data OFF -> switching to Online is BLOCKED
        val bothOffDecision = NetworkOfflinePolicy.evaluateSwitchToOnline(
            current = offlineState,
            snapshot = NetworkSnapshot(hasWifiTransport = false, hasCellularTransport = false, hasUsableSignal = false)
        )
        assertTrue(bothOffDecision is SwitchToOnlineDecision.Blocked)

        // 2. Wi-Fi ON with dead upstream signal -> switching to Online is BLOCKED
        val deadWifiDecision = NetworkOfflinePolicy.evaluateSwitchToOnline(
            current = offlineState,
            snapshot = NetworkSnapshot(hasWifiTransport = true, hasCellularTransport = false, hasUsableSignal = false)
        )
        assertTrue(deadWifiDecision is SwitchToOnlineDecision.Blocked)

        // 3. Weak or flapping signal -> shows reliability WARNING before switching Online
        val (quality, detail) = NetworkOfflinePolicy.evaluateSignalQuality(
            hasUsableSignal = true,
            latencyMs = 1250L,
            hadRetry = false,
            weakRssi = true,
            recentDropCount = 2,
            recentFailureCount = 1
        )
        assertEquals(SignalQuality.UNSTABLE, quality)
        val unstableDecision = NetworkOfflinePolicy.evaluateSwitchToOnline(
            current = offlineState,
            snapshot = NetworkSnapshot(
                hasWifiTransport = true,
                hasCellularTransport = false,
                hasUsableSignal = true,
                signalQuality = quality,
                signalDetail = detail
            )
        )
        assertTrue(unstableDecision is SwitchToOnlineDecision.WarnUnstable)

        // 4. Good signal on mobile data -> ALLOWED immediately
        val goodCellularDecision = NetworkOfflinePolicy.evaluateSwitchToOnline(
            current = offlineState,
            snapshot = NetworkSnapshot(
                hasWifiTransport = false,
                hasCellularTransport = true,
                hasUsableSignal = true,
                signalQuality = SignalQuality.GOOD
            )
        )
        assertTrue(goodCellularDecision is SwitchToOnlineDecision.Allowed)
        assertTrue(!(goodCellularDecision as SwitchToOnlineDecision.Allowed).nextState.offlineMode)
    }
}
