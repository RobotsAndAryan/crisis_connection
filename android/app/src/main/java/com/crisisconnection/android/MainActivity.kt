package com.crisisconnection.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Cloud
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Map
import androidx.compose.material.icons.outlined.MedicalServices
import androidx.compose.material.icons.outlined.QuestionAnswer
import androidx.compose.material.icons.outlined.ReportProblem
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import com.crisisconnection.android.data.CrisisSeedData
import com.crisisconnection.android.theme.CrisisConnectionTheme
import com.crisisconnection.android.theme.LocalCrisisColors
import com.crisisconnection.android.ui.CampStatusIndicator
import kotlinx.coroutines.launch

private enum class AndroidTab(val label: String, val icon: ImageVector) {
    CAMPS("Camps", Icons.Outlined.Map),
    FIELD_AI("Field AI", Icons.Outlined.QuestionAnswer),
    PROTOCOLS("Protocols", Icons.Outlined.MedicalServices)
}

class MainActivity : ComponentActivity() {
    private val repo by lazy { HybridAiRepository() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CrisisConnectionTheme {
                CrisisConnectionAndroidApp(repo)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CrisisConnectionAndroidApp(repo: HybridAiRepository) {
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val semantic = LocalCrisisColors.current
    val dangerWeight by repo.dangerWeight.collectAsState()

    var activeTab by remember { mutableStateOf(AndroidTab.CAMPS) }
    var offlineMode by remember { mutableStateOf(false) }
    var packCached by remember { mutableStateOf(false) }
    var camps by remember { mutableStateOf(CrisisSeedData.initialCamps) }
    var selectedCampId by remember { mutableStateOf("camp-east") }
    var campPendingDestroy by remember { mutableStateOf<AidCampRecord?>(null) }

    var query by remember { mutableStateOf("") }
    var answer by remember {
        mutableStateOf("Ask for the safest camp with open beds, or tap an emergency prompt below.")
    }
    var sourceLabel by remember { mutableStateOf("Ready") }
    var packing by remember { mutableStateOf(false) }
    var asking by remember { mutableStateOf(false) }
    var expandedProtocolId by remember { mutableStateOf("proto-cpr") }

    val rankedRoutes = remember(camps, dangerWeight) {
        SafePathRouter.rankOperationalCamps(450.0, 265.0, camps, dangerWeight)
    }
    val optimalRoute = rankedRoutes.firstOrNull()
    val selectedCamp = camps.firstOrNull { it.id == selectedCampId } ?: camps.first()

    LaunchedEffect(Unit) {
        repo.bootstrapCloudConfig()
    }

    // Live Firestore camp sync strictly when online; detached in Offline mode
    DisposableEffect(offlineMode) {
        val registration = if (!offlineMode) {
            repo.observeCamps(CrisisSeedData.initialCamps) { updated ->
                camps = updated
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
                    "This marks ${target.name} inoperable, zeros open beds, and recalculates evacuation routes."
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        val prior = camps
                        camps = camps.map { c ->
                            if (c.id == target.id) {
                                c.copy(
                                    status = "DESTROYED",
                                    availableBeds = 0,
                                    safetyLevel = 1,
                                    version = c.version + 3
                                )
                            } else c
                        }
                        campPendingDestroy = null
                        scope.launch {
                            if (!offlineMode) {
                                repo.broadcastCampDestroyed(target)
                            }
                            val res = snackbarHostState.showSnackbar(
                                message = "${target.name} marked destroyed. Routes recalculated.",
                                actionLabel = "Undo",
                                duration = SnackbarDuration.Long
                            )
                            if (res == SnackbarResult.ActionPerformed) {
                                camps = prior
                                if (!offlineMode) {
                                    repo.restoreCamp(target)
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
                                text = if (offlineMode) "Offline mode" else "Online",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (offlineMode) semantic.caution else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    },
                    actions = {
                        TextButton(
                            onClick = { offlineMode = !offlineMode },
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
                        optimalRoute = optimalRoute,
                        selectedCamp = selectedCamp,
                        packCached = packCached,
                        packing = packing,
                        onSelectCamp = { selectedCampId = it },
                        onWarmUpPack = {
                            scope.launch {
                                packing = true
                                val warmed = repo.warmUpOnDeviceNano()
                                packCached = true
                                packing = false
                                snackbarHostState.showSnackbar(
                                    if (warmed) {
                                        "Field pack cached and on-device model warmed."
                                    } else {
                                        "Offline camp and protocol pack cached."
                                    }
                                )
                            }
                        },
                        onAdjustBeds = { target, delta ->
                            val nextBeds = (target.availableBeds + delta).coerceIn(0, target.totalBeds)
                            if (nextBeds != target.availableBeds) {
                                val nextStatus = if (nextBeds <= 4) "OVERCROWDED" else "ACTIVE"
                                camps = camps.map { c ->
                                    if (c.id == target.id) {
                                        c.copy(
                                            availableBeds = nextBeds,
                                            status = nextStatus,
                                            version = c.version + 1
                                        )
                                    } else c
                                }
                                if (!offlineMode) {
                                    scope.launch { repo.updateCampBeds(target, nextBeds) }
                                }
                            }
                        },
                        onRequestDestroy = { campPendingDestroy = it }
                    )

                    AndroidTab.FIELD_AI -> FieldAiScreen(
                        query = query,
                        answer = answer,
                        sourceLabel = sourceLabel,
                        asking = asking,
                        onQueryChange = { query = it },
                        onRunQuery = { prompt ->
                            scope.launch {
                                asking = true
                                query = prompt
                                runCatching {
                                    val res = repo.askFieldAssistant(prompt, camps, offlineStrict = offlineMode)
                                    answer = res.text
                                    sourceLabel = res.sourceLabel
                                }.onFailure { err ->
                                    answer = "Unable to answer right now: ${err.message}"
                                    sourceLabel = "Offline cache"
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
                                    val res = repo.askFieldAssistant(prompt, camps, offlineStrict = offlineMode)
                                    answer = res.text
                                    sourceLabel = res.sourceLabel
                                }.onFailure { err ->
                                    answer = "Unable to answer right now: ${err.message}"
                                    sourceLabel = "Offline cache"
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
private fun CampsScreen(
    camps: List<AidCampRecord>,
    optimalRoute: RankedCampRoute?,
    selectedCamp: AidCampRecord,
    packCached: Boolean,
    packing: Boolean,
    onSelectCamp: (String) -> Unit,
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
        // Best Evacuation Camp Card
        optimalRoute?.let { best ->
            item {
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

        // Focused Selected Camp Card (no website-only trend charts or version clutter)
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
    asking: Boolean,
    onQueryChange: (String) -> Unit,
    onRunQuery: (String) -> Unit
) {
    val semantic = LocalCrisisColors.current
    val quickPrompts = listOf(
        "Safest camp with open beds right now",
        "Adult unresponsive and not breathing, give CPR steps",
        "Severe leg bleeding, tourniquet steps and trauma camp"
    )

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .imePadding(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                quickPrompts.forEach { sample ->
                    FilterChip(
                        selected = false,
                        onClick = { onRunQuery(sample) },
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
                label = { Text("Ask about camps, beds, CPR, or trauma") },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2
            )
        }

        item {
            Button(
                onClick = { onRunQuery(query) },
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
                    Text(
                        text = sourceLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = semantic.mutedInk
                    )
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
