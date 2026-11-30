import CoreBluetooth
import Foundation
import Network

// Crisis Connection — Localhost macOS Native CoreBluetooth BLE Mesh Bridge
//
// Runs real dual-role Bluetooth Low Energy (Peripheral GATT Server + Central auto-scanner)
// using the exact cross-platform Crisis Connection wire protocol:
//   Service UUID:        7C1D0001-4B52-4953-4953-434F4E4E4543
//   Characteristic UUID: 7C1D0002-4B52-4953-4953-434F4E4E4543
//   Payload:             Compact UTF-8 JSON (<= 180 bytes)
//
// Exposes a strictly loopback WebSocket server on ws://127.0.0.1:41902 so the local
// web app (http://localhost:5173) gets automatic, zero-picker BLE peer discovery and
// offline sync with nearby Android and iOS Crisis Connection handsets.

private let serviceUUIDString = "7C1D0001-4B52-4953-4953-434F4E4E4543"
private let characteristicUUIDString = "7C1D0002-4B52-4953-4953-434F4E4E4543"
private let maxBleBytes = 180

private struct QueuedNotification {
    let data: Data
    let centrals: [CBCentral]?
}

private struct PeerMetadata {
    let id: String
    var name: String
    var callsign: String
    let role: String
    let connectedAt: String
    var lastPacketAt: String?
    var packetsReceived: Int
    var packetsSent: Int
}

final class LocalBleMeshBridge: NSObject,
    CBCentralManagerDelegate,
    CBPeripheralManagerDelegate,
    CBPeripheralDelegate,
    @unchecked Sendable
{
    private let queue = DispatchQueue(label: "com.crisisconnection.local.ble.bridge", qos: .userInitiated)
    private let serviceUUID = CBUUID(string: serviceUUIDString)
    private let characteristicUUID = CBUUID(string: characteristicUUIDString)
    private let isoFormatter: ISO8601DateFormatter = {
        let f = ISO8601DateFormatter()
        f.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return f
    }()

    private let port: UInt16
    private let localCallsign: String

    private var listener: NWListener?
    private var wsClients: [ObjectIdentifier: NWConnection] = [:]

    private var centralManager: CBCentralManager?
    private var peripheralManager: CBPeripheralManager?
    private var meshCharacteristic: CBMutableCharacteristic?
    private var serviceAdded = false
    private var isScanning = false
    private var isAdvertising = false

    private var discoveredPeripherals: [UUID: CBPeripheral] = [:]
    private var readyCharacteristics: [UUID: (peripheral: CBPeripheral, characteristic: CBCharacteristic)] = [:]
    private var subscribedCentrals: [UUID: CBCentral] = [:]
    private var peerInfoById: [String: PeerMetadata] = [:]
    private var pendingNotifications: [QueuedNotification] = []
    private var latestReadPayload = Data()
    private var latestCampPayloads: [String: Data] = [:]
    private var lastEvent: String = "Starting macOS CoreBluetooth mesh..."

    init(port: UInt16, callsign: String) {
        self.port = port
        self.localCallsign = callsign
        super.init()
    }

    func start() {
        queue.async { [weak self] in
            guard let self else { return }
            self.startWebSocketServer()
            self.startBluetooth()
        }
    }

    func stop() {
        queue.async { [weak self] in
            guard let self else { return }
            self.listener?.cancel()
            self.listener = nil
            for client in self.wsClients.values {
                client.cancel()
            }
            self.wsClients.removeAll()
            if let central = self.centralManager {
                if central.isScanning { central.stopScan() }
                for p in self.discoveredPeripherals.values {
                    central.cancelPeripheralConnection(p)
                }
            }
            if let peripheral = self.peripheralManager {
                if peripheral.isAdvertising { peripheral.stopAdvertising() }
                peripheral.removeAllServices()
            }
            self.discoveredPeripherals.removeAll()
            self.readyCharacteristics.removeAll()
            self.subscribedCentrals.removeAll()
            self.peerInfoById.removeAll()
        }
    }

    // MARK: - Localhost WebSocket Server (127.0.0.1 only)

    private func startWebSocketServer() {
        let wsOptions = NWProtocolWebSocket.Options()
        wsOptions.autoReplyPing = true
        let params = NWParameters.tcp
        params.allowLocalEndpointReuse = true
        params.defaultProtocolStack.applicationProtocols.insert(wsOptions, at: 0)
        guard let nwPort = NWEndpoint.Port(rawValue: port) else {
            log("Invalid port \(port)")
            exit(1)
        }
        params.requiredLocalEndpoint = NWEndpoint.hostPort(host: .ipv4(.loopback), port: nwPort)

        do {
            let newListener = try NWListener(using: params)
            newListener.stateUpdateHandler = { [weak self] state in
                guard let self else { return }
                switch state {
                case .ready:
                    self.log("WebSocket bridge listening on ws://127.0.0.1:\(self.port) (callsign \(self.localCallsign))")
                case .failed(let error):
                    self.log("WebSocket listener failed: \(error.localizedDescription)")
                    exit(1)
                default:
                    break
                }
            }
            newListener.newConnectionHandler = { [weak self] connection in
                self?.acceptWebSocketClient(connection)
            }
            listener = newListener
            newListener.start(queue: queue)
        } catch {
            log("Failed to start WebSocket server on 127.0.0.1:\(port): \(error.localizedDescription)")
            exit(1)
        }
    }

    private func acceptWebSocketClient(_ connection: NWConnection) {
        let key = ObjectIdentifier(connection)
        wsClients[key] = connection

        connection.stateUpdateHandler = { [weak self] state in
            guard let self else { return }
            switch state {
            case .ready:
                self.log("Browser tab connected (tabs=\(self.wsClients.count))")
                self.sendStatus(to: connection)
                // Replay latest known BLE camp packets to newly opened browser tab
                for payload in self.latestCampPayloads.values {
                    if let text = String(data: payload, encoding: .utf8) {
                        self.sendJsonFrame(
                            [
                                "type": "packet",
                                "peerId": "native-cache",
                                "peerName": "BLE Cache",
                                "raw": text
                            ],
                            to: connection
                        )
                    }
                }
                self.receiveNextMessage(from: connection)
            case .failed, .cancelled:
                self.wsClients.removeValue(forKey: key)
                self.log("Browser tab disconnected (tabs=\(self.wsClients.count))")
            default:
                break
            }
        }
        connection.start(queue: queue)
    }

    private func receiveNextMessage(from connection: NWConnection) {
        connection.receiveMessage { [weak self] data, context, _, error in
            guard let self else { return }
            if let error {
                self.log("WebSocket receive error: \(error.localizedDescription)")
                connection.cancel()
                return
            }

            let isClose: Bool = {
                if let wsMeta = context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata {
                    return wsMeta.opcode == .close
                }
                return false
            }()

            if isClose {
                connection.cancel()
                return
            }

            if let data, !data.isEmpty {
                self.handleWebSocketMessage(data, from: connection)
            }

            if connection.state == .ready {
                self.receiveNextMessage(from: connection)
            }
        }
    }

    private func handleWebSocketMessage(_ data: Data, from sender: NWConnection) {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = obj["type"] as? String else {
            return
        }

        switch type {
        case "status_request":
            sendStatus(to: sender)

        case "send":
            guard let raw = obj["raw"] as? String,
                  let bytes = raw.data(using: .utf8),
                  !bytes.isEmpty,
                  bytes.count <= maxBleBytes else {
                return
            }
            cacheIfCampPacket(bytes)
            let sentCount = transmitOverBluetooth(bytes)
            let kind = describePacket(bytes)
            lastEvent = sentCount > 0
                ? "TX \(kind) over macOS BLE to \(sentCount) peer(s)"
                : "Cached \(kind) for next BLE peer"
            log(lastEvent)
            broadcastStatus()

        default:
            break
        }
    }

    private func sendJsonFrame(_ payload: [String: Any], to connection: NWConnection) {
        guard let data = try? JSONSerialization.data(withJSONObject: payload, options: []) else {
            return
        }
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "text", metadata: [metadata])
        connection.send(content: data, contentContext: context, isComplete: true, completion: .contentProcessed { _ in })
    }

    private func broadcastJsonFrame(_ payload: [String: Any]) {
        guard !wsClients.isEmpty else { return }
        guard let data = try? JSONSerialization.data(withJSONObject: payload, options: []) else {
            return
        }
        let metadata = NWProtocolWebSocket.Metadata(opcode: .text)
        let context = NWConnection.ContentContext(identifier: "text", metadata: [metadata])
        for client in wsClients.values where client.state == .ready {
            client.send(content: data, contentContext: context, isComplete: true, completion: .contentProcessed { _ in })
        }
    }

    // MARK: - CoreBluetooth Dual-Role Radio (Peripheral + Central)

    private func startBluetooth() {
        let centralOpts: [String: Any] = [CBCentralManagerOptionShowPowerAlertKey: false]
        let peripheralOpts: [String: Any] = [CBPeripheralManagerOptionShowPowerAlertKey: false]
        centralManager = CBCentralManager(delegate: self, queue: queue, options: centralOpts)
        peripheralManager = CBPeripheralManager(delegate: self, queue: queue, options: peripheralOpts)
        broadcastStatus()
    }

    private func radioStateLabel() -> String {
        let cState = centralManager?.state ?? .unknown
        let pState = peripheralManager?.state ?? .unknown
        if cState == .unauthorized || pState == .unauthorized || CBManager.authorization == .denied || CBManager.authorization == .restricted {
            return "unauthorized"
        }
        if cState == .unsupported && pState == .unsupported {
            return "unsupported"
        }
        if cState == .poweredOff || pState == .poweredOff {
            return "poweredOff"
        }
        if cState == .poweredOn || pState == .poweredOn {
            return "poweredOn"
        }
        return "starting"
    }

    private func currentStatusPayload() -> [String: Any] {
        let radio = radioStateLabel()
        let peersArray: [[String: Any]] = peerInfoById.values
            .sorted { $0.connectedAt < $1.connectedAt }
            .map { p in
                var dict: [String: Any] = [
                    "id": p.id,
                    "name": p.name,
                    "callsign": p.callsign,
                    "role": p.role,
                    "connectedAt": p.connectedAt,
                    "packetsReceived": p.packetsReceived,
                    "packetsSent": p.packetsSent
                ]
                if let last = p.lastPacketAt {
                    dict["lastPacketAt"] = last
                }
                return dict
            }
        return [
            "type": "status",
            "callsign": localCallsign,
            "radioState": radio,
            "isActive": radio == "poweredOn",
            "isScanning": isScanning,
            "isAdvertising": isAdvertising,
            "peers": peersArray,
            "lastEvent": lastEvent
        ]
    }

    private func sendStatus(to connection: NWConnection) {
        sendJsonFrame(currentStatusPayload(), to: connection)
    }

    private func broadcastStatus() {
        broadcastJsonFrame(currentStatusPayload())
    }

    private func beginScanningIfReady() {
        guard let central = centralManager, central.state == .poweredOn else { return }
        if !central.isScanning {
            central.scanForPeripherals(
                withServices: [serviceUUID],
                options: [CBCentralManagerScanOptionAllowDuplicatesKey: false]
            )
            isScanning = true
            lastEvent = "BLE scanning & advertising (\(localCallsign))"
            log("CoreBluetooth Central scanning for \(serviceUUIDString)")
        }
        broadcastStatus()
    }

    private func configurePeripheralServiceIfReady() {
        guard let peripheral = peripheralManager, peripheral.state == .poweredOn else { return }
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
        broadcastStatus()
    }

    private func startAdvertisingPeripheral() {
        guard let peripheral = peripheralManager, peripheral.state == .poweredOn else { return }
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
                break
            }
        }
    }

    private func transmitOverBluetooth(_ data: Data) -> Int {
        latestReadPayload = data
        var targets = 0

        // 1. Peripheral role: notify all subscribed Centrals (Android / iOS scanners)
        if !subscribedCentrals.isEmpty {
            enqueueNotification(data: data, centrals: nil)
            for id in subscribedCentrals.keys {
                let key = id.uuidString
                if var meta = peerInfoById[key] {
                    meta.packetsSent += 1
                    peerInfoById[key] = meta
                }
            }
            targets += subscribedCentrals.count
        }

        // 2. Central role: write to all connected Peripherals (Android / iOS GATT servers)
        for (id, entry) in readyCharacteristics {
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
            let key = id.uuidString
            if var meta = peerInfoById[key] {
                meta.packetsSent += 1
                peerInfoById[key] = meta
            }
            targets += 1
        }
        return targets
    }

    private func cacheIfCampPacket(_ data: Data) {
        latestReadPayload = data
        if let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           obj["k"] == nil,
           let campId = obj["id"] as? String,
           !campId.isEmpty {
            latestCampPayloads[campId] = data
        }
    }

    private func describePacket(_ data: Data) -> String {
        guard let obj = try? JSONSerialization.jsonObject(with: data) as? [String: Any] else {
            return "\(data.count)B"
        }
        if (obj["k"] as? String) == "msg" {
            let isBc = (obj["bc"] as? Int) == 1
            return isBc ? "Base Camp broadcast" : "mesh msg"
        }
        if let campId = obj["id"] as? String {
            let beds = obj["b"] as? Int ?? 0
            let st = obj["st"] as? String ?? "?"
            return "\(campId) (\(st), \(beds) beds)"
        }
        return "\(data.count)B"
    }

    private func handleIncomingBleBytes(_ data: Data, peerId: String, fallbackName: String) {
        guard let raw = String(data: data, encoding: .utf8)?
            .trimmingCharacters(in: CharacterSet.whitespacesAndNewlines.union(CharacterSet(charactersIn: "\0"))),
            !raw.isEmpty,
            let cleanData = raw.data(using: .utf8) else {
            return
        }

        cacheIfCampPacket(cleanData)

        let nowIso = isoFormatter.string(from: Date())
        let senderCallsign: String? = {
            guard let obj = try? JSONSerialization.jsonObject(with: cleanData) as? [String: Any] else {
                return nil
            }
            return obj["s"] as? String
        }()

        if var meta = peerInfoById[peerId] {
            if let s = senderCallsign, !s.isEmpty {
                meta.callsign = s
            }
            meta.lastPacketAt = nowIso
            meta.packetsReceived += 1
            peerInfoById[peerId] = meta
        }

        let peerName = peerInfoById[peerId]?.callsign ?? senderCallsign ?? fallbackName
        lastEvent = "RX \(describePacket(cleanData)) from \(peerName)"
        log(lastEvent)

        broadcastJsonFrame([
            "type": "packet",
            "peerId": peerId,
            "peerName": peerName,
            "raw": raw
        ])
        broadcastStatus()
    }

    // MARK: - CBCentralManagerDelegate

    func centralManagerDidUpdateState(_ central: CBCentralManager) {
        switch central.state {
        case .poweredOn:
            beginScanningIfReady()
        case .poweredOff:
            isScanning = false
            readyCharacteristics.removeAll()
            discoveredPeripherals.removeAll()
            peerInfoById = peerInfoById.filter { $0.value.role == "central_subscriber" }
            lastEvent = "Mac Bluetooth is turned off"
            log(lastEvent)
            broadcastStatus()
        case .unauthorized:
            isScanning = false
            lastEvent = "macOS Bluetooth permission required for terminal/bridge"
            log(lastEvent)
            broadcastStatus()
        case .unsupported:
            isScanning = false
            lastEvent = "Bluetooth LE hardware unavailable on this machine"
            log(lastEvent)
            broadcastStatus()
        default:
            isScanning = false
            broadcastStatus()
        }
    }

    func centralManager(
        _ central: CBCentralManager,
        didDiscover peripheral: CBPeripheral,
        advertisementData: [String: Any],
        rssi RSSI: NSNumber
    ) {
        let peerId = peripheral.identifier
        let advName = (advertisementData[CBAdvertisementDataLocalNameKey] as? String)
            ?? peripheral.name
            ?? "BLE-\(peerId.uuidString.prefix(6))"
        discoveredPeripherals[peerId] = peripheral
        peripheral.delegate = self
        if peripheral.state == .disconnected {
            log("Discovered Crisis Connection BLE peer \(advName) (RSSI \(RSSI)); connecting...")
            central.connect(peripheral, options: nil)
        }
    }

    func centralManager(_ central: CBCentralManager, didConnect peripheral: CBPeripheral) {
        peripheral.delegate = self
        peripheral.discoverServices([serviceUUID])
    }

    func centralManager(_ central: CBCentralManager, didFailToConnect peripheral: CBPeripheral, error: Error?) {
        let key = peripheral.identifier.uuidString
        readyCharacteristics.removeValue(forKey: peripheral.identifier)
        discoveredPeripherals.removeValue(forKey: peripheral.identifier)
        peerInfoById.removeValue(forKey: key)
        broadcastStatus()
    }

    func centralManager(_ central: CBCentralManager, didDisconnectPeripheral peripheral: CBPeripheral, error: Error?) {
        let key = peripheral.identifier.uuidString
        let oldName = peerInfoById[key]?.callsign ?? peripheral.name ?? key.prefix(6).description
        readyCharacteristics.removeValue(forKey: peripheral.identifier)
        discoveredPeripherals.removeValue(forKey: peripheral.identifier)
        peerInfoById.removeValue(forKey: key)
        lastEvent = "BLE peer disconnected (\(oldName)); scanning..."
        log(lastEvent)
        broadcastStatus()

        if central.state == .poweredOn {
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

    func peripheral(_ peripheral: CBPeripheral, didDiscoverCharacteristicsFor service: CBService, error: Error?) {
        guard error == nil, let characteristics = service.characteristics else { return }
        for ch in characteristics where ch.uuid == characteristicUUID {
            readyCharacteristics[peripheral.identifier] = (peripheral, ch)
            let key = peripheral.identifier.uuidString
            let label = peripheral.name?.trimmingCharacters(in: .whitespacesAndNewlines)
            let cleanName = (label?.isEmpty == false ? label! : "BLE-\(key.prefix(6))")
            peerInfoById[key] = PeerMetadata(
                id: key,
                name: cleanName,
                callsign: cleanName,
                role: "peripheral_phone",
                connectedAt: isoFormatter.string(from: Date()),
                lastPacketAt: nil,
                packetsReceived: 0,
                packetsSent: 0
            )
            if ch.properties.contains(.notify) {
                peripheral.setNotifyValue(true, for: ch)
            }
            if ch.properties.contains(.read) {
                peripheral.readValue(for: ch)
            }
            lastEvent = "Connected to BLE peer \(cleanName)"
            log(lastEvent)
            broadcastStatus()

            // Replay any cached camp packets to the newly connected phone
            for payload in latestCampPayloads.values {
                let writeType: CBCharacteristicWriteType = ch.properties.contains(.write) ? .withResponse : .withoutResponse
                peripheral.writeValue(payload, for: ch, type: writeType)
            }
        }
    }

    func peripheral(_ peripheral: CBPeripheral, didUpdateValueFor characteristic: CBCharacteristic, error: Error?) {
        guard error == nil,
              characteristic.uuid == characteristicUUID,
              let data = characteristic.value,
              !data.isEmpty else {
            return
        }
        let key = peripheral.identifier.uuidString
        let fallback = peripheral.name ?? "BLE-\(key.prefix(6))"
        handleIncomingBleBytes(data, peerId: key, fallbackName: fallback)
    }

    // MARK: - CBPeripheralManagerDelegate

    func peripheralManagerDidUpdateState(_ peripheral: CBPeripheralManager) {
        switch peripheral.state {
        case .poweredOn:
            configurePeripheralServiceIfReady()
        case .poweredOff, .resetting, .unauthorized, .unsupported, .unknown:
            isAdvertising = false
            subscribedCentrals.removeAll()
            peerInfoById = peerInfoById.filter { $0.value.role != "central_subscriber" }
            broadcastStatus()
        @unknown default:
            isAdvertising = false
            broadcastStatus()
        }
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didAdd service: CBService, error: Error?) {
        if let error {
            log("Failed to add GATT service: \(error.localizedDescription)")
            return
        }
        serviceAdded = true
        startAdvertisingPeripheral()
    }

    func peripheralManagerDidStartAdvertising(_ peripheral: CBPeripheralManager, error: Error?) {
        if let error {
            isAdvertising = false
            log("Failed to advertise BLE service: \(error.localizedDescription)")
        } else {
            isAdvertising = true
            lastEvent = "BLE scanning & advertising (\(localCallsign))"
            log("CoreBluetooth Peripheral advertising \(serviceUUIDString) as \(localCallsign)")
        }
        broadcastStatus()
    }

    func peripheralManager(
        _ peripheral: CBPeripheralManager,
        central: CBCentral,
        didSubscribeTo characteristic: CBCharacteristic
    ) {
        guard characteristic.uuid == characteristicUUID else { return }
        subscribedCentrals[central.identifier] = central
        let key = central.identifier.uuidString
        if peerInfoById[key] == nil {
            let shortName = "PEER-\(key.prefix(4))"
            peerInfoById[key] = PeerMetadata(
                id: key,
                name: shortName,
                callsign: shortName,
                role: "central_subscriber",
                connectedAt: isoFormatter.string(from: Date()),
                lastPacketAt: nil,
                packetsReceived: 0,
                packetsSent: 0
            )
        }
        lastEvent = "Nearby phone subscribed to Mac BLE mesh"
        log(lastEvent)
        broadcastStatus()

        if !latestReadPayload.isEmpty {
            enqueueNotification(data: latestReadPayload, centrals: [central])
        }
        for payload in latestCampPayloads.values where payload != latestReadPayload {
            enqueueNotification(data: payload, centrals: [central])
        }
    }

    func peripheralManager(
        _ peripheral: CBPeripheralManager,
        central: CBCentral,
        didUnsubscribeFrom characteristic: CBCharacteristic
    ) {
        let key = central.identifier.uuidString
        subscribedCentrals.removeValue(forKey: central.identifier)
        if peerInfoById[key]?.role == "central_subscriber" {
            peerInfoById.removeValue(forKey: key)
        }
        broadcastStatus()
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveRead request: CBATTRequest) {
        guard request.characteristic.uuid == characteristicUUID else {
            peripheral.respond(to: request, withResult: .attributeNotFound)
            return
        }
        if request.offset > latestReadPayload.count {
            peripheral.respond(to: request, withResult: .invalidOffset)
            return
        }
        request.value = latestReadPayload.subdata(in: request.offset..<latestReadPayload.count)
        peripheral.respond(to: request, withResult: .success)
    }

    func peripheralManager(_ peripheral: CBPeripheralManager, didReceiveWrite requests: [CBATTRequest]) {
        for req in requests {
            guard req.characteristic.uuid == characteristicUUID else {
                peripheral.respond(to: req, withResult: .attributeNotFound)
                continue
            }
            if let data = req.value, !data.isEmpty {
                let key = req.central.identifier.uuidString
                if peerInfoById[key] == nil {
                    let shortName = "PEER-\(key.prefix(4))"
                    peerInfoById[key] = PeerMetadata(
                        id: key,
                        name: shortName,
                        callsign: shortName,
                        role: "central_subscriber",
                        connectedAt: isoFormatter.string(from: Date()),
                        lastPacketAt: nil,
                        packetsReceived: 0,
                        packetsSent: 0
                    )
                }
                handleIncomingBleBytes(data, peerId: key, fallbackName: "PEER-\(key.prefix(4))")
            }
            peripheral.respond(to: req, withResult: .success)
        }
    }

    func peripheralManagerIsReady(toUpdateSubscribers peripheral: CBPeripheralManager) {
        flushNotificationQueue()
    }

    private func log(_ msg: String) {
        let line = "[local-ble-bridge] \(msg)\n"
        if let d = line.data(using: .utf8) {
            FileHandle.standardOutput.write(d)
        }
    }
}

// MARK: - Entrypoint

let portEnv = ProcessInfo.processInfo.environment["LOCAL_BLE_BRIDGE_PORT"]
let port = portEnv.flatMap { UInt16($0) } ?? 41902
let suffix = String(format: "%04X", UInt32.random(in: 0...0xFFFF))
let callsign = ProcessInfo.processInfo.environment["LOCAL_BLE_CALLSIGN"] ?? "MAC-\(suffix)"

let bridge = LocalBleMeshBridge(port: port, callsign: callsign)

signal(SIGINT, SIG_IGN)
signal(SIGTERM, SIG_IGN)
let sigIntSource = DispatchSource.makeSignalSource(signal: SIGINT, queue: .main)
sigIntSource.setEventHandler {
    bridge.stop()
    exit(0)
}
sigIntSource.resume()

let sigTermSource = DispatchSource.makeSignalSource(signal: SIGTERM, queue: .main)
sigTermSource.setEventHandler {
    bridge.stop()
    exit(0)
}
sigTermSource.resume()

bridge.start()
dispatchMain()
