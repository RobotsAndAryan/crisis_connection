import { describe, expect, it } from 'vitest';
import {
  INITIAL_AID_CAMPS,
  INITIAL_FIELD_REPORTS,
  INITIAL_HAZARD_ZONES,
  INITIAL_PROTOCOLS,
  INITIAL_UNCERTAINTY_LOGS,
} from '../../data/seedData';
import { computeRouteToCamp, findBestCampRoutes } from '../pathfinding';
import { computeAdaptiveMeshCycle, mergeMeshCamps } from '../meshSync';
import { mergeCloudCampsIntoLocal } from '../localStorageDb';
import {
  applyBleCampUpdate,
  BLE_MESH_CHAR_UUID,
  BLE_MESH_CHAR_UUID_CANONICAL,
  BLE_MESH_MAX_BYTES,
  BLE_MESH_SERVICE_UUID,
  BLE_MESH_SERVICE_UUID_CANONICAL,
  BlePacketDeduplicator,
  bleBroadcastMsgId,
  bleCodeToCampStatus,
  bleCodeToSeverity,
  campStatusToBleCode,
  createBleMeshPacket,
  createBleMeshTextPacket,
  decodeBleMeshPacket,
  decodeBleMeshTextPacket,
  encodeBleMeshPacket,
  encodeBleMeshTextPacket,
} from '../bleMeshClient';
import {
  buildDeterministicLocalFallback,
  detectPatternsAndForecastCloud,
  queryFieldAssistantStream,
  resolveConflictsCloud,
} from '../hybridAI';
import {
  computeDemoProgress,
  DEMO_MAX_ALLOWED_DURATION_MS,
  DEMO_SEQUENCE_STEPS,
  DEMO_TICK_INTERVAL_MS,
  DEMO_TOTAL_DURATION_MS,
  MOBILE_DEMO_SEQUENCE_STEPS,
  formatDemoClock,
  resolveDemoBeat,
  resolveDemoStepIndex,
} from '../../data/demoSequence';
import {
  applyConflictResolutionCommit,
  computeDemoConflictCommitSchedule,
} from '../../App';
import { WebNetworkOfflinePolicy, WebNetworkSnapshot } from '../networkMonitor';

describe('Crisis Connection: Safest & Shortest Pathfinding (distance × danger)', () => {
  it('routes around Collapsed Hwy-4 Overpass when heading to Camp East', () => {
    const campEast = INITIAL_AID_CAMPS.find((c) => c.id === 'camp-east')!;
    const workerPos = { x: 450, y: 265 };

    const pureShort = computeRouteToCamp(workerPos, campEast, INITIAL_HAZARD_ZONES, 0)!;
    const safePath = computeRouteToCamp(workerPos, campEast, INITIAL_HAZARD_ZONES, 0.7)!;

    expect(pureShort.hazardsCrossed).toContain('Collapsed Hwy-4 Overpass');
    expect(safePath.hazardsCrossed).not.toContain('Collapsed Hwy-4 Overpass');
    expect(safePath.maxDangerLevel).toBeLessThan(pureShort.maxDangerLevel);
  });

  it('excludes DESTROYED camps from optimal evacuation routes', () => {
    const workerPos = { x: 520, y: 115 }; // right next to St. Jude (camp-north)
    const campsWithNorthDestroyed = INITIAL_AID_CAMPS.map((c) =>
      c.id === 'camp-north' ? { ...c, status: 'DESTROYED' as const, availableBeds: 0 } : c
    );

    const res = findBestCampRoutes(workerPos, campsWithNorthDestroyed, INITIAL_HAZARD_ZONES, 0.45, 1);
    expect(res.safestOptimalRoute).not.toBeNull();
    expect(res.safestOptimalRoute?.campId).not.toBe('camp-north');
  });

  it('dynamically reroutes when a new hazard is dropped on a corridor', () => {
    const campNorth = INITIAL_AID_CAMPS.find((c) => c.id === 'camp-north')!;
    const workerPos = { x: 450, y: 265 };
    const before = computeRouteToCamp(workerPos, campNorth, INITIAL_HAZARD_ZONES, 0.8)!;

    const blockedHazards = [
      ...INITIAL_HAZARD_ZONES,
      {
        id: 'haz-block-direct',
        name: 'Fresh Aftershock Landslide',
        type: 'COLLAPSE' as const,
        coords: { x: 485, y: 185 },
        radius: 65,
        dangerLevel: 10,
        active: true,
        description: 'Blocks direct center-to-north road',
        reportedBy: 'Test Scout',
        timestamp: new Date().toISOString(),
      },
    ];
    const after = computeRouteToCamp(workerPos, campNorth, blockedHazards, 0.8)!;
    expect(after.nodeIds).not.toEqual(before.nodeIds);
    expect(after.hazardsCrossed).not.toContain('Fresh Aftershock Landslide');
  });

  it('dynamically reroutes from moved arbitrary workerPos coordinates without locking to j-center', () => {
    // Move near Highland Ridge Shelter (camp-west at 255, 455)
    const westPos = { x: 200, y: 470 };
    const westRes = findBestCampRoutes(westPos, INITIAL_AID_CAMPS, INITIAL_HAZARD_ZONES, 0.45, 1);
    expect(westRes.safestOptimalRoute).not.toBeNull();
    expect(westRes.safestOptimalRoute?.campId).toBe('camp-west');
    expect(westRes.safestOptimalRoute?.points[0]).toEqual(westPos);
    expect(westRes.safestOptimalRoute?.nodeIds[0]).not.toBe('j-center');

    // Move near Meridian Central Base Camp (camp-hq at 140, 120)
    const hqPos = { x: 110, y: 145 };
    const hqRes = findBestCampRoutes(hqPos, INITIAL_AID_CAMPS, INITIAL_HAZARD_ZONES, 0.45, 1);
    expect(hqRes.safestOptimalRoute).not.toBeNull();
    expect(hqRes.safestOptimalRoute?.campId).toBe('camp-hq');
    expect(hqRes.safestOptimalRoute?.points[0]).toEqual(hqPos);
    expect(hqRes.safestOptimalRoute?.nodeIds[0]).not.toBe('j-center');

    // Move east of the Collapsed Overpass near Harbor Bridge (camp-east at 830, 265)
    const eastPos = { x: 880, y: 245 };
    const eastRes = findBestCampRoutes(eastPos, INITIAL_AID_CAMPS, INITIAL_HAZARD_ZONES, 0.45, 1);
    expect(eastRes.safestOptimalRoute).not.toBeNull();
    expect(eastRes.safestOptimalRoute?.campId).toBe('camp-east');
    expect(eastRes.safestOptimalRoute?.points[0]).toEqual(eastPos);
    expect(eastRes.safestOptimalRoute?.hazardsCrossed).toEqual([]);

    // Move just outside Collapsed Overpass (650, 265, r=78) at (560, 265):
    // closer in Euclidean distance to hazardous j-east-direct (90px) than j-center (110px),
    // so safe routing must pick a hazard-free entry node instead of walking into the collapse zone
    const nearHazardPos = { x: 560, y: 265 };
    const safeAvoidRes = findBestCampRoutes(
      nearHazardPos,
      INITIAL_AID_CAMPS,
      INITIAL_HAZARD_ZONES,
      0.45,
      1
    );
    expect(safeAvoidRes.safestOptimalRoute).not.toBeNull();
    expect(safeAvoidRes.safestOptimalRoute?.points[0]).toEqual(nearHazardPos);
    expect(safeAvoidRes.safestOptimalRoute?.nodeIds[0]).not.toBe('j-east-direct');
    expect(safeAvoidRes.safestOptimalRoute?.hazardsCrossed).not.toContain(
      'Collapsed Hwy-4 Overpass'
    );
  });
});

describe('Crisis Connection: Adaptive X-Cycle Local Mesh Sync', () => {
  it('switches to 4s EMERGENCY_BURST when a critical emergency or destroyed camp exists', () => {
    const cycle = computeAdaptiveMeshCycle({
      baseCycleSec: 15,
      hasCriticalEmergency: true,
      avgUncertaintyPct: 20,
      unsyncedReportCount: 0,
      minPeerBatteryPct: 80,
    });
    expect(cycle.regime).toBe('EMERGENCY_BURST');
    expect(cycle.cycleSec).toBe(4);
  });

  it('switches to BATTERY_SAVER when calm and peer battery drops below 30%', () => {
    const cycle = computeAdaptiveMeshCycle({
      baseCycleSec: 15,
      hasCriticalEmergency: false,
      avgUncertaintyPct: 18,
      unsyncedReportCount: 0,
      minPeerBatteryPct: 22,
    });
    expect(cycle.regime).toBe('BATTERY_SAVER');
    expect(cycle.cycleSec).toBeGreaterThan(15);
  });

  it('propagates DESTROYED status and newer Lamport versions during peer merge', () => {
    const incoming = INITIAL_AID_CAMPS.map((c) =>
      c.id === 'camp-south'
        ? { ...c, status: 'DESTROYED' as const, availableBeds: 0, version: c.version + 1 }
        : c
    );
    const { merged, updatedCount, newlyDestroyed } = mergeMeshCamps(INITIAL_AID_CAMPS, incoming);
    expect(updatedCount).toBe(1);
    expect(newlyDestroyed.map((c) => c.id)).toEqual(['camp-south']);
    expect(merged.find((c) => c.id === 'camp-south')?.status).toBe('DESTROYED');
  });

  it('safely merges sparse cloud camp updates without dropping coords, supplies, or history', () => {
    const merged = mergeCloudCampsIntoLocal(INITIAL_AID_CAMPS, [
      {
        id: 'camp-east',
        status: 'DESTROYED',
        availableBeds: 0,
        safetyLevel: 1,
      },
    ]);
    const east = merged.find((c) => c.id === 'camp-east')!;
    expect(east.status).toBe('DESTROYED');
    expect(east.availableBeds).toBe(0);
    expect(east.dangerLevel).toBe(10);
    expect(east.coords.x).toBeGreaterThan(0);
    expect(east.supplies.waterLiters).toBeGreaterThan(0);
    expect(east.capabilities.length).toBeGreaterThan(0);
    expect(east.history.length).toBeGreaterThan(0);
  });
});

describe('Crisis Connection: Conflict Resolution & Pattern Forecasting', () => {
  it('reconciles conflicting field reports + CCTV bed counts and logs residual uncertainty', async () => {
    const res = await resolveConflictsCloud({
      camps: INITIAL_AID_CAMPS,
      pendingReports: INITIAL_FIELD_REPORTS,
      cctvReadings: [
        {
          campId: 'camp-east',
          availableBeds: 5,
          occupiedBeds: 7,
          estimatedTotalBeds: 12,
          structuralStatus: 'ACTIVE',
          safetyLevel: 5,
          uncertaintyPct: 26,
          uncertaintyFactors: ['Partial smoke occlusion'],
          visualEvidence: '5 open cots observed',
          inferenceSource: 'LOCAL_FALLBACK_ENGINE',
          latencyMs: 12,
        },
      ],
    });

    const eastUpdate = res.reconciledCamps.find((u) => u.campId === 'camp-east');
    expect(eastUpdate).toBeDefined();
    expect(eastUpdate!.resolvedBeds).toBeGreaterThanOrEqual(4);
    expect(eastUpdate!.resolvedBeds).toBeLessThanOrEqual(6);
    expect(eastUpdate!.uncertaintyPct).toBeGreaterThan(0);
  });

  it('produces actionable shortage predictions and reorganization steps from camp history', async () => {
    const forecast = await detectPatternsAndForecastCloud({
      camps: INITIAL_AID_CAMPS,
      hazards: INITIAL_HAZARD_ZONES,
      uncertaintyLogs: INITIAL_UNCERTAINTY_LOGS,
    });
    expect(forecast.predictions.length).toBeGreaterThan(0);
    expect(forecast.baseReorganizationPlan.length).toBeGreaterThan(0);
    expect(forecast.systemicPatterns.length).toBeGreaterThan(0);
  });
});

describe('Crisis Connection: Shared BLE Mesh Wire Protocol & Merge Rules', () => {
  it('exposes exact cross-platform GATT service and characteristic UUIDs', () => {
    expect(BLE_MESH_SERVICE_UUID_CANONICAL).toBe('7C1D0001-4B52-4953-4953-434F4E4E4543');
    expect(BLE_MESH_CHAR_UUID_CANONICAL).toBe('7C1D0002-4B52-4953-4953-434F4E4E4543');
    expect(BLE_MESH_SERVICE_UUID).toBe(BLE_MESH_SERVICE_UUID_CANONICAL.toLowerCase());
    expect(BLE_MESH_CHAR_UUID).toBe(BLE_MESH_CHAR_UUID_CANONICAL.toLowerCase());
  });

  it('round-trips all status codes (A/O/D/X) within <= 180 UTF-8 bytes and exact JSON keys', () => {
    const baseCamp = INITIAL_AID_CAMPS.find((c) => c.id === 'camp-east')!;
    const cases = [
      { status: 'ACTIVE' as const, code: 'A' as const, beds: 14 },
      { status: 'OVERCROWDED' as const, code: 'O' as const, beds: 2 },
      { status: 'DAMAGED' as const, code: 'D' as const, beds: 3 },
      { status: 'DESTROYED' as const, code: 'X' as const, beds: 0 },
    ];

    for (const tc of cases) {
      expect(campStatusToBleCode(tc.status)).toBe(tc.code);
      expect(bleCodeToCampStatus(tc.code)).toBe(tc.status);

      const pkt = createBleMeshPacket(
        { ...baseCamp, status: tc.status, availableBeds: tc.beds, safetyLevel: 6, version: 19 },
        {
          senderCallsign: 'EXT-4F2A',
          msgId: `msg-${tc.code}-1234`,
          hopsRemaining: 3,
          undoOverride: false,
          timestampMs: 1764282456789,
        }
      );

      const bytes = encodeBleMeshPacket(pkt);
      expect(bytes.byteLength).toBeLessThanOrEqual(BLE_MESH_MAX_BYTES);

      const rawJson = JSON.parse(new TextDecoder().decode(bytes)) as Record<string, unknown>;
      expect(Object.keys(rawJson).sort()).toEqual(
        ['b', 'h', 'id', 'm', 's', 'sf', 'st', 't', 'u', 'v', 'ver'].sort()
      );
      expect(rawJson.st).toBe(tc.code);
      expect(rawJson.v).toBe(1);

      const decoded = decodeBleMeshPacket(bytes);
      expect(decoded).toEqual(pkt);

      // Also verify DataView decoding (Web Bluetooth characteristic.value shape)
      const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
      expect(decodeBleMeshPacket(view)).toEqual(pkt);
    }

    expect(decodeBleMeshPacket('{"v":2,"m":"bad"}')).toBeNull();
    expect(decodeBleMeshPacket('not-json')).toBeNull();
  });

  it('deduplicates repeated msgIds and decrements multi-hop relay TTL', () => {
    const deduper = new BlePacketDeduplicator(256);
    const campNorth = INITIAL_AID_CAMPS.find((c) => c.id === 'camp-north')!;
    const incoming = createBleMeshPacket(
      {
        ...campNorth,
        status: 'OVERCROWDED',
        availableBeds: 3,
        safetyLevel: 7,
        version: campNorth.version + 2,
      },
      {
        senderCallsign: 'AND-7B1C',
        msgId: 'ble-dedupe-001',
        hopsRemaining: 3,
        timestampMs: Date.now() + 5000,
      }
    );

    const first = applyBleCampUpdate(INITIAL_AID_CAMPS, incoming, { seenMsgIds: deduper });
    expect(first.accepted).toBe(true);
    expect(first.reason).toBe('accepted');
    expect(first.updatedCamp?.availableBeds).toBe(3);
    expect(first.updatedCamp?.status).toBe('OVERCROWDED');
    expect(first.relayPacket?.h).toBe(2);
    expect(first.relayPacket?.m).toBe('ble-dedupe-001');

    // Replaying the exact same msgId must be dropped immediately
    const duplicate = applyBleCampUpdate(first.camps, incoming, { seenMsgIds: deduper });
    expect(duplicate.accepted).toBe(false);
    expect(duplicate.reason).toBe('duplicate');
    expect(duplicate.relayPacket).toBeUndefined();

    // A hop-0 packet is accepted if newer, clamps beds to totalBeds, and does not produce a relayPacket
    const finalHop = {
      ...incoming,
      m: 'ble-dedupe-002',
      b: campNorth.totalBeds + 99,
      ver: campNorth.version + 3,
      h: 0,
    };
    const hopRes = applyBleCampUpdate(first.camps, finalHop, { seenMsgIds: deduper });
    expect(hopRes.accepted).toBe(true);
    expect(hopRes.updatedCamp?.availableBeds).toBe(campNorth.totalBeds);
    expect(hopRes.relayPacket).toBeUndefined();
  });

  it('honors Undo override (u=1) even when incoming version is <= local destroyed version', () => {
    const campEast = INITIAL_AID_CAMPS.find((c) => c.id === 'camp-east')!;
    const destroyedCamps = INITIAL_AID_CAMPS.map((c) =>
      c.id === 'camp-east'
        ? { ...c, status: 'DESTROYED' as const, availableBeds: 0, safetyLevel: 1, version: c.version + 3 }
        : c
    );

    // Without undo override, an older version is rejected as stale
    const stalePacket = createBleMeshPacket(
      { ...campEast, status: 'ACTIVE', availableBeds: 14, safetyLevel: 5, version: campEast.version },
      { senderCallsign: 'IOS-2A9F', msgId: 'stale-1', undoOverride: false, timestampMs: Date.now() }
    );
    const staleRes = applyBleCampUpdate(destroyedCamps, stalePacket);
    expect(staleRes.accepted).toBe(false);
    expect(staleRes.reason).toBe('stale');

    // With u=1 Undo override, the restoration overrides the destroyed state
    const undoPacket = createBleMeshPacket(
      { ...campEast, status: 'ACTIVE', availableBeds: 14, safetyLevel: 5, version: campEast.version },
      { senderCallsign: 'IOS-2A9F', msgId: 'undo-1', undoOverride: true, timestampMs: Date.now() + 1000 }
    );
    expect(undoPacket.u).toBe(1);
    const undoRes = applyBleCampUpdate(destroyedCamps, undoPacket);
    expect(undoRes.accepted).toBe(true);
    expect(undoRes.updatedCamp?.status).toBe('ACTIVE');
    expect(undoRes.updatedCamp?.availableBeds).toBe(14);
    expect(undoRes.updatedCamp?.safetyLevel).toBe(5);
    expect(undoRes.updatedCamp?.version).toBeGreaterThanOrEqual(campEast.version + 3);
  });

  it('encodes and decodes BLE mesh text and Base Camp broadcast packets strictly <= 180 bytes', () => {
    const nearbyMsg = createBleMeshTextPacket('Need trauma kits at East Gate', {
      senderCallsign: 'WEB-4F2A',
      severity: 'CRITICAL',
      isBroadcast: false,
      msgId: 'txt-1001',
      timestampMs: 1764283001000,
    });
    const bytes = encodeBleMeshTextPacket(nearbyMsg);
    expect(bytes.byteLength).toBeLessThanOrEqual(BLE_MESH_MAX_BYTES);

    // Must not collide with camp packet decoder
    expect(decodeBleMeshPacket(bytes)).toBeNull();

    const decoded = decodeBleMeshTextPacket(bytes);
    expect(decoded).toEqual(nearbyMsg);
    expect(decoded?.k).toBe('msg');
    expect(decoded?.bc).toBe(0);
    expect(bleCodeToSeverity(decoded!.sev)).toBe('CRITICAL');

    const longBroadcast = createBleMeshTextPacket(
      'Evacuate Sector 4 immediately — floodwaters rising — move north to Highland Shelter right now and report headcount',
      {
        senderCallsign: 'BASE-HQ',
        severity: 'WARNING',
        isBroadcast: true,
        hopsRemaining: 2,
        msgId: 'bc-9001',
        timestampMs: 1764283009000,
      }
    );
    const bcBytes = encodeBleMeshTextPacket(longBroadcast);
    expect(bcBytes.byteLength).toBeLessThanOrEqual(BLE_MESH_MAX_BYTES);
    const bcDecoded = decodeBleMeshTextPacket(bcBytes);
    expect(bcDecoded?.bc).toBe(1);
    expect(bcDecoded?.sev).toBe('W');
    expect(bcDecoded?.h).toBe(2);

    // Cross-platform deterministic Base Camp broadcast BLE msgId parity (bc-<last12>)
    expect(bleBroadcastMsgId('bc-m9k8z1a2-ab3c')).toBe('bc-9k8z1a2-ab3c');
    expect(bleBroadcastMsgId('bc-m9k8z1a2-ab3c').length).toBeLessThanOrEqual(16);

    // Trailing NUL byte padding on GATT reads must decode cleanly
    const padded = new Uint8Array(bytes.byteLength + 2);
    padded.set(bytes, 0);
    expect(decodeBleMeshTextPacket(padded)).toEqual(nearbyMsg);

    // Multi-byte emoji strings must truncate cleanly on code-point boundaries <= 180 bytes
    const emojiPacket = createBleMeshTextPacket('🚨'.repeat(40), {
      senderCallsign: 'EXT-9A1B',
      severity: 'CRITICAL',
      isBroadcast: false,
      msgId: 'emoji-1',
      timestampMs: 1764283015000,
    });
    const emojiBytes = encodeBleMeshTextPacket(emojiPacket);
    expect(emojiBytes.byteLength).toBeLessThanOrEqual(BLE_MESH_MAX_BYTES);
    const emojiDecoded = decodeBleMeshTextPacket(emojiBytes);
    expect(emojiDecoded).not.toBeNull();
    expect(emojiDecoded!.txt).not.toContain('\uFFFD');
  });
});

describe('Crisis Connection: Honest Local AI Fallback Telemetry & Dynamic Rules', () => {
  it('surfaces explicit fallbackReason when Nano 4 and Cloud Gemini are unavailable', async () => {
    const res = await queryFieldAssistantStream({
      query: 'Which camp has the most trauma kits and clean water?',
      operatingMode: 'FIELD_OFFLINE',
      workerPos: { x: 450, y: 265 },
      camps: INITIAL_AID_CAMPS,
      hazards: INITIAL_HAZARD_ZONES,
      protocols: INITIAL_PROTOCOLS,
      dangerWeight: 0.45,
    });

    expect(res.inferenceSource).toBe('LOCAL_FALLBACK_ENGINE');
    expect(res.modelName).toContain('Offline rules');
    expect(res.fallbackReason).toBeTruthy();
    expect(res.fallbackReason).toContain('Chrome Nano API unavailable');
    expect(res.fallbackReason).toContain('Offline mode');
  });

  it('dynamically answers supply, specific-camp route hazard, and protocol questions from live state', () => {
    const supplyReply = buildDeterministicLocalFallback({
      query: 'Which camp has the most trauma kits and clean water?',
      workerPos: { x: 450, y: 265 },
      camps: INITIAL_AID_CAMPS,
      hazards: INITIAL_HAZARD_ZONES,
      protocols: INITIAL_PROTOCOLS,
      dangerWeight: 0.45,
      hasImage: false,
    });
    expect(supplyReply).toContain('Meridian Central Base Camp');
    expect(supplyReply).toContain('4200 L');
    expect(supplyReply).toContain('95 kits');

    const harborReply = buildDeterministicLocalFallback({
      query: 'Why should I avoid the direct route to Harbor Bridge?',
      workerPos: { x: 450, y: 265 },
      camps: INITIAL_AID_CAMPS,
      hazards: INITIAL_HAZARD_ZONES,
      protocols: INITIAL_PROTOCOLS,
      dangerWeight: 0.45,
      hasImage: false,
    });
    expect(harborReply).toContain('Harbor Bridge Relief Site');
    expect(harborReply).toContain('Collapsed Hwy-4 Overpass');

    const cprReply = buildDeterministicLocalFallback({
      query: 'Adult unresponsive, give CPR steps',
      workerPos: { x: 450, y: 265 },
      camps: INITIAL_AID_CAMPS,
      hazards: INITIAL_HAZARD_ZONES,
      protocols: INITIAL_PROTOCOLS,
      dangerWeight: 0.45,
      hasImage: false,
    });
    expect(cprReply).toContain('Adult & Child CPR');
    expect(cprReply).toContain('100');

    const narrowReply = buildDeterministicLocalFallback({
      query: 'What is the number of trauma kits in camp 1?',
      workerPos: { x: 450, y: 265 },
      camps: INITIAL_AID_CAMPS,
      hazards: INITIAL_HAZARD_ZONES,
      protocols: INITIAL_PROTOCOLS,
      dangerWeight: 0.45,
      hasImage: false,
    });
    expect(narrowReply).toContain('CAMP-01');
    expect(narrowReply).toContain('24');
    expect(narrowReply).not.toContain('backup power');
    expect(narrowReply).not.toContain('Capabilities:');
  });
});

describe('Crisis Connection: Synchronized Cross-Platform Play Demo Timeline', () => {
  it('enforces exact 1:00 (60,000 ms) Web & Mobile non-overlapping tracks with contiguous step boundaries', () => {
    expect(DEMO_MAX_ALLOWED_DURATION_MS).toBe(150_000);
    expect(DEMO_TOTAL_DURATION_MS).toBe(60_000);
    expect(DEMO_TOTAL_DURATION_MS).toBeLessThanOrEqual(DEMO_MAX_ALLOWED_DURATION_MS);
    expect(DEMO_TICK_INTERVAL_MS).toBe(200);
    expect(DEMO_SEQUENCE_STEPS).toHaveLength(6);
    expect(MOBILE_DEMO_SEQUENCE_STEPS).toHaveLength(6);

    const mobileIds = new Set(MOBILE_DEMO_SEQUENCE_STEPS.map((s) => s.id));
    for (const webStep of DEMO_SEQUENCE_STEPS) {
      expect(mobileIds.has(webStep.id as never)).toBe(false);
    }

    for (const track of [DEMO_SEQUENCE_STEPS, MOBILE_DEMO_SEQUENCE_STEPS]) {
      let cursor = 0;
      for (let i = 0; i < track.length; i++) {
        const step = track[i];
        expect(step.offsetMs).toBe(cursor);
        expect(step.durationMs).toBeGreaterThan(0);
        expect(step.effectDelayMs).toBeGreaterThan(0);
        expect(step.effectDelayMs).toBeLessThan(step.durationMs);
        expect(resolveDemoStepIndex(step.offsetMs, track)).toBe(i);
        expect(resolveDemoBeat(step.offsetMs, i, track)).toBe('action');
        expect(resolveDemoBeat(step.offsetMs + step.effectDelayMs - 1, i, track)).toBe('action');
        expect(resolveDemoBeat(step.offsetMs + step.effectDelayMs, i, track)).toBe('effect');
        if (i > 0) {
          expect(resolveDemoStepIndex(step.offsetMs - 1, track)).toBe(i - 1);
        }
        cursor += step.durationMs;
      }
      expect(cursor).toBe(DEMO_TOTAL_DURATION_MS);
    }
    expect(computeDemoProgress(0)).toBe(0);
    expect(computeDemoProgress(30_000)).toBeCloseTo(0.5, 6);
    expect(computeDemoProgress(60_000)).toBe(1);
    expect(formatDemoClock(0)).toBe('00:00');
    expect(formatDemoClock(44_000)).toBe('00:44');
    expect(formatDemoClock(60_000)).toBe('01:00');
  });

  it('commits conflict resolution cleanly: clears lastResolution, resolves all queued reports, and marks cloud reports for Firestore persistence', async () => {
    const cloudSyncedReport = {
      ...INITIAL_FIELD_REPORTS[0],
      id: 'rep-cloud-live-1',
      syncedToCloud: true,
      resolved: false,
    };
    const reportsWithCloud = [cloudSyncedReport, ...INITIAL_FIELD_REPORTS];
    const resolution = await resolveConflictsCloud({
      camps: INITIAL_AID_CAMPS,
      pendingReports: reportsWithCloud,
      cctvReadings: [],
    });

    const committed = applyConflictResolutionCommit({
      resolution,
      camps: INITIAL_AID_CAMPS,
      reports: reportsWithCloud,
      alerts: [],
      uncertaintyLogs: INITIAL_UNCERTAINTY_LOGS,
      cctvReadings: [],
      cloudReportIds: new Set(['rep-cloud-live-1']),
      nowIso: '2026-11-29T21:00:00.000Z',
    });

    // Diff card + commit button vanish cleanly
    expect(committed.nextLastResolution).toBeNull();
    // Every queued report is resolved so the green reconciled confirmation renders
    expect(committed.nextReports.filter((r) => !r.resolved)).toHaveLength(0);
    expect(committed.nextReports.every((r) => r.resolved && r.syncedToCloud)).toBe(true);
    // Only Firestore-backed reports are marked resolved in Firestore (local-only seed reports stay clean)
    expect(committed.cloudReportsToMarkResolved.map((r) => r.id)).toEqual(['rep-cloud-live-1']);
    expect(committed.cloudReportsToMarkResolved[0].resolved).toBe(true);
    // Camps receive reconciled counts and bumped Lamport versions
    const eastBefore = INITIAL_AID_CAMPS.find((c) => c.id === 'camp-east')!;
    const eastAfter = committed.nextCamps.find((c) => c.id === 'camp-east')!;
    expect(eastAfter.version).toBe(eastBefore.version + 2);
    expect(eastAfter.lastUpdatedBy).toBe('Cloud Gemini Reconciliation');
  });

  it('schedules Step 3 inspect -> simulated button press -> commit cleanly across fast and slow Cloud Gemini latencies', () => {
    const step3 = DEMO_SEQUENCE_STEPS.find((s) => s.id === 'web_firebase_conflict_diff')!;
    const stepEndMs = step3.offsetMs + step3.durationMs; // 33_000 ms
    const effectStartMs = step3.offsetMs + step3.effectDelayMs; // 25_500 ms

    // Fast resolution ready when Beat 2 starts at 00:25.5
    const fast = computeDemoConflictCommitSchedule({ elapsedMs: effectStartMs, stepEndMs });
    expect(fast.inspectDelayMs).toBeGreaterThanOrEqual(2500);
    expect(fast.pressDurationMs).toBeGreaterThanOrEqual(600);
    expect(fast.commitAtElapsedMs).toBeLessThanOrEqual(stepEndMs - 1500);

    // Slow Cloud Gemini (>8.3s latency, arriving at 00:29.5 — previously missed blind timer)
    const slow = computeDemoConflictCommitSchedule({ elapsedMs: 29_500, stepEndMs });
    expect(slow.inspectDelayMs).toBeGreaterThan(0);
    expect(slow.pressDurationMs).toBeGreaterThanOrEqual(600);
    expect(slow.commitAtElapsedMs).toBeLessThan(stepEndMs);

    // Very late arrival right before Step 4 boundary still commits without overflowing
    const late = computeDemoConflictCommitSchedule({ elapsedMs: 32_850, stepEndMs });
    expect(late.inspectDelayMs).toBe(0);
    expect(late.commitAtElapsedMs).toBeLessThanOrEqual(stepEndMs);
  });
});

describe('Crisis Connection: Mobile-Parity Web Offline Policy & BLE Reconnect Merge', () => {
  const mkNet = (patch: Partial<WebNetworkSnapshot>): WebNetworkSnapshot => ({
    navigatorOnline: true,
    hasUsableSignal: true,
    signalQuality: 'GOOD',
    signalDetail: null,
    latencyMs: 42,
    checkedAt: Date.now(),
    ...patch,
  });

  it('auto-switches offline when internet drops, restores only if auto-triggered, and respects manual offline', () => {
    const start = { offlineMode: false, manualOffline: false, autoOfflineReason: null };
    const noSignal = mkNet({ navigatorOnline: false, hasUsableSignal: false, signalQuality: 'NONE' });

    const autoOff = WebNetworkOfflinePolicy.onNetworkChanged(start, noSignal);
    expect(autoOff.offlineMode).toBe(true);
    expect(autoOff.manualOffline).toBe(false);
    expect(autoOff.autoOfflineReason).toBeTruthy();

    const restored = WebNetworkOfflinePolicy.onNetworkChanged(autoOff, mkNet({}));
    expect(restored.offlineMode).toBe(false);
    expect(restored.autoOfflineReason).toBeNull();

    // Intentional manual offline must NOT be overridden when network recovers
    const manualOff = WebNetworkOfflinePolicy.onSwitchToOffline(restored);
    expect(manualOff.offlineMode).toBe(true);
    expect(manualOff.manualOffline).toBe(true);
    const afterDrop = WebNetworkOfflinePolicy.onNetworkChanged(manualOff, noSignal);
    const afterRecover = WebNetworkOfflinePolicy.onNetworkChanged(afterDrop, mkNet({}));
    expect(afterRecover.offlineMode).toBe(true);
    expect(afterRecover.manualOffline).toBe(true);
  });

  it('blocks switching Online without live signal and warns when signal is weak or flapping', () => {
    const offlineState = { offlineMode: true, manualOffline: true, autoOfflineReason: null };

    const blockedNoWifi = WebNetworkOfflinePolicy.evaluateSwitchToOnline(
      offlineState,
      mkNet({ navigatorOnline: false, hasUsableSignal: false, signalQuality: 'NONE' })
    );
    expect(blockedNoWifi.kind).toBe('blocked');

    const blockedDeadRouter = WebNetworkOfflinePolicy.evaluateSwitchToOnline(
      offlineState,
      mkNet({ navigatorOnline: true, hasUsableSignal: false, signalQuality: 'NONE' })
    );
    expect(blockedDeadRouter.kind).toBe('blocked');

    const quality = WebNetworkOfflinePolicy.evaluateSignalQuality({
      hasUsableSignal: true,
      latencyMs: 1150,
      hadRetry: false,
      isConstrained: false,
      recentDropCount: 2,
      recentFailureCount: 1,
    });
    expect(quality.quality).toBe('UNSTABLE');
    expect(quality.detail).toContain('dropping on and off');

    const warned = WebNetworkOfflinePolicy.evaluateSwitchToOnline(
      offlineState,
      mkNet({ signalQuality: 'UNSTABLE', signalDetail: quality.detail })
    );
    expect(warned.kind).toBe('warn_unstable');

    const allowed = WebNetworkOfflinePolicy.evaluateSwitchToOnline(offlineState, mkNet({}));
    expect(allowed.kind).toBe('allowed');
    if (allowed.kind === 'allowed') {
      expect(allowed.nextState.offlineMode).toBe(false);
      expect(allowed.nextState.manualOffline).toBe(false);
    }
  });

  it('preserves strictly newer dirty offline/BLE camp edits during cloud reconnect merge', () => {
    const localWithBleEdit = INITIAL_AID_CAMPS.map((c) =>
      c.id === 'camp-north'
        ? { ...c, availableBeds: 6, version: c.version + 2, lastUpdatedBy: 'AND-7B1C (BLE Mesh)' }
        : c
    );
    const staleCloudDoc = INITIAL_AID_CAMPS.find((c) => c.id === 'camp-north')!;
    const merged = mergeCloudCampsIntoLocal(localWithBleEdit, [staleCloudDoc], {
      dirtyLocalCampIds: new Set(['camp-north']),
    });
    const north = merged.find((c) => c.id === 'camp-north')!;
    expect(north.availableBeds).toBe(6);
    expect(north.version).toBe(staleCloudDoc.version + 2);
  });
});
