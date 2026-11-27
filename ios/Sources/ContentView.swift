import SwiftUI

/// Unambiguous alias so host Xcode App targets never collide with Xcode's boilerplate `ContentView.swift`.
public typealias CrisisConnectionRootView = ContentView

private enum CrisisTab: Hashable {
    case camps
    case fieldAi
    case protocols
}

private struct DestroyedCampUndo {
    let camp: AidCampRecord
    let alertId: String
}

public struct ContentView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @StateObject private var service = HybridAiService()
    @State private var selectedTab: CrisisTab = .camps
    @State private var camps: [AidCampRecord] = CrisisSeedData.initialCamps
    @State private var selectedCampId: String = "camp-east"
    @State private var offlineMode: Bool = false

    @State private var query: String = ""
    @State private var answer: String = "Ask for the safest camp with open beds, or tap an emergency prompt below."
    @State private var sourceLabel: String = "Ready"
    @State private var isLoading: Bool = false

    @State private var campPendingDestroy: AidCampRecord?
    @State private var lastDestroyedUndo: DestroyedCampUndo?

    public init() {}

    private var rankedRoutes: [RankedCampRoute] {
        SafePathRouter.rankOperationalCamps(
            workerX: 450,
            workerY: 265,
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
        .task(id: offlineMode) {
            await syncCloudConnection()
        }
        .onDisappear {
            service.stopObservingCamps(reasonOffline: offlineMode)
        }
    }

    private func syncCloudConnection() async {
        if offlineMode {
            service.stopObservingCamps(reasonOffline: true)
            return
        }
        await service.bootstrapFirebaseConfig()
        guard !Task.isCancelled, !offlineMode else { return }
        await service.startObservingCamps(seedCamps: CrisisSeedData.initialCamps) { updated in
            if camps != updated {
                camps = updated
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

        if !offlineMode {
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

        if !offlineMode {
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

        if !offlineMode {
            Task { await service.restoreCamp(restored, alertId: undo.alertId) }
        }
    }

    @ViewBuilder
    private var syncStatusBannerRow: some View {
        if offlineMode {
            Label("Offline mode active", systemImage: "wifi.slash")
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

    // MARK: - Camps Tab (Best Route, Selected Camp Actions, Sector Camps)

    private var campsTab: some View {
        NavigationStack {
            List {
                Section {
                    syncStatusBannerRow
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
                    }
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
                ToolbarItem(placement: .automatic) {
                    Button {
                        offlineMode.toggle()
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
    }

    // MARK: - Field AI Tab (Clean Triage)

    private var fieldAiTab: some View {
        NavigationStack {
            List {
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
                        Text(sourceLabel)
                            .font(.caption.monospaced())
                            .foregroundStyle(.secondary)
                        Text(answer)
                            .font(.body)
                    }
                    .padding(.vertical, 4)
                }
            }
            #if os(iOS)
            .listStyle(.insetGrouped)
            .navigationBarTitleDisplayMode(.inline)
            #else
            .listStyle(.inset)
            #endif
            .navigationTitle("Field AI")
            .toolbar {
                ToolbarItem(placement: .automatic) {
                    Button {
                        offlineMode.toggle()
                    } label: {
                        Label(connectionToolbarTitle, systemImage: connectionToolbarIcon)
                    }
                }
            }
        }
    }

    // MARK: - Offline Protocols Tab

    private var protocolsTab: some View {
        NavigationStack {
            List {
                ForEach(CrisisSeedData.protocols) { proto in
                    DisclosureGroup {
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
                }
            }
            #if os(iOS)
            .listStyle(.insetGrouped)
            .navigationBarTitleDisplayMode(.inline)
            #else
            .listStyle(.inset)
            #endif
            .navigationTitle("Protocols")
        }
    }

    private func runQuery(_ prompt: String) {
        let trimmed = prompt.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty, !isLoading else { return }
        query = trimmed
        isLoading = true
        Task {
            let res = await service.askFieldAssistant(
                query: trimmed,
                camps: camps,
                offlineStrict: offlineMode
            )
            answer = res.text
            sourceLabel = res.sourceLabel
            isLoading = false
        }
    }
}
