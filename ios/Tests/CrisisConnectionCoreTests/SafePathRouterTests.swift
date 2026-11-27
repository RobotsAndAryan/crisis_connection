import Foundation
import XCTest
@testable import CrisisConnectionCore

final class SafePathRouterTests: XCTestCase {
    func testExcludesDestroyedCampsFromOptimalRanking() {
        let modified = CrisisSeedData.initialCamps.map { camp -> AidCampRecord in
            guard camp.id == "camp-north" else { return camp }
            var destroyed = camp
            destroyed.status = "DESTROYED"
            destroyed.availableBeds = 0
            return destroyed
        }
        let ranked = SafePathRouter.rankOperationalCamps(workerX: 520, workerY: 115, camps: modified)
        XCTAssertFalse(ranked.isEmpty)
        XCTAssertTrue(ranked.allSatisfy { $0.camp.id != "camp-north" })
    }

    func testRanksSafeActiveCampAheadOfDamagedCamp() {
        let ranked = SafePathRouter.rankOperationalCamps(
            workerX: 450,
            workerY: 265,
            camps: CrisisSeedData.initialCamps
        )
        XCTAssertEqual(ranked.first?.camp.id, "camp-north")
        XCTAssertEqual(ranked.last?.camp.id, "camp-south")
    }

    func testMergeCloudCampsDecodesNSNumberInt64DoubleAndRejectsBooleans() {
        let remoteById: [String: [String: Any]] = [
            "camp-east": [
                "status": "OVERCROWDED",
                "availableBeds": NSNumber(value: Int64(3)),
                "totalBeds": NSNumber(value: Double(30.0)),
                "safetyLevel": NSNumber(value: Int32(7)),
                "uncertaintyScore": NSNumber(value: Int64(41)),
                "version": NSNumber(value: Int64(22)),
                "lastUpdated": "2026-11-27T21:40:00.123Z",
                "lastUpdatedBy": "Web Dispatch"
            ],
            "camp-north": [
                "availableBeds": NSNumber(value: true),
                "safetyLevel": NSNumber(value: false),
                "lastUpdated": "2026-11-27T21:41:00.500Z"
            ]
        ]

        let result = HybridAiService.mergeCloudCamps(
            seedCamps: CrisisSeedData.initialCamps,
            remoteById: remoteById
        )

        let east = result.camps.first { $0.id == "camp-east" }
        XCTAssertEqual(east?.status, "OVERCROWDED")
        XCTAssertEqual(east?.availableBeds, 3)
        XCTAssertEqual(east?.totalBeds, 30)
        XCTAssertEqual(east?.safetyLevel, 7)
        XCTAssertEqual(east?.uncertaintyScore, 41)
        XCTAssertEqual(east?.version, 22)
        XCTAssertEqual(east?.latestChangeNote, "Updated by Web Dispatch")

        let northSeed = CrisisSeedData.initialCamps.first { $0.id == "camp-north" }
        let northMerged = result.camps.first { $0.id == "camp-north" }
        XCTAssertEqual(northMerged?.availableBeds, northSeed?.availableBeds)
        XCTAssertEqual(northMerged?.safetyLevel, northSeed?.safetyLevel)
        XCTAssertEqual(result.latestUpdatedIso, "2026-11-27T21:41:00.500Z")
    }

    func testApplyingBedChangeSequentialRapidTapsAndClamping() {
        let base = CrisisSeedData.initialCamps.first { $0.id == "camp-east" }!
        let step1 = HybridAiService.applyingBedChange(to: base, newBeds: base.availableBeds + 1)
        let step2 = HybridAiService.applyingBedChange(to: step1, newBeds: step1.availableBeds + 1)
        let idempotent = HybridAiService.applyingBedChange(to: step2, newBeds: step2.availableBeds)

        XCTAssertEqual(step1.availableBeds, base.availableBeds + 1)
        XCTAssertEqual(step1.version, base.version + 1)
        XCTAssertEqual(step2.availableBeds, base.availableBeds + 2)
        XCTAssertEqual(step2.version, base.version + 2)
        XCTAssertEqual(idempotent.version, step2.version)

        let overcrowded = HybridAiService.applyingBedChange(to: step2, newBeds: 4)
        XCTAssertEqual(overcrowded.status, "OVERCROWDED")
        XCTAssertEqual(overcrowded.availableBeds, 4)

        let clampedLow = HybridAiService.applyingBedChange(to: overcrowded, newBeds: -5)
        XCTAssertEqual(clampedLow.availableBeds, 0)
    }

    func testDestroyRestoreTransitionsAndCrossPlatformPayloads() {
        let base = CrisisSeedData.initialCamps.first { $0.id == "camp-east" }!
        let destroyed = HybridAiService.applyingDestroyedState(to: base)
        let destroyedAgain = HybridAiService.applyingDestroyedState(to: destroyed)

        XCTAssertEqual(destroyed.status, "DESTROYED")
        XCTAssertEqual(destroyed.availableBeds, 0)
        XCTAssertEqual(destroyed.safetyLevel, 1)
        XCTAssertEqual(destroyed.uncertaintyScore, 15)
        XCTAssertEqual(destroyed.version, base.version + 3)
        XCTAssertEqual(destroyedAgain.version, destroyed.version)

        let restored = HybridAiService.applyingRestoredState(from: base, currentVersion: destroyed.version)
        XCTAssertEqual(restored.status, base.status)
        XCTAssertEqual(restored.availableBeds, base.availableBeds)
        XCTAssertEqual(restored.version, base.version + 4)

        let nowIso = HybridAiService.isoTimestamp()
        let campPayload = HybridAiService.campDocumentDictionary(destroyed, nowIso: nowIso, updatedBy: "iOS Field Unit")
        XCTAssertEqual(campPayload["id"] as? String, "camp-east")
        XCTAssertEqual(campPayload["status"] as? String, "DESTROYED")
        XCTAssertEqual(campPayload["dangerLevel"] as? Int, 10)
        XCTAssertEqual(campPayload["lastUpdatedBy"] as? String, "iOS Field Unit")

        let alertPayload = HybridAiService.destroyAlertDictionary(alertId: "alert-ios-test", camp: destroyed, nowIso: nowIso)
        XCTAssertEqual(alertPayload["id"] as? String, "alert-ios-test")
        XCTAssertEqual(alertPayload["severity"] as? String, "CRITICAL")
        XCTAssertEqual(alertPayload["campId"] as? String, "camp-east")
        XCTAssertEqual(alertPayload["acknowledged"] as? Bool, false)

        let reportPayload = HybridAiService.fieldReportDictionary(reportId: "rep-ios-test", camp: base, nowIso: nowIso)
        XCTAssertEqual(reportPayload["campId"] as? String, "camp-east")
        XCTAssertEqual(reportPayload["campName"] as? String, base.name)
        XCTAssertEqual(reportPayload["reportedBeds"] as? Int, base.availableBeds)
        XCTAssertEqual(reportPayload["source"] as? String, "FIELD_WORKER")
        XCTAssertEqual(reportPayload["syncedToCloud"] as? Bool, true)
    }

    func testBootstrapWithoutPlistReportsUnconfigured() async {
        await MainActor.run {
            CrisisConnectionBootstrap.configure()
            XCTAssertFalse(CrisisConnectionBootstrap.isConfigured)
            XCTAssertNotNil(CrisisConnectionBootstrap.configurationIssue)
            XCTAssertNil(CrisisConnectionBootstrap.aiApp)
        }
    }
}
