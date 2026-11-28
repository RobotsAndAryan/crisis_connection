package com.crisisconnection.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.BluetoothSearching
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.BluetoothDisabled
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.QuestionAnswer
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.crisisconnection.android.data.CrisisSeedData
import com.crisisconnection.android.theme.CrisisConnectionTheme
import com.crisisconnection.android.theme.LocalCrisisColors
import com.crisisconnection.android.ui.CampStatusIndicator
import com.crisisconnection.android.ui.SectorMiniMapCard
import kotlin.math.abs
import kotlinx.coroutines.launch

private enum class AndroidTab(val label: String, val icon: ImageVector) {
    CAMPS("Camps", Icons.Outlined.Map),
    FIELD_AI("Field AI", Icons.Outlined.QuestionAnswer),
    PROTOCOLS("Protocols", Icons.Outlined.MedicalServices)
}

class MainActivity : ComponentActivity() {
    private val repo by lazy { HybridAiRepository(applicationContext) }
    private val bleMesh by lazy { BleMeshManager(applicationContext) }
    private val networkMonitor by lazy { NetworkMonitor(applicationContext) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CrisisConnectionTheme {
                CrisisConnectionAndroidApp(
                    repo = repo,
                    bleMesh = bleMesh,
                    networkMonitor = networkMonitor
                )
            }
        }
    }

    override fun onDestroy() {
        networkMonitor.stop()
        bleMesh.stop()
        repo.close()
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CrisisConnectionAndroidApp(
    repo: HybridAiRepository,
    bleMesh: BleMeshManager,
    networkMonitor: NetworkMonitor
) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val semantic = LocalCrisisColors.current
    val dangerWeight by repo.dangerWeight.collectAsState()
    val aiEngineStatus by repo.aiEngineStatus.collectAsState()
    val bleStatus by bleMesh.bleStatus.collectAsState()
    val blePeerCount by bleMesh.peerCount.collectAsState()
    val lastMeshEvent by bleMesh.lastMeshEvent.collectAsState()
    val networkSnapshot by networkMonitor.networkSnapshot.collectAsState()

    var activeTab by remember { mutableStateOf(AndroidTab.CAMPS) }
    var offlineState by remember { mutableStateOf(OfflineModeState()) }
    var hasProcessedFirstNetworkSnapshot by remember { mutableStateOf(false) }
    val offlineMode = offlineState.offlineMode
    var packCached by remember { mutableStateOf(false) }
    var camps by remember { mutableStateOf(CrisisSeedData.initialCamps) }
    var workerX by remember { mutableStateOf(SafePathRouter.WORKER_X) }
    var workerY by remember { mutableStateOf(SafePathRouter.WORKER_Y) }
    var selectedCampId by remember { mutableStateOf("camp-east") }
    var campPendingDestroy by remember { mutableStateOf<AidCampRecord?>(null) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var unstableOnlineWarningDetail by remember { mutableStateOf<String?>(null) }

    val attemptSwitchToOnline: () -> Unit = {
        when (val decision = NetworkOfflinePolicy.evaluateSwitchToOnline(offlineState, networkSnapshot)) {
            is SwitchToOnlineDecision.Allowed -> {
                offlineState = decision.nextState
                networkMonitor.checkSignalNow()
            }
            is SwitchToOnlineDecision.WarnUnstable -> {
                unstableOnlineWarningDetail = decision.detail
            }
            is SwitchToOnlineDecision.Blocked -> {
                networkMonitor.checkSignalNow()
                scope.launch {
                    snackbarHostState.showSnackbar(decision.reason)
                }
            }
        }
    }

    var query by remember { mutableStateOf("") }
    var answer by remember {
        mutableStateOf("Ask for the safest camp with open beds, water reserves, or trauma protocols.")
    }
    var sourceLabel by remember { mutableStateOf("Ready") }
    var engineDetail by remember { mutableStateOf("") }
    var responseTier by remember { mutableStateOf<AiInferenceTier?>(null) }
    var packing by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var expandedProtocolId by remember { mutableStateOf("proto-cpr") }
    var permissionPrompted by remember { mutableStateOf(false) }

    val latestCamps by rememberUpdatedState(camps)
    val latestOfflineMode by rememberUpdatedState(offlineMode)

    val blePermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        bleMesh.refreshState()
    }

    val rankedRoutes = remember(camps, workerX, workerY, dangerWeight) {
        SafePathRouter.rankOperationalCamps(workerX, workerY, camps, dangerWeight)
    }
    val optimalRoute = rankedRoutes.firstOrNull()
    val selectedCamp = camps.firstOrNull { it.id == selectedCampId } ?: camps.first()

    LaunchedEffect(Unit) {
        repo.bootstrapCloudConfig()
        repo.probeOnDeviceStatus()
        if (!permissionPrompted && bleMesh.isBleHardwareSupported() && !bleMesh.hasRequiredPermissions()) {
            permissionPrompted = true
            blePermissionLauncher.launch(BleMeshManager.requiredPermissions())
        }
    }

    // Observe device Wi-Fi / mobile data AND live internet signal reachability
    DisposableEffect(networkMonitor) {
        networkMonitor.start()
        onDispose {
            networkMonitor.stop()
        }
    }

    LaunchedEffect(networkSnapshot) {
        val isInitial = !hasProcessedFirstNetworkSnapshot
        val previous = offlineState
        val next = NetworkOfflinePolicy.onNetworkChanged(
            current = previous,
            snapshot = networkSnapshot
        )
        hasProcessedFirstNetworkSnapshot = true
        offlineState = next
        if (!isInitial && !previous.offlineMode && next.offlineMode && next.autoOfflineReason != null) {
            snackbarHostState.showSnackbar("${next.autoOfflineReason} · Switched to Offline mode.")
        } else if (!isInitial && previous.offlineMode && !next.offlineMode && previous.autoOfflineReason != null) {
            snackbarHostState.showSnackbar("Internet signal restored · Back in Online mode.")
        }
    }

    // Always-on BLE Mesh lifecycle (runs both when Online and when Offline)
    DisposableEffect(bleMesh) {
        bleMesh.setOnPacketReceived { packet, sourceAddress ->
            scope.launch {
                val merge = BleMeshMerger.mergeIntoList(latestCamps, packet)
                if (merge.accepted && merge.updatedCamp != null) {
                    camps = merge.camps
                    merge.relayPacket?.let { relay ->
                        bleMesh.relayPacket(relay, excludeAddress = sourceAddress)
                    }
                    if (!latestOfflineMode && merge.stateChanged) {
                        repo.bridgeBleCampUpdate(
                            updatedCamp = merge.updatedCamp,
                            sourceCallsign = packet.s,
                            isUndo = packet.undoOverride
                        )
                    }
                }
            }
        }
        bleMesh.start()
        onDispose {
            bleMesh.setOnPacketReceived(null)
            bleMesh.stop()
        }
    }

    // Live Firestore camp sync when online; detached in Offline mode while BLE continues running
    DisposableEffect(offlineMode) {
        var initialHydrated = false
        val registration = if (!offlineMode) {
            repo.observeCamps { remoteSnapshots, hasPendingWrites ->
                val current = latestCamps
                val remoteById = remoteSnapshots.associateBy { it.id }
                val relayToBle = mutableListOf<Pair<AidCampRecord, Boolean>>()
                var anyChanged = false

                val merged = current.map { base ->
                    val remote = remoteById[base.id] ?: return@map base
                    val nextStatus = remote.status ?: base.status
                    val nextBeds = (remote.availableBeds ?: base.availableBeds).coerceIn(0, remote.totalBeds ?: base.totalBeds)
                    val nextTotalBeds = remote.totalBeds ?: base.totalBeds
                    val nextSafety = (remote.safetyLevel ?: base.safetyLevel).coerceIn(1, 10)
                    val nextUncertainty = remote.uncertaintyScore ?: base.uncertaintyScore
                    val nextVersion = remote.version ?: base.version
                    val nextUpdatedMs = remote.lastUpdatedMs
                    val isRemoteUndo = remote.lastUpdatedBy.contains("Undo", ignoreCase = true) ||
                        remote.lastUpdatedBy.contains("Reset", ignoreCase = true)

                    val fieldsDiffer = nextStatus != base.status ||
                        nextBeds != base.availableBeds ||
                        nextSafety != base.safetyLevel ||
                        nextTotalBeds != base.totalBeds

                    val shouldAccept = (!initialHydrated && base.lastUpdatedMs == 0L && (nextVersion >= base.version || fieldsDiffer)) ||
                        nextVersion > base.version ||
                        (nextVersion == base.version && nextUpdatedMs > base.lastUpdatedMs && fieldsDiffer) ||
                        (isRemoteUndo && nextUpdatedMs > base.lastUpdatedMs && fieldsDiffer)

                    if (!shouldAccept) return@map base

                    anyChanged = true
                    val updated = base.copy(
                        status = nextStatus,
                        availableBeds = nextBeds,
                        totalBeds = nextTotalBeds,
                        safetyLevel = nextSafety,
                        uncertaintyScore = nextUncertainty,
                        version = nextVersion,
                        lastUpdatedMs = if (nextUpdatedMs > 0L) nextUpdatedMs else base.lastUpdatedMs
                    )

                    // Guard against echoing Firestore snapshots back to BLE: only relay genuine
                    // remote new-version or remote undo updates after initial hydration.
                    val originatedLocally = hasPendingWrites ||
                        remote.lastUpdatedBy.contains("Android BLE Bridge", ignoreCase = true) ||
                        remote.lastUpdatedBy.contains(bleMesh.callsign, ignoreCase = true)
                    if (initialHydrated && !originatedLocally && (nextVersion > base.version || (isRemoteUndo && fieldsDiffer))) {
                        relayToBle.add(updated to isRemoteUndo)
                    }
                    updated
                }

                initialHydrated = true
                if (anyChanged) {
                    camps = merged
                }
                relayToBle.forEach { (camp, isUndo) ->
                    bleMesh.broadcastCamp(
                        camp = camp,
                        undoOverride = isUndo,
                        hops = 2,
                        timestampMs = camp.lastUpdatedMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                    )
                }
            }
        } else {
            null
        }
        onDispose {
            registration?.remove()
        }
    }

    // Two-step confirmation dialog for destructive Report Camp Destroyed action
    campPendingDestroy?.let { target ->
        AlertDialog(
            onDismissRequest = { campPendingDestroy = null },
            title = { Text("Report ${target.code} destroyed") },
            text = {
                Text(
                    "This marks ${target.name} inoperable, zeros open beds, broadcasts over BLE mesh, and recalculates evacuation routes."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val nowMs = System.currentTimeMillis()
                        val destroyedCamp = target.copy(
                            status = "DESTROYED",
                            availableBeds = 0,
                            safetyLevel = 1,
                            uncertaintyScore = 15,
                            version = target.version + 3,
                            lastUpdatedMs = nowMs
                        )
                        camps = camps.map { c ->
                            if (c.id == target.id) destroyedCamp else c
                        }
                        campPendingDestroy = null
                        bleMesh.broadcastCamp(destroyedCamp, undoOverride = false, timestampMs = nowMs)
                        scope.launch {
                            if (!offlineMode) {
                                repo.broadcastCampDestroyed(destroyedCamp)
                            }
                            val res = snackbarHostState.showSnackbar(
                                message = "${target.name} marked destroyed. Routes recalculated.",
                                actionLabel = "Undo",
                                duration = SnackbarDuration.Long
                            )
                            if (res == SnackbarResult.ActionPerformed) {
                                val undoMs = System.currentTimeMillis()
                                val currentVer = latestCamps.firstOrNull { it.id == target.id }?.version
                                    ?: destroyedCamp.version
                                val restoredCamp = target.copy(
                                    version = maxOf(currentVer + 1, target.version + 4),
                                    lastUpdatedMs = undoMs
                                )
                                camps = latestCamps.map { c ->
                                    if (c.id == target.id) restoredCamp else c
                                }
                                bleMesh.broadcastCamp(restoredCamp, undoOverride = true, timestampMs = undoMs)
                                if (!latestOfflineMode) {
                                    repo.restoreCamp(restoredCamp)
                                }
                            }
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = semantic.hazard,
                        contentColor = MaterialTheme.colorScheme.onError
                    )
                ) {
                    Text("Confirm destroy")
                }
            },
            dismissButton = {
                TextButton(onClick = { campPendingDestroy = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    unstableOnlineWarningDetail?.let { detail ->
        AlertDialog(
            onDismissRequest = { unstableOnlineWarningDetail = null },
            title = { Text("Weak or unstable signal") },
            text = {
                Text(
                    "$detail. Online mode may not be reliable right now — it may be better to stay in Offline mode with local AI and BLE mesh."
                )
            },
            confirmButton = {
                Button(onClick = { unstableOnlineWarningDetail = null }) {
                    Text("Stay Offline")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        unstableOnlineWarningDetail = null
                        offlineState = NetworkOfflinePolicy.onConfirmOnline(offlineState)
                        networkMonitor.checkSignalNow()
                    }
                ) {
                    Text("Switch to Online anyway")
                }
            }
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text("Reset demo scenario?") },
            text = {
                Text(
                    "This restores all 5 Sector Meridian camps, resets your position to (450, 265), broadcasts over BLE mesh, and syncs to cloud when online."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showResetConfirm = false
                        val nowMs = System.currentTimeMillis()
                        val existingById = latestCamps.associateBy { it.id }
                        val resetCamps = CrisisSeedData.initialCamps.map { seed ->
                            val existing = existingById[seed.id]
                            val bumpedVersion = maxOf(existing?.version ?: seed.version, seed.version) + 1
                            seed.copy(
                                version = bumpedVersion,
                                lastUpdatedMs = nowMs
                            )
                        }
                        workerX = SafePathRouter.WORKER_X
                        workerY = SafePathRouter.WORKER_Y
                        selectedCampId = "camp-east"
                        camps = resetCamps
                        resetCamps.forEach { camp ->
                            bleMesh.broadcastCamp(camp, undoOverride = true, timestampMs = nowMs)
                        }
                        scope.launch {
                            if (!latestOfflineMode) {
                                repo.resetDemoInCloud(resetCamps, callsign = bleMesh.callsign)
                            }
                            snackbarHostState.showSnackbar("Demo scenario reset.")
                        }
                    }
                ) {
                    Text("Reset demo")
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text("Cancel")
                }
            }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = if (offlineMode) semantic.cautionContainer else MaterialTheme.colorScheme.surface,
                        titleContentColor = MaterialTheme.colorScheme.onSurface
                    ),
                    title = {
                        Column {
                            Text(
                                text = "Crisis Connection",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Text(
                                text = when {
                                    offlineMode && offlineState.autoOfflineReason != null ->
                                        "${offlineState.autoOfflineReason} · Offline · BLE mesh on"
                                    offlineMode -> "Offline mode · BLE mesh on"
                                    else -> "Online · Dual sync"
                                },
                                style = MaterialTheme.typography.bodySmall,
                                color = if (offlineMode) semantic.caution else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = { showResetConfirm = true },
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.RestartAlt,
                                contentDescription = "Reset demo scenario",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        TextButton(
                            onClick = {
                                if (offlineMode) {
                                    attemptSwitchToOnline()
                                } else {
                                    offlineState = NetworkOfflinePolicy.onSwitchToOffline(offlineState)
                                }
                            },
                            modifier = Modifier.heightIn(min = 48.dp)
                        ) {
                            Icon(
                                imageVector = if (offlineMode) Icons.Outlined.CloudOff else Icons.Outlined.Cloud,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = if (offlineMode) semantic.caution else semantic.safe
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = if (offlineMode) "Offline" else "Online",
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                    }
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                        AndroidTab.entries.forEach { tab ->
                            NavigationBarItem(
                                selected = activeTab == tab,
                                onClick = { activeTab = tab },
                                icon = { Icon(tab.icon, contentDescription = null) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        Spacer(modifier = Modifier.height(12.dp))
                        AndroidTab.entries.forEach { tab ->
                            NavigationRailItem(
                                selected = activeTab == tab,
                                onClick = { activeTab = tab },
                                icon = { Icon(tab.icon, contentDescription = null) },
                                label = { Text(tab.label) }
                            )
                        }
                    }
                }

                when (activeTab) {
                    AndroidTab.CAMPS -> CampsScreen(
                        camps = camps,
                        workerX = workerX,
                        workerY = workerY,
                        optimalRoute = optimalRoute,
                        selectedCamp = selectedCamp,
                        dangerWeight = dangerWeight,
                        useRail = useRail,
                        packCached = packCached,
                        packing = packing,
                        bleStatus = bleStatus,
                        blePeerCount = blePeerCount,
                        bleCallsign = bleMesh.callsign,
                        lastMeshEvent = lastMeshEvent,
                        onBlePillClick = {
                            when (bleStatus) {
                                BleMeshStatus.PERMISSION_REQUIRED -> {
                                    blePermissionLauncher.launch(BleMeshManager.requiredPermissions())
                                }
                                BleMeshStatus.BLUETOOTH_OFF, BleMeshStatus.IDLE -> {
                                    bleMesh.refreshState()
                                }
                                else -> Unit
                            }
                        },
                        onSelectCamp = { selectedCampId = it },
                        onMoveWorker = { nextX, nextY ->
                            workerX = nextX
                            workerY = nextY
                        },
                        onWarmUpPack = {
                            scope.launch {
                                packing = true
                                val result = repo.warmUpOnDeviceNano()
                                packCached = true
                                packing = false
                                snackbarHostState.showSnackbar(result.summary)
                            }
                        },
                        onAdjustBeds = { target, delta ->
                            val nextBeds = (target.availableBeds + delta).coerceIn(0, target.totalBeds)
                            if (nextBeds != target.availableBeds) {
                                val nextStatus = if (nextBeds <= 4) "OVERCROWDED" else "ACTIVE"
                                val nowMs = System.currentTimeMillis()
                                val updatedCamp = target.copy(
                                    availableBeds = nextBeds,
                                    status = nextStatus,
                                    version = target.version + 1,
                                    lastUpdatedMs = nowMs
                                )
                                camps = camps.map { c ->
                                    if (c.id == target.id) updatedCamp else c
                                }
                                bleMesh.broadcastCamp(updatedCamp, undoOverride = false, timestampMs = nowMs)
                                if (!offlineMode) {
                                    scope.launch { repo.updateCampBeds(updatedCamp) }
                                }
                            }
                        },
                        onRequestDestroy = { campPendingDestroy = it }
                    )

                    AndroidTab.FIELD_AI -> FieldAiScreen(
                        query = query,
                        answer = answer,
                        sourceLabel = sourceLabel,
                        engineDetail = engineDetail,
                        responseTier = responseTier,
                        aiEngineStatus = aiEngineStatus,
                        offlineMode = offlineMode,
                        asking = asking,
                        onQueryChange = { query = it },
                        onDownloadLocalGemma = {
                            scope.launch {
                                val res = repo.downloadLocalGemmaModel()
                                snackbarHostState.showSnackbar(res.summary)
                            }
                        },
                        onCancelLocalGemmaDownload = {
                            repo.cancelLocalGemmaDownload()
                        },
                        onGoOnline = {
                            attemptSwitchToOnline()
                        },
                        onRunQuery = { prompt ->
                            scope.launch {
                                asking = true
                                query = prompt
                                runCatching {
                                    val res = repo.askFieldAssistant(
                                        query = prompt,
                                        camps = camps,
                                        offlineStrict = offlineMode,
                                        workerX = workerX,
                                        workerY = workerY
                                    )
                                    answer = res.text
                                    sourceLabel = res.sourceLabel
                                    engineDetail = res.engineDetail
                                    responseTier = res.tier
                                }.onFailure { err ->
                                    answer = "Unable to answer right now: ${err.message}"
                                    sourceLabel = HybridAiRepository.SOURCE_OFFLINE_RULES
                                    engineDetail = err.message ?: "Unexpected query error"
                                    responseTier = AiInferenceTier.OFFLINE_RULES
                                }
                                asking = false
                            }
                        }
                    )

                    AndroidTab.PROTOCOLS -> ProtocolsScreen(
                        expandedProtocolId = expandedProtocolId,
                        onToggleProtocol = { id ->
                            expandedProtocolId = if (expandedProtocolId == id) "" else id
                        },
                        onAskAboutProtocol = { title ->
                            activeTab = AndroidTab.FIELD_AI
                            scope.launch {
                                asking = true
                                val prompt = "Walk me through $title and give the nearest safe evacuation camp."
                                query = prompt
                                runCatching {
                                    val res = repo.askFieldAssistant(
                                        query = prompt,
                                        camps = camps,
                                        offlineStrict = offlineMode,
                                        workerX = workerX,
                                        workerY = workerY
                                    )
                                    answer = res.text
                                    sourceLabel = res.sourceLabel
                                    engineDetail = res.engineDetail
                                    responseTier = res.tier
                                }.onFailure { err ->
                                    answer = "Unable to answer right now: ${err.message}"
                                    sourceLabel = HybridAiRepository.SOURCE_OFFLINE_RULES
                                    engineDetail = err.message ?: "Unexpected query error"
                                    responseTier = AiInferenceTier.OFFLINE_RULES
                                }
                                asking = false
                            }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun BleMeshStatusPill(
    bleStatus: BleMeshStatus,
    peerCount: Int,
    callsign: String,
    lastMeshEvent: String?,
    onClick: () -> Unit
) {
    val semantic = LocalCrisisColors.current
    val peerSuffix = if (peerCount == 1) "1 peer" else "$peerCount peers"
    val (icon, tint, label) = when (bleStatus) {
        BleMeshStatus.ACTIVE -> Triple(
            if (peerCount > 0) Icons.Outlined.Bluetooth else Icons.AutoMirrored.Outlined.BluetoothSearching,
            if (peerCount > 0) semantic.safe else MaterialTheme.colorScheme.secondary,
            "BLE mesh · $peerSuffix"
        )
        BleMeshStatus.PERMISSION_REQUIRED -> Triple(
            Icons.Outlined.BluetoothDisabled,
            semantic.caution,
            "BLE mesh · Tap to enable"
        )
        BleMeshStatus.BLUETOOTH_OFF -> Triple(
            Icons.Outlined.BluetoothDisabled,
            semantic.caution,
            "BLE mesh · Bluetooth off"
        )
        BleMeshStatus.UNAVAILABLE -> Triple(
            Icons.Outlined.BluetoothDisabled,
            semantic.mutedInk,
            "BLE unavailable"
        )
        BleMeshStatus.IDLE -> Triple(
            Icons.AutoMirrored.Outlined.BluetoothSearching,
            semantic.mutedInk,
            "BLE mesh idle"
        )
    }

    val clickable = bleStatus == BleMeshStatus.PERMISSION_REQUIRED ||
        bleStatus == BleMeshStatus.BLUETOOTH_OFF ||
        bleStatus == BleMeshStatus.IDLE

    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, semantic.hairline),
        modifier = Modifier
            .fillMaxWidth()
            .then(if (clickable) Modifier.clickable(onClick = onClick) else Modifier)
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                        tint = tint
                    )
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
                Text(
                    text = callsign,
                    style = MaterialTheme.typography.labelSmall,
                    color = semantic.mutedInk
                )
            }
            if (!lastMeshEvent.isNullOrBlank()) {
                Text(
                    text = lastMeshEvent,
                    style = MaterialTheme.typography.labelSmall,
                    color = semantic.mutedInk
                )
            }
        }
    }
}

@Composable
private fun BestEvacuationCampCard(
    best: RankedCampRoute,
    onSelect: () -> Unit,
    modifier: Modifier = Modifier
) {
    val semantic = LocalCrisisColors.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.large,
        border = BorderStroke(1.dp, semantic.hairline),
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "Best evacuation camp",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "${best.etaMinutes} min",
                    style = MaterialTheme.typography.labelMedium,
                    color = semantic.safe
                )
            }
            Text(
                text = best.camp.name,
                style = MaterialTheme.typography.titleMedium
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${best.distanceKm} km",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface
                )
                Text(
                    text = "${best.camp.availableBeds} open beds",
                    style = MaterialTheme.typography.labelMedium,
                    color = semantic.safe
                )
                Text(
                    text = "Safety ${best.camp.safetyLevel}/10",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun CampsScreen(
    camps: List<AidCampRecord>,
    workerX: Double,
    workerY: Double,
    optimalRoute: RankedCampRoute?,
    selectedCamp: AidCampRecord,
    dangerWeight: Double,
    useRail: Boolean,
    packCached: Boolean,
    packing: Boolean,
    bleStatus: BleMeshStatus,
    blePeerCount: Int,
    bleCallsign: String,
    lastMeshEvent: String?,
    onBlePillClick: () -> Unit,
    onSelectCamp: (String) -> Unit,
    onMoveWorker: (Double, Double) -> Unit,
    onWarmUpPack: () -> Unit,
    onAdjustBeds: (AidCampRecord, Int) -> Unit,
    onRequestDestroy: (AidCampRecord) -> Unit
) {
    val semantic = LocalCrisisColors.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            BleMeshStatusPill(
                bleStatus = bleStatus,
                peerCount = blePeerCount,
                callsign = bleCallsign,
                lastMeshEvent = lastMeshEvent,
                onClick = onBlePillClick
            )
        }

        // Sector Meridian mini-map alongside (tablet) or right above (phone) Best Evacuation Camp card
        if (useRail && optimalRoute != null) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    SectorMiniMapCard(
                        camps = camps,
                        optimalRoute = optimalRoute,
                        selectedCampId = selectedCamp.id,
                        dangerWeight = dangerWeight,
                        onSelectCamp = onSelectCamp,
                        workerX = workerX,
                        workerY = workerY,
                        onMoveWorker = onMoveWorker,
                        modifier = Modifier.weight(1.35f)
                    )
                    BestEvacuationCampCard(
                        best = optimalRoute,
                        onSelect = { onSelectCamp(optimalRoute.camp.id) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        } else {
            item {
                SectorMiniMapCard(
                    camps = camps,
                    optimalRoute = optimalRoute,
                    selectedCampId = selectedCamp.id,
                    dangerWeight = dangerWeight,
                    onSelectCamp = onSelectCamp,
                    workerX = workerX,
                    workerY = workerY,
                    onMoveWorker = onMoveWorker
                )
            }

            optimalRoute?.let { best ->
                item {
                    BestEvacuationCampCard(
                        best = best,
                        onSelect = { onSelectCamp(best.camp.id) }
                    )
                }
            }
        }

        item {
            Button(
                onClick = onWarmUpPack,
                enabled = !packing,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (packCached) "Refresh offline field pack" else "Cache offline field pack")
            }
        }

        // Focused Selected Camp Card
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, semantic.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = selectedCamp.code,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        CampStatusIndicator(selectedCamp.status)
                    }

                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(selectedCamp.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = selectedCamp.sector,
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.mutedInk
                        )
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text("Open beds", style = MaterialTheme.typography.bodySmall, color = semantic.mutedInk)
                            Text(
                                "${selectedCamp.availableBeds}/${selectedCamp.totalBeds}",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                        Column(horizontalAlignment = Alignment.End) {
                            Text("Safety", style = MaterialTheme.typography.bodySmall, color = semantic.mutedInk)
                            Text(
                                "${selectedCamp.safetyLevel}/10",
                                style = MaterialTheme.typography.labelMedium
                            )
                        }
                    }

                    if (selectedCamp.status != "DESTROYED") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = { onAdjustBeds(selectedCamp, -1) },
                                enabled = selectedCamp.availableBeds > 0,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Text("-1 bed")
                            }
                            OutlinedButton(
                                onClick = { onAdjustBeds(selectedCamp, 1) },
                                enabled = selectedCamp.availableBeds < selectedCamp.totalBeds,
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 48.dp)
                            ) {
                                Text("+1 bed")
                            }
                        }
                    }

                    if (selectedCamp.status != "DESTROYED" && !selectedCamp.isMainBase) {
                        OutlinedButton(
                            onClick = { onRequestDestroy(selectedCamp) },
                            border = BorderStroke(1.dp, semantic.hazard.copy(alpha = 0.5f)),
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.hazard),
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                        ) {
                            Icon(Icons.Outlined.ReportProblem, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Report camp destroyed")
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Sector aid camps (${camps.count { it.status != "DESTROYED" }}/${camps.size} active)",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        items(camps, key = { it.id }) { camp ->
            val selected = camp.id == selectedCamp.id
            Surface(
                color = if (selected) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, if (selected) MaterialTheme.colorScheme.secondary else semantic.hairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onSelectCamp(camp.id) }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(camp.name, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = "${camp.code} · Safety ${camp.safetyLevel}/10",
                            style = MaterialTheme.typography.labelSmall,
                            color = semantic.mutedInk
                        )
                    }
                    Text(
                        text = if (camp.status == "DESTROYED") "Destroyed" else "${camp.availableBeds} beds",
                        style = MaterialTheme.typography.labelMedium,
                        color = when {
                            camp.status == "DESTROYED" -> semantic.hazard
                            camp.availableBeds <= 5 -> semantic.caution
                            else -> semantic.safe
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun FieldAiScreen(
    query: String,
    answer: String,
    sourceLabel: String,
    engineDetail: String,
    responseTier: AiInferenceTier?,
    aiEngineStatus: AiEngineStatus,
    offlineMode: Boolean,
    asking: Boolean,
    onQueryChange: (String) -> Unit,
    onDownloadLocalGemma: () -> Unit,
    onCancelLocalGemmaDownload: () -> Unit,
    onGoOnline: () -> Unit,
    onRunQuery: (String) -> Unit
) {
    val semantic = LocalCrisisColors.current
    val focusManager = LocalFocusManager.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val dismissKeyboard: () -> Unit = {
        focusManager.clearFocus(force = true)
        keyboardController?.hide()
    }

    DisposableEffect(Unit) {
        onDispose {
            focusManager.clearFocus(force = true)
            keyboardController?.hide()
        }
    }

    val keyboardDismissNestedScroll = remember(focusManager, keyboardController) {
        object : NestedScrollConnection {
            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                if (source == NestedScrollSource.UserInput && available.y > 6f) {
                    focusManager.clearFocus(force = true)
                    keyboardController?.hide()
                }
                return Offset.Zero
            }
        }
    }

    val quickPrompts = listOf(
        "Safest camp with open beds right now",
        "Which camps have the most water and trauma kits?",
        "Adult unresponsive and not breathing, give CPR steps"
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .nestedScroll(keyboardDismissNestedScroll)
            .pointerInput(Unit) {
                awaitEachGesture {
                    val down = awaitFirstDown(
                        requireUnconsumed = false,
                        pass = PointerEventPass.Initial
                    )
                    val startPos = down.position
                    var dismissedThisGesture = false
                    while (true) {
                        val event = awaitPointerEvent(pass = PointerEventPass.Initial)
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        if (!change.pressed) break
                        if (!dismissedThisGesture) {
                            val dx = change.position.x - startPos.x
                            val dy = change.position.y - startPos.y
                            if (dy > viewConfiguration.touchSlop * 1.5f && dy > abs(dx) * 1.2f) {
                                dismissKeyboard()
                                dismissedThisGesture = true
                            }
                        }
                    }
                }
            },
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.medium,
                border = BorderStroke(1.dp, semantic.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(if (aiEngineStatus.onDeviceReady) semantic.safe else semantic.caution)
                            )
                            Text(
                                text = aiEngineStatus.onDeviceStatusLabel,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                        }
                        Text(
                            text = if (offlineMode) "Offline strict" else aiEngineStatus.cloudModelLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (offlineMode) semantic.caution else MaterialTheme.colorScheme.secondary
                        )
                    }
                    Text(
                        text = aiEngineStatus.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.mutedInk
                    )
                    val dlPct = aiEngineStatus.gemmaDownloadPercent
                    if (dlPct != null && dlPct in 0..99) {
                        LinearProgressIndicator(
                            progress = { (dlPct / 100f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        TextButton(
                            onClick = onCancelLocalGemmaDownload,
                            modifier = Modifier.heightIn(min = 36.dp)
                        ) {
                            Text("Cancel Gemma 4 download", color = semantic.caution)
                        }
                    } else if (aiEngineStatus.canDownloadLocalGemma || (offlineMode && !aiEngineStatus.onDeviceReady)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (aiEngineStatus.canDownloadLocalGemma) {
                                OutlinedButton(
                                    onClick = {
                                        dismissKeyboard()
                                        onDownloadLocalGemma()
                                    },
                                    enabled = !offlineMode,
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 40.dp)
                                ) {
                                    Icon(
                                        Icons.Outlined.Download,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(
                                        text = if (offlineMode) "Go online to get Gemma 4" else "Download Gemma 4",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                            if (offlineMode && !aiEngineStatus.onDeviceReady) {
                                TextButton(
                                    onClick = {
                                        dismissKeyboard()
                                        onGoOnline()
                                    },
                                    modifier = Modifier.heightIn(min = 40.dp)
                                ) {
                                    Text("Go Online", color = MaterialTheme.colorScheme.secondary)
                                }
                            }
                        }
                    }
                }
            }
        }

        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                quickPrompts.forEach { sample ->
                    FilterChip(
                        selected = false,
                        onClick = {
                            dismissKeyboard()
                            onRunQuery(sample)
                        },
                        label = { Text(sample, style = MaterialTheme.typography.bodySmall) },
                        modifier = Modifier.heightIn(min = 48.dp)
                    )
                }
            }
        }

        item {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                label = { Text("Ask about camps, supplies, water, CPR, or trauma") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(
                    onSend = {
                        dismissKeyboard()
                        if (!asking && query.isNotBlank()) {
                            onRunQuery(query)
                        }
                    }
                )
            )
        }

        item {
            Button(
                onClick = {
                    dismissKeyboard()
                    onRunQuery(query)
                },
                enabled = !asking && query.isNotBlank(),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
            ) {
                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (asking) "Working..." else "Send query")
            }
        }

        item {
            val tierColor = when (responseTier) {
                AiInferenceTier.ON_DEVICE_NANO, AiInferenceTier.ON_DEVICE_GEMMA -> semantic.safe
                AiInferenceTier.CLOUD_GEMINI -> MaterialTheme.colorScheme.secondary
                AiInferenceTier.OFFLINE_RULES -> semantic.caution
                null -> semantic.mutedInk
            }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, semantic.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(tierColor)
                        )
                        Text(
                            text = sourceLabel,
                            style = MaterialTheme.typography.labelMedium,
                            color = tierColor
                        )
                    }
                    if (engineDetail.isNotBlank()) {
                        Text(
                            text = engineDetail,
                            style = MaterialTheme.typography.bodySmall,
                            color = semantic.mutedInk
                        )
                    }
                    HorizontalDivider(color = semantic.hairline)
                    Text(
                        text = answer,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                }
            }
        }
    }
}

@Composable
private fun ProtocolsScreen(
    expandedProtocolId: String,
    onToggleProtocol: (String) -> Unit,
    onAskAboutProtocol: (String) -> Unit
) {
    val semantic = LocalCrisisColors.current

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        items(CrisisSeedData.protocols, key = { it.id }) { proto ->
            val expanded = proto.id == expandedProtocolId
            val sevColor = when (proto.severity) {
                "CRITICAL" -> semantic.hazard
                "HIGH" -> semantic.caution
                else -> semantic.mutedInk
            }
            val sevLabel = proto.severity.lowercase().replaceFirstChar { it.uppercase() }

            Surface(
                color = MaterialTheme.colorScheme.surface,
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.dp, semantic.hairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable { onToggleProtocol(proto.id) }
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(proto.title, style = MaterialTheme.typography.titleSmall)
                            Text(proto.category, style = MaterialTheme.typography.bodySmall, color = semantic.mutedInk)
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(sevLabel, style = MaterialTheme.typography.bodySmall, color = sevColor)
                            Icon(
                                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                                contentDescription = if (expanded) "Collapse" else "Expand",
                                tint = semantic.mutedInk
                            )
                        }
                    }

                    if (expanded) {
                        HorizontalDivider(color = semantic.hairline)
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = proto.summary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            proto.steps.forEachIndexed { idx, step ->
                                Text(
                                    text = "${idx + 1}. $step",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                            if (proto.warnings.isNotEmpty()) {
                                Surface(
                                    color = semantic.cautionContainer,
                                    shape = MaterialTheme.shapes.medium,
                                    border = BorderStroke(1.dp, semantic.caution.copy(alpha = 0.35f)),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "Critical warnings",
                                            style = MaterialTheme.typography.labelLarge,
                                            color = semantic.caution
                                        )
                                        proto.warnings.forEach { w ->
                                            Text(text = "• $w", style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                            TextButton(
                                onClick = { onAskAboutProtocol(proto.title) },
                                modifier = Modifier.heightIn(min = 48.dp)
                            ) {
                                Text(
                                    text = "Ask Field AI and find evacuation camp",
                                    color = MaterialTheme.colorScheme.secondary
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}
