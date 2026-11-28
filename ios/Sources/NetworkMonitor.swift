import Combine
import Foundation
import Network

public struct NetworkSnapshot: Equatable, Sendable {
    public let hasWifiTransport: Bool
    public let hasCellularTransport: Bool
    public let hasUsableSignal: Bool

    public var hasAnyTransport: Bool {
        hasWifiTransport || hasCellularTransport
    }

    public init(
        hasWifiTransport: Bool,
        hasCellularTransport: Bool,
        hasUsableSignal: Bool
    ) {
        self.hasWifiTransport = hasWifiTransport
        self.hasCellularTransport = hasCellularTransport
        self.hasUsableSignal = hasUsableSignal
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

/// Pure policy governing automatic offline mode transitions:
/// - Stays Online whenever Wi-Fi OR mobile data has a live verified internet signal.
/// - Switches automatically to Offline when BOTH Wi-Fi and mobile data are off, OR when a connected
///   interface (e.g., Wi-Fi with dead router uplink) receives no real internet signal.
/// - Restores Online automatically when signal returns, unless the user manually toggled Offline.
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

    public static func onManualToggle(current: OfflineModeState) -> OfflineModeState {
        var next = current
        let toggled = !current.offlineMode
        next.offlineMode = toggled
        next.manualOffline = toggled
        next.autoOfflineReason = nil
        return next
    }

    public static func onForceOnline(current: OfflineModeState) -> OfflineModeState {
        var next = current
        next.offlineMode = false
        next.manualOffline = false
        next.autoOfflineReason = nil
        return next
    }
}

/// Observes live Wi-Fi & cellular interfaces via Apple's `NWPathMonitor` AND runs active lightweight
/// reachability probes so dead Wi-Fi (connected with no upstream signal) switches to Offline mode
/// automatically while working mobile data keeps the app Online.
@MainActor
public final class NetworkMonitor: ObservableObject {
    @Published public private(set) var snapshot: NetworkSnapshot = NetworkSnapshot(
        hasWifiTransport: false,
        hasCellularTransport: false,
        hasUsableSignal: true
    )
    @Published public private(set) var hasReceivedInitialPath: Bool = false

    private struct RawPathState: Sendable {
        let satisfied: Bool
        let wifi: Bool
        let cellular: Bool
        let other: Bool

        var hasAnyTransport: Bool { satisfied && (wifi || cellular || other) }
    }

    private var monitor: NWPathMonitor?
    private let queue = DispatchQueue(label: "com.crisisconnection.networkmonitor")
    private var latestRawPath = RawPathState(satisfied: true, wifi: false, cellular: false, other: false)
    private var verifyTask: Task<Void, Never>?
    private var periodicTask: Task<Void, Never>?

    nonisolated private static let probeURLs: [URL] = [
        URL(string: "https://captive.apple.com/hotspot-detect.html")!,
        URL(string: "https://connectivitycheck.gstatic.com/generate_204")!
    ]

    public init() {}

    public func start() {
        guard monitor == nil else { return }
        let pathMonitor = NWPathMonitor()
        pathMonitor.pathUpdateHandler = { [weak self] path in
            let raw = RawPathState(
                satisfied: path.status == .satisfied,
                wifi: path.usesInterfaceType(.wifi),
                cellular: path.usesInterfaceType(.cellular),
                other: path.usesInterfaceType(.wiredEthernet) || path.usesInterfaceType(.other)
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
                // Allow a brief Wi-Fi -> mobile data handoff window to prevent flickering offline
                try? await Task.sleep(nanoseconds: 900_000_000)
                guard !Task.isCancelled else { return }
                if latestRawPath.hasAnyTransport {
                    await verifyActiveTransportSignal(latestRawPath)
                    return
                }
            }
            snapshot = NetworkSnapshot(
                hasWifiTransport: false,
                hasCellularTransport: false,
                hasUsableSignal: false
            )
            hasReceivedInitialPath = true
            return
        }

        await verifyActiveTransportSignal(initial)
    }

    private func verifyActiveTransportSignal(_ raw: RawPathState) async {
        var reachable = await Self.probeLiveInternetSignal()
        guard !Task.isCancelled else { return }

        if !reachable {
            // Confirm once more after 1s so a single transient packet hiccup does not flap offline
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            guard !Task.isCancelled else { return }
            let currentRaw = latestRawPath
            if !currentRaw.hasAnyTransport {
                snapshot = NetworkSnapshot(
                    hasWifiTransport: false,
                    hasCellularTransport: false,
                    hasUsableSignal: false
                )
                hasReceivedInitialPath = true
                return
            }
            reachable = await Self.probeLiveInternetSignal()
            guard !Task.isCancelled else { return }
            snapshot = NetworkSnapshot(
                hasWifiTransport: currentRaw.wifi || currentRaw.other,
                hasCellularTransport: currentRaw.cellular,
                hasUsableSignal: reachable
            )
            hasReceivedInitialPath = true
            return
        }

        let currentRaw = latestRawPath
        snapshot = NetworkSnapshot(
            hasWifiTransport: currentRaw.wifi || currentRaw.other,
            hasCellularTransport: currentRaw.cellular,
            hasUsableSignal: true
        )
        hasReceivedInitialPath = true
    }

    nonisolated private static func probeLiveInternetSignal() async -> Bool {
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
            do {
                let (data, response) = try await session.data(for: request)
                if let http = response as? HTTPURLResponse, (200...299).contains(http.statusCode) {
                    // Reject captive portal redirects/interception pages on Apple hotspot check
                    if url.host == "captive.apple.com" {
                        let body = String(data: data, encoding: .utf8) ?? ""
                        if body.contains("Success") { return true }
                    } else {
                        return true
                    }
                }
            } catch {
                continue
            }
        }
        return false
    }
}
