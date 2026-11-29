import { AidCamp, CampStatus } from '../types/crisis';

/**
 * Shared Cross-Platform BLE Mesh Wire Protocol (Android + iOS + Web/Chrome Extension).
 * Canonical UUIDs:
 *   Service:        7C1D0001-4B52-4953-4953-434F4E4E4543
 *   Characteristic: 7C1D0002-4B52-4953-4953-434F4E4E4543
 * Web Bluetooth API requires lowercase 128-bit UUID strings.
 */
export const BLE_MESH_SERVICE_UUID_CANONICAL = '7C1D0001-4B52-4953-4953-434F4E4E4543';
export const BLE_MESH_CHAR_UUID_CANONICAL = '7C1D0002-4B52-4953-4953-434F4E4E4543';
export const BLE_MESH_SERVICE_UUID = '7c1d0001-4b52-4953-4953-434f4e4e4543';
export const BLE_MESH_CHAR_UUID = '7c1d0002-4b52-4953-4953-434f4e4e4543';

export const BLE_MESH_PROTOCOL_VERSION = 1 as const;
export const BLE_MESH_MAX_BYTES = 180;
export const BLE_MESH_MAX_TEXT_CHARS = 96;
export const BLE_MESH_DEFAULT_HOPS = 3;
export const BLE_MESH_SEEN_LIMIT = 256;

export type BleStatusCode = 'A' | 'O' | 'D' | 'X';
export type BleTextSeverityCode = 'I' | 'W' | 'C';

export interface BleMeshTextPacket {
  v: 1;
  k: 'msg';
  m: string;
  s: string;
  txt: string;
  sev: BleTextSeverityCode;
  bc: 0 | 1;
  t: number;
  h: number;
}

export interface BleMeshPacket {
  v: 1;
  m: string;
  s: string;
  id: string;
  b: number;
  st: BleStatusCode;
  sf: number;
  ver: number;
  t: number;
  h: number;
  u: 0 | 1;
}

export interface BleCampMergeResult {
  camps: AidCamp[];
  accepted: boolean;
  reason: 'accepted' | 'duplicate' | 'stale' | 'unknown_camp';
  updatedCamp?: AidCamp;
  newlyDestroyed: boolean;
  relayPacket?: BleMeshPacket;
}

export interface BleConnectedPeer {
  id: string;
  name: string;
  callsign: string;
  connectedAt: string;
  lastPacketAt?: string;
  packetsReceived: number;
  packetsSent: number;
}

export interface BleBridgeSnapshot {
  supported: boolean;
  connecting: boolean;
  peers: BleConnectedPeer[];
  lastError: string | null;
  lastEvent: string | null;
}

export interface BleConnectResult {
  ok: boolean;
  cancelled?: boolean;
  peer?: BleConnectedPeer;
  error?: string;
}

// Minimal Web Bluetooth API typings so TypeScript strict builds require no external @types package.
interface WebBluetoothCharacteristicProperties {
  read?: boolean;
  write?: boolean;
  writeWithoutResponse?: boolean;
  notify?: boolean;
}

interface WebBluetoothGattCharacteristic extends EventTarget {
  readonly uuid: string;
  readonly value: DataView | null;
  readonly properties?: WebBluetoothCharacteristicProperties;
  readValue(): Promise<DataView>;
  startNotifications(): Promise<WebBluetoothGattCharacteristic>;
  stopNotifications(): Promise<WebBluetoothGattCharacteristic>;
  writeValueWithResponse?(value: BufferSource): Promise<void>;
  writeValueWithoutResponse?(value: BufferSource): Promise<void>;
  writeValue?(value: BufferSource): Promise<void>;
}

interface WebBluetoothGattService {
  getCharacteristic(characteristic: string): Promise<WebBluetoothGattCharacteristic>;
}

interface WebBluetoothGattServer {
  readonly connected: boolean;
  connect(): Promise<WebBluetoothGattServer>;
  disconnect(): void;
  getPrimaryService(service: string): Promise<WebBluetoothGattService>;
}

interface WebBluetoothDevice extends EventTarget {
  readonly id: string;
  readonly name?: string;
  readonly gatt?: WebBluetoothGattServer;
}

interface WebBluetoothApi {
  requestDevice(options: {
    filters?: Array<{ services?: string[]; namePrefix?: string }>;
    optionalServices?: string[];
  }): Promise<WebBluetoothDevice>;
}

interface NavigatorWithBluetooth {
  bluetooth?: WebBluetoothApi;
}

const utf8Encoder = new TextEncoder();
const utf8Decoder = new TextDecoder();

export function campStatusToBleCode(status: CampStatus): BleStatusCode {
  switch (status) {
    case 'ACTIVE':
      return 'A';
    case 'OVERCROWDED':
      return 'O';
    case 'DAMAGED':
      return 'D';
    case 'DESTROYED':
      return 'X';
  }
}

export function bleCodeToCampStatus(code: string): CampStatus | null {
  switch (code) {
    case 'A':
      return 'ACTIVE';
    case 'O':
      return 'OVERCROWDED';
    case 'D':
      return 'DAMAGED';
    case 'X':
      return 'DESTROYED';
    default:
      return null;
  }
}

export function generateBleCallsign(prefix: 'EXT' | 'WEB' = 'WEB'): string {
  const hex = Math.floor(0x1000 + Math.random() * 0xefff)
    .toString(16)
    .toUpperCase();
  return `${prefix}-${hex}`;
}

export function generateBleMsgId(): string {
  const tsPart = (Date.now() & 0xffffff).toString(36);
  const randPart = Math.floor(Math.random() * 0xfffff)
    .toString(36)
    .padStart(4, '0');
  return `${tsPart}${randPart}`.slice(0, 12);
}

export function campBleFingerprint(camp: Pick<AidCamp, 'status' | 'availableBeds' | 'safetyLevel' | 'version'>): string {
  return `${camp.status}|${camp.availableBeds}|${camp.safetyLevel}|${camp.version}`;
}

function clampInt(value: number, min: number, max: number): number {
  if (!Number.isFinite(value)) return min;
  return Math.max(min, Math.min(max, Math.round(value)));
}

export function createBleMeshPacket(
  camp: AidCamp,
  opts: {
    senderCallsign: string;
    msgId?: string;
    hopsRemaining?: number;
    undoOverride?: boolean;
    timestampMs?: number;
  }
): BleMeshPacket {
  const parsedLastUpdated = Date.parse(camp.lastUpdated);
  const timestampMs =
    typeof opts.timestampMs === 'number' && Number.isFinite(opts.timestampMs) && opts.timestampMs > 0
      ? Math.round(opts.timestampMs)
      : Number.isFinite(parsedLastUpdated) && parsedLastUpdated > 0
        ? Math.round(parsedLastUpdated)
        : Date.now();

  const statusCode = campStatusToBleCode(camp.status);
  const beds = statusCode === 'X' ? 0 : Math.max(0, Math.round(camp.availableBeds));

  return {
    v: BLE_MESH_PROTOCOL_VERSION,
    m: (opts.msgId ?? generateBleMsgId()).trim().slice(0, 16) || generateBleMsgId(),
    s: opts.senderCallsign.trim().slice(0, 12) || 'WEB-0000',
    id: camp.id.trim(),
    b: beds,
    st: statusCode,
    sf: clampInt(camp.safetyLevel, 1, 10),
    ver: Math.max(0, Math.round(camp.version)),
    t: timestampMs,
    h: clampInt(opts.hopsRemaining ?? BLE_MESH_DEFAULT_HOPS, 0, 3),
    u: opts.undoOverride ? 1 : 0,
  };
}

/**
 * Encodes a BLE mesh packet into compact UTF-8 JSON guaranteed <= 180 bytes.
 */
export function encodeBleMeshPacket(packet: BleMeshPacket): Uint8Array {
  const normalized: BleMeshPacket = {
    v: BLE_MESH_PROTOCOL_VERSION,
    m: packet.m.trim().slice(0, 16),
    s: packet.s.trim().slice(0, 12),
    id: packet.id.trim(),
    b: Math.max(0, Math.round(packet.b)),
    st: packet.st,
    sf: clampInt(packet.sf, 1, 10),
    ver: Math.max(0, Math.round(packet.ver)),
    t: Math.max(1, Math.round(packet.t)),
    h: clampInt(packet.h, 0, 3),
    u: packet.u === 1 ? 1 : 0,
  };

  let bytes = utf8Encoder.encode(JSON.stringify(normalized));
  if (bytes.byteLength > BLE_MESH_MAX_BYTES) {
    const compact: BleMeshPacket = {
      ...normalized,
      m: normalized.m.slice(0, 8),
      s: normalized.s.slice(0, 8),
    };
    bytes = utf8Encoder.encode(JSON.stringify(compact));
  }

  if (bytes.byteLength > BLE_MESH_MAX_BYTES) {
    throw new Error(
      `BLE mesh packet exceeds ${BLE_MESH_MAX_BYTES} bytes (${bytes.byteLength} bytes)`
    );
  }

  return bytes;
}

/**
 * Safely decodes compact UTF-8 JSON bytes or string into a validated BleMeshPacket.
 */
export function decodeBleMeshPacket(
  input: Uint8Array | ArrayBuffer | DataView | string | null | undefined
): BleMeshPacket | null {
  if (!input) return null;

  let text: string;
  try {
    if (typeof input === 'string') {
      text = input;
    } else if (input instanceof Uint8Array) {
      text = utf8Decoder.decode(input);
    } else if (input instanceof ArrayBuffer) {
      text = utf8Decoder.decode(new Uint8Array(input));
    } else if (ArrayBuffer.isView(input)) {
      text = utf8Decoder.decode(new Uint8Array(input.buffer, input.byteOffset, input.byteLength));
    } else {
      return null;
    }
  } catch {
    return null;
  }

  const trimmed = text.replace(/\0+$/g, '').trim();
  if (!trimmed || trimmed.length > 512) return null;

  let raw: unknown;
  try {
    raw = JSON.parse(trimmed);
  } catch {
    return null;
  }

  if (!raw || typeof raw !== 'object' || Array.isArray(raw)) return null;
  const obj = raw as Record<string, unknown>;

  if (obj.v !== 1) return null;
  if (typeof obj.m !== 'string' || !obj.m.trim()) return null;
  if (typeof obj.s !== 'string' || !obj.s.trim()) return null;
  if (typeof obj.id !== 'string' || !obj.id.trim()) return null;
  if (typeof obj.st !== 'string' || !bleCodeToCampStatus(obj.st)) return null;
  if (typeof obj.b !== 'number' || !Number.isFinite(obj.b) || obj.b < 0) return null;
  if (typeof obj.sf !== 'number' || !Number.isFinite(obj.sf) || obj.sf < 1 || obj.sf > 10) {
    return null;
  }
  if (typeof obj.ver !== 'number' || !Number.isFinite(obj.ver) || obj.ver < 0) return null;
  if (typeof obj.t !== 'number' || !Number.isFinite(obj.t) || obj.t <= 0) return null;
  if (typeof obj.h !== 'number' || !Number.isFinite(obj.h) || obj.h < 0 || obj.h > 3) return null;
  if (obj.u !== 0 && obj.u !== 1) return null;

  return {
    v: 1,
    m: obj.m.trim(),
    s: obj.s.trim(),
    id: obj.id.trim(),
    b: Math.round(obj.b),
    st: obj.st as BleStatusCode,
    sf: Math.round(obj.sf),
    ver: Math.round(obj.ver),
    t: Math.round(obj.t),
    h: Math.round(obj.h),
    u: obj.u,
  };
}

/**
 * Bounded FIFO/LRU set of seen BLE packet message IDs (`m`) to prevent broadcast loops.
 */
export class BlePacketDeduplicator {
  private readonly maxSize: number;
  private readonly seen = new Set<string>();

  constructor(maxSize = BLE_MESH_SEEN_LIMIT) {
    this.maxSize = Math.max(1, maxSize);
  }

  hasSeen(msgId: string): boolean {
    return this.seen.has(msgId);
  }

  markSeen(msgId: string): boolean {
    if (this.seen.has(msgId)) return false;
    this.seen.add(msgId);
    while (this.seen.size > this.maxSize) {
      const oldest = this.seen.values().next().value;
      if (oldest === undefined) break;
      this.seen.delete(oldest);
    }
    return true;
  }

  get size(): number {
    return this.seen.size;
  }

  clear(): void {
    this.seen.clear();
  }
}

/**
 * Pure merge + deduplication + multi-hop TTL relay helper matching Android and iOS rules:
 * - Drops already-seen `m` message IDs.
 * - Accepts update if `u === 1` (Undo override) OR `packet.ver > local.version` OR
 *   (`packet.ver === local.version` and `packet.t > localUpdatedMs` with a state change).
 * - Emits a decremented `relayPacket` (`h - 1`, same `m`) when accepted and `h > 0`.
 */
export function applyBleCampUpdate(
  camps: AidCamp[],
  packet: BleMeshPacket,
  opts?: { seenMsgIds?: BlePacketDeduplicator | Set<string> }
): BleCampMergeResult {
  if (opts?.seenMsgIds) {
    if (opts.seenMsgIds instanceof BlePacketDeduplicator) {
      if (opts.seenMsgIds.hasSeen(packet.m)) {
        return { camps, accepted: false, reason: 'duplicate', newlyDestroyed: false };
      }
      opts.seenMsgIds.markSeen(packet.m);
    } else {
      if (opts.seenMsgIds.has(packet.m)) {
        return { camps, accepted: false, reason: 'duplicate', newlyDestroyed: false };
      }
      opts.seenMsgIds.add(packet.m);
      while (opts.seenMsgIds.size > BLE_MESH_SEEN_LIMIT) {
        const oldest = opts.seenMsgIds.values().next().value;
        if (oldest === undefined) break;
        opts.seenMsgIds.delete(oldest);
      }
    }
  }

  const localIndex = camps.findIndex((c) => c.id === packet.id);
  if (localIndex === -1) {
    return { camps, accepted: false, reason: 'unknown_camp', newlyDestroyed: false };
  }

  const nextStatus = bleCodeToCampStatus(packet.st);
  if (!nextStatus) {
    return { camps, accepted: false, reason: 'stale', newlyDestroyed: false };
  }

  const local = camps[localIndex];
  const nextBeds = nextStatus === 'DESTROYED' ? 0 : clampInt(packet.b, 0, local.totalBeds);
  const nextSafety = clampInt(packet.sf, 1, 10);
  const localUpdatedMs = Date.parse(local.lastUpdated) || 0;
  const stateDiffers =
    nextBeds !== local.availableBeds ||
    nextStatus !== local.status ||
    nextSafety !== local.safetyLevel;

  const shouldAccept =
    packet.u === 1 ||
    packet.ver > local.version ||
    (packet.ver === local.version && packet.t > localUpdatedMs && stateDiffers);

  if (!shouldAccept) {
    return { camps, accepted: false, reason: 'stale', newlyDestroyed: false };
  }

  const nextTimestampIso = new Date(packet.t).toISOString();
  const nextVersion = packet.u === 1 ? Math.max(packet.ver, local.version) : packet.ver;
  const newlyDestroyed = nextStatus === 'DESTROYED' && local.status !== 'DESTROYED';

  const updatedCamp: AidCamp = {
    ...local,
    status: nextStatus,
    availableBeds: nextBeds,
    safetyLevel: nextSafety,
    dangerLevel: Math.max(1, 11 - nextSafety),
    lastUpdated: nextTimestampIso,
    lastUpdatedBy: `${packet.s} (BLE Mesh)`,
    version: nextVersion,
    uncertaintyNotes: newlyDestroyed
      ? `Confirmed destroyed via BLE mesh relay (${packet.s}).`
      : packet.u === 1
        ? `Status restored via BLE mesh undo (${packet.s}).`
        : local.uncertaintyNotes,
  };

  const nextCamps = camps.map((c, idx) => (idx === localIndex ? updatedCamp : c));
  const relayPacket: BleMeshPacket | undefined =
    packet.h > 0 ? { ...packet, h: packet.h - 1 } : undefined;

  return {
    camps: nextCamps,
    accepted: true,
    reason: 'accepted',
    updatedCamp,
    newlyDestroyed,
    relayPacket,
  };
}

export function bleSeverityToCode(severity: string): BleTextSeverityCode {
  const upper = severity.trim().toUpperCase();
  if (upper === 'CRITICAL' || upper === 'URGENT' || upper === 'C') return 'C';
  if (upper === 'WARNING' || upper === 'WARN' || upper === 'W') return 'W';
  return 'I';
}

export function bleCodeToSeverity(code: BleTextSeverityCode | string): 'INFO' | 'WARNING' | 'CRITICAL' {
  const upper = code.trim().toUpperCase();
  if (upper === 'C') return 'CRITICAL';
  if (upper === 'W') return 'WARNING';
  return 'INFO';
}

export function bleBroadcastMsgId(alertId: string): string {
  const cleaned = alertId.trim();
  if (!cleaned) return `bc-${generateBleMsgId()}`;
  return `bc-${cleaned.slice(-12)}`;
}

function normalizeBleText(raw: string): string {
  return Array.from(raw.trim().replace(/\s+/g, ' '))
    .slice(0, BLE_MESH_MAX_TEXT_CHARS)
    .join('');
}

export function createBleMeshTextPacket(
  text: string,
  opts: {
    senderCallsign: string;
    severity?: 'INFO' | 'WARNING' | 'CRITICAL' | BleTextSeverityCode;
    isBroadcast?: boolean;
    hopsRemaining?: number;
    msgId?: string;
    timestampMs?: number;
  }
): BleMeshTextPacket {
  const cleaned = normalizeBleText(text);
  return {
    v: BLE_MESH_PROTOCOL_VERSION,
    k: 'msg',
    m: (opts.msgId?.trim() || generateBleMsgId()).slice(0, 16),
    s: (opts.senderCallsign.trim() || 'WEB-UNIT').slice(0, 12),
    txt: cleaned,
    sev: bleSeverityToCode(opts.severity ?? 'INFO'),
    bc: opts.isBroadcast ? 1 : 0,
    t: Math.max(1, Math.round(opts.timestampMs ?? Date.now())),
    h: Math.max(0, Math.min(BLE_MESH_DEFAULT_HOPS, Math.round(opts.hopsRemaining ?? BLE_MESH_DEFAULT_HOPS))),
  };
}

export function encodeBleMeshTextPacket(packet: BleMeshTextPacket): Uint8Array {
  const chars = Array.from(normalizeBleText(packet.txt));
  const safeM = packet.m.trim().slice(0, 16);
  const safeS = packet.s.trim().slice(0, 12);
  if (chars.length === 0 || !safeM || !safeS) {
    throw new Error('Invalid BLE mesh text packet');
  }
  while (chars.length > 0) {
    const trimmed = chars.join('').trimEnd();
    if (!trimmed) break;
    const candidate: BleMeshTextPacket = {
      v: BLE_MESH_PROTOCOL_VERSION,
      k: 'msg',
      m: safeM,
      s: safeS,
      txt: trimmed,
      sev: bleSeverityToCode(packet.sev),
      bc: packet.bc ? 1 : 0,
      t: Math.max(1, Math.round(packet.t)),
      h: Math.max(0, Math.min(BLE_MESH_DEFAULT_HOPS, Math.round(packet.h))),
    };
    const bytes = utf8Encoder.encode(JSON.stringify(candidate));
    if (bytes.byteLength <= BLE_MESH_MAX_BYTES) {
      return bytes;
    }
    chars.pop();
  }
  throw new Error('BLE mesh text packet exceeds max byte budget');
}

export function decodeBleMeshTextPacket(
  input: ArrayBuffer | ArrayBufferView | DataView | Uint8Array | string | null | undefined
): BleMeshTextPacket | null {
  if (!input) return null;
  let text: string;
  try {
    if (typeof input === 'string') {
      text = input;
    } else if (input instanceof ArrayBuffer) {
      text = utf8Decoder.decode(new Uint8Array(input));
    } else {
      text = utf8Decoder.decode(new Uint8Array(input.buffer, input.byteOffset, input.byteLength));
    }
  } catch {
    return null;
  }
  const trimmed = text.replace(/\0+$/g, '').trim();
  if (!trimmed.startsWith('{') || trimmed.length > 512) return null;
  let parsed: Record<string, unknown>;
  try {
    parsed = JSON.parse(trimmed) as Record<string, unknown>;
  } catch {
    return null;
  }
  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return null;
  if (parsed.v !== BLE_MESH_PROTOCOL_VERSION || parsed.k !== 'msg') return null;
  if (typeof parsed.m !== 'string' || !parsed.m.trim()) return null;
  if (typeof parsed.s !== 'string' || !parsed.s.trim()) return null;
  if (typeof parsed.txt !== 'string' || !parsed.txt.trim()) return null;
  if (typeof parsed.t !== 'number' || !Number.isFinite(parsed.t) || parsed.t <= 0) return null;
  if (
    typeof parsed.h !== 'number' ||
    !Number.isInteger(parsed.h) ||
    parsed.h < 0 ||
    parsed.h > BLE_MESH_DEFAULT_HOPS
  ) {
    return null;
  }
  const bcRaw = parsed.bc;
  const bc: 0 | 1 = bcRaw === 1 || bcRaw === true ? 1 : 0;
  const sevRaw = typeof parsed.sev === 'string' ? parsed.sev : 'I';
  return {
    v: 1,
    k: 'msg',
    m: parsed.m.trim(),
    s: parsed.s.trim(),
    txt: parsed.txt.trim(),
    sev: bleSeverityToCode(sevRaw),
    bc,
    t: Math.round(parsed.t),
    h: parsed.h,
  };
}

export function isWebBluetoothSupported(): boolean {
  if (typeof navigator === 'undefined') return false;
  const nav = navigator as unknown as NavigatorWithBluetooth;
  return Boolean(nav.bluetooth && typeof nav.bluetooth.requestDevice === 'function');
}

interface InternalBlePeer {
  info: BleConnectedPeer;
  device: WebBluetoothDevice;
  characteristic: WebBluetoothGattCharacteristic;
  onValueChanged: EventListener;
  onDisconnected: EventListener;
  writeQueue: Promise<void>;
}

export interface BleMeshBridgeOptions {
  callsign: string;
  onPacket: (packet: BleMeshPacket, peer: BleConnectedPeer) => void;
  onTextPacket?: (packet: BleMeshTextPacket, peer: BleConnectedPeer) => void;
  onStateChange?: (snapshot: BleBridgeSnapshot) => void;
}

/**
 * Web Bluetooth BLE Mesh client bridge for Chrome Desktop, Chrome Extension Side Panel,
 * and Android Chrome. Connects directly to nearby Android/iOS phones advertising the
 * shared Crisis Connection GATT service and operates both Online and Offline.
 */
export class BleMeshBridge {
  private callsign: string;
  private readonly onPacket: (packet: BleMeshPacket, peer: BleConnectedPeer) => void;
  private readonly onTextPacket?: (packet: BleMeshTextPacket, peer: BleConnectedPeer) => void;
  private readonly onStateChange?: (snapshot: BleBridgeSnapshot) => void;
  private readonly peers = new Map<string, InternalBlePeer>();
  private readonly deduplicator = new BlePacketDeduplicator(BLE_MESH_SEEN_LIMIT);
  private connecting = false;
  private lastError: string | null = null;
  private lastEvent: string | null = null;

  constructor(options: BleMeshBridgeOptions) {
    this.callsign = options.callsign;
    this.onPacket = options.onPacket;
    this.onTextPacket = options.onTextPacket;
    this.onStateChange = options.onStateChange;
  }

  setCallsign(callsign: string): void {
    this.callsign = callsign;
  }

  getCallsign(): string {
    return this.callsign;
  }

  hasSeenMsgId(msgId: string): boolean {
    return this.deduplicator.hasSeen(msgId.trim().slice(0, 16));
  }

  getSnapshot(): BleBridgeSnapshot {
    return {
      supported: isWebBluetoothSupported(),
      connecting: this.connecting,
      peers: Array.from(this.peers.values()).map((p) => ({ ...p.info })),
      lastError: this.lastError,
      lastEvent: this.lastEvent,
    };
  }

  private emitState(): void {
    this.onStateChange?.(this.getSnapshot());
  }

  async connectPeer(): Promise<BleConnectResult> {
    if (!isWebBluetoothSupported()) {
      const error = 'Web Bluetooth is not supported in this browser (use Chrome, Brave, or Edge).';
      this.lastError = error;
      this.emitState();
      return { ok: false, error };
    }

    const nav = navigator as unknown as NavigatorWithBluetooth;
    this.connecting = true;
    this.lastError = null;
    this.emitState();

    try {
      const device = await nav.bluetooth!.requestDevice({
        filters: [{ services: [BLE_MESH_SERVICE_UUID] }],
      });

      if (!device.gatt) {
        throw new Error('Selected BLE device does not expose a GATT server.');
      }

      // Clean up any stale handle for the same device ID before reconnecting.
      if (this.peers.has(device.id)) {
        this.cleanupPeer(device.id, false);
      }

      const server = await device.gatt.connect();
      const service = await server.getPrimaryService(BLE_MESH_SERVICE_UUID);
      const characteristic = await service.getCharacteristic(BLE_MESH_CHAR_UUID);

      const peerInfo: BleConnectedPeer = {
        id: device.id,
        name: device.name?.trim() || `BLE-${device.id.slice(0, 6).toUpperCase()}`,
        callsign: device.name?.trim() || `BLE-${device.id.slice(0, 6).toUpperCase()}`,
        connectedAt: new Date().toISOString(),
        packetsReceived: 0,
        packetsSent: 0,
      };

      const onValueChanged: EventListener = (event) => {
        const target = event.target as unknown as WebBluetoothGattCharacteristic | null;
        this.handleIncomingValue(device.id, target?.value ?? null);
      };

      const onDisconnected: EventListener = () => {
        const existing = this.peers.get(device.id);
        this.cleanupPeer(device.id, false);
        if (existing) {
          this.lastEvent = `BLE peer disconnected (${existing.info.callsign})`;
          this.emitState();
        }
      };

      const internal: InternalBlePeer = {
        info: peerInfo,
        device,
        characteristic,
        onValueChanged,
        onDisconnected,
        writeQueue: Promise.resolve(),
      };

      this.peers.set(device.id, internal);
      device.addEventListener('gattserverdisconnected', onDisconnected);
      characteristic.addEventListener('characteristicvaluechanged', onValueChanged);

      try {
        await characteristic.startNotifications();
      } catch (notifyErr) {
        console.warn('[CrisisConnection] BLE startNotifications warning:', notifyErr);
      }

      // Perform initial readValue() to pull the peer's latest camp state immediately on pair.
      try {
        const initialValue = await characteristic.readValue();
        this.handleIncomingValue(device.id, initialValue);
      } catch {
        // Peer characteristic may be empty before its first broadcast.
      }

      this.connecting = false;
      this.lastError = null;
      this.lastEvent = `Paired BLE peer ${peerInfo.name}`;
      this.emitState();
      return { ok: true, peer: { ...peerInfo } };
    } catch (err) {
      this.connecting = false;
      const errName = err instanceof Error ? err.name : '';
      if (errName === 'NotFoundError' || errName === 'AbortError') {
        this.emitState();
        return { ok: false, cancelled: true };
      }
      const message = err instanceof Error ? err.message : 'Unable to pair BLE mesh peer.';
      this.lastError = message;
      this.emitState();
      return { ok: false, error: message };
    }
  }

  private handleIncomingValue(peerId: string, value: DataView | null): void {
    const textPacket = decodeBleMeshTextPacket(value);
    if (textPacket) {
      if (textPacket.s === this.callsign) return;
      if (!this.deduplicator.markSeen(textPacket.m)) return;

      const peer = this.peers.get(peerId);
      if (!peer) return;

      if (
        textPacket.bc === 0 &&
        (textPacket.h === BLE_MESH_DEFAULT_HOPS || peer.info.callsign.startsWith('BLE-'))
      ) {
        peer.info.callsign = textPacket.s;
      }
      peer.info.lastPacketAt = new Date().toISOString();
      peer.info.packetsReceived += 1;
      this.lastEvent = `${textPacket.bc === 1 ? 'RX Base Camp' : 'RX msg'} from ${textPacket.s}: ${textPacket.txt.slice(0, 32)}`;
      this.emitState();

      this.onTextPacket?.(textPacket, { ...peer.info });
      return;
    }

    const packet = decodeBleMeshPacket(value);
    if (!packet) return;
    if (packet.s === this.callsign) return;
    if (!this.deduplicator.markSeen(packet.m)) return;

    const peer = this.peers.get(peerId);
    if (!peer) return;

    peer.info.callsign = packet.s;
    peer.info.lastPacketAt = new Date().toISOString();
    peer.info.packetsReceived += 1;
    this.lastEvent = `RX ${packet.id} (${packet.st}, ${packet.b} beds) from ${packet.s}`;
    this.emitState();

    this.onPacket(packet, { ...peer.info });
  }

  async broadcastTextMessage(
    text: string,
    opts?: {
      severity?: 'INFO' | 'WARNING' | 'CRITICAL';
      isBroadcast?: boolean;
      senderOverride?: string;
      hopsRemaining?: number;
      msgId?: string;
      excludePeerId?: string;
    }
  ): Promise<{ packet: BleMeshTextPacket; sentCount: number } | null> {
    const cleaned = text.trim().slice(0, BLE_MESH_MAX_TEXT_CHARS);
    if (!cleaned) return null;
    const packet = createBleMeshTextPacket(cleaned, {
      senderCallsign: opts?.senderOverride || this.callsign,
      severity: opts?.severity ?? 'INFO',
      isBroadcast: opts?.isBroadcast ?? false,
      hopsRemaining: opts?.hopsRemaining ?? BLE_MESH_DEFAULT_HOPS,
      msgId: opts?.msgId,
    });
    const sentCount = await this.broadcastTextPacket(packet, opts?.excludePeerId);
    return { packet, sentCount };
  }

  async relayTextPacket(packet: BleMeshTextPacket, excludePeerId?: string): Promise<number> {
    if (this.peers.size === 0) return 0;
    return this.broadcastTextPacket(packet, excludePeerId);
  }

  async broadcastTextPacket(packet: BleMeshTextPacket, excludePeerId?: string): Promise<number> {
    this.deduplicator.markSeen(packet.m);
    if (this.peers.size === 0) return 0;

    let bytes: Uint8Array;
    try {
      bytes = encodeBleMeshTextPacket(packet);
    } catch (err) {
      this.lastError = err instanceof Error ? err.message : 'Failed to encode BLE text packet';
      this.emitState();
      return 0;
    }

    const targets = Array.from(this.peers.values()).filter((p) => p.info.id !== excludePeerId);
    if (targets.length === 0) return 0;

    let sentCount = 0;
    await Promise.all(
      targets.map(
        (peer) =>
          new Promise<void>((resolve) => {
            peer.writeQueue = peer.writeQueue
              .then(async () => {
                if (!peer.device.gatt?.connected) return;
                await this.writeCharacteristic(peer.characteristic, bytes);
                peer.info.packetsSent += 1;
                sentCount += 1;
              })
              .catch((err) => {
                console.warn(
                  `[CrisisConnection] BLE text write failed for ${peer.info.callsign}:`,
                  err
                );
              })
              .finally(resolve);
          })
      )
    );

    if (sentCount > 0) {
      this.lastEvent = `TX ${packet.bc === 1 ? 'Base Camp' : 'msg'} to ${sentCount} BLE peer(s)`;
      this.emitState();
    }
    return sentCount;
  }

  /**
   * Relays an accepted multi-hop packet (`h - 1`, same `m`) to other connected BLE peers,
   * excluding the peer that delivered it. Caller must only invoke after `applyBleCampUpdate` accepts.
   */
  async relayPacket(packet: BleMeshPacket, excludePeerId?: string): Promise<number> {
    if (this.peers.size === 0) return 0;
    return this.broadcastPacket(packet, excludePeerId);
  }

  async broadcastCamp(
    camp: AidCamp,
    opts?: {
      undoOverride?: boolean;
      hopsRemaining?: number;
      msgId?: string;
      excludePeerId?: string;
    }
  ): Promise<number> {
    const packet = createBleMeshPacket(camp, {
      senderCallsign: this.callsign,
      hopsRemaining: opts?.hopsRemaining ?? BLE_MESH_DEFAULT_HOPS,
      undoOverride: opts?.undoOverride ?? false,
      msgId: opts?.msgId,
    });
    return this.broadcastPacket(packet, opts?.excludePeerId);
  }

  async broadcastPacket(packet: BleMeshPacket, excludePeerId?: string): Promise<number> {
    this.deduplicator.markSeen(packet.m);
    if (this.peers.size === 0) return 0;

    let bytes: Uint8Array;
    try {
      bytes = encodeBleMeshPacket(packet);
    } catch (err) {
      this.lastError = err instanceof Error ? err.message : 'Failed to encode BLE packet';
      this.emitState();
      return 0;
    }

    const targets = Array.from(this.peers.values()).filter((p) => p.info.id !== excludePeerId);
    if (targets.length === 0) return 0;

    let sentCount = 0;
    await Promise.all(
      targets.map(
        (peer) =>
          new Promise<void>((resolve) => {
            peer.writeQueue = peer.writeQueue
              .then(async () => {
                if (!peer.device.gatt?.connected) return;
                await this.writeCharacteristic(peer.characteristic, bytes);
                peer.info.packetsSent += 1;
                sentCount += 1;
              })
              .catch((err) => {
                console.warn(
                  `[CrisisConnection] BLE write failed for ${peer.info.callsign}:`,
                  err
                );
              })
              .finally(resolve);
          })
      )
    );

    if (sentCount > 0) {
      this.lastEvent = `TX ${packet.id} (${packet.st}, ${packet.b} beds) to ${sentCount} BLE peer(s)`;
      this.emitState();
    }

    return sentCount;
  }

  private async writeCharacteristic(
    characteristic: WebBluetoothGattCharacteristic,
    bytes: Uint8Array
  ): Promise<void> {
    // Copy into a standalone ArrayBuffer to satisfy strict BufferSource typing across runtimes.
    const payload = new Uint8Array(bytes.byteLength);
    payload.set(bytes);

    // Prefer writeValueWithResponse first so 115-180 byte JSON payloads use reliable ATT Long Write
    // over 23-byte default MTUs instead of risking silent 20-byte truncation.
    if (typeof characteristic.writeValueWithResponse === 'function') {
      try {
        await characteristic.writeValueWithResponse(payload);
        return;
      } catch {
        // Fall through to writeValueWithoutResponse / legacy writeValue if peer rejects writeWithResponse.
      }
    }

    if (
      characteristic.properties?.writeWithoutResponse &&
      typeof characteristic.writeValueWithoutResponse === 'function'
    ) {
      await characteristic.writeValueWithoutResponse(payload);
      return;
    }

    if (typeof characteristic.writeValue === 'function') {
      await characteristic.writeValue(payload);
      return;
    }

    throw new Error('BLE characteristic does not support write operations.');
  }

  disconnectPeer(peerId: string): void {
    const existing = this.peers.get(peerId);
    if (!existing) return;
    this.cleanupPeer(peerId, true);
    this.lastEvent = `Disconnected BLE peer ${existing.info.callsign}`;
    this.emitState();
  }

  private cleanupPeer(peerId: string, disconnectGatt: boolean): void {
    const peer = this.peers.get(peerId);
    if (!peer) return;
    this.peers.delete(peerId);
    peer.characteristic.removeEventListener('characteristicvaluechanged', peer.onValueChanged);
    peer.device.removeEventListener('gattserverdisconnected', peer.onDisconnected);
    if (disconnectGatt && peer.device.gatt?.connected) {
      try {
        peer.device.gatt.disconnect();
      } catch {
        // Ignore teardown disconnect errors
      }
    }
  }

  close(): void {
    for (const peerId of Array.from(this.peers.keys())) {
      this.cleanupPeer(peerId, true);
    }
  }
}
