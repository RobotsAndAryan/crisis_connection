import Combine
import CoreFoundation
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

public enum CloudSyncStatus: Equatable, Sendable {
    case unconfigured(String)
    case offline
    case connecting
    case synced
    case error(String)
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
    @Published public private(set) var syncStatus: CloudSyncStatus = .connecting
    @Published public private(set) var lastSyncedAt: Date?
    @Published public private(set) var lastRemoteUpdatedIso: String?

    private var campsListener: ListenerRegistration?
    private var observeGeneration: Int = 0
    private var didStartRemoteConfigFetch: Bool = false
    private var activeAuthTask: Task<Bool, Never>?
    private var lastDestroyedAlertIdByCamp: [String: String] = [:]
    private var cancelledDestroyAlertIds: Set<String> = []
    private var campWriteSequenceByCamp: [String: Int] = [:]

    private func nextCampWriteSequence(for campId: String) -> Int {
        let next = (campWriteSequenceByCamp[campId] ?? 0) + 1
        campWriteSequenceByCamp[campId] = next
        return next
    }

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
        CrisisConnectionBootstrap.configure()
        firebaseConfigured = CrisisConnectionBootstrap.isConfigured
        if !firebaseConfigured {
            syncStatus = .unconfigured(
                CrisisConnectionBootstrap.configurationIssue
                    ?? "Local only · add GoogleService-Info.plist"
            )
        }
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
        CrisisConnectionBootstrap.configure()
        firebaseConfigured = CrisisConnectionBootstrap.isConfigured
        guard firebaseConfigured else {
            syncStatus = .unconfigured(
                CrisisConnectionBootstrap.configurationIssue
                    ?? "Local only · add GoogleService-Info.plist"
            )
            return false
        }
        if Auth.auth().currentUser != nil { return true }
        if let inFlight = activeAuthTask {
            return await inFlight.value
        }

        let task = Task<Bool, Never> { @MainActor [weak self] in
            guard let self else { return false }
            defer { self.activeAuthTask = nil }
            do {
                _ = try await Auth.auth().signInAnonymously()
                if Auth.auth().currentUser != nil {
                    return true
                }
                self.syncStatus = .error("Anonymous sign-in returned no user session.")
                return false
            } catch {
                self.syncStatus = .error("Auth failed: \(error.localizedDescription)")
                return false
            }
        }
        activeAuthTask = task
        return await task.value
    }

    public func bootstrapFirebaseConfig() async {
        CrisisConnectionBootstrap.configure()
        firebaseConfigured = CrisisConnectionBootstrap.isConfigured
        guard firebaseConfigured else {
            syncStatus = .unconfigured(
                CrisisConnectionBootstrap.configurationIssue
                    ?? "Local only · add GoogleService-Info.plist"
            )
            return
        }

        if case .unconfigured = syncStatus {
            syncStatus = .connecting
        }

        _ = await ensureAuthenticated()

        guard !didStartRemoteConfigFetch else { return }
        didStartRemoteConfigFetch = true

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

    /// Starts observing live Firestore `aidCamps` updates once anonymous authentication succeeds.
    public func startObservingCamps(
        seedCamps: [AidCampRecord],
        onUpdate: @escaping @Sendable @MainActor ([AidCampRecord]) -> Void
    ) async {
        stopObservingCamps(reasonOffline: false)
        let generation = observeGeneration

        guard await ensureAuthenticated() else { return }
        guard generation == observeGeneration else { return }

        if case .synced = syncStatus {
            // Preserve synced badge across seamless re-attach
        } else {
            syncStatus = .connecting
        }

        campsListener = Firestore.firestore()
            .collection("aidCamps")
            .addSnapshotListener(includeMetadataChanges: true) { [weak self] snapshot, error in
            if let error {
                let message = error.localizedDescription
                Task { @MainActor [weak self] in
                    guard let self, self.observeGeneration == generation else { return }
                    self.syncStatus = .error(message)
                }
                return
            }

            guard let snapshot else { return }
            let docs = snapshot.documents
            let isFromCache = snapshot.metadata.isFromCache
            let hasDocs = !docs.isEmpty
            let mergedResult: (camps: [AidCampRecord], latestUpdatedIso: String?)?
            if hasDocs {
                let byId = Dictionary(uniqueKeysWithValues: docs.map { ($0.documentID, $0.data()) })
                mergedResult = Self.mergeCloudCamps(seedCamps: seedCamps, remoteById: byId)
            } else {
                mergedResult = nil
            }

            Task { @MainActor [weak self] in
                guard let self, self.observeGeneration == generation else { return }
                if let mergedResult {
                    onUpdate(mergedResult.camps)
                    if let iso = mergedResult.latestUpdatedIso {
                        self.lastRemoteUpdatedIso = iso
                    }
                }
                if !isFromCache {
                    self.syncStatus = .synced
                    self.lastSyncedAt = Date()
                } else if case .synced = self.syncStatus {
                    self.syncStatus = .connecting
                }
            }
        }
    }

    /// Detaches live Firestore listener (called when entering Offline mode or disappearing).
    public func stopObservingCamps(reasonOffline: Bool = false) {
        observeGeneration += 1
        campsListener?.remove()
        campsListener = nil
        if reasonOffline {
            syncStatus = .offline
        }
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

        // 2. Cloud Gemini fallback via Firebase AI Logic on App-Check-isolated "crisis-ai" app
        if !offlineStrict && CrisisConnectionBootstrap.isConfigured {
            do {
                let ai = FirebaseAI.firebaseAI(app: CrisisConnectionBootstrap.aiApp, backend: .googleAI())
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

    // MARK: - Pure Cross-Platform Decoding, State Transitions & Payload Builders

    nonisolated internal static func isoTimestamp(_ date: Date = Date()) -> String {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter.string(from: date)
    }

    nonisolated internal static func intValue(_ raw: Any?) -> Int? {
        if let number = raw as? NSNumber {
            if CFGetTypeID(number) == CFBooleanGetTypeID() {
                return nil
            }
            return number.intValue
        }
        if let value = raw as? Int { return value }
        if let value = raw as? Int64 { return Int(value) }
        if let value = raw as? Double { return Int(value.rounded()) }
        return nil
    }

    nonisolated internal static func stringTimestamp(_ raw: Any?) -> String? {
        if let iso = raw as? String, !iso.isEmpty {
            return iso
        }
        if let timestamp = raw as? Timestamp {
            return isoTimestamp(timestamp.dateValue())
        }
        return nil
    }

    nonisolated internal static func mergeCloudCamps(
        seedCamps: [AidCampRecord],
        remoteById: [String: [String: Any]]
    ) -> (camps: [AidCampRecord], latestUpdatedIso: String?) {
        var latestUpdatedIso: String?

        let merged = seedCamps.map { base -> AidCampRecord in
            guard let data = remoteById[base.id] else { return base }

            let totalBeds = max(1, intValue(data["totalBeds"]) ?? base.totalBeds)
            let availableBeds = max(0, min(totalBeds, intValue(data["availableBeds"]) ?? base.availableBeds))
            let safetyLevel = max(1, min(10, intValue(data["safetyLevel"]) ?? base.safetyLevel))
            let uncertaintyScore = max(0, min(100, intValue(data["uncertaintyScore"]) ?? base.uncertaintyScore))
            let version = intValue(data["version"]) ?? base.version
            let status = (data["status"] as? String).flatMap { $0.isEmpty ? nil : $0 } ?? base.status
            let uncertaintyNotes = (data["uncertaintyNotes"] as? String).flatMap { $0.isEmpty ? nil : $0 }
                ?? base.uncertaintyNotes

            var latestChangeNote = base.latestChangeNote
            if let updatedBy = data["lastUpdatedBy"] as? String, !updatedBy.isEmpty {
                latestChangeNote = "Updated by \(updatedBy)"
            }

            if let updatedIso = stringTimestamp(data["lastUpdated"]) {
                if let currentMax = latestUpdatedIso {
                    if updatedIso > currentMax {
                        latestUpdatedIso = updatedIso
                    }
                } else {
                    latestUpdatedIso = updatedIso
                }
            }

            return AidCampRecord(
                id: base.id,
                code: base.code,
                name: base.name,
                sector: base.sector,
                x: base.x,
                y: base.y,
                availableBeds: availableBeds,
                totalBeds: totalBeds,
                safetyLevel: safetyLevel,
                status: status,
                uncertaintyScore: uncertaintyScore,
                uncertaintyNotes: uncertaintyNotes,
                waterLiters: base.waterLiters,
                traumaKits: base.traumaKits,
                powerHoursLeft: base.powerHoursLeft,
                version: version,
                isMainBase: base.isMainBase,
                bedHistory6h: base.bedHistory6h,
                latestChangeNote: latestChangeNote
            )
        }

        return (merged, latestUpdatedIso)
    }

    nonisolated public static func applyingBedChange(to camp: AidCampRecord, newBeds: Int) -> AidCampRecord {
        let clamped = max(0, min(camp.totalBeds, newBeds))
        var updated = camp
        updated.availableBeds = clamped
        if camp.status != "DESTROYED" {
            updated.status = clamped <= 4 ? "OVERCROWDED" : "ACTIVE"
        }
        if clamped != camp.availableBeds {
            updated.version += 1
        }
        return updated
    }

    nonisolated public static func applyingDestroyedState(to camp: AidCampRecord) -> AidCampRecord {
        if camp.status == "DESTROYED" && camp.availableBeds == 0 && camp.safetyLevel == 1 {
            return camp
        }
        var destroyed = camp
        destroyed.status = "DESTROYED"
        destroyed.availableBeds = 0
        destroyed.safetyLevel = 1
        destroyed.uncertaintyScore = 15
        destroyed.version += 3
        return destroyed
    }

    nonisolated public static func applyingRestoredState(
        from priorCamp: AidCampRecord,
        currentVersion: Int? = nil
    ) -> AidCampRecord {
        var restored = priorCamp
        restored.version = max((currentVersion ?? priorCamp.version) + 1, priorCamp.version + 4)
        return restored
    }

    nonisolated public static func makeDestroyAlertId() -> String {
        "alert-ios-\(Int64(Date().timeIntervalSince1970 * 1000))-\(UUID().uuidString.prefix(6).lowercased())"
    }

    nonisolated internal static func campDocumentDictionary(
        _ camp: AidCampRecord,
        nowIso: String,
        updatedBy: String
    ) -> [String: Any] {
        var dict: [String: Any] = [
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
        if !camp.uncertaintyNotes.isEmpty {
            dict["uncertaintyNotes"] = camp.uncertaintyNotes
        }
        return dict
    }

    nonisolated internal static func destroyAlertDictionary(
        alertId: String,
        camp: AidCampRecord,
        nowIso: String
    ) -> [String: Any] {
        [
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
    }

    nonisolated internal static func fieldReportDictionary(
        reportId: String,
        camp: AidCampRecord,
        nowIso: String
    ) -> [String: Any] {
        [
            "id": reportId,
            "campId": camp.id,
            "campName": camp.name,
            "workerId": "ios-handset",
            "workerName": "iOS Field Unit",
            "timestamp": nowIso,
            "reportedBeds": camp.availableBeds,
            "reportedSafety": camp.safetyLevel,
            "reportedStatus": camp.status,
            "notes": "Updated open beds to \(camp.availableBeds)/\(camp.totalBeds) from iOS handset.",
            "source": "FIELD_WORKER",
            "syncedToCloud": true,
            "resolved": false
        ]
    }

    // MARK: - Firestore Mutations

    private func handleWriteResult(errorMessage: String?, operation: String) {
        if let errorMessage {
            syncStatus = .error("\(operation): \(errorMessage)")
        } else if case .offline = syncStatus {
            return
        } else {
            syncStatus = .synced
            lastSyncedAt = Date()
        }
    }

    @discardableResult
    public func broadcastCampDestroyed(_ camp: AidCampRecord, alertId: String? = nil) async -> String? {
        let resolvedAlertId = alertId ?? Self.makeDestroyAlertId()
        let seq = nextCampWriteSequence(for: camp.id)
        lastDestroyedAlertIdByCamp[camp.id] = resolvedAlertId
        cancelledDestroyAlertIds.remove(resolvedAlertId)

        guard await ensureAuthenticated() else { return nil }
        guard !cancelledDestroyAlertIds.contains(resolvedAlertId),
              campWriteSequenceByCamp[camp.id] == seq else { return nil }

        let firestore = Firestore.firestore()
        let nowIso = Self.isoTimestamp()
        let destroyed = Self.applyingDestroyedState(to: camp)

        let campPayload = Self.campDocumentDictionary(destroyed, nowIso: nowIso, updatedBy: "iOS Field Unit")
        firestore.collection("aidCamps").document(destroyed.id).setData(campPayload, merge: true) { [weak self] error in
            let errorMessage = error?.localizedDescription
            Task { @MainActor [weak self] in
                self?.handleWriteResult(errorMessage: errorMessage, operation: "Destroy camp")
            }
        }

        let alertPayload = Self.destroyAlertDictionary(alertId: resolvedAlertId, camp: destroyed, nowIso: nowIso)
        firestore.collection("emergencyAlerts").document(resolvedAlertId).setData(alertPayload) { [weak self] error in
            let errorMessage = error?.localizedDescription
            Task { @MainActor [weak self] in
                self?.handleWriteResult(errorMessage: errorMessage, operation: "Publish alert")
            }
        }

        return resolvedAlertId
    }

    public func restoreCamp(_ camp: AidCampRecord, alertId: String? = nil) async {
        let seq = nextCampWriteSequence(for: camp.id)
        let resolvedAlertId: String?
        if let explicitId = alertId {
            resolvedAlertId = explicitId
            if lastDestroyedAlertIdByCamp[camp.id] == explicitId {
                lastDestroyedAlertIdByCamp.removeValue(forKey: camp.id)
            }
        } else {
            resolvedAlertId = lastDestroyedAlertIdByCamp.removeValue(forKey: camp.id)
        }
        if let resolvedAlertId {
            cancelledDestroyAlertIds.insert(resolvedAlertId)
        }

        guard await ensureAuthenticated() else { return }

        let firestore = Firestore.firestore()
        let nowIso = Self.isoTimestamp()
        if campWriteSequenceByCamp[camp.id] == seq {
            let payload = Self.campDocumentDictionary(camp, nowIso: nowIso, updatedBy: "iOS Field Unit (Undo)")
            firestore.collection("aidCamps").document(camp.id).setData(payload, merge: true) { [weak self] error in
                let errorMessage = error?.localizedDescription
                Task { @MainActor [weak self] in
                    self?.handleWriteResult(errorMessage: errorMessage, operation: "Restore camp")
                }
            }
        }

        if let resolvedAlertId {
            firestore.collection("emergencyAlerts").document(resolvedAlertId).delete { [weak self] error in
                let errorMessage = error?.localizedDescription
                Task { @MainActor [weak self] in
                    self?.handleWriteResult(errorMessage: errorMessage, operation: "Clear alert")
                }
            }
        }
    }

    public func updateCampBeds(_ camp: AidCampRecord, newBeds: Int) async {
        let updated = Self.applyingBedChange(to: camp, newBeds: newBeds)
        let seq = nextCampWriteSequence(for: updated.id)

        guard await ensureAuthenticated() else { return }
        guard campWriteSequenceByCamp[updated.id] == seq else { return }

        let firestore = Firestore.firestore()
        let nowIso = Self.isoTimestamp()

        let payload = Self.campDocumentDictionary(updated, nowIso: nowIso, updatedBy: "iOS Field Unit")
        firestore.collection("aidCamps").document(updated.id).setData(payload, merge: true) { [weak self] error in
            let errorMessage = error?.localizedDescription
            Task { @MainActor [weak self] in
                self?.handleWriteResult(errorMessage: errorMessage, operation: "Update beds")
            }
        }

        let reportId = "rep-ios-\(Int64(Date().timeIntervalSince1970 * 1000))-\(UUID().uuidString.prefix(5).lowercased())"
        let reportPayload = Self.fieldReportDictionary(reportId: reportId, camp: updated, nowIso: nowIso)
        firestore.collection("fieldReports").document(reportId).setData(reportPayload) { [weak self] error in
            let errorMessage = error?.localizedDescription
            Task { @MainActor [weak self] in
                self?.handleWriteResult(errorMessage: errorMessage, operation: "Log field report")
            }
        }
    }
}
