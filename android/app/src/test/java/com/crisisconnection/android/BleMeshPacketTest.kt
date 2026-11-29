package com.crisisconnection.android

import com.crisisconnection.android.data.CrisisSeedData
import java.nio.charset.StandardCharsets
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BleMeshPacketTest {
    @Test
    fun wireSpecUuidAndSizeConstantsMatchCrossPlatformContract() {
        assertEquals("7C1D0001-4B52-4953-4953-434F4E4E4543", BleMeshSpec.SERVICE_UUID_STRING)
        assertEquals("7C1D0002-4B52-4953-4953-434F4E4E4543", BleMeshSpec.CHARACTERISTIC_UUID_STRING)
        assertEquals(180, BleMeshSpec.MAX_PAYLOAD_BYTES)
    }

    @Test
    fun encodeAndDecodeRoundTripWithinByteLimit() {
        val packet = BleMeshPacket(
            v = 1,
            m = "m4f2a9c01",
            s = "AND-4F2A",
            id = "camp-east",
            b = 12,
            st = "A",
            sf = 7,
            ver = 15,
            t = 1764282454123L,
            h = 3,
            u = 0
        )

        val json = BleMeshCodec.encodeToJson(packet)
        assertEquals(
            """{"v":1,"m":"m4f2a9c01","s":"AND-4F2A","id":"camp-east","b":12,"st":"A","sf":7,"ver":15,"t":1764282454123,"h":3,"u":0}""",
            json
        )

        val encoded = BleMeshCodec.encode(packet)
        assertTrue("Expected <= 180 bytes, got ${encoded.size}", encoded.size <= BleMeshSpec.MAX_PAYLOAD_BYTES)

        val decoded = BleMeshCodec.decode(encoded)
        assertEquals(packet, decoded)
    }

    @Test
    fun decodesCrossPlatformJsonRegardlessOfKeyOrderAndWhitespace() {
        val iosStyleJson =
            """{ "u": 1, "h": 2, "t": 1764282999000, "ver": 9, "sf": 5, "st": "D", "b": 4, "id": "camp-south", "s": "IOS-9B1C", "m": "ios8812", "v": 1 }"""
        val decoded = BleMeshCodec.decode(iosStyleJson.toByteArray(StandardCharsets.UTF_8))
        assertNotNull(decoded)
        assertEquals("IOS-9B1C", decoded!!.s)
        assertEquals("camp-south", decoded.id)
        assertEquals("D", decoded.st)
        assertEquals(4, decoded.b)
        assertEquals(2, decoded.h)
        assertTrue(decoded.undoOverride)
    }

    @Test
    fun statusMappingCoversAllFourWireCodes() {
        assertEquals("A", BleMeshCodec.statusToCode("ACTIVE"))
        assertEquals("O", BleMeshCodec.statusToCode("OVERCROWDED"))
        assertEquals("D", BleMeshCodec.statusToCode("DAMAGED"))
        assertEquals("X", BleMeshCodec.statusToCode("DESTROYED"))

        assertEquals("ACTIVE", BleMeshCodec.statusFromCode("A"))
        assertEquals("OVERCROWDED", BleMeshCodec.statusFromCode("O"))
        assertEquals("DAMAGED", BleMeshCodec.statusFromCode("D"))
        assertEquals("DESTROYED", BleMeshCodec.statusFromCode("X"))
        assertNull(BleMeshCodec.statusFromCode("Z"))
    }

    @Test
    fun decodeRejectsMalformedOrInvalidPackets() {
        assertNull(BleMeshCodec.decode(ByteArray(0)))
        assertNull(BleMeshCodec.decodeFromJson("""{"v":2,"m":"x","s":"AND-1","id":"camp-hq","b":5,"st":"A","sf":8,"ver":1,"t":100,"h":2,"u":0}"""))
        assertNull(BleMeshCodec.decodeFromJson("""{"v":1,"m":"x","s":"AND-1","id":"camp-hq","b":5,"st":"Q","sf":8,"ver":1,"t":100,"h":2,"u":0}"""))
        assertNull(BleMeshCodec.decodeFromJson("""{"v":1,"m":"","s":"AND-1","id":"camp-hq","b":5,"st":"A","sf":8,"ver":1,"t":100,"h":2,"u":0}"""))
        assertNull(BleMeshCodec.decodeFromJson("""{"v":1,"m":"x","s":"AND-1","id":"camp-hq","b":5,"st":"A","sf":11,"ver":1,"t":100,"h":2,"u":0}"""))
        assertNull(BleMeshCodec.decodeFromJson("""{"v":1,"m":"x","s":"AND-1","id":"camp-hq","b":5,"st":"A","sf":8,"ver":1,"t":100,"h":4,"u":0}"""))
        assertNull(BleMeshCodec.decodeFromJson("""{"v":1,"m":"x","s":"AND-1","id":"camp-hq","b":5,"st":"A","sf":8,"ver":1,"t":0,"h":2,"u":0}"""))
        assertNull(BleMeshCodec.decodeFromJson("not json"))

        val zeroTimestamp = BleMeshPacket(
            m = "bad-ts",
            s = "AND-1",
            id = "camp-hq",
            b = 5,
            st = "A",
            sf = 8,
            ver = 1,
            t = 0L,
            h = 2,
            u = 0
        )
        assertTrue(runCatching { BleMeshCodec.encode(zeroTimestamp) }.isFailure)
    }

    @Test
    fun deduplicatorDropsDuplicatesAndEvictsOldestBeyondCapacity() {
        val dedupe = BleMessageDeduplicator(maxSize = 3)
        assertTrue(dedupe.tryRecord("m1"))
        assertTrue(dedupe.tryRecord("m2"))
        assertTrue(dedupe.tryRecord("m3"))
        assertFalse(dedupe.tryRecord("m2")) // duplicate also refreshes m2 recency

        // Inserting m4 should evict m1 (oldest), keeping m2, m3, m4
        assertTrue(dedupe.tryRecord("m4"))
        assertEquals(3, dedupe.size())
        assertFalse(dedupe.hasSeen("m1"))
        assertTrue(dedupe.hasSeen("m2"))
        assertTrue(dedupe.hasSeen("m3"))
        assertTrue(dedupe.hasSeen("m4"))
        assertTrue(dedupe.tryRecord("m1"))
    }

    @Test
    fun hopDecrementPreservesMessageIdAndStopsAtZero() {
        val p3 = BleMeshPacket(
            m = "relay-99",
            s = "WEB-1A2B",
            id = "camp-north",
            b = 6,
            st = "A",
            sf = 8,
            ver = 12,
            t = 1764282500000L,
            h = 3,
            u = 0
        )
        val p2 = p3.forRelay()
        assertNotNull(p2)
        assertEquals("relay-99", p2!!.m)
        assertEquals(2, p2.h)

        val p1 = p2.forRelay()
        assertEquals(1, p1!!.h)

        val p0 = p1.forRelay()
        assertEquals(0, p0!!.h)

        assertNull(p0.forRelay())
    }

    @Test
    fun mergeAcceptsHigherVersionAndRejectsStaleVersion() {
        val local = CrisisSeedData.initialCamps.first { it.id == "camp-east" }.copy(
            version = 10,
            availableBeds = 14,
            status = "ACTIVE",
            lastUpdatedMs = 2000L
        )

        val stale = BleMeshPacket(
            m = "old-1",
            s = "IOS-1111",
            id = "camp-east",
            b = 8,
            st = "A",
            sf = 5,
            ver = 9,
            t = 5000L,
            h = 2,
            u = 0
        )
        val staleResult = BleMeshMerger.mergeCamp(local, stale)
        assertFalse(staleResult.accepted)
        assertNull(staleResult.relayPacket)
        assertEquals(14, staleResult.updatedCamp.availableBeds)

        val newer = stale.copy(m = "new-1", ver = 11, b = 3, st = "O", t = 2500L, h = 2)
        val newerResult = BleMeshMerger.mergeCamp(local, newer)
        assertTrue(newerResult.accepted)
        assertTrue(newerResult.stateChanged)
        assertEquals(3, newerResult.updatedCamp.availableBeds)
        assertEquals("OVERCROWDED", newerResult.updatedCamp.status)
        assertEquals(11, newerResult.updatedCamp.version)
        val relay = newerResult.relayPacket
        assertNotNull(relay)
        assertEquals(1, relay!!.h)
        assertEquals("new-1", relay.m)
    }

    @Test
    fun mergeBreaksEqualVersionTieByTimestamp() {
        val local = CrisisSeedData.initialCamps.first { it.id == "camp-north" }.copy(
            version = 11,
            availableBeds = 9,
            status = "ACTIVE",
            lastUpdatedMs = 5000L
        )

        val olderSameVer = BleMeshPacket(
            m = "eq-old",
            s = "WEB-AAAA",
            id = "camp-north",
            b = 4,
            st = "O",
            sf = 8,
            ver = 11,
            t = 5000L,
            h = 2,
            u = 0
        )
        assertFalse(BleMeshMerger.mergeCamp(local, olderSameVer).accepted)

        val newerSameVer = olderSameVer.copy(m = "eq-new", t = 5100L)
        val res = BleMeshMerger.mergeCamp(local, newerSameVer)
        assertTrue(res.accepted)
        assertTrue(res.stateChanged)
        assertEquals(4, res.updatedCamp.availableBeds)
        assertEquals("OVERCROWDED", res.updatedCamp.status)
        assertEquals(5100L, res.updatedCamp.lastUpdatedMs)
    }

    @Test
    fun undoOverrideRevertsHigherVersionDestroyedCamp() {
        val destroyedLocal = CrisisSeedData.initialCamps.first { it.id == "camp-east" }.copy(
            status = "DESTROYED",
            availableBeds = 0,
            safetyLevel = 1,
            version = 14,
            lastUpdatedMs = 9000L
        )

        val undoPacket = BleMeshPacket(
            m = "undo-77",
            s = "IOS-2222",
            id = "camp-east",
            b = 14,
            st = "A",
            sf = 5,
            ver = 11,
            t = 9500L,
            h = 3,
            u = 1
        )

        val listResult = BleMeshMerger.mergeIntoList(
            CrisisSeedData.initialCamps.map { if (it.id == "camp-east") destroyedLocal else it },
            undoPacket
        )

        assertTrue(listResult.accepted)
        assertTrue(listResult.stateChanged)
        val restored = listResult.camps.first { it.id == "camp-east" }
        assertEquals("ACTIVE", restored.status)
        assertEquals(14, restored.availableBeds)
        assertEquals(5, restored.safetyLevel)
        assertEquals(14, restored.version)
        val undoRelay = listResult.relayPacket
        assertNotNull(undoRelay)
        assertEquals(2, undoRelay!!.h)
        assertTrue(undoRelay.undoOverride)

        val monotonicUndo = undoPacket.copy(m = "undo-78", ver = 15, t = 9600L)
        val monotonicRes = BleMeshMerger.mergeCamp(destroyedLocal, monotonicUndo)
        assertTrue(monotonicRes.accepted)
        assertEquals(15, monotonicRes.updatedCamp.version)
    }

    @Test
    fun preparedWriteBufferReassemblesAttLongWriteChunksAndClearsOnCancel() {
        val packet = BleMeshPacket(
            m = "long-write-1",
            s = "WEB-4F2A",
            id = "camp-east",
            b = 11,
            st = "A",
            sf = 7,
            ver = 16,
            t = 1764282777000L,
            h = 3,
            u = 0
        )
        val fullBytes = BleMeshCodec.encode(packet)
        val buffer = BlePreparedWriteBuffer()

        // Simulate 18-byte ATT Prepare Write chunks over a 23-byte MTU link
        var offset = 0
        while (offset < fullBytes.size) {
            val end = minOf(offset + 18, fullBytes.size)
            assertTrue(buffer.append(offset, fullBytes.copyOfRange(offset, end)))
            offset = end
        }
        val assembled = buffer.assembleAndClear()
        assertEquals(packet, BleMeshCodec.decode(assembled))

        // Out-of-bounds offset rejected and cancel clears cleanly
        assertFalse(buffer.append(BleMeshSpec.MAX_DECODE_BYTES, byteArrayOf(1)))
        assertTrue(buffer.append(0, byteArrayOf(1, 2, 3)))
        buffer.clear()
        assertEquals(0, buffer.assembleAndClear().size)
    }

    @Test
    fun offlineFallbackAnswersWaterSuppliesCampAndProtocolQueries() {
        val repo = HybridAiRepository()
        val camps = CrisisSeedData.initialCamps
        val ranked = SafePathRouter.rankOperationalCamps(450.0, 265.0, camps)

        val waterAns = repo.buildLocalFallback("Which camp has the most water reserves?", ranked, camps)
        assertTrue(waterAns.contains("Meridian Central Base Camp"))
        assertTrue(waterAns.contains("4200 L"))

        val supplyAns = repo.buildLocalFallback("Show trauma kits and generator power hours", ranked, camps)
        assertTrue(supplyAns.contains("trauma kits"))
        assertTrue(supplyAns.contains("power"))

        val campAns = repo.buildLocalFallback("What is the status of Valley Clinic Annex?", ranked, camps)
        assertTrue(campAns.contains("Valley Clinic Annex"))
        assertTrue(campAns.contains("DAMAGED"))

        val cprAns = repo.buildLocalFallback("Unresponsive adult not breathing CPR", ranked, camps)
        assertTrue(cprAns.contains("Adult and Child CPR"))
        assertTrue(cprAns.contains("Nearest safe evacuation camp"))

        val withDestroyed = camps.map {
            if (it.id == "camp-south") it.copy(status = "DESTROYED", availableBeds = 0) else it
        }
        val rankedWithDestroyed = SafePathRouter.rankOperationalCamps(450.0, 265.0, withDestroyed)
        val leastBeds = repo.buildLocalFallback(
            "what is the camp with the least number of beds right now that is not destroyed.",
            rankedWithDestroyed,
            withDestroyed
        )
        assertTrue(leastBeds.contains("fewest open beds"))
        assertFalse(leastBeds.contains("Valley Clinic Annex"))

        val cleanWaterAns = repo.buildLocalFallback(
            "Which operational camp has the most clean water reserves right now?",
            ranked,
            camps
        )
        assertTrue(cleanWaterAns.contains("Meridian Central Base Camp"))
        assertTrue(cleanWaterAns.contains("4200 L"))

        val closestAns = repo.buildLocalFallback(
            "Which operational camp is closest right now?",
            ranked,
            camps
        )
        assertTrue(closestAns.contains("Closest operational camp:"))
        assertFalse(closestAns.contains("\u2014"))
    }

    @Test
    fun textMessagePacketEncodesDecodesRelaysAndFitsMtuBudget() {
        val packet = BleMeshTextPacket(
            v = 1,
            m = "txt-991a",
            s = "AND-4F2A",
            txt = "Need trauma kits at East Gate, 2 patients stable",
            sev = "W",
            bc = 0,
            t = 1764283000123L,
            h = 3
        )

        val encoded = BleMeshCodec.encodeText(packet)
        assertTrue("Expected <= 180 bytes, got ${encoded.size}", encoded.size <= BleMeshSpec.MAX_PAYLOAD_BYTES)
        val json = String(encoded, StandardCharsets.UTF_8)
        assertTrue(json.contains("\"k\":\"msg\""))

        // Must NOT be mistakenly decoded as a camp packet
        assertNull(BleMeshCodec.decode(encoded))

        val decoded = BleMeshCodec.decodeText(encoded)
        assertEquals(packet, decoded)
        assertFalse(decoded!!.isBroadcast)

        val relayed = decoded.forRelay()
        assertNotNull(relayed)
        assertEquals(2, relayed!!.h)
        assertEquals("txt-991a", relayed.m)

        // Base Camp broadcast packet (bc=1) with long UTF-8 text safely trims within 180 bytes
        val longBroadcast = BleMeshTextPacket(
            m = "bc-alert-01",
            s = "BASE-HQ",
            txt = "Evacuate Sector 4 immediately: bridge flooding confirmed, move north to Highland Shelter now!! Extra padding text",
            sev = "CRITICAL",
            bc = 1,
            t = 1764283009999L,
            h = 2
        )
        val bcBytes = BleMeshCodec.encodeText(longBroadcast)
        assertTrue("Expected <= 180 bytes, got ${bcBytes.size}", bcBytes.size <= BleMeshSpec.MAX_PAYLOAD_BYTES)
        val bcDecoded = BleMeshCodec.decodeText(bcBytes)
        assertNotNull(bcDecoded)
        assertTrue(bcDecoded!!.isBroadcast)
        assertEquals("C", bcDecoded.sev)
        assertEquals("CRITICAL", BleMeshCodec.severityFromCode(bcDecoded.sev))
    }

    @Test
    fun playDemoSequenceMatchesCanonicalOneMinuteMobileTimelineAndExactStepRates() {
        assertEquals(150_000L, DemoSequence.MAX_ALLOWED_DURATION_MS)
        assertEquals(60_000L, DemoSequence.TOTAL_DURATION_MS)
        assertTrue(DemoSequence.TOTAL_DURATION_MS <= DemoSequence.MAX_ALLOWED_DURATION_MS)
        assertEquals(200L, DemoSequence.TICK_INTERVAL_MS)
        assertEquals(6, DemoSequence.steps.size)

        val expectedIds = listOf(
            "mobile_live_beds",
            "mobile_firebase_ai_online",
            "mobile_offline_hybrid_ai",
            "mobile_ble_mesh_chat",
            "mobile_destroy_reroute",
            "mobile_protocols_restore"
        )
        assertEquals(expectedIds, DemoSequence.steps.map { it.id.wireId })

        var cursor = 0L
        DemoSequence.steps.forEachIndexed { idx, step ->
            assertEquals(cursor, step.offsetMs)
            assertTrue(step.durationMs > 0L)
            assertTrue(step.effectDelayMs in 1L until step.durationMs)
            assertEquals(idx, DemoSequence.resolveStepIndex(step.offsetMs))
            assertEquals(DemoBeat.ACTION, DemoSequence.resolveBeat(step.offsetMs, idx))
            assertEquals(DemoBeat.ACTION, DemoSequence.resolveBeat(step.offsetMs + step.effectDelayMs - 1L, idx))
            assertEquals(DemoBeat.EFFECT, DemoSequence.resolveBeat(step.offsetMs + step.effectDelayMs, idx))
            if (idx > 0) {
                assertEquals(idx - 1, DemoSequence.resolveStepIndex(step.offsetMs - 1L))
            }
            cursor += step.durationMs
        }
        assertEquals(DemoSequence.TOTAL_DURATION_MS, cursor)
        assertEquals(0f, DemoSequence.computeProgress(0L), 0.0001f)
        assertEquals(0.5f, DemoSequence.computeProgress(30_000L), 0.0001f)
        assertEquals(1f, DemoSequence.computeProgress(60_000L), 0.0001f)
        assertEquals("00:00", DemoSequence.formatClock(0L))
        assertEquals("00:40", DemoSequence.formatClock(40_000L))
        assertEquals("01:00", DemoSequence.formatClock(60_000L))
    }
}
