package com.crisisconnection.android

/**
 * Canonical cross-platform synchronized 2:00 (120,000 ms) feature demo specification.
 * Byte-for-byte identical step IDs, offsets, durations, and total duration to:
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

data class DemoStepSpec(
    val id: DemoStepId,
    val offsetMs: Long,
    val durationMs: Long,
    val title: String,
    val caption: String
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
            title = "Sector Meridian Overview",
            caption = "Clean Online baseline on Camps / Tactical Map with safest evacuation corridor active."
        ),
        DemoStepSpec(
            id = DemoStepId.LIVE_BED_UPDATE,
            offsetMs = 10_000L,
            durationMs = 12_000L,
            title = "Live Bed Count & Sync",
            caption = "Updates open beds at CAMP-01 and syncs live across Cloud Firestore and BLE mesh."
        ),
        DemoStepSpec(
            id = DemoStepId.FIELD_AI_SPECIFIC,
            offsetMs = 22_000L,
            durationMs = 14_000L,
            title = "Field AI: Direct Fact Lookup",
            caption = "Asks for exact trauma kits at CAMP-01 — returns a sharp 1-sentence answer without clutter."
        ),
        DemoStepSpec(
            id = DemoStepId.OFFLINE_BLACKOUT,
            offsetMs = 36_000L,
            durationMs = 10_000L,
            title = "Offline Blackout Mode",
            caption = "Switches to Offline mode — detaches cloud sync while keeping local AI and BLE mesh active."
        ),
        DemoStepSpec(
            id = DemoStepId.OFFLINE_AI_SUPERLATIVE,
            offsetMs = 46_000L,
            durationMs = 14_000L,
            title = "Offline Field AI Reasoning",
            caption = "Answers comparative offline query: fewest open beds among non-destroyed camps."
        ),
        DemoStepSpec(
            id = DemoStepId.MESH_CHAT_SEND,
            offsetMs = 60_000L,
            durationMs = 12_000L,
            title = "Offline Nearby Mesh Chat",
            caption = "Sends an urgent nearby peer message over BLE mesh / BroadcastChannel with YOU badge."
        ),
        DemoStepSpec(
            id = DemoStepId.CAMP_DESTROYED_REROUTE,
            offsetMs = 72_000L,
            durationMs = 14_000L,
            title = "Camp Destroyed & Auto-Reroute",
            caption = "Marks CAMP-01 destroyed, relays emergency alert, and reroutes to safest backup camp."
        ),
        DemoStepSpec(
            id = DemoStepId.PROTOCOLS_CPR,
            offsetMs = 86_000L,
            durationMs = 10_000L,
            title = "Offline Medical Protocols",
            caption = "Opens cached Adult & Child CPR steps and critical warnings with zero internet required."
        ),
        DemoStepSpec(
            id = DemoStepId.ONLINE_BROADCAST_COMMAND,
            offsetMs = 96_000L,
            durationMs = 14_000L,
            title = "Reconnect & Base Camp Broadcast",
            caption = "Restores CAMP-01, reconnects Online, and showcases Base Camp Broadcast dispatch & relay."
        ),
        DemoStepSpec(
            id = DemoStepId.MESH_CLEANUP_COMPLETE,
            offsetMs = 110_000L,
            durationMs = 10_000L,
            title = "Mesh Cleanup & Demo Complete",
            caption = "Minimizes broadcasts, clears local mesh chat on device, and returns to Sector Meridian."
        )
    )

    fun resolveStepIndex(elapsedMs: Long): Int {
        val clamped = elapsedMs.coerceIn(0L, TOTAL_DURATION_MS)
        for (i in steps.indices.reversed()) {
            if (clamped >= steps[i].offsetMs) return i
        }
        return 0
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
