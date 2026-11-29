package com.crisisconnection.android

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattServer
import android.bluetooth.BluetoothGattServerCallback
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.ArrayDeque
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject

enum class BleMeshStatus(val label: String) {
    IDLE("BLE idle"),
    PERMISSION_REQUIRED("Enable BLE"),
    BLUETOOTH_OFF("Bluetooth off"),
    UNAVAILABLE("BLE unavailable"),
    ACTIVE("BLE mesh active")
}

/**
 * Always-on Android Bluetooth LE Mesh transport implementing both:
 * - Peripheral role: BluetoothGattServer + BluetoothLeAdvertiser (reachable by iOS, Android, and Web Bluetooth)
 * - Central role: BluetoothLeScanner + BluetoothGatt clients (connects to nearby Android and iOS peers)
 *
 * Gracefully degrades on emulators, missing BLE hardware, disabled Bluetooth, or denied permissions.
 */
class BleMeshManager(
    context: Context,
    val callsign: String = BleMeshCodec.generateCallsign("AND")
) {
    companion object {
        val SERVICE_UUID: UUID = UUID.fromString(BleMeshSpec.SERVICE_UUID_STRING)
        val CHARACTERISTIC_UUID: UUID = UUID.fromString(BleMeshSpec.CHARACTERISTIC_UUID_STRING)
        val CCCD_UUID: UUID = UUID.fromString(BleMeshSpec.CCCD_UUID_STRING)

        private const val MAX_CLIENT_CONNECTIONS = 6
        private const val RECONNECT_BACKOFF_MS = 5_000L
        private const val DEFAULT_MTU = 23
        private const val TARGET_MTU = 247
        private const val EMU_BRIDGE_ADDRESS = "EMU-DEV-BRIDGE"
        private const val EMU_BRIDGE_PORT = 41901

        fun isAndroidEmulator(): Boolean {
            val fingerprint = Build.FINGERPRINT.orEmpty().lowercase()
            val model = Build.MODEL.orEmpty().lowercase()
            val hardware = Build.HARDWARE.orEmpty().lowercase()
            val product = Build.PRODUCT.orEmpty().lowercase()
            val manufacturer = Build.MANUFACTURER.orEmpty().lowercase()
            return fingerprint.startsWith("generic") ||
                fingerprint.contains("emulator") ||
                model.contains("emulator") ||
                model.contains("android sdk built for") ||
                hardware.contains("ranchu") ||
                hardware.contains("goldfish") ||
                product.contains("sdk_gphone") ||
                product.contains("emulator") ||
                manufacturer.contains("genymotion")
        }

        fun requiredPermissions(): Array<String> {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                arrayOf(
                    Manifest.permission.BLUETOOTH_SCAN,
                    Manifest.permission.BLUETOOTH_ADVERTISE,
                    Manifest.permission.BLUETOOTH_CONNECT
                )
            } else {
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }
    }

    private data class ClientPeer(
        val gatt: BluetoothGatt,
        @Volatile var characteristic: BluetoothGattCharacteristic? = null,
        @Volatile var mtu: Int = DEFAULT_MTU,
        val writeQueue: ArrayDeque<ByteArray> = ArrayDeque(),
        @Volatile var writeInFlight: Boolean = false
    )

    private val appContext = context.applicationContext
    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val deduplicator = BleMessageDeduplicator(BleMeshSpec.DEFAULT_DEDUPE_CAPACITY)

    private val _bleStatus = MutableStateFlow(BleMeshStatus.IDLE)
    val bleStatus: StateFlow<BleMeshStatus> = _bleStatus.asStateFlow()

    private val _peerCount = MutableStateFlow(0)
    val peerCount: StateFlow<Int> = _peerCount.asStateFlow()

    private val _lastMeshEvent = MutableStateFlow<String?>(null)
    val lastMeshEvent: StateFlow<String?> = _lastMeshEvent.asStateFlow()

    @Volatile
    private var onPacketReceived: ((BleMeshPacket, String?) -> Unit)? = null

    @Volatile
    private var onTextPacketReceived: ((BleMeshTextPacket, String?) -> Unit)? = null

    // Dev-only Android Emulator TCP bridge (strictly DEBUG + Emulator; connects to scripts/dev-mesh-relay.mjs on host Mac)
    private val emuBridgeRunning = AtomicBoolean(false)
    @Volatile
    private var emuBridgeConnected: Boolean = false
    @Volatile
    private var emuBridgePeerCount: Int = 0
    @Volatile
    private var emuSocket: Socket? = null
    @Volatile
    private var emuOut: OutputStream? = null
    private val emuWriteExecutor by lazy {
        Executors.newSingleThreadExecutor { r ->
            Thread(r, "crisis-emu-mesh-tx").apply { isDaemon = true }
        }
    }

    private fun isDevBridgeAllowed(): Boolean {
        val isDebuggable = (appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        return BuildConfig.DEBUG && isDebuggable && isAndroidEmulator()
    }

    @Volatile
    private var started = false

    @Volatile
    private var latestPayload: ByteArray = ByteArray(0)

    private var gattServer: BluetoothGattServer? = null
    private var meshCharacteristic: BluetoothGattCharacteristic? = null
    private var advertiser: BluetoothLeAdvertiser? = null
    private var scanner: BluetoothLeScanner? = null
    private var advertisingActive = false
    private var scanningActive = false
    private var receiverRegistered = false

    private val connectedServerDevices = ConcurrentHashMap<String, BluetoothDevice>()
    private val subscribedServerDevices = ConcurrentHashMap<String, BluetoothDevice>()
    private val preparedWrites = ConcurrentHashMap<String, BlePreparedWriteBuffer>()
    private val connectedClients = ConcurrentHashMap<String, ClientPeer>()
    private val lastConnectAttemptMs = ConcurrentHashMap<String, Long>()

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            when (state) {
                BluetoothAdapter.STATE_ON -> {
                    if (started) startRadioComponents()
                }
                BluetoothAdapter.STATE_TURNING_OFF,
                BluetoothAdapter.STATE_OFF -> {
                    teardownRadioComponents()
                    if (!emuBridgeConnected) {
                        _bleStatus.value = BleMeshStatus.BLUETOOTH_OFF
                    }
                }
            }
        }
    }

    fun setOnPacketReceived(listener: ((BleMeshPacket, String?) -> Unit)?) {
        onPacketReceived = listener
    }

    fun setOnTextPacketReceived(listener: ((BleMeshTextPacket, String?) -> Unit)?) {
        onTextPacketReceived = listener
    }

    fun isBleHardwareSupported(): Boolean {
        return appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE) &&
            bluetoothManager?.adapter != null
    }

    fun hasRequiredPermissions(): Boolean {
        return requiredPermissions().all { perm ->
            ContextCompat.checkSelfPermission(appContext, perm) == PackageManager.PERMISSION_GRANTED
        }
    }

    fun start() {
        started = true
        registerStateReceiverIfNeeded()
        startRadioComponents()
        if (isDevBridgeAllowed()) {
            startEmulatorDevBridge()
        }
    }

    fun refreshState() {
        if (started) {
            startRadioComponents()
        }
    }

    fun stop() {
        started = false
        stopEmulatorDevBridge()
        unregisterStateReceiverIfNeeded()
        teardownRadioComponents()
        _bleStatus.value = BleMeshStatus.IDLE
    }

    /**
     * Broadcasts a local camp change to all connected BLE peers (both subscribed Centrals
     * via GATT Notify and connected Peripherals via GATT Write).
     */
    fun broadcastCamp(
        camp: AidCampRecord,
        undoOverride: Boolean = false,
        hops: Int = BleMeshSpec.DEFAULT_HOPS,
        timestampMs: Long = camp.lastUpdatedMs.takeIf { it > 0L } ?: System.currentTimeMillis()
    ): BleMeshPacket {
        val packet = BleMeshCodec.fromCamp(
            camp = camp,
            callsign = callsign,
            timestampMs = timestampMs,
            hops = hops,
            undoOverride = undoOverride
        )
        deduplicator.markSeen(packet.m)
        val payload = runCatching { BleMeshCodec.encode(packet) }.getOrNull() ?: return packet
        latestPayload = payload
        sendPayloadToPeers(payload, excludeAddress = null)
        if (_bleStatus.value == BleMeshStatus.ACTIVE) {
            val action = if (undoOverride) "Undo" else BleMeshCodec.statusFromCode(packet.st) ?: packet.st
            _lastMeshEvent.value = "Broadcast ${camp.code} ($action, ${camp.availableBeds} beds)"
        }
        return packet
    }

    /**
     * Relays an already-decremented incoming packet preserving [BleMeshPacket.m].
     */
    fun relayPacket(packet: BleMeshPacket, excludeAddress: String? = null) {
        val payload = runCatching { BleMeshCodec.encode(packet) }.getOrNull() ?: return
        latestPayload = payload
        sendPayloadToPeers(payload, excludeAddress = excludeAddress)
    }

    /**
     * Broadcasts a compact nearby BLE mesh text message (or Base Camp broadcast relay)
     * to all connected BLE peers.
     */
    fun broadcastTextMessage(
        text: String,
        severity: String = "INFO",
        isBroadcast: Boolean = false,
        senderOverride: String? = null,
        msgId: String = BleMeshCodec.generateMsgId(),
        hops: Int = BleMeshSpec.DEFAULT_HOPS,
        timestampMs: Long = System.currentTimeMillis()
    ): BleMeshTextPacket? {
        val cleaned = text.trim().take(BleMeshSpec.MAX_TEXT_CHARS)
        if (cleaned.isEmpty()) return null
        val packet = BleMeshTextPacket(
            v = BleMeshSpec.PROTOCOL_VERSION,
            m = msgId.trim().ifBlank { BleMeshCodec.generateMsgId() }.take(16),
            s = senderOverride?.takeIf { it.isNotBlank() }?.take(12) ?: callsign,
            txt = cleaned,
            sev = BleMeshCodec.severityToCode(severity),
            bc = if (isBroadcast) 1 else 0,
            t = timestampMs.coerceAtLeast(1L),
            h = hops.coerceIn(0, BleMeshSpec.MAX_HOPS)
        )
        deduplicator.markSeen(packet.m)
        val payload = runCatching { BleMeshCodec.encodeText(packet) }.getOrNull() ?: return null
        latestPayload = payload
        sendPayloadToPeers(payload, excludeAddress = null)
        if (_bleStatus.value == BleMeshStatus.ACTIVE) {
            val tag = if (isBroadcast) "Relayed Base Camp" else "Sent mesh msg"
            _lastMeshEvent.value = "$tag: ${cleaned.take(36)}"
        }
        return packet
    }

    /**
     * Relays an already-decremented incoming text/broadcast packet preserving [BleMeshTextPacket.m].
     */
    fun relayTextPacket(packet: BleMeshTextPacket, excludeAddress: String? = null) {
        val payload = runCatching { BleMeshCodec.encodeText(packet) }.getOrNull() ?: return
        latestPayload = payload
        sendPayloadToPeers(payload, excludeAddress = excludeAddress)
    }

    private fun registerStateReceiverIfNeeded() {
        if (receiverRegistered) return
        runCatching {
            val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
            ContextCompat.registerReceiver(
                appContext,
                bluetoothStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            receiverRegistered = true
        }
    }

    private fun unregisterStateReceiverIfNeeded() {
        if (!receiverRegistered) return
        runCatching {
            appContext.unregisterReceiver(bluetoothStateReceiver)
        }
        receiverRegistered = false
    }

    @SuppressLint("MissingPermission")
    private fun startRadioComponents() {
        if (emuBridgeConnected) {
            _bleStatus.value = BleMeshStatus.ACTIVE
            return
        }
        if (!isBleHardwareSupported()) {
            _bleStatus.value = BleMeshStatus.UNAVAILABLE
            return
        }
        val adapter = bluetoothManager?.adapter
        if (adapter == null) {
            _bleStatus.value = BleMeshStatus.UNAVAILABLE
            return
        }
        if (!hasRequiredPermissions()) {
            _bleStatus.value = BleMeshStatus.PERMISSION_REQUIRED
            return
        }
        if (!adapter.isEnabled) {
            teardownRadioComponents()
            _bleStatus.value = BleMeshStatus.BLUETOOTH_OFF
            return
        }

        try {
            startGattServerIfNeeded()
            startAdvertisingIfNeeded(adapter)
            startScanningIfNeeded(adapter)
            _bleStatus.value = if (gattServer != null || scanningActive || advertisingActive) {
                BleMeshStatus.ACTIVE
            } else {
                BleMeshStatus.UNAVAILABLE
            }
        } catch (_: SecurityException) {
            _bleStatus.value = BleMeshStatus.PERMISSION_REQUIRED
        } catch (_: Throwable) {
            _bleStatus.value = BleMeshStatus.UNAVAILABLE
        }
    }

    @SuppressLint("MissingPermission")
    private fun teardownRadioComponents() {
        try {
            if (scanningActive) {
                scanner?.stopScan(scanCallback)
            }
        } catch (_: Throwable) {
        }
        scanningActive = false
        scanner = null

        try {
            if (advertisingActive) {
                advertiser?.stopAdvertising(advertiseCallback)
            }
        } catch (_: Throwable) {
        }
        advertisingActive = false
        advertiser = null

        val clientsSnapshot = connectedClients.values.toList()
        connectedClients.clear()
        clientsSnapshot.forEach { peer ->
            runCatching { peer.gatt.disconnect() }
            runCatching { peer.gatt.close() }
        }

        connectedServerDevices.clear()
        subscribedServerDevices.clear()
        preparedWrites.values.forEach { it.clear() }
        preparedWrites.clear()

        try {
            gattServer?.clearServices()
            gattServer?.close()
        } catch (_: Throwable) {
        }
        gattServer = null
        meshCharacteristic = null
        updatePeerCount()
    }

    @SuppressLint("MissingPermission")
    private fun startGattServerIfNeeded() {
        if (gattServer != null) return
        val mgr = bluetoothManager ?: return
        val server = mgr.openGattServer(appContext, gattServerCallback) ?: return
        val service = BluetoothGattService(SERVICE_UUID, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        val characteristic = BluetoothGattCharacteristic(
            CHARACTERISTIC_UUID,
            BluetoothGattCharacteristic.PROPERTY_READ or
                BluetoothGattCharacteristic.PROPERTY_WRITE or
                BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE or
                BluetoothGattCharacteristic.PROPERTY_NOTIFY,
            BluetoothGattCharacteristic.PERMISSION_READ or
                BluetoothGattCharacteristic.PERMISSION_WRITE
        )
        val cccd = BluetoothGattDescriptor(
            CCCD_UUID,
            BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE
        )
        characteristic.addDescriptor(cccd)
        service.addCharacteristic(characteristic)
        server.addService(service)
        gattServer = server
        meshCharacteristic = characteristic
    }

    @SuppressLint("MissingPermission")
    private fun startAdvertisingIfNeeded(adapter: BluetoothAdapter) {
        if (advertisingActive) return
        if (!adapter.isMultipleAdvertisementSupported) return
        val bleAdvertiser = adapter.bluetoothLeAdvertiser ?: return

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_LOW_POWER)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM)
            .setConnectable(true)
            .setTimeout(0)
            .build()

        // Keep 128-bit service UUID inside 31-byte legacy adv payload by omitting device name here.
        val advertiseData = AdvertiseData.Builder()
            .setIncludeDeviceName(false)
            .setIncludeTxPowerLevel(false)
            .addServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()

        val scanResponse = AdvertiseData.Builder()
            .setIncludeDeviceName(true)
            .build()

        advertiser = bleAdvertiser
        bleAdvertiser.startAdvertising(settings, advertiseData, scanResponse, advertiseCallback)
    }

    @SuppressLint("MissingPermission")
    private fun startScanningIfNeeded(adapter: BluetoothAdapter) {
        if (scanningActive) return
        val bleScanner = adapter.bluetoothLeScanner ?: return
        val filter = ScanFilter.Builder()
            .setServiceUuid(ParcelUuid(SERVICE_UUID))
            .build()
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_POWER)
            .build()
        scanner = bleScanner
        bleScanner.startScan(listOf(filter), settings, scanCallback)
        scanningActive = true
    }

    @SuppressLint("MissingPermission")
    private fun sendPayloadToPeers(payload: ByteArray, excludeAddress: String?) {
        if (hasRequiredPermissions()) {
            // 1. Notify all subscribed Centrals (Web Bluetooth, iOS Central, Android Central)
            val server = gattServer
            val characteristic = meshCharacteristic
            if (server != null && characteristic != null) {
                subscribedServerDevices.forEach { (address, device) ->
                    if (address == excludeAddress) return@forEach
                    try {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            server.notifyCharacteristicChanged(device, characteristic, false, payload)
                        } else {
                            @Suppress("DEPRECATION")
                            characteristic.value = payload
                            @Suppress("DEPRECATION")
                            server.notifyCharacteristicChanged(device, characteristic, false)
                        }
                    } catch (_: SecurityException) {
                        _bleStatus.value = BleMeshStatus.PERMISSION_REQUIRED
                    } catch (_: Throwable) {
                    }
                }
            }

            // 2. Write to all connected Peripheral peers (iOS Peripheral, Android Peripheral)
            connectedClients.forEach { (address, peer) ->
                if (address == excludeAddress) return@forEach
                enqueueClientWrite(peer, payload)
            }
        }

        // 3. Dev-only Emulator bridge relay (strictly DEBUG + Android Studio AVD)
        if (isDevBridgeAllowed() && emuBridgeConnected && excludeAddress != EMU_BRIDGE_ADDRESS) {
            sendEmulatorDevBridgePayload(payload)
        }
    }

    private fun startEmulatorDevBridge() {
        if (!isDevBridgeAllowed()) return
        if (!emuBridgeRunning.compareAndSet(false, true)) return
        Thread({
            val hosts = listOf("127.0.0.1", "10.0.2.2")
            while (emuBridgeRunning.get() && started) {
                var connectedAny = false
                for (host in hosts) {
                    if (!emuBridgeRunning.get() || !started) break
                    var socket: Socket? = null
                    try {
                        socket = Socket()
                        socket.tcpNoDelay = true
                        socket.connect(InetSocketAddress(host, EMU_BRIDGE_PORT), 1200)
                        val out = socket.getOutputStream()
                        emuSocket = socket
                        emuOut = out
                        emuBridgeConnected = true
                        connectedAny = true
                        _bleStatus.value = BleMeshStatus.ACTIVE
                        val safeCallsign = callsign.replace("\"", "")
                        val hello = """{"type":"hello","callsign":"$safeCallsign"}""" + "\n"
                        out.write(hello.toByteArray(StandardCharsets.UTF_8))
                        out.flush()

                        val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
                        while (emuBridgeRunning.get() && started) {
                            val line = reader.readLine() ?: break
                            val trimmed = line.trim()
                            if (trimmed.isEmpty()) continue
                            val parsedType = runCatching { JSONObject(trimmed).optString("type") }.getOrNull()
                            if (parsedType == "peers") {
                                val arr = runCatching { JSONObject(trimmed).optJSONArray("peers") }.getOrNull()
                                var others = 0
                                if (arr != null) {
                                    for (i in 0 until arr.length()) {
                                        val peer = arr.optString(i)
                                        if (peer.isNotBlank() && peer != callsign) {
                                            others += 1
                                        }
                                    }
                                }
                                emuBridgePeerCount = others
                                _bleStatus.value = BleMeshStatus.ACTIVE
                                updatePeerCount()
                                continue
                            }
                            handleIncomingBytes(trimmed.toByteArray(StandardCharsets.UTF_8), EMU_BRIDGE_ADDRESS)
                        }
                    } catch (_: Throwable) {
                        // Relay not running on this host; try next host or retry after backoff
                    } finally {
                        val wasConnected = emuBridgeConnected
                        emuBridgeConnected = false
                        emuBridgePeerCount = 0
                        emuOut = null
                        emuSocket = null
                        runCatching { socket?.close() }
                        if (wasConnected) {
                            updatePeerCount()
                            if (started) startRadioComponents()
                        }
                    }
                    if (connectedAny) break
                }
                if (emuBridgeRunning.get() && started) {
                    runCatching { Thread.sleep(2000L) }
                }
            }
        }, "crisis-emu-mesh-rx").apply { isDaemon = true }.start()
    }

    private fun stopEmulatorDevBridge() {
        emuBridgeRunning.set(false)
        emuBridgeConnected = false
        emuBridgePeerCount = 0
        emuOut = null
        runCatching { emuSocket?.close() }
        emuSocket = null
        updatePeerCount()
    }

    private fun sendEmulatorDevBridgePayload(payload: ByteArray) {
        val copy = payload.copyOf()
        emuWriteExecutor.execute {
            val out = emuOut ?: return@execute
            try {
                synchronized(out) {
                    out.write(copy)
                    out.write('\n'.code)
                    out.flush()
                }
            } catch (_: Throwable) {
                runCatching { emuSocket?.close() }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun enqueueClientWrite(peer: ClientPeer, payload: ByteArray) {
        val characteristic = peer.characteristic ?: return
        synchronized(peer.writeQueue) {
            if (peer.writeQueue.size >= 16) {
                peer.writeQueue.pollFirst()
            }
            peer.writeQueue.addLast(payload)
            if (!peer.writeInFlight) {
                drainNextClientWriteLocked(peer, characteristic)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun drainNextClientWriteLocked(
        peer: ClientPeer,
        characteristic: BluetoothGattCharacteristic
    ) {
        val next = peer.writeQueue.pollFirst()
        if (next == null) {
            peer.writeInFlight = false
            return
        }
        val maxNoResponsePayload = (peer.mtu - 3).coerceAtLeast(0)
        val supportsNoResponse =
            (characteristic.properties and BluetoothGattCharacteristic.PROPERTY_WRITE_NO_RESPONSE) != 0
        val writeType = if (supportsNoResponse && next.size <= maxNoResponsePayload) {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        }
        peer.writeInFlight = true
        try {
            val startedWrite = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                peer.gatt.writeCharacteristic(characteristic, next, writeType) ==
                    BluetoothStatusCodesCompat.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                characteristic.writeType = writeType
                @Suppress("DEPRECATION")
                characteristic.value = next
                @Suppress("DEPRECATION")
                peer.gatt.writeCharacteristic(characteristic)
            }
            if (!startedWrite) {
                peer.writeInFlight = false
            }
        } catch (_: Throwable) {
            peer.writeInFlight = false
        }
    }

    private fun handleIncomingBytes(bytes: ByteArray, sourceAddress: String?) {
        BleMeshCodec.decodeText(bytes)?.let { textPacket ->
            if (textPacket.s == callsign) return
            if (!deduplicator.tryRecord(textPacket.m)) return
            _lastMeshEvent.value = if (textPacket.isBroadcast) {
                "Base Camp broadcast via BLE (${textPacket.s})"
            } else {
                "Mesh msg from ${textPacket.s}: ${textPacket.txt.take(28)}"
            }
            onTextPacketReceived?.invoke(textPacket, sourceAddress)
            return
        }

        val packet = BleMeshCodec.decode(bytes) ?: return
        if (packet.s == callsign) return
        if (!deduplicator.tryRecord(packet.m)) return

        val statusName = BleMeshCodec.statusFromCode(packet.st) ?: packet.st
        _lastMeshEvent.value = "Mesh rx ${packet.id} ($statusName, ${packet.b} beds) from ${packet.s}"
        onPacketReceived?.invoke(packet, sourceAddress)
    }

    private fun updatePeerCount() {
        val uniqueAddresses = HashSet<String>()
        uniqueAddresses.addAll(connectedServerDevices.keys)
        uniqueAddresses.addAll(connectedClients.keys)
        _peerCount.value = uniqueAddresses.size + emuBridgePeerCount
    }

    private val advertiseCallback = object : AdvertiseCallback() {
        override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
            advertisingActive = true
            if (started) _bleStatus.value = BleMeshStatus.ACTIVE
        }

        override fun onStartFailure(errorCode: Int) {
            advertisingActive = false
        }
    }

    private val scanCallback = object : ScanCallback() {
        @SuppressLint("MissingPermission")
        override fun onScanResult(callbackType: Int, result: ScanResult?) {
            val device = result?.device ?: return
            val address = device.address ?: return
            if (!started || !hasRequiredPermissions()) return
            if (connectedClients.containsKey(address)) return
            if (connectedClients.size >= MAX_CLIENT_CONNECTIONS) return

            val now = System.currentTimeMillis()
            val lastAttempt = lastConnectAttemptMs[address] ?: 0L
            if (now - lastAttempt < RECONNECT_BACKOFF_MS) return
            lastConnectAttemptMs[address] = now

            try {
                val gatt = device.connectGatt(
                    appContext,
                    false,
                    gattClientCallback,
                    BluetoothDevice.TRANSPORT_LE
                )
                if (gatt != null) {
                    connectedClients[address] = ClientPeer(gatt)
                    updatePeerCount()
                }
            } catch (_: SecurityException) {
                _bleStatus.value = BleMeshStatus.PERMISSION_REQUIRED
            } catch (_: Throwable) {
            }
        }

        override fun onScanFailed(errorCode: Int) {
            scanningActive = false
        }
    }

    private val gattServerCallback = object : BluetoothGattServerCallback() {
        override fun onConnectionStateChange(device: BluetoothDevice?, status: Int, newState: Int) {
            val dev = device ?: return
            val address = dev.address ?: return
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedServerDevices[address] = dev
                    updatePeerCount()
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    connectedServerDevices.remove(address)
                    subscribedServerDevices.remove(address)
                    preparedWrites.remove(address)?.clear()
                    updatePeerCount()
                }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicReadRequest(
            device: BluetoothDevice?,
            requestId: Int,
            offset: Int,
            characteristic: BluetoothGattCharacteristic?
        ) {
            val dev = device ?: return
            val server = gattServer ?: return
            if (characteristic?.uuid != CHARACTERISTIC_UUID) {
                runCatching {
                    server.sendResponse(dev, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                }
                return
            }
            val data = latestPayload
            val slice = if (offset in 0..data.size) data.copyOfRange(offset, data.size) else ByteArray(0)
            runCatching {
                server.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, offset, slice)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onCharacteristicWriteRequest(
            device: BluetoothDevice?,
            requestId: Int,
            characteristic: BluetoothGattCharacteristic?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            val dev = device ?: return
            val server = gattServer ?: return
            val valid = characteristic?.uuid == CHARACTERISTIC_UUID
            val address = dev.address

            if (preparedWrite) {
                if (!valid || address == null || value == null) {
                    if (responseNeeded) {
                        runCatching {
                            server.sendResponse(dev, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                        }
                    }
                    return
                }
                val buffer = preparedWrites.computeIfAbsent(address) { BlePreparedWriteBuffer() }
                val accepted = buffer.append(offset, value)
                if (responseNeeded) {
                    val status = if (accepted) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_INVALID_OFFSET
                    runCatching {
                        server.sendResponse(dev, requestId, status, offset, if (accepted) value else null)
                    }
                }
                return
            }

            if (responseNeeded) {
                val code = if (valid) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE
                runCatching { server.sendResponse(dev, requestId, code, offset, null) }
            }
            if (valid && value != null && value.isNotEmpty()) {
                handleIncomingBytes(value, address)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onExecuteWrite(device: BluetoothDevice?, requestId: Int, execute: Boolean) {
            val dev = device ?: return
            val server = gattServer ?: return
            val address = dev.address
            val buffer = address?.let { preparedWrites.remove(it) }
            val assembled = if (execute && buffer != null) {
                buffer.assembleAndClear()
            } else {
                buffer?.clear()
                ByteArray(0)
            }
            runCatching {
                server.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, 0, null)
            }
            if (execute && assembled.isNotEmpty()) {
                handleIncomingBytes(assembled, address)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorReadRequest(
            device: BluetoothDevice?,
            requestId: Int,
            offset: Int,
            descriptor: BluetoothGattDescriptor?
        ) {
            val dev = device ?: return
            val server = gattServer ?: return
            if (descriptor?.uuid != CCCD_UUID) {
                runCatching {
                    server.sendResponse(dev, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                }
                return
            }
            val value = if (subscribedServerDevices.containsKey(dev.address)) {
                BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            } else {
                BluetoothGattDescriptor.DISABLE_NOTIFICATION_VALUE
            }
            runCatching {
                server.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, offset, value)
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWriteRequest(
            device: BluetoothDevice?,
            requestId: Int,
            descriptor: BluetoothGattDescriptor?,
            preparedWrite: Boolean,
            responseNeeded: Boolean,
            offset: Int,
            value: ByteArray?
        ) {
            val dev = device ?: return
            val server = gattServer ?: return
            val address = dev.address
            if (descriptor?.uuid == CCCD_UUID && address != null) {
                val enabled = value != null && (
                    value.contentEquals(BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) ||
                        value.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
                    )
                if (enabled) {
                    subscribedServerDevices[address] = dev
                } else {
                    subscribedServerDevices.remove(address)
                }
                if (responseNeeded) {
                    runCatching {
                        server.sendResponse(dev, requestId, BluetoothGatt.GATT_SUCCESS, offset, null)
                    }
                }
            } else if (responseNeeded) {
                runCatching {
                    server.sendResponse(dev, requestId, BluetoothGatt.GATT_FAILURE, offset, null)
                }
            }
        }
    }

    private val gattClientCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt?, status: Int, newState: Int) {
            val clientGatt = gatt ?: return
            val address = clientGatt.device?.address ?: return
            if (status == BluetoothGatt.GATT_SUCCESS && newState == BluetoothProfile.STATE_CONNECTED) {
                connectedClients.putIfAbsent(address, ClientPeer(clientGatt))
                updatePeerCount()
                try {
                    val requestedMtu = clientGatt.requestMtu(TARGET_MTU)
                    if (!requestedMtu) {
                        clientGatt.discoverServices()
                    }
                } catch (_: Throwable) {
                    runCatching { clientGatt.discoverServices() }
                }
            } else if (newState == BluetoothProfile.STATE_DISCONNECTED || status != BluetoothGatt.GATT_SUCCESS) {
                connectedClients.remove(address)
                updatePeerCount()
                runCatching { clientGatt.close() }
            }
        }

        @SuppressLint("MissingPermission")
        override fun onMtuChanged(gatt: BluetoothGatt?, mtu: Int, status: Int) {
            val clientGatt = gatt ?: return
            if (status == BluetoothGatt.GATT_SUCCESS && mtu >= DEFAULT_MTU) {
                clientGatt.device?.address?.let { address ->
                    connectedClients[address]?.mtu = mtu
                }
            }
            runCatching { clientGatt.discoverServices() }
        }

        @SuppressLint("MissingPermission")
        override fun onServicesDiscovered(gatt: BluetoothGatt?, status: Int) {
            val clientGatt = gatt ?: return
            val address = clientGatt.device?.address ?: return
            if (status != BluetoothGatt.GATT_SUCCESS) return

            val service = clientGatt.getService(SERVICE_UUID) ?: return
            val characteristic = service.getCharacteristic(CHARACTERISTIC_UUID) ?: return
            val peer = connectedClients[address] ?: ClientPeer(clientGatt).also {
                connectedClients[address] = it
            }
            peer.characteristic = characteristic

            try {
                clientGatt.setCharacteristicNotification(characteristic, true)
                val cccd = characteristic.getDescriptor(CCCD_UUID)
                if (cccd != null) {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        clientGatt.writeDescriptor(
                            cccd,
                            BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        )
                    } else {
                        @Suppress("DEPRECATION")
                        cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
                        @Suppress("DEPRECATION")
                        clientGatt.writeDescriptor(cccd)
                    }
                } else {
                    clientGatt.readCharacteristic(characteristic)
                }
            } catch (_: Throwable) {
            }
        }

        @SuppressLint("MissingPermission")
        override fun onDescriptorWrite(
            gatt: BluetoothGatt?,
            descriptor: BluetoothGattDescriptor?,
            status: Int
        ) {
            val clientGatt = gatt ?: return
            val address = clientGatt.device?.address ?: return
            val characteristic = connectedClients[address]?.characteristic ?: return
            runCatching { clientGatt.readCharacteristic(characteristic) }
        }

        override fun onCharacteristicRead(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray,
            status: Int
        ) {
            if (status == BluetoothGatt.GATT_SUCCESS && characteristic.uuid == CHARACTERISTIC_UUID) {
                handleIncomingBytes(value, gatt.device?.address)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicRead(
            gatt: BluetoothGatt?,
            characteristic: BluetoothGattCharacteristic?,
            status: Int
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            if (status != BluetoothGatt.GATT_SUCCESS) return
            if (characteristic?.uuid != CHARACTERISTIC_UUID) return
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            handleIncomingBytes(value, gatt?.device?.address)
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid == CHARACTERISTIC_UUID) {
                handleIncomingBytes(value, gatt.device?.address)
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt?,
            characteristic: BluetoothGattCharacteristic?
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return
            if (characteristic?.uuid != CHARACTERISTIC_UUID) return
            @Suppress("DEPRECATION")
            val value = characteristic.value ?: return
            handleIncomingBytes(value, gatt?.device?.address)
        }

        override fun onCharacteristicWrite(
            gatt: BluetoothGatt?,
            characteristic: BluetoothGattCharacteristic?,
            status: Int
        ) {
            val address = gatt?.device?.address ?: return
            val peer = connectedClients[address] ?: return
            val char = peer.characteristic ?: return
            synchronized(peer.writeQueue) {
                drainNextClientWriteLocked(peer, char)
            }
        }
    }

    private object BluetoothStatusCodesCompat {
        const val SUCCESS = 0
    }
}
