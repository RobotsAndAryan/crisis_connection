import Combine
import Foundation
#if canImport(CoreBluetooth)
import CoreBluetooth
#endif
#if DEBUG && targetEnvironment(simulator) && canImport(Network)
import Network
#endif

// MARK: - Shared Cross-Platform BLE Mesh Wire Spec (Android / iOS / Web byte-for-byte)

public enum BleMeshSpec {
    public static let protocolVersion: Int = 1
    public static let serviceUUIDString: String = "7C1D0001-4B52-4953-4953-434F4E4E4543"
    public static let characteristicUUIDString: String = "7C1D0002-4B52-4953-4953-434F4E4E4543"
    public static let maxPayloadBytes: Int = 180
    public static let maxTextChars: Int = 96
    public static let defaultHops: Int = 3
    public static let maxSeenMessages: Int = 256
}

/// Compact UTF-8 JSON packet for Nearby Mesh Messaging (`bc = 0`) and BLE-relayed Base Camp Broadcasts (`bc = 1`).
/// Byte-for-byte compatible with Android (`BleMeshTextPacket`) and Web (`BleMeshTextPacket`):
/// `{"v":1,"k":"msg","m":"...","s":"IOS-4F2A","txt":"...","sev":"I","bc":0,"t":1795732055000,"h":3}`
public struct BleMeshTextPacket: Codable, Equatable, Hashable, Sendable {
    public let v: Int
    public let k: String
    public let m: String
    public let s: String
    public let txt: String
    public let sev: String
    public let bc: Int
    public let t: Int64
    public let h: Int

    public init(
        v: Int = BleMeshSpec.protocolVersion,
        k: String = "msg",
        m: String,
        s: String,
        txt: String,
        sev: String = "I",
        bc: Int = 0,
        t: Int64,
        h: Int = BleMeshSpec.defaultHops
    ) {
        self.v = v
        self.k = k
        self.m = m
        self.s = s
        self.txt = txt
        self.sev = Self.severityCode(for: sev)
        self.bc = bc != 0 ? 1 : 0
        self.t = t
        self.h = h
    }

    public var isBroadcast: Bool { bc == 1 }

    public var severityLabel: String {
        Self.severityLabel(for: sev)
    }

    public static func severityCode(for severity: String) -> String {
        switch severity.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "CRITICAL", "URGENT", "C":
            return "C"
        case "WARNING", "WARN", "W":
            return "W"
        default:
            return "I"
        }
    }

    public static func severityLabel(for code: String) -> String {
        switch code.trimmingCharacters(in: .whitespacesAndNewlines).uppercased() {
        case "C":
            return "CRITICAL"
        case "W":
            return "WARNING"
        default:
            return "INFO"
        }
    }

    public var isValid: Bool {
        v == BleMeshSpec.protocolVersion
            && k == "msg"
            && !m.isEmpty
            && !s.isEmpty
            && !txt.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
            && ["I", "W", "C"].contains(sev)
            && (bc == 0 || bc == 1)
            && t > 0
            && (0...BleMeshSpec.defaultHops).contains(h)
    }

    /// Encodes to compact UTF-8 JSON guaranteed to fit within `BleMeshSpec.maxPayloadBytes` (180 bytes).
    public func encode() -> Data? {
        guard isValid else { return nil }
        let encoder = JSONEncoder()
        var trimmedText = String(txt.trimmingCharacters(in: .whitespacesAndNewlines).prefix(BleMeshSpec.maxTextChars))
        let safeM = String(m.prefix(16))
        let safeS = String(s.prefix(12))

        while !trimmedText.isEmpty {
            let candidate = BleMeshTextPacket(
                v: v,
                k: "msg",
                m: safeM,
                s: safeS,
                txt: trimmedText,
                sev: sev,
                bc: bc,
                t: t,
                h: h
            )
            if let data = try? encoder.encode(candidate), data.count <= BleMeshSpec.maxPayloadBytes {
                return data
            }
            trimmedText = String(trimmedText.dropLast())
        }
        return nil
    }

    public static func decode(_ data: Data) -> BleMeshTextPacket? {
        guard !data.isEmpty, data.count <= 256 else { return nil }
        guard let packet = try? JSONDecoder().decode(BleMeshTextPacket.self, from: data) else {
            return nil
        }
        return packet.isValid ? packet : nil
    }

    public func relayed() -> BleMeshTextPacket? {
        guard h > 0 else { return nil }
        return BleMeshTextPacket(
            v: v,
            k: "msg",
            m: m,
            s: s,
            txt: txt,
            sev: sev,
            bc: bc,
            t: t,
            h: h - 1
        )
    }
}

/// Compact UTF-8 JSON packet exchanged over GATT characteristic `7C1D0002-...` (<= 180 bytes).
/// Keys match Android (`BleMeshPacket.kt`) and Web (`bleMeshClient.ts`) byte-for-byte:
/// `{"v":1,"m":"...","s":"IOS-4F2A","id":"camp-east","b":14,"st":"A","sf":5,"ver":8,"t":1795732055000,"h":3,"u":0}`
public struct BleMeshPacket: Codable, Equatable, Hashable, Sendable {
    public let v: Int
    public let m: String
    public let s: String
    public let id: String
    public let b: Int
    public let st: String
    public let sf: Int
    public let ver: Int
    public let t: Int64
    public let h: Int
    public let u: Int

    public init(
        v: Int = BleMeshSpec.protocolVersion,
        m: String,
        s: String,
        id: String,
        b: Int,
        st: String,
        sf: Int,
        ver: Int,
        t: Int64,
        h: Int = BleMeshSpec.defaultHops,
        u: Int = 0
    ) {
        self.v = v
        self.m = m
        self.s = s
        self.id = id
        self.b = b
        self.st = st
        self.sf = sf
        self.ver = ver
        self.t = t
        self.h = h
        self.u = u
    }

    public static func nowEpochMs(_ date: Date = Date()) -> Int64 {
        Int64((date.timeIntervalSince1970 * 1000.0).rounded())
    }

    public static func generateCallsign() -> String {
        let suffix = String(format: "%04X", UInt32.random(in: 0...0xFFFF))
        #if os(iOS)
        return "IOS-\(suffix)"
        #else
        return "MAC-\(suffix)"
        #endif
    }

    public static func generateMessageId(nowMs: Int64 = nowEpochMs()) -> String {
        let timePart = String(UInt64(max(0, nowMs)) & 0xFFFF_FFFF, radix: 36)
        let randPart = String(format: "%04x", UInt32.random(in: 0...0xFFFF))
        return "\(timePart)\(randPart)"
    }

    public static func statusCode(for campStatus: String) -> String {
        switch campStatus.uppercased() {
        case "ACTIVE":
            return "A"
        case "OVERCROWDED":
            return "O"
        case "DAMAGED":
            return "D"
        case "DESTROYED":
            return "X"
        default:
            return "A"
        }
    }

    public static func campStatus(for statusCode: String) -> String? {
        switch statusCode {
        case "A":
            return "ACTIVE"
        case "O":
            return "OVERCROWDED"
        case "D":
            return "DAMAGED"
        case "X":
            return "DESTROYED"
        default:
            return nil
        }
    }

    public static func fromCamp(
        _ camp: AidCampRecord,
        senderCallsign: String,
        messageId: String = generateMessageId(),
        timestampMs: Int64 = nowEpochMs(),
        hopsRemaining: Int = BleMeshSpec.defaultHops,
        isUndo: Bool = false
    ) -> BleMeshPacket {
        BleMeshPacket(
            v: BleMeshSpec.protocolVersion,
            m: messageId,
            s: senderCallsign,
            id: camp.id,
            b: max(0, camp.availableBeds),
            st: statusCode(for: camp.status),
            sf: max(1, min(10, camp.safetyLevel)),
            ver: max(0, camp.version),
            t: timestampMs,
            h: max(0, min(BleMeshSpec.defaultHops, hopsRemaining)),
            u: isUndo ? 1 : 0
        )
    }

    public var isValid: Bool {
        v == BleMeshSpec.protocolVersion
            && !m.isEmpty
            && !s.isEmpty
            && !id.isEmpty
            && b >= 0
            && Self.campStatus(for: st) != nil
            && (1...10).contains(sf)
            && ver >= 0
            && t > 0
            && (0...BleMeshSpec.defaultHops).contains(h)
            && (u == 0 || u == 1)
    }

    /// Encodes to compact UTF-8 JSON guaranteed to fit within `BleMeshSpec.maxPayloadBytes` (180 bytes).
    public func encode() -> Data? {
        guard isValid else { return nil }
        let encoder = JSONEncoder()
        if let data = try? encoder.encode(self), data.count <= BleMeshSpec.maxPayloadBytes {
            return data
        }

        // Trim callsign and messageId if unusually long so wire size never exceeds 180 bytes.
        let compact = BleMeshPacket(
            v: v,
            m: String(m.prefix(16)),
            s: String(s.prefix(12)),
            id: id,
            b: b,
            st: st,
            sf: sf,
            ver: ver,
            t: t,
            h: h,
            u: u
        )
        guard compact.isValid,
              let data = try? encoder.encode(compact),
              data.count <= BleMeshSpec.maxPayloadBytes else {
            return nil
        }
        return data
    }

    /// Decodes and validates a compact UTF-8 JSON packet received over BLE.
    public static func decode(_ data: Data) -> BleMeshPacket? {
        guard !data.isEmpty, data.count <= 256 else { return nil }
        guard let packet = try? JSONDecoder().decode(BleMeshPacket.self, from: data) else {
            return nil
        }
        return packet.isValid ? packet : nil
    }

    /// Returns a relay copy with `h = h - 1` and identical `m`, or `nil` when `h <= 0`.
    public func relayed() -> BleMeshPacket? {
        guard h > 0 else { return nil }
        return BleMeshPacket(
            v: v,
            m: m,
            s: s,
            id: id,
            b: b,
            st: st,
            sf: sf,
            ver: ver,
            t: t,
            h: h - 1,
            u: u
        )
    }
}

// MARK: - Deduplication & Merge Logic (Pure Swift, CI Unit-Testable)

/// Bounded FIFO set of seen message IDs (`m`) to drop duplicate broadcasts and prevent relay loops.
public struct BleSeenMessageCache: Sendable {
    public let capacity: Int
    private var order: [String] = []
    private var seen: Set<String> = []

    public init(capacity: Int = BleMeshSpec.maxSeenMessages) {
        self.capacity = max(1, capacity)
    }

    public var count: Int { seen.count }

    public func contains(_ messageId: String) -> Bool {
        seen.contains(messageId)
    }

    /// Inserts `messageId` if unseen and returns `true`; returns `false` if empty or already seen.
    @discardableResult
    public mutating func markIfNew(_ messageId: String) -> Bool {
        guard !messageId.isEmpty, !seen.contains(messageId) else {
            return false
        }
        seen.insert(messageId)
        order.append(messageId)
        while order.count > capacity {
            let evicted = order.removeFirst()
            seen.remove(evicted)
        }
        return true
    }

    public mutating func clear() {
        order.removeAll()
        seen.removeAll()
    }
}

/// Captures the BLE-synchronized subset of an `AidCampRecord` to prevent Firestore <-> BLE echo storms.
public struct BleCampStateSignature: Equatable, Hashable, Sendable {
    public let availableBeds: Int
    public let status: String
    public let safetyLevel: Int
    public let version: Int

    public init(camp: AidCampRecord) {
        self.availableBeds = camp.availableBeds
        self.status = camp.status
        self.safetyLevel = camp.safetyLevel
        self.version = camp.version
    }
}

public struct BleCampMergeResult: Equatable, Sendable {
    public let accepted: Bool
    public let stateChanged: Bool
    public let updatedCamp: AidCampRecord
    public let updatedTimestampMs: Int64
    public let relayPacket: BleMeshPacket?
}

public enum BleMeshMergeEngine {
    /// Applies the shared cross-platform BLE mesh merge rule:
    /// Accept if `u == 1` OR `incoming.ver > local.version` OR
    /// (`incoming.ver == local.version` AND (`incoming.t > localLastUpdatedMs` OR different beds/status/safety at same timestamp)).
    public static func merge(
        packet: BleMeshPacket,
        into localCamp: AidCampRecord,
        localLastUpdatedMs: Int64
    ) -> BleCampMergeResult {
        guard packet.isValid,
              packet.id == localCamp.id,
              let incomingStatus = BleMeshPacket.campStatus(for: packet.st) else {
            return BleCampMergeResult(
                accepted: false,
                stateChanged: false,
                updatedCamp: localCamp,
                updatedTimestampMs: localLastUpdatedMs,
                relayPacket: nil
            )
        }

        let clampedBeds = max(0, min(localCamp.totalBeds, packet.b))
        let clampedSafety = max(1, min(10, packet.sf))
        let incomingDiffers = (clampedBeds != localCamp.availableBeds)
            || (incomingStatus != localCamp.status)
            || (clampedSafety != localCamp.safetyLevel)

        let accepted: Bool
        if packet.u == 1 {
            accepted = true
        } else if packet.ver > localCamp.version {
            accepted = true
        } else if packet.ver == localCamp.version {
            accepted = (packet.t > localLastUpdatedMs)
                || (packet.t == localLastUpdatedMs && incomingDiffers)
        } else {
            accepted = false
        }

        guard accepted else {
            return BleCampMergeResult(
                accepted: false,
                stateChanged: false,
                updatedCamp: localCamp,
                updatedTimestampMs: localLastUpdatedMs,
                relayPacket: nil
            )
        }

        var updated = localCamp
        updated.availableBeds = clampedBeds
        updated.status = incomingStatus
        updated.safetyLevel = clampedSafety
        updated.version = packet.u == 1 ? max(packet.ver, localCamp.version) : packet.ver
        if incomingStatus == "DESTROYED" {
            updated.uncertaintyScore = 15
        }
        updated.latestChangeNote = "BLE mesh · \(packet.s)"

        let stateChanged = incomingDiffers || (updated.version != localCamp.version) || (packet.u == 1)
        let nextTimestamp = max(localLastUpdatedMs, packet.t)

        return BleCampMergeResult(
            accepted: true,
            stateChanged: stateChanged,
            updatedCamp: updated,
            updatedTimestampMs: nextTimestamp,
            relayPacket: packet.relayed()
        )
    }
}

// MARK: - CoreBluetooth Dual-Role Radio Driver (Central + Peripheral)

#if canImport(CoreBluetooth)
private enum BleDriverEvent: Sendable {
    case statusChanged(
        status: String,
        isActive: Bool,
        isScanning: Bool,
        isAdvertising: Bool,
        peerCount: Int
    )
    case rawDataReceived(Data)
    case meshNote(String)
}

private struct QueuedNotification {
    let data: Data
    let centrals: [CBCentral]?
}

/// Runs CoreBluetooth Central + Peripheral roles strictly on a private serial GCD queue
/// so delegate callbacks never violate `@MainActor` isolation.
private final class CoreBluetoothMeshDriver: NSObject,
    CBCentralManagerDelegate,
    CBPeripheralManagerDelegate,
    CBPeripheralDelegate
{
    private let queue = DispatchQueue(label: "com.crisisconnection.ble.mesh", qos: .userInitiated)
    private let serviceUUID = CBUUID(string: BleMeshSpec.serviceUUIDString)
    private let characteristicUUID = CBUUID(string: BleMeshSpec.characteristicUUIDString)
    private let localCallsign: String
    private let onEvent: @Sendable (BleDriverEvent) -> Void

    private var centralManager: CBCentralManager?
    private var peripheralManager: CBPeripheralManager?
    private var meshCharacteristic: CBMutableCharacteristic?
    private var serviceAdded: Bool = false
    private var isStarted: Bool = false
    private var isScanning: Bool = false
    private var isAdvertising: Bool = false

    private var discoveredPeripherals: [UUID: CBPeripheral] = [:]
    private var readyCharacteristics: [UUID: (peripheral: CBPeripheral, characteristic: CBCharacteristic)] = [:]
    private var subscribedCentrals: [UUID: CBCentral] = [:]
    private var pendingNotifications: [QueuedNotification] = []
    private var latestReadPayload: Data = Data()

    init(localCallsign: String, onEvent: @escaping @Sendable (BleDriverEvent) -> Void) {
        self.localCallsign = localCallsign
        self.onEvent = onEvent
        super.init()
    }

    func start(initialPayload: Data?) {
        queue.async { [weak self] in
            guard let self else { return }
            if let initialPayload, !initialPayload.isEmpty {
                self.latestReadPayload = initialPayload
            }
            guard !self.isStarted else {
                self.publishStatus()
                return
            }
            self.isStarted = true

            let centralOpts: [String: Any] = [CBCentralManagerOptionShowPowerAlertKey: false]
            let peripheralOpts: [String: Any] = [CBPeripheralManagerOptionShowPowerAlertKey: false]
            self.centralManager = CBCentralManager(delegate: self, queue: self.queue, options: centralOpts)
            self.peripheralManager = CBPeripheralManager(delegate: self, queue: self.queue, options: peripheralOpts)
            self.publishStatus()
        }
    }

    func stop() {
        queue.async { [weak self] in
            guard let self else { return }
            self.isStarted = false
            self.isScanning = false
            self.isAdvertising = false
            self.serviceAdded = false

            if let central = self.centralManager {
                if central.isScanning {
                    central.stopScan()
                }
                for peripheral in self.discoveredPeripherals.values {
                    central.cancelPeripheralConnection(peripheral)
                }
            }
            if let peripheral = self.peripheralManager {
                if peripheral.isAdvertising {
                    peripheral.stopAdvertising()
                }
                peripheral.removeAllServices()
            }

            self.discoveredPeripherals.removeAll()
            self.readyCharacteristics.removeAll()
            self.subscribedCentrals.removeAll()
            self.pendingNotifications.removeAll()
            self.meshCharacteristic = nil
            self.centralManager = nil
            self.peripheralManager = nil

            self.onEvent(.statusChanged(
                status: "BLE mesh stopped",
                isActive: false,
                isScanning: false,
                isAdvertising: false,
                peerCount: 0
            ))
        }
    }

    func updateReadPayload(_ data: Data) {
        queue.async { [weak self] in
            guard let self, !data.isEmpty else { return }
            self.latestReadPayload = data
        }
    }

    func sendPayload(_ data: Data) {
        queue.async { [weak self] in
            guard let self, !data.isEmpty else { return }
            self.latestReadPayload = data
            guard self.isStarted else { return }

            // 1. Peripheral role: notify all subscribed BLE centrals (phones or Chrome Web Bluetooth)
            if !self.subscribedCentrals.isEmpty {
                self.enqueueNotification(data: data, centrals: nil)
            }

            // 2. Central role: write to all connected BLE peripherals
            for entry in self.readyCharacteristics.values {
                guard entry.peripheral.state == .connected else { continue }
                let props = entry.characteristic.properties
                let writeType: CBCharacteristicWriteType
                if props.contains(.writeWithoutResponse)
                    && entry.peripheral.maximumWriteValueLength(for: .withoutResponse) >= data.count {
                    writeType = .withoutResponse
                } else if props.contains(.write) {
                    writeType = .withResponse
                } else if props.contains(.writeWithoutResponse) {
                    writeType = .withoutResponse
                } else {
                    continue
                }
                entry.peripheral.writeValue(data, for: entry.characteristic, type: writeType)
            }
        }
    }

    // MARK: - Internal Helpers (queue-confined)

    private var activePeerCount: Int {
        Set(readyCharacteristics.keys).union(subscribedCentrals.keys).count
    }

    private func publishStatus() {
        let cState = centralManager?.state ?? .unknown
        let pState = peripheralManager?.state ?? .unknown

        if cState == .unauthorized || pState == .unauthorized || CBManager.authorization == .denied || CBManager.authorization == .restricted {
            onEvent(.statusChanged(
                status: "BLE unauthorized: add NSBluetoothAlwaysUsageDescription",
                isActive: false,
                isScanning: false,
                isAdvertising: false,
                peerCount: 0
            ))
            return
        }

        if cState == .unsupported && pState == .unsupported {
            onEvent(.statusChanged(
                status: "BLE unavailable on this device",
                isActive: false,
                isScanning: false,
                isAdvertising: false,
                peerCount: 0
            ))
            return
        }

        if cState == .poweredOff || pState == .poweredOff {
            onEvent(.statusChanged(
                status: "Bluetooth off: BLE mesh paused",
                isActive: false,
                isScanning: false,
                isAdvertising: false,
                peerCount: 0
            ))
            return
        }

        let poweredOn = (cState == .poweredOn) || (pState == .poweredOn)
        let peers = activePeerCount
        let statusText: String
        if !poweredOn {
            statusText = "BLE starting..."
        } else if peers > 0 {
            statusText = "BLE mesh active · \(peers) \(peers == 1 ? "peer" : "peers")"
        } else {
            statusText = "BLE scanning · \(localCallsign)"
        }

        onEvent(.statusChanged(
            status: statusText,
            isActive: poweredOn,
            isScanning: isScanning,
            isAdvertising: isAdvertising,
            peerCount: peers
        ))
    }

    private func beginScanningIfReady() {
        guard isStarted, let central = centralManager, central.state == .poweredOn else { return }
        if !central.isScanning {
            central.scanForPeripherals(
                withServices: [serviceUUID],
                options: [CBCentralManagerScanOptionAllowDuplicatesKey: false]
            )
            isScanning = true
        }
        publishStatus()
    }

    private func configurePeripheralServiceIfReady() {
        guard isStarted, let peripheral = peripheralManager, peripheral.state == .poweredOn else { return }
        if !serviceAdded {
            let characteristic = CBMutableCharacteristic(
                type: characteristicUUID,
                properties: [.read, .write, .writeWithoutResponse, .notify],
                value: nil,
                permissions: [.readable, .writeable]
            )
            let service = CBMutableService(type: serviceUUID, primary: true)
            service.characteristics = [characteristic]
            meshCharacteristic = characteristic
            peripheral.removeAllServices()
            peripheral.add(service)
        } else if !peripheral.isAdvertising {
            startAdvertisingPeripheral()
        }
        publishStatus()
    }

    private func startAdvertisingPeripheral() {
        guard isStarted, let peripheral = peripheralManager, peripheral.state == .poweredOn else { return }
        peripheral.startAdvertising([
            CBAdvertisementDataServiceUUIDsKey: [serviceUUID],
            CBAdvertisementDataLocalNameKey: localCallsign
        ])
    }

    private func enqueueNotification(data: Data, centrals: [CBCentral]?) {
        if pendingNotifications.count >= 32 {
            pendingNotifications.removeFirst()
        }
        pendingNotifications.append(QueuedNotification(data: data, centrals: centrals))
        flushNotificationQueue()
    }

    private func flushNotificationQueue() {
        guard let peripheral = peripheralManager,
              peripheral.state == .poweredOn,
              let characteristic = meshCharacteristic else {
            return
        }
        while let next = pendingNotifications.first {
            let sent = peripheral.updateValue(
                next.data,
                for: characteristic,
                onSubscribedCentrals: next.centrals
            )
            if sent {
                pendingNotifications.removeFirst()
            } else {
                // CoreBluetooth transmit buffer full; wait for peripheralManagerIsReady(toUpdateSubscribers:)
                break
            }
        }
    }

    // MARK: - CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            beginScanningIfReady()
        case .poweredOff, .resetting, .unauthorized, .unsupported, .unknown:
            isScanning = false
            readyCharacteristics.removeAll()
            discoveredPeripherals.removeAll()
            publishStatus()
        @unknown default:
            isScanning = false
            publishStatus()
        }
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber
    ) {
        guard isStarted else { return }
        let peerId = peripheral.identifier
        discoveredPeripherals[peerId] = peripheral
        peripheral.delegate = self
        if peripheral.state == .disconnected {
            central.connect(peripheral, options: nil)
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        guard isStarted else { return }
        peripheral.delegate = self
        peripheral.discoverServices([serviceUUID])
    }

    func centralManager(
        _ central: CBCentralManager,
        didFailToConnect peripheral: CBPeripheral,
        error: Error?
    ) {
        let peerId = peripheral.identifier
        readyCharacteristics.removeValue(forKey: peerId)
        discoveredPeripherals.removeValue(forKey: peerId)
        publishStatus()
    }

    func centralManager(
        _ central: CBCentralManager,
        didDisconnectPeripheral peripheral: CBPeripheral,
        error: Error?
    ) {
        let peerId = peripheral.identifier
        readyCharacteristics.removeValue(forKey: peerId)
        discoveredPeripherals.removeValue(forKey: peerId)
        publishStatus()
        if isStarted && central.state == .poweredOn {
            central.stopScan()
            isScanning = false
            beginScanningIfReady()
        }
    }

    // MARK: - CBPeripheralDelegate

    func peripheral(_ peripheral: CBPeripheral, didDiscoverServices error: Error?) {
        guard error == nil, let services = peripheral.services else { return }
        for service in services where service.uuid == serviceUUID {
            peripheral.discoverCharacteristics([characteristicUUID], for: service)
        }
    }

    func peripheral(
        _ peripheral: CBPeripheral,
        didDiscoverCharacteristicsFor service: CBService,
        error: Error?
    ) {
        guard error == nil, let characteristics = service.characteristics else { return }
        for characteristic in characteristics where characteristic.uuid == characteristicUUID {
            readyCharacteristics[peripheral.identifier] = (peripheral, characteristic)
            if characteristic.properties.contains(.notify) {
                peripheral.setNotifyValue(true, for: characteristic)
            }
            if characteristic.properties.contains(.read) {
                peripheral.readValue(for: characteristic)
            }
            publishStatus()
        }
    }

    func peripheral(
        _ peripheral: CBPeripheral,
        didUpdateValueFor characteristic: CBCharacteristic,
        error: Error?
    ) {
        guard error == nil,
              characteristic.uuid == characteristicUUID,
              let data = characteristic.value,
              !data.isEmpty else {
            return
        }
        onEvent(.rawDataReceived(data))
    }

    // MARK: - CBPeripheralManagerDelegate

    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        switch peripheral.state {
        case .poweredOn:
            configurePeripheralServiceIfReady()
        case .poweredOff, .resetting, .unauthorized, .unsupported, .unknown:
            isAdvertising = false
            serviceAdded = false
            subscribedCentrals.removeAll()
            pendingNotifications.removeAll()
            publishStatus()
        @unknown default:
            isAdvertising = false
            publishStatus()
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        guard error == nil else {
            onEvent(.meshNote("BLE service setup failed: \(error?.localizedDescription ?? "unknown error")"))
            publishStatus()
            return
        }
        serviceAdded = true
        startAdvertisingPeripheral()
        publishStatus()
    }

    func peripheralManagerDidStartAdvertising(_ peripheral: CBPeripheralManager, error: Error?) {
        if let error {
            isAdvertising = false
            onEvent(.meshNote("BLE advertise error: \(error.localizedDescription)"))
        } else {
            isAdvertising = true
        }
        publishStatus()
    }

    func peripheralManager(
        _ peripheral: CBPeripheralManager,
        central: CBCentral,
        didSubscribeTo characteristic: CBCharacteristic
    ) {
        guard characteristic.uuid == characteristicUUID else { return }
        subscribedCentrals[central.identifier] = central
        publishStatus()
        if !latestReadPayload.isEmpty {
            enqueueNotification(data: latestReadPayload, centrals: [central])
        }
    }

    func peripheralManager(
        _ peripheral: CBPeripheralManager,
        central: CBCentral,
        didUnsubscribeFrom characteristic: CBCharacteristic
    ) {
        subscribedCentrals.removeValue(forKey: central.identifier)
        publishStatus()
    }

    func peripheralManagerIsReady(toUpdateSubscribers peripheral: CBPeripheralManager) {
        flushNotificationQueue()
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveRead request: CBATTRequest) {
        guard request.characteristic.uuid == characteristicUUID else {
            peripheral.respond(to: request, withResult: .attributeNotFound)
            return
        }
        let payload = latestReadPayload
        if request.offset > payload.count {
            peripheral.respond(to: request, withResult: .invalidOffset)
            return
        }
        request.value = payload.subdata(in: request.offset..<payload.count)
        peripheral.respond(to: request, withResult: .success)
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        guard let first = requests.first else { return }
        for request in requests {
            guard request.characteristic.uuid == characteristicUUID else {
                peripheral.respond(to: first, withResult: .writeNotPermitted)
                return
            }
        }
        let hasFragmentedOffsets = requests.contains(where: { $0.offset > 0 })
        if hasFragmentedOffsets {
            var assembled = Data()
            for request in requests.sorted(by: { $0.offset < $1.offset }) {
                guard let chunk = request.value, !chunk.isEmpty else { continue }
                if request.offset <= assembled.count {
                    let end = request.offset + chunk.count
                    if end > assembled.count {
                        assembled.append(Data(count: end - assembled.count))
                    }
                    assembled.replaceSubrange(request.offset..<end, with: chunk)
                }
            }
            if !assembled.isEmpty {
                if BleMeshPacket.decode(assembled) != nil {
                    latestReadPayload = assembled
                }
                onEvent(.rawDataReceived(assembled))
            }
        } else {
            for request in requests {
                if let data = request.value, !data.isEmpty {
                    if BleMeshPacket.decode(data) != nil {
                        latestReadPayload = data
                    }
                    onEvent(.rawDataReceived(data))
                }
            }
        }
        peripheral.respond(to: first, withResult: .success)
    }
}
#endif

#if DEBUG && targetEnvironment(simulator) && canImport(Network) && canImport(CoreBluetooth)
/// Dev-only local TCP loopback bridge for Xcode iOS Simulator (`127.0.0.1:41901`).
/// Pipes the exact cross-platform BLE JSON wire packets between iOS Simulator and Android Emulator
/// when `scripts/dev-mesh-relay.mjs` is running on the host Mac. Never compiled for Release or physical devices.
private final class SimulatorDevMeshBridge: @unchecked Sendable {
    private let queue = DispatchQueue(label: "com.crisisconnection.ble.simbridge", qos: .userInitiated)
    private let localCallsign: String
    private let onEvent: @Sendable (BleDriverEvent) -> Void

    private var connection: NWConnection?
    private var isStarted: Bool = false
    private var isConnected: Bool = false
    private var receiveBuffer = Data()
    private var reconnectWorkItem: DispatchWorkItem?

    init(localCallsign: String, onEvent: @escaping @Sendable (BleDriverEvent) -> Void) {
        self.localCallsign = localCallsign
        self.onEvent = onEvent
    }

    func start() {
        queue.async { [weak self] in
            guard let self, !self.isStarted else { return }
            self.isStarted = true
            self.connect()
        }
    }

    func stop() {
        queue.async { [weak self] in
            guard let self else { return }
            self.isStarted = false
            self.isConnected = false
            self.reconnectWorkItem?.cancel()
            self.reconnectWorkItem = nil
            self.connection?.cancel()
            self.connection = nil
            self.receiveBuffer.removeAll()
        }
    }

    func sendPayload(_ data: Data) {
        queue.async { [weak self] in
            guard let self, self.isStarted, self.isConnected, let conn = self.connection, !data.isEmpty else {
                return
            }
            var framed = data
            framed.append(0x0A) // '\n'
            conn.send(content: framed, completion: .contentProcessed { _ in })
        }
    }

    private func connect() {
        guard isStarted else { return }
        reconnectWorkItem?.cancel()
        reconnectWorkItem = nil
        connection?.cancel()
        receiveBuffer.removeAll()

        let conn = NWConnection(host: "127.0.0.1", port: 41901, using: .tcp)
        connection = conn
        conn.stateUpdateHandler = { [weak self] state in
            guard let self, self.connection === conn else { return }
            switch state {
            case .ready:
                self.isConnected = true
                self.sendHello(on: conn)
                self.onEvent(.statusChanged(
                    status: "BLE sim bridge · \(self.localCallsign)",
                    isActive: true,
                    isScanning: true,
                    isAdvertising: true,
                    peerCount: 0
                ))
                self.receiveNext(on: conn)
            case .failed, .waiting:
                self.handleDisconnect()
            case .cancelled:
                self.isConnected = false
            default:
                break
            }
        }
        conn.start(queue: queue)
    }

    private func sendHello(on conn: NWConnection) {
        let escaped = localCallsign.replacingOccurrences(of: "\"", with: "")
        let hello = "{\"type\":\"hello\",\"callsign\":\"\(escaped)\"}\n"
        conn.send(content: Data(hello.utf8), completion: .contentProcessed { _ in })
    }

    private func receiveNext(on conn: NWConnection) {
        conn.receive(minimumIncompleteLength: 1, maximumLength: 4096) { [weak self] data, _, isComplete, error in
            guard let self, self.connection === conn else { return }
            if let data, !data.isEmpty {
                self.receiveBuffer.append(data)
                if self.receiveBuffer.count > 16_384 {
                    self.receiveBuffer.removeAll()
                } else {
                    self.drainBuffer()
                }
            }
            if isComplete || error != nil {
                self.handleDisconnect()
                return
            }
            if self.isStarted, self.connection === conn {
                self.receiveNext(on: conn)
            }
        }
    }

    private func drainBuffer() {
        while let newlineIdx = receiveBuffer.firstIndex(of: 0x0A) {
            let lineData = receiveBuffer.subdata(in: receiveBuffer.startIndex..<newlineIdx)
            receiveBuffer.removeSubrange(receiveBuffer.startIndex...newlineIdx)
            guard !lineData.isEmpty else { continue }

            if let obj = try? JSONSerialization.jsonObject(with: lineData) as? [String: Any],
               let msgType = obj["type"] as? String,
               msgType == "peers",
               let peers = obj["peers"] as? [String] {
                let others = peers.filter { $0 != localCallsign }
                let count = others.count
                let status = count > 0
                    ? "BLE sim mesh · \(count) \(count == 1 ? "peer" : "peers")"
                    : "BLE sim bridge · \(localCallsign)"
                onEvent(.statusChanged(
                    status: status,
                    isActive: true,
                    isScanning: true,
                    isAdvertising: true,
                    peerCount: count
                ))
                continue
            }

            onEvent(.rawDataReceived(lineData))
        }
    }

    private func handleDisconnect() {
        isConnected = false
        connection?.cancel()
        connection = nil
        onEvent(.statusChanged(
            status: "BLE unavailable (Simulator)",
            isActive: false,
            isScanning: false,
            isAdvertising: false,
            peerCount: 0
        ))
        guard isStarted else { return }
        reconnectWorkItem?.cancel()
        let work = DispatchWorkItem { [weak self] in
            self?.connect()
        }
        reconnectWorkItem = work
        queue.asyncAfter(deadline: .now() + 2.0, execute: work)
    }
}
#endif

// MARK: - Observable MainActor BLE Mesh Manager

/// Always-on CoreBluetooth dual-role (Central + Peripheral) BLE Mesh manager for iOS and macOS.
/// Gracefully reports Simulator, missing `NSBluetoothAlwaysUsageDescription`, or Bluetooth-off states
/// without crashing.
@MainActor
public final class BleMeshManager: ObservableObject {
    @Published public private(set) var bleStatus: String = "BLE idle"
    @Published public private(set) var isActive: Bool = false
    @Published public private(set) var isScanning: Bool = false
    @Published public private(set) var isAdvertising: Bool = false
    @Published public private(set) var peerCount: Int = 0
    @Published public private(set) var lastMeshEvent: String?

    public let localCallsign: String
    public var onPacketReceived: ((BleMeshPacket) -> Void)?
    public var onTextPacketReceived: ((BleMeshTextPacket) -> Void)?

    private var seenCache = BleSeenMessageCache(capacity: BleMeshSpec.maxSeenMessages)
    private var started: Bool = false

    #if canImport(CoreBluetooth)
    private var radioDriver: CoreBluetoothMeshDriver?
    #endif
    #if DEBUG && targetEnvironment(simulator) && canImport(Network) && canImport(CoreBluetooth)
    private var simulatorBridge: SimulatorDevMeshBridge?
    #endif

    public init(localCallsign: String = BleMeshPacket.generateCallsign()) {
        self.localCallsign = localCallsign
    }

    /// Verifies Info.plist privacy string before creating CoreBluetooth managers so host apps
    /// missing `NSBluetoothAlwaysUsageDescription` never suffer a TCC crash.
    private static func hasBluetoothUsageDescription() -> Bool {
        guard let raw = Bundle.main.object(forInfoDictionaryKey: "NSBluetoothAlwaysUsageDescription") as? String else {
            return false
        }
        return !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
    }

    public func start(initialCamps: [AidCampRecord] = []) {
        #if targetEnvironment(simulator)
        _ = initialCamps
        started = true
        isActive = false
        isScanning = false
        isAdvertising = false
        peerCount = 0
        bleStatus = "BLE unavailable (Simulator)"
        #if DEBUG && canImport(Network) && canImport(CoreBluetooth)
        if simulatorBridge == nil {
            let bridge = SimulatorDevMeshBridge(localCallsign: localCallsign) { [weak self] event in
                Task { @MainActor [weak self] in
                    self?.handleDriverEvent(event)
                }
            }
            simulatorBridge = bridge
            bridge.start()
        }
        #endif
        return
        #elseif canImport(CoreBluetooth)
        guard Self.hasBluetoothUsageDescription() else {
            started = true
            isActive = false
            isScanning = false
            isAdvertising = false
            peerCount = 0
            bleStatus = "BLE unauthorized: add NSBluetoothAlwaysUsageDescription"
            return
        }

        let initialPayload: Data? = initialCamps.first.flatMap { camp in
            let packet = BleMeshPacket.fromCamp(
                camp,
                senderCallsign: localCallsign,
                hopsRemaining: 0
            )
            guard let encoded = packet.encode() else { return nil }
            seenCache.markIfNew(packet.m)
            return encoded
        }

        if started, let existing = radioDriver {
            if let initialPayload {
                existing.updateReadPayload(initialPayload)
            }
            return
        }

        started = true
        bleStatus = "BLE starting..."
        let driver = CoreBluetoothMeshDriver(localCallsign: localCallsign) { [weak self] event in
            Task { @MainActor [weak self] in
                self?.handleDriverEvent(event)
            }
        }
        radioDriver = driver
        driver.start(initialPayload: initialPayload)
        #else
        _ = initialCamps
        started = true
        isActive = false
        isScanning = false
        isAdvertising = false
        peerCount = 0
        bleStatus = "BLE unavailable on this platform"
        #endif
    }

    public func stop() {
        started = false
        #if canImport(CoreBluetooth)
        radioDriver?.stop()
        radioDriver = nil
        #endif
        #if DEBUG && targetEnvironment(simulator) && canImport(Network) && canImport(CoreBluetooth)
        simulatorBridge?.stop()
        simulatorBridge = nil
        #endif
        isActive = false
        isScanning = false
        isAdvertising = false
        peerCount = 0
        bleStatus = "BLE mesh stopped"
    }

    /// Updates the GATT Read cache with the latest camp state without triggering a broadcast burst.
    /// Marks the generated message ID as seen so peers reading this cache cannot echo it back.
    @discardableResult
    public func updateReadCache(for camp: AidCampRecord, hopsRemaining: Int = 0) -> BleMeshPacket? {
        let packet = BleMeshPacket.fromCamp(
            camp,
            senderCallsign: localCallsign,
            hopsRemaining: hopsRemaining
        )
        guard let data = packet.encode() else { return nil }
        seenCache.markIfNew(packet.m)
        #if canImport(CoreBluetooth)
        radioDriver?.updateReadPayload(data)
        #endif
        return packet
    }

    /// Creates, deduplicates, and broadcasts a local camp update over BLE mesh (both online and offline).
    @discardableResult
    public func broadcastCamp(_ camp: AidCampRecord, isUndo: Bool = false) -> BleMeshPacket? {
        let packet = BleMeshPacket.fromCamp(
            camp,
            senderCallsign: localCallsign,
            hopsRemaining: BleMeshSpec.defaultHops,
            isUndo: isUndo
        )
        guard let data = packet.encode() else { return nil }
        seenCache.markIfNew(packet.m)

        #if canImport(CoreBluetooth)
        radioDriver?.sendPayload(data)
        #endif
        #if DEBUG && targetEnvironment(simulator) && canImport(Network) && canImport(CoreBluetooth)
        simulatorBridge?.sendPayload(data)
        #endif
        lastMeshEvent = "Sent \(camp.code) v\(camp.version) over BLE"
        return packet
    }

    /// Rebroadcasts an already-accepted multi-hop relay packet (`h - 1`, same `m`).
    public func relayPacket(_ packet: BleMeshPacket) {
        guard let data = packet.encode() else { return }
        seenCache.markIfNew(packet.m)

        #if canImport(CoreBluetooth)
        radioDriver?.sendPayload(data)
        #endif
        #if DEBUG && targetEnvironment(simulator) && canImport(Network) && canImport(CoreBluetooth)
        simulatorBridge?.sendPayload(data)
        #endif
        lastMeshEvent = "Relayed \(packet.id) from \(packet.s) (h=\(packet.h))"
    }

    /// Broadcasts a compact nearby BLE mesh text message (or BLE-relayed Base Camp broadcast).
    @discardableResult
    public func broadcastTextMessage(
        _ text: String,
        severity: String = "INFO",
        isBroadcast: Bool = false,
        senderOverride: String? = nil,
        messageId: String = BleMeshPacket.generateMessageId(),
        hopsRemaining: Int = BleMeshSpec.defaultHops,
        timestampMs: Int64 = BleMeshPacket.nowEpochMs()
    ) -> BleMeshTextPacket? {
        let cleaned = String(text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(BleMeshSpec.maxTextChars))
        guard !cleaned.isEmpty else { return nil }
        let sender = senderOverride.flatMap { $0.isEmpty ? nil : String($0.prefix(12)) } ?? localCallsign
        let trimmedId = messageId.trimmingCharacters(in: .whitespacesAndNewlines)
        let safeMsgId = String((trimmedId.isEmpty ? BleMeshPacket.generateMessageId() : trimmedId).prefix(16))
        let packet = BleMeshTextPacket(
            v: BleMeshSpec.protocolVersion,
            k: "msg",
            m: safeMsgId,
            s: sender,
            txt: cleaned,
            sev: severity,
            bc: isBroadcast ? 1 : 0,
            t: max(1, timestampMs),
            h: max(0, min(BleMeshSpec.defaultHops, hopsRemaining))
        )
        guard let data = packet.encode() else { return nil }
        seenCache.markIfNew(packet.m)

        #if canImport(CoreBluetooth)
        radioDriver?.sendPayload(data)
        #endif
        #if DEBUG && targetEnvironment(simulator) && canImport(Network) && canImport(CoreBluetooth)
        simulatorBridge?.sendPayload(data)
        #endif
        let tag = isBroadcast ? "Relayed Base Camp" : "Sent mesh msg"
        lastMeshEvent = "\(tag): \(String(cleaned.prefix(36)))"
        return packet
    }

    /// Rebroadcasts an already-accepted multi-hop text/broadcast relay packet (`h - 1`, same `m`).
    public func relayTextPacket(_ packet: BleMeshTextPacket) {
        guard let data = packet.encode() else { return }
        seenCache.markIfNew(packet.m)

        #if canImport(CoreBluetooth)
        radioDriver?.sendPayload(data)
        #endif
        #if DEBUG && targetEnvironment(simulator) && canImport(Network) && canImport(CoreBluetooth)
        simulatorBridge?.sendPayload(data)
        #endif
        lastMeshEvent = "Relayed msg from \(packet.s) (h=\(packet.h))"
    }

    /// Decodes, rejects self-originated echoes, deduplicates (`m` seen cache),
    /// and forwards valid incoming BLE payloads to `onTextPacketReceived` or `onPacketReceived`.
    @discardableResult
    public func handleIncomingRawData(_ data: Data) -> BleMeshPacket? {
        if let textPacket = BleMeshTextPacket.decode(data) {
            guard textPacket.s != localCallsign else { return nil }
            guard seenCache.markIfNew(textPacket.m) else { return nil }

            let tag = textPacket.isBroadcast ? "Base Camp BLE" : "BLE msg"
            lastMeshEvent = "\(tag) from \(textPacket.s): \(String(textPacket.txt.prefix(36)))"
            onTextPacketReceived?(textPacket)
            return nil
        }

        guard let packet = BleMeshPacket.decode(data) else { return nil }
        guard packet.s != localCallsign else { return nil }
        guard seenCache.markIfNew(packet.m) else { return nil }

        lastMeshEvent = "BLE from \(packet.s): \(packet.id) v\(packet.ver)"
        onPacketReceived?(packet)
        return packet
    }

    #if canImport(CoreBluetooth)
    private func handleDriverEvent(_ event: BleDriverEvent) {
        switch event {
        case .statusChanged(let status, let active, let scanning, let advertising, let peers):
            bleStatus = status
            isActive = active
            isScanning = scanning
            isAdvertising = advertising
            peerCount = peers
        case .rawDataReceived(let data):
            _ = handleIncomingRawData(data)
        case .meshNote(let note):
            lastMeshEvent = note
        }
    }
    #endif
}
