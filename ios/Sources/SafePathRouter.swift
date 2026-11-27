import Foundation

public struct AidCampRecord: Identifiable, Hashable, Sendable {
    public let id: String
    public let code: String
    public let name: String
    public let sector: String
    public let x: Double
    public let y: Double
    public var availableBeds: Int
    public let totalBeds: Int
    public var safetyLevel: Int
    public var status: String // ACTIVE | OVERCROWDED | DAMAGED | DESTROYED
    public var uncertaintyScore: Int
    public var uncertaintyNotes: String
    public let waterLiters: Int
    public let traumaKits: Int
    public let powerHoursLeft: Int
    public var version: Int
    public let isMainBase: Bool
    public let bedHistory6h: [Int]
    public var latestChangeNote: String

    public init(
        id: String,
        code: String,
        name: String,
        sector: String = "",
        x: Double,
        y: Double,
        availableBeds: Int,
        totalBeds: Int,
        safetyLevel: Int,
        status: String,
        uncertaintyScore: Int,
        uncertaintyNotes: String = "",
        waterLiters: Int = 0,
        traumaKits: Int = 0,
        powerHoursLeft: Int = 0,
        version: Int = 1,
        isMainBase: Bool = false,
        bedHistory6h: [Int] = [],
        latestChangeNote: String = ""
    ) {
        self.id = id
        self.code = code
        self.name = name
        self.sector = sector
        self.x = x
        self.y = y
        self.availableBeds = availableBeds
        self.totalBeds = totalBeds
        self.safetyLevel = safetyLevel
        self.status = status
        self.uncertaintyScore = uncertaintyScore
        self.uncertaintyNotes = uncertaintyNotes
        self.waterLiters = waterLiters
        self.traumaKits = traumaKits
        self.powerHoursLeft = powerHoursLeft
        self.version = version
        self.isMainBase = isMainBase
        self.bedHistory6h = bedHistory6h
        self.latestChangeNote = latestChangeNote
    }
}

public struct EmergencyProtocolRecord: Identifiable, Hashable, Sendable {
    public let id: String
    public let category: String
    public let title: String
    public let severity: String // CRITICAL | HIGH | STANDARD
    public let summary: String
    public let steps: [String]
    public let warnings: [String]
    public let keywords: [String]

    public init(
        id: String,
        category: String,
        title: String,
        severity: String,
        summary: String,
        steps: [String],
        warnings: [String],
        keywords: [String]
    ) {
        self.id = id
        self.category = category
        self.title = title
        self.severity = severity
        self.summary = summary
        self.steps = steps
        self.warnings = warnings
        self.keywords = keywords
    }
}

public struct RankedCampRoute: Sendable {
    public let camp: AidCampRecord
    public let distanceKm: Double
    public let dangerLevel: Int
    public let weightedScore: Double
    public let etaMinutes: Int
}

private struct SectorHazard: Sendable {
    let x: Double
    let y: Double
    let radius: Double
    let danger: Int
}

/// Shared Crisis Connection offline routing algorithm (`distance * (1 + dangerWeight * danger) * hazardPenalty`).
public enum SafePathRouter {
    private static let activeHazards: [SectorHazard] = [
        SectorHazard(x: 650, y: 265, radius: 76, danger: 9),
        SectorHazard(x: 480, y: 360, radius: 62, danger: 8),
        SectorHazard(x: 750, y: 425, radius: 58, danger: 8)
    ]

    private static func corridorHazardPenalty(x1: Double, y1: Double, x2: Double, y2: Double) -> Double {
        let dx = x2 - x1
        let dy = y2 - y1
        let lenSq = dx * dx + dy * dy
        guard lenSq > 0.001 else { return 1.0 }

        var penalty = 1.0
        for h in activeHazards {
            let t = max(0.0, min(1.0, ((h.x - x1) * dx + (h.y - y1) * dy) / lenSq))
            let px = x1 + t * dx
            let py = y1 + t * dy
            if hypot(h.x - px, h.y - py) <= h.radius {
                penalty += 0.45 * (Double(h.danger) / 10.0)
            }
        }
        return penalty
    }

    public static func rankOperationalCamps(
        workerX: Double,
        workerY: Double,
        camps: [AidCampRecord],
        dangerWeight: Double = 0.45,
        minBeds: Int = 1
    ) -> [RankedCampRoute] {
        camps
            .filter { $0.status != "DESTROYED" && $0.availableBeds >= minBeds }
            .map { camp in
                let distKm = hypot(camp.x - workerX, camp.y - workerY) / 110.0
                let danger = max(1, min(10, 11 - camp.safetyLevel))
                let dangerMult = danger >= 7 ? Double(danger * 2) : Double(danger)
                let damagedPenalty = camp.status == "DAMAGED" ? 1.5 : 1.0
                let hazardPenalty = corridorHazardPenalty(x1: workerX, y1: workerY, x2: camp.x, y2: camp.y)
                let score = distKm * (1.0 + dangerWeight * dangerMult) * damagedPenalty * hazardPenalty
                let roundedDist = (distKm * 10).rounded() / 10
                let eta = max(3, Int(((distKm / 18.0) * 60.0).rounded()))
                return RankedCampRoute(
                    camp: camp,
                    distanceKm: roundedDist,
                    dangerLevel: danger,
                    weightedScore: (score * 100).rounded() / 100,
                    etaMinutes: eta
                )
            }
            .sorted { $0.weightedScore < $1.weightedScore }
    }
}
