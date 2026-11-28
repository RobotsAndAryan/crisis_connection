package com.crisisconnection.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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

data class NetworkSnapshot(
    val hasWifiTransport: Boolean,
    val hasCellularTransport: Boolean,
    val hasUsableSignal: Boolean
) {
    val hasAnyTransport: Boolean
        get() = hasWifiTransport || hasCellularTransport
}

data class OfflineModeState(
    val offlineMode: Boolean = false,
    val manualOffline: Boolean = false,
    val autoOfflineReason: String? = null
)

/**
 * Pure policy governing automatic offline mode transitions:
 * - Stays Online whenever Wi-Fi OR mobile data has a verified live internet signal.
 * - Switches automatically to Offline when BOTH Wi-Fi and mobile data are off, OR when a connected
 *   interface (e.g. Wi-Fi router with dead uplink) receives no real internet signal.
 * - Restores Online automatically when live signal returns, unless the user manually forced Offline.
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

    fun onManualToggle(current: OfflineModeState): OfflineModeState {
        val nextOffline = !current.offlineMode
        return current.copy(
            offlineMode = nextOffline,
            manualOffline = nextOffline,
            autoOfflineReason = null
        )
    }

    fun onForceOnline(current: OfflineModeState): OfflineModeState {
        return current.copy(
            offlineMode = false,
            manualOffline = false,
            autoOfflineReason = null
        )
    }
}

/**
 * Observes Android Wi-Fi & mobile data interfaces via [ConnectivityManager] AND performs active
 * lightweight reachability probes so dead Wi-Fi (connected with no upstream signal) is detected
 * automatically while working mobile data keeps the app Online.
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
    }

    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _networkSnapshot = MutableStateFlow(readInitialSnapshot())
    val networkSnapshot: StateFlow<NetworkSnapshot> = _networkSnapshot.asStateFlow()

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
                // Allow a short Wi-Fi -> mobile data handoff window to avoid flickering offline
                delay(HANDOFF_DEBOUNCE_MS)
                val recheck = readRawTransportState()
                if (recheck.hasAnyTransport) {
                    verifyActiveTransportSignal(recheck)
                    return
                }
                _networkSnapshot.value = NetworkSnapshot(
                    hasWifiTransport = false,
                    hasCellularTransport = false,
                    hasUsableSignal = false
                )
                return
            }
            _networkSnapshot.value = NetworkSnapshot(
                hasWifiTransport = false,
                hasCellularTransport = false,
                hasUsableSignal = false
            )
            return
        }

        verifyActiveTransportSignal(raw)
    }

    private suspend fun verifyActiveTransportSignal(raw: RawTransportState) {
        var reachable = probeLiveInternetSignal()
        if (!reachable) {
            // Confirm once more after 1s so a single transient packet drop doesn't flap offline
            delay(1_000L)
            val latest = readRawTransportState()
            if (!latest.hasAnyTransport) {
                _networkSnapshot.value = NetworkSnapshot(
                    hasWifiTransport = false,
                    hasCellularTransport = false,
                    hasUsableSignal = false
                )
                return
            }
            reachable = probeLiveInternetSignal()
            _networkSnapshot.value = NetworkSnapshot(
                hasWifiTransport = latest.hasWifi,
                hasCellularTransport = latest.hasCellular,
                hasUsableSignal = reachable
            )
            return
        }

        _networkSnapshot.value = NetworkSnapshot(
            hasWifiTransport = raw.hasWifi,
            hasCellularTransport = raw.hasCellular,
            hasUsableSignal = true
        )
    }

    private suspend fun probeLiveInternetSignal(): Boolean = withContext(Dispatchers.IO) {
        for (urlStr in PROBE_URLS) {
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
            if (ok) return@withContext true
        }
        false
    }

    private data class RawTransportState(
        val hasWifi: Boolean,
        val hasCellular: Boolean,
        val osValidated: Boolean
    ) {
        val hasAnyTransport: Boolean
            get() = hasWifi || hasCellular
    }

    private fun readInitialSnapshot(): NetworkSnapshot {
        val raw = readRawTransportState()
        return NetworkSnapshot(
            hasWifiTransport = raw.hasWifi,
            hasCellularTransport = raw.hasCellular,
            hasUsableSignal = raw.hasAnyTransport && raw.osValidated
        )
    }

    private fun readRawTransportState(): RawTransportState {
        val cm = connectivityManager ?: return RawTransportState(hasWifi = false, hasCellular = false, osValidated = true)
        return runCatching {
            val active = cm.activeNetwork
            val caps = active?.let { cm.getNetworkCapabilities(it) }
            val hasInternetCap = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            if (!hasInternetCap) {
                return@runCatching RawTransportState(hasWifi = false, hasCellular = false, osValidated = false)
            }
            val hasWifi = caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            val hasCellular = caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
            val hasOtherNet = caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) ||
                caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            val validated = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            RawTransportState(
                hasWifi = hasWifi || hasOtherNet,
                hasCellular = hasCellular,
                osValidated = validated
            )
        }.getOrDefault(RawTransportState(hasWifi = false, hasCellular = false, osValidated = false))
    }
}
