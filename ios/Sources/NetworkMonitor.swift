import Combine
import Foundation
import Network

public enum SignalQuality: Equatable, Sendable {
    case none
    case unstable
    case good
}

public struct NetworkSnapshot: Equatable, Sendable {
    public let hasWifiTransport: Bool
    public let hasCellularTransport: Bool
    public let hasUsableSignal: Bool
    public let signalQuality: SignalQuality
    public let signalDetail: String?

    public var hasAnyTransport: Bool {
        hasWifiTransport || hasCellularTransport
    }

    public init(
        hasWifiTransport: Bool,
        hasCellularTransport: Bool,
        hasUsableSignal: Bool,
        signalQuality: SignalQuality? = nil,
        signalDetail: String? = nil
    ) {
        self.hasWifiTransport = hasWifiTransport
        self.hasCellularTransport = hasCellularTransport
        self.hasUsableSignal = hasUsableSignal
        self.signalQuality = signalQuality ?? (hasUsableSignal ? .good : .none)
        self.signalDetail = signalDetail
    }
}

public struct OfflineModeState: Equatable, Sendable {
    public var offlineMode: Bool
    public var manualOffline: Bool
    public var autoOfflineReason: String?

    public init(
        offlineMode: Bool = false,
        manualOffline: Bool = false,
        autoOfflineReason: String? = nil
    ) {
        self.offlineMode = offlineMode
        self.manualOffline = manualOffline
        self.autoOfflineReason = autoOfflineReason
    }
}

public enum SwitchToOnlineDecision: Equatable, Sendable {
    case allowed(OfflineModeState)
    case blocked(String)
    case warnUnstable(String)
}

/// Pure policy governing automatic offline mode transitions and Offline -> Online safety checks:
/// - Stays Online whenever Wi-Fi OR mobile data has a live verified internet signal.
/// - Switches automatically to Offline when BOTH Wi-Fi and mobile data are off, OR when a connected
///   interface (e.g., Wi-Fi with dead router uplink) receives no real internet signal.
/// - Blocks switching from Offline to Online when both Wi-Fi and mobile data are off (or no signal).
/// - Warns the user before switching Online when the signal is weak or flapping on-and-off.
public enum NetworkOfflinePolicy {
    public static func offlineReason(for snapshot: NetworkSnapshot) -> String {
        if snapshot.hasWifiTransport && !snapshot.hasCellularTransport {
            return "Wi-Fi has no internet signal"
        }
        if snapshot.hasCellularTransport && !snapshot.hasWifiTransport {
            return "Mobile data has no signal"
        }
        if snapshot.hasAnyTransport {
            return "No internet signal received"
        }
        return "No Wi-Fi or mobile signal"
    }

    public static func evaluateSignalQuality(
        hasUsableSignal: Bool,
        latencyMs: Int?,
        hadRetry: Bool,
        isConstrained: Bool,
        recentDropCount: Int,
        recentFailureCount: Int
    ) -> (quality: SignalQuality, detail: String?) {
        guard hasUsableSignal else {
            return (.none, "No live internet signal")
        }
        var reasons: [String] = []
        if recentDropCount >= 2 || recentFailureCount >= 1 {
            reasons.append("connection has been dropping on and off")
        }
        if hadRetry {
            reasons.append("intermittent packet loss detected")
        }
        if isConstrained {
            reasons.append("constrained network connection")
        }
        if let latencyMs, latencyMs >= 900 {
            reasons.append("slow response (\(latencyMs)ms)")
        }
        if !reasons.isEmpty {
            let joined = reasons.joined(separator: "; ")
            let formatted = joined.prefix(1).uppercased() + String(joined.dropFirst())
            return (.unstable, formatted)
        }
        return (.good, nil)
    }

    public static func onNetworkChanged(
        current: OfflineModeState,
        snapshot: NetworkSnapshot
    ) -> OfflineModeState {
        var next = current
        if !snapshot.hasUsableSignal {
            next.offlineMode = true
            next.autoOfflineReason = offlineReason(for: snapshot)
            return next
        }
        if !current.manualOffline && current.autoOfflineReason != nil {
            next.offlineMode = false
            next.autoOfflineReason = nil
            return next
        }
        return next
    }

    public static func onSwitchToOffline(current: OfflineModeState) -> OfflineModeState {
        var next = current
        next.offlineMode = true
        next.manualOffline = true
        next.autoOfflineReason = nil
        return next
    }

    public static func evaluateSwitchToOnline(
        current: OfflineModeState,
        snapshot: NetworkSnapshot
    ) -> SwitchToOnlineDecision {
        if !snapshot.hasAnyTransport {
            return .blocked("Cannot switch to Online: both Wi-Fi and mobile data are turned off.")
        }
        if !snapshot.hasUsableSignal {
            return .blocked("Cannot switch to Online: \(offlineReason(for: snapshot).lowercased()).")
        }
        if snapshot.signalQuality == .unstable {
            let detail = snapshot.signalDetail ?? "Signal appears weak or unstable"
            return .warnUnstable(detail)
        }
        return .allowed(onConfirmOnline(current: current))
    }

    public static func onConfirmOnline(current: OfflineModeState) -> OfflineModeState {
        var next = current
        next.offlineMode = false
        next.manualOffline = false
        next.autoOfflineReason = nil
        return next
    }
}

/// Observes live Wi-Fi & cellular interfaces via Apple's `NWPathMonitor` AND runs active lightweight
/// reachability + latency + flapping probes so dead Wi-Fi switches to Offline automatically, working
/// mobile data stays Online, and weak/on-and-off links surface a reliability warning.
@MainActor
public final class NetworkMonitor: ObservableObject {
    @Published public private(set) var snapshot: NetworkSnapshot = NetworkSnapshot(
        hasWifiTransport: false,
        hasCellularTransport: false,
        hasUsableSignal: true,
        signalQuality: .good
    )
    @Published public private(set) var hasReceivedInitialPath: Bool = false

    private struct RawPathState: Sendable {
        let satisfied: Bool
        let wifi: Bool
        let cellular: Bool
        let other: Bool
        let isConstrained: Bool

        var hasAnyTransport: Bool { satisfied && (wifi || cellular || other) }
    }

    private struct ProbeResult: Sendable {
        let reachable: Bool
        let latencyMs: Int?
    }

    private struct SignalEvent {
        let timestamp: Date
        let reachable: Bool
    }

    private var monitor: NWPathMonitor?
    private let queue = DispatchQueue(label: "com.crisisconnection.networkmonitor")
    private var latestRawPath = RawPathState(
        satisfied: true,
        wifi: false,
        cellular: false,
        other: false,
        isConstrained: false
    )
    private var recentEvents: [SignalEvent] = []
    private var verifyTask: Task<Void, Never>?
    private var periodicTask: Task<Void, Never>?

    nonisolated private static let probeURLs: [URL] = [
        URL(string: "https://captive.apple.com/hotspot-detect.html")!,
        URL(string: "https://connectivitycheck.gstatic.com/generate_204")!
    ]
    private static let stabilityWindowSeconds: TimeInterval = 60.0

    public init() {}

    public func start() {
        guard monitor == nil else { return }
        let pathMonitor = NWPathMonitor()
        pathMonitor.pathUpdateHandler = { [weak self] path in
            let raw = RawPathState(
                satisfied: path.status == .satisfied,
                wifi: path.usesInterfaceType(.wifi),
                cellular: path.usesInterfaceType(.cellular),
                other: path.usesInterfaceType(.wiredEthernet) || path.usesInterfaceType(.other),
                isConstrained: path.isConstrained
            )
            Task { @MainActor [weak self] in
                guard let self else { return }
                let hadPath = self.hasReceivedInitialPath
                self.latestRawPath = raw
                self.scheduleVerification(debounceLoss: hadPath && !raw.hasAnyTransport)
            }
        }
        monitor = pathMonitor
        pathMonitor.start(queue: queue)

        periodicTask?.cancel()
        periodicTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 8_000_000_000)
                guard !Task.isCancelled, let self else { break }
                await self.evaluateSignal(debounceLoss: false)
            }
        }
    }

    public func stop() {
        verifyTask?.cancel()
        verifyTask = nil
        periodicTask?.cancel()
        periodicTask = nil
        monitor?.cancel()
        monitor = nil
    }

    public func checkSignalNow() {
        guard monitor != nil else { return }
        scheduleVerification(debounceLoss: false)
    }

    private func recordSignalEvent(reachable: Bool) -> (drops: Int, failures: Int) {
        let now = Date()
        recentEvents.append(SignalEvent(timestamp: now, reachable: reachable))
        recentEvents.removeAll { now.timeIntervalSince($0.timestamp) > Self.stabilityWindowSeconds }
        if recentEvents.count > 12 {
            recentEvents.removeFirst(recentEvents.count - 12)
        }
        var transitions = 0
        var failures = 0
        var prev: Bool?
        for ev in recentEvents {
            if !ev.reachable { failures += 1 }
            if let prev, prev != ev.reachable { transitions += 1 }
            prev = ev.reachable
        }
        return (transitions, failures)
    }

    private func scheduleVerification(debounceLoss: Bool) {
        verifyTask?.cancel()
        verifyTask = Task { [weak self] in
            await self?.evaluateSignal(debounceLoss: debounceLoss)
        }
    }

    private func evaluateSignal(debounceLoss: Bool) async {
        let initial = latestRawPath
        if !initial.hasAnyTransport {
            if debounceLoss {
                try? await Task.sleep(nanoseconds: 900_000_000)
                guard !Task.isCancelled else { return }
                if latestRawPath.hasAnyTransport {
                    await verifyActiveTransportSignal(latestRawPath)
                    return
                }
            }
            _ = recordSignalEvent(reachable: false)
            snapshot = NetworkSnapshot(
                hasWifiTransport: false,
                hasCellularTransport: false,
                hasUsableSignal: false,
                signalQuality: SignalQuality.none,
                signalDetail: "No Wi-Fi or mobile signal"
            )
            hasReceivedInitialPath = true
            return
        }

        await verifyActiveTransportSignal(initial)
    }

    private func verifyActiveTransportSignal(_ raw: RawPathState) async {
        var result = await Self.probeLiveInternetSignal()
        guard !Task.isCancelled else { return }
        var hadRetry = false

        if !result.reachable {
            hadRetry = true
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard !Task.isCancelled else { return }
            let currentRaw = latestRawPath
            if !currentRaw.hasAnyTransport {
                _ = recordSignalEvent(reachable: false)
                snapshot = NetworkSnapshot(
                    hasWifiTransport: false,
                    hasCellularTransport: false,
                    hasUsableSignal: false,
                    signalQuality: SignalQuality.none,
                    signalDetail: "No Wi-Fi or mobile signal"
                )
                hasReceivedInitialPath = true
                return
            }
            result = await Self.probeLiveInternetSignal()
            guard !Task.isCancelled else { return }
            let stats = recordSignalEvent(reachable: result.reachable)
            let assessment = NetworkOfflinePolicy.evaluateSignalQuality(
                hasUsableSignal: result.reachable,
                latencyMs: result.latencyMs,
                hadRetry: hadRetry && result.reachable,
                isConstrained: currentRaw.isConstrained,
                recentDropCount: stats.drops,
                recentFailureCount: stats.failures
            )
            snapshot = NetworkSnapshot(
                hasWifiTransport: currentRaw.wifi || currentRaw.other,
                hasCellularTransport: currentRaw.cellular,
                hasUsableSignal: result.reachable,
                signalQuality: assessment.quality,
                signalDetail: assessment.detail
            )
            hasReceivedInitialPath = true
            return
        }

        let currentRaw = latestRawPath
        let stats = recordSignalEvent(reachable: true)
        let assessment = NetworkOfflinePolicy.evaluateSignalQuality(
            hasUsableSignal: true,
            latencyMs: result.latencyMs,
            hadRetry: false,
            isConstrained: currentRaw.isConstrained,
            recentDropCount: stats.drops,
            recentFailureCount: stats.failures
        )
        snapshot = NetworkSnapshot(
            hasWifiTransport: currentRaw.wifi || currentRaw.other,
            hasCellularTransport: currentRaw.cellular,
            hasUsableSignal: true,
            signalQuality: assessment.quality,
            signalDetail: assessment.detail
        )
        hasReceivedInitialPath = true
    }

    nonisolated private static func probeLiveInternetSignal() async -> ProbeResult {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 2.5
        config.timeoutIntervalForResource = 3.0
        config.waitsForConnectivity = false
        config.requestCachePolicy = .reloadIgnoringLocalAndRemoteCacheData
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }

        for url in probeURLs {
            var request = URLRequest(url: url)
            request.httpMethod = "GET"
            request.cachePolicy = .reloadIgnoringLocalAndRemoteCacheData
            let start = Date()
            do {
                let (data, response) = try await session.data(for: request)
                if let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) {
                    let elapsedMs = max(1, Int(Date().timeIntervalSince(start) * 1000))
                    if url.host == "captive.apple.com" {
                        let body = String(data: data, encoding: .utf8) ?? ""
                        if body.contains("Success") {
                            return ProbeResult(reachable: true, latencyMs: elapsedMs)
                        }
                    } else {
                        return ProbeResult(reachable: true, latencyMs: elapsedMs)
                    }
                }
            } catch {
                continue
            }
        }
        return ProbeResult(reachable: false, latencyMs: nil)
    }
}
