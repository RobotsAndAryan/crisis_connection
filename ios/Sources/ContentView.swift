import SwiftUI

/// Unambiguous alias so host Xcode App targets never collide with Xcode's boilerplate `ContentView.swift`.
public typealias CrisisConnectionRootView = ContentView

private enum CrisisTab: Hashable {
    case camps
    case mesh
    case fieldAi
    case protocols
}

private struct MeshChatItem: Identifiable, Equatable {
    let id: String
    let sender: String
    let text: String
    let severity: String
    let hops: Int
    let timestampMs: Int64
    let isSelf: Bool
    let channelLabel: String
}

private struct DestroyedCampUndo {
    let camp: AidCampRecord
    let alertId: String
}

public struct ContentView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion
    @Environment(\.scenePhase) private var scenePhase

    @StateObject private var service = HybridAiService()
    @StateObject private var bleMesh = BleMeshManager()
    @StateObject private var networkMonitor = NetworkMonitor()
    @FocusState private var isQueryFocused: Bool
    @FocusState private var isMeshDraftFocused: Bool
    @State private var selectedTab: CrisisTab = .camps
    @State private var camps: [AidCampRecord] = CrisisSeedData.initialCamps
    @State private var selectedCampId: String = "camp-east"
    @State private var workerX: Double = 450
    @State private var workerY: Double = 265
    @State private var offlineState: OfflineModeState = OfflineModeState()
    @State private var didApplyInitialNetworkState: Bool = false

    private var offlineMode: Bool {
        offlineState.offlineMode
    }

    @State private var lastCampUpdatedMs: [String: Int64] = [:]
    @State private var lastBroadcastSignatureByCamp: [String: BleCampStateSignature] = [:]
    @State private var pendingOfflineSyncCampIds: Set<String> = []
    @State private var didReceiveInitialCloudSnapshot: Bool = false

    @State private var query: String = ""
    @State private var answer: String = "Ask for the safest camp with open beds, supplies, or tap an emergency prompt below."
    @State private var sourceLabel: String = "Ready"
    @State private var engineNote: String = ""
    @State private var isLoading: Bool = false

    @State private var campPendingDestroy: AidCampRecord?
    @State private var lastDestroyedUndo: DestroyedCampUndo?
    @State private var showResetConfirmation: Bool = false
    @State private var blockedOnlineMessage: String?
    @State private var unstableSignalWarningDetail: String?

    @State private var meshMessages: [MeshChatItem] = []
    @State private var broadcasts: [BaseCampBroadcast] = []
    @State private var dismissedBroadcastIds: Set<String> = []
    @State private var broadcastsMinimized: Bool = false
    @State private var seenCloudBroadcastIds: Set<String> = []
    @State private var didHydrateCloudBroadcasts: Bool = false
    @State private var unreadCommsCount: Int = 0
    @State private var meshDraft: String = ""
    @State private var meshUrgent: Bool = false

    @State private var demoRunning: Bool = false
    @State private var demoElapsedMs: Int = 0
    @State private var demoStepIndex: Int = 0
    @State private var demoBeat: DemoBeat = .action
    @State private var demoFocusTarget: String? = nil
    @State private var expandedProtocolId: String = "proto-cpr"

    public init() {}

    private var rankedRoutes: [RankedCampRoute] {
        SafePathRouter.rankOperationalCamps(
            workerX: workerX,
            workerY: workerY,
            camps: camps,
            dangerWeight: service.dangerWeight
        )
    }

    private var selectedCamp: AidCampRecord? {
        camps.first(where: { $0.id == selectedCampId }) ?? camps.first
    }

    private var connectionToolbarTitle: String {
        if offlineMode { return "Offline" }
        return service.firebaseConfigured ? "Online" : "Local"
    }

    private var connectionToolbarIcon: String {
        if offlineMode { return "wifi.slash" }
        return service.firebaseConfigured ? "wifi" : "icloud.slash"
    }

    public var body: some View {
        TabView(selection: $selectedTab) {
            campsTab
                .tabItem {
                    Label("Camps", systemImage: "map")
                }
                .tag(CrisisTab.camps)

            meshTab
                .tabItem {
                    Label("Mesh", systemImage: "antenna.radiowaves.left.and.right")
                }
                .badge(unreadCommsCount)
                .tag(CrisisTab.mesh)

            fieldAiTab
                .tabItem {
                    Label("Field AI", systemImage: "bubble.left.and.text.bubble.right")
                }
                .tag(CrisisTab.fieldAi)

            protocolsTab
                .tabItem {
                    Label("Protocols", systemImage: "cross.case")
                }
                .tag(CrisisTab.protocols)
        }
        .tint(offlineMode ? CrisisPalette.caution(colorScheme) : CrisisPalette.accent(colorScheme))
        .task(id: demoRunning) {
            await runSynchronizedDemoLoop()
        }
        .onAppear {
            service.refreshOnDeviceAvailability()
            service.prewarmAppleFoundationModels()
            networkMonitor.start()
            startBleMesh()
        }
        .onChange(of: networkMonitor.snapshot) { _, nextSnapshot in
            guard networkMonitor.hasReceivedInitialPath else { return }
            offlineState = NetworkOfflinePolicy.onNetworkChanged(
                current: offlineState,
                snapshot: nextSnapshot
            )
            didApplyInitialNetworkState = true
        }
        .onChange(of: networkMonitor.hasReceivedInitialPath) { _, received in
            guard received, !didApplyInitialNetworkState else { return }
            offlineState = NetworkOfflinePolicy.onNetworkChanged(
                current: offlineState,
                snapshot: networkMonitor.snapshot
            )
            didApplyInitialNetworkState = true
        }
        .onChange(of: selectedTab) { _, nextTab in
            isQueryFocused = false
            isMeshDraftFocused = false
            if nextTab == .mesh {
                unreadCommsCount = 0
            }
            if nextTab == .fieldAi {
                service.refreshOnDeviceAvailability()
                service.prewarmAppleFoundationModels()
            }
        }
        .onChange(of: scenePhase) { _, nextPhase in
            if nextPhase == .active {
                service.refreshOnDeviceAvailability()
                networkMonitor.checkSignalNow()
            }
        }
        .task(id: offlineMode) {
            await syncCloudConnection()
        }
        .onDisappear {
            service.stopObservingCamps(reasonOffline: offlineMode)
            service.stopObservingBroadcasts()
            networkMonitor.stop()
            bleMesh.stop()
        }
        .alert(
            "Online mode unavailable",
            isPresented: Binding(
                get: { blockedOnlineMessage != nil },
                set: { if !$0 { blockedOnlineMessage = nil } }
            )
        ) {
            Button("OK", role: .cancel) {
                blockedOnlineMessage = nil
            }
        } message: {
            Text(blockedOnlineMessage ?? "Turn on Wi-Fi or mobile data to switch to Online mode.")
        }
        .alert(
            "Weak or unstable signal",
            isPresented: Binding(
                get: { unstableSignalWarningDetail != nil },
                set: { if !$0 { unstableSignalWarningDetail = nil } }
            )
        ) {
            Button("Stay Offline", role: .cancel) {
                unstableSignalWarningDetail = nil
            }
            Button("Switch to Online anyway") {
                unstableSignalWarningDetail = nil
                offlineState = NetworkOfflinePolicy.onConfirmOnline(current: offlineState)
                networkMonitor.checkSignalNow()
            }
        } message: {
            Text(
                "\(unstableSignalWarningDetail ?? "Signal appears weak or unstable"). Online mode may not be reliable right now; it may be better to stay in Offline mode with local AI and BLE mesh."
            )
        }
    }

    private func handleConnectionToggle() {
        if offlineMode {
            attemptSwitchToOnline()
        } else {
            offlineState = NetworkOfflinePolicy.onSwitchToOffline(current: offlineState)
        }
    }

    private func attemptSwitchToOnline() {
        switch NetworkOfflinePolicy.evaluateSwitchToOnline(
            current: offlineState,
            snapshot: networkMonitor.snapshot
        ) {
        case .allowed(let nextState):
            offlineState = nextState
            networkMonitor.checkSignalNow()
        case .warnUnstable(let detail):
            unstableSignalWarningDetail = detail
        case .blocked(let reason):
            networkMonitor.checkSignalNow()
            blockedOnlineMessage = reason
        }
    }

    private func startBleMesh() {
        bleMesh.onPacketReceived = { packet in
            handleIncomingBlePacket(packet)
        }
        bleMesh.onTextPacketReceived = { packet in
            handleIncomingBleTextPacket(packet)
        }
        bleMesh.start(initialCamps: camps)
    }

    private func syncCloudConnection() async {
        if offlineMode {
            didReceiveInitialCloudSnapshot = false
            didHydrateCloudBroadcasts = false
            service.stopObservingCamps(reasonOffline: true)
            service.stopObservingBroadcasts()
            return
        }
        await service.bootstrapFirebaseConfig()
        guard !Task.isCancelled, !offlineMode else { return }
        await service.startObservingCamps(seedCamps: CrisisSeedData.initialCamps) { updated in
            applyCloudSnapshot(updated)
        }
        await service.startObservingBroadcasts { cloudBroadcasts in
            applyCloudBroadcasts(cloudBroadcasts)
        }
    }

    private func handleIncomingBleTextPacket(_ packet: BleMeshTextPacket) {
        if packet.isBroadcast {
            let exists = broadcasts.contains {
                $0.id == packet.m
                    || "bc-\(String($0.id.suffix(12)))" == packet.m
                    || ($0.message == packet.txt && $0.timestampMs == packet.t)
            }
            if !exists {
                let relayed = BaseCampBroadcast(
                    id: packet.m,
                    title: "Base Camp Broadcast",
                    message: packet.txt,
                    severity: packet.severityLabel,
                    source: packet.s,
                    timestampMs: packet.t,
                    acknowledged: false,
                    viaBleRelay: true
                )
                broadcasts = Array(([relayed] + broadcasts).prefix(30))
                if selectedTab != .mesh {
                    unreadCommsCount += 1
                }
            }
        } else {
            if !meshMessages.contains(where: { $0.id == packet.m }) {
                let hopsLabel = packet.h == 1 ? "1 hop left" : "\(packet.h) hops left"
                let item = MeshChatItem(
                    id: packet.m,
                    sender: packet.s,
                    text: packet.txt,
                    severity: packet.severityLabel,
                    hops: packet.h,
                    timestampMs: packet.t,
                    isSelf: false,
                    channelLabel: "BLE mesh · \(hopsLabel)"
                )
                meshMessages = Array(([item] + meshMessages).prefix(60))
                if selectedTab != .mesh {
                    unreadCommsCount += 1
                }
            }
        }

        if let relay = packet.relayed() {
            bleMesh.relayTextPacket(relay)
        }
    }

    private func applyCloudBroadcasts(_ cloudBroadcasts: [BaseCampBroadcast]) {
        let bleOnly = broadcasts.filter { local in
            local.viaBleRelay && !cloudBroadcasts.contains { c in
                c.id == local.id || local.id == "bc-\(String(c.id.suffix(12)))"
            }
        }
        broadcasts = Array((cloudBroadcasts + bleOnly).sorted { $0.timestampMs > $1.timestampMs }.prefix(30))

        if !didHydrateCloudBroadcasts {
            for b in cloudBroadcasts {
                seenCloudBroadcastIds.insert(b.id)
            }
            didHydrateCloudBroadcasts = true
            return
        }

        let brandNew = cloudBroadcasts.filter { !seenCloudBroadcastIds.contains($0.id) }
        for b in brandNew {
            seenCloudBroadcastIds.insert(b.id)
            let compact: String
            if !b.title.isEmpty && b.title != "Base Camp Broadcast" {
                compact = "\(b.title): \(b.message)"
            } else {
                compact = b.message
            }
            _ = bleMesh.broadcastTextMessage(
                compact,
                severity: b.severity,
                isBroadcast: true,
                senderOverride: "BASE-HQ",
                messageId: "bc-\(String(b.id.suffix(12)))",
                hopsRemaining: 2,
                timestampMs: b.timestampMs
            )
        }
        if !brandNew.isEmpty && selectedTab != .mesh {
            unreadCommsCount += brandNew.count
        }
    }

    private func sendNearbyMeshMessage(_ rawText: String, urgent: Bool) {
        let cleaned = String(rawText.trimmingCharacters(in: .whitespacesAndNewlines).prefix(BleMeshSpec.maxTextChars))
        guard !cleaned.isEmpty else { return }
        isMeshDraftFocused = false
        let severity = urgent ? "CRITICAL" : "INFO"
        if let packet = bleMesh.broadcastTextMessage(
            cleaned,
            severity: severity,
            isBroadcast: false
        ) {
            let note = bleMesh.peerCount > 0
                ? "Sent over BLE (\(bleMesh.peerCount) nearby)"
                : "Queued on BLE mesh (scanning)"
            let item = MeshChatItem(
                id: packet.m,
                sender: bleMesh.localCallsign,
                text: packet.txt,
                severity: severity,
                hops: packet.h,
                timestampMs: packet.t,
                isSelf: true,
                channelLabel: note
            )
            meshMessages = Array(([item] + meshMessages).prefix(60))
            meshDraft = ""
            meshUrgent = false
        }
    }

    private func formatCommsTime(_ epochMs: Int64) -> String {
        guard epochMs > 0 else { return "Now" }
        let date = Date(timeIntervalSince1970: Double(epochMs) / 1000.0)
        return date.formatted(date: .omitted, time: .shortened)
    }

    private var activeBannerBroadcast: BaseCampBroadcast? {
        broadcasts.first { !$0.acknowledged && !dismissedBroadcastIds.contains($0.id) }
    }

    private func applyCloudSnapshot(_ cloudCamps: [AidCampRecord]) {
        let localById = Dictionary(uniqueKeysWithValues: camps.map { ($0.id, $0) })
        let nowMs = BleMeshPacket.nowEpochMs()
        var merged: [AidCampRecord] = []
        var campsToBridgeToCloud: [AidCampRecord] = []
        var campsToBroadcastOverBle: [(camp: AidCampRecord, isUndo: Bool)] = []

        for remote in cloudCamps {
            guard let local = localById[remote.id] else {
                merged.append(remote)
                lastBroadcastSignatureByCamp[remote.id] = BleCampStateSignature(camp: remote)
                continue
            }

            let isRemoteUndo = (local.status == "DESTROYED" && remote.status != "DESTROYED")
                || remote.latestChangeNote.localizedCaseInsensitiveContains("Undo")
                || remote.latestChangeNote.localizedCaseInsensitiveContains("Reset")

            if pendingOfflineSyncCampIds.contains(remote.id) && local.version >= remote.version && !isRemoteUndo {
                // Keep offline local/BLE mutation and bridge it up to Firestore now that we are online.
                merged.append(local)
                pendingOfflineSyncCampIds.remove(remote.id)
                campsToBridgeToCloud.append(local)
                continue
            }

            if didReceiveInitialCloudSnapshot && remote.version < local.version && !isRemoteUndo {
                // Guard against stale snapshots overwriting an in-flight local edit or BLE bridge write.
                merged.append(local)
                continue
            }

            pendingOfflineSyncCampIds.remove(remote.id)
            merged.append(remote)

            let remoteSig = BleCampStateSignature(camp: remote)
            let localSig = BleCampStateSignature(camp: local)
            let lastSentSig = lastBroadcastSignatureByCamp[remote.id]

            if remoteSig != localSig {
                if didReceiveInitialCloudSnapshot && remoteSig != lastSentSig {
                    campsToBroadcastOverBle.append((camp: remote, isUndo: isRemoteUndo))
                } else {
                    _ = bleMesh.updateReadCache(for: remote, hopsRemaining: 0)
                }
                lastCampUpdatedMs[remote.id] = max(lastCampUpdatedMs[remote.id] ?? 0, nowMs)
            }

            lastBroadcastSignatureByCamp[remote.id] = remoteSig
        }

        if camps != merged {
            camps = merged
        }
        didReceiveInitialCloudSnapshot = true

        for camp in campsToBridgeToCloud {
            Task {
                await service.bridgeMeshCampUpdate(
                    camp,
                    sourceCallsign: bleMesh.localCallsign,
                    isUndo: false
                )
            }
        }

        for item in campsToBroadcastOverBle {
            _ = bleMesh.broadcastCamp(item.camp, isUndo: item.isUndo)
        }
    }

    private func handleIncomingBlePacket(_ packet: BleMeshPacket) {
        guard let idx = camps.firstIndex(where: { $0.id == packet.id }) else { return }
        let current = camps[idx]
        let result = BleMeshMergeEngine.merge(
            packet: packet,
            into: current,
            localLastUpdatedMs: lastCampUpdatedMs[packet.id] ?? 0
        )
        guard result.accepted else { return }

        camps[idx] = result.updatedCamp
        lastCampUpdatedMs[packet.id] = result.updatedTimestampMs
        lastBroadcastSignatureByCamp[packet.id] = BleCampStateSignature(camp: result.updatedCamp)

        if let relay = result.relayPacket {
            // relayPacket already updates latestReadPayload on the radio driver
            bleMesh.relayPacket(relay)
        } else {
            // h == 0: cache latest state with h=0 and mark m seen without minting a synthetic h=3 packet
            _ = bleMesh.updateReadCache(for: result.updatedCamp, hopsRemaining: 0)
        }

        if offlineMode {
            if result.stateChanged {
                pendingOfflineSyncCampIds.insert(packet.id)
            }
        } else if result.stateChanged {
            Task {
                await service.bridgeMeshCampUpdate(
                    result.updatedCamp,
                    sourceCallsign: packet.s,
                    isUndo: packet.u == 1
                )
            }
        }
    }

    private func adjustBeds(campId: String, delta: Int) {
        guard let idx = camps.firstIndex(where: { $0.id == campId }) else { return }
        let latest = camps[idx]
        guard latest.status != "DESTROYED" else { return }
        let clamped = max(0, min(latest.totalBeds, latest.availableBeds + delta))
        guard clamped != latest.availableBeds else { return }

        let updated = HybridAiService.applyingBedChange(to: latest, newBeds: clamped)
        camps[idx] = updated
        lastCampUpdatedMs[updated.id] = BleMeshPacket.nowEpochMs()
        lastBroadcastSignatureByCamp[updated.id] = BleCampStateSignature(camp: updated)

        // Always broadcast over BLE mesh (both online and offline)
        _ = bleMesh.broadcastCamp(updated, isUndo: false)

        if offlineMode {
            pendingOfflineSyncCampIds.insert(updated.id)
        } else {
            Task { await service.updateCampBeds(updated, newBeds: updated.availableBeds) }
        }
    }

    private func confirmDestroyCamp(_ target: AidCampRecord) {
        guard let idx = camps.firstIndex(where: { $0.id == target.id }) else {
            campPendingDestroy = nil
            return
        }
        let latest = camps[idx]
        let alertId = HybridAiService.makeDestroyAlertId()
        let destroyed = HybridAiService.applyingDestroyedState(to: latest)
        camps[idx] = destroyed
        lastDestroyedUndo = DestroyedCampUndo(camp: latest, alertId: alertId)
        campPendingDestroy = nil
        lastCampUpdatedMs[destroyed.id] = BleMeshPacket.nowEpochMs()
        lastBroadcastSignatureByCamp[destroyed.id] = BleCampStateSignature(camp: destroyed)

        // Always broadcast over BLE mesh (both online and offline)
        _ = bleMesh.broadcastCamp(destroyed, isUndo: false)

        if offlineMode {
            pendingOfflineSyncCampIds.insert(destroyed.id)
        } else {
            Task { await service.broadcastCampDestroyed(destroyed, alertId: alertId) }
        }
    }

    private func undoLastDestroy(_ undo: DestroyedCampUndo) {
        let currentVersion = camps.first(where: { $0.id == undo.camp.id })?.version
        let restored = HybridAiService.applyingRestoredState(
            from: undo.camp,
            currentVersion: currentVersion
        )

        withAnimation(reduceMotion ? nil : .default) {
            if let idx = camps.firstIndex(where: { $0.id == restored.id }) {
                camps[idx] = restored
            }
            lastDestroyedUndo = nil
        }

        lastCampUpdatedMs[restored.id] = BleMeshPacket.nowEpochMs()
        lastBroadcastSignatureByCamp[restored.id] = BleCampStateSignature(camp: restored)

        // Always broadcast undo override (u=1) over BLE mesh (both online and offline)
        _ = bleMesh.broadcastCamp(restored, isUndo: true)

        if offlineMode {
            pendingOfflineSyncCampIds.insert(restored.id)
        } else {
            Task { await service.restoreCamp(restored, alertId: undo.alertId) }
        }
    }

    private func resetDemoScenario() {
        demoRunning = false
        demoFocusTarget = nil
        let resetCamps = HybridAiService.buildingResetCamps(
            currentCamps: camps,
            seedCamps: CrisisSeedData.initialCamps
        )
        let nowMs = BleMeshPacket.nowEpochMs()

        withAnimation(reduceMotion ? nil : .default) {
            workerX = SectorMeridianMapData.workerPoint.x
            workerY = SectorMeridianMapData.workerPoint.y
            selectedCampId = "camp-east"
            campPendingDestroy = nil
            lastDestroyedUndo = nil
            camps = resetCamps
        }

        for camp in resetCamps {
            lastCampUpdatedMs[camp.id] = nowMs
            lastBroadcastSignatureByCamp[camp.id] = BleCampStateSignature(camp: camp)
            _ = bleMesh.broadcastCamp(camp, isUndo: true)
            if offlineMode {
                pendingOfflineSyncCampIds.insert(camp.id)
            } else {
                pendingOfflineSyncCampIds.remove(camp.id)
            }
        }

        if !offlineMode {
            Task { await service.resetDemoInCloud(resetCamps) }
        }
    }

    @ViewBuilder
    private var syncStatusBannerRow: some View {
        if offlineMode {
            Label(
                offlineState.autoOfflineReason.map { "\($0) · Offline mode active" } ?? "Offline mode active",
                systemImage: "wifi.slash"
            )
                .font(.footnote.weight(.medium))
                .foregroundStyle(CrisisPalette.caution(colorScheme))
        } else {
            switch service.syncStatus {
            case .unconfigured(let reason):
                Label(reason, systemImage: "icloud.slash")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(CrisisPalette.caution(colorScheme))
            case .offline:
                Label("Offline mode active", systemImage: "wifi.slash")
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(CrisisPalette.caution(colorScheme))
            case .connecting:
                HStack(spacing: 8) {
                    ProgressView()
                        .controlSize(.small)
                    Text("Connecting to cloud sync...")
                        .font(.footnote)
                        .foregroundStyle(.secondary)
                }
            case .synced:
                HStack(spacing: 8) {
                    Circle()
                        .fill(CrisisPalette.safe(colorScheme))
                        .frame(width: 7, height: 7)
                    Text(
                        service.lastSyncedAt.map {
                            "Cloud synced · \($0.formatted(date: .omitted, time: .shortened))"
                        } ?? "Cloud synced"
                    )
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(CrisisPalette.safe(colorScheme))
                }
            case .error(let message):
                HStack(alignment: .top, spacing: 10) {
                    VStack(alignment: .leading, spacing: 2) {
                        Label("Cloud sync error", systemImage: "exclamationmark.triangle")
                            .font(.footnote.weight(.semibold))
                            .foregroundStyle(CrisisPalette.hazard(colorScheme))
                        Text(message)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    Spacer()
                    Button("Retry") {
                        Task { await syncCloudConnection() }
                    }
                    .font(.footnote.weight(.semibold))
                }
            }
        }
    }

    @ViewBuilder
    private var bleMeshStatusRow: some View {
        let tone: Color = {
            if bleMesh.peerCount > 0 {
                return CrisisPalette.safe(colorScheme)
            }
            if bleMesh.isActive {
                return CrisisPalette.accent(colorScheme)
            }
            if bleMesh.bleStatus.contains("unauthorized") || bleMesh.bleStatus.contains("off") {
                return CrisisPalette.caution(colorScheme)
            }
            return .secondary
        }()

        VStack(alignment: .leading, spacing: 2) {
            HStack(spacing: 8) {
                Image(systemName: bleMesh.isActive ? "dot.radiowaves.left.and.right" : "antenna.radiowaves.left.and.right.slash")
                    .font(.footnote)
                    .foregroundStyle(tone)
                Text(bleMesh.bleStatus)
                    .font(.footnote.weight(.medium))
                    .foregroundStyle(tone)
            }
            if let event = bleMesh.lastMeshEvent {
                Text(event)
                    .font(.caption2.monospaced())
                    .foregroundStyle(.secondary)
            }
        }
    }

    // MARK: - Camps Tab (Best Route, Selected Camp Actions, Sector Camps)

    private var campsTab: some View {
        NavigationStack {
            ScrollViewReader { proxy in
                campsList
                    .onChange(of: demoFocusTarget) { _, target in
                        scrollDemoTarget(target, in: .camps, proxy: proxy)
                    }
                    .onAppear {
                        scrollDemoTarget(demoFocusTarget, in: .camps, proxy: proxy)
                    }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if demoRunning {
                    demoPlaybackBanner
                }
            }
            #if os(iOS)
            .listStyle(.insetGrouped)
            .navigationBarTitleDisplayMode(.inline)
            #else
            .listStyle(.inset)
            #endif
            .navigationTitle("Crisis Connection")
            .toolbar {
                ToolbarItemGroup(placement: .automatic) {
                    Button {
                        togglePlayDemo()
                    } label: {
                        Label(
                            demoRunning ? "Stop" : "Demo",
                            systemImage: demoRunning ? "stop.fill" : "play.fill"
                        )
                    }
                    .tint(demoRunning ? CrisisPalette.hazard(colorScheme) : CrisisPalette.accent(colorScheme))
                    .accessibilityLabel(demoRunning ? "Stop demo" : "Play demo")
                    .help(demoRunning ? "Stop automated feature demo" : "Play synchronized 1:00 mobile demo")

                    Button {
                        showResetConfirmation = true
                    } label: {
                        Image(systemName: "arrow.counterclockwise")
                    }
                    .accessibilityLabel("Reset demo")
                    .help("Reset demo scenario")

                    Button {
                        handleConnectionToggle()
                    } label: {
                        Label(connectionToolbarTitle, systemImage: connectionToolbarIcon)
                    }
                    .accessibilityLabel(
                        offlineMode
                            ? (service.firebaseConfigured ? "Switch to Online" : "Switch to Local")
                            : "Switch to Offline"
                    )
                }
            }
            .confirmationDialog(
                "Report \(campPendingDestroy?.code ?? "camp") destroyed",
                isPresented: Binding(
                    get: { campPendingDestroy != nil },
                    set: { if !$0 { campPendingDestroy = nil } }
                ),
                titleVisibility: .visible
            ) {
                if let target = campPendingDestroy {
                    Button("Confirm destroy \(target.code)", role: .destructive) {
                        confirmDestroyCamp(target)
                    }
                }
                Button("Cancel", role: .cancel) {
                    campPendingDestroy = nil
                }
            } message: {
                Text("This marks the camp inoperable, zeros open beds, and recalculates evacuation routes.")
            }
        }
        .confirmationDialog(
            "Reset demo scenario?",
            isPresented: $showResetConfirmation,
            titleVisibility: .visible
        ) {
            Button("Reset demo", role: .destructive) {
                resetDemoScenario()
            }
            Button("Cancel", role: .cancel) {}
        } message: {
            Text("Restores all aid camps, open beds, and your map position to initial defaults.")
        }
    }

    private var campsList: some View {
            List {
                Section {
                    syncStatusBannerRow
                        .id("map_overview")
                    bleMeshStatusRow
                }

                if let banner = activeBannerBroadcast {
                    Section {
                        HStack(alignment: .top, spacing: 10) {
                            Image(systemName: "megaphone.fill")
                                .foregroundStyle(
                                    banner.severity == "CRITICAL"
                                        ? CrisisPalette.hazard(colorScheme)
                                        : (banner.severity == "WARNING"
                                            ? CrisisPalette.caution(colorScheme)
                                            : CrisisPalette.accent(colorScheme))
                                )
                                .padding(.top, 2)
                            Button {
                                selectedTab = .mesh
                            } label: {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("\(banner.title) · \(banner.viaBleRelay ? "BLE relay" : "Base Camp")")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(
                                            banner.severity == "CRITICAL"
                                                ? CrisisPalette.hazard(colorScheme)
                                                : (banner.severity == "WARNING"
                                                    ? CrisisPalette.caution(colorScheme)
                                                    : CrisisPalette.accent(colorScheme))
                                        )
                                    Text(banner.message)
                                        .font(.footnote)
                                        .foregroundStyle(.primary)
                                        .multilineTextAlignment(.leading)
                                }
                            }
                            .buttonStyle(.plain)
                            Spacer(minLength: 4)
                            Button {
                                dismissedBroadcastIds.insert(banner.id)
                            } label: {
                                Image(systemName: "xmark")
                                    .font(.caption.weight(.semibold))
                                    .foregroundStyle(.secondary)
                            }
                            .buttonStyle(.plain)
                            .accessibilityLabel("Dismiss broadcast")
                        }
                    }
                }

                if let undo = lastDestroyedUndo {
                    Section {
                        HStack {
                            Text("\(undo.camp.name) marked destroyed")
                                .font(.footnote)
                            Spacer()
                            Button("Undo") {
                                undoLastDestroy(undo)
                            }
                            .font(.footnote.weight(.semibold))
                        }
                    }
                }

                Section("Sector map") {
                    SectorMiniMapView(
                        camps: camps,
                        optimalRoute: rankedRoutes.first,
                        selectedCampId: $selectedCampId,
                        workerX: $workerX,
                        workerY: $workerY,
                        dangerWeight: service.dangerWeight
                    )
                    .listRowInsets(EdgeInsets(top: 8, leading: 10, bottom: 8, trailing: 10))
                }

                if let best = rankedRoutes.first {
                    Section("Best evacuation camp") {
                        VStack(alignment: .leading, spacing: 8) {
                            HStack(alignment: .firstTextBaseline) {
                                Text(best.camp.name)
                                    .font(.headline)
                                Spacer()
                                Text("\(best.etaMinutes) min")
                                    .font(.subheadline.monospaced().monospacedDigit())
                                    .foregroundStyle(CrisisPalette.safe(colorScheme))
                            }
                            HStack(spacing: 16) {
                                Label("\(best.distanceKm) km", systemImage: "point.topleft.down.to.point.bottomright.curvepath")
                                Text("\(best.camp.availableBeds) open beds")
                                    .foregroundStyle(CrisisPalette.safe(colorScheme))
                                Spacer()
                                Text("Safety \(best.camp.safetyLevel)/10")
                                    .foregroundStyle(.secondary)
                            }
                            .font(.caption.monospaced().monospacedDigit())
                        }
                        .padding(.vertical, 4)
                        .id("optimal_route")
                        .listRowBackground(demoRowHighlight(for: "optimal_route"))
                    }
                }

                if let current = selectedCamp {
                    Section("Selected camp: \(current.code)") {
                        VStack(alignment: .leading, spacing: 10) {
                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(current.name)
                                        .font(.headline)
                                    Text(current.sector)
                                        .font(.caption)
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                CampStatusBadgeView(status: current.status)
                            }

                            HStack {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text("Open beds")
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                    Text("\(current.availableBeds)/\(current.totalBeds)")
                                        .font(.subheadline.monospaced().monospacedDigit())
                                }
                                Spacer()
                                VStack(alignment: .trailing, spacing: 2) {
                                    Text("Safety")
                                        .font(.caption2)
                                        .foregroundStyle(.secondary)
                                    Text("\(current.safetyLevel)/10")
                                        .font(.subheadline.monospaced().monospacedDigit())
                                }
                            }
                        }
                        .padding(.vertical, 4)
                        .id("selected_camp_controls")
                        .listRowBackground(demoRowHighlight(for: "selected_camp_controls"))

                        if current.status != "DESTROYED" {
                            Stepper(
                                onIncrement: current.availableBeds < current.totalBeds ? {
                                    adjustBeds(campId: current.id, delta: 1)
                                } : nil,
                                onDecrement: current.availableBeds > 0 ? {
                                    adjustBeds(campId: current.id, delta: -1)
                                } : nil
                            ) {
                                Text("Adjust open beds")
                                    .font(.subheadline)
                            }
                            .frame(minHeight: 44)
                        }

                        if current.status != "DESTROYED" && !current.isMainBase {
                            Button(role: .destructive) {
                                campPendingDestroy = current
                            } label: {
                                Label("Report camp destroyed", systemImage: "exclamationmark.octagon")
                                    .frame(minHeight: 44)
                            }
                            .id("camp_destroy_control")
                            .listRowBackground(demoRowHighlight(for: "camp_destroy_control"))
                        }
                    }
                }

                Section("Sector aid camps") {
                    ForEach(camps) { camp in
                        Button {
                            selectedCampId = camp.id
                        } label: {
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(camp.name)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundStyle(.primary)
                                    Text("\(camp.code) · Safety \(camp.safetyLevel)/10")
                                        .font(.caption.monospaced())
                                        .foregroundStyle(.secondary)
                                }
                                Spacer()
                                Text(camp.status == "DESTROYED" ? "Destroyed" : "\(camp.availableBeds) beds")
                                    .font(.caption.monospaced().monospacedDigit())
                                    .foregroundStyle(
                                        camp.status == "DESTROYED"
                                            ? CrisisPalette.hazard(colorScheme)
                                            : (camp.availableBeds <= 5
                                                ? CrisisPalette.caution(colorScheme)
                                                : CrisisPalette.safe(colorScheme))
                                    )
                            }
                            .frame(minHeight: 44)
                        }
                        .id(camp.id == "camp-east" ? "camps_list" : camp.id)
                        .listRowBackground(camp.id == "camp-east" ? demoRowHighlight(for: "camps_list") : nil)
                    }
                }
            }
    }

    // MARK: - Field AI Tab (Clean Triage)

    private var fieldAiTab: some View {
        NavigationStack {
            ScrollViewReader { proxy in
            List {
                Section("AI engine status") {
                    VStack(alignment: .leading, spacing: 6) {
                        HStack(spacing: 8) {
                            Circle()
                                .fill(
                                    service.appleFoundationModelsReady
                                        ? CrisisPalette.safe(colorScheme)
                                        : CrisisPalette.caution(colorScheme)
                                )
                                .frame(width: 8, height: 8)
                            Text(
                                service.appleFoundationModelsReady
                                    ? "Apple Foundation Models ready"
                                    : "Apple Foundation Models unavailable"
                            )
                            .font(.subheadline.weight(.semibold))
                            Spacer()
                            Text(offlineMode ? "Offline strict" : service.cloudModelName)
                                .font(.caption.monospaced())
                                .foregroundStyle(
                                    offlineMode
                                        ? CrisisPalette.caution(colorScheme)
                                        : CrisisPalette.accent(colorScheme)
                                )
                        }
                        Text(service.localAiStatusDetail)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        HStack(spacing: 12) {
                            Button("Refresh status") {
                                service.refreshOnDeviceAvailability()
                                service.prewarmAppleFoundationModels()
                            }
                            .font(.caption.weight(.semibold))
                            if offlineMode && !service.appleFoundationModelsReady {
                                Button("Go Online for Cloud Gemini") {
                                    attemptSwitchToOnline()
                                }
                                .font(.caption.weight(.semibold))
                            }
                        }
                        .padding(.top, 2)
                    }
                    .padding(.vertical, 2)
                    .id("offline_ai_engine")
                    .listRowBackground(demoRowHighlight(for: "offline_ai_engine"))
                }

                Section("Quick triage prompts") {
                    ForEach([
                        "Safest camp with open beds right now",
                        "Adult unresponsive and not breathing, give CPR steps",
                        "Severe leg bleeding, tourniquet steps and trauma camp"
                    ], id: \.self) { sample in
                        Button {
                            runQuery(sample)
                        } label: {
                            Text(sample)
                                .font(.subheadline)
                                .foregroundStyle(.primary)
                                .frame(minHeight: 44, alignment: .leading)
                        }
                    }
                }

                Section("Query") {
                    TextField("Ask about camps, beds, CPR, or trauma", text: $query, axis: .vertical)
                        .lineLimit(2...5)
                        .focused($isQueryFocused)
                        .id("field_ai_input")
                        .listRowBackground(demoRowHighlight(for: "field_ai_input"))

                    Button {
                        runQuery(query)
                    } label: {
                        HStack {
                            Spacer()
                            if isLoading {
                                ProgressView()
                                    .padding(.trailing, 6)
                            }
                            Text(isLoading ? "Working..." : "Send query")
                                .fontWeight(.semibold)
                            Spacer()
                        }
                        .frame(minHeight: 44)
                    }
                    .disabled(isLoading || query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }

                Section("Response") {
                    VStack(alignment: .leading, spacing: 8) {
                        HStack(spacing: 6) {
                            Circle()
                                .fill(
                                    sourceLabel.hasPrefix("On-device")
                                        ? CrisisPalette.safe(colorScheme)
                                        : (sourceLabel.hasPrefix("Cloud")
                                            ? CrisisPalette.accent(colorScheme)
                                            : CrisisPalette.caution(colorScheme))
                                )
                                .frame(width: 7, height: 7)
                            Text(sourceLabel)
                                .font(.caption.monospaced().weight(.semibold))
                                .foregroundStyle(.secondary)
                        }
                        if !engineNote.isEmpty {
                            Text(engineNote)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        } else {
                            Text(service.localAiStatusDetail)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        Text(answer)
                            .font(.body)
                    }
                    .padding(.vertical, 4)
                    .id("field_ai_response")
                    .listRowBackground(demoRowHighlight(for: "field_ai_response"))
                }
            }
            .onChange(of: demoFocusTarget) { _, target in
                scrollDemoTarget(target, in: .fieldAi, proxy: proxy)
            }
            .onAppear {
                scrollDemoTarget(demoFocusTarget, in: .fieldAi, proxy: proxy)
            }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if demoRunning {
                    demoPlaybackBanner
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .simultaneousGesture(
                DragGesture(minimumDistance: 20)
                    .onEnded { value in
                        if value.translation.height > 28
                            && abs(value.translation.height) > abs(value.translation.width) {
                            isQueryFocused = false
                        }
                    }
            )
            #if os(iOS)
            .listStyle(.insetGrouped)
            .navigationBarTitleDisplayMode(.inline)
            #else
            .listStyle(.inset)
            #endif
            .navigationTitle("Field AI")
            .toolbar {
                ToolbarItemGroup(placement: .automatic) {
                    Button {
                        togglePlayDemo()
                    } label: {
                        Label(
                            demoRunning ? "Stop" : "Demo",
                            systemImage: demoRunning ? "stop.fill" : "play.fill"
                        )
                    }
                    .tint(demoRunning ? CrisisPalette.hazard(colorScheme) : CrisisPalette.accent(colorScheme))
                    .accessibilityLabel(demoRunning ? "Stop demo" : "Play demo")
                    .help(demoRunning ? "Stop automated feature demo" : "Play synchronized 1:00 mobile demo")

                    Button {
                        handleConnectionToggle()
                    } label: {
                        Label(connectionToolbarTitle, systemImage: connectionToolbarIcon)
                    }
                }
                #if os(iOS)
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("Done") {
                        isQueryFocused = false
                    }
                }
                #endif
            }
        }
    }

    // MARK: - Mesh Comms & Base Camp Broadcasts Tab

    private var meshTab: some View {
        NavigationStack {
            ScrollViewReader { proxy in
            List {
                Section {
                    syncStatusBannerRow
                        .id("mesh_top")
                    bleMeshStatusRow
                }

                Section {
                    if broadcastsMinimized {
                        if let latest = broadcasts.first {
                            Text("\(latest.title): \(latest.message)")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .lineLimit(1)
                                .id("mesh_broadcasts_anchor")
                                .listRowBackground(demoRowHighlight(for: "mesh_cleanup_controls"))
                        } else {
                            Text("Minimized · No active broadcasts")
                                .font(.caption)
                                .foregroundStyle(.secondary)
                                .id("mesh_broadcasts_anchor")
                                .listRowBackground(demoRowHighlight(for: "mesh_cleanup_controls"))
                        }
                    } else {
                        Text(
                            offlineMode
                                ? "Offline: Base Camp broadcasts arrive automatically if a nearby online phone relays them over BLE."
                                : "Online: Receiving live Base Camp Command dispatches and automatically relaying them over BLE to nearby offline phones."
                        )
                        .font(.caption)
                        .foregroundStyle(.secondary)
                        .id("mesh_broadcasts_anchor")
                        .listRowBackground(demoRowHighlight(forAny: ["broadcast_dispatch", "broadcast_history"]))

                        if broadcasts.isEmpty {
                            Text("No active Base Camp broadcasts.")
                                .font(.footnote)
                                .foregroundStyle(.secondary)
                        } else {
                            ForEach(broadcasts.prefix(6)) { b in
                                let tone: Color = {
                                    switch b.severity {
                                    case "CRITICAL": return CrisisPalette.hazard(colorScheme)
                                    case "WARNING": return CrisisPalette.caution(colorScheme)
                                    default: return CrisisPalette.accent(colorScheme)
                                    }
                                }()
                                VStack(alignment: .leading, spacing: 5) {
                                    HStack {
                                        Text(b.severity)
                                            .font(.caption2.weight(.bold))
                                            .foregroundStyle(tone)
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(tone.opacity(0.14))
                                            .clipShape(RoundedRectangle(cornerRadius: 4))
                                        Spacer()
                                        Text("\(b.viaBleRelay ? "BLE relay" : "Cloud") · \(formatCommsTime(b.timestampMs))")
                                            .font(.caption2.monospacedDigit())
                                            .foregroundStyle(.secondary)
                                    }
                                    Text(b.title)
                                        .font(.subheadline.weight(.semibold))
                                        .lineLimit(2)
                                    Text(b.message)
                                        .font(.footnote)
                                        .foregroundStyle(.secondary)
                                }
                                .padding(.vertical, 3)
                            }
                        }
                    }
                } header: {
                    HStack {
                        Text(broadcasts.isEmpty ? "Base Camp Broadcasts" : "Base Camp Broadcasts (\(broadcasts.count))")
                        Spacer()
                        Button {
                            withAnimation(reduceMotion ? nil : .default) {
                                broadcastsMinimized.toggle()
                            }
                        } label: {
                            Label(
                                broadcastsMinimized ? "Expand" : "Minimize",
                                systemImage: broadcastsMinimized ? "chevron.down" : "chevron.up"
                            )
                            .font(.caption2.weight(.medium))
                            .textCase(nil)
                        }
                        .buttonStyle(.plain)
                        .foregroundStyle(CrisisPalette.accent(colorScheme))
                    }
                }

                Section("Message nearby mesh (BLE)") {
                    Picker("Priority", selection: $meshUrgent) {
                        Text("Info").tag(false)
                        Text("Urgent").tag(true)
                    }
                    .pickerStyle(.segmented)

                    ForEach(["Need medical backup", "Route clear ahead", "Holding at safe camp"], id: \.self) { preset in
                        Button {
                            sendNearbyMeshMessage(preset, urgent: meshUrgent)
                        } label: {
                            HStack {
                                Text(preset)
                                    .font(.subheadline)
                                Spacer()
                                Image(systemName: "arrow.up.circle")
                                    .foregroundStyle(CrisisPalette.accent(colorScheme))
                            }
                        }
                        .frame(minHeight: 38)
                    }

                    VStack(alignment: .leading, spacing: 6) {
                        TextField("Short update for nearby responders", text: $meshDraft, axis: .vertical)
                            .lineLimit(1...3)
                            .focused($isMeshDraftFocused)
                            .onChange(of: meshDraft) { _, newVal in
                                if newVal.count > BleMeshSpec.maxTextChars {
                                    meshDraft = String(newVal.prefix(BleMeshSpec.maxTextChars))
                                }
                            }
                        HStack {
                            Text("\(meshDraft.count)/\(BleMeshSpec.maxTextChars)")
                                .font(.caption2.monospacedDigit())
                                .foregroundStyle(
                                    meshDraft.count >= BleMeshSpec.maxTextChars
                                        ? CrisisPalette.caution(colorScheme)
                                        : .secondary
                                )
                            Spacer()
                            Button {
                                sendNearbyMeshMessage(meshDraft, urgent: meshUrgent)
                            } label: {
                                Label(
                                    bleMesh.peerCount > 0
                                        ? "Send (\(bleMesh.peerCount) nearby)"
                                        : "Send to nearby",
                                    systemImage: "paperplane.fill"
                                )
                                .font(.subheadline.weight(.semibold))
                            }
                            .buttonStyle(.borderedProminent)
                            .disabled(meshDraft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                        }
                    }
                    .padding(.vertical, 2)
                    .id("mesh_composer")
                    .listRowBackground(demoRowHighlight(for: "mesh_composer"))
                }

                Section {
                    if meshMessages.isEmpty {
                        Text("No nearby mesh messages yet. Messages hop up to 3 nearby Android, iOS, or Web Bluetooth devices without internet.")
                            .font(.footnote)
                            .foregroundStyle(.secondary)
                            .id("mesh_chat_feed")
                    } else {
                        ForEach(meshMessages) { msg in
                            let accent: Color = {
                                if msg.severity == "CRITICAL" { return CrisisPalette.hazard(colorScheme) }
                                if msg.severity == "WARNING" { return CrisisPalette.caution(colorScheme) }
                                return msg.isSelf ? CrisisPalette.safe(colorScheme) : CrisisPalette.accent(colorScheme)
                            }()
                            VStack(alignment: .leading, spacing: 4) {
                                HStack(spacing: 6) {
                                    if msg.isSelf {
                                        Text("YOU")
                                            .font(.caption2.weight(.bold))
                                            .foregroundStyle(CrisisPalette.safe(colorScheme))
                                            .padding(.horizontal, 6)
                                            .padding(.vertical, 2)
                                            .background(CrisisPalette.safe(colorScheme).opacity(0.16))
                                            .clipShape(RoundedRectangle(cornerRadius: 4))
                                    }
                                    Text(msg.sender)
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(accent)
                                    Spacer()
                                    Text(formatCommsTime(msg.timestampMs))
                                        .font(.caption2.monospacedDigit())
                                        .foregroundStyle(.secondary)
                                }
                                Text(msg.text)
                                    .font(.body)
                                Text("\(msg.severity) · \(msg.channelLabel)")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                            }
                            .padding(.vertical, 2)
                            .id(msg.id == meshMessages.first?.id ? "mesh_chat_feed" : msg.id)
                            .listRowBackground(msg.id == meshMessages.first?.id ? demoRowHighlight(for: "mesh_chat_feed") : nil)
                        }
                    }
                } header: {
                    HStack {
                        Text(meshMessages.isEmpty ? "Nearby mesh chat" : "Nearby mesh chat (\(meshMessages.count))")
                        Spacer()
                        if !meshMessages.isEmpty {
                            Button(role: .destructive) {
                                meshMessages.removeAll()
                            } label: {
                                Label("Clear chat", systemImage: "trash")
                                    .font(.caption.weight(.semibold))
                                    .textCase(nil)
                                    .foregroundStyle(CrisisPalette.hazard(colorScheme))
                                    .padding(.horizontal, 10)
                                    .padding(.vertical, 5)
                                    .background(CrisisPalette.hazard(colorScheme).opacity(0.14))
                                    .overlay(
                                        RoundedRectangle(cornerRadius: 8)
                                            .stroke(CrisisPalette.hazard(colorScheme).opacity(0.45), lineWidth: 1)
                                    )
                                    .clipShape(RoundedRectangle(cornerRadius: 8))
                            }
                            .buttonStyle(.plain)
                        }
                    }
                }
            }
            .onChange(of: demoFocusTarget) { _, target in
                scrollDemoTarget(target, in: .mesh, proxy: proxy)
            }
            .onAppear {
                scrollDemoTarget(demoFocusTarget, in: .mesh, proxy: proxy)
            }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if demoRunning {
                    demoPlaybackBanner
                }
            }
            .scrollDismissesKeyboard(.interactively)
            .simultaneousGesture(
                DragGesture(minimumDistance: 20)
                    .onEnded { value in
                        if value.translation.height > 28
                            && abs(value.translation.height) > abs(value.translation.width) {
                            isMeshDraftFocused = false
                        }
                    }
            )
            #if os(iOS)
            .listStyle(.insetGrouped)
            .navigationBarTitleDisplayMode(.inline)
            #else
            .listStyle(.inset)
            #endif
            .navigationTitle("Mesh Comms")
            .toolbar {
                ToolbarItem(placement: .automatic) {
                    Button {
                        togglePlayDemo()
                    } label: {
                        Label(
                            demoRunning ? "Stop" : "Demo",
                            systemImage: demoRunning ? "stop.fill" : "play.fill"
                        )
                    }
                    .tint(demoRunning ? CrisisPalette.hazard(colorScheme) : CrisisPalette.accent(colorScheme))
                }
                ToolbarItem(placement: .automatic) {
                    Button {
                        handleConnectionToggle()
                    } label: {
                        Label(connectionToolbarTitle, systemImage: connectionToolbarIcon)
                    }
                }
                #if os(iOS)
                ToolbarItemGroup(placement: .keyboard) {
                    Spacer()
                    Button("Done") {
                        isMeshDraftFocused = false
                    }
                }
                #endif
            }
        }
    }

    // MARK: - Offline Protocols Tab

    private var protocolsTab: some View {
        NavigationStack {
            ScrollViewReader { proxy in
            List {
                ForEach(CrisisSeedData.protocols) { proto in
                    DisclosureGroup(
                        isExpanded: Binding(
                            get: { expandedProtocolId == proto.id },
                            set: { expanded in
                                expandedProtocolId = expanded ? proto.id : ""
                            }
                        )
                    ) {
                        VStack(alignment: .leading, spacing: 10) {
                            Text(proto.summary)
                                .font(.subheadline)
                                .foregroundStyle(.secondary)

                            ForEach(Array(proto.steps.enumerated()), id: \.offset) { idx, step in
                                Text("\(idx + 1). \(step)")
                                    .font(.body)
                            }

                            if !proto.warnings.isEmpty {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text("Critical warnings")
                                        .font(.caption.weight(.semibold))
                                        .foregroundStyle(CrisisPalette.caution(colorScheme))
                                    ForEach(proto.warnings, id: \.self) { warning in
                                        Text("• \(warning)")
                                            .font(.caption)
                                            .foregroundStyle(.secondary)
                                    }
                                }
                                .padding(10)
                                .frame(maxWidth: .infinity, alignment: .leading)
                                .background(CrisisPalette.caution(colorScheme).opacity(0.12))
                                .clipShape(RoundedRectangle(cornerRadius: 8))
                                .id(proto.id == "proto-cpr" ? "protocol_cpr_warnings" : "\(proto.id)-warnings")
                            }
                        }
                        .padding(.vertical, 6)
                    } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(proto.title)
                                    .font(.subheadline.weight(.medium))
                                Text(proto.category)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            Text(proto.severity.capitalized)
                                .font(.caption)
                                .foregroundStyle(
                                    proto.severity == "CRITICAL"
                                        ? CrisisPalette.hazard(colorScheme)
                                        : (proto.severity == "HIGH"
                                            ? CrisisPalette.caution(colorScheme)
                                            : .secondary)
                                )
                        }
                        .frame(minHeight: 44)
                    }
                    .id(proto.id == "proto-cpr" ? "protocol_cpr" : proto.id)
                    .listRowBackground(
                        demoRowHighlight(forAny: proto.id == "proto-cpr" ? ["protocol_cpr", "protocol_cpr_warnings"] : [])
                    )
                }
            }
            .onChange(of: demoFocusTarget) { _, target in
                scrollDemoTarget(target, in: .protocols, proxy: proxy)
            }
            .onAppear {
                scrollDemoTarget(demoFocusTarget, in: .protocols, proxy: proxy)
            }
            }
            .safeAreaInset(edge: .bottom, spacing: 0) {
                if demoRunning {
                    demoPlaybackBanner
                }
            }
            #if os(iOS)
            .listStyle(.insetGrouped)
            .navigationBarTitleDisplayMode(.inline)
            #else
            .listStyle(.inset)
            #endif
            .navigationTitle("Protocols")
            .toolbar {
                ToolbarItem(placement: .automatic) {
                    Button {
                        togglePlayDemo()
                    } label: {
                        Label(
                            demoRunning ? "Stop" : "Demo",
                            systemImage: demoRunning ? "stop.fill" : "play.fill"
                        )
                    }
                    .tint(demoRunning ? CrisisPalette.hazard(colorScheme) : CrisisPalette.accent(colorScheme))
                }
            }
        }
    }

    // MARK: - Synchronized 1:00 Mobile Field Responder Demo (Bottom-Docked + Two-Beat Auto-Scroll)

    private func demoRowHighlight(for targetId: String) -> Color? {
        demoRowHighlight(forAny: [targetId])
    }

    private func demoRowHighlight(forAny targets: [String]) -> Color? {
        guard demoRunning, let active = demoFocusTarget, targets.contains(active) else { return nil }
        let tone = demoBeat == .effect
            ? CrisisPalette.safe(colorScheme)
            : CrisisPalette.accent(colorScheme)
        return tone.opacity(0.11)
    }

    private func scrollDemoTarget(_ target: String?, in tab: CrisisTab, proxy: ScrollViewProxy) {
        guard demoRunning, let target, selectedTab == tab else { return }
        let resolvedId: String?
        let anchor: UnitPoint
        switch tab {
        case .camps:
            switch target {
            case "map_overview", "offline_status":
                resolvedId = "map_overview"
                anchor = .top
            case "optimal_route":
                resolvedId = "optimal_route"
                anchor = .center
            case "selected_camp_controls":
                resolvedId = "selected_camp_controls"
                anchor = .center
            case "camp_destroy_control":
                resolvedId = "camp_destroy_control"
                anchor = .center
            case "camps_list":
                resolvedId = "camps_list"
                anchor = .center
            default:
                resolvedId = nil
                anchor = .center
            }
        case .fieldAi:
            switch target {
            case "offline_status", "offline_ai_engine":
                resolvedId = "offline_ai_engine"
                anchor = .top
            case "field_ai_input":
                resolvedId = "field_ai_input"
                anchor = .center
            case "field_ai_response":
                resolvedId = "field_ai_response"
                anchor = .bottom
            default:
                resolvedId = nil
                anchor = .center
            }
        case .mesh:
            switch target {
            case "broadcast_dispatch", "broadcast_history", "mesh_cleanup_controls":
                resolvedId = "mesh_broadcasts_anchor"
                anchor = .top
            case "mesh_composer":
                resolvedId = "mesh_composer"
                anchor = .center
            case "mesh_chat_feed":
                resolvedId = "mesh_chat_feed"
                anchor = .bottom
            default:
                resolvedId = nil
                anchor = .center
            }
        case .protocols:
            switch target {
            case "protocol_cpr":
                resolvedId = "protocol_cpr"
                anchor = .top
            case "protocol_cpr_warnings":
                resolvedId = "protocol_cpr_warnings"
                anchor = .bottom
            default:
                resolvedId = nil
                anchor = .center
            }
        }
        guard let resolvedId else { return }
        Task { @MainActor in
            try? await Task.sleep(nanoseconds: 120_000_000)
            if reduceMotion {
                proxy.scrollTo(resolvedId, anchor: anchor)
            } else {
                withAnimation(.easeInOut(duration: 0.45)) {
                    proxy.scrollTo(resolvedId, anchor: anchor)
                }
            }
        }
    }

    @ViewBuilder
    private var demoPlaybackBanner: some View {
        let step = DemoSequence.steps.indices.contains(demoStepIndex)
            ? DemoSequence.steps[demoStepIndex]
            : DemoSequence.steps[0]
        let isEffect = demoBeat == .effect
        let tone = isEffect ? CrisisPalette.safe(colorScheme) : CrisisPalette.accent(colorScheme)
        let activeCaption = isEffect ? step.effectCaption : step.actionCaption
        VStack(alignment: .leading, spacing: 5) {
            ProgressView(value: DemoSequence.computeProgress(elapsedMs: demoElapsedMs))
                .tint(tone)
            HStack(spacing: 6) {
                Text("STEP \(demoStepIndex + 1)/\(DemoSequence.steps.count)")
                    .font(.caption2.weight(.bold).monospacedDigit())
                    .foregroundStyle(CrisisPalette.accent(colorScheme))
                    .padding(.horizontal, 6)
                    .padding(.vertical, 2)
                    .background(CrisisPalette.accent(colorScheme).opacity(0.16))
                    .clipShape(RoundedRectangle(cornerRadius: 4))
                Text(isEffect ? "RESULT" : "ACTION")
                    .font(.caption2.weight(.bold))
                    .foregroundStyle(tone)
                    .padding(.horizontal, 5)
                    .padding(.vertical, 2)
                    .background(tone.opacity(0.16))
                    .clipShape(RoundedRectangle(cornerRadius: 4))
                Text(step.title)
                    .font(.caption.weight(.semibold))
                    .lineLimit(1)
                Spacer(minLength: 4)
                Text("\(DemoSequence.formatClock(demoElapsedMs)) / \(DemoSequence.formatClock(DemoSequence.totalDurationMs))")
                    .font(.caption2.monospacedDigit())
                    .foregroundStyle(.secondary)
                Button("Stop") {
                    demoRunning = false
                    demoFocusTarget = nil
                }
                .font(.caption.weight(.semibold))
                .foregroundStyle(CrisisPalette.hazard(colorScheme))
                .buttonStyle(.plain)
            }
            Text(activeCaption)
                .font(.caption2)
                .foregroundStyle(.secondary)
                .lineLimit(2)
        }
        .padding(.horizontal, 14)
        .padding(.vertical, 8)
        .background(.ultraThinMaterial)
        .overlay(alignment: .top) {
            Divider()
        }
    }

    private func togglePlayDemo() {
        if demoRunning {
            demoRunning = false
            demoFocusTarget = nil
        } else {
            demoElapsedMs = 0
            demoStepIndex = 0
            demoBeat = .action
            demoFocusTarget = nil
            demoRunning = true
        }
    }

    private func runSynchronizedDemoLoop() async {
        guard demoRunning else { return }
        let startUptime = ProcessInfo.processInfo.systemUptime
        var lastExecutedBeatKey = -1

        while demoRunning && !Task.isCancelled {
            let elapsedMs = Int(((ProcessInfo.processInfo.systemUptime - startUptime) * 1000.0).rounded())
            if elapsedMs >= DemoSequence.totalDurationMs {
                demoElapsedMs = DemoSequence.totalDurationMs
                demoRunning = false
                demoFocusTarget = nil
                break
            }
            demoElapsedMs = elapsedMs
            let nextIdx = DemoSequence.resolveStepIndex(elapsedMs: elapsedMs)
            let nextBeat = DemoSequence.resolveBeat(elapsedMs: elapsedMs, stepIndex: nextIdx)
            let nextBeatKey = nextIdx * 2 + (nextBeat == .effect ? 1 : 0)
            if nextBeatKey > lastExecutedBeatKey {
                for key in (lastExecutedBeatKey + 1)...nextBeatKey {
                    lastExecutedBeatKey = key
                    let idx = key / 2
                    let beat: DemoBeat = (key % 2 == 0) ? .action : .effect
                    demoStepIndex = idx
                    demoBeat = beat
                    executeDemoBeat(DemoSequence.steps[idx], beat: beat)
                }
            }
            try? await Task.sleep(nanoseconds: UInt64(DemoSequence.tickIntervalMs) * 1_000_000)
        }
    }

    private func executeDemoBeat(_ stepSpec: DemoStepSpec, beat: DemoBeat) {
        demoFocusTarget = (beat == .effect) ? stepSpec.effectTarget : stepSpec.actionTarget

        if beat == .action {
            switch stepSpec.id {
            case .mobileLiveBeds:
                if networkMonitor.snapshot.hasUsableSignal {
                    offlineState = NetworkOfflinePolicy.onConfirmOnline(current: offlineState)
                }
                workerX = SectorMeridianMapData.workerPoint.x
                workerY = SectorMeridianMapData.workerPoint.y
                selectedCampId = "camp-east"
                meshMessages.removeAll()
                broadcastsMinimized = false
                selectedTab = .camps

                // iPhone updates CAMP-02 (Harbor Bridge: 14 -> 11 beds) while Android updates CAMP-01 (9 -> 7 beds)
                if let seedEast = CrisisSeedData.initialCamps.first(where: { $0.id == "camp-east" }),
                   let idx = camps.firstIndex(where: { $0.id == "camp-east" }) {
                    let targetBeds = max(0, seedEast.availableBeds - 3)
                    let restoredBase = HybridAiService.applyingRestoredState(
                        from: seedEast,
                        currentVersion: camps[idx].version
                    )
                    let updatedEast = HybridAiService.applyingBedChange(to: restoredBase, newBeds: targetBeds)
                    camps[idx] = updatedEast
                    lastCampUpdatedMs[updatedEast.id] = BleMeshPacket.nowEpochMs()
                    lastBroadcastSignatureByCamp[updatedEast.id] = BleCampStateSignature(camp: updatedEast)
                    _ = bleMesh.broadcastCamp(updatedEast, isUndo: true)
                    if !offlineMode {
                        Task { await service.updateCampBeds(updatedEast, newBeds: updatedEast.availableBeds) }
                    }
                }
            case .mobileFirebaseAiOnline:
                selectedTab = .fieldAi
                runDemoQuery("What is the number of trauma kits in CAMP-01?", forceOffline: false)
            case .mobileOfflineHybridAi:
                offlineState = NetworkOfflinePolicy.onSwitchToOffline(current: offlineState)
                selectedTab = .fieldAi
                runDemoQuery(
                    "What is the camp with the least number of beds right now that is not destroyed?",
                    forceOffline: true
                )
            case .mobileBleMeshChat:
                selectedTab = .mesh
                broadcastsMinimized = false
                meshDraft = "Need trauma kit at East Gate"
                meshUrgent = true
                sendNearbyMeshMessage("Need trauma kit at East Gate", urgent: true)
            case .mobileDestroyReroute:
                // iPhone watches CAMP-01 and receives Android's Offline BLE DESTROYED alert live (no local trigger!)
                selectedTab = .camps
                selectedCampId = "camp-north"
            case .mobileProtocolsRestore:
                // iPhone opens Adult & Child CPR while Android opens Severe Hemorrhage & Tourniquet
                expandedProtocolId = "proto-cpr"
                selectedTab = .protocols
            }
            return
        }

        // Beat 2 (.effect): scroll to where the action took effect; iPhone broadcasts CAMP-01 restore back to Android
        switch stepSpec.id {
        case .mobileBleMeshChat:
            meshDraft = ""
            meshUrgent = false
        case .mobileProtocolsRestore:
            if let seedNorth = CrisisSeedData.initialCamps.first(where: { $0.id == "camp-north" }),
               let idx = camps.firstIndex(where: { $0.id == "camp-north" }) {
                let restored = HybridAiService.applyingRestoredState(
                    from: seedNorth,
                    currentVersion: camps[idx].version
                )
                camps[idx] = restored
                lastDestroyedUndo = nil
                lastCampUpdatedMs[restored.id] = BleMeshPacket.nowEpochMs()
                lastBroadcastSignatureByCamp[restored.id] = BleCampStateSignature(camp: restored)
                _ = bleMesh.broadcastCamp(restored, isUndo: true)
                if networkMonitor.snapshot.hasUsableSignal {
                    offlineState = NetworkOfflinePolicy.onConfirmOnline(current: offlineState)
                    Task { await service.restoreCamp(restored) }
                }
            }
        default:
            break
        }
    }

    private func runDemoQuery(_ prompt: String, forceOffline: Bool) {
        let trimmed = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty else { return }
        isQueryFocused = false
        query = trimmed
        isLoading = true
        let snapshotCamps = camps
        let wx = workerX
        let wy = workerY
        Task {
            let res = await service.askFieldAssistant(
                query: trimmed,
                camps: snapshotCamps,
                offlineStrict: forceOffline,
                workerX: wx,
                workerY: wy
            )
            answer = res.text
            sourceLabel = res.sourceLabel
            engineNote = res.engineNote
            isLoading = false
        }
    }

    private func runQuery(_ prompt: String) {
        let trimmed = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !isLoading else { return }
        isQueryFocused = false
        query = trimmed
        isLoading = true
        Task {
            let res = await service.askFieldAssistant(
                query: trimmed,
                camps: camps,
                offlineStrict: offlineMode,
                workerX: workerX,
                workerY: workerY
            )
            answer = res.text
            sourceLabel = res.sourceLabel
            engineNote = res.engineNote
            isLoading = false
        }
    }
}
