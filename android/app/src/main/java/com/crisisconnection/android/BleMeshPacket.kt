package com.crisisconnection.android

import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Shared cross-platform Crisis Connection BLE Mesh wire specification.
 * Byte-for-byte compatible with iOS CoreBluetooth and Web Bluetooth.
 */
object BleMeshSpec {
    const val SERVICE_UUID_STRING = "7C1D0001-4B52-4953-4953-434F4E4E4543"
    const val CHARACTERISTIC_UUID_STRING = "7C1D0002-4B52-4953-4953-434F4E4E4543"
    const val CCCD_UUID_STRING = "00002902-0000-1000-8000-00805F9B34FB"

    const val PROTOCOL_VERSION = 1
    const val MAX_PAYLOAD_BYTES = 180
    const val MAX_DECODE_BYTES = 512
    const val MAX_TEXT_CHARS = 96
    const val DEFAULT_HOPS = 3
    const val MAX_HOPS = 3
    const val DEFAULT_DEDUPE_CAPACITY = 256
}

/**
 * Compact BLE Mesh text message or Base Camp broadcast relay packet (<= 180 UTF-8 bytes):
 * {"v":1,"k":"msg","m":"<msgId>","s":"<callsign>","txt":"<<=96 chars>","sev":"<I|W|C>","bc":<0|1>,"t":<epochMs>,"h":<hops>}
 */
data class BleMeshTextPacket(
    val v: Int = BleMeshSpec.PROTOCOL_VERSION,
    val m: String,
    val s: String,
    val txt: String,
    val sev: String = "I",
    val bc: Int = 0,
    val t: Long,
    val h: Int = BleMeshSpec.DEFAULT_HOPS
) {
    val isBroadcast: Boolean
        get() = bc == 1

    fun forRelay(): BleMeshTextPacket? {
        if (h <= 0) return null
        return copy(h = (h - 1).coerceIn(0, BleMeshSpec.MAX_HOPS))
    }
}

/**
 * Compact BLE Mesh camp update packet matching the cross-platform JSON schema:
 * {"v":1,"m":"<msgId>","s":"<callsign>","id":"<campId>","b":<beds>,"st":"<A|O|D|X>","sf":<safety>,"ver":<version>,"t":<epochMs>,"h":<hops>,"u":<0|1>}
 */
data class BleMeshPacket(
    val v: Int = BleMeshSpec.PROTOCOL_VERSION,
    val m: String,
    val s: String,
    val id: String,
    val b: Int,
    val st: String,
    val sf: Int,
    val ver: Int,
    val t: Long,
    val h: Int,
    val u: Int = 0
) {
    val undoOverride: Boolean
        get() = u == 1

    /**
     * Produces the multi-hop relay packet preserving message ID [m] and decrementing [h].
     * Returns null once hop TTL reaches 0.
     */
    fun forRelay(): BleMeshPacket? {
        if (h <= 0) return null
        return copy(h = (h - 1).coerceIn(0, BleMeshSpec.MAX_HOPS))
    }
}

/**
 * Pure Kotlin codec for [BleMeshPacket]. Has zero Android framework dependencies
 * so JVM unit tests run cleanly without Robolectric.
 */
object BleMeshCodec {
    fun generateMsgId(): String = UUID.randomUUID().toString().replace("-", "").take(10)

    fun generateCallsign(prefix: String = "AND"): String {
        val suffix = UUID.randomUUID().toString().replace("-", "").take(4).uppercase()
        return "$prefix-$suffix"
    }

    fun statusToCode(status: String): String = when (status.trim().uppercase()) {
        "ACTIVE", "A" -> "A"
        "OVERCROWDED", "O" -> "O"
        "DAMAGED", "D" -> "D"
        "DESTROYED", "X" -> "X"
        else -> "A"
    }

    fun statusFromCode(code: String): String? = when (code.trim().uppercase()) {
        "A" -> "ACTIVE"
        "O" -> "OVERCROWDED"
        "D" -> "DAMAGED"
        "X" -> "DESTROYED"
        else -> null
    }

    fun fromCamp(
        camp: AidCampRecord,
        callsign: String,
        msgId: String = generateMsgId(),
        timestampMs: Long = camp.lastUpdatedMs.takeIf { it > 0L } ?: System.currentTimeMillis(),
        hops: Int = BleMeshSpec.DEFAULT_HOPS,
        undoOverride: Boolean = false
    ): BleMeshPacket {
        return BleMeshPacket(
            v = BleMeshSpec.PROTOCOL_VERSION,
            m = msgId.ifBlank { generateMsgId() },
            s = callsign.ifBlank { "AND-UNIT" },
            id = camp.id,
            b = camp.availableBeds.coerceAtLeast(0),
            st = statusToCode(camp.status),
            sf = camp.safetyLevel.coerceIn(1, 10),
            ver = camp.version.coerceAtLeast(0),
            t = timestampMs.coerceAtLeast(1L),
            h = hops.coerceIn(0, BleMeshSpec.MAX_HOPS),
            u = if (undoOverride) 1 else 0
        )
    }

    fun encodeToJson(packet: BleMeshPacket): String {
        val statusCode = statusToCode(packet.st)
        require(packet.m.isNotBlank()) { "BleMeshPacket.m must not be blank" }
        require(packet.s.isNotBlank()) { "BleMeshPacket.s must not be blank" }
        require(packet.id.isNotBlank()) { "BleMeshPacket.id must not be blank" }
        require(packet.t > 0L) { "BleMeshPacket.t must be positive epoch ms" }

        val beds = packet.b.coerceAtLeast(0)
        val safety = packet.sf.coerceIn(1, 10)
        val ver = packet.ver.coerceAtLeast(0)
        val epochMs = packet.t
        val hops = packet.h.coerceIn(0, BleMeshSpec.MAX_HOPS)
        val undo = if (packet.u != 0) 1 else 0

        fun format(msg: String, callsign: String): String = buildString(144) {
            append("{\"v\":")
            append(BleMeshSpec.PROTOCOL_VERSION)
            append(",\"m\":\"")
            append(escapeJson(msg))
            append("\",\"s\":\"")
            append(escapeJson(callsign))
            append("\",\"id\":\"")
            append(escapeJson(packet.id))
            append("\",\"b\":")
            append(beds)
            append(",\"st\":\"")
            append(statusCode)
            append("\",\"sf\":")
            append(safety)
            append(",\"ver\":")
            append(ver)
            append(",\"t\":")
            append(epochMs)
            append(",\"h\":")
            append(hops)
            append(",\"u\":")
            append(undo)
            append('}')
        }

        var json = format(packet.m, packet.s)
        if (json.toByteArray(StandardCharsets.UTF_8).size > BleMeshSpec.MAX_PAYLOAD_BYTES) {
            json = format(packet.m.take(16), packet.s.take(12))
        }
        val size = json.toByteArray(StandardCharsets.UTF_8).size
        require(size <= BleMeshSpec.MAX_PAYLOAD_BYTES) {
            "BLE mesh payload exceeds ${BleMeshSpec.MAX_PAYLOAD_BYTES} bytes ($size bytes)"
        }
        return json
    }

    fun encode(packet: BleMeshPacket): ByteArray {
        return encodeToJson(packet).toByteArray(StandardCharsets.UTF_8)
    }

    fun decode(bytes: ByteArray): BleMeshPacket? {
        if (bytes.isEmpty() || bytes.size > BleMeshSpec.MAX_DECODE_BYTES) return null
        val text = runCatching { String(bytes, StandardCharsets.UTF_8) }.getOrNull() ?: return null
        return decodeFromJson(text)
    }

    fun decodeFromJson(json: String): BleMeshPacket? {
        val fields = parseFlatJsonObject(json) ?: return null
        val v = (fields["v"] as? NumberValue)?.asInt() ?: return null
        if (v != BleMeshSpec.PROTOCOL_VERSION) return null

        val m = (fields["m"] as? StringValue)?.value?.takeIf { it.isNotBlank() } ?: return null
        val s = (fields["s"] as? StringValue)?.value?.takeIf { it.isNotBlank() } ?: return null
        val id = (fields["id"] as? StringValue)?.value?.takeIf { it.isNotBlank() } ?: return null
        val b = (fields["b"] as? NumberValue)?.asInt() ?: return null
        val st = (fields["st"] as? StringValue)?.value?.trim()?.uppercase() ?: return null
        if (statusFromCode(st) == null) return null

        val sf = (fields["sf"] as? NumberValue)?.asInt() ?: return null
        val ver = (fields["ver"] as? NumberValue)?.asInt() ?: return null
        val t = (fields["t"] as? NumberValue)?.asLong() ?: return null
        val h = (fields["h"] as? NumberValue)?.asInt() ?: return null
        val u = when (val rawU = fields["u"]) {
            is NumberValue -> rawU.asInt() ?: return null
            is BooleanValue -> if (rawU.value) 1 else 0
            null -> 0
            else -> return null
        }

        if (b < 0 || sf !in 1..10 || ver < 0 || t <= 0L || h !in 0..BleMeshSpec.MAX_HOPS || u !in 0..1) {
            return null
        }

        return BleMeshPacket(
            v = v,
            m = m,
            s = s,
            id = id,
            b = b,
            st = st,
            sf = sf,
            ver = ver,
            t = t,
            h = h,
            u = u
        )
    }

    fun severityToCode(severity: String): String = when (severity.trim().uppercase()) {
        "CRITICAL", "URGENT", "C" -> "C"
        "WARNING", "WARN", "W" -> "W"
        else -> "I"
    }

    fun severityFromCode(code: String): String = when (code.trim().uppercase()) {
        "C" -> "CRITICAL"
        "W" -> "WARNING"
        else -> "INFO"
    }

    fun encodeTextToJson(packet: BleMeshTextPacket): String {
        require(packet.m.isNotBlank()) { "BleMeshTextPacket.m must not be blank" }
        require(packet.s.isNotBlank()) { "BleMeshTextPacket.s must not be blank" }
        require(packet.t > 0L) { "BleMeshTextPacket.t must be positive epoch ms" }

        val sevCode = severityToCode(packet.sev)
        val bcFlag = if (packet.bc != 0) 1 else 0
        val hops = packet.h.coerceIn(0, BleMeshSpec.MAX_HOPS)
        val msgId = packet.m.trim().take(16)
        val callsign = packet.s.trim().take(12)
        var body = packet.txt.trim().replace(Regex("\\s+"), " ").take(BleMeshSpec.MAX_TEXT_CHARS)
        require(body.isNotBlank()) { "BleMeshTextPacket.txt must not be blank" }

        fun format(textBody: String): String = buildString(180) {
            append("{\"v\":")
            append(BleMeshSpec.PROTOCOL_VERSION)
            append(",\"k\":\"msg\",\"m\":\"")
            append(escapeJson(msgId))
            append("\",\"s\":\"")
            append(escapeJson(callsign))
            append("\",\"txt\":\"")
            append(escapeJson(textBody))
            append("\",\"sev\":\"")
            append(sevCode)
            append("\",\"bc\":")
            append(bcFlag)
            append(",\"t\":")
            append(packet.t)
            append(",\"h\":")
            append(hops)
            append('}')
        }

        var json = format(body)
        while (json.toByteArray(StandardCharsets.UTF_8).size > BleMeshSpec.MAX_PAYLOAD_BYTES && body.length > 1) {
            body = body.dropLast(1).trimEnd()
            json = format(body)
        }
        val size = json.toByteArray(StandardCharsets.UTF_8).size
        require(size <= BleMeshSpec.MAX_PAYLOAD_BYTES) {
            "BLE text payload exceeds ${BleMeshSpec.MAX_PAYLOAD_BYTES} bytes ($size bytes)"
        }
        return json
    }

    fun encodeText(packet: BleMeshTextPacket): ByteArray {
        return encodeTextToJson(packet).toByteArray(StandardCharsets.UTF_8)
    }

    fun decodeText(bytes: ByteArray): BleMeshTextPacket? {
        if (bytes.isEmpty() || bytes.size > BleMeshSpec.MAX_DECODE_BYTES) return null
        val text = runCatching { String(bytes, StandardCharsets.UTF_8) }.getOrNull() ?: return null
        return decodeTextFromJson(text)
    }

    fun decodeTextFromJson(json: String): BleMeshTextPacket? {
        val fields = parseFlatJsonObject(json) ?: return null
        val v = (fields["v"] as? NumberValue)?.asInt() ?: return null
        if (v != BleMeshSpec.PROTOCOL_VERSION) return null
        val k = (fields["k"] as? StringValue)?.value ?: return null
        if (k != "msg") return null

        val m = (fields["m"] as? StringValue)?.value?.takeIf { it.isNotBlank() } ?: return null
        val s = (fields["s"] as? StringValue)?.value?.takeIf { it.isNotBlank() } ?: return null
        val txt = (fields["txt"] as? StringValue)?.value?.trim()?.takeIf { it.isNotBlank() } ?: return null
        val sev = (fields["sev"] as? StringValue)?.value?.trim()?.uppercase() ?: "I"
        if (sev !in setOf("I", "W", "C")) return null
        val bc = when (val rawBc = fields["bc"]) {
            is NumberValue -> rawBc.asInt() ?: return null
            is BooleanValue -> if (rawBc.value) 1 else 0
            null -> 0
            else -> return null
        }
        val t = (fields["t"] as? NumberValue)?.asLong() ?: return null
        val h = (fields["h"] as? NumberValue)?.asInt() ?: return null
        if (t <= 0L || h !in 0..BleMeshSpec.MAX_HOPS || bc !in 0..1) return null

        return BleMeshTextPacket(
            v = v,
            m = m,
            s = s,
            txt = txt,
            sev = sev,
            bc = bc,
            t = t,
            h = h
        )
    }

    private fun escapeJson(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code >= 0x20) sb.append(ch)
            }
        }
        return sb.toString()
    }

    private sealed interface JsonScalar
    private data class StringValue(val value: String) : JsonScalar
    private data class NumberValue(val raw: String) : JsonScalar {
        fun asInt(): Int? = raw.toIntOrNull() ?: raw.toDoubleOrNull()?.let { d ->
            if (d.isFinite() && d == d.toLong().toDouble() && d >= Int.MIN_VALUE && d <= Int.MAX_VALUE) {
                d.toInt()
            } else {
                null
            }
        }

        fun asLong(): Long? = raw.toLongOrNull() ?: raw.toDoubleOrNull()?.let { d ->
            if (d.isFinite() && d == d.toLong().toDouble()) d.toLong() else null
        }
    }

    private data class BooleanValue(val value: Boolean) : JsonScalar

    private fun parseFlatJsonObject(input: String): Map<String, JsonScalar>? {
        val len = input.length
        var i = 0

        fun skipWs() {
            while (i < len && input[i].isWhitespace()) i++
        }

        fun parseString(): String? {
            if (i >= len || input[i] != '"') return null
            i++
            val sb = StringBuilder()
            while (i < len) {
                val ch = input[i++]
                when (ch) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        if (i >= len) return null
                        when (val esc = input[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'u' -> {
                                if (i + 4 > len) return null
                                val code = input.substring(i, i + 4).toIntOrNull(16) ?: return null
                                sb.append(code.toChar())
                                i += 4
                            }
                            else -> return null
                        }
                    }
                    else -> sb.append(ch)
                }
            }
            return null
        }

        fun parseScalar(): JsonScalar? {
            skipWs()
            if (i >= len) return null
            return when (input[i]) {
                '"' -> parseString()?.let { StringValue(it) }
                't' -> {
                    if (input.startsWith("true", i)) {
                        i += 4
                        BooleanValue(true)
                    } else null
                }
                'f' -> {
                    if (input.startsWith("false", i)) {
                        i += 5
                        BooleanValue(false)
                    } else null
                }
                else -> {
                    val start = i
                    while (i < len) {
                        val c = input[i]
                        if (c in '0'..'9' || c == '-' || c == '+' || c == '.' || c == 'e' || c == 'E') {
                            i++
                        } else {
                            break
                        }
                    }
                    if (i == start) null else NumberValue(input.substring(start, i))
                }
            }
        }

        skipWs()
        if (i >= len || input[i] != '{') return null
        i++

        val map = LinkedHashMap<String, JsonScalar>()
        skipWs()
        if (i < len && input[i] == '}') {
            i++
            skipWs()
            return if (i == len) map else null
        }

        while (i < len) {
            skipWs()
            val key = parseString() ?: return null
            skipWs()
            if (i >= len || input[i] != ':') return null
            i++
            val value = parseScalar() ?: return null
            map[key] = value
            skipWs()
            if (i >= len) return null
            when (input[i]) {
                ',' -> i++
                '}' -> {
                    i++
                    skipWs()
                    return if (i == len) map else null
                }
                else -> return null
            }
        }
        return null
    }
}

/**
 * Bounded LRU-style seen message ID cache to prevent BLE mesh broadcast storms and loops.
 */
class BleMessageDeduplicator(
    private val maxSize: Int = BleMeshSpec.DEFAULT_DEDUPE_CAPACITY
) {
    private val seen = LinkedHashSet<String>()

    init {
        require(maxSize > 0) { "maxSize must be positive" }
    }

    @Synchronized
    fun hasSeen(msgId: String): Boolean = seen.contains(msgId)

    /**
     * Records [msgId] if not already seen.
     * Returns true if this is a brand-new message ID, false if duplicate or blank.
     */
    @Synchronized
    fun tryRecord(msgId: String): Boolean {
        if (msgId.isBlank()) return false
        if (seen.contains(msgId)) {
            // Refresh recency order for LRU eviction behavior
            seen.remove(msgId)
            seen.add(msgId)
            return false
        }
        if (seen.size >= maxSize) {
            val oldest = seen.iterator().next()
            seen.remove(oldest)
        }
        seen.add(msgId)
        return true
    }

    @Synchronized
    fun markSeen(msgId: String) {
        tryRecord(msgId)
    }

    @Synchronized
    fun size(): Int = seen.size

    @Synchronized
    fun clear() {
        seen.clear()
    }
}

data class BleCampMergeResult(
    val accepted: Boolean,
    val stateChanged: Boolean,
    val updatedCamp: AidCampRecord,
    val relayPacket: BleMeshPacket?
)

data class BleListMergeResult(
    val accepted: Boolean,
    val stateChanged: Boolean,
    val camps: List<AidCampRecord>,
    val updatedCamp: AidCampRecord?,
    val relayPacket: BleMeshPacket?
)

/**
 * Deterministic CRDT-style merge engine for incoming BLE mesh camp packets.
 */
object BleMeshMerger {
    fun mergeCamp(local: AidCampRecord, incoming: BleMeshPacket): BleCampMergeResult {
        if (incoming.id != local.id) {
            return BleCampMergeResult(
                accepted = false,
                stateChanged = false,
                updatedCamp = local,
                relayPacket = null
            )
        }
        val incomingStatus = BleMeshCodec.statusFromCode(incoming.st)
            ?: return BleCampMergeResult(
                accepted = false,
                stateChanged = false,
                updatedCamp = local,
                relayPacket = null
            )

        val nextBeds = incoming.b.coerceIn(0, local.totalBeds)
        val nextSafety = incoming.sf.coerceIn(1, 10)
        val fieldsDiffer = nextBeds != local.availableBeds ||
            incomingStatus != local.status ||
            nextSafety != local.safetyLevel

        val shouldAccept = incoming.undoOverride ||
            incoming.ver > local.version ||
            (incoming.ver == local.version && incoming.t > local.lastUpdatedMs)

        if (!shouldAccept) {
            return BleCampMergeResult(
                accepted = false,
                stateChanged = false,
                updatedCamp = local,
                relayPacket = null
            )
        }

        val nextVersion = if (incoming.undoOverride) {
            maxOf(incoming.ver, local.version)
        } else {
            incoming.ver
        }
        val stateChanged = fieldsDiffer || nextVersion != local.version
        val nextTimestamp = if (incoming.undoOverride) {
            incoming.t
        } else {
            maxOf(local.lastUpdatedMs, incoming.t)
        }
        val changeNote = if (incoming.undoOverride) {
            "Mesh undo from ${incoming.s}"
        } else {
            "Mesh sync from ${incoming.s}"
        }

        val updated = local.copy(
            availableBeds = nextBeds,
            status = incomingStatus,
            safetyLevel = nextSafety,
            version = nextVersion,
            lastUpdatedMs = nextTimestamp,
            latestChangeNote = changeNote
        )

        return BleCampMergeResult(
            accepted = true,
            stateChanged = stateChanged,
            updatedCamp = updated,
            relayPacket = incoming.forRelay()
        )
    }

    fun mergeIntoList(camps: List<AidCampRecord>, incoming: BleMeshPacket): BleListMergeResult {
        val index = camps.indexOfFirst { it.id == incoming.id }
        if (index < 0) {
            return BleListMergeResult(
                accepted = false,
                stateChanged = false,
                camps = camps,
                updatedCamp = null,
                relayPacket = null
            )
        }
        val result = mergeCamp(camps[index], incoming)
        if (!result.accepted) {
            return BleListMergeResult(
                accepted = false,
                stateChanged = false,
                camps = camps,
                updatedCamp = null,
                relayPacket = null
            )
        }
        val nextList = camps.toMutableList()
        nextList[index] = result.updatedCamp
        return BleListMergeResult(
            accepted = true,
            stateChanged = result.stateChanged,
            camps = nextList,
            updatedCamp = result.updatedCamp,
            relayPacket = result.relayPacket
        )
    }
}

/**
 * Reassembles Bluetooth ATT Prepare Write chunks (sent over 23-byte MTU links by iOS/Web
 * `writeWithResponse`) until `onExecuteWrite` commits or cancels the transaction.
 */
class BlePreparedWriteBuffer(
    private val maxBytes: Int = BleMeshSpec.MAX_DECODE_BYTES
) {
    private val chunks = mutableListOf<Pair<Int, ByteArray>>()
    private var totalLength = 0

    @Synchronized
    fun append(offset: Int, chunk: ByteArray): Boolean {
        if (offset < 0 || chunk.isEmpty()) return false
        val end = offset + chunk.size
        if (end > maxBytes) return false
        chunks.add(offset to chunk.copyOf())
        if (end > totalLength) totalLength = end
        return true
    }

    @Synchronized
    fun assembleAndClear(): ByteArray {
        if (totalLength == 0 || chunks.isEmpty()) {
            chunks.clear()
            totalLength = 0
            return ByteArray(0)
        }
        val assembled = ByteArray(totalLength)
        for ((offset, data) in chunks) {
            System.arraycopy(data, 0, assembled, offset, data.size)
        }
        chunks.clear()
        totalLength = 0
        return assembled
    }

    @Synchronized
    fun clear() {
        chunks.clear()
        totalLength = 0
    }
}
