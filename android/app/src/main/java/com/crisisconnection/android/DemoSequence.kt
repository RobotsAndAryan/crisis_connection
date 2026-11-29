package com.crisisconnection.android

/**
 * Canonical synchronized 1:00 (60,000 ms) Mobile Field Responder demo specification.
 * Byte-for-byte identical step IDs, offsets, durations, effect beat delays, and scroll targets to:
 *   - shared/demo-sequence.json (mobileSteps)
 *   - ios/Sources/DemoSequence.swift (iOS + macOS)
 */
enum class DemoStepId(val wireId: String) {
    MOBILE_LIVE_BEDS("mobile_live_beds"),
    MOBILE_FIREBASE_AI_ONLINE("mobile_firebase_ai_online"),
    MOBILE_OFFLINE_HYBRID_AI("mobile_offline_hybrid_ai"),
    MOBILE_BLE_MESH_CHAT("mobile_ble_mesh_chat"),
    MOBILE_DESTROY_REROUTE("mobile_destroy_reroute"),
    MOBILE_PROTOCOLS_RESTORE("mobile_protocols_restore")
}

enum class DemoBeat {
    ACTION,
    EFFECT
}

data class DemoStepSpec(
    val id: DemoStepId,
    val offsetMs: Long,
    val durationMs: Long,
    val effectDelayMs: Long,
    val actionTarget: String,
    val effectTarget: String,
    val title: String,
    val caption: String,
    val actionCaption: String,
    val effectCaption: String
)

object DemoSequence {
    const val MAX_ALLOWED_DURATION_MS: Long = 150_000L // 2m 30s max
    const val TOTAL_DURATION_MS: Long = 60_000L // 1m 00s exact (paired with 1:00 Web demo)
    const val TICK_INTERVAL_MS: Long = 200L

    val steps: List<DemoStepSpec> = listOf(
        DemoStepSpec(
            id = DemoStepId.MOBILE_LIVE_BEDS,
            offsetMs = 0L,
            durationMs = 9_000L,
            effectDelayMs = 4_000L,
            actionTarget = "selected_camp_controls",
            effectTarget = "camps_list",
            title = "Live Field Bed Intake & Sync",
            caption = "Resets Sector Meridian baseline and updates CAMP-01 beds (-2) across Firestore and BLE mesh.",
            actionCaption = "Action · Updating CAMP-01 open beds (-2) from field controls.",
            effectCaption = "Result · Live bed count synced across fleet list, Firestore & BLE mesh."
        ),
        DemoStepSpec(
            id = DemoStepId.MOBILE_FIREBASE_AI_ONLINE,
            offsetMs = 9_000L,
            durationMs = 10_000L,
            effectDelayMs = 3_500L,
            actionTarget = "field_ai_input",
            effectTarget = "field_ai_response",
            title = "Firebase AI Logic: Field Triage",
            caption = "Queries Firebase AI Logic hybrid triage for exact CAMP-01 trauma kits.",
            actionCaption = "Action · Querying Firebase AI Logic for exact CAMP-01 trauma kits.",
            effectCaption = "Result · Crisp 1-sentence grounded answer with live AI source badge."
        ),
        DemoStepSpec(
            id = DemoStepId.MOBILE_OFFLINE_HYBRID_AI,
            offsetMs = 19_000L,
            durationMs = 11_000L,
            effectDelayMs = 4_000L,
            actionTarget = "field_ai_input",
            effectTarget = "field_ai_response",
            title = "Offline Blackout & On-Device AI",
            caption = "Switches Offline and answers a comparative bed query using on-device / offline hybrid AI.",
            actionCaption = "Action · Switching to Offline blackout mode & asking comparative query.",
            effectCaption = "Result · Local on-device / offline AI answers with zero internet."
        ),
        DemoStepSpec(
            id = DemoStepId.MOBILE_BLE_MESH_CHAT,
            offsetMs = 30_000L,
            durationMs = 10_000L,
            effectDelayMs = 4_000L,
            actionTarget = "mesh_composer",
            effectTarget = "mesh_chat_feed",
            title = "Offline Peer-to-Peer BLE Mesh",
            caption = "Sends an urgent nearby responder update directly between phones over BLE mesh.",
            actionCaption = "Action · Sending urgent BLE mesh message while completely offline.",
            effectCaption = "Result · Delivered to nearby phones with YOU badge & 3-hop relay."
        ),
        DemoStepSpec(
            id = DemoStepId.MOBILE_DESTROY_REROUTE,
            offsetMs = 40_000L,
            durationMs = 11_000L,
            effectDelayMs = 4_000L,
            actionTarget = "camp_destroy_control",
            effectTarget = "optimal_route",
            title = "Camp Destroyed & Auto-Reroute",
            caption = "Marks CAMP-01 destroyed, relays BLE emergency alert, and reroutes to safest backup camp.",
            actionCaption = "Action · Reporting CAMP-01 destroyed from mobile field controls.",
            effectCaption = "Result · CAMP-01 closed & safest corridor auto-rerouted to backup camp."
        ),
        DemoStepSpec(
            id = DemoStepId.MOBILE_PROTOCOLS_RESTORE,
            offsetMs = 51_000L,
            durationMs = 9_000L,
            effectDelayMs = 4_000L,
            actionTarget = "protocol_cpr",
            effectTarget = "protocol_cpr_warnings",
            title = "Offline CPR Protocol & Restore",
            caption = "Opens offline Adult & Child CPR steps + warnings and cleanly restores CAMP-01.",
            actionCaption = "Action · Opening offline cached Adult & Child CPR emergency protocol.",
            effectCaption = "Result · Critical CPR warnings shown & CAMP-01 restored cleanly."
        )
    )

    fun resolveStepIndex(elapsedMs: Long): Int {
        val clamped = elapsedMs.coerceIn(0L, TOTAL_DURATION_MS)
        for (i in steps.indices.reversed()) {
            if (clamped >= steps[i].offsetMs) return i
        }
        return 0
    }

    fun resolveBeat(elapsedMs: Long, stepIndex: Int = resolveStepIndex(elapsedMs)): DemoBeat {
        val step = steps.getOrElse(stepIndex) { steps.first() }
        return if (elapsedMs >= step.offsetMs + step.effectDelayMs) DemoBeat.EFFECT else DemoBeat.ACTION
    }

    fun computeProgress(elapsedMs: Long): Float {
        if (TOTAL_DURATION_MS <= 0L) return 1f
        return (elapsedMs.toFloat() / TOTAL_DURATION_MS.toFloat()).coerceIn(0f, 1f)
    }

    fun formatClock(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        return "%02d:%02d".format(mins, secs)
    }
}
