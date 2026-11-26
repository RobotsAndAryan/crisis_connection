import SwiftUI

/// Matte Graphite Field Instrument palette adapted cleanly for both Dark and Light appearances
/// across iOS and macOS (zero UIKit-only UIColor dependencies).
public enum CrisisPalette {
    public static func canvas(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(red: 0.067, green: 0.071, blue: 0.067) : Color(red: 0.965, green: 0.965, blue: 0.957)
    }

    public static func recessed(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(red: 0.047, green: 0.051, blue: 0.047) : Color(red: 0.925, green: 0.925, blue: 0.918)
    }

    public static func surface(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(red: 0.090, green: 0.094, blue: 0.090) : Color.white
    }

    public static func hairline(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color.white.opacity(0.10) : Color.black.opacity(0.10)
    }

    public static func accent(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(red: 0.306, green: 0.631, blue: 0.953) : Color(red: 0.118, green: 0.435, blue: 0.722)
    }

    public static func safe(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(red: 0.298, green: 0.765, blue: 0.541) : Color(red: 0.118, green: 0.494, blue: 0.314)
    }

    public static func caution(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(red: 0.886, green: 0.643, blue: 0.231) : Color(red: 0.620, green: 0.400, blue: 0.043)
    }

    public static func hazard(_ scheme: ColorScheme) -> Color {
        scheme == .dark ? Color(red: 0.898, green: 0.282, blue: 0.302) : Color(red: 0.769, green: 0.176, blue: 0.196)
    }
}

/// Signature 10-tick hairline uncertainty calibration meter with Dynamic Type and VoiceOver support.
public struct UncertaintyMeterView: View {
    @Environment(\.colorScheme) private var colorScheme
    public let value: Int

    public init(value: Int) {
        self.value = value
    }

    private var clamped: Int { max(0, min(100, value)) }
    private var filledTicks: Int { max(1, min(10, (clamped + 5) / 10)) }

    private var tone: Color {
        if clamped >= 50 { return CrisisPalette.hazard(colorScheme) }
        if clamped >= 25 { return CrisisPalette.caution(colorScheme) }
        return CrisisPalette.safe(colorScheme)
    }

    public var body: some View {
        HStack(spacing: 8) {
            HStack(spacing: 2) {
                ForEach(0..<10, id: \.self) { index in
                    RoundedRectangle(cornerRadius: 1)
                        .fill(index < filledTicks ? tone : Color.primary.opacity(0.16))
                        .frame(width: 2, height: 8)
                }
            }
            .accessibilityHidden(true)

            Text("\(clamped)%")
                .font(.caption.monospaced().monospacedDigit())
                .foregroundStyle(tone)
        }
        .accessibilityElement(children: .combine)
        .accessibilityLabel("Data uncertainty \(clamped) percent")
    }
}

public struct CampStatusBadgeView: View {
    @Environment(\.colorScheme) private var colorScheme
    public let status: String

    public init(status: String) {
        self.status = status
    }

    private var presentation: (Color, String) {
        switch status {
        case "ACTIVE":
            return (CrisisPalette.safe(colorScheme), "Active")
        case "OVERCROWDED":
            return (CrisisPalette.caution(colorScheme), "Overcrowded")
        case "DAMAGED":
            return (CrisisPalette.caution(colorScheme), "Damaged")
        default:
            return (CrisisPalette.hazard(colorScheme), "Destroyed")
        }
    }

    public var body: some View {
        let (color, label) = presentation
        HStack(spacing: 6) {
            Circle()
                .fill(color)
                .frame(width: 7, height: 7)
            Text(label)
                .font(.caption)
                .foregroundStyle(color)
        }
    }
}

public struct BedHistoryTrendView: View {
    @Environment(\.colorScheme) private var colorScheme
    public let history: [Int]
    public let totalBeds: Int
    public let latestNote: String

    public init(history: [Int], totalBeds: Int, latestNote: String) {
        self.history = history
        self.totalBeds = totalBeds
        self.latestNote = latestNote
    }

    public var body: some View {
        if history.count >= 2 {
            let delta = (history.last ?? 0) - (history.first ?? 0)
            let deltaLabel = delta > 0 ? "+\(delta)" : "\(delta)"
            let deltaColor: Color = delta < 0
                ? CrisisPalette.caution(colorScheme)
                : (delta > 0 ? CrisisPalette.safe(colorScheme) : .secondary)

            VStack(alignment: .leading, spacing: 8) {
                HStack {
                    Text("6h bed availability trend")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                    Spacer()
                    Text("\(deltaLabel) beds vs 6h ago")
                        .font(.caption.monospaced().monospacedDigit())
                        .foregroundStyle(deltaColor)
                }

                HStack(spacing: 6) {
                    ForEach(Array(history.enumerated()), id: \.offset) { idx, beds in
                        let ratio = max(0.08, min(1.0, Double(beds) / Double(max(1, totalBeds))))
                        let isLatest = idx == history.count - 1
                        VStack(alignment: .leading, spacing: 4) {
                            GeometryReader { geo in
                                ZStack(alignment: .leading) {
                                    RoundedRectangle(cornerRadius: 2)
                                        .fill(Color.primary.opacity(0.12))
                                    RoundedRectangle(cornerRadius: 2)
                                        .fill(
                                            isLatest
                                                ? (beds <= 6 ? CrisisPalette.caution(colorScheme) : CrisisPalette.safe(colorScheme))
                                                : Color.secondary.opacity(0.45)
                                        )
                                        .frame(width: geo.size.width * ratio)
                                }
                            }
                            .frame(height: 6)

                            Text("\(beds)")
                                .font(.caption2.monospaced().monospacedDigit())
                                .foregroundStyle(.secondary)
                        }
                    }
                }

                if !latestNote.isEmpty {
                    Text("Latest change: \(latestNote)")
                        .font(.caption)
                        .foregroundStyle(.secondary)
                }
            }
            .padding(.vertical, 4)
        }
    }
}

/// Crisp native SwiftUI Canvas schematic of Sector Meridian (UTM grid, hazards, safest route, camps).
public struct SectorMapOverviewView: View {
    @Environment(\.colorScheme) private var colorScheme
    public let camps: [AidCampRecord]
    public let optimalCampId: String?
    public let selectedCampId: String?

    public init(camps: [AidCampRecord], optimalCampId: String?, selectedCampId: String?) {
        self.camps = camps
        self.optimalCampId = optimalCampId
        self.selectedCampId = selectedCampId
    }

    public var body: some View {
        let safeColor = CrisisPalette.safe(colorScheme)
        let cautionColor = CrisisPalette.caution(colorScheme)
        let hazardColor = CrisisPalette.hazard(colorScheme)
        let accentColor = CrisisPalette.accent(colorScheme)

        ZStack(alignment: .topLeading) {
            Canvas { context, size in
                let sx = size.width / 1000.0
                let sy = size.height / 580.0

                // Subtle UTM grid
                for i in 1..<8 {
                    let x = size.width * CGFloat(i) / 8.0
                    var p = Path()
                    p.move(to: CGPoint(x: x, y: 0))
                    p.addLine(to: CGPoint(x: x, y: size.height))
                    context.stroke(p, with: .color(.primary.opacity(0.06)), lineWidth: 1)
                }
                for j in 1..<5 {
                    let y = size.height * CGFloat(j) / 5.0
                    var p = Path()
                    p.move(to: CGPoint(x: 0, y: y))
                    p.addLine(to: CGPoint(x: size.width, y: y))
                    context.stroke(p, with: .color(.primary.opacity(0.06)), lineWidth: 1)
                }

                // Active hazard zones
                let hazards: [(Double, Double, Double)] = [
                    (650, 265, 76),
                    (480, 360, 62),
                    (750, 425, 58)
                ]
                for (hx, hy, hr) in hazards {
                    let center = CGPoint(x: hx * sx, y: hy * sy)
                    let radius = hr * ((sx + sy) / 2.0)
                    let circleRect = CGRect(
                        x: center.x - radius,
                        y: center.y - radius,
                        width: radius * 2,
                        height: radius * 2
                    )
                    context.fill(Path(ellipseIn: circleRect), with: .color(hazardColor.opacity(0.14)))
                    context.stroke(
                        Path(ellipseIn: circleRect),
                        with: .color(hazardColor.opacity(0.65)),
                        style: StrokeStyle(lineWidth: 1.5, dash: [5, 4])
                    )
                    var xPath = Path()
                    xPath.move(to: CGPoint(x: center.x - 6, y: center.y - 6))
                    xPath.addLine(to: CGPoint(x: center.x + 6, y: center.y + 6))
                    xPath.move(to: CGPoint(x: center.x + 6, y: center.y - 6))
                    xPath.addLine(to: CGPoint(x: center.x - 6, y: center.y + 6))
                    context.stroke(xPath, with: .color(hazardColor), lineWidth: 2)
                }

                let worker = CGPoint(x: 450 * sx, y: 265 * sy)

                // Safest optimal route
                if let optimal = camps.first(where: { $0.id == optimalCampId }) {
                    var route = Path()
                    route.move(to: worker)
                    route.addLine(to: CGPoint(x: optimal.x * sx, y: optimal.y * sy))
                    context.stroke(route, with: .color(safeColor), style: StrokeStyle(lineWidth: 3, lineCap: .round))
                }

                // Aid camp stations
                for camp in camps {
                    let pt = CGPoint(x: camp.x * sx, y: camp.y * sy)
                    let strokeColor: Color = camp.status == "ACTIVE"
                        ? safeColor
                        : (camp.status == "DESTROYED" ? hazardColor : cautionColor)
                    let rect = CGRect(x: pt.x - 9, y: pt.y - 9, width: 18, height: 18)

                    if camp.id == selectedCampId {
                        let ring = rect.insetBy(dx: -3, dy: -3)
                        context.stroke(
                            Path(roundedRect: ring, cornerRadius: 5),
                            with: .color(accentColor),
                            lineWidth: 1.75
                        )
                    }
                    context.fill(
                        Path(roundedRect: rect, cornerRadius: 4),
                        with: .color(strokeColor.opacity(0.22))
                    )
                    context.stroke(
                        Path(roundedRect: rect, cornerRadius: 4),
                        with: .color(strokeColor),
                        lineWidth: 1.75
                    )
                }

                // Unit marker
                let halo = CGRect(x: worker.x - 11, y: worker.y - 11, width: 22, height: 22)
                let dot = CGRect(x: worker.x - 4.5, y: worker.y - 4.5, width: 9, height: 9)
                context.fill(Path(ellipseIn: halo), with: .color(accentColor.opacity(0.2)))
                context.fill(Path(ellipseIn: dot), with: .color(accentColor))
            }
            .padding(10)

            HStack(spacing: 8) {
                Text("Sector Meridian")
                    .font(.caption.weight(.semibold))
                Text("34.07°N 118.24°W")
                    .font(.caption2.monospaced())
                    .foregroundStyle(.secondary)
            }
            .padding(10)
        }
        .frame(height: 196)
        .background(CrisisPalette.recessed(colorScheme))
        .clipShape(RoundedRectangle(cornerRadius: 12))
        .overlay(
            RoundedRectangle(cornerRadius: 12)
                .stroke(CrisisPalette.hairline(colorScheme), lineWidth: 1)
        )
        .accessibilityElement(children: .ignore)
        .accessibilityLabel("Sector Meridian tactical map with \(camps.count) aid camps and active hazard corridors")
    }
}
