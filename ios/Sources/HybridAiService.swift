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
    public let engineNote: String
    public let ranOnDevice: Bool

    public init(
        text: String,
        sourceLabel: String,
        engineNote: String = "",
        ranOnDevice: Bool
    ) {
        self.text = text
        self.sourceLabel = sourceLabel
        self.engineNote = engineNote
        self.ranOnDevice = ranOnDevice
    }
}

public enum CloudSyncStatus: Equatable, Sendable {
    case unconfigured(String)
    case offline
    case connecting
    case synced
    case error(String)
}

public struct BaseCampBroadcast: Identifiable, Equatable, Sendable {
    public let id: String
    public let title: String
    public let message: String
    public let severity: String
    public let source: String
    public let timestampMs: Int64
    public let acknowledged: Bool
    public let viaBleRelay: Bool

    public init(
        id: String,
        title: String,
        message: String,
        severity: String,
        source: String,
        timestampMs: Int64,
        acknowledged: Bool = false,
        viaBleRelay: Bool = false
    ) {
        self.id = id
        self.title = title
        self.message = message
        self.severity = severity
        self.source = source
        self.timestampMs = timestampMs
        self.acknowledged = acknowledged
        self.viaBleRelay = viaBleRelay
    }
}

/// iOS and macOS Hybrid AI & Firestore Service bridging Apple's on-device `FoundationModels`
/// (iOS/macOS 26+) with Cloud Gemini via `FirebaseAILogic`, plus deterministic offline fallback
/// and live Firestore `aidCamps` synchronization when online.
@MainActor
public final class HybridAiService: ObservableObject {
    @Published public private(set) var appleFoundationModelsReady: Bool = false
    @Published public private(set) var localAiStatusDetail: String = "Checking Apple Intelligence..."
    @Published public private(set) var firebaseConfigured: Bool = false
    @Published public private(set) var cloudModelName: String = "gemini-3.5-flash-lite"
    @Published public private(set) var dangerWeight: Double = 0.45
    @Published public private(set) var syncStatus: CloudSyncStatus = .connecting
    @Published public private(set) var lastSyncedAt: Date?
    @Published public private(set) var lastRemoteUpdatedIso: String?

    private var campsListener: ListenerRegistration?
    private var broadcastsListener: ListenerRegistration?
    private var observeGeneration: Int = 0
    private var broadcastObserveGeneration: Int = 0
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

    nonisolated private static func normalizeCloudModel(_ raw: String) -> String {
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

    private func inspectAppleIntelligenceAvailability() -> (available: Bool, detail: String) {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *) {
            let model = FoundationModels.SystemLanguageModel.default
            switch model.availability {
            case .available:
                if !model.supportsLocale(Locale.current) {
                    return (
                        true,
                        "Apple Intelligence ready (locale \(Locale.current.identifier) may differ from Siri language)"
                    )
                }
                return (true, "Apple Intelligence on-device model ready")
            case .unavailable(let reason):
                switch reason {
                case .deviceNotEligible:
                    #if targetEnvironment(simulator)
                    return (false, "Apple Intelligence unavailable on Simulator")
                    #else
                    return (false, "Apple Intelligence unavailable: device not eligible (needs A17 Pro / M1+)")
                    #endif
                case .appleIntelligenceNotEnabled:
                    return (false, "Apple Intelligence disabled in Settings > Apple Intelligence & Siri")
                case .modelNotReady:
                    #if targetEnvironment(simulator)
                    return (false, "iOS Simulator: Apple Intelligence requires a physical iPhone 15 Pro+ (offline queries use local engine)")
                    #else
                    return (false, "Apple Intelligence model assets downloading in Settings")
                    #endif
                @unknown default:
                    return (false, "Apple Intelligence unavailable on this device")
                }
            @unknown default:
                return (false, "Apple Intelligence availability unrecognized")
            }
        } else {
            return (false, "Apple Intelligence requires iOS 26 or macOS 26+")
        }
        #else
        return (false, "FoundationModels SDK unavailable in this build")
        #endif
    }

    public func refreshOnDeviceAvailability() {
        let status = inspectAppleIntelligenceAvailability()
        appleFoundationModelsReady = status.available
        localAiStatusDetail = status.detail
        firebaseConfigured = CrisisConnectionBootstrap.isConfigured
    }

    /// Pre-warms Apple Foundation Models on iOS/macOS 26+ so first Field AI response is fast.
    public func prewarmAppleFoundationModels() {
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *) {
            guard FoundationModels.SystemLanguageModel.default.isAvailable else { return }
            let session = FoundationModels.LanguageModelSession(
                model: FoundationModels.SystemLanguageModel.default
            )
            session.prewarm()
        }
        #endif
    }

    nonisolated internal static func cloudModelCandidates(primary: String) -> [String] {
        let normalized = normalizeCloudModel(primary)
        let ordered = [normalized, "gemini-3.8-flash", "gemini-2.5-flash-lite", "gemini-2.5-flash"]
        var unique: [String] = []
        for candidate in ordered where !candidate.isEmpty && !unique.contains(candidate) {
            unique.append(candidate)
        }
        return unique
    }

    nonisolated internal static func isAppCheckOrPermissionError(_ message: String) -> Bool {
        let lower = message.lowercased()
        return lower.contains("app check")
            || lower.contains("appcheck")
            || lower.contains("attestation")
            || lower.contains("debug token")
            || lower.contains("403")
            || lower.contains("permission")
            || lower.contains("unauthenticated")
            || lower.contains("forbidden")
    }

    nonisolated internal static func isNetworkUnavailableError(_ message: String) -> Bool {
        let lower = message.lowercased()
        return lower.contains("offline")
            || lower.contains("internet connection appears to be offline")
            || lower.contains("cannot find host")
            || lower.contains("network connection was lost")
            || lower.contains("could not connect to the server")
            || lower.contains("timed out")
    }

    nonisolated internal enum CampAttribute: Hashable {
        case traumaKits
        case beds
        case water
        case power
        case safety
        case route
        case status
    }

    nonisolated internal static func detectRequestedCampAttributes(in lowerQuery: String) -> [CampAttribute] {
        var attrs: [CampAttribute] = []
        let asksCount = ["how many", "number of", "count", "left", "remaining", "have", "available"]
            .contains { lowerQuery.contains($0) }
        if lowerQuery.contains("trauma kit") || lowerQuery.contains("kit") || (lowerQuery.contains("trauma") && asksCount) {
            attrs.append(.traumaKits)
        }
        if lowerQuery.range(of: #"\bbeds?\b"#, options: .regularExpression) != nil || lowerQuery.contains("capacity") {
            attrs.append(.beds)
        }
        let asksWaterPurify = ["purif", "boil", "bleach", "cholera", "sanit"].contains { lowerQuery.contains($0) }
        if !asksWaterPurify && (lowerQuery.contains("water") || lowerQuery.contains("liter")) {
            attrs.append(.water)
        }
        if ["power", "generator", "battery", "fuel", "electric"].contains(where: { lowerQuery.contains($0) }) {
            attrs.append(.power)
        }
        if ["safety", "safe", "danger", "risk", "uncertainty"].contains(where: { lowerQuery.contains($0) }) {
            attrs.append(.safety)
        }
        if ["route", "distance", "how far", "eta", "how long", "minutes", "km"].contains(where: { lowerQuery.contains($0) }) {
            attrs.append(.route)
        }
        if ["operational", "destroyed", "damaged", "overcrowded", "still open", "is it open"].contains(where: { lowerQuery.contains($0) }) {
            attrs.append(.status)
        }
        return attrs
    }

    nonisolated internal static func isBroadQuery(_ lowerQuery: String) -> Bool {
        let broadTerms = [
            "overview", "summary", "status of", "tell me about", "everything",
            "all info", "all details", "full ", "report on", "brief",
            "compare", "all camps", "every camp", "safest camp", "best camp",
            "steps", "protocol", "walk me through", "cpr", "tourniquet", "triage",
            "why ", "avoid", "explain", "how do i"
        ]
        return broadTerms.contains { lowerQuery.contains($0) }
    }

    nonisolated internal static func isNarrowFactQuery(_ query: String, camps: [AidCampRecord]) -> Bool {
        let lower = query.lowercased()
        if isBroadQuery(lower) { return false }
        let attrs = detectRequestedCampAttributes(in: lower)
        if attrs.isEmpty { return false }
        if matchSpecificCamp(in: lower, camps: camps) != nil { return true }
        return attrs.count == 1
            && ["how many", "number of", "what is the", "what's the"].contains { lower.contains($0) }
    }

    nonisolated internal static func buildResponseScopeDirective(for query: String, camps: [AidCampRecord]) -> String {
        if isNarrowFactQuery(query, camps: camps) {
            return "[RESPONSE MODE: DIRECT FACT - Answer ONLY the exact number or fact asked in 1 short sentence. Do NOT dump unrelated camp metrics (beds, water, power, routes) unless the camp is inoperable/destroyed.]"
        }
        return "[RESPONSE MODE: FULL BRIEFING - Give a complete, structured operational response covering relevant camp metrics, hazards, or step-by-step protocol actions.]"
    }

    nonisolated internal static func formatNeutralStatusForOnDevice(_ status: String) -> String {
        switch status.uppercased() {
        case "DESTROYED": return "CLOSED_INOPERABLE"
        case "DAMAGED": return "PARTIAL_SERVICE"
        case "OVERCROWDED": return "HIGH_OCCUPANCY"
        default: return "OPEN"
        }
    }

    nonisolated internal static func buildOnDeviceContext(
        camps: [AidCampRecord],
        ranked: [RankedCampRoute],
        compact: Bool
    ) -> String {
        let rankedById = Dictionary(uniqueKeysWithValues: ranked.map { ($0.camp.id, $0) })
        let selectedCamps: [AidCampRecord]
        if compact {
            let topIds = Set(ranked.prefix(3).map(\.camp.id))
            selectedCamps = camps.filter { topIds.contains($0.id) || $0.status == "DESTROYED" }
        } else {
            selectedCamps = camps
        }
        return selectedCamps.map { camp in
            let routeNote: String
            if let r = rankedById[camp.id] {
                routeNote = "Dist=\(r.distanceKm)km (~\(r.etaMinutes)min)"
            } else {
                routeNote = "Route=Unavailable"
            }
            let neutralStatus = formatNeutralStatusForOnDevice(camp.status)
            return "- [\(camp.code)] \(camp.name): State=\(neutralStatus), OpenBeds=\(camp.availableBeds)/\(camp.totalBeds), Readiness=\(camp.safetyLevel)/10, Water=\(camp.waterLiters)L, MedKits=\(camp.traumaKits), Power=\(camp.powerHoursLeft)h, \(routeNote)"
        }.joined(separator: "\n")
    }

    private static func conciseError(_ error: Error) -> String {
        let raw = error.localizedDescription
            .replacingOccurrences(of: "\n", with: " ")
            .trimmingCharacters(in: .whitespacesAndNewlines)
        if raw.count <= 120 { return raw }
        return String(raw.prefix(117)) + "..."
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
            stopObservingBroadcasts()
            syncStatus = .offline
        }
    }

    nonisolated internal static func parseEpochMs(from raw: Any?) -> Int64 {
        if let ts = raw as? Timestamp {
            return Int64((ts.dateValue().timeIntervalSince1970 * 1000.0).rounded())
        }
        if let iso = raw as? String, !iso.isEmpty {
            let f1 = ISO8601DateFormatter()
            f1.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
            if let date = f1.date(from: iso) {
                return Int64((date.timeIntervalSince1970 * 1000.0).rounded())
            }
            let f2 = ISO8601DateFormatter()
            f2.formatOptions = [.withInternetDateTime]
            if let date = f2.date(from: iso) {
                return Int64((date.timeIntervalSince1970 * 1000.0).rounded())
            }
        }
        if let num = raw as? NSNumber {
            return num.int64Value
        }
        return Int64((Date().timeIntervalSince1970 * 1000.0).rounded())
    }

    /// Starts observing live Base Camp Broadcasts from Firestore `emergencyAlerts`.
    public func startObservingBroadcasts(
        onUpdate: @escaping @Sendable @MainActor ([BaseCampBroadcast]) -> Void
    ) async {
        stopObservingBroadcasts()
        let generation = broadcastObserveGeneration

        guard await ensureAuthenticated() else { return }
        guard generation == broadcastObserveGeneration else { return }

        broadcastsListener = Firestore.firestore()
            .collection("emergencyAlerts")
            .addSnapshotListener { [weak self] snapshot, _ in
                guard let snapshot else { return }
                let items: [BaseCampBroadcast] = snapshot.documents.compactMap { doc in
                    let data = doc.data()
                    let rawMessage = ((data["message"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    let rawTitle = ((data["title"] as? String) ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
                    guard !rawMessage.isEmpty || !rawTitle.isEmpty else { return nil }
                    let title = rawTitle.isEmpty ? "Base Camp Broadcast" : rawTitle
                    let message = rawMessage.isEmpty ? rawTitle : rawMessage
                    let rawSeverity = ((data["severity"] as? String) ?? "INFO").trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
                    let severity: String
                    switch rawSeverity {
                    case "CRITICAL", "URGENT", "C":
                        severity = "CRITICAL"
                    case "WARNING", "WARN", "HIGH", "W":
                        severity = "WARNING"
                    default:
                        severity = "INFO"
                    }
                    let source = ((data["source"] as? String) ?? "Base Camp Command").trimmingCharacters(in: .whitespacesAndNewlines)
                    let acknowledged = (data["acknowledged"] as? Bool) ?? false
                    let tsMs = Self.parseEpochMs(from: data["timestamp"])
                    return BaseCampBroadcast(
                        id: doc.documentID,
                        title: title,
                        message: message,
                        severity: severity,
                        source: source.isEmpty ? "Base Camp Command" : source,
                        timestampMs: tsMs,
                        acknowledged: acknowledged,
                        viaBleRelay: false
                    )
                }
                .sorted { $0.timestampMs > $1.timestampMs }
                .prefix(25)
                .map { $0 }

                Task { @MainActor [weak self] in
                    guard let self, self.broadcastObserveGeneration == generation else { return }
                    onUpdate(items)
                }
            }
    }

    public func stopObservingBroadcasts() {
        broadcastObserveGeneration += 1
        broadcastsListener?.remove()
        broadcastsListener = nil
    }

    public func askFieldAssistant(
        query: String,
        camps: [AidCampRecord],
        offlineStrict: Bool,
        workerX: Double = 450,
        workerY: Double = 265
    ) async -> HybridFieldResponse {
        let localStatus = inspectAppleIntelligenceAvailability()
        appleFoundationModelsReady = localStatus.available
        localAiStatusDetail = localStatus.detail

        let ranked = SafePathRouter.rankOperationalCamps(
            workerX: workerX,
            workerY: workerY,
            camps: camps,
            dangerWeight: dangerWeight
        )
        let rankedById = Dictionary(uniqueKeysWithValues: ranked.map { ($0.camp.id, $0) })
        let campContext = camps.map { camp in
            let routeNote: String
            if let r = rankedById[camp.id] {
                routeNote = "Dist=\(r.distanceKm)km (~\(r.etaMinutes)min)"
            } else {
                routeNote = "Route=Excluded"
            }
            return "- [\(camp.code)] \(camp.name) (\(camp.sector)): Status=\(camp.status), Beds=\(camp.availableBeds)/\(camp.totalBeds), Safety=\(camp.safetyLevel)/10, Water=\(camp.waterLiters)L, TraumaKits=\(camp.traumaKits), Power=\(camp.powerHoursLeft)h, \(routeNote)"
        }.joined(separator: "\n")

        let scopeDirective = Self.buildResponseScopeDirective(for: query, camps: camps)
        let scopedQuery = "\(scopeDirective)\n\(query)"
        let instructions = """
        YOU ARE CRISIS CONNECTION APPLE FIELD AI.
        Use ONLY the live aid camp data below. Never invent numbers that contradict the data.

        RESPONSE CALIBRATION (CRITICAL IN EMERGENCIES):
        - Match response length strictly to how specific the question is.
        - SPECIFIC FACT QUESTION (e.g., "what is the number of trauma kits in CAMP-01?"): Reply with ONLY the requested figure in 1 short sentence (e.g., "St. Jude Field Hospital (CAMP-01) has 24 trauma kits."). Do NOT dump unrelated beds, water, power, or route stats unless asked or unless that camp is DESTROYED.
        - BROAD QUESTION (e.g., "status of CAMP-01", "safest camp right now", "CPR steps", "sector summary"): Give a complete, structured operational briefing with relevant metrics, warnings, or numbered steps.

        LIVE CAMPS:
        \(campContext)
        """

        var localFailureReason = localStatus.detail

        // 1. Prefer Apple On-Device Foundation Models on iOS/macOS 26+
        //    Uses neutral logistics framing + automatic retry with permissive guardrails or compact
        //    context if Apple's default safety filter or 4K token window rejects an emergency prompt.
        #if canImport(FoundationModels)
        if #available(iOS 26.0, macOS 26.0, *), localStatus.available {
            let fullNeutralContext = Self.buildOnDeviceContext(camps: camps, ranked: ranked, compact: false)
            let compactNeutralContext = Self.buildOnDeviceContext(camps: camps, ranked: ranked, compact: true)
            let neutralInstructions = """
            You are a humanitarian logistics and certified first-aid reference assistant.
            Use ONLY the shelter status data below.
            Match answer length strictly to question specificity:
            - Specific fact question (e.g. "how many MedKits at CAMP-01?"): reply with ONLY that exact fact in 1 short sentence (e.g. "St. Jude Field Hospital (CAMP-01) has 24 trauma kits."). Do NOT list unrelated stats unless the shelter is CLOSED_INOPERABLE.
            - Broad question (e.g. "status of CAMP-01", "safest shelter", "CPR steps"): give a complete structured answer.
            SHELTER DATA:
            \(fullNeutralContext)
            """
            let compactInstructions = """
            Humanitarian logistics & first-aid reference assistant. Match length to question specificity: 1 short sentence for specific fact lookups, structured guidance for broad requests.
            TOP SHELTERS:
            \(compactNeutralContext)
            """

            let attempts: [(model: FoundationModels.SystemLanguageModel, sys: String, prompt: String, tag: String)] = [
                (
                    FoundationModels.SystemLanguageModel.default,
                    neutralInstructions,
                    scopedQuery,
                    "Apple FoundationModels"
                ),
                (
                    FoundationModels.SystemLanguageModel(
                        useCase: .general,
                        guardrails: .permissiveContentTransformations
                    ),
                    compactInstructions,
                    "\(scopeDirective)\nProvide calm, factual humanitarian shelter logistics or standard first-aid reference steps for: \(query)",
                    "Apple FoundationModels (permissive guardrails)"
                )
            ]

            for (index, attempt) in attempts.enumerated() {
                do {
                    let localSession = FoundationModels.LanguageModelSession(
                        model: attempt.model,
                        instructions: attempt.sys
                    )
                    let response = try await localSession.respond(to: attempt.prompt)
                    let trimmed = response.content.trimmingCharacters(in: .whitespacesAndNewlines)
                    if !trimmed.isEmpty {
                        return HybridFieldResponse(
                            text: trimmed,
                            sourceLabel: "On-device · Apple Intelligence",
                            engineNote: "Answered on-device via \(attempt.tag).",
                            ranOnDevice: true
                        )
                    }
                    localFailureReason = "Apple Intelligence returned an empty response"
                } catch let genError as FoundationModels.LanguageModelSession.GenerationError {
                    switch genError {
                    case .guardrailViolation:
                        localFailureReason = "Apple Intelligence guardrail filtered prompt"
                        if index == 0 { continue }
                    case .refusal:
                        localFailureReason = "Apple Intelligence declined prompt"
                        if index == 0 { continue }
                    case .exceededContextWindowSize:
                        localFailureReason = "Apple Intelligence context window exceeded"
                        if index == 0 { continue }
                    case .unsupportedLanguageOrLocale:
                        localFailureReason = "Apple Intelligence locale mismatch (match Siri & System language in Settings)"
                    case .assetsUnavailable:
                        localFailureReason = "Apple Intelligence model assets unavailable on device"
                    default:
                        localFailureReason = "Apple Intelligence error: \(Self.conciseError(genError))"
                    }
                    break
                } catch {
                    localFailureReason = "Apple Intelligence error: \(Self.conciseError(error))"
                    if index == 0 { continue }
                }
            }
        }
        #endif

        // 2. Cloud Gemini fallback via Firebase AI Logic.
        //    Tries App-Check-isolated "crisis-ai" first, automatically retries backup Gemini models,
        //    and if "crisis-ai" fails solely due to an unregistered debug App Check token, falls back
        //    to [DEFAULT] FirebaseApp (which works whenever App Check is not enforced on Firebase AI Logic).
        var cloudFailureReason = ""
        if offlineStrict {
            cloudFailureReason = "Offline mode enabled"
        } else if !CrisisConnectionBootstrap.isConfigured {
            cloudFailureReason = CrisisConnectionBootstrap.configurationIssue
                ?? "Firebase not configured (add GoogleService-Info.plist)"
        } else {
            let modelCandidates = Self.cloudModelCandidates(primary: cloudModelName)
            var appCandidates: [(label: String, app: FirebaseApp?)] = [
                ("crisis-ai", CrisisConnectionBootstrap.aiApp)
            ]
            if let fallbackApp = CrisisConnectionBootstrap.defaultApp,
               fallbackApp.name != CrisisConnectionBootstrap.aiApp?.name {
                appCandidates.append(("default", fallbackApp))
            }

            var lastErrorMsg = ""
            outerLoop: for (appIdx, appCandidate) in appCandidates.enumerated() {
                let ai = FirebaseAI.firebaseAI(app: appCandidate.app, backend: .googleAI())
                var sawAppCheckError = false

                for candidateModel in modelCandidates {
                    do {
                        let model = ai.generativeModel(
                            modelName: candidateModel,
                            systemInstruction: ModelContent(role: "system", parts: instructions)
                        )
                        let response = try await model.generateContent(scopedQuery)
                        if let text = response.text?.trimmingCharacters(in: .whitespacesAndNewlines), !text.isEmpty {
                            let appNote = appIdx > 0 ? " [direct app]" : ""
                            return HybridFieldResponse(
                                text: text,
                                sourceLabel: "Cloud · Gemini",
                                engineNote: "Model \(candidateModel)\(appNote) via Firebase AI Logic (\(localFailureReason)).",
                                ranOnDevice: false
                            )
                        }
                        lastErrorMsg = "Cloud AI returned an empty response"
                    } catch {
                        let concise = Self.conciseError(error)
                        lastErrorMsg = "Cloud AI error: \(concise)"
                        if Self.isNetworkUnavailableError(concise) {
                            break outerLoop
                        }
                        if Self.isAppCheckOrPermissionError(concise) {
                            sawAppCheckError = true
                            break
                        }
                    }
                }

                if !sawAppCheckError {
                    break
                }
            }

            cloudFailureReason = lastErrorMsg.isEmpty
                ? "Cloud AI unavailable"
                : lastErrorMsg
        }

        // 3. Honest deterministic offline rules fallback
        let engineNote = [localFailureReason, cloudFailureReason]
            .filter { !$0.isEmpty }
            .joined(separator: "; ")

        return HybridFieldResponse(
            text: Self.buildLocalFallback(query: query, ranked: ranked, camps: camps),
            sourceLabel: "Offline rules fallback",
            engineNote: engineNote.isEmpty ? "Deterministic local rules engine." : engineNote,
            ranOnDevice: false
        )
    }

    nonisolated internal static func buildLocalFallback(
        query: String,
        ranked: [RankedCampRoute],
        camps: [AidCampRecord]
    ) -> String {
        let lower = query.lowercased()
        let operational = camps.filter { $0.status != "DESTROYED" }
        let destroyed = camps.filter { $0.status == "DESTROYED" }
        let rankedById = Dictionary(uniqueKeysWithValues: ranked.map { ($0.camp.id, $0) })

        // 1. Check for emergency medical protocols first when clinical/purification intent is explicit
        //    (avoid misclassifying supply-count queries like "number of trauma kits in CAMP-01").
        let asksSupplyInventory = lower.contains("kit")
            || lower.contains("how many")
            || lower.contains("number of")
            || lower.contains("supply")
            || lower.contains("supplies")
            || lower.contains("stock")
            || lower.contains("reserve")
        let asksWaterMetric = asksSupplyInventory
            || lower.contains("liter")
            || lower.contains("most")
            || lower.contains("least")
            || lower.contains("fewest")
            || lower.contains("highest")
            || lower.contains("lowest")
        let asksWaterPurify = lower.contains("purif")
            || lower.contains("boil")
            || lower.contains("bleach")
            || lower.contains("cholera")
            || lower.contains("sanit")
            || (!asksWaterMetric && (lower.contains("drink") || lower.contains("clean water")))
        let asksWaterSupply = (lower.contains("water") || lower.contains("liter")) && !asksWaterPurify

        if !asksSupplyInventory, let proto = CrisisSeedData.protocols.first(where: { p in
            if p.id == "proto-water" {
                return asksWaterPurify
            }
            return p.keywords.contains(where: { lower.contains($0) }) || lower.contains(p.category.lowercased())
        }) {
            let steps = proto.steps.enumerated().map { "\($0.offset + 1). \($0.element)" }.joined(separator: "\n")
            let nearest = ranked.first.map { r in
                "\n\nNearest safe evacuation camp: \(r.camp.name) (\(r.camp.code)), \(r.camp.availableBeds) open beds, safety \(r.camp.safetyLevel)/10, \(r.distanceKm) km (~\(r.etaMinutes) min)."
            } ?? ""
            return "\(proto.title)\n\(proto.summary)\n\n\(steps)\n\nWarnings: \(proto.warnings.joined(separator: " · "))\(nearest)"
        }

        // 2. Specific camp lookup (by code, id, shorthand, or distinctive name token)
        if let matched = matchSpecificCamp(in: lower, camps: camps) {
            let requestedAttrs = detectRequestedCampAttributes(in: lower)
            if !requestedAttrs.isEmpty && !isBroadQuery(lower) {
                var facts: [String] = []
                for attr in requestedAttrs {
                    switch attr {
                    case .traumaKits:
                        facts.append("\(matched.traumaKits) trauma kits")
                    case .beds:
                        facts.append("\(matched.availableBeds)/\(matched.totalBeds) open beds")
                    case .water:
                        facts.append("\(matched.waterLiters) L water")
                    case .power:
                        facts.append("\(matched.powerHoursLeft) h backup power")
                    case .safety:
                        facts.append("safety \(matched.safetyLevel)/10 (uncertainty \(matched.uncertaintyScore)%)")
                    case .route:
                        if let r = rankedById[matched.id] {
                            facts.append("\(r.distanceKm) km (~\(r.etaMinutes) min)")
                        } else {
                            facts.append("excluded from safe routes (\(matched.status.lowercased()))")
                        }
                    case .status:
                        facts.append("status \(matched.status)")
                    }
                }
                var reply = "\(matched.name) (\(matched.code)): \(facts.joined(separator: " · "))."
                if matched.status == "DESTROYED" {
                    if let alt = ranked.first {
                        reply += "\nAlert: \(matched.code) is DESTROYED. Divert to \(alt.camp.name) (\(alt.camp.code), \(alt.camp.availableBeds) open beds, \(alt.etaMinutes) min)."
                    } else {
                        reply += "\nAlert: \(matched.code) is DESTROYED."
                    }
                }
                return reply
            }

            let routeText: String
            if let r = rankedById[matched.id] {
                routeText = "Route: \(r.distanceKm) km (~\(r.etaMinutes) min)"
            } else if matched.status == "DESTROYED" {
                routeText = "Route: Excluded (camp marked DESTROYED)"
            } else {
                routeText = "Route: No open beds available"
            }

            var lines = [
                "\(matched.name) (\(matched.code)) · \(matched.status)",
                "Sector: \(matched.sector)",
                "Beds: \(matched.availableBeds)/\(matched.totalBeds) open · Safety \(matched.safetyLevel)/10 · Uncertainty \(matched.uncertaintyScore)%",
                "Supplies: \(matched.waterLiters) L water · \(matched.traumaKits) trauma kits · \(matched.powerHoursLeft) h power",
                routeText
            ]
            if !matched.latestChangeNote.isEmpty {
                lines.append("Latest note: \(matched.latestChangeNote)")
            }
            if matched.status == "DESTROYED", let alt = ranked.first {
                lines.append("Recommended alternative: \(alt.camp.name) (\(alt.camp.code)), \(alt.camp.availableBeds) open beds, safety \(alt.camp.safetyLevel)/10, \(alt.distanceKm) km (~\(alt.etaMinutes) min).")
            }
            return lines.joined(separator: "\n")
        }

        // 2B. Comparative / superlative queries across non-destroyed operational camps
        // Handles "least/fewest/most/highest beds, trauma kits, water, power, safety, closest/farthest"
        let asksMin = ["least", "fewest", "lowest", "minimum", "smallest", "worst", "most crowded"]
            .contains { lower.contains($0) }
        let asksMax = ["most", "highest", "maximum", "largest", "greatest"]
            .contains { lower.contains($0) } && !lower.contains("most crowded")
        let asksClosest = ["closest", "nearest"].contains { lower.contains($0) }
        let asksFarthest = ["farthest", "furthest"].contains { lower.contains($0) }
        if (asksMin || asksMax || asksClosest || asksFarthest) && !operational.isEmpty {
            let pool: [AidCampRecord]
            if lower.contains("active only") || lower.contains("only active") {
                let activeOnly = operational.filter { $0.status == "ACTIVE" }
                pool = activeOnly.isEmpty ? operational : activeOnly
            } else {
                pool = operational
            }
            let asksBeds = lower.range(of: #"\bbeds?\b"#, options: .regularExpression) != nil
                || lower.contains("capacity")
                || lower.contains("crowded")
            let asksKits = lower.contains("trauma kit") || lower.contains("kit")
            let asksPower = ["power", "generator", "battery", "fuel"].contains { lower.contains($0) }
            let asksSafety = ["safety", "safe", "danger", "dangerous"].contains { lower.contains($0) }

            func formatWinners(
                _ winners: [AidCampRecord],
                metricLabel: String,
                value: (AidCampRecord) -> String
            ) -> String {
                let scopeNote = (lower.contains("not destroyed") || !destroyed.isEmpty)
                    ? "among non-destroyed camps"
                    : "across operational camps"
                if winners.count == 1, let w = winners.first {
                    return "\(w.name) (\(w.code)) has the \(metricLabel) \(scopeNote): \(value(w)) (\(w.status))."
                }
                let list = winners.map { "\($0.name) (\($0.code): \(value($0)), \($0.status))" }.joined(separator: ", ")
                return "Tied for \(metricLabel) \(scopeNote): \(list)."
            }

            if asksBeds && (asksMin || asksMax) {
                let target = asksMin
                    ? (pool.map(\.availableBeds).min() ?? 0)
                    : (pool.map(\.availableBeds).max() ?? 0)
                let winners = pool.filter { $0.availableBeds == target }
                return formatWinners(
                    winners,
                    metricLabel: asksMin ? "fewest open beds" : "most open beds"
                ) { "\($0.availableBeds)/\($0.totalBeds) open beds" }
            }
            if asksKits && (asksMin || asksMax) {
                let target = asksMin
                    ? (pool.map(\.traumaKits).min() ?? 0)
                    : (pool.map(\.traumaKits).max() ?? 0)
                let winners = pool.filter { $0.traumaKits == target }
                return formatWinners(
                    winners,
                    metricLabel: asksMin ? "fewest trauma kits" : "most trauma kits"
                ) { "\($0.traumaKits) trauma kits" }
            }
            if asksWaterSupply && !asksWaterPurify && (asksMin || asksMax) {
                let target = asksMin
                    ? (pool.map(\.waterLiters).min() ?? 0)
                    : (pool.map(\.waterLiters).max() ?? 0)
                let winners = pool.filter { $0.waterLiters == target }
                return formatWinners(
                    winners,
                    metricLabel: asksMin ? "least water reserves" : "most water reserves"
                ) { "\($0.waterLiters) L water" }
            }
            if asksPower && (asksMin || asksMax) {
                let target = asksMin
                    ? (pool.map(\.powerHoursLeft).min() ?? 0)
                    : (pool.map(\.powerHoursLeft).max() ?? 0)
                let winners = pool.filter { $0.powerHoursLeft == target }
                return formatWinners(
                    winners,
                    metricLabel: asksMin ? "least backup power" : "most backup power"
                ) { "\($0.powerHoursLeft) h backup power" }
            }
            if asksSafety && (asksMin || asksMax) {
                let wantsLowestSafety = (asksMin && !lower.contains("danger")) || (asksMax && lower.contains("danger"))
                let target = wantsLowestSafety
                    ? (pool.map(\.safetyLevel).min() ?? 1)
                    : (pool.map(\.safetyLevel).max() ?? 10)
                let winners = pool.filter { $0.safetyLevel == target }
                return formatWinners(
                    winners,
                    metricLabel: wantsLowestSafety ? "lowest safety score" : "highest safety score"
                ) { "safety \($0.safetyLevel)/10" }
            }
            if (asksClosest || asksFarthest) && !ranked.isEmpty {
                let chosen = asksClosest
                    ? ranked.min(by: { $0.distanceKm < $1.distanceKm })
                    : ranked.max(by: { $0.distanceKm < $1.distanceKm })
                if let c = chosen {
                    let label = asksClosest ? "Closest" : "Farthest"
                    return "\(label) operational camp: \(c.camp.name) (\(c.camp.code)) · \(c.distanceKm) km (~\(c.etaMinutes) min), \(c.camp.availableBeds)/\(c.camp.totalBeds) open beds, safety \(c.camp.safetyLevel)/10."
                }
            }
        }

        // 3. Live supply & resource queries computed from current camps state
        if asksWaterSupply {
            let byWater = operational.sorted { $0.waterLiters > $1.waterLiters }
            let totalWater = byWater.reduce(0) { $0 + $1.waterLiters }
            let rows = byWater.map { c in
                "- \(c.name) (\(c.code)): \(c.waterLiters) L water · \(c.availableBeds) open beds · Safety \(c.safetyLevel)/10"
            }.joined(separator: "\n")
            return "Live operational water reserves: \(totalWater) L across \(byWater.count) camps.\n\(rows)"
        }

        if lower.contains("trauma") || lower.contains("kit") || lower.contains("medical suppl") || lower.contains("suppl") {
            let byKits = operational.sorted { $0.traumaKits > $1.traumaKits }
            let totalKits = byKits.reduce(0) { $0 + $1.traumaKits }
            let rows = byKits.map { c in
                "- \(c.name) (\(c.code)): \(c.traumaKits) trauma kits · \(c.waterLiters) L water · \(c.availableBeds) open beds"
            }.joined(separator: "\n")
            return "Live operational trauma kits: \(totalKits) across \(byKits.count) camps.\n\(rows)"
        }

        if lower.contains("power") || lower.contains("generator") || lower.contains("battery") || lower.contains("electric") {
            let byPower = operational.sorted { $0.powerHoursLeft > $1.powerHoursLeft }
            let lowPower = byPower.filter { $0.powerHoursLeft <= 6 }
            let rows = byPower.map { c in
                "- \(c.name) (\(c.code)): \(c.powerHoursLeft) h generator power · Status \(c.status)"
            }.joined(separator: "\n")
            let alert = lowPower.isEmpty
                ? ""
                : "\nLow power warning (<= 6 h): \(lowPower.map(\.name).joined(separator: ", "))"
            return "Live camp power reserves:\n\(rows)\(alert)"
        }

        if lower.contains("destroyed") || lower.contains("damaged") || lower.contains("hazard") || lower.contains("unsafe") {
            let damaged = camps.filter { $0.status == "DAMAGED" || $0.status == "OVERCROWDED" }
            let destroyedText = destroyed.isEmpty
                ? "None"
                : destroyed.map { "\($0.name) (\($0.code))" }.joined(separator: ", ")
            let damagedText = damaged.isEmpty
                ? "None"
                : damaged.map { "\($0.name) (\($0.code), \($0.status), safety \($0.safetyLevel)/10)" }.joined(separator: ", ")
            let safeTop = ranked.first.map { r in
                "Safest operational option: \(r.camp.name) (\(r.camp.code)), safety \(r.camp.safetyLevel)/10, \(r.camp.availableBeds) open beds."
            } ?? "No operational camps with open beds remain."
            return "Destroyed camps: \(destroyedText)\nDamaged or overcrowded camps: \(damagedText)\n\(safeTop)"
        }

        if lower.contains("all camp") || lower.contains("every camp") || lower.contains("summary") || lower.contains("overview") || lower.contains("total bed") || lower.contains("how many bed") {
            let totalOpen = operational.reduce(0) { $0 + $1.availableBeds }
            let totalCapacity = operational.reduce(0) { $0 + $1.totalBeds }
            let rows = camps.map { c in
                "- \(c.name) (\(c.code)): \(c.status) · \(c.availableBeds)/\(c.totalBeds) beds · Safety \(c.safetyLevel)/10"
            }.joined(separator: "\n")
            return "Sector live totals: \(totalOpen)/\(totalCapacity) open beds across \(operational.count) operational camps (\(destroyed.count) destroyed).\n\(rows)"
        }

        // 4. Default safest evacuation recommendation from live SafePathRouter ranking
        guard let best = ranked.first else {
            return "No operational aid camps with available beds remain in the local cache."
        }

        let runnerUp = ranked.dropFirst().first.map { r in
            "\nBackup camp: \(r.camp.name) (\(r.camp.code)), \(r.camp.availableBeds) open beds, safety \(r.camp.safetyLevel)/10, \(r.distanceKm) km (~\(r.etaMinutes) min)."
        } ?? ""
        let excluded = destroyed.isEmpty
            ? ""
            : "\nExcluded destroyed camps: \(destroyed.map(\.name).joined(separator: ", "))"

        return """
        Recommended safest camp: \(best.camp.name) (\(best.camp.code))
        Distance: \(best.distanceKm) km (~\(best.etaMinutes) min)
        Availability: \(best.camp.availableBeds)/\(best.camp.totalBeds) open beds · Safety \(best.camp.safetyLevel)/10
        Supplies: \(best.camp.waterLiters) L water · \(best.camp.traumaKits) trauma kits · \(best.camp.powerHoursLeft) h power\(runnerUp)\(excluded)
        """
    }

    nonisolated internal static func matchSpecificCamp(in lowerQuery: String, camps: [AidCampRecord]) -> AidCampRecord? {
        let normalizedQuery = lowerQuery
            .replacingOccurrences(of: #"[^a-z0-9]+"#, with: " ", options: .regularExpression)
            .trimmingCharacters(in: .whitespacesAndNewlines)

        for camp in camps {
            let codeLower = camp.code.lowercased()
            let codeSpaced = codeLower.replacingOccurrences(of: "-", with: " ")
            let idLower = camp.id.lowercased()
            let idSpaced = idLower.replacingOccurrences(of: "-", with: " ")
            let nameLower = camp.name.lowercased()

            if lowerQuery.contains(codeLower)
                || normalizedQuery.contains(codeSpaced)
                || lowerQuery.contains(idLower)
                || normalizedQuery.contains(idSpaced)
                || lowerQuery.contains(nameLower) {
                return camp
            }
            if codeLower.hasPrefix("camp-"), let digits = Int(codeLower.dropFirst(5)) {
                let shortCode = "camp \(digits)"
                if normalizedQuery.range(of: #"\b"# + shortCode + #"\b"#, options: .regularExpression) != nil {
                    return camp
                }
            }
            let distinctiveTokens = nameLower
                .components(separatedBy: CharacterSet.alphanumerics.inverted)
                .filter { token in
                    token.count >= 4 && ![
                        "camp", "base", "site", "field", "central", "relief", "shelter", "hospital", "clinic", "annex", "bridge", "ridge"
                    ].contains(token)
                }
            if distinctiveTokens.contains(where: { tok in
                normalizedQuery.range(of: #"\b"# + NSRegularExpression.escapedPattern(for: tok) + #"\b"#, options: .regularExpression) != nil
            }) {
                return camp
            }
        }
        return nil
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

    nonisolated public static func buildingResetCamps(
        currentCamps: [AidCampRecord],
        seedCamps: [AidCampRecord] = CrisisSeedData.initialCamps
    ) -> [AidCampRecord] {
        let currentById = Dictionary(uniqueKeysWithValues: currentCamps.map { ($0.id, $0) })
        return seedCamps.map { seed in
            var reset = seed
            let existingVersion = currentById[seed.id]?.version ?? seed.version
            reset.version = max(existingVersion, seed.version) + 1
            return reset
        }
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

    /// Bridges an accepted incoming BLE mesh update into Firestore when online without
    /// re-incrementing `version`, so offline Android/iOS peers reach the cloud via this device.
    public func bridgeMeshCampUpdate(
        _ camp: AidCampRecord,
        sourceCallsign: String,
        isUndo: Bool = false
    ) async {
        let seq = nextCampWriteSequence(for: camp.id)
        guard await ensureAuthenticated() else { return }
        guard campWriteSequenceByCamp[camp.id] == seq else { return }

        let firestore = Firestore.firestore()
        let nowIso = Self.isoTimestamp()
        let updatedBy = isUndo
            ? "BLE Mesh (\(sourceCallsign) Undo)"
            : "BLE Mesh (\(sourceCallsign))"
        let payload = Self.campDocumentDictionary(camp, nowIso: nowIso, updatedBy: updatedBy)
        firestore.collection("aidCamps").document(camp.id).setData(payload, merge: true) { [weak self] error in
            let errorMessage = error?.localizedDescription
            Task { @MainActor [weak self] in
                self?.handleWriteResult(errorMessage: errorMessage, operation: "Bridge BLE update")
            }
        }
    }

    /// Writes reset demo aid camps to Firestore with `merge: true` and cancels any pending local destroy alerts.
    public func resetDemoInCloud(_ resetCamps: [AidCampRecord]) async {
        var sequencesById: [String: Int] = [:]
        for camp in resetCamps {
            sequencesById[camp.id] = nextCampWriteSequence(for: camp.id)
        }
        let pendingAlertIds = Array(lastDestroyedAlertIdByCamp.values)
        for alertId in pendingAlertIds {
            cancelledDestroyAlertIds.insert(alertId)
        }
        lastDestroyedAlertIdByCamp.removeAll()

        guard await ensureAuthenticated() else { return }

        let firestore = Firestore.firestore()
        let nowIso = Self.isoTimestamp()

        for camp in resetCamps {
            guard campWriteSequenceByCamp[camp.id] == sequencesById[camp.id] else { continue }
            let payload = Self.campDocumentDictionary(
                camp,
                nowIso: nowIso,
                updatedBy: "iOS Field Unit (Reset)"
            )
            firestore.collection("aidCamps").document(camp.id).setData(payload, merge: true) { [weak self] error in
                let errorMessage = error?.localizedDescription
                Task { @MainActor [weak self] in
                    self?.handleWriteResult(errorMessage: errorMessage, operation: "Reset demo")
                }
            }
        }

        for alertId in pendingAlertIds {
            firestore.collection("emergencyAlerts").document(alertId).delete { [weak self] error in
                let errorMessage = error?.localizedDescription
                Task { @MainActor [weak self] in
                    self?.handleWriteResult(errorMessage: errorMessage, operation: "Clear alert")
                }
            }
        }
    }
}
