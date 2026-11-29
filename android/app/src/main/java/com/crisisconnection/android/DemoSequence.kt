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
            caption = "Android updates CAMP-01 beds (9 -> 7) while receiving iPhone's CAMP-02 update live.",
            actionCaption = "Action · Android updating CAMP-01 open beds (9 -> 7) live.",
            effectCaption = "Result · Both CAMP-01 (Android) & CAMP-02 (iPhone) synced in fleet list."
        ),
        DemoStepSpec(
            id = DemoStepId.MOBILE_FIREBASE_AI_ONLINE,
            offsetMs = 9_000L,
            durationMs = 10_000L,
            effectDelayMs = 3_500L,
            actionTarget = "field_ai_input",
            effectTarget = "field_ai_response",
            title = "Firebase AI Logic: Field Triage",
            caption = "Queries Firebase AI Logic for CAMP-02 clean water reserves.",
            actionCaption = "Action · Querying Firebase AI Logic for CAMP-02 clean water reserves.",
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
            caption = "Switches Offline and asks which operational camp has the most clean water.",
            actionCaption = "Action · Going Offline & asking which camp has the most clean water.",
            effectCaption = "Result · Local on-device / offline AI answers with zero internet."
        ),
        DemoStepSpec(
            id = DemoStepId.MOBILE_BLE_MESH_CHAT,
            offsetMs = 30_000L,
            durationMs = 10_000L,
            effectDelayMs = 4_000L,
            actionTarget = "mesh_composer",
            effectTarget = "mesh_chat_feed",
            title = "Offline 2-Way BLE Mesh Chat",
            caption = "Receives iPhone's East Gate request and replies over offline BLE mesh.",
            actionCaption = "Action · Receiving iPhone alert & replying over offline BLE mesh.",
            effectCaption = "Result · Live 2-way iPhone <-> Android BLE chat with YOU badge."
        ),
        DemoStepSpec(
            id = DemoStepId.MOBILE_DESTROY_REROUTE,
            offsetMs = 40_000L,
            durationMs = 11_000L,
            effectDelayMs = 4_000L,
            actionTarget = "camp_destroy_control",
            effectTarget = "optimal_route",
            title = "Camp Destroyed -> BLE Reroute",
            caption = "Android reports CAMP-01 destroyed and relays offline alert straight to iPhone.",
            actionCaption = "Action · Android reporting CAMP-01 destroyed over offline BLE mesh.",
            effectCaption = "Result · Both phones mark CAMP-01 closed & auto-reroute to CAMP-03."
        ),
        DemoStepSpec(
            id = DemoStepId.MOBILE_PROTOCOLS_RESTORE,
            offsetMs = 51_000L,
            durationMs = 9_000L,
            effectDelayMs = 4_000L,
            actionTarget = "protocol_cpr",
            effectTarget = "protocol_cpr_warnings",
            title = "Offline Trauma Protocol & Sync",
            caption = "Opens cached Hemorrhage & Tourniquet steps while receiving iPhone's restore.",
            actionCaption = "Action · Opening offline Severe Hemorrhage & Tourniquet protocol.",
            effectCaption = "Result · Critical warnings visible & iPhone's CAMP-01 restore synced."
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
