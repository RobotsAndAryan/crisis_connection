import SwiftUI

public struct ContentView: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    @StateObject private var service = HybridAiService()
    @State private var camps: [AidCampRecord] = CrisisSeedData.initialCamps
    @State private var selectedCampId: String = "camp-east"
    @State private var offlineMode: Bool = false

    @State private var query: String = "Safest camp with open beds right now"
    @State private var answer: String = "Ready for on-device Apple Foundation Models and Cloud Gemini fallback inference."
    @State private var telemetry: String = "Standby"
    @State private var isLoading: Bool = false

    @State private var campPendingDestroy: AidCampRecord?
    @State private var lastDestroyedSnapshot: (campName: String, priorCamps: [AidCampRecord])?

    public init() {}

    private var rankedRoutes: [RankedCampRoute] {
        SafePathRouter.rankOperationalCamps(
            workerX: 450,
            workerY: 265,
            camps: camps,
            dangerWeight: service.dangerWeight
        )
    }

    private var selectedCamp: AidCampRecord {
        camps.first(where: { $0.id == selectedCampId }) ?? camps[0]
    }

    public var body: some View {
        TabView {
            Tab("Sector", systemImage: "map") {
                sectorTab
            }

            Tab("Field AI", systemImage: "bubble.left.and.text.bubble.right") {
                fieldAiTab
            }

            Tab("Protocols", systemImage: "cross.case") {
                protocolsTab
            }
        }
        .tabViewStyle(.sidebarAdaptable)
        .tint(offlineMode ? CrisisPalette.caution(colorScheme) : CrisisPalette.accent(colorScheme))
        .task {
            await service.bootstrapFirebaseConfig()
        }
    }

    // MARK: - Sector Tab (Optimal Route, Map Overview, Selected Camp, All Camps)

    private var sectorTab: some View {
        NavigationStack {
            List {
                if offlineMode {
                    Section {
                        Label("Field offline mode: locked to on-device inference", systemImage: "wifi.slash")
                            .font(.footnote.weight(.medium))
                            .foregroundStyle(CrisisPalette.caution(colorScheme))
                    }
                }

                if let undo = lastDestroyedSnapshot {
                    Section {
                        HStack {
                            Text("\(undo.campName) marked destroyed")
                                .font(.footnote)
                            Spacer()
                            Button("Undo") {
                                withAnimation(reduceMotion ? nil : .default) {
                                    camps = undo.priorCamps
                                    lastDestroyedSnapshot = nil
                                }
                            }
                            .font(.footnote.weight(.semibold))
                        }
                    }
                }

                Section {
                    SectorMapOverviewView(
                        camps: camps,
                        optimalCampId: rankedRoutes.first?.camp.id,
                        selectedCampId: selectedCamp.id
                    )
                    .listRowInsets(EdgeInsets(top: 8, leading: 0, bottom: 8, trailing: 0))
                    .listRowBackground(Color.clear)
                }

                if let best = rankedRoutes.first {
                    Section("Optimal evacuation route") {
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
                                Label("Danger \(best.dangerLevel)/10", systemImage: "shield")
                                    .foregroundStyle(CrisisPalette.safe(colorScheme))
                                Spacer()
                                Text("Cost \(best.weightedScore, format: .number.precision(.fractionLength(2)))")
                                    .foregroundStyle(.secondary)
                            }
                            .font(.caption.monospaced().monospacedDigit())
                        }
                        .padding(.vertical, 4)
                    }
                }

                Section("Selected camp: \(selectedCamp.code)") {
                    VStack(alignment: .leading, spacing: 10) {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(selectedCamp.name)
                                    .font(.headline)
                                Text(selectedCamp.sector)
                                    .font(.caption)
                                    .foregroundStyle(.secondary)
                            }
                            Spacer()
                            CampStatusBadgeView(status: selectedCamp.status)
                        }

                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Open beds")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                Text("\(selectedCamp.availableBeds)/\(selectedCamp.totalBeds)")
                                    .font(.subheadline.monospaced().monospacedDigit())
                            }
                            Spacer()
                            VStack(alignment: .leading, spacing: 2) {
                                Text("Safety")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                Text("\(selectedCamp.safetyLevel)/10")
                                    .font(.subheadline.monospaced().monospacedDigit())
                            }
                            Spacer()
                            VStack(alignment: .trailing, spacing: 2) {
                                Text("Uncertainty")
                                    .font(.caption2)
                                    .foregroundStyle(.secondary)
                                UncertaintyMeterView(value: selectedCamp.uncertaintyScore)
                            }
                        }

                        BedHistoryTrendView(
                            history: selectedCamp.bedHistory6h,
                            totalBeds: selectedCamp.totalBeds,
                            latestNote: selectedCamp.latestChangeNote
                        )

                        Text(selectedCamp.uncertaintyNotes)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .padding(.vertical, 4)

                    if selectedCamp.status != "DESTROYED" && !selectedCamp.isMainBase {
                        Button(role: .destructive) {
                            campPendingDestroy = selectedCamp
                        } label: {
                            Label("Report camp destroyed", systemImage: "exclamationmark.octagon")
                                .frame(minHeight: 44)
                        }
                    }
                }

                Section("Sector aid camps") {
                    ForEach(camps) { camp in
                        Button {
                            selectedCampId = camp.id
                        } label: {
                            HStack(spacing: 12) {
                                VStack(alignment: .leading, spacing: 4) {
                                    Text(camp.name)
                                        .font(.subheadline.weight(.medium))
                                        .foregroundStyle(.primary)
                                    HStack(spacing: 10) {
                                        Text(camp.code)
                                            .font(.caption.monospaced())
                                            .foregroundStyle(.secondary)
                                        UncertaintyMeterView(value: camp.uncertaintyScore)
                                    }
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
                    .accessibilityLabel(offlineMode ? "Switch to Base camp online" : "Switch to Field offline")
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
                            copy.uncertaintyScore = 15
                            copy.latestChangeNote = "Reported destroyed by field handset"
                            return copy
                        }
                        service.broadcastCampDestroyed(target)
                        lastDestroyedSnapshot = (target.name, prior)
                        campPendingDestroy = nil
                    }
                }
                Button("Cancel", role: .cancel) {
                    campPendingDestroy = nil
                }
            } message: {
                Text("This marks the camp inoperable, zeros open beds, alerts nearby units, and recalculates evacuation routes.")
            }
        }
    }

    // MARK: - Field AI Tab

    private var fieldAiTab: some View {
        NavigationStack {
            List {
                Section("Inference runtime") {
                    Toggle("Field offline (strict on-device)", isOn: $offlineMode)
                        .tint(CrisisPalette.caution(colorScheme))

                    HStack {
                        Label(
                            service.appleFoundationModelsReady
                                ? "Apple Foundation Models ready"
                                : (service.firebaseConfigured ? "Cloud Gemini fallback ready" : "Offline sandbox engine"),
                            systemImage: service.appleFoundationModelsReady ? "cpu" : "cloud"
                        )
                        .font(.subheadline)
                        .foregroundStyle(
                            service.appleFoundationModelsReady
                                ? CrisisPalette.safe(colorScheme)
                                : CrisisPalette.accent(colorScheme)
                        )
                        Spacer()
                    }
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

                    Button {
                        runQuery(query)
                    } label: {
                        HStack {
                            Spacer()
                            if isLoading {
                                ProgressView()
                                    .padding(.trailing, 6)
                            }
                            Text(isLoading ? "Running inference..." : "Send query")
                                .fontWeight(.semibold)
                            Spacer()
                        }
                        .frame(minHeight: 44)
                    }
                    .disabled(isLoading || query.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty)
                }

                Section("Response") {
                    VStack(alignment: .leading, spacing: 8) {
                        Text(telemetry)
                            .font(.caption.monospaced().monospacedDigit())
                            .foregroundStyle(.secondary)
                        Text(answer)
                            .font(.body)
                    }
                    .padding(.vertical, 4)
                }
            }
            #if os(iOS)
            .listStyle(.insetGrouped)
            #else
            .listStyle(.inset)
            #endif
            .navigationTitle("Field AI")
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
            let sourceLabel = res.usedLocalFallback
                ? "Local sandbox"
                : (res.ranOnDevice ? "On-device" : "In-cloud")
            telemetry = "\(sourceLabel) · \(res.modelVersion) · \(res.latencyMs) ms"
            isLoading = false
        }
    }
}
