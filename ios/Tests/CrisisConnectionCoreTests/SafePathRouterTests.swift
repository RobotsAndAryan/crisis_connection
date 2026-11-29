import CoreGraphics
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

    func testBleMeshPacketEncodeDecodeWireParityAndSizeLimit() throws {
        XCTAssertEqual(BleMeshSpec.serviceUUIDString, "7C1D0001-4B52-4953-4953-434F4E4E4543")
        XCTAssertEqual(BleMeshSpec.characteristicUUIDString, "7C1D0002-4B52-4953-4953-434F4E4E4543")

        let camp = CrisisSeedData.initialCamps.first { $0.id == "camp-east" }!
        let packet = BleMeshPacket.fromCamp(
            camp,
            senderCallsign: "IOS-4F2A",
            messageId: "msg9a8b7c",
            timestampMs: 1_795_732_055_000,
            hopsRemaining: 3,
            isUndo: false
        )

        let data = try XCTUnwrap(packet.encode())
        XCTAssertLessThanOrEqual(data.count, BleMeshSpec.maxPayloadBytes)

        let jsonObject = try XCTUnwrap(JSONSerialization.jsonObject(with: data) as? [String: Any])
        XCTAssertEqual(Set(jsonObject.keys), Set(["v", "m", "s", "id", "b", "st", "sf", "ver", "t", "h", "u"]))
        XCTAssertEqual(jsonObject["v"] as? Int, 1)
        XCTAssertEqual(jsonObject["m"] as? String, "msg9a8b7c")
        XCTAssertEqual(jsonObject["s"] as? String, "IOS-4F2A")
        XCTAssertEqual(jsonObject["id"] as? String, "camp-east")
        XCTAssertEqual(jsonObject["b"] as? Int, camp.availableBeds)
        XCTAssertEqual(jsonObject["st"] as? String, "A")
        XCTAssertEqual(jsonObject["sf"] as? Int, camp.safetyLevel)
        XCTAssertEqual(jsonObject["ver"] as? Int, camp.version)
        XCTAssertEqual((jsonObject["t"] as? NSNumber)?.int64Value, 1_795_732_055_000)
        XCTAssertEqual(jsonObject["h"] as? Int, 3)
        XCTAssertEqual(jsonObject["u"] as? Int, 0)

        let decoded = try XCTUnwrap(BleMeshPacket.decode(data))
        XCTAssertEqual(decoded, packet)

        // Decode raw cross-platform wire JSON produced by Android/Web peers
        let peerJson = #"{"v":1,"m":"and-9f2a1c","s":"AND-4F2A","id":"camp-east","b":11,"st":"O","sf":6,"ver":12,"t":1795732055123,"h":2,"u":0}"#
        let peerDecoded = try XCTUnwrap(BleMeshPacket.decode(Data(peerJson.utf8)))
        XCTAssertEqual(peerDecoded.s, "AND-4F2A")
        XCTAssertEqual(peerDecoded.b, 11)
        XCTAssertEqual(peerDecoded.st, "O")
        XCTAssertEqual(peerDecoded.ver, 12)
        XCTAssertEqual(peerDecoded.h, 2)
        XCTAssertEqual(peerDecoded.u, 0)

        // Reject malformed / unsupported wire payloads
        let badVersion = #"{"v":2,"m":"m1","s":"IOS-1","id":"camp-east","b":5,"st":"A","sf":5,"ver":9,"t":1000,"h":2,"u":0}"#
        let badStatus = #"{"v":1,"m":"m1","s":"IOS-1","id":"camp-east","b":5,"st":"Z","sf":5,"ver":9,"t":1000,"h":2,"u":0}"#
        let badUndo = #"{"v":1,"m":"m1","s":"IOS-1","id":"camp-east","b":5,"st":"A","sf":5,"ver":9,"t":1000,"h":2,"u":2}"#
        XCTAssertNil(BleMeshPacket.decode(Data(badVersion.utf8)))
        XCTAssertNil(BleMeshPacket.decode(Data(badStatus.utf8)))
        XCTAssertNil(BleMeshPacket.decode(Data(badUndo.utf8)))
    }

    func testBleMeshStatusCodeMapping() {
        XCTAssertEqual(BleMeshPacket.statusCode(for: "ACTIVE"), "A")
        XCTAssertEqual(BleMeshPacket.statusCode(for: "OVERCROWDED"), "O")
        XCTAssertEqual(BleMeshPacket.statusCode(for: "DAMAGED"), "D")
        XCTAssertEqual(BleMeshPacket.statusCode(for: "DESTROYED"), "X")

        XCTAssertEqual(BleMeshPacket.campStatus(for: "A"), "ACTIVE")
        XCTAssertEqual(BleMeshPacket.campStatus(for: "O"), "OVERCROWDED")
        XCTAssertEqual(BleMeshPacket.campStatus(for: "D"), "DAMAGED")
        XCTAssertEqual(BleMeshPacket.campStatus(for: "X"), "DESTROYED")
        XCTAssertNil(BleMeshPacket.campStatus(for: "Q"))
    }

    func testBleSeenMessageCacheDeduplicationAndEviction() {
        var cache = BleSeenMessageCache(capacity: 3)
        XCTAssertTrue(cache.markIfNew("m1"))
        XCTAssertFalse(cache.markIfNew("m1"))
        XCTAssertTrue(cache.markIfNew("m2"))
        XCTAssertTrue(cache.markIfNew("m3"))
        XCTAssertEqual(cache.count, 3)

        // Inserting 4th evicts oldest ("m1")
        XCTAssertTrue(cache.markIfNew("m4"))
        XCTAssertEqual(cache.count, 3)
        XCTAssertFalse(cache.contains("m1"))
        XCTAssertTrue(cache.contains("m2"))
        XCTAssertTrue(cache.contains("m4"))

        // Default capacity matches shared spec (256)
        let defaultCache = BleSeenMessageCache()
        XCTAssertEqual(defaultCache.capacity, 256)
    }

    func testBleMeshHopDecrementRelayAndStopAtZero() throws {
        let initial = BleMeshPacket(
            v: 1, m: "hop-1", s: "IOS-1234", id: "camp-north",
            b: 7, st: "A", sf: 8, ver: 12, t: 1_795_732_000_000, h: 2, u: 0
        )
        let hop1 = try XCTUnwrap(initial.relayed())
        XCTAssertEqual(hop1.h, 1)
        XCTAssertEqual(hop1.m, initial.m)
        XCTAssertEqual(hop1.s, initial.s)

        let hop0 = try XCTUnwrap(hop1.relayed())
        XCTAssertEqual(hop0.h, 0)
        XCTAssertEqual(hop0.m, initial.m)

        XCTAssertNil(hop0.relayed())
    }

    func testBleMeshMergeRulesVersionTimestampAndUndoOverride() {
        let base = CrisisSeedData.initialCamps.first { $0.id == "camp-east" }! // ver 8, beds 14, ACTIVE, safety 5

        // 1. Higher version accepted and relays with h - 1
        let newerVer = BleMeshPacket(
            v: 1, m: "m-new", s: "AND-99AA", id: base.id,
            b: 3, st: "O", sf: 6, ver: base.version + 1, t: 2_000, h: 3, u: 0
        )
        let r1 = BleMeshMergeEngine.merge(packet: newerVer, into: base, localLastUpdatedMs: 1_000)
        XCTAssertTrue(r1.accepted)
        XCTAssertTrue(r1.stateChanged)
        XCTAssertEqual(r1.updatedCamp.availableBeds, 3)
        XCTAssertEqual(r1.updatedCamp.status, "OVERCROWDED")
        XCTAssertEqual(r1.updatedCamp.safetyLevel, 6)
        XCTAssertEqual(r1.updatedCamp.version, base.version + 1)
        XCTAssertEqual(r1.relayPacket?.h, 2)
        XCTAssertEqual(r1.relayPacket?.m, "m-new")

        // 2. Stale lower version rejected when u == 0
        let olderVer = BleMeshPacket(
            v: 1, m: "m-old", s: "AND-99AA", id: base.id,
            b: 18, st: "A", sf: 7, ver: base.version, t: 3_000, h: 3, u: 0
        )
        let r2 = BleMeshMergeEngine.merge(packet: olderVer, into: r1.updatedCamp, localLastUpdatedMs: 2_000)
        XCTAssertFalse(r2.accepted)
        XCTAssertNil(r2.relayPacket)

        // 3. Same version accepted when incoming timestamp is newer
        let sameVerNewerTs = BleMeshPacket(
            v: 1, m: "m-same-new", s: "EXT-1020", id: base.id,
            b: 0, st: "X", sf: 1, ver: r1.updatedCamp.version, t: 2_500, h: 1, u: 0
        )
        let r3 = BleMeshMergeEngine.merge(packet: sameVerNewerTs, into: r1.updatedCamp, localLastUpdatedMs: 2_000)
        XCTAssertTrue(r3.accepted)
        XCTAssertEqual(r3.updatedCamp.status, "DESTROYED")
        XCTAssertEqual(r3.updatedCamp.availableBeds, 0)
        XCTAssertEqual(r3.updatedCamp.uncertaintyScore, 15)
        XCTAssertEqual(r3.relayPacket?.h, 0)

        // 4. Same version rejected when incoming timestamp is older and u == 0
        let sameVerOlderTs = BleMeshPacket(
            v: 1, m: "m-same-old", s: "EXT-1020", id: base.id,
            b: 10, st: "A", sf: 5, ver: r3.updatedCamp.version, t: 2_100, h: 2, u: 0
        )
        let r4 = BleMeshMergeEngine.merge(packet: sameVerOlderTs, into: r3.updatedCamp, localLastUpdatedMs: 2_500)
        XCTAssertFalse(r4.accepted)

        // 5. Undo override (u == 1) accepted even with lower/equal version and older timestamp
        let undoOverride = BleMeshPacket(
            v: 1, m: "m-undo", s: "IOS-4F2A", id: base.id,
            b: 14, st: "A", sf: 5, ver: base.version, t: 2_200, h: 3, u: 1
        )
        let r5 = BleMeshMergeEngine.merge(packet: undoOverride, into: r3.updatedCamp, localLastUpdatedMs: 2_500)
        XCTAssertTrue(r5.accepted)
        XCTAssertTrue(r5.stateChanged)
        XCTAssertEqual(r5.updatedCamp.status, "ACTIVE")
        XCTAssertEqual(r5.updatedCamp.availableBeds, 14)
        XCTAssertEqual(r5.updatedCamp.safetyLevel, 5)
        XCTAssertEqual(r5.relayPacket?.h, 2)
        XCTAssertEqual(r5.relayPacket?.u, 1)
    }

    func testLocalFallbackAnswersLiveCampSupplyAndProtocolQueries() {
        let camps = CrisisSeedData.initialCamps
        let ranked = SafePathRouter.rankOperationalCamps(workerX: 450, workerY: 265, camps: camps)

        let waterReply = HybridAiService.buildLocalFallback(
            query: "Which camp has the most water reserves?",
            ranked: ranked,
            camps: camps
        )
        XCTAssertTrue(waterReply.contains("Meridian Central Base Camp"))
        XCTAssertTrue(waterReply.contains("4200 L"))

        let campReply = HybridAiService.buildLocalFallback(
            query: "Status of St. Jude Field Hospital?",
            ranked: ranked,
            camps: camps
        )
        XCTAssertTrue(campReply.contains("CAMP-01"))
        XCTAssertTrue(campReply.contains("24 trauma kits"))

        let powerReply = HybridAiService.buildLocalFallback(
            query: "How many generator power hours are left?",
            ranked: ranked,
            camps: camps
        )
        XCTAssertTrue(powerReply.contains("48 h"))
        XCTAssertTrue(powerReply.contains("Valley Clinic Annex"))

        let cprReply = HybridAiService.buildLocalFallback(
            query: "Adult unresponsive and not breathing, CPR steps",
            ranked: ranked,
            camps: camps
        )
        XCTAssertTrue(cprReply.contains("100 to 120 compressions"))
    }

    func testBleMeshManagerDeduplicatesOwnBroadcastAndHandlesMissingUsageDescriptionSafely() async throws {
        try await MainActor.run {
            let manager = BleMeshManager(localCallsign: "IOS-TEST")
            var received: [BleMeshPacket] = []
            manager.onPacketReceived = { packet in
                received.append(packet)
            }

            // Safely starts in headless XCTest without Info.plist Bluetooth key (never crashes)
            manager.start(initialCamps: CrisisSeedData.initialCamps)
            XCTAssertFalse(manager.bleStatus.isEmpty)

            // Broadcast marks m as seen so echoed relay with same m is dropped
            let camp = CrisisSeedData.initialCamps.first { $0.id == "camp-east" }!
            let sent = try XCTUnwrap(manager.broadcastCamp(camp, isUndo: false))
            let sentData = try XCTUnwrap(sent.encode())
            XCTAssertNil(manager.handleIncomingRawData(sentData))
            XCTAssertTrue(received.isEmpty)

            // Self-originated callsign is always dropped even with a fresh message ID
            let selfOriginFreshMsg = BleMeshPacket(
                v: 1, m: "fresh-self-msg", s: "IOS-TEST", id: camp.id,
                b: 9, st: "A", sf: 6, ver: camp.version + 2, t: 1_795_732_056_000, h: 1, u: 0
            )
            let selfOriginData = try XCTUnwrap(selfOriginFreshMsg.encode())
            XCTAssertNil(manager.handleIncomingRawData(selfOriginData))
            XCTAssertTrue(received.isEmpty)

            // updateReadCache defaults to h=0 and marks m as seen
            let cached = try XCTUnwrap(manager.updateReadCache(for: camp))
            XCTAssertEqual(cached.h, 0)
            let cachedData = try XCTUnwrap(cached.encode())
            XCTAssertNil(manager.handleIncomingRawData(cachedData))

            // Unseen peer packet is accepted once and dropped on duplicate
            let peerPacket = BleMeshPacket(
                v: 1, m: "peer-msg-01", s: "AND-4F2A", id: camp.id,
                b: 10, st: "A", sf: 6, ver: camp.version + 1, t: 1_795_732_055_000, h: 2, u: 0
            )
            let peerData = try XCTUnwrap(peerPacket.encode())
            XCTAssertEqual(manager.handleIncomingRawData(peerData), peerPacket)
            XCTAssertNil(manager.handleIncomingRawData(peerData))
            XCTAssertEqual(received, [peerPacket])

            manager.stop()
        }
    }

    @MainActor
    func testOfflineRulesFallbackSetsRanOnDeviceFalseAndExplainsReason() async {
        let service = HybridAiService()
        let response = await service.askFieldAssistant(
            query: "Which camp has the most water reserves?",
            camps: CrisisSeedData.initialCamps,
            offlineStrict: true
        )

        if response.sourceLabel == "Offline rules fallback" {
            XCTAssertFalse(response.ranOnDevice)
            XCTAssertFalse(response.engineNote.isEmpty)
            XCTAssertTrue(response.text.contains("Meridian Central Base Camp"))
        } else {
            // If running on an Apple Intelligence-enabled macOS 26 runner, real FoundationModels ran
            XCTAssertEqual(response.sourceLabel, "On-device · Apple Intelligence")
            XCTAssertTrue(response.ranOnDevice)
        }
    }

    func testSectorMiniMapGeometryAndSafestCorridorDetoursAroundHazards() {
        XCTAssertEqual(SectorMeridianMapData.mapWidth, 1000.0)
        XCTAssertEqual(SectorMeridianMapData.mapHeight, 580.0)
        XCTAssertEqual(SectorMeridianMapData.workerPoint, SectorMapPoint(x: 450.0, y: 265.0))
        XCTAssertEqual(SectorMeridianMapData.roadNodes.count, 13)
        XCTAssertEqual(SectorMeridianMapData.roadEdges.count, 19)
        XCTAssertEqual(SectorMeridianMapData.defaultHazards.count, 3)

        // Exact coordinate scaling into view space
        let scaledWorker = SectorMeridianMapData.scaledPoint(
            x: 450.0,
            y: 265.0,
            width: CGFloat(500.0),
            height: CGFloat(290.0)
        )
        XCTAssertEqual(Double(scaledWorker.x), 225.0, accuracy: 0.001)
        XCTAssertEqual(Double(scaledWorker.y), 132.5, accuracy: 0.001)

        // Direct clear corridor to camp-north
        let northIds = SectorMeridianMapData.safestCorridorNodeIds(toCampId: "camp-north", dangerWeight: 0.45)
        XCTAssertEqual(northIds, ["j-center", "camp-north"])

        // East route must take North Bypass around Collapsed Hwy-4 Overpass (j-east-direct)
        let eastIds = SectorMeridianMapData.safestCorridorNodeIds(toCampId: "camp-east", dangerWeight: 0.45)
        XCTAssertEqual(eastIds, ["j-center", "camp-north", "j-north-east", "camp-east"])
        XCTAssertFalse(eastIds.contains("j-east-direct"))

        // West route must detour via West Ridge Rd around Flash Flood Canal Crossing (j-canal)
        let westIds = SectorMeridianMapData.safestCorridorNodeIds(toCampId: "camp-west", dangerWeight: 0.45)
        XCTAssertEqual(westIds, ["j-center", "j-west-mid", "camp-west"])
        XCTAssertFalse(westIds.contains("j-canal"))

        // South route must avoid both Canal Crossing flood (j-canal) and Gas Leak spur (j-south-east)
        let southIds = SectorMeridianMapData.safestCorridorNodeIds(toCampId: "camp-south", dangerWeight: 0.45)
        XCTAssertEqual(southIds, ["j-center", "j-west-mid", "camp-west", "j-south-west", "camp-south"])
        XCTAssertFalse(southIds.contains("j-canal"))
        XCTAssertFalse(southIds.contains("j-south-east"))
    }

    func testFreeMoveWorkerRoutingFromArbitraryCoordinatesAvoidsHazards() throws {
        let camps = CrisisSeedData.initialCamps
        let westCamp = try XCTUnwrap(camps.first { $0.id == "camp-west" })
        let northCamp = try XCTUnwrap(camps.first { $0.id == "camp-north" })
        let eastCamp = try XCTUnwrap(camps.first { $0.id == "camp-east" })
        let southCamp = try XCTUnwrap(camps.first { $0.id == "camp-south" })

        // Coordinate clamping and inverse view-to-map projection stay inside [24...976, 24...556]
        let clampedMin = SectorMeridianMapData.mapPoint(
            from: CGPoint(x: -40.0, y: -20.0),
            width: 500.0,
            height: 290.0
        )
        XCTAssertEqual(clampedMin, SectorMapPoint(x: 24.0, y: 24.0))

        let clampedMax = SectorMeridianMapData.mapPoint(
            from: CGPoint(x: 600.0, y: 400.0),
            width: 500.0,
            height: 290.0
        )
        XCTAssertEqual(clampedMax, SectorMapPoint(x: 976.0, y: 556.0))

        // Near West (220, 440): Highland Ridge (camp-west) is optimal and path starts at exact worker coords
        let westRanked = SafePathRouter.rankOperationalCamps(workerX: 220, workerY: 440, camps: camps)
        XCTAssertEqual(westRanked.first?.camp.id, "camp-west")

        let westPoints = SectorMeridianMapData.safestCorridorPoints(
            fromX: 220,
            fromY: 440,
            to: westCamp,
            dangerWeight: 0.45
        )
        XCTAssertEqual(westPoints.first, SectorMapPoint(x: 220, y: 440))
        XCTAssertEqual(westPoints.last, SectorMapPoint(x: westCamp.x, y: westCamp.y))

        // Routing from West (220, 440) across the sector to camp-east avoids all 3 hazard nodes
        let westToEastIds = SectorMeridianMapData.safestCorridorNodeIds(
            fromX: 220,
            fromY: 440,
            toCampId: "camp-east",
            dangerWeight: 0.45
        )
        XCTAssertEqual(westToEastIds.last, "camp-east")
        XCTAssertFalse(westToEastIds.contains("j-east-direct"))
        XCTAssertFalse(westToEastIds.contains("j-canal"))
        XCTAssertFalse(westToEastIds.contains("j-south-east"))

        // Near NE (780, 140): Harbor Bridge (camp-east) is optimal on the clear east side of haz-1
        let neRanked = SafePathRouter.rankOperationalCamps(workerX: 780, workerY: 140, camps: camps)
        XCTAssertEqual(neRanked.first?.camp.id, "camp-east")

        // When camp-east is destroyed, worker at NE (780, 140) reroutes to St. Jude (camp-north) via North Bypass
        let withoutEast = camps.map { camp -> AidCampRecord in
            guard camp.id == "camp-east" else { return camp }
            return HybridAiService.applyingDestroyedState(to: camp)
        }
        let neFallbackRanked = SafePathRouter.rankOperationalCamps(workerX: 780, workerY: 140, camps: withoutEast)
        XCTAssertEqual(neFallbackRanked.first?.camp.id, "camp-north")

        let neToNorthIds = SectorMeridianMapData.safestCorridorNodeIds(
            fromX: 780,
            fromY: 140,
            toCampId: "camp-north",
            dangerWeight: 0.45
        )
        XCTAssertEqual(neToNorthIds, ["j-north-east", "camp-north"])

        let neToNorthPoints = SectorMeridianMapData.safestCorridorPoints(
            fromX: 780,
            fromY: 140,
            to: northCamp,
            dangerWeight: 0.45
        )
        XCTAssertEqual(neToNorthPoints.first, SectorMapPoint(x: 780, y: 140))
        XCTAssertEqual(neToNorthPoints.last, SectorMapPoint(x: northCamp.x, y: northCamp.y))
        XCTAssertEqual(neToNorthPoints.count, 3)

        // Routing from NE (780, 140) to Valley Clinic (camp-south) must detour around overpass, flood, and gas leak
        let neToSouthIds = SectorMeridianMapData.safestCorridorNodeIds(
            fromX: 780,
            fromY: 140,
            toCampId: "camp-south",
            dangerWeight: 0.45
        )
        XCTAssertEqual(neToSouthIds.first, "j-north-east")
        XCTAssertEqual(neToSouthIds.last, "camp-south")
        XCTAssertFalse(neToSouthIds.contains("j-east-direct"))
        XCTAssertFalse(neToSouthIds.contains("j-canal"))
        XCTAssertFalse(neToSouthIds.contains("j-south-east"))

        let neToSouthPoints = SectorMeridianMapData.safestCorridorPoints(
            fromX: 780,
            fromY: 140,
            to: southCamp,
            dangerWeight: 0.45
        )
        XCTAssertEqual(neToSouthPoints.first, SectorMapPoint(x: 780, y: 140))
        XCTAssertEqual(neToSouthPoints.last, SectorMapPoint(x: southCamp.x, y: southCamp.y))

        let neToEastPoints = SectorMeridianMapData.safestCorridorPoints(
            fromX: 780,
            fromY: 140,
            to: eastCamp,
            dangerWeight: 0.45
        )
        XCTAssertEqual(neToEastPoints.first, SectorMapPoint(x: 780, y: 140))
        XCTAssertEqual(neToEastPoints.last, SectorMapPoint(x: eastCamp.x, y: eastCamp.y))
    }

    func testBuildingResetCampsRestoresSeedValuesAndBumpsVersions() throws {
        let mutated = CrisisSeedData.initialCamps.map { camp -> AidCampRecord in
            if camp.id == "camp-east" {
                return HybridAiService.applyingDestroyedState(to: camp)
            }
            if camp.id == "camp-hq" {
                var bumped = camp
                bumped.availableBeds = 4
                bumped.status = "OVERCROWDED"
                bumped.version = 30
                return bumped
            }
            return camp
        }

        let reset = HybridAiService.buildingResetCamps(currentCamps: mutated)
        XCTAssertEqual(reset.count, CrisisSeedData.initialCamps.count)

        let seedEast = try XCTUnwrap(CrisisSeedData.initialCamps.first { $0.id == "camp-east" })
        let mutatedEast = try XCTUnwrap(mutated.first { $0.id == "camp-east" })
        let resetEast = try XCTUnwrap(reset.first { $0.id == "camp-east" })
        XCTAssertEqual(resetEast.status, seedEast.status)
        XCTAssertEqual(resetEast.availableBeds, seedEast.availableBeds)
        XCTAssertEqual(resetEast.safetyLevel, seedEast.safetyLevel)
        XCTAssertEqual(resetEast.version, max(mutatedEast.version, seedEast.version) + 1)

        let seedHq = try XCTUnwrap(CrisisSeedData.initialCamps.first { $0.id == "camp-hq" })
        let resetHq = try XCTUnwrap(reset.first { $0.id == "camp-hq" })
        XCTAssertEqual(resetHq.status, seedHq.status)
        XCTAssertEqual(resetHq.availableBeds, seedHq.availableBeds)
        XCTAssertEqual(resetHq.version, 31)
    }

    func testCloudModelCandidatesAndNeutralOnDeviceContext() {
        let candidates = HybridAiService.cloudModelCandidates(primary: "gemini-3.5-flash-lite")
        XCTAssertEqual(
            candidates,
            ["gemini-3.5-flash-lite", "gemini-3.8-flash", "gemini-2.5-flash-lite", "gemini-2.5-flash"]
        )
        XCTAssertTrue(HybridAiService.isAppCheckOrPermissionError("App Check attestation 403 failed"))
        XCTAssertTrue(HybridAiService.isNetworkUnavailableError("The Internet connection appears to be offline."))

        let destroyedCamps = CrisisSeedData.initialCamps.map { camp in
            camp.id == "camp-east" ? HybridAiService.applyingDestroyedState(to: camp) : camp
        }
        let ranked = SafePathRouter.rankOperationalCamps(workerX: 450, workerY: 265, camps: destroyedCamps)
        let neutralContext = HybridAiService.buildOnDeviceContext(
            camps: destroyedCamps,
            ranked: ranked,
            compact: false
        )
        XCTAssertTrue(neutralContext.contains("CLOSED_INOPERABLE"))
        XCTAssertFalse(neutralContext.contains("DESTROYED"))
    }

    func testNarrowCampMetricQueryReturnsFocusedFactWhileBroadQueryReturnsFullBriefing() {
        let camps = CrisisSeedData.initialCamps
        let ranked = SafePathRouter.rankOperationalCamps(workerX: 450, workerY: 265, camps: camps)

        let narrow = HybridAiService.buildLocalFallback(
            query: "what is the number of trauma kits in camp 1",
            ranked: ranked,
            camps: camps
        )
        XCTAssertTrue(narrow.contains("24 trauma kits"))
        XCTAssertTrue(narrow.contains("CAMP-01"))
        XCTAssertFalse(narrow.contains("power"))
        XCTAssertFalse(narrow.contains("Route:"))
        XCTAssertTrue(HybridAiService.isNarrowFactQuery("what is the number of trauma kits in camp 1", camps: camps))

        let broad = HybridAiService.buildLocalFallback(
            query: "Status of St. Jude Field Hospital?",
            ranked: ranked,
            camps: camps
        )
        XCTAssertTrue(broad.contains("24 trauma kits"))
        XCTAssertTrue(broad.contains("power"))
        XCTAssertTrue(broad.contains("Route:"))
        XCTAssertFalse(HybridAiService.isNarrowFactQuery("Status of St. Jude Field Hospital?", camps: camps))

        let withDestroyed = camps.map {
            $0.id == "camp-south" ? HybridAiService.applyingDestroyedState(to: $0) : $0
        }
        let rankedWithDestroyed = SafePathRouter.rankOperationalCamps(workerX: 450, workerY: 265, camps: withDestroyed)
        let leastBeds = HybridAiService.buildLocalFallback(
            query: "what is the camp with the least number of beds right now that is not destroyed.",
            ranked: rankedWithDestroyed,
            camps: withDestroyed
        )
        XCTAssertTrue(leastBeds.contains("fewest open beds"))
        XCTAssertFalse(leastBeds.contains("Valley Clinic Annex"))

        let cleanWater = HybridAiService.buildLocalFallback(
            query: "Which operational camp has the most clean water reserves right now?",
            ranked: ranked,
            camps: camps
        )
        XCTAssertTrue(cleanWater.contains("Meridian Central Base Camp"))
        XCTAssertTrue(cleanWater.contains("4200 L"))

        let closest = HybridAiService.buildLocalFallback(
            query: "Which operational camp is closest right now?",
            ranked: ranked,
            camps: camps
        )
        XCTAssertTrue(closest.contains("Closest operational camp:"))
        XCTAssertFalse(closest.contains("\u{2014}"))
    }

    func testNetworkPolicyStaysOnlineOnMobileDataAndSwitchesOfflineWhenSignalLostOrDeadWifi() {
        // 1. Online on Wi-Fi with live verified signal
        var state = NetworkOfflinePolicy.onNetworkChanged(
            current: OfflineModeState(),
            snapshot: NetworkSnapshot(hasWifiTransport: true, hasCellularTransport: false, hasUsableSignal: true)
        )
        XCTAssertFalse(state.offlineMode)

        // 2. Wi-Fi turned OFF while mobile data has a live signal -> MUST stay Online
        state = NetworkOfflinePolicy.onNetworkChanged(
            current: state,
            snapshot: NetworkSnapshot(hasWifiTransport: false, hasCellularTransport: true, hasUsableSignal: true)
        )
        XCTAssertFalse(state.offlineMode)
        XCTAssertNil(state.autoOfflineReason)

        // 3. Both Wi-Fi and mobile data turned OFF -> automatically switches to Offline
        state = NetworkOfflinePolicy.onNetworkChanged(
            current: state,
            snapshot: NetworkSnapshot(hasWifiTransport: false, hasCellularTransport: false, hasUsableSignal: false)
        )
        XCTAssertTrue(state.offlineMode)
        XCTAssertEqual(state.autoOfflineReason, "No Wi-Fi or mobile signal")

        // 4. Wi-Fi connected to dead router (no actual internet signal) -> Offline with Wi-Fi no-signal reason
        state = NetworkOfflinePolicy.onNetworkChanged(
            current: state,
            snapshot: NetworkSnapshot(hasWifiTransport: true, hasCellularTransport: false, hasUsableSignal: false)
        )
        XCTAssertTrue(state.offlineMode)
        XCTAssertEqual(state.autoOfflineReason, "Wi-Fi has no internet signal")

        // 5. Real internet signal returns -> automatically restores Online
        state = NetworkOfflinePolicy.onNetworkChanged(
            current: state,
            snapshot: NetworkSnapshot(hasWifiTransport: true, hasCellularTransport: false, hasUsableSignal: true)
        )
        XCTAssertFalse(state.offlineMode)
        XCTAssertNil(state.autoOfflineReason)
    }

    func testSwitchFromOfflineToOnlineBlocksWithoutSignalAndWarnsWhenWeakOrFlapping() {
        let offline = OfflineModeState(offlineMode: true, manualOffline: true)

        // 1. Both Wi-Fi and mobile data OFF -> BLOCKED
        let bothOff = NetworkOfflinePolicy.evaluateSwitchToOnline(
            current: offline,
            snapshot: NetworkSnapshot(hasWifiTransport: false, hasCellularTransport: false, hasUsableSignal: false)
        )
        if case .blocked(let msg) = bothOff {
            XCTAssertTrue(msg.contains("Wi-Fi and mobile data"))
        } else {
            XCTFail("Expected .blocked when both Wi-Fi and mobile data are off")
        }

        // 2. Weak or flapping on-and-off signal -> WARN before switching Online
        let assessment = NetworkOfflinePolicy.evaluateSignalQuality(
            hasUsableSignal: true,
            latencyMs: 1180,
            hadRetry: true,
            isConstrained: false,
            recentDropCount: 2,
            recentFailureCount: 1
        )
        XCTAssertEqual(assessment.quality, .unstable)
        let unstable = NetworkOfflinePolicy.evaluateSwitchToOnline(
            current: offline,
            snapshot: NetworkSnapshot(
                hasWifiTransport: true,
                hasCellularTransport: false,
                hasUsableSignal: true,
                signalQuality: assessment.quality,
                signalDetail: assessment.detail
            )
        )
        if case .warnUnstable(let detail) = unstable {
            XCTAssertFalse(detail.isEmpty)
        } else {
            XCTFail("Expected .warnUnstable when signal is weak or flapping")
        }

        // 3. Good mobile data signal -> ALLOWED immediately
        let goodMobile = NetworkOfflinePolicy.evaluateSwitchToOnline(
            current: offline,
            snapshot: NetworkSnapshot(
                hasWifiTransport: false,
                hasCellularTransport: true,
                hasUsableSignal: true,
                signalQuality: .good
            )
        )
        if case .allowed(let nextState) = goodMobile {
            XCTAssertFalse(nextState.offlineMode)
        } else {
            XCTFail("Expected .allowed on healthy mobile data signal")
        }
    }

    @MainActor
    func testBleMeshTextPacketCrossPlatformParityAndManagerRouting() async throws {
        // 1. Decode an Android/Web wire-format nearby text message packet
        let androidJson = #"{"v":1,"k":"msg","m":"and-msg-42","s":"AND-9A1F","txt":"Need trauma kits at East Gate","sev":"C","bc":0,"t":1764283001000,"h":3}"#
        let decoded = try XCTUnwrap(BleMeshTextPacket.decode(Data(androidJson.utf8)))
        XCTAssertEqual(decoded.m, "and-msg-42")
        XCTAssertEqual(decoded.s, "AND-9A1F")
        XCTAssertEqual(decoded.txt, "Need trauma kits at East Gate")
        XCTAssertEqual(decoded.sev, "C")
        XCTAssertEqual(decoded.severityLabel, "CRITICAL")
        XCTAssertFalse(decoded.isBroadcast)
        XCTAssertNil(BleMeshPacket.decode(Data(androidJson.utf8)))

        // 2. Relay preserves message ID and decrements hop count
        let relayed = try XCTUnwrap(decoded.relayed())
        XCTAssertEqual(relayed.m, "and-msg-42")
        XCTAssertEqual(relayed.h, 2)

        // 3. Long Base Camp broadcast encodes strictly within 180 UTF-8 bytes
        let longBc = BleMeshTextPacket(
            m: "bc-hq-001",
            s: "BASE-HQ",
            txt: "Evacuate Sector 4 immediately: bridge flooding confirmed, move north to Highland Shelter now and report headcount",
            sev: "CRITICAL",
            bc: 1,
            t: 1764283009000,
            h: 2
        )
        let encodedBc = try XCTUnwrap(longBc.encode())
        XCTAssertLessThanOrEqual(encodedBc.count, BleMeshSpec.maxPayloadBytes)
        let decodedBc = try XCTUnwrap(BleMeshTextPacket.decode(encodedBc))
        XCTAssertTrue(decodedBc.isBroadcast)
        XCTAssertEqual(decodedBc.sev, "C")

        // 4. BleMeshManager routes incoming text packet once, deduplicates repeats, ignores self
        let manager = BleMeshManager(localCallsign: "IOS-7777")
        var received: [BleMeshTextPacket] = []
        manager.onTextPacketReceived = { received.append($0) }

        _ = manager.handleIncomingRawData(Data(androidJson.utf8))
        _ = manager.handleIncomingRawData(Data(androidJson.utf8)) // duplicate dropped
        XCTAssertEqual(received.count, 1)
        XCTAssertEqual(received.first?.m, "and-msg-42")

        let selfPacket = BleMeshTextPacket(
            m: "self-01",
            s: "IOS-7777",
            txt: "Echo test",
            sev: "I",
            bc: 0,
            t: 1764283010000,
            h: 3
        )
        _ = manager.handleIncomingRawData(try XCTUnwrap(selfPacket.encode()))
        XCTAssertEqual(received.count, 1)
    }

    func testPlayDemoSequenceMatchesCanonicalOneMinuteMobileTimelineAndExactStepRates() {
        XCTAssertEqual(DemoSequence.maxAllowedDurationMs, 150_000)
        XCTAssertEqual(DemoSequence.totalDurationMs, 60_000)
        XCTAssertLessThanOrEqual(DemoSequence.totalDurationMs, DemoSequence.maxAllowedDurationMs)
        XCTAssertEqual(DemoSequence.tickIntervalMs, 200)
        XCTAssertEqual(DemoSequence.steps.count, 6)

        let expectedIds = [
            "mobile_live_beds",
            "mobile_firebase_ai_online",
            "mobile_offline_hybrid_ai",
            "mobile_ble_mesh_chat",
            "mobile_destroy_reroute",
            "mobile_protocols_restore"
        ]
        XCTAssertEqual(DemoSequence.steps.map(\.id.rawValue), expectedIds)

        var cursor = 0
        for (idx, step) in DemoSequence.steps.enumerated() {
            XCTAssertEqual(step.offsetMs, cursor)
            XCTAssertGreaterThan(step.durationMs, 0)
            XCTAssertGreaterThan(step.effectDelayMs, 0)
            XCTAssertLessThan(step.effectDelayMs, step.durationMs)
            XCTAssertEqual(DemoSequence.resolveStepIndex(elapsedMs: step.offsetMs), idx)
            XCTAssertEqual(DemoSequence.resolveBeat(elapsedMs: step.offsetMs, stepIndex: idx), .action)
            XCTAssertEqual(DemoSequence.resolveBeat(elapsedMs: step.offsetMs + step.effectDelayMs - 1, stepIndex: idx), .action)
            XCTAssertEqual(DemoSequence.resolveBeat(elapsedMs: step.offsetMs + step.effectDelayMs, stepIndex: idx), .effect)
            if idx > 0 {
                XCTAssertEqual(DemoSequence.resolveStepIndex(elapsedMs: step.offsetMs - 1), idx - 1)
            }
            cursor += step.durationMs
        }
        XCTAssertEqual(cursor, DemoSequence.totalDurationMs)
        XCTAssertEqual(DemoSequence.computeProgress(elapsedMs: 0), 0.0, accuracy: 0.0001)
        XCTAssertEqual(DemoSequence.computeProgress(elapsedMs: 30_000), 0.5, accuracy: 0.0001)
        XCTAssertEqual(DemoSequence.computeProgress(elapsedMs: 60_000), 1.0, accuracy: 0.0001)
        XCTAssertEqual(DemoSequence.formatClock(0), "00:00")
        XCTAssertEqual(DemoSequence.formatClock(40_000), "00:40")
        XCTAssertEqual(DemoSequence.formatClock(60_000), "01:00")
    }
}
