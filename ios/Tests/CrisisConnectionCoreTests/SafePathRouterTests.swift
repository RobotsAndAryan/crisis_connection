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
}
