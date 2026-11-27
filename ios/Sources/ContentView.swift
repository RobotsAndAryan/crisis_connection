import SwiftUI

/// Unambiguous alias so host Xcode App targets never collide with Xcode's boilerplate `ContentView.swift`.
public typealias CrisisConnectionRootView = ContentView

private enum CrisisTab: Hashable {
    case camps
    case fieldAi
    case protocols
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
    @State private var lastDestroyedSnapshot: (camp: AidCampRecord, priorCamps: [AidCampRecord])?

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
        .task {
            await service.bootstrapFirebaseConfig()
            syncFirestoreListener()
        }
        .onChange(of: offlineMode) { _, _ in
            syncFirestoreListener()
        }
        .onDisappear {
            service.stopObservingCamps()
        }
    }

    private func syncFirestoreListener() {
        if offlineMode {
            service.stopObservingCamps()
        } else {
            service.startObservingCamps(seedCamps: CrisisSeedData.initialCamps) { updated in
                camps = updated
            }
        }
    }

    // MARK: - Camps Tab (Best Route, Selected Camp Actions, Sector Camps)

    private var campsTab: some View {
        NavigationStack {
            List {
                if offlineMode {
                    Section {
                        Label("Offline mode active", systemImage: "wifi.slash")
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(CrisisPalette.caution(colorScheme))
                    }
                }

                if let undo = lastDestroyedSnapshot {
                    Section {
                        HStack {
                            Text("\(undo.camp.name) marked destroyed")
                                .font(.footnote)
                            Spacer()
                            Button("Undo") {
                                let restoredCamp = undo.camp
                                withAnimation(reduceMotion ? nil : .default) {
                                    camps = undo.priorCamps
                                    lastDestroyedSnapshot = nil
                                }
                                if !offlineMode {
                                    Task { await service.restoreCamp(restoredCamp) }
                                }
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
                                value: Binding(
                                    get: { current.availableBeds },
                                    set: { nextBeds in
                                        let clamped = max(0, min(current.totalBeds, nextBeds))
                                        guard clamped != current.availableBeds else { return }
                                        let nextStatus = clamped <= 4 ? "OVERCROWDED" : "ACTIVE"
                                        camps = camps.map { c in
                                            guard c.id == current.id else { return c }
                                            var copy = c
                                            copy.availableBeds = clamped
                                            copy.status = nextStatus
                                            copy.version += 1
                                            return copy
                                        }
                                        if !offlineMode {
                                            Task { await service.updateCampBeds(current, newBeds: clamped) }
                                        }
                                    }
                                ),
                                in: 0...current.totalBeds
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
                        Label(
                            offlineMode ? "Offline" : "Online",
                            systemImage: offlineMode ? "wifi.slash" : "wifi"
                        )
                    }
                    .accessibilityLabel(offlineMode ? "Switch to Online" : "Switch to Offline")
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
                        let prior = camps
                        camps = camps.map { c in
                            guard c.id == target.id else { return c }
                            var copy = c
                            copy.status = "DESTROYED"
                            copy.availableBeds = 0
                            copy.safetyLevel = 1
                            copy.version += 3
                            return copy
                        }
                        if !offlineMode {
                            Task { await service.broadcastCampDestroyed(target) }
                        }
                        lastDestroyedSnapshot = (target, prior)
                        campPendingDestroy = nil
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
                        Label(
                            offlineMode ? "Offline" : "Online",
                            systemImage: offlineMode ? "wifi.slash" : "wifi"
                        )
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
