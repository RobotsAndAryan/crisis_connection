import Combine
import Foundation
import FirebaseCore
import FirebaseAILogic
@preconcurrency import FirebaseAuth
@preconcurrency import FirebaseFirestore
@preconcurrency import FirebaseRemoteConfig
#if canImport(FoundationModels)
import FoundationModels
#endif

public struct HybridFieldResponse: Sendable {
    public let text: String
    public let sourceLabel: String
    public let ranOnDevice: Bool
}

/// iOS and macOS Hybrid AI & Firestore Service bridging Apple's on-device `FoundationModels`
/// (iOS/macOS 26+) with Cloud Gemini via `FirebaseAILogic`, plus deterministic offline fallback
/// and live Firestore `aidCamps` synchronization when online.
@MainActor
public final class HybridAiService: ObservableObject {
    @Published public private(set) var appleFoundationModelsReady: Bool = false
    @Published public private(set) var firebaseConfigured: Bool = false
    @Published public private(set) var cloudModelName: String = "gemini-3.5-flash-lite"
    @Published public private(set) var dangerWeight: Double = 0.45

    private var campsListener: ListenerRegistration?

    private static func normalizeCloudModel(_ raw: String) -> String {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.isEmpty
            || trimmed == "gemini-2.5-flash"
            || trimmed == "gemini-2.5-flash-lite"
            || trimmed == "gemini-2.0-flash"
            || trimmed == "gemini-1.5-flash" {
            return "gemini-3.5-flash-lite"
        }
        return trimmed
    }

    public init() {
        firebaseConfigured = CrisisConnectionBootstrap.isConfigured
        refreshOnDeviceAvailability()
    }

    public func refreshOnDeviceAvailability() {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *) {
            appleFoundationModelsReady = FoundationModels.SystemLanguageModel.default.isAvailable
        } else {
            appleFoundationModelsReady = false
        }
        #else
        appleFoundationModelsReady = false
        #endif
        firebaseConfigured = CrisisConnectionBootstrap.isConfigured
    }

    private func ensureAuthenticated() async -> Bool {
        guard CrisisConnectionBootstrap.isConfigured else { return false }
        if Auth.auth().currentUser != nil { return true }
        do {
            _ = try await Auth.auth().signInAnonymously()
            return Auth.auth().currentUser != nil
        } catch {
            return false
        }
    }

    public func bootstrapFirebaseConfig() async {
        firebaseConfigured = CrisisConnectionBootstrap.isConfigured
        guard firebaseConfigured else { return }

        _ = await ensureAuthenticated()

        // Fetch Remote Config asynchronously so live Firestore sync starts immediately without blocking.
        Task { [weak self] in
            guard let self else { return }
            do {
                let remoteConfig = RemoteConfig.remoteConfig()
                remoteConfig.setDefaults([
                    "cloud_model_name": "gemini-3.5-flash-lite" as NSObject,
                    "danger_weight": 0.45 as NSObject,
                    "mesh_base_cycle_sec": 15 as NSObject
                ])
                _ = try await remoteConfig.fetchAndActivate()
                let configuredModel = remoteConfig.configValue(forKey: "cloud_model_name").stringValue
                if !configuredModel.isEmpty {
                    self.cloudModelName = Self.normalizeCloudModel(configuredModel)
                }
                let configuredWeight = remoteConfig.configValue(forKey: "danger_weight").numberValue.doubleValue
                if configuredWeight >= 0.1 && configuredWeight <= 1.5 {
                    self.dangerWeight = configuredWeight
                }
            } catch {
                // Offline or sandbox: keep resilient local defaults
            }
        }
    }

    /// Starts observing live Firestore `aidCamps` updates when online.
    public func startObservingCamps(
        seedCamps: [AidCampRecord],
        onUpdate: @escaping @Sendable @MainActor ([AidCampRecord]) -> Void
    ) {
        stopObservingCamps()
        guard CrisisConnectionBootstrap.isConfigured else { return }
        campsListener = Firestore.firestore().collection("aidCamps").addSnapshotListener { snapshot, error in
            guard error == nil, let docs = snapshot?.documents, !docs.isEmpty else { return }
            let byId = Dictionary(uniqueKeysWithValues: docs.map { ($0.documentID, $0.data()) })
            let merged = seedCamps.map { base -> AidCampRecord in
                guard let data = byId[base.id] else { return base }
                var copy = base
                if let status = data["status"] as? String { copy.status = status }
                if let beds = data["availableBeds"] as? Int { copy.availableBeds = beds }
                if let safety = data["safetyLevel"] as? Int { copy.safetyLevel = safety }
                if let unc = data["uncertaintyScore"] as? Int { copy.uncertaintyScore = unc }
                if let ver = data["version"] as? Int { copy.version = ver }
                return copy
            }
            Task { @MainActor in
                onUpdate(merged)
            }
        }
    }

    /// Detaches live Firestore listener (called when entering Offline mode or disappearing).
    public func stopObservingCamps() {
        campsListener?.remove()
        campsListener = nil
    }

    public func askFieldAssistant(
        query: String,
        camps: [AidCampRecord],
        offlineStrict: Bool
    ) async -> HybridFieldResponse {
        let ranked = SafePathRouter.rankOperationalCamps(
            workerX: 450,
            workerY: 265,
            camps: camps,
            dangerWeight: dangerWeight
        )
        let campContext = ranked.map { r in
            "- [\(r.camp.code)] \(r.camp.name): Status=\(r.camp.status), Beds=\(r.camp.availableBeds)/\(r.camp.totalBeds), Safety=\(r.camp.safetyLevel)/10, Dist=\(r.distanceKm)km"
        }.joined(separator: "\n")

        let instructions = """
        YOU ARE CRISIS CONNECTION APPLE FIELD AI.
        Answer concisely using the local aid camp database below. Prioritize human safety and CPR/triage accuracy.
        LOCAL CAMPS (sorted safest first):
        \(campContext)
        """

        // 1. Prefer Apple On-Device Foundation Models on iOS/macOS 26+
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *), FoundationModels.SystemLanguageModel.default.isAvailable {
            do {
                let localSession = FoundationModels.LanguageModelSession(
                    model: FoundationModels.SystemLanguageModel.default,
                    instructions: instructions
                )
                let response = try await localSession.respond(to: query)
                return HybridFieldResponse(
                    text: response.content,
                    sourceLabel: "On-device",
                    ranOnDevice: true
                )
            } catch {
                // Fall through to cloud or local deterministic engine
            }
        }
        #endif

        // 2. Cloud Gemini fallback via Firebase AI Logic (works across iOS 18+ and macOS 15+)
        if !offlineStrict && CrisisConnectionBootstrap.isConfigured {
            do {
                let ai = FirebaseAI.firebaseAI(backend: .googleAI())
                let model = ai.generativeModel(
                    modelName: cloudModelName,
                    systemInstruction: ModelContent(role: "system", parts: instructions)
                )
                let response = try await model.generateContent(query)
                if let text = response.text, !text.isEmpty {
                    return HybridFieldResponse(
                        text: text,
                        sourceLabel: "Cloud",
                        ranOnDevice: false
                    )
                }
            } catch {
                // Fall through to deterministic local fallback
            }
        }

        // 3. Deterministic offline fallback engine
        return HybridFieldResponse(
            text: buildLocalFallback(query: query, ranked: ranked, camps: camps),
            sourceLabel: "Offline cache",
            ranOnDevice: true
        )
    }

    private func buildLocalFallback(
        query: String,
        ranked: [RankedCampRoute],
        camps: [AidCampRecord]
    ) -> String {
        let lower = query.lowercased()
        if let proto = CrisisSeedData.protocols.first(where: { p in
            p.keywords.contains(where: { lower.contains($0) }) || lower.contains(p.category.lowercased())
        }) {
            let steps = proto.steps.enumerated().map { "\($0.offset + 1). \($0.element)" }.joined(separator: "\n")
            let nearest = ranked.first.map { r in
                "\n\nNearest safe evacuation camp: \(r.camp.name) (\(r.camp.code)), \(r.camp.availableBeds) open beds, safety \(r.camp.safetyLevel)/10, \(r.distanceKm) km (~\(r.etaMinutes) min)."
            } ?? ""
            return "\(proto.title)\n\(proto.summary)\n\n\(steps)\n\nWarnings: \(proto.warnings.joined(separator: " · "))\(nearest)"
        }

        guard let best = ranked.first else {
            return "No operational aid camps with available beds remain in the local cache."
        }

        let destroyed = camps.filter { $0.status == "DESTROYED" }
        let excluded = destroyed.isEmpty
            ? ""
            : "\nExcluded destroyed camps: \(destroyed.map(\.name).joined(separator: ", "))"

        return """
        Recommended safest camp: \(best.camp.name) (\(best.camp.code))
        Distance: \(best.distanceKm) km (~\(best.etaMinutes) min)
        Availability: \(best.camp.availableBeds)/\(best.camp.totalBeds) open beds · Safety \(best.camp.safetyLevel)/10\(excluded)
        """
    }

    private func campDocumentDictionary(_ camp: AidCampRecord, nowIso: String, updatedBy: String) -> [String: Any] {
        [
            "id": camp.id,
            "code": camp.code,
            "name": camp.name,
            "sector": camp.sector,
            "coords": ["x": camp.x, "y": camp.y],
            "status": camp.status,
            "availableBeds": camp.availableBeds,
            "totalBeds": camp.totalBeds,
            "safetyLevel": camp.safetyLevel,
            "dangerLevel": max(1, min(10, 11 - camp.safetyLevel)),
            "uncertaintyScore": camp.uncertaintyScore,
            "lastUpdated": nowIso,
            "lastUpdatedBy": updatedBy,
            "version": camp.version,
            "isMainBase": camp.isMainBase
        ]
    }

    public func broadcastCampDestroyed(_ camp: AidCampRecord) async {
        guard await ensureAuthenticated() else { return }
        let firestore = Firestore.firestore()
        let nowIso = ISO8601DateFormatter().string(from: Date())

        var destroyed = camp
        destroyed.status = "DESTROYED"
        destroyed.availableBeds = 0
        destroyed.safetyLevel = 1
        destroyed.uncertaintyScore = 15
        destroyed.version += 3

        let campPayload = campDocumentDictionary(destroyed, nowIso: nowIso, updatedBy: "iOS Field Unit")
        firestore.collection("aidCamps").document(camp.id).setData(campPayload, merge: true) { _ in }

        let alertId = "alert-ios-\(Int(Date().timeIntervalSince1970))-\(UUID().uuidString.prefix(6))"
        let alertPayload: [String: Any] = [
            "id": alertId,
            "severity": "CRITICAL",
            "title": "Camp destroyed: \(camp.name) (\(camp.code))",
            "message": "Reported destroyed via iOS field handset. Evacuation routes recalculated.",
            "campId": camp.id,
            "timestamp": nowIso,
            "source": "iOS Field Unit",
            "acknowledged": false,
            "propagatedViaMesh": true
        ]
        firestore.collection("emergencyAlerts").document(alertId).setData(alertPayload) { _ in }
    }

    public func restoreCamp(_ camp: AidCampRecord) async {
        guard await ensureAuthenticated() else { return }
        let firestore = Firestore.firestore()
        let nowIso = ISO8601DateFormatter().string(from: Date())
        var restored = camp
        restored.version += 4
        let payload = campDocumentDictionary(restored, nowIso: nowIso, updatedBy: "iOS Field Unit (Undo)")
        firestore.collection("aidCamps").document(camp.id).setData(payload, merge: true) { _ in }
    }

    public func updateCampBeds(_ camp: AidCampRecord, newBeds: Int) async {
        guard await ensureAuthenticated() else { return }
        let firestore = Firestore.firestore()
        let nowIso = ISO8601DateFormatter().string(from: Date())
        let clamped = max(0, min(camp.totalBeds, newBeds))
        let nextStatus = clamped <= 4 ? "OVERCROWDED" : "ACTIVE"

        var updated = camp
        updated.availableBeds = clamped
        if camp.status != "DESTROYED" {
            updated.status = nextStatus
        }
        updated.version += 1

        let payload = campDocumentDictionary(updated, nowIso: nowIso, updatedBy: "iOS Field Unit")
        firestore.collection("aidCamps").document(camp.id).setData(payload, merge: true) { _ in }

        let reportId = "rep-ios-\(Int(Date().timeIntervalSince1970))-\(UUID().uuidString.prefix(5))"
        let reportPayload: [String: Any] = [
            "id": reportId,
            "campId": camp.id,
            "campName": camp.name,
            "workerId": "ios-handset",
            "workerName": "iOS Field Unit",
            "timestamp": nowIso,
            "reportedBeds": clamped,
            "reportedSafety": camp.safetyLevel,
            "reportedStatus": updated.status,
            "notes": "Updated open beds to \(clamped)/\(camp.totalBeds) from iOS handset.",
            "source": "FIELD_WORKER",
            "syncedToCloud": true,
            "resolved": false
        ]
        firestore.collection("fieldReports").document(reportId).setData(reportPayload) { _ in }
    }
}
