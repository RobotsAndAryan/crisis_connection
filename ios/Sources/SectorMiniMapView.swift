import Foundation
import SwiftUI

public struct SectorMapPoint: Equatable, Hashable, Sendable {
    public let x: Double
    public let y: Double

    public init(x: Double, y: Double) {
        self.x = x
        self.y = y
    }
}

public enum SectorRoadCondition: String, Equatable, Hashable, Sendable {
    case clear
    case debris
    case flooded
    case compromised
}

public struct SectorMapNode: Identifiable, Equatable, Hashable, Sendable {
    public let id: String
    public let label: String
    public let point: SectorMapPoint
    public let campId: String?

    public init(id: String, label: String, x: Double, y: Double, campId: String? = nil) {
        self.id = id
        self.label = label
        self.point = SectorMapPoint(x: x, y: y)
        self.campId = campId
    }
}

public struct SectorRoadEdge: Equatable, Hashable, Sendable {
    public let from: String
    public let to: String
    public let distanceKm: Double
    public let condition: SectorRoadCondition

    public init(from: String, to: String, distanceKm: Double, condition: SectorRoadCondition) {
        self.from = from
        self.to = to
        self.distanceKm = distanceKm
        self.condition = condition
    }
}

public struct SectorHazardZone: Identifiable, Equatable, Hashable, Sendable {
    public let id: String
    public let name: String
    public let point: SectorMapPoint
    public let radius: Double
    public let dangerLevel: Int

    public init(id: String, name: String, x: Double, y: Double, radius: Double, dangerLevel: Int) {
        self.id = id
        self.name = name
        self.point = SectorMapPoint(x: x, y: y)
        self.radius = radius
        self.dangerLevel = dangerLevel
    }
}

/// Canonical Sector Meridian 1000 x 580 tactical geometry mirrored from `src/data/seedData.ts`.
public enum SectorMeridianMapData {
    public static let mapWidth: Double = 1000.0
    public static let mapHeight: Double = 580.0
    public static let minWorkerX: Double = 24.0
    public static let maxWorkerX: Double = 976.0
    public static let minWorkerY: Double = 24.0
    public static let maxWorkerY: Double = 556.0
    public static let workerNodeId: String = "j-center"
    public static let workerPoint: SectorMapPoint = SectorMapPoint(x: 450.0, y: 265.0)

    public static let roadNodes: [SectorMapNode] = [
        SectorMapNode(id: "camp-hq", label: "Base HQ", x: 140, y: 120, campId: "camp-hq"),
        SectorMapNode(id: "camp-north", label: "St. Jude", x: 520, y: 110, campId: "camp-north"),
        SectorMapNode(id: "camp-east", label: "Harbor Bridge", x: 830, y: 265, campId: "camp-east"),
        SectorMapNode(id: "camp-west", label: "Highland Ridge", x: 255, y: 455, campId: "camp-west"),
        SectorMapNode(id: "camp-south", label: "Valley Clinic", x: 645, y: 485, campId: "camp-south"),
        SectorMapNode(id: "j-nw", label: "Junction NW", x: 325, y: 135),
        SectorMapNode(id: "j-center", label: "Field Pos", x: 450, y: 265),
        SectorMapNode(id: "j-west-mid", label: "West Ridge Rd", x: 215, y: 290),
        SectorMapNode(id: "j-north-east", label: "North Bypass", x: 715, y: 135),
        SectorMapNode(id: "j-east-direct", label: "Overpass Corridor", x: 650, y: 265),
        SectorMapNode(id: "j-canal", label: "Canal Crossing", x: 485, y: 370),
        SectorMapNode(id: "j-south-west", label: "Foothill Trail", x: 425, y: 495),
        SectorMapNode(id: "j-south-east", label: "Industrial Spur", x: 755, y: 415)
    ]

    public static let roadEdges: [SectorRoadEdge] = [
        SectorRoadEdge(from: "camp-hq", to: "j-nw", distanceKm: 1.9, condition: .clear),
        SectorRoadEdge(from: "camp-hq", to: "j-west-mid", distanceKm: 2.1, condition: .clear),
        SectorRoadEdge(from: "j-nw", to: "camp-north", distanceKm: 2.0, condition: .clear),
        SectorRoadEdge(from: "j-nw", to: "j-center", distanceKm: 1.8, condition: .clear),
        SectorRoadEdge(from: "j-west-mid", to: "j-center", distanceKm: 2.4, condition: .clear),
        SectorRoadEdge(from: "j-west-mid", to: "camp-west", distanceKm: 1.9, condition: .clear),
        SectorRoadEdge(from: "j-center", to: "camp-north", distanceKm: 1.9, condition: .clear),
        SectorRoadEdge(from: "j-center", to: "j-east-direct", distanceKm: 1.6, condition: .compromised),
        SectorRoadEdge(from: "j-east-direct", to: "camp-east", distanceKm: 1.5, condition: .compromised),
        SectorRoadEdge(from: "camp-north", to: "j-north-east", distanceKm: 2.1, condition: .clear),
        SectorRoadEdge(from: "j-north-east", to: "camp-east", distanceKm: 2.2, condition: .debris),
        SectorRoadEdge(from: "j-center", to: "j-canal", distanceKm: 1.4, condition: .flooded),
        SectorRoadEdge(from: "j-canal", to: "camp-west", distanceKm: 2.6, condition: .flooded),
        SectorRoadEdge(from: "j-canal", to: "camp-south", distanceKm: 2.1, condition: .flooded),
        SectorRoadEdge(from: "j-canal", to: "j-south-west", distanceKm: 1.5, condition: .debris),
        SectorRoadEdge(from: "camp-west", to: "j-south-west", distanceKm: 1.8, condition: .clear),
        SectorRoadEdge(from: "j-south-west", to: "camp-south", distanceKm: 2.3, condition: .clear),
        SectorRoadEdge(from: "camp-east", to: "j-south-east", distanceKm: 1.9, condition: .compromised),
        SectorRoadEdge(from: "j-south-east", to: "camp-south", distanceKm: 1.4, condition: .compromised)
    ]

    public static let defaultHazards: [SectorHazardZone] = [
        SectorHazardZone(
            id: "haz-1",
            name: "Collapsed Hwy-4 Overpass",
            x: 650,
            y: 265,
            radius: 78,
            dangerLevel: 9
        ),
        SectorHazardZone(
            id: "haz-2",
            name: "Flash Flood: Canal Crossing",
            x: 480,
            y: 360,
            radius: 64,
            dangerLevel: 7
        ),
        SectorHazardZone(
            id: "haz-3",
            name: "South Faultline Gas Leak",
            x: 750,
            y: 425,
            radius: 60,
            dangerLevel: 8
        )
    ]

    public static let nodesById: [String: SectorMapNode] = Dictionary(
        uniqueKeysWithValues: roadNodes.map { (node: SectorMapNode) -> (String, SectorMapNode) in
            (node.id, node)
        }
    )

    public static func scaledPoint(x: Double, y: Double, width: CGFloat, height: CGFloat) -> CGPoint {
        CGPoint(
            x: CGFloat(x / mapWidth) * width,
            y: CGFloat(y / mapHeight) * height
        )
    }

    public static func clampedWorkerPoint(x: Double, y: Double) -> SectorMapPoint {
        SectorMapPoint(
            x: min(maxWorkerX, max(minWorkerX, x)),
            y: min(maxWorkerY, max(minWorkerY, y))
        )
    }

    public static func mapPoint(from location: CGPoint, width: CGFloat, height: CGFloat) -> SectorMapPoint {
        guard width > 0, height > 0 else { return workerPoint }
        let rawX: Double = (Double(location.x) / Double(width)) * mapWidth
        let rawY: Double = (Double(location.y) / Double(height)) * mapHeight
        return clampedWorkerPoint(x: rawX, y: rawY)
    }

    /// Computes safest road-corridor node IDs from the default worker position to `targetCampId`,
    /// mirroring `src/services/pathfinding.ts` (`distance * (1 + dangerWeight * dangerMultiplier)`).
    public static func safestCorridorNodeIds(
        toCampId targetCampId: String,
        dangerWeight: Double = 0.45
    ) -> [String] {
        safestCorridorNodeIds(
            fromX: workerPoint.x,
            fromY: workerPoint.y,
            toCampId: targetCampId,
            dangerWeight: dangerWeight
        )
    }

    /// Computes safest road-corridor node IDs starting from the optimal road entry node for `(fromX, fromY)`.
    public static func safestCorridorNodeIds(
        fromX: Double,
        fromY: Double,
        toCampId targetCampId: String,
        dangerWeight: Double = 0.45
    ) -> [String] {
        guard nodesById[targetCampId] != nil else {
            return []
        }

        var adjacency: [String: [(String, SectorRoadEdge)]] = [:]
        for node in roadNodes {
            adjacency[node.id] = []
        }
        for edge in roadEdges {
            adjacency[edge.from, default: []].append((edge.to, edge))
            adjacency[edge.to, default: []].append((edge.from, edge))
        }

        // Run Dijkstra once backwards from targetCampId on the undirected graph so every candidate
        // road entry node has its exact weighted Dijkstra cost to targetCampId.
        var costToTarget: [String: Double] = [:]
        var nextTowardTarget: [String: String] = [:]
        var visited: Set<String> = []
        for node in roadNodes {
            costToTarget[node.id] = Double.infinity
        }
        costToTarget[targetCampId] = 0.0

        let effectiveWeight: Double = max(0.25, dangerWeight)

        while visited.count < roadNodes.count {
            var currentId: String?
            var lowestCost: Double = Double.infinity
            for node in roadNodes {
                let candidateCost: Double = costToTarget[node.id] ?? Double.infinity
                if !visited.contains(node.id) && candidateCost < lowestCost {
                    lowestCost = candidateCost
                    currentId = node.id
                }
            }

            guard let activeId = currentId, lowestCost.isFinite else {
                break
            }
            visited.insert(activeId)

            guard let activeNode = nodesById[activeId] else { continue }
            let neighbors: [(String, SectorRoadEdge)] = adjacency[activeId] ?? []

            for (nextId, edge) in neighbors {
                if visited.contains(nextId) { continue }
                guard let nextNode = nodesById[nextId] else { continue }

                let danger: Int = edgeDangerLevel(
                    from: activeNode.point,
                    to: nextNode.point,
                    condition: edge.condition
                )
                let dangerMultiplier: Double = danger >= 7 ? Double(danger * 2) : Double(danger)
                let edgeWeight: Double = edge.distanceKm * (1.0 + effectiveWeight * dangerMultiplier)
                let candidate: Double = lowestCost + edgeWeight

                if candidate < (costToTarget[nextId] ?? Double.infinity) {
                    costToTarget[nextId] = candidate
                    nextTowardTarget[nextId] = activeId
                }
            }
        }

        // Pick the road entry node minimizing off-road approach cost (hazard-aware) + Dijkstra cost to target.
        let startPoint = SectorMapPoint(x: fromX, y: fromY)
        var bestEntryId: String?
        var bestTotalCost: Double = Double.infinity
        for node in roadNodes {
            guard let roadCost = costToTarget[node.id], roadCost.isFinite else { continue }
            let approachKm: Double = hypot(node.point.x - fromX, node.point.y - fromY) / 110.0
            let approachDanger: Int = edgeDangerLevel(from: startPoint, to: node.point, condition: .clear)
            let approachDangerMultiplier: Double = approachDanger >= 7
                ? Double(approachDanger * 2)
                : Double(approachDanger)
            let approachCost: Double = approachKm * 1.8 * (1.0 + effectiveWeight * approachDangerMultiplier)
            let totalCost: Double = approachCost + roadCost
            if totalCost < bestTotalCost {
                bestTotalCost = totalCost
                bestEntryId = node.id
            }
        }

        guard let entryId = bestEntryId else {
            return []
        }

        var pathIds: [String] = []
        var cursor: String? = entryId
        var guardCount: Int = 0
        while let nodeId = cursor, guardCount <= roadNodes.count {
            pathIds.append(nodeId)
            if nodeId == targetCampId {
                break
            }
            cursor = nextTowardTarget[nodeId]
            guardCount += 1
        }

        guard pathIds.last == targetCampId else {
            return []
        }
        return pathIds
    }

    /// Returns ordered map coordinates from `(fromX, fromY)` via the optimal road entry node to `camp`.
    public static func safestCorridorPoints(
        fromX: Double = workerPoint.x,
        fromY: Double = workerPoint.y,
        to camp: AidCampRecord,
        dangerWeight: Double = 0.45
    ) -> [SectorMapPoint] {
        let startPoint = SectorMapPoint(x: fromX, y: fromY)
        let endPoint = SectorMapPoint(x: camp.x, y: camp.y)
        let nodeIds: [String] = safestCorridorNodeIds(
            fromX: fromX,
            fromY: fromY,
            toCampId: camp.id,
            dangerWeight: dangerWeight
        )
        var points: [SectorMapPoint] = nodeIds.compactMap { (id: String) -> SectorMapPoint? in
            nodesById[id]?.point
        }
        guard !points.isEmpty else {
            return [startPoint, endPoint]
        }

        points[points.count - 1] = endPoint
        if hypot(points[0].x - startPoint.x, points[0].y - startPoint.y) <= 1.0 {
            points[0] = startPoint
        } else {
            points.insert(startPoint, at: 0)
        }
        if points.count == 1 {
            points.append(endPoint)
        }
        return points
    }

    private static func edgeDangerLevel(
        from a: SectorMapPoint,
        to b: SectorMapPoint,
        condition: SectorRoadCondition
    ) -> Int {
        var maxDanger: Int
        switch condition {
        case .clear:
            maxDanger = 1
        case .debris:
            maxDanger = 3
        case .flooded:
            maxDanger = 5
        case .compromised:
            maxDanger = 7
        }

        for hazard in defaultHazards {
            if pointToSegmentDistance(point: hazard.point, start: a, end: b) <= hazard.radius {
                maxDanger = max(maxDanger, hazard.dangerLevel)
            }
        }
        return maxDanger
    }

    private static func pointToSegmentDistance(
        point p: SectorMapPoint,
        start a: SectorMapPoint,
        end b: SectorMapPoint
    ) -> Double {
        let dx: Double = b.x - a.x
        let dy: Double = b.y - a.y
        let lenSq: Double = dx * dx + dy * dy
        guard lenSq > 0.0001 else {
            return hypot(p.x - a.x, p.y - a.y)
        }
        let rawT: Double = ((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq
        let t: Double = max(0.0, min(1.0, rawT))
        let projX: Double = a.x + t * dx
        let projY: Double = a.y + t * dy
        return hypot(p.x - projX, p.y - projY)
    }
}

/// Compact, interactive Sector Meridian tactical mini-map for iOS 18+ and macOS 15+.
public struct SectorMiniMapView: View {
    @Environment(\.colorScheme) private var colorScheme

    public let camps: [AidCampRecord]
    public let optimalRoute: RankedCampRoute?
    @Binding public var selectedCampId: String
    @Binding public var workerX: Double
    @Binding public var workerY: Double
    public let dangerWeight: Double

    public init(
        camps: [AidCampRecord],
        optimalRoute: RankedCampRoute?,
        selectedCampId: Binding<String>,
        workerX: Binding<Double> = .constant(SectorMeridianMapData.workerPoint.x),
        workerY: Binding<Double> = .constant(SectorMeridianMapData.workerPoint.y),
        dangerWeight: Double = 0.45
    ) {
        self.camps = camps
        self.optimalRoute = optimalRoute
        self._selectedCampId = selectedCampId
        self._workerX = workerX
        self._workerY = workerY
        self.dangerWeight = dangerWeight
    }

    public var body: some View {
        let safeColor: Color = CrisisPalette.safe(colorScheme)
        let cautionColor: Color = CrisisPalette.caution(colorScheme)
        let hazardColor: Color = CrisisPalette.hazard(colorScheme)
        let accentColor: Color = CrisisPalette.accent(colorScheme)
        let recessedColor: Color = CrisisPalette.recessed(colorScheme)
        let hairlineColor: Color = CrisisPalette.hairline(colorScheme)
        let isDark: Bool = colorScheme == .dark

        let workerPoint: SectorMapPoint = SectorMeridianMapData.clampedWorkerPoint(
            x: workerX,
            y: workerY
        )
        let routePoints: [SectorMapPoint] = optimalRoute.map { (route: RankedCampRoute) -> [SectorMapPoint] in
            SectorMeridianMapData.safestCorridorPoints(
                fromX: workerPoint.x,
                fromY: workerPoint.y,
                to: route.camp,
                dangerWeight: dangerWeight
            )
        } ?? []

        VStack(alignment: .leading, spacing: 8) {
            HStack(alignment: .firstTextBaseline, spacing: 8) {
                Text("Sector Meridian")
                    .font(.caption.weight(.semibold))
                    .foregroundStyle(.primary)
                Text("Drag map · tap camp")
                    .font(.caption2)
                    .foregroundStyle(.secondary)
                Spacer()
                if let optimal = optimalRoute {
                    Text("\(optimal.camp.code) · \(optimal.etaMinutes) min")
                        .font(.caption2.monospaced().monospacedDigit())
                        .foregroundStyle(safeColor)
                } else {
                    Text("No active route")
                        .font(.caption2.monospaced())
                        .foregroundStyle(hazardColor)
                }
            }

            GeometryReader { (geometry: GeometryProxy) in
                let mapWidth: CGFloat = geometry.size.width
                let mapHeight: CGFloat = geometry.size.height

                ZStack(alignment: .topLeading) {
                    Canvas { (context: inout GraphicsContext, size: CGSize) in
                        Self.drawMapCanvas(
                            context: &context,
                            size: size,
                            isDark: isDark,
                            workerPoint: workerPoint,
                            routePoints: routePoints,
                            safeColor: safeColor,
                            cautionColor: cautionColor,
                            hazardColor: hazardColor,
                            accentColor: accentColor,
                            recessedColor: recessedColor
                        )
                    }
                    .contentShape(Rectangle())
                    .highPriorityGesture(
                        DragGesture(minimumDistance: 0, coordinateSpace: .local)
                            .onChanged { value in
                                guard mapWidth > 0, mapHeight > 0 else { return }
                                let mapped = SectorMeridianMapData.mapPoint(
                                    from: value.location,
                                    width: mapWidth,
                                    height: mapHeight
                                )
                                workerX = mapped.x
                                workerY = mapped.y
                            }
                    )
                    .accessibilityHidden(true)

                    if mapWidth > 0 && mapHeight > 0 {
                        ForEach(camps) { (camp: AidCampRecord) in
                            let pinPoint: CGPoint = SectorMeridianMapData.scaledPoint(
                                x: camp.x,
                                y: camp.y,
                                width: mapWidth,
                                height: mapHeight
                            )
                            campPinButton(
                                for: camp,
                                safeColor: safeColor,
                                cautionColor: cautionColor,
                                hazardColor: hazardColor,
                                accentColor: accentColor
                            )
                            .position(x: pinPoint.x, y: pinPoint.y)
                        }
                    }
                }
            }
            .aspectRatio(
                CGFloat(SectorMeridianMapData.mapWidth / SectorMeridianMapData.mapHeight),
                contentMode: .fit
            )
            .frame(maxWidth: 420)
            .background(recessedColor)
            .clipShape(RoundedRectangle(cornerRadius: 10))
            .overlay {
                RoundedRectangle(cornerRadius: 10)
                    .stroke(hairlineColor, lineWidth: 1)
            }
            .frame(maxWidth: .infinity)
        }
        .padding(.vertical, 2)
    }

    private nonisolated static func drawMapCanvas(
        context: inout GraphicsContext,
        size: CGSize,
        isDark: Bool,
        workerPoint: SectorMapPoint,
        routePoints: [SectorMapPoint],
        safeColor: Color,
        cautionColor: Color,
        hazardColor: Color,
        accentColor: Color,
        recessedColor: Color
    ) {
        let width: CGFloat = size.width
        let height: CGFloat = size.height
        guard width > 0, height > 0 else { return }

        let gridColor: Color = isDark
            ? Color.white.opacity(0.05)
            : Color.black.opacity(0.06)

        // Subtle UTM sector grid
        for col in 1..<8 {
            let x: CGFloat = width * CGFloat(col) / 8.0
            var line = Path()
            line.move(to: CGPoint(x: x, y: 0))
            line.addLine(to: CGPoint(x: x, y: height))
            context.stroke(line, with: .color(gridColor), lineWidth: 0.75)
        }
        for row in 1..<5 {
            let y: CGFloat = height * CGFloat(row) / 5.0
            var line = Path()
            line.move(to: CGPoint(x: 0, y: y))
            line.addLine(to: CGPoint(x: width, y: y))
            context.stroke(line, with: .color(gridColor), lineWidth: 0.75)
        }

        // Road network corridors
        let clearRoadColor: Color = isDark
            ? Color.white.opacity(0.20)
            : Color.black.opacity(0.22)

        for edge in SectorMeridianMapData.roadEdges {
            guard
                let fromNode = SectorMeridianMapData.nodesById[edge.from],
                let toNode = SectorMeridianMapData.nodesById[edge.to]
            else {
                continue
            }

            let start: CGPoint = SectorMeridianMapData.scaledPoint(
                x: fromNode.point.x,
                y: fromNode.point.y,
                width: width,
                height: height
            )
            let end: CGPoint = SectorMeridianMapData.scaledPoint(
                x: toNode.point.x,
                y: toNode.point.y,
                width: width,
                height: height
            )

            var roadPath = Path()
            roadPath.move(to: start)
            roadPath.addLine(to: end)

            switch edge.condition {
            case .clear:
                context.stroke(
                    roadPath,
                    with: .color(clearRoadColor),
                    style: StrokeStyle(lineWidth: 1.5, lineCap: .round)
                )
            case .debris:
                context.stroke(
                    roadPath,
                    with: .color(cautionColor.opacity(0.45)),
                    style: StrokeStyle(lineWidth: 1.25, lineCap: .round, dash: [4, 3])
                )
            case .flooded:
                context.stroke(
                    roadPath,
                    with: .color(accentColor.opacity(0.45)),
                    style: StrokeStyle(lineWidth: 1.25, lineCap: .round, dash: [4, 3])
                )
            case .compromised:
                context.stroke(
                    roadPath,
                    with: .color(hazardColor.opacity(0.48)),
                    style: StrokeStyle(lineWidth: 1.25, lineCap: .round, dash: [4, 3])
                )
            }
        }

        // Subtle road junction dots (excluding camp stations)
        let junctionColor: Color = isDark
            ? Color.white.opacity(0.26)
            : Color.black.opacity(0.26)
        for node in SectorMeridianMapData.roadNodes where node.campId == nil {
            let pt: CGPoint = SectorMeridianMapData.scaledPoint(
                x: node.point.x,
                y: node.point.y,
                width: width,
                height: height
            )
            let dotRect = CGRect(x: pt.x - 1.75, y: pt.y - 1.75, width: 3.5, height: 3.5)
            context.fill(Path(ellipseIn: dotRect), with: .color(junctionColor))
        }

        // Default hazard exclusion zones with X markers
        let scaleX: CGFloat = width / CGFloat(SectorMeridianMapData.mapWidth)
        let scaleY: CGFloat = height / CGFloat(SectorMeridianMapData.mapHeight)
        let scaleAvg: CGFloat = (scaleX + scaleY) * 0.5
        let hazardFillOpacity: Double = isDark ? 0.14 : 0.12

        for hazard in SectorMeridianMapData.defaultHazards {
            let center: CGPoint = SectorMeridianMapData.scaledPoint(
                x: hazard.point.x,
                y: hazard.point.y,
                width: width,
                height: height
            )
            let radius: CGFloat = CGFloat(hazard.radius) * scaleAvg
            let circleRect = CGRect(
                x: center.x - radius,
                y: center.y - radius,
                width: radius * 2.0,
                height: radius * 2.0
            )

            context.fill(Path(ellipseIn: circleRect), with: .color(hazardColor.opacity(hazardFillOpacity)))
            context.stroke(
                Path(ellipseIn: circleRect),
                with: .color(hazardColor.opacity(0.65)),
                style: StrokeStyle(lineWidth: 1.2, dash: [4, 3])
            )

            let markSize: CGFloat = 4.5
            var crossPath = Path()
            crossPath.move(to: CGPoint(x: center.x - markSize, y: center.y - markSize))
            crossPath.addLine(to: CGPoint(x: center.x + markSize, y: center.y + markSize))
            crossPath.move(to: CGPoint(x: center.x + markSize, y: center.y - markSize))
            crossPath.addLine(to: CGPoint(x: center.x - markSize, y: center.y + markSize))
            context.stroke(
                crossPath,
                with: .color(hazardColor),
                style: StrokeStyle(lineWidth: 1.75, lineCap: .round)
            )
        }

        // Green safest evacuation corridor from worker to optimal camp
        if routePoints.count >= 2 {
            var routePath = Path()
            let scaledRoute: [CGPoint] = routePoints.map { (pt: SectorMapPoint) -> CGPoint in
                SectorMeridianMapData.scaledPoint(
                    x: pt.x,
                    y: pt.y,
                    width: width,
                    height: height
                )
            }
            routePath.move(to: scaledRoute[0])
            for index in 1..<scaledRoute.count {
                routePath.addLine(to: scaledRoute[index])
            }

            context.stroke(
                routePath,
                with: .color(safeColor.opacity(0.24)),
                style: StrokeStyle(lineWidth: 6.0, lineCap: .round, lineJoin: .round)
            )
            context.stroke(
                routePath,
                with: .color(safeColor),
                style: StrokeStyle(lineWidth: 2.75, lineCap: .round, lineJoin: .round)
            )

            if scaledRoute.count > 2 {
                for index in 1..<(scaledRoute.count - 1) {
                    let wp: CGPoint = scaledRoute[index]
                    let wpRect = CGRect(x: wp.x - 2.5, y: wp.y - 2.5, width: 5.0, height: 5.0)
                    context.fill(Path(ellipseIn: wpRect), with: .color(recessedColor))
                    context.stroke(Path(ellipseIn: wpRect), with: .color(safeColor), lineWidth: 1.5)
                }
            }
        }

        // Live worker position marker (draggable YOU pin)
        let workerCenter: CGPoint = SectorMeridianMapData.scaledPoint(
            x: workerPoint.x,
            y: workerPoint.y,
            width: width,
            height: height
        )
        let haloRect = CGRect(x: workerCenter.x - 10.0, y: workerCenter.y - 10.0, width: 20.0, height: 20.0)
        let dotRect = CGRect(x: workerCenter.x - 4.0, y: workerCenter.y - 4.0, width: 8.0, height: 8.0)
        context.fill(Path(ellipseIn: haloRect), with: .color(accentColor.opacity(0.20)))
        context.stroke(Path(ellipseIn: haloRect), with: .color(accentColor.opacity(0.60)), lineWidth: 1.0)
        context.fill(Path(ellipseIn: dotRect), with: .color(accentColor))
        context.stroke(Path(ellipseIn: dotRect), with: .color(recessedColor), lineWidth: 1.25)

        let labelY: CGFloat = workerPoint.y > 515.0 ? (workerCenter.y - 15.0) : (workerCenter.y + 15.0)
        let youText: Text = Text("YOU")
            .font(.system(size: 7.5, weight: .bold, design: .monospaced))
            .foregroundStyle(accentColor)
        context.draw(youText, at: CGPoint(x: workerCenter.x, y: labelY), anchor: .center)
    }

    @ViewBuilder
    private func campPinButton(
        for camp: AidCampRecord,
        safeColor: Color,
        cautionColor: Color,
        hazardColor: Color,
        accentColor: Color
    ) -> some View {
        let isSelected: Bool = camp.id == selectedCampId
        let isOptimal: Bool = camp.id == optimalRoute?.camp.id
        let isDestroyed: Bool = camp.status == "DESTROYED"
        let statusColor: Color = pinColor(
            for: camp.status,
            safeColor: safeColor,
            cautionColor: cautionColor,
            hazardColor: hazardColor
        )
        let surfaceColor: Color = CrisisPalette.surface(colorScheme)
        let labelYOffset: CGFloat = camp.y > 460.0 ? 17.5 : -18.5
        let badgeText: String = isDestroyed ? "\(camp.code) · OUT" : "\(camp.code) · \(camp.availableBeds)"
        let badgeBorder: Color = isSelected
            ? accentColor
            : (isOptimal ? safeColor.opacity(0.85) : CrisisPalette.hairline(colorScheme))

        Button(action: {
            selectedCampId = camp.id
        }) {
            ZStack {
                if isSelected {
                    RoundedRectangle(cornerRadius: 7.5)
                        .stroke(accentColor, lineWidth: 2.0)
                        .frame(width: 26, height: 26)
                } else if isOptimal && !isDestroyed {
                    RoundedRectangle(cornerRadius: 7.5)
                        .stroke(safeColor.opacity(0.65), lineWidth: 1.25)
                        .frame(width: 25, height: 25)
                }

                RoundedRectangle(cornerRadius: 5)
                    .fill(surfaceColor)
                    .overlay {
                        RoundedRectangle(cornerRadius: 5)
                            .fill(statusColor.opacity(colorScheme == .dark ? 0.22 : 0.14))
                    }
                    .overlay {
                        RoundedRectangle(cornerRadius: 5)
                            .stroke(statusColor, lineWidth: 1.6)
                    }
                    .frame(width: 20, height: 20)

                if isDestroyed {
                    Image(systemName: "xmark")
                        .font(.system(size: 9, weight: .bold))
                        .foregroundStyle(statusColor)
                } else {
                    Text("\(camp.availableBeds)")
                        .font(.system(size: 9.5, weight: .bold, design: .monospaced).monospacedDigit())
                        .foregroundStyle(.primary)
                }
            }
            .frame(width: 44, height: 44)
            .contentShape(Rectangle())
            .overlay {
                Text(badgeText)
                    .font(.system(size: 8.5, weight: .semibold, design: .monospaced).monospacedDigit())
                    .foregroundStyle(isDestroyed ? hazardColor : .primary)
                    .lineLimit(1)
                    .fixedSize()
                    .padding(.horizontal, 4)
                    .padding(.vertical, 1.5)
                    .background(surfaceColor.opacity(0.94))
                    .clipShape(RoundedRectangle(cornerRadius: 4))
                    .overlay {
                        RoundedRectangle(cornerRadius: 4)
                            .stroke(badgeBorder, lineWidth: 0.9)
                    }
                    .offset(x: 0, y: labelYOffset)
                    .allowsHitTesting(false)
            }
        }
        .buttonStyle(.plain)
        .accessibilityLabel(accessibilityLabel(for: camp))
        .accessibilityHint("Selects this camp for details and bed controls")
        .accessibilityValue(isSelected ? "Selected" : (isOptimal ? "Best evacuation camp" : ""))
    }

    private func pinColor(
        for status: String,
        safeColor: Color,
        cautionColor: Color,
        hazardColor: Color
    ) -> Color {
        switch status {
        case "DESTROYED":
            return hazardColor
        case "OVERCROWDED", "DAMAGED":
            return cautionColor
        default:
            return safeColor
        }
    }

    private func accessibilityLabel(for camp: AidCampRecord) -> String {
        if camp.status == "DESTROYED" {
            return "\(camp.name), destroyed, 0 open beds"
        }
        return "\(camp.name), \(camp.availableBeds) open beds"
    }
}
