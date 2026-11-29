package com.crisisconnection.android

/**
 * Canonical cross-platform synchronized 2:00 (120,000 ms) feature demo specification.
 * Byte-for-byte identical step IDs, offsets, durations, effect beat delays, and total duration to:
 *   - shared/demo-sequence.json
 *   - src/data/demoSequence.ts (Web PWA + Chrome Extension)
 *   - ios/Sources/DemoSequence.swift (iOS + macOS)
 */
enum class DemoStepId(val wireId: String) {
    RESET_BASELINE("reset_baseline"),
    LIVE_BED_UPDATE("live_bed_update"),
    FIELD_AI_SPECIFIC("field_ai_specific"),
    OFFLINE_BLACKOUT("offline_blackout"),
    OFFLINE_AI_SUPERLATIVE("offline_ai_superlative"),
    MESH_CHAT_SEND("mesh_chat_send"),
    CAMP_DESTROYED_REROUTE("camp_destroyed_reroute"),
    PROTOCOLS_CPR("protocols_cpr"),
    ONLINE_BROADCAST_COMMAND("online_broadcast_command"),
    MESH_CLEANUP_COMPLETE("mesh_cleanup_complete")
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
    const val TOTAL_DURATION_MS: Long = 120_000L // 2m 00s exact
    const val TICK_INTERVAL_MS: Long = 200L

    val steps: List<DemoStepSpec> = listOf(
        DemoStepSpec(
            id = DemoStepId.RESET_BASELINE,
            offsetMs = 0L,
            durationMs = 10_000L,
            effectDelayMs = 4_000L,
            actionTarget = "map_overview",
            effectTarget = "optimal_route",
            title = "Sector Meridian Overview",
            caption = "Clean Online baseline on Camps / Tactical Map with safest evacuation corridor active.",
            actionCaption = "Action · Restoring clean Online Sector Meridian baseline & live map.",
            effectCaption = "Result · Safest evacuation corridor & best active camp computed below."
        ),
        DemoStepSpec(
            id = DemoStepId.LIVE_BED_UPDATE,
            offsetMs = 10_000L,
            durationMs = 12_000L,
            effectDelayMs = 4_500L,
            actionTarget = "selected_camp_controls",
            effectTarget = "camps_list",
            title = "Live Bed Count & Sync",
            caption = "Updates open beds at CAMP-01 and syncs live across Cloud Firestore and BLE mesh.",
            actionCaption = "Action · Reducing CAMP-01 open beds by 2 using the live camp controls.",
            effectCaption = "Result · Updated CAMP-01 bed count synced across the fleet list & BLE mesh."
        ),
        DemoStepSpec(
            id = DemoStepId.FIELD_AI_SPECIFIC,
            offsetMs = 22_000L,
            durationMs = 14_000L,
            effectDelayMs = 5_000L,
            actionTarget = "field_ai_input",
            effectTarget = "field_ai_response",
            title = "Field AI: Direct Fact Lookup",
            caption = "Asks for exact trauma kits at CAMP-01 — returns a sharp 1-sentence answer without clutter.",
            actionCaption = "Action · Submitting direct Field AI query for CAMP-01 trauma kits.",
            effectCaption = "Result · Crisp 1-sentence answer with live AI source badge below."
        ),
        DemoStepSpec(
            id = DemoStepId.OFFLINE_BLACKOUT,
            offsetMs = 36_000L,
            durationMs = 10_000L,
            effectDelayMs = 4_000L,
            actionTarget = "offline_status",
            effectTarget = "offline_ai_engine",
            title = "Offline Blackout Mode",
            caption = "Switches to Offline mode — detaches cloud sync while keeping local AI and BLE mesh active.",
            actionCaption = "Action · Toggling Offline blackout mode to detach cloud sync.",
            effectCaption = "Result · App switches to Offline strict local AI & keeps BLE mesh active."
        ),
        DemoStepSpec(
            id = DemoStepId.OFFLINE_AI_SUPERLATIVE,
            offsetMs = 46_000L,
            durationMs = 14_000L,
            effectDelayMs = 5_000L,
            actionTarget = "field_ai_input",
            effectTarget = "field_ai_response",
            title = "Offline Field AI Reasoning",
            caption = "Answers comparative offline query: fewest open beds among non-destroyed camps.",
            actionCaption = "Action · Asking Offline Field AI for the non-destroyed camp with fewest beds.",
            effectCaption = "Result · On-device / offline reasoning identifies the camp with zero internet."
        ),
        DemoStepSpec(
            id = DemoStepId.MESH_CHAT_SEND,
            offsetMs = 60_000L,
            durationMs = 12_000L,
            effectDelayMs = 4_500L,
            actionTarget = "mesh_composer",
            effectTarget = "mesh_chat_feed",
            title = "Offline Nearby Mesh Chat",
            caption = "Sends an urgent nearby peer message over BLE mesh / BroadcastChannel with YOU badge.",
            actionCaption = "Action · Composing & sending an urgent nearby BLE mesh message.",
            effectCaption = "Result · Message appears in Nearby Mesh Chat labeled YOU with hop telemetry."
        ),
        DemoStepSpec(
            id = DemoStepId.CAMP_DESTROYED_REROUTE,
            offsetMs = 72_000L,
            durationMs = 14_000L,
            effectDelayMs = 5_000L,
            actionTarget = "camp_destroy_control",
            effectTarget = "optimal_route",
            title = "Camp Destroyed & Auto-Reroute",
            caption = "Marks CAMP-01 destroyed, relays emergency alert, and reroutes to safest backup camp.",
            actionCaption = "Action · Reporting CAMP-01 destroyed from the camp controls.",
            effectCaption = "Result · CAMP-01 marked inoperable and safest route auto-rerouted to backup camp."
        ),
        DemoStepSpec(
            id = DemoStepId.PROTOCOLS_CPR,
            offsetMs = 86_000L,
            durationMs = 10_000L,
            effectDelayMs = 4_000L,
            actionTarget = "protocol_cpr",
            effectTarget = "protocol_cpr_warnings",
            title = "Offline Medical Protocols",
            caption = "Opens cached Adult & Child CPR steps and critical warnings with zero internet required.",
            actionCaption = "Action · Opening offline cached Adult & Child CPR emergency protocol.",
            effectCaption = "Result · Full resuscitation steps and critical warnings visible offline."
        ),
        DemoStepSpec(
            id = DemoStepId.ONLINE_BROADCAST_COMMAND,
            offsetMs = 96_000L,
            durationMs = 14_000L,
            effectDelayMs = 5_000L,
            actionTarget = "broadcast_dispatch",
            effectTarget = "broadcast_history",
            title = "Reconnect & Base Camp Broadcast",
            caption = "Restores CAMP-01, reconnects Online, and showcases Base Camp Broadcast dispatch & relay.",
            actionCaption = "Action · Restoring CAMP-01, going Online, and dispatching Base Camp Broadcast.",
            effectCaption = "Result · Live Base Camp Broadcast card delivered & ready for BLE relay."
        ),
        DemoStepSpec(
            id = DemoStepId.MESH_CLEANUP_COMPLETE,
            offsetMs = 110_000L,
            durationMs = 10_000L,
            effectDelayMs = 4_500L,
            actionTarget = "mesh_cleanup_controls",
            effectTarget = "map_overview",
            title = "Mesh Cleanup & Demo Complete",
            caption = "Minimizes broadcasts, clears local mesh chat on device, and returns to Sector Meridian.",
            actionCaption = "Action · Minimizing Base Camp Broadcasts and clearing local mesh chat.",
            effectCaption = "Result · Returned to clean Sector Meridian overview — demo complete."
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
