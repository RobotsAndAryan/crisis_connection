import Combine
import Foundation
import Network

public struct NetworkSnapshot: Equatable, Sendable {
    public let hasInternet: Bool
    public let hasWifi: Bool

    public init(hasInternet: Bool, hasWifi: Bool) {
        self.hasInternet = hasInternet
        self.hasWifi = hasWifi
    }
}

public struct OfflineModeState: Equatable, Sendable {
    public var offlineMode: Bool
    public var manualOffline: Bool
    public var autoOfflineReason: String?
    public var hasObservedWifi: Bool
    public var lastHasWifi: Bool
    public var lastHasInternet: Bool

    public init(
        offlineMode: Bool = false,
        manualOffline: Bool = false,
        autoOfflineReason: String? = nil,
        hasObservedWifi: Bool = false,
        lastHasWifi: Bool = false,
        lastHasInternet: Bool = true
    ) {
        self.offlineMode = offlineMode
        self.manualOffline = manualOffline
        self.autoOfflineReason = autoOfflineReason
        self.hasObservedWifi = hasObservedWifi
        self.lastHasWifi = lastHasWifi
        self.lastHasInternet = lastHasInternet
    }
}

/// Pure policy governing automatic offline mode transitions when Wi-Fi is turned off or internet drops,
/// while honoring explicit manual Online/Offline toggles by the user.
public enum NetworkOfflinePolicy {
    public static func onNetworkChanged(
        current: OfflineModeState,
        snapshot: NetworkSnapshot,
        isInitial: Bool
    ) -> OfflineModeState {
        let wifiTurnedOff = !isInitial && current.lastHasWifi && !snapshot.hasWifi
        let wifiTurnedOn = !isInitial && !current.lastHasWifi && snapshot.hasWifi
        let internetReturned = !isInitial && !current.lastHasInternet && snapshot.hasInternet
        let nextObservedWifi = current.hasObservedWifi || snapshot.hasWifi

        var next = current
        next.hasObservedWifi = nextObservedWifi
        next.lastHasWifi = snapshot.hasWifi
        next.lastHasInternet = snapshot.hasInternet

        if !snapshot.hasInternet {
            next.offlineMode = true
            next.autoOfflineReason = wifiTurnedOff ? "Wi-Fi turned off" : "No internet connection"
            return next
        }

        if wifiTurnedOff {
            next.offlineMode = true
            next.autoOfflineReason = "Wi-Fi turned off"
            return next
        }

        if (wifiTurnedOn || internetReturned) && !current.manualOffline && current.autoOfflineReason != nil {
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

/// Observes live Wi-Fi and general network path availability via Apple's `NWPathMonitor`.
@MainActor
public final class NetworkMonitor: ObservableObject {
    @Published public private(set) var snapshot: NetworkSnapshot = NetworkSnapshot(hasInternet: true, hasWifi: false)
    @Published public private(set) var hasReceivedInitialPath: Bool = false

    private var monitor: NWPathMonitor?
    private let queue = DispatchQueue(label: "com.crisisconnection.networkmonitor")

    public init() {}

    public func start() {
        guard monitor == nil else { return }
        let pathMonitor = NWPathMonitor()
        pathMonitor.pathUpdateHandler = { [weak self] path in
            let satisfied = path.status == .satisfied
            let wifi = satisfied && path.usesInterfaceType(.wifi)
            let nextSnapshot = NetworkSnapshot(hasInternet: satisfied, hasWifi: wifi)
            Task { @MainActor [weak self] in
                guard let self else { return }
                self.snapshot = nextSnapshot
                self.hasReceivedInitialPath = true
            }
        }
        monitor = pathMonitor
        pathMonitor.start(queue: queue)
    }

    public func stop() {
        monitor?.cancel()
        monitor = nil
    }
}
