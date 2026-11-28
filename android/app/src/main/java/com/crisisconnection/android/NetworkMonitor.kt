package com.crisisconnection.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.SystemClock
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

enum class SignalQuality {
    NONE,
    UNSTABLE,
    GOOD
}

data class NetworkSnapshot(
    val hasWifiTransport: Boolean,
    val hasCellularTransport: Boolean,
    val hasUsableSignal: Boolean,
    val signalQuality: SignalQuality = if (hasUsableSignal) SignalQuality.GOOD else SignalQuality.NONE,
    val signalDetail: String? = null
) {
    val hasAnyTransport: Boolean
        get() = hasWifiTransport || hasCellularTransport
}

data class OfflineModeState(
    val offlineMode: Boolean = false,
    val manualOffline: Boolean = false,
    val autoOfflineReason: String? = null
)

sealed interface SwitchToOnlineDecision {
    data class Allowed(val nextState: OfflineModeState) : SwitchToOnlineDecision
    data class Blocked(val reason: String) : SwitchToOnlineDecision
    data class WarnUnstable(val detail: String) : SwitchToOnlineDecision
}

/**
 * Pure policy governing automatic offline mode transitions and Offline -> Online safety checks:
 * - Stays Online whenever Wi-Fi OR mobile data has a verified live internet signal.
 * - Switches automatically to Offline when BOTH Wi-Fi and mobile data are off, OR when a connected
 *   interface (e.g. Wi-Fi router with dead uplink) receives no real internet signal.
 * - Blocks switching from Offline to Online when both Wi-Fi and mobile data are off (or no live signal).
 * - Warns the responder before switching to Online when signal is weak or flapping on-and-off.
 */
object NetworkOfflinePolicy {
    fun offlineReasonFor(snapshot: NetworkSnapshot): String {
        return when {
            snapshot.hasWifiTransport && !snapshot.hasCellularTransport -> "Wi-Fi has no internet signal"
            snapshot.hasCellularTransport && !snapshot.hasWifiTransport -> "Mobile data has no signal"
            snapshot.hasAnyTransport -> "No internet signal received"
            else -> "No Wi-Fi or mobile signal"
        }
    }

    fun evaluateSignalQuality(
        hasUsableSignal: Boolean,
        latencyMs: Long?,
        hadRetry: Boolean,
        weakRssi: Boolean,
        recentDropCount: Int,
        recentFailureCount: Int
    ): Pair<SignalQuality, String?> {
        if (!hasUsableSignal) {
            return SignalQuality.NONE to "No live internet signal"
        }
        val reasons = mutableListOf<String>()
        if (recentDropCount >= 2 || recentFailureCount >= 1) {
            reasons.add("connection has been dropping on and off")
        }
        if (hadRetry) {
            reasons.add("intermittent packet loss detected")
        }
        if (weakRssi) {
            reasons.add("weak Wi-Fi signal strength")
        }
        if (latencyMs != null && latencyMs >= 900L) {
            reasons.add("slow response (${latencyMs}ms)")
        }
        return if (reasons.isNotEmpty()) {
            SignalQuality.UNSTABLE to reasons.joinToString("; ").replaceFirstChar { it.uppercase() }
        } else {
            SignalQuality.GOOD to null
        }
    }

    fun onNetworkChanged(
        current: OfflineModeState,
        snapshot: NetworkSnapshot
    ): OfflineModeState {
        return if (!snapshot.hasUsableSignal) {
            current.copy(
                offlineMode = true,
                autoOfflineReason = offlineReasonFor(snapshot)
            )
        } else if (!current.manualOffline && current.autoOfflineReason != null) {
            current.copy(
                offlineMode = false,
                autoOfflineReason = null
            )
        } else {
            current
        }
    }

    fun onSwitchToOffline(current: OfflineModeState): OfflineModeState {
        return current.copy(
            offlineMode = true,
            manualOffline = true,
            autoOfflineReason = null
        )
    }

    fun evaluateSwitchToOnline(
        current: OfflineModeState,
        snapshot: NetworkSnapshot
    ): SwitchToOnlineDecision {
        if (!snapshot.hasAnyTransport) {
            return SwitchToOnlineDecision.Blocked(
                "Cannot switch to Online — both Wi-Fi and mobile data are turned off."
            )
        }
        if (!snapshot.hasUsableSignal) {
            return SwitchToOnlineDecision.Blocked(
                "Cannot switch to Online — ${offlineReasonFor(snapshot).lowercase()}."
            )
        }
        if (snapshot.signalQuality == SignalQuality.UNSTABLE) {
            val detail = snapshot.signalDetail ?: "Signal appears weak or unstable"
            return SwitchToOnlineDecision.WarnUnstable(detail)
        }
        return SwitchToOnlineDecision.Allowed(onConfirmOnline(current))
    }

    fun onConfirmOnline(current: OfflineModeState): OfflineModeState {
        return current.copy(
            offlineMode = false,
            manualOffline = false,
            autoOfflineReason = null
        )
    }
}

/**
 * Observes Android Wi-Fi & mobile data interfaces via [ConnectivityManager] AND performs active
 * lightweight reachability + latency + flapping checks so dead Wi-Fi switches Offline automatically,
 * working mobile data stays Online, and weak/unstable links trigger a reliability warning.
 */
class NetworkMonitor(context: Context) {
    companion object {
        private val PROBE_URLS = listOf(
            "https://connectivitycheck.gstatic.com/generate_204",
            "https://clients3.google.com/generate_204"
        )
        private const val PROBE_TIMEOUT_MS = 2_500
        private const val HANDOFF_DEBOUNCE_MS = 900L
        private const val PERIODIC_SIGNAL_CHECK_MS = 8_000L
        private const val STABILITY_WINDOW_MS = 60_000L
        private const val WEAK_WIFI_RSSI_DBM = -78
    }

    private data class ProbeResult(
        val reachable: Boolean,
        val latencyMs: Long?
    )

    private data class SignalEvent(
        val timestampMs: Long,
        val reachable: Boolean
    )

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _networkSnapshot = MutableStateFlow(readInitialSnapshot())
    val networkSnapshot: StateFlow<NetworkSnapshot> = _networkSnapshot.asStateFlow()

    private val recentEvents = ArrayDeque<SignalEvent>()
    private var started = false
    private var verifyJob: Job? = null
    private var periodicJob: Job? = null

    private val defaultCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = scheduleSignalVerification(debounceLoss = false)
        override fun onLost(network: Network) = scheduleSignalVerification(debounceLoss = true)
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) =
            scheduleSignalVerification(debounceLoss = false)
    }

    fun start() {
        if (started) return
        val cm = connectivityManager ?: return
        started = true
        runCatching { cm.registerDefaultNetworkCallback(defaultCallback) }
        scheduleSignalVerification(debounceLoss = false)

        periodicJob?.cancel()
        periodicJob = scope.launch {
            while (isActive) {
                delay(PERIODIC_SIGNAL_CHECK_MS)
                evaluateSignal(debounceLoss = false)
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        verifyJob?.cancel()
        verifyJob = null
        periodicJob?.cancel()
        periodicJob = null
        val cm = connectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(defaultCallback) }
    }

    fun checkSignalNow() {
        if (!started) return
        scheduleSignalVerification(debounceLoss = false)
    }

    private fun recordSignalEvent(reachable: Boolean): Pair<Int, Int> {
        val now = SystemClock.elapsedRealtime()
        synchronized(recentEvents) {
            recentEvents.addLast(SignalEvent(now, reachable))
            while (recentEvents.isNotEmpty() && now - recentEvents.first().timestampMs > STABILITY_WINDOW_MS) {
                recentEvents.removeFirst()
            }
            while (recentEvents.size > 12) {
                recentEvents.removeFirst()
            }
            var transitions = 0
            var failures = 0
            var prev: Boolean? = null
            for (ev in recentEvents) {
                if (!ev.reachable) failures++
                if (prev != null && prev != ev.reachable) transitions++
                prev = ev.reachable
            }
            return transitions to failures
        }
    }

    private fun scheduleSignalVerification(debounceLoss: Boolean) {
        verifyJob?.cancel()
        verifyJob = scope.launch {
            evaluateSignal(debounceLoss = debounceLoss)
        }
    }

    private suspend fun evaluateSignal(debounceLoss: Boolean) {
        val raw = readRawTransportState()
        if (!raw.hasAnyTransport) {
            if (debounceLoss) {
                delay(HANDOFF_DEBOUNCE_MS)
                val recheck = readRawTransportState()
                if (recheck.hasAnyTransport) {
                    verifyActiveTransportSignal(recheck)
                    return
                }
            }
            recordSignalEvent(reachable = false)
            _networkSnapshot.value = NetworkSnapshot(
                hasWifiTransport = false,
                hasCellularTransport = false,
                hasUsableSignal = false,
                signalQuality = SignalQuality.NONE,
                signalDetail = "No Wi-Fi or mobile signal"
            )
            return
        }

        verifyActiveTransportSignal(raw)
    }

    private suspend fun verifyActiveTransportSignal(raw: RawTransportState) {
        var result = probeLiveInternetSignal()
        var hadRetry = false
        if (!result.reachable) {
            hadRetry = true
            delay(1_000L)
            val latest = readRawTransportState()
            if (!latest.hasAnyTransport) {
                recordSignalEvent(reachable = false)
                _networkSnapshot.value = NetworkSnapshot(
                    hasWifiTransport = false,
                    hasCellularTransport = false,
                    hasUsableSignal = false,
                    signalQuality = SignalQuality.NONE,
                    signalDetail = "No Wi-Fi or mobile signal"
                )
                return
            }
            result = probeLiveInternetSignal()
            val (drops, failures) = recordSignalEvent(reachable = result.reachable)
            val (quality, detail) = NetworkOfflinePolicy.evaluateSignalQuality(
                hasUsableSignal = result.reachable,
                latencyMs = result.latencyMs,
                hadRetry = hadRetry && result.reachable,
                weakRssi = latest.weakWifiRssi,
                recentDropCount = drops,
                recentFailureCount = failures
            )
            _networkSnapshot.value = NetworkSnapshot(
                hasWifiTransport = latest.hasWifi,
                hasCellularTransport = latest.hasCellular,
                hasUsableSignal = result.reachable,
                signalQuality = quality,
                signalDetail = detail
            )
            return
        }

        val latest = readRawTransportState()
        val (drops, failures) = recordSignalEvent(reachable = true)
        val (quality, detail) = NetworkOfflinePolicy.evaluateSignalQuality(
            hasUsableSignal = true,
            latencyMs = result.latencyMs,
            hadRetry = false,
            weakRssi = latest.weakWifiRssi,
            recentDropCount = drops,
            recentFailureCount = failures
        )
        _networkSnapshot.value = NetworkSnapshot(
            hasWifiTransport = latest.hasWifi,
            hasCellularTransport = latest.hasCellular,
            hasUsableSignal = true,
            signalQuality = quality,
            signalDetail = detail
        )
    }

    private suspend fun probeLiveInternetSignal(): ProbeResult = withContext(Dispatchers.IO) {
        for (urlStr in PROBE_URLS) {
            val start = SystemClock.elapsedRealtime()
            val ok = runCatching {
                val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                    requestMethod = "HEAD"
                    instanceFollowRedirects = false
                    connectTimeout = PROBE_TIMEOUT_MS
                    readTimeout = PROBE_TIMEOUT_MS
                    useCaches = false
                }
                try {
                    val code = conn.responseCode
                    code in 200..299
                } finally {
                    conn.disconnect()
                }
            }.getOrDefault(false)
            if (ok) {
                val elapsed = (SystemClock.elapsedRealtime() - start).coerceAtLeast(1L)
                return@withContext ProbeResult(reachable = true, latencyMs = elapsed)
            }
        }
        ProbeResult(reachable = false, latencyMs = null)
    }

    private data class RawTransportState(
        val hasWifi: Boolean,
        val hasCellular: Boolean,
        val osValidated: Boolean,
        val weakWifiRssi: Boolean
    ) {
        val hasAnyTransport: Boolean
            get() = hasWifi || hasCellular
    }

    private fun readInitialSnapshot(): NetworkSnapshot {
        val raw = readRawTransportState()
        val usable = raw.hasAnyTransport && raw.osValidated
        val quality = when {
            !usable -> SignalQuality.NONE
            raw.weakWifiRssi -> SignalQuality.UNSTABLE
            else -> SignalQuality.GOOD
        }
        return NetworkSnapshot(
            hasWifiTransport = raw.hasWifi,
            hasCellularTransport = raw.hasCellular,
            hasUsableSignal = usable,
            signalQuality = quality,
            signalDetail = if (quality == SignalQuality.UNSTABLE) "Weak Wi-Fi signal strength" else null
        )
    }

    private fun readRawTransportState(): RawTransportState {
        val cm = connectivityManager ?: return RawTransportState(
            hasWifi = false,
            hasCellular = false,
            osValidated = true,
            weakWifiRssi = false
        )
        return runCatching {
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            val hasInternetCap = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            if (!hasInternetCap) {
                return@runCatching RawTransportState(
                    hasWifi = false,
                    hasCellular = false,
                    osValidated = false,
                    weakWifiRssi = false
                )
            }
            val hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            val hasOtherNet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            val weakWifi = if (hasWifi && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val rssi = caps.signalStrength
                rssi != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED && rssi <= WEAK_WIFI_RSSI_DBM
            } else {
                false
            }
            RawTransportState(
                hasWifi = hasWifi || hasOtherNet,
                hasCellular = hasCellular,
                osValidated = validated,
                weakWifiRssi = weakWifi
            )
        }.getOrDefault(
            RawTransportState(hasWifi = false, hasCellular = false, osValidated = false, weakWifiRssi = false)
        )
    }
}
