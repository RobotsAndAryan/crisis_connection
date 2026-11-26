import Foundation
import FirebaseCore
import FirebaseAILogic
import FirebaseAuth
import FirebaseFirestore
import FirebaseRemoteConfig
#if canImport(FoundationModels)
import FoundationModels
#endif

public struct HybridFieldResponse: Sendable {
    public let text: String
    public let modelVersion: String
    public let ranOnDevice: Bool
    public let usedLocalFallback: Bool
    public let latencyMs: Int
}

/// iOS and macOS Hybrid AI Service bridging Apple's on-device `FoundationModels`
/// (`SystemLanguageModel.default`) with Cloud Gemini via `FirebaseAILogic` (`geminiLanguageModel`)
/// over the unified `LanguageModelSession` API, with deterministic offline sandbox fallback.
@MainActor
public final class HybridAiService: ObservableObject {
    @Published public private(set) var appleFoundationModelsReady: Bool = false
    @Published public private(set) var firebaseConfigured: Bool = false
    @Published public private(set) var cloudModelName: String = "gemini-2.5-flash"
    @Published public private(set) var dangerWeight: Double = 0.45

    public init() {
        firebaseConfigured = FirebaseApp.app() != nil
        refreshOnDeviceAvailability()
    }

    public func refreshOnDeviceAvailability() {
        #if canImport(FoundationModels)
        appleFoundationModelsReady = SystemLanguageModel.default.isAvailable
        #else
        appleFoundationModelsReady = false
        #endif
        firebaseConfigured = FirebaseApp.app() != nil
    }

    public func bootstrapFirebaseConfig() async {
        firebaseConfigured = FirebaseApp.app() != nil
        guard firebaseConfigured else { return }

        do {
            if Auth.auth().currentUser == nil {
                _ = try await Auth.auth().signInAnonymously()
            }
            let remoteConfig = RemoteConfig.remoteConfig()
            remoteConfig.setDefaults([
                "cloud_model_name": "gemini-2.5-flash" as NSObject,
                "danger_weight": 0.45 as NSObject,
                "mesh_base_cycle_sec": 15 as NSObject
            ])
            _ = try await remoteConfig.fetchAndActivate()
            let configuredModel = remoteConfig.configValue(forKey: "cloud_model_name").stringValue
            if !configuredModel.isEmpty {
                cloudModelName = configuredModel
            }
            let configuredWeight = remoteConfig.configValue(forKey: "danger_weight").numberValue.doubleValue
            if configuredWeight >= 0.1 && configuredWeight <= 1.5 {
                dangerWeight = configuredWeight
            }
        } catch {
            // Offline or sandbox: keep resilient local defaults
        }
    }

    public func askFieldAssistant(
        query: String,
        camps: [AidCampRecord],
        offlineStrict: Bool
    ) async -> HybridFieldResponse {
        let start = Date()
        let ranked = SafePathRouter.rankOperationalCamps(
            workerX: 450,
            workerY: 265,
            camps: camps,
            dangerWeight: dangerWeight
        )
        let campContext = ranked.map { r in
            "- [\(r.camp.code)] \(r.camp.name): Status=\(r.camp.status), Beds=\(r.camp.availableBeds)/\(r.camp.totalBeds), Safety=\(r.camp.safetyLevel)/10, Dist=\(r.distanceKm)km, Score=\(r.weightedScore)"
        }.joined(separator: "\n")

        let instructions = """
        YOU ARE CRISIS CONNECTION APPLE FIELD AI.
        Answer concisely using the downloaded aid camp database below. Prioritize human safety and CPR/triage accuracy.
        LOCAL CAMPS (sorted by distance x danger):
        \(campContext)
        """

        #if canImport(FoundationModels)
        if SystemLanguageModel.default.isAvailable {
            do {
                let localSession = LanguageModelSession(
                    model: SystemLanguageModel.default,
                    instructions: instructions
                )
                let response = try await localSession.respond(to: query)
                let elapsed = Int(Date().timeIntervalSince(start) * 1000)
                return HybridFieldResponse(
                    text: response.content,
                    modelVersion: "Apple Foundation Models",
                    ranOnDevice: true,
                    usedLocalFallback: false,
                    latencyMs: elapsed
                )
            } catch {
                // Fall through to cloud or local deterministic engine
            }
        }

        if !offlineStrict && FirebaseApp.app() != nil {
            do {
                let ai = FirebaseAI.firebaseAI(backend: .googleAI())
                let geminiModel = ai.geminiLanguageModel(name: cloudModelName)
                let cloudSession = LanguageModelSession(
                    model: geminiModel,
                    instructions: instructions
                )
                let response = try await cloudSession.respond(to: query)
                let elapsed = Int(Date().timeIntervalSince(start) * 1000)
                return HybridFieldResponse(
                    text: response.content,
                    modelVersion: cloudModelName,
                    ranOnDevice: false,
                    usedLocalFallback: false,
                    latencyMs: elapsed
                )
            } catch {
                // Fall through to deterministic local fallback
            }
        }
        #endif

        let elapsed = Int(Date().timeIntervalSince(start) * 1000)
        return HybridFieldResponse(
            text: buildLocalFallback(query: query, ranked: ranked, camps: camps),
            modelVersion: "Offline Sandbox Engine",
            ranOnDevice: true,
            usedLocalFallback: true,
            latencyMs: elapsed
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
            return "\(proto.title) (\(proto.severity))\n\(proto.summary)\n\n\(steps)\n\nWarnings: \(proto.warnings.joined(separator: " · "))\(nearest)"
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
        Availability: \(best.camp.availableBeds)/\(best.camp.totalBeds) open beds · Safety \(best.camp.safetyLevel)/10 · Uncertainty \(best.camp.uncertaintyScore)%
        Weighted route cost: \(best.weightedScore)\(excluded)
        """
    }

    public func broadcastCampDestroyed(_ camp: AidCampRecord) {
        guard FirebaseApp.app() != nil else { return }
        let firestore = Firestore.firestore()
        let nowIso = ISO8601DateFormatter().string(from: Date())
        firestore.collection("aidCamps").document(camp.id).setData([
            "status": "DESTROYED",
            "availableBeds": 0,
            "safetyLevel": 1,
            "lastUpdated": nowIso
        ], merge: true)

        firestore.collection("emergencyAlerts")
            .document("alert-ios-\(Int(Date().timeIntervalSince1970))")
            .setData([
                "severity": "CRITICAL",
                "title": "Camp destroyed: \(camp.name) (\(camp.code))",
                "message": "Reported destroyed via iOS field handset. All nearby routes recalculated.",
                "campId": camp.id,
                "timestamp": nowIso,
                "source": "iOS Field Unit",
                "acknowledged": false,
                "propagatedViaMesh": true
            ])
    }
}
