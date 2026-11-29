import Foundation

/// Canonical cross-platform synchronized 2:00 (120,000 ms) feature demo specification.
/// Byte-for-byte identical step IDs, offsets, durations, effect beat delays, and total duration to:
///   - shared/demo-sequence.json
///   - src/data/demoSequence.ts (Web PWA + Chrome Extension)
///   - android/.../DemoSequence.kt (Android)
public enum DemoStepId: String, CaseIterable, Equatable, Hashable, Sendable {
    case resetBaseline = "reset_baseline"
    case liveBedUpdate = "live_bed_update"
    case fieldAiSpecific = "field_ai_specific"
    case offlineBlackout = "offline_blackout"
    case offlineAiSuperlative = "offline_ai_superlative"
    case meshChatSend = "mesh_chat_send"
    case campDestroyedReroute = "camp_destroyed_reroute"
    case protocolsCpr = "protocols_cpr"
    case onlineBroadcastCommand = "online_broadcast_command"
    case meshCleanupComplete = "mesh_cleanup_complete"
}

public enum DemoBeat: String, Equatable, Hashable, Sendable {
    case action
    case effect
}

public struct DemoStepSpec: Identifiable, Equatable, Hashable, Sendable {
    public let id: DemoStepId
    public let offsetMs: Int
    public let durationMs: Int
    public let effectDelayMs: Int
    public let actionTarget: String
    public let effectTarget: String
    public let title: String
    public let caption: String
    public let actionCaption: String
    public let effectCaption: String

    public init(
        id: DemoStepId,
        offsetMs: Int,
        durationMs: Int,
        effectDelayMs: Int,
        actionTarget: String,
        effectTarget: String,
        title: String,
        caption: String,
        actionCaption: String,
        effectCaption: String
    ) {
        self.id = id
        self.offsetMs = offsetMs
        self.durationMs = durationMs
        self.effectDelayMs = effectDelayMs
        self.actionTarget = actionTarget
        self.effectTarget = effectTarget
        self.title = title
        self.caption = caption
        self.actionCaption = actionCaption
        self.effectCaption = effectCaption
    }
}

public enum DemoSequence {
    public static let maxAllowedDurationMs: Int = 150_000 // 2m 30s max
    public static let totalDurationMs: Int = 120_000 // 2m 00s exact
    public static let tickIntervalMs: Int = 200

    public static let steps: [DemoStepSpec] = [
        DemoStepSpec(
            id: .resetBaseline,
            offsetMs: 0,
            durationMs: 10_000,
            effectDelayMs: 4_000,
            actionTarget: "map_overview",
            effectTarget: "optimal_route",
            title: "Sector Meridian Overview",
            caption: "Clean Online baseline on Camps / Tactical Map with safest evacuation corridor active.",
            actionCaption: "Action · Restoring clean Online Sector Meridian baseline & live map.",
            effectCaption: "Result · Safest evacuation corridor & best active camp computed below."
        ),
        DemoStepSpec(
            id: .liveBedUpdate,
            offsetMs: 10_000,
            durationMs: 12_000,
            effectDelayMs: 4_500,
            actionTarget: "selected_camp_controls",
            effectTarget: "camps_list",
            title: "Live Bed Count & Sync",
            caption: "Updates open beds at CAMP-01 and syncs live across Cloud Firestore and BLE mesh.",
            actionCaption: "Action · Reducing CAMP-01 open beds by 2 using the live camp controls.",
            effectCaption: "Result · Updated CAMP-01 bed count synced across the fleet list & BLE mesh."
        ),
        DemoStepSpec(
            id: .fieldAiSpecific,
            offsetMs: 22_000,
            durationMs: 14_000,
            effectDelayMs: 5_000,
            actionTarget: "field_ai_input",
            effectTarget: "field_ai_response",
            title: "Field AI: Direct Fact Lookup",
            caption: "Asks for exact trauma kits at CAMP-01 — returns a sharp 1-sentence answer without clutter.",
            actionCaption: "Action · Submitting direct Field AI query for CAMP-01 trauma kits.",
            effectCaption: "Result · Crisp 1-sentence answer with live AI source badge below."
        ),
        DemoStepSpec(
            id: .offlineBlackout,
            offsetMs: 36_000,
            durationMs: 10_000,
            effectDelayMs: 4_000,
            actionTarget: "offline_status",
            effectTarget: "offline_ai_engine",
            title: "Offline Blackout Mode",
            caption: "Switches to Offline mode — detaches cloud sync while keeping local AI and BLE mesh active.",
            actionCaption: "Action · Toggling Offline blackout mode to detach cloud sync.",
            effectCaption: "Result · App switches to Offline strict local AI & keeps BLE mesh active."
        ),
        DemoStepSpec(
            id: .offlineAiSuperlative,
            offsetMs: 46_000,
            durationMs: 14_000,
            effectDelayMs: 5_000,
            actionTarget: "field_ai_input",
            effectTarget: "field_ai_response",
            title: "Offline Field AI Reasoning",
            caption: "Answers comparative offline query: fewest open beds among non-destroyed camps.",
            actionCaption: "Action · Asking Offline Field AI for the non-destroyed camp with fewest beds.",
            effectCaption: "Result · On-device / offline reasoning identifies the camp with zero internet."
        ),
        DemoStepSpec(
            id: .meshChatSend,
            offsetMs: 60_000,
            durationMs: 12_000,
            effectDelayMs: 4_500,
            actionTarget: "mesh_composer",
            effectTarget: "mesh_chat_feed",
            title: "Offline Nearby Mesh Chat",
            caption: "Sends an urgent nearby peer message over BLE mesh / BroadcastChannel with YOU badge.",
            actionCaption: "Action · Composing & sending an urgent nearby BLE mesh message.",
            effectCaption: "Result · Message appears in Nearby Mesh Chat labeled YOU with hop telemetry."
        ),
        DemoStepSpec(
            id: .campDestroyedReroute,
            offsetMs: 72_000,
            durationMs: 14_000,
            effectDelayMs: 5_000,
            actionTarget: "camp_destroy_control",
            effectTarget: "optimal_route",
            title: "Camp Destroyed & Auto-Reroute",
            caption: "Marks CAMP-01 destroyed, relays emergency alert, and reroutes to safest backup camp.",
            actionCaption: "Action · Reporting CAMP-01 destroyed from the camp controls.",
            effectCaption: "Result · CAMP-01 marked inoperable and safest route auto-rerouted to backup camp."
        ),
        DemoStepSpec(
            id: .protocolsCpr,
            offsetMs: 86_000,
            durationMs: 10_000,
            effectDelayMs: 4_000,
            actionTarget: "protocol_cpr",
            effectTarget: "protocol_cpr_warnings",
            title: "Offline Medical Protocols",
            caption: "Opens cached Adult & Child CPR steps and critical warnings with zero internet required.",
            actionCaption: "Action · Opening offline cached Adult & Child CPR emergency protocol.",
            effectCaption: "Result · Full resuscitation steps and critical warnings visible offline."
        ),
        DemoStepSpec(
            id: .onlineBroadcastCommand,
            offsetMs: 96_000,
            durationMs: 14_000,
            effectDelayMs: 5_000,
            actionTarget: "broadcast_dispatch",
            effectTarget: "broadcast_history",
            title: "Reconnect & Base Camp Broadcast",
            caption: "Restores CAMP-01, reconnects Online, and showcases Base Camp Broadcast dispatch & relay.",
            actionCaption: "Action · Restoring CAMP-01, going Online, and dispatching Base Camp Broadcast.",
            effectCaption: "Result · Live Base Camp Broadcast card delivered & ready for BLE relay."
        ),
        DemoStepSpec(
            id: .meshCleanupComplete,
            offsetMs: 110_000,
            durationMs: 10_000,
            effectDelayMs: 4_500,
            actionTarget: "mesh_cleanup_controls",
            effectTarget: "map_overview",
            title: "Mesh Cleanup & Demo Complete",
            caption: "Minimizes broadcasts, clears local mesh chat on device, and returns to Sector Meridian.",
            actionCaption: "Action · Minimizing Base Camp Broadcasts and clearing local mesh chat.",
            effectCaption: "Result · Returned to clean Sector Meridian overview — demo complete."
        )
    ]

    public static func resolveStepIndex(elapsedMs: Int) -> Int {
        let clamped = max(0, min(totalDurationMs, elapsedMs))
        for i in stride(from: steps.count - 1, through: 0, by: -1) {
            if clamped >= steps[i].offsetMs {
                return i
            }
        }
        return 0
    }

    public static func resolveBeat(elapsedMs: Int, stepIndex: Int? = nil) -> DemoBeat {
        let idx = stepIndex ?? resolveStepIndex(elapsedMs: elapsedMs)
        let step = steps.indices.contains(idx) ? steps[idx] : steps[0]
        return elapsedMs >= step.offsetMs + step.effectDelayMs ? .effect : .action
    }

    public static func computeProgress(elapsedMs: Int) -> Double {
        guard totalDurationMs > 0 else { return 1.0 }
        return max(0.0, min(1.0, Double(elapsedMs) / Double(totalDurationMs)))
    }

    public static func formatClock(_ ms: Int) -> String {
        let totalSec = max(0, ms / 1000)
        let mins = totalSec / 60
        let secs = totalSec % 60
        return String(format: "%02d:%02d", mins, secs)
    }
}
