package com.crisisconnection.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class NetworkSnapshot(
    val hasInternet: Boolean,
    val hasWifi: Boolean
)

data class OfflineModeState(
    val offlineMode: Boolean = false,
    val manualOffline: Boolean = false,
    val autoOfflineReason: String? = null,
    val hasObservedWifi: Boolean = false,
    val lastHasWifi: Boolean = false,
    val lastHasInternet: Boolean = true
)

/**
 * Pure state machine governing automatic offline switching when Wi-Fi is turned off or internet drops,
 * while respecting explicit manual Online/Offline toggles by the field worker.
 */
object NetworkOfflinePolicy {
    fun onNetworkChanged(
        current: OfflineModeState,
        snapshot: NetworkSnapshot,
        isInitial: Boolean
    ): OfflineModeState {
        val wifiTurnedOff = !isInitial && current.lastHasWifi && !snapshot.hasWifi
        val wifiTurnedOn = !isInitial && !current.lastHasWifi && snapshot.hasWifi
        val internetReturned = !isInitial && !current.lastHasInternet && snapshot.hasInternet
        val nextObservedWifi = current.hasObservedWifi || snapshot.hasWifi

        return when {
            // Total connectivity loss (Airplane mode / no Wi-Fi and no cellular)
            !snapshot.hasInternet -> current.copy(
                offlineMode = true,
                autoOfflineReason = if (wifiTurnedOff) "Wi-Fi turned off" else "No internet connection",
                hasObservedWifi = nextObservedWifi,
                lastHasWifi = snapshot.hasWifi,
                lastHasInternet = snapshot.hasInternet
            )

            // User explicitly turned Wi-Fi OFF (even if cellular data remains active)
            wifiTurnedOff -> current.copy(
                offlineMode = true,
                autoOfflineReason = "Wi-Fi turned off",
                hasObservedWifi = nextObservedWifi,
                lastHasWifi = snapshot.hasWifi,
                lastHasInternet = snapshot.hasInternet
            )

            // Wi-Fi turned back ON (or internet restored) after an automatic switch
            (wifiTurnedOn || internetReturned) && !current.manualOffline && current.autoOfflineReason != null -> current.copy(
                offlineMode = false,
                autoOfflineReason = null,
                hasObservedWifi = nextObservedWifi,
                lastHasWifi = snapshot.hasWifi,
                lastHasInternet = snapshot.hasInternet
            )

            else -> current.copy(
                hasObservedWifi = nextObservedWifi,
                lastHasWifi = snapshot.hasWifi,
                lastHasInternet = snapshot.hasInternet
            )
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
 * Observes Android Wi-Fi and overall internet availability in real time via [ConnectivityManager]
 * so turning Wi-Fi off immediately switches Crisis Connection into Offline mode.
 */
class NetworkMonitor(context: Context) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    private val _networkSnapshot = MutableStateFlow(readCurrentSnapshot())
    val networkSnapshot: StateFlow<NetworkSnapshot> = _networkSnapshot.asStateFlow()

    private val activeWifiNetworks = linkedSetOf<Network>()
    private var started = false

    private val defaultCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = refresh()
        override fun onLost(network: Network) = refresh()
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) = refresh()
    }

    private val wifiCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            synchronized(activeWifiNetworks) { activeWifiNetworks.add(network) }
            refresh()
        }

        override fun onLost(network: Network) {
            synchronized(activeWifiNetworks) { activeWifiNetworks.remove(network) }
            refresh()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (!networkCapabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                synchronized(activeWifiNetworks) { activeWifiNetworks.remove(network) }
            }
            refresh()
        }
    }

    fun start() {
        if (started) return
        val cm = connectivityManager ?: return
        started = true
        refresh()
        runCatching {
            cm.registerDefaultNetworkCallback(defaultCallback)
        }
        runCatching {
            val wifiRequest = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
                .build()
            cm.registerNetworkCallback(wifiRequest, wifiCallback)
        }
    }

    fun stop() {
        if (!started) return
        started = false
        val cm = connectivityManager ?: return
        runCatching { cm.unregisterNetworkCallback(defaultCallback) }
        runCatching { cm.unregisterNetworkCallback(wifiCallback) }
        synchronized(activeWifiNetworks) { activeWifiNetworks.clear() }
    }

    private fun refresh() {
        _networkSnapshot.value = readCurrentSnapshot()
    }

    private fun readCurrentSnapshot(): NetworkSnapshot {
        val cm = connectivityManager ?: return NetworkSnapshot(hasInternet = true, hasWifi = false)
        return runCatching {
            val active = cm.activeNetwork
            val activeCaps = active?.let { cm.getNetworkCapabilities(it) }
            val hasInternet = activeCaps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
            val activeIsWifi = activeCaps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true
            val trackedWifi = synchronized(activeWifiNetworks) { activeWifiNetworks.isNotEmpty() }
            NetworkSnapshot(
                hasInternet = hasInternet || trackedWifi,
                hasWifi = activeIsWifi || trackedWifi
            )
        }.getOrDefault(NetworkSnapshot(hasInternet = true, hasWifi = false))
    }
}
