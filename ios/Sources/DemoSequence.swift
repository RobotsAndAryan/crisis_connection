import Foundation

/// Canonical synchronized 1:00 (60,000 ms) Mobile Field Responder demo specification.
/// Byte-for-byte identical step IDs, offsets, durations, effect beat delays, and scroll targets to:
///   - shared/demo-sequence.json (mobileSteps)
///   - android/.../DemoSequence.kt (Android)
public enum DemoStepId: String, CaseIterable, Equatable, Hashable, Sendable {
    case mobileLiveBeds = "mobile_live_beds"
    case mobileFirebaseAiOnline = "mobile_firebase_ai_online"
    case mobileOfflineHybridAi = "mobile_offline_hybrid_ai"
    case mobileBleMeshChat = "mobile_ble_mesh_chat"
    case mobileDestroyReroute = "mobile_destroy_reroute"
    case mobileProtocolsRestore = "mobile_protocols_restore"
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
    public static let totalDurationMs: Int = 60_000 // 1m 00s exact (paired with 1:00 Web demo)
    public static let tickIntervalMs: Int = 200

    public static let steps: [DemoStepSpec] = [
        DemoStepSpec(
            id: .mobileLiveBeds,
            offsetMs: 0,
            durationMs: 9_000,
            effectDelayMs: 4_000,
            actionTarget: "selected_camp_controls",
            effectTarget: "camps_list",
            title: "Live Field Bed Intake & Sync",
            caption: "Resets Sector Meridian baseline and updates CAMP-01 beds (-2) across Firestore and BLE mesh.",
            actionCaption: "Action · Updating CAMP-01 open beds (-2) from field controls.",
            effectCaption: "Result · Live bed count synced across fleet list, Firestore & BLE mesh."
        ),
        DemoStepSpec(
            id: .mobileFirebaseAiOnline,
            offsetMs: 9_000,
            durationMs: 10_000,
            effectDelayMs: 3_500,
            actionTarget: "field_ai_input",
            effectTarget: "field_ai_response",
            title: "Firebase AI Logic: Field Triage",
            caption: "Queries Firebase AI Logic hybrid triage for exact CAMP-01 trauma kits.",
            actionCaption: "Action · Querying Firebase AI Logic for exact CAMP-01 trauma kits.",
            effectCaption: "Result · Crisp 1-sentence grounded answer with live AI source badge."
        ),
        DemoStepSpec(
            id: .mobileOfflineHybridAi,
            offsetMs: 19_000,
            durationMs: 11_000,
            effectDelayMs: 4_000,
            actionTarget: "field_ai_input",
            effectTarget: "field_ai_response",
            title: "Offline Blackout & On-Device AI",
            caption: "Switches Offline and answers a comparative bed query using on-device / offline hybrid AI.",
            actionCaption: "Action · Switching to Offline blackout mode & asking comparative query.",
            effectCaption: "Result · Local on-device / offline AI answers with zero internet."
        ),
        DemoStepSpec(
            id: .mobileBleMeshChat,
            offsetMs: 30_000,
            durationMs: 10_000,
            effectDelayMs: 4_000,
            actionTarget: "mesh_composer",
            effectTarget: "mesh_chat_feed",
            title: "Offline Peer-to-Peer BLE Mesh",
            caption: "Sends an urgent nearby responder update directly between phones over BLE mesh.",
            actionCaption: "Action · Sending urgent BLE mesh message while completely offline.",
            effectCaption: "Result · Delivered to nearby phones with YOU badge & 3-hop relay."
        ),
        DemoStepSpec(
            id: .mobileDestroyReroute,
            offsetMs: 40_000,
            durationMs: 11_000,
            effectDelayMs: 4_000,
            actionTarget: "camp_destroy_control",
            effectTarget: "optimal_route",
            title: "Camp Destroyed & Auto-Reroute",
            caption: "Marks CAMP-01 destroyed, relays BLE emergency alert, and reroutes to safest backup camp.",
            actionCaption: "Action · Reporting CAMP-01 destroyed from mobile field controls.",
            effectCaption: "Result · CAMP-01 closed & safest corridor auto-rerouted to backup camp."
        ),
        DemoStepSpec(
            id: .mobileProtocolsRestore,
            offsetMs: 51_000,
            durationMs: 9_000,
            effectDelayMs: 4_000,
            actionTarget: "protocol_cpr",
            effectTarget: "protocol_cpr_warnings",
            title: "Offline CPR Protocol & Restore",
            caption: "Opens offline Adult & Child CPR steps + warnings and cleanly restores CAMP-01.",
            actionCaption: "Action · Opening offline cached Adult & Child CPR emergency protocol.",
            effectCaption: "Result · Critical CPR warnings shown & CAMP-01 restored cleanly."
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
