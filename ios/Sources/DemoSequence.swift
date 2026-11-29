import Foundation

/// Canonical cross-platform synchronized 2:00 (120,000 ms) feature demo specification.
/// Byte-for-byte identical step IDs, offsets, durations, and total duration to:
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

public struct DemoStepSpec: Identifiable, Equatable, Hashable, Sendable {
    public let id: DemoStepId
    public let offsetMs: Int
    public let durationMs: Int
    public let title: String
    public let caption: String

    public init(
        id: DemoStepId,
        offsetMs: Int,
        durationMs: Int,
        title: String,
        caption: String
    ) {
        self.id = id
        self.offsetMs = offsetMs
        self.durationMs = durationMs
        self.title = title
        self.caption = caption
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
            title: "Sector Meridian Overview",
            caption: "Clean Online baseline on Camps / Tactical Map with safest evacuation corridor active."
        ),
        DemoStepSpec(
            id: .liveBedUpdate,
            offsetMs: 10_000,
            durationMs: 12_000,
            title: "Live Bed Count & Sync",
            caption: "Updates open beds at CAMP-01 and syncs live across Cloud Firestore and BLE mesh."
        ),
        DemoStepSpec(
            id: .fieldAiSpecific,
            offsetMs: 22_000,
            durationMs: 14_000,
            title: "Field AI: Direct Fact Lookup",
            caption: "Asks for exact trauma kits at CAMP-01 — returns a sharp 1-sentence answer without clutter."
        ),
        DemoStepSpec(
            id: .offlineBlackout,
            offsetMs: 36_000,
            durationMs: 10_000,
            title: "Offline Blackout Mode",
            caption: "Switches to Offline mode — detaches cloud sync while keeping local AI and BLE mesh active."
        ),
        DemoStepSpec(
            id: .offlineAiSuperlative,
            offsetMs: 46_000,
            durationMs: 14_000,
            title: "Offline Field AI Reasoning",
            caption: "Answers comparative offline query: fewest open beds among non-destroyed camps."
        ),
        DemoStepSpec(
            id: .meshChatSend,
            offsetMs: 60_000,
            durationMs: 12_000,
            title: "Offline Nearby Mesh Chat",
            caption: "Sends an urgent nearby peer message over BLE mesh / BroadcastChannel with YOU badge."
        ),
        DemoStepSpec(
            id: .campDestroyedReroute,
            offsetMs: 72_000,
            durationMs: 14_000,
            title: "Camp Destroyed & Auto-Reroute",
            caption: "Marks CAMP-01 destroyed, relays emergency alert, and reroutes to safest backup camp."
        ),
        DemoStepSpec(
            id: .protocolsCpr,
            offsetMs: 86_000,
            durationMs: 10_000,
            title: "Offline Medical Protocols",
            caption: "Opens cached Adult & Child CPR steps and critical warnings with zero internet required."
        ),
        DemoStepSpec(
            id: .onlineBroadcastCommand,
            offsetMs: 96_000,
            durationMs: 14_000,
            title: "Reconnect & Base Camp Broadcast",
            caption: "Restores CAMP-01, reconnects Online, and showcases Base Camp Broadcast dispatch & relay."
        ),
        DemoStepSpec(
            id: .meshCleanupComplete,
            offsetMs: 110_000,
            durationMs: 10_000,
            title: "Mesh Cleanup & Demo Complete",
            caption: "Minimizes broadcasts, clears local mesh chat on device, and returns to Sector Meridian."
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
