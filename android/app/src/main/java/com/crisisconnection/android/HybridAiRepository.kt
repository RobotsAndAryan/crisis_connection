package com.crisisconnection.android

import android.content.Context
import com.crisisconnection.android.data.CrisisSeedData
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.DownloadStatus
import com.google.firebase.ai.InferenceMode
import com.google.firebase.ai.InferenceSource
import com.google.firebase.ai.OnDeviceConfig
import com.google.firebase.ai.OnDeviceModelStatus
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import java.time.Instant
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

enum class AiInferenceTier {
    ON_DEVICE_NANO,
    ON_DEVICE_GEMMA,
    CLOUD_GEMINI,
    OFFLINE_RULES
}

data class AiEngineStatus(
    val onDeviceStatusLabel: String,
    val onDeviceReady: Boolean,
    val cloudModelLabel: String,
    val detail: String,
    val canDownloadLocalGemma: Boolean = false,
    val gemmaDownloadPercent: Int? = null
)

data class WarmUpResult(
    val warmed: Boolean,
    val summary: String,
    val detail: String
)

data class HybridResponse(
    val text: String,
    val sourceLabel: String,
    val engineDetail: String,
    val tier: AiInferenceTier,
    val ranOnDevice: Boolean
)

data class RemoteCampSnapshot(
    val id: String,
    val status: String?,
    val availableBeds: Int?,
    val totalBeds: Int?,
    val safetyLevel: Int?,
    val uncertaintyScore: Int?,
    val version: Int?,
    val lastUpdatedMs: Long,
    val lastUpdatedBy: String
)

data class BaseCampBroadcast(
    val id: String,
    val title: String,
    val message: String,
    val severity: String,
    val source: String,
    val timestampMs: Long,
    val acknowledged: Boolean = false,
    val viaBleRelay: Boolean = false
)

/**
 * Android Hybrid AI and Firestore Repository powered by Firebase AI Logic (`firebase-ai` + `firebase-ai-ondevice`).
 * - Offline Field Mode: InferenceMode.ONLY_ON_DEVICE (Gemini Nano via AICore) + cloud listener detached
 * - Online Hybrid Mode: InferenceMode.PREFER_ON_DEVICE + live Firestore `aidCamps` listener
 * - Honest Fallback: Deterministic offline responder always labeled `Offline rules fallback` with exact diagnostic reason
 */
@OptIn(PublicPreviewAPI::class)
class HybridAiRepository(context: Context? = null) {
    companion object {
        const val DEFAULT_CLOUD_MODEL = "gemini-3.5-flash-lite"
        const val SOURCE_ON_DEVICE_NANO = "On-device · Gemini Nano"
        const val SOURCE_ON_DEVICE_GEMMA = "On-device · Gemma 4 (LiteRT-LM)"
        const val SOURCE_OFFLINE_RULES = "Offline rules fallback"

        fun formatCloudModelLabel(modelName: String): String {
            return when (modelName.trim().lowercase()) {
                "gemini-3.5-flash-lite" -> "Gemini 3.5 Flash-Lite"
                "gemini-3.8-flash" -> "Gemini 3.8 Flash"
                "gemini-3-flash" -> "Gemini 3 Flash"
                "gemini-2.5-flash-lite" -> "Gemini 2.5 Flash-Lite"
                "gemini-2.5-flash" -> "Gemini 2.5 Flash"
                else -> modelName.trim().ifBlank { "Gemini 3.5 Flash-Lite" }
            }
        }

        internal fun cloudModelCandidates(primary: String): List<String> {
            val ordered = listOf(
                primary.trim().ifBlank { DEFAULT_CLOUD_MODEL },
                "gemini-3.8-flash",
                "gemini-2.5-flash-lite",
                "gemini-2.5-flash"
            )
            return ordered.distinct()
        }

        internal fun isAppCheckOrPermissionError(message: String): Boolean {
            val lower = message.lowercase()
            return lower.contains("app check") ||
                lower.contains("appcheck") ||
                lower.contains("attestation") ||
                lower.contains("debug token") ||
                lower.contains("403") ||
                lower.contains("permission") ||
                lower.contains("unauthenticated") ||
                lower.contains("forbidden")
        }

        internal fun isNetworkUnavailableError(message: String): Boolean {
            val lower = message.lowercase()
            return lower.contains("unable to resolve host") ||
                lower.contains("failed to connect") ||
                lower.contains("network is unreachable") ||
                lower.contains("no address associated") ||
                lower.contains("timeout") ||
                lower.contains("offline")
        }

        internal enum class CampAttribute {
            TRAUMA_KITS,
            BEDS,
            WATER,
            POWER,
            SAFETY,
            ROUTE,
            STATUS
        }

        internal fun matchSpecificCamp(queryLower: String, camps: List<AidCampRecord>): AidCampRecord? {
            val normalizedQuery = queryLower.replace(Regex("[^a-z0-9]+"), " ").trim()
            return camps.firstOrNull { camp ->
                val codeLower = camp.code.lowercase()
                val codeSpaced = codeLower.replace("-", " ")
                val codeShort = Regex("camp-0*(\\d+)").find(codeLower)?.let { "camp ${it.groupValues[1]}" }
                val idLower = camp.id.lowercase()
                val idSpaced = idLower.replace("-", " ")
                val nameLower = camp.name.lowercase()
                val distinctiveTokens = nameLower
                    .split(Regex("[^a-z0-9]+"))
                    .filter { token ->
                        token.length >= 4 && token !in setOf(
                            "field", "camp", "base", "site", "center", "central",
                            "shelter", "clinic", "annex", "bridge", "ridge", "hospital", "relief"
                        )
                    }

                queryLower.contains(codeLower) ||
                    normalizedQuery.contains(codeSpaced) ||
                    (codeShort != null && Regex("\\b${Regex.escape(codeShort)}\\b").containsMatchIn(normalizedQuery)) ||
                    queryLower.contains(idLower) ||
                    normalizedQuery.contains(idSpaced) ||
                    queryLower.contains(nameLower) ||
                    distinctiveTokens.any { tok -> Regex("\\b${Regex.escape(tok)}\\b").containsMatchIn(normalizedQuery) }
            }
        }

        internal fun detectRequestedCampAttributes(queryLower: String): Set<CampAttribute> {
            val attrs = linkedSetOf<CampAttribute>()
            val asksCount = listOf("how many", "number of", "count", "left", "remaining", "have", "available")
                .any { queryLower.contains(it) }
            if (queryLower.contains("trauma kit") || queryLower.contains("kit") || (queryLower.contains("trauma") && asksCount)) {
                attrs.add(CampAttribute.TRAUMA_KITS)
            }
            if (Regex("\\bbeds?\\b").containsMatchIn(queryLower) || queryLower.contains("capacity")) {
                attrs.add(CampAttribute.BEDS)
            }
            val asksWaterPurify = listOf("purif", "boil", "bleach", "cholera", "sanit").any { queryLower.contains(it) }
            if (!asksWaterPurify && (queryLower.contains("water") || queryLower.contains("liter"))) {
                attrs.add(CampAttribute.WATER)
            }
            if (listOf("power", "generator", "battery", "fuel", "electric").any { queryLower.contains(it) }) {
                attrs.add(CampAttribute.POWER)
            }
            if (listOf("safety", "safe", "danger", "risk", "uncertainty").any { queryLower.contains(it) }) {
                attrs.add(CampAttribute.SAFETY)
            }
            if (listOf("route", "distance", "how far", "eta", "how long", "minutes", "km").any { queryLower.contains(it) }) {
                attrs.add(CampAttribute.ROUTE)
            }
            if (listOf("operational", "destroyed", "damaged", "overcrowded", "still open", "is it open").any { queryLower.contains(it) }) {
                attrs.add(CampAttribute.STATUS)
            }
            return attrs
        }

        internal fun isBroadQuery(queryLower: String): Boolean {
            return listOf(
                "overview", "summary", "status of", "tell me about", "everything",
                "all info", "all details", "full ", "report on", "brief",
                "compare", "all camps", "every camp", "safest camp", "best camp",
                "steps", "protocol", "walk me through", "cpr", "tourniquet", "triage",
                "why ", "avoid", "explain", "how do i"
            ).any { queryLower.contains(it) }
        }

        internal fun isNarrowFactQuery(query: String, camps: List<AidCampRecord>): Boolean {
            val qLower = query.lowercase()
            if (isBroadQuery(qLower)) return false
            val attrs = detectRequestedCampAttributes(qLower)
            if (attrs.isEmpty()) return false
            val specificCamp = matchSpecificCamp(qLower, camps)
            return specificCamp != null || (attrs.size == 1 && listOf("how many", "number of", "what is the", "what's the").any { qLower.contains(it) })
        }

        internal fun buildResponseScopeDirective(query: String, camps: List<AidCampRecord>): String {
            return if (isNarrowFactQuery(query, camps)) {
                "[RESPONSE MODE: DIRECT FACT - Answer ONLY the exact number or fact asked in 1 short sentence. Do NOT dump unrelated camp metrics (beds, water, power, routes, notes) unless the camp is DESTROYED.]"
            } else {
                "[RESPONSE MODE: FULL BRIEFING - Give a complete, structured operational answer covering relevant camp metrics, hazards, or step-by-step protocol actions.]"
            }
        }
    }

    private val localGemmaEngine: LocalGemmaEngine? = context?.let { LocalGemmaEngine(it.applicationContext) }
    private val fallbackGemmaState = MutableStateFlow<LocalGemmaState>(LocalGemmaState.NotDownloaded)
    val localGemmaState: StateFlow<LocalGemmaState>
        get() = localGemmaEngine?.state ?: fallbackGemmaState.asStateFlow()

    private val firebaseAvailable: Boolean
        get() = runCatching { FirebaseApp.getInstance(); true }.getOrDefault(false)

    private val ai by lazy {
        val targetApp = runCatching { FirebaseApp.getInstance("crisis-ai") }
            .getOrElse { FirebaseApp.getInstance() }
        Firebase.ai(app = targetApp, backend = GenerativeBackend.googleAI())
    }
    private val defaultAppAi by lazy {
        Firebase.ai(app = FirebaseApp.getInstance(), backend = GenerativeBackend.googleAI())
    }
    private val firestore by lazy { FirebaseFirestore.getInstance() }
    private val remoteConfig by lazy { FirebaseRemoteConfig.getInstance() }
    private val auth by lazy { FirebaseAuth.getInstance() }

    private var cloudModelName: String = DEFAULT_CLOUD_MODEL
    private var cachedNanoModelName: String? = null
    private var lastNanoDiagnostic: String = "AICore status not checked yet"
    private var aiCoreAvailable: Boolean = false

    fun close() {
        localGemmaEngine?.close()
    }

    fun cancelLocalGemmaDownload() {
        localGemmaEngine?.cancelDownload()
    }

    suspend fun downloadLocalGemmaModel(): WarmUpResult {
        val cloudLabel = formatCloudModelLabel(cloudModelName)
        val engine = localGemmaEngine
            ?: return WarmUpResult(
                warmed = false,
                summary = "Local Gemma engine unavailable in this build.",
                detail = "Missing Android application context"
            )

        val dlResult = engine.downloadModel { dlMb, totalMb, pct ->
            _aiEngineStatus.value = AiEngineStatus(
                onDeviceStatusLabel = "Downloading Gemma 4 ($pct%)",
                onDeviceReady = false,
                cloudModelLabel = cloudLabel,
                detail = "Downloading Gemma 4 E2B LiteRT-LM ($dlMb / $totalMb MB)",
                canDownloadLocalGemma = false,
                gemmaDownloadPercent = pct
            )
        }

        return dlResult.fold(
            onSuccess = { file ->
                _aiEngineStatus.value = AiEngineStatus(
                    onDeviceStatusLabel = "Warming Gemma 4...",
                    onDeviceReady = false,
                    cloudModelLabel = cloudLabel,
                    detail = "Initializing LiteRT-LM runtime for ${file.name}",
                    canDownloadLocalGemma = false,
                    gemmaDownloadPercent = 100
                )
                val warmRes = engine.warmUp()
                probeOnDeviceStatus()
                warmRes.fold(
                    onSuccess = { backendInfo ->
                        WarmUpResult(
                            warmed = true,
                            summary = "Gemma 4 downloaded and ready offline ($backendInfo).",
                            detail = "On-device LiteRT-LM ready: $backendInfo"
                        )
                    },
                    onFailure = { err ->
                        val reason = summarizeError(err)
                        WarmUpResult(
                            warmed = false,
                            summary = "Gemma 4 downloaded, init deferred: $reason",
                            detail = reason
                        )
                    }
                )
            },
            onFailure = { err ->
                val reason = summarizeError(err)
                probeOnDeviceStatus()
                WarmUpResult(
                    warmed = false,
                    summary = "Gemma 4 download stopped: $reason",
                    detail = reason
                )
            }
        )
    }

    private val _dangerWeight = MutableStateFlow(0.45)
    val dangerWeight: StateFlow<Double> = _dangerWeight.asStateFlow()

    private val _aiEngineStatus = MutableStateFlow(
        AiEngineStatus(
            onDeviceStatusLabel = "Checking AICore...",
            onDeviceReady = false,
            cloudModelLabel = formatCloudModelLabel(DEFAULT_CLOUD_MODEL),
            detail = "Inspecting Android AICore Gemini Nano availability"
        )
    )
    val aiEngineStatus: StateFlow<AiEngineStatus> = _aiEngineStatus.asStateFlow()

    private fun normalizeCloudModel(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return if (
            trimmed.isEmpty() ||
            trimmed == "gemini-2.5-flash" ||
            trimmed == "gemini-2.5-flash-lite" ||
            trimmed == "gemini-2.0-flash" ||
            trimmed == "gemini-1.5-flash"
        ) {
            DEFAULT_CLOUD_MODEL
        } else {
            trimmed
        }
    }

    suspend fun bootstrapCloudConfig() {
        if (!firebaseAvailable) {
            lastNanoDiagnostic = "Firebase not configured (missing google-services.json)"
            _aiEngineStatus.value = AiEngineStatus(
                onDeviceStatusLabel = "AICore unconfigured",
                onDeviceReady = false,
                cloudModelLabel = formatCloudModelLabel(cloudModelName),
                detail = lastNanoDiagnostic
            )
            return
        }
        runCatching {
            ensureAuthenticated()
            remoteConfig.setDefaultsAsync(
                mapOf(
                    "cloud_model_name" to DEFAULT_CLOUD_MODEL,
                    "danger_weight" to 0.45,
                    "mesh_base_cycle_sec" to 15L
                )
            ).await()
            remoteConfig.fetchAndActivate().await()
            val remoteModel = remoteConfig.getString("cloud_model_name")
            if (remoteModel.isNotBlank()) {
                cloudModelName = normalizeCloudModel(remoteModel)
                _aiEngineStatus.value = _aiEngineStatus.value.copy(
                    cloudModelLabel = formatCloudModelLabel(cloudModelName)
                )
            }
            val remoteWeight = remoteConfig.getDouble("danger_weight")
            if (remoteWeight in 0.1..1.5) _dangerWeight.value = remoteWeight
        }
    }

    suspend fun ensureCloudAuthReady(): Boolean = ensureAuthenticated()

    private suspend fun ensureAuthenticated(): Boolean {
        if (!firebaseAvailable) return false
        return runCatching {
            if (auth.currentUser == null) {
                auth.signInAnonymously().await()
            }
            auth.currentUser != null
        }.getOrDefault(false)
    }

    /**
     * Probes Android AICore via `firebase-ai-ondevice` (`OnDeviceExtension.checkStatus()`)
     * so Field AI honestly displays whether real Gemini Nano NPU inference is available.
     */
    suspend fun probeOnDeviceStatus(): AiEngineStatus {
        val cloudLabel = formatCloudModelLabel(cloudModelName)
        val gemmaState = localGemmaEngine?.refreshModelPresence() ?: LocalGemmaState.NotDownloaded

        if (gemmaState is LocalGemmaState.Downloading) {
            return AiEngineStatus(
                onDeviceStatusLabel = "Downloading Gemma 4 (${gemmaState.percent}%)",
                onDeviceReady = false,
                cloudModelLabel = cloudLabel,
                detail = "Downloading Gemma 4 E2B LiteRT-LM (${gemmaState.downloadedMb} / ${gemmaState.totalMb} MB)",
                canDownloadLocalGemma = false,
                gemmaDownloadPercent = gemmaState.percent
            ).also { _aiEngineStatus.value = it }
        }

        aiCoreAvailable = false
        val aiCoreStatus = if (!firebaseAvailable) {
            lastNanoDiagnostic = "Firebase not configured (missing google-services.json)"
            null
        } else {
            runCatching {
                val model = ai.generativeModel(
                    modelName = cloudModelName,
                    onDeviceConfig = OnDeviceConfig(mode = InferenceMode.ONLY_ON_DEVICE)
                )
                val ext = model.onDeviceExtension
                if (ext == null) {
                    lastNanoDiagnostic = "firebase-ai-ondevice extension is not registered in this build"
                    null
                } else {
                    val modelStatus = ext.checkStatus()
                    when (modelStatus) {
                        OnDeviceModelStatus.AVAILABLE -> {
                            aiCoreAvailable = true
                            val nanoName = runCatching { ext.getModelName() }.getOrNull()
                                ?.takeIf { it.isNotBlank() }
                            cachedNanoModelName = nanoName
                            lastNanoDiagnostic = "AICore Gemini Nano ready${nanoName?.let { " ($it)" } ?: ""}"
                            AiEngineStatus(
                                onDeviceStatusLabel = "Gemini Nano ready",
                                onDeviceReady = true,
                                cloudModelLabel = cloudLabel,
                                detail = lastNanoDiagnostic,
                                canDownloadLocalGemma = false
                            )
                        }

                        OnDeviceModelStatus.DOWNLOADABLE -> {
                            lastNanoDiagnostic = "Gemini Nano downloadable via AICore (tap Cache offline field pack)"
                            AiEngineStatus(
                                onDeviceStatusLabel = "Gemini Nano downloadable",
                                onDeviceReady = false,
                                cloudModelLabel = cloudLabel,
                                detail = lastNanoDiagnostic,
                                canDownloadLocalGemma = localGemmaEngine != null && gemmaState !is LocalGemmaState.Ready
                            )
                        }

                        OnDeviceModelStatus.DOWNLOADING -> {
                            lastNanoDiagnostic = "AICore is downloading Gemini Nano in background"
                            AiEngineStatus(
                                onDeviceStatusLabel = "Gemini Nano downloading",
                                onDeviceReady = false,
                                cloudModelLabel = cloudLabel,
                                detail = lastNanoDiagnostic,
                                canDownloadLocalGemma = false
                            )
                        }

                        else -> {
                            lastNanoDiagnostic = "AICore unavailable on this device"
                            null
                        }
                    }
                }
            }.getOrElse { err ->
                lastNanoDiagnostic = "AICore check failed: ${summarizeError(err)}"
                null
            }
        }

        val resolved = when {
            aiCoreStatus != null && aiCoreStatus.onDeviceReady -> aiCoreStatus
            gemmaState is LocalGemmaState.Ready -> AiEngineStatus(
                onDeviceStatusLabel = "Gemma 4 local ready",
                onDeviceReady = true,
                cloudModelLabel = cloudLabel,
                detail = "On-device ${gemmaState.modelName} (LiteRT-LM) ready offline",
                canDownloadLocalGemma = false
            )
            localGemmaEngine != null && !localGemmaEngine.isRuntimeSupported() -> AiEngineStatus(
                onDeviceStatusLabel = "Emulator offline engine",
                onDeviceReady = false,
                cloudModelLabel = cloudLabel,
                detail = "Android Emulator uses Cloud Gemini when Online and smart local rules when Offline (LiteRT-LM SIMD requires a physical Android device)",
                canDownloadLocalGemma = false
            )
            aiCoreStatus != null -> aiCoreStatus
            gemmaState is LocalGemmaState.Error -> AiEngineStatus(
                onDeviceStatusLabel = "Local AI unavailable",
                onDeviceReady = false,
                cloudModelLabel = cloudLabel,
                detail = "$lastNanoDiagnostic · Gemma 4 error: ${gemmaState.message}",
                canDownloadLocalGemma = localGemmaEngine != null && localGemmaEngine.isRuntimeSupported()
            )
            else -> AiEngineStatus(
                onDeviceStatusLabel = "AICore unavailable",
                onDeviceReady = false,
                cloudModelLabel = cloudLabel,
                detail = if (localGemmaEngine != null && localGemmaEngine.isRuntimeSupported()) {
                    "AICore unsupported on this phone · Download Gemma 4 for offline AI or stay Online for Cloud Gemini"
                } else {
                    "$lastNanoDiagnostic; offline queries use rules fallback"
                },
                canDownloadLocalGemma = localGemmaEngine != null && localGemmaEngine.isRuntimeSupported()
            )
        }

        _aiEngineStatus.value = resolved
        return resolved
    }

    /**
     * Pre-departure warm-up: inspects `OnDeviceExtension.checkStatus()`, downloads Gemini Nano
     * if `DOWNLOADABLE`, and calls `warmUp()` when `AVAILABLE`. Reports honest diagnostic results.
     */
    suspend fun warmUpOnDeviceNano(): WarmUpResult {
        val cloudLabel = formatCloudModelLabel(cloudModelName)
        if (!firebaseAvailable) {
            val detail = "Firebase not configured (missing google-services.json)"
            lastNanoDiagnostic = detail
            _aiEngineStatus.value = AiEngineStatus(
                onDeviceStatusLabel = "AICore unconfigured",
                onDeviceReady = false,
                cloudModelLabel = cloudLabel,
                detail = detail
            )
            return WarmUpResult(
                warmed = false,
                summary = "Offline camp and protocol pack cached (rules fallback only).",
                detail = detail
            )
        }

        return runCatching {
            val model = ai.generativeModel(
                modelName = cloudModelName,
                onDeviceConfig = OnDeviceConfig(mode = InferenceMode.ONLY_ON_DEVICE)
            )
            val ext = model.onDeviceExtension
            if (ext == null) {
                val detail = "firebase-ai-ondevice extension is unavailable"
                lastNanoDiagnostic = detail
                _aiEngineStatus.value = AiEngineStatus(
                    onDeviceStatusLabel = "AICore extension missing",
                    onDeviceReady = false,
                    cloudModelLabel = cloudLabel,
                    detail = detail
                )
                return@runCatching WarmUpResult(
                    warmed = false,
                    summary = "Offline camp and protocol pack cached (rules fallback active).",
                    detail = detail
                )
            }

            var status = ext.checkStatus()
            if (status == OnDeviceModelStatus.DOWNLOADABLE) {
                var downloadError: String? = null
                ext.download().collect { dl ->
                    when (dl) {
                        is DownloadStatus.DownloadStarted -> {
                            _aiEngineStatus.value = AiEngineStatus(
                                onDeviceStatusLabel = "Downloading Gemini Nano",
                                onDeviceReady = false,
                                cloudModelLabel = cloudLabel,
                                detail = "Downloading AICore model (${dl.bytesToDownload / (1024 * 1024)} MB)"
                            )
                        }
                        is DownloadStatus.DownloadInProgress -> {
                            _aiEngineStatus.value = AiEngineStatus(
                                onDeviceStatusLabel = "Downloading Gemini Nano",
                                onDeviceReady = false,
                                cloudModelLabel = cloudLabel,
                                detail = "Downloaded ${dl.totalBytesDownloaded / (1024 * 1024)} MB via AICore"
                            )
                        }
                        is DownloadStatus.DownloadCompleted -> {
                            status = OnDeviceModelStatus.AVAILABLE
                        }
                        is DownloadStatus.DownloadFailed -> {
                            downloadError = summarizeError(dl.exception)
                        }
                    }
                }
                if (downloadError != null) {
                    val detail = "AICore model download failed: $downloadError"
                    lastNanoDiagnostic = detail
                    _aiEngineStatus.value = AiEngineStatus(
                        onDeviceStatusLabel = "AICore download failed",
                        onDeviceReady = false,
                        cloudModelLabel = cloudLabel,
                        detail = detail
                    )
                    return@runCatching WarmUpResult(
                        warmed = false,
                        summary = "Offline pack cached. Gemini Nano download failed.",
                        detail = detail
                    )
                }
            }

            if (status == OnDeviceModelStatus.AVAILABLE) {
                ext.warmUp()
                val nanoName = runCatching { ext.getModelName() }.getOrNull()
                    ?.takeIf { it.isNotBlank() }
                cachedNanoModelName = nanoName
                val detail = "AICore NPU warmed${nanoName?.let { " ($it)" } ?: " (Gemini Nano)"}"
                lastNanoDiagnostic = detail
                _aiEngineStatus.value = AiEngineStatus(
                    onDeviceStatusLabel = "Gemini Nano ready",
                    onDeviceReady = true,
                    cloudModelLabel = cloudLabel,
                    detail = detail
                )
                WarmUpResult(
                    warmed = true,
                    summary = "Field pack cached and Gemini Nano warmed on NPU.",
                    detail = detail
                )
            } else {
                // AICore unavailable on this handset; warm up downloaded Local Gemma 4 if installed
                val gemmaEngine = localGemmaEngine
                if (gemmaEngine != null && gemmaEngine.isModelDownloaded()) {
                    val gemmaWarm = gemmaEngine.warmUp()
                    probeOnDeviceStatus()
                    return@runCatching gemmaWarm.fold(
                        onSuccess = { info ->
                            WarmUpResult(
                                warmed = true,
                                summary = "Field pack cached and Local Gemma 4 warmed ($info).",
                                detail = "LiteRT-LM warmed: $info"
                            )
                        },
                        onFailure = { err ->
                            val reason = summarizeError(err)
                            WarmUpResult(
                                warmed = false,
                                summary = "Field pack cached. Local Gemma 4 init deferred: $reason",
                                detail = reason
                            )
                        }
                    )
                }

                val detail = when (status) {
                    OnDeviceModelStatus.DOWNLOADING -> "AICore is still downloading Gemini Nano"
                    else -> "AICore unavailable on this device"
                }
                lastNanoDiagnostic = detail
                probeOnDeviceStatus()
                WarmUpResult(
                    warmed = false,
                    summary = if (gemmaEngine != null && gemmaEngine.isRuntimeSupported() && status != OnDeviceModelStatus.DOWNLOADING) {
                        "Offline pack cached. Open Field AI to download Local Gemma 4 for offline neural AI."
                    } else {
                        "Offline pack cached. $detail (rules fallback active offline)."
                    },
                    detail = detail
                )
            }
        }.getOrElse { err ->
            val detail = "AICore warm-up failed: ${summarizeError(err)}"
            lastNanoDiagnostic = detail
            _aiEngineStatus.value = AiEngineStatus(
                onDeviceStatusLabel = "AICore unavailable",
                onDeviceReady = false,
                cloudModelLabel = cloudLabel,
                detail = detail
            )
            WarmUpResult(
                warmed = false,
                summary = "Offline pack cached. Gemini Nano unavailable (rules fallback active).",
                detail = detail
            )
        }
    }

    /**
     * Subscribes to live Firestore `aidCamps` updates when online; returns null when Firebase
     * isn't configured. Callers remove the returned registration when entering Offline mode.
     */
    fun observeCamps(
        onSnapshot: (List<RemoteCampSnapshot>, Boolean) -> Unit
    ): ListenerRegistration? {
        if (!firebaseAvailable) return null
        return runCatching {
            firestore.collection("aidCamps").addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || snapshot.isEmpty) return@addSnapshotListener
                val hasPendingWrites = snapshot.metadata.hasPendingWrites()
                val parsed = snapshot.documents.map { doc ->
                    val iso = doc.getString("lastUpdated")
                    val epochMs = iso?.let {
                        runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
                    } ?: 0L
                    RemoteCampSnapshot(
                        id = doc.id,
                        status = doc.getString("status"),
                        availableBeds = doc.getLong("availableBeds")?.toInt(),
                        totalBeds = doc.getLong("totalBeds")?.toInt(),
                        safetyLevel = doc.getLong("safetyLevel")?.toInt(),
                        uncertaintyScore = doc.getLong("uncertaintyScore")?.toInt(),
                        version = doc.getLong("version")?.toInt(),
                        lastUpdatedMs = epochMs,
                        lastUpdatedBy = doc.getString("lastUpdatedBy").orEmpty()
                    )
                }
                onSnapshot(parsed, hasPendingWrites)
            }
        }.getOrNull()
    }

    /**
     * Subscribes to live Base Camp Broadcasts and sector emergency alerts from Firestore `emergencyAlerts`
     * while online, so field handsets on Wi-Fi or mobile data receive command dispatches immediately.
     */
    fun observeBroadcasts(
        onBroadcasts: (List<BaseCampBroadcast>) -> Unit
    ): ListenerRegistration? {
        if (!firebaseAvailable) return null
        return runCatching {
            firestore.collection("emergencyAlerts").addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null) return@addSnapshotListener
                val items = snapshot.documents.mapNotNull { doc ->
                    val title = doc.getString("title")?.trim().orEmpty()
                    val message = doc.getString("message")?.trim().orEmpty()
                    if (title.isEmpty() && message.isEmpty()) return@mapNotNull null
                    val severity = doc.getString("severity")?.trim()?.uppercase().orEmpty()
                        .ifBlank { "INFO" }
                    val source = doc.getString("source")?.trim().orEmpty()
                        .ifBlank { "Base Camp Broadcast" }
                    val rawTs = doc.get("timestamp")
                    val tsMs = when (rawTs) {
                        is com.google.firebase.Timestamp -> rawTs.toDate().time
                        is String -> runCatching { Instant.parse(rawTs).toEpochMilli() }.getOrNull() ?: 0L
                        is Number -> rawTs.toLong()
                        else -> 0L
                    }
                    val normalizedSeverity = when (severity) {
                        "CRITICAL", "URGENT" -> "CRITICAL"
                        "WARNING", "WARN", "HIGH" -> "WARNING"
                        else -> "INFO"
                    }
                    val ack = doc.getBoolean("acknowledged") ?: false
                    BaseCampBroadcast(
                        id = doc.id,
                        title = title.ifBlank { "Base Camp Broadcast" },
                        message = message.ifBlank { title },
                        severity = normalizedSeverity,
                        source = source,
                        timestampMs = tsMs,
                        acknowledged = ack,
                        viaBleRelay = false
                    )
                }.sortedByDescending { it.timestampMs }
                onBroadcasts(items)
            }
        }.getOrNull()
    }

    /**
     * Field Worker Hybrid Query:
     * 1A. Real on-device Gemini Nano via Android AICore (`firebase-ai-ondevice`) when available.
     * 1B. Real on-device Gemma 4 via LiteRT-LM (`LocalGemmaEngine`) when downloaded (works on any Android phone!).
     * 2. Resilient Cloud Gemini via Firebase AI Logic when online (`!offlineStrict`), retrying
     *    backup Gemini models and falling back to `[DEFAULT]` FirebaseApp if `"crisis-ai"` fails
     *    due to an unregistered debug App Check token.
     * 3. Honest deterministic `Offline rules fallback` with exact diagnostic cause when none ran.
     */
    suspend fun askFieldAssistant(
        query: String,
        camps: List<AidCampRecord>,
        offlineStrict: Boolean,
        workerX: Double = SafePathRouter.WORKER_X,
        workerY: Double = SafePathRouter.WORKER_Y
    ): HybridResponse {
        val ranked = SafePathRouter.rankOperationalCamps(workerX, workerY, camps, _dangerWeight.value)
        val localStatus = probeOnDeviceStatus()

        val campContext = camps.joinToString("\n") { c ->
            val route = ranked.firstOrNull { it.camp.id == c.id }
            val routeText = route?.let { "Dist=${it.distanceKm}km, ETA=${it.etaMinutes}m" } ?: "Excluded from safe routes"
            "- [${c.code}] ${c.name}: Status=${c.status}, Beds=${c.availableBeds}/${c.totalBeds}, Safety=${c.safetyLevel}/10, Water=${c.waterLiters}L, TraumaKits=${c.traumaKits}, Power=${c.powerHoursLeft}h, $routeText"
        }
        val scopeDirective = buildResponseScopeDirective(query, camps)
        val systemInstructions = """
            YOU ARE CRISIS CONNECTION ANDROID FIELD AI.
            Use ONLY the live aid camp data below. Never invent numbers that contradict the data.

            RESPONSE CALIBRATION (CRITICAL IN EMERGENCIES):
            - Match response length strictly to how specific the question is.
            - SPECIFIC FACT QUESTION (e.g., "what is the number of trauma kits in CAMP-01?"): Reply with ONLY the requested figure in 1 short sentence (e.g., "St. Jude Field Hospital (CAMP-01) has 24 trauma kits."). Do NOT add unrelated beds, water, power, or route details unless asked or unless that camp is DESTROYED.
            - BROAD QUESTION (e.g., "status of CAMP-01", "safest camp right now", "CPR steps", "sector summary"): Give a complete, structured operational briefing with relevant metrics, warnings, or numbered steps.

            FIELD WORKER POSITION: (${workerX.toInt()}, ${workerY.toInt()}) in Sector Meridian (1000x580)

            LIVE AID CAMPS:
            $campContext
        """.trimIndent()
        val scopedUserQuery = "$scopeDirective\n$query"
        val promptText = "$systemInstructions\n\nFIELD WORKER QUERY:\n$scopedUserQuery"

        var localFailureNote = lastNanoDiagnostic

        // Tier 1A: On-device Gemini Nano via Android AICore (`firebase-ai-ondevice`)
        if (firebaseAvailable && aiCoreAvailable) {
            val nanoAttempt = runCatching {
                val model = ai.generativeModel(
                    modelName = cloudModelName,
                    onDeviceConfig = OnDeviceConfig(mode = InferenceMode.ONLY_ON_DEVICE)
                )
                val response = model.generateContent(promptText)
                val generatedText = response.text?.trim()
                if (generatedText.isNullOrBlank()) {
                    throw IllegalStateException("Gemini Nano returned an empty response")
                }
                val modelId = response.modelVersion?.takeIf { it.isNotBlank() }
                    ?: cachedNanoModelName
                    ?: "Gemini Nano"
                HybridResponse(
                    text = generatedText,
                    sourceLabel = SOURCE_ON_DEVICE_NANO,
                    engineDetail = "On-device NPU inference via Android AICore ($modelId)",
                    tier = AiInferenceTier.ON_DEVICE_NANO,
                    ranOnDevice = true
                )
            }
            nanoAttempt.getOrNull()?.let { return it }
            nanoAttempt.exceptionOrNull()?.let { err ->
                localFailureNote = "Gemini Nano error: ${summarizeError(err)}"
            }
        }

        // Tier 1B: Universal On-device Gemma 4 via Google AI Edge LiteRT-LM (physical Android devices)
        val gemmaEngine = localGemmaEngine
        if (gemmaEngine != null && gemmaEngine.isRuntimeSupported() && gemmaEngine.isModelDownloaded()) {
            val gemmaAttempt = runCatching {
                val (replyText, engineLabel) = gemmaEngine.generate(
                    systemInstruction = systemInstructions,
                    prompt = scopedUserQuery
                )
                HybridResponse(
                    text = replyText,
                    sourceLabel = SOURCE_ON_DEVICE_GEMMA,
                    engineDetail = "On-device local LLM via $engineLabel",
                    tier = AiInferenceTier.ON_DEVICE_GEMMA,
                    ranOnDevice = true
                )
            }
            gemmaAttempt.getOrNull()?.let { return it }
            gemmaAttempt.exceptionOrNull()?.let { err ->
                localFailureNote = "Local Gemma 4 error: ${summarizeError(err)}"
            }
        }

        // Tier 2: Resilient Cloud Gemini via Firebase AI Logic when Online (`!offlineStrict`)
        if (!offlineStrict && firebaseAvailable) {
            val modelCandidates = cloudModelCandidates(cloudModelName)
            val hasSeparateAiApp = runCatching {
                FirebaseApp.getInstance("crisis-ai").name != FirebaseApp.getInstance().name
            }.getOrDefault(false)
            val aiClients = if (hasSeparateAiApp) {
                listOf("crisis-ai" to ai, "default" to defaultAppAi)
            } else {
                listOf("default" to ai)
            }

            var lastCloudError = ""
            outer@ for ((clientIdx, pair) in aiClients.withIndex()) {
                val clientAi = pair.second
                var sawAppCheckError = false

                for (candidateModel in modelCandidates) {
                    val cloudAttempt = runCatching {
                        // Use PREFER_ON_DEVICE only on the primary call if AICore was ready; otherwise pure cloud
                        // avoids firebase-ai-ondevice failing before reaching the Gemini cloud endpoint.
                        val model = clientAi.generativeModel(modelName = candidateModel)
                        val response = model.generateContent(promptText)
                        val generatedText = response.text?.trim()
                        if (generatedText.isNullOrBlank()) {
                            throw IllegalStateException("Cloud Gemini returned an empty response")
                        }
                        val onDevice = response.inferenceSource == InferenceSource.ON_DEVICE
                        if (onDevice) {
                            val modelId = response.modelVersion?.takeIf { it.isNotBlank() }
                                ?: cachedNanoModelName
                                ?: "Gemini Nano"
                            HybridResponse(
                                text = generatedText,
                                sourceLabel = SOURCE_ON_DEVICE_NANO,
                                engineDetail = "On-device NPU inference via Android AICore ($modelId)",
                                tier = AiInferenceTier.ON_DEVICE_NANO,
                                ranOnDevice = true
                            )
                        } else {
                            val modelId = response.modelVersion?.takeIf { it.isNotBlank() } ?: candidateModel
                            val candidateLabel = formatCloudModelLabel(candidateModel)
                            val directNote = if (clientIdx > 0) " [direct app]" else ""
                            HybridResponse(
                                text = generatedText,
                                sourceLabel = "Cloud · $candidateLabel",
                                engineDetail = "Cloud LLM via Firebase AI Logic ($modelId)$directNote; local skipped ($localFailureNote)",
                                tier = AiInferenceTier.CLOUD_GEMINI,
                                ranOnDevice = false
                            )
                        }
                    }

                    cloudAttempt.getOrNull()?.let { return it }

                    val errMsg = cloudAttempt.exceptionOrNull()?.let { summarizeError(it) } ?: "Unknown cloud error"
                    lastCloudError = errMsg
                    if (isNetworkUnavailableError(errMsg)) {
                        break@outer
                    }
                    if (isAppCheckOrPermissionError(errMsg)) {
                        sawAppCheckError = true
                        break
                    }
                }

                if (!sawAppCheckError) {
                    break
                }
            }

            val cloudPrefix = if (isAppCheckOrPermissionError(lastCloudError)) {
                "Cloud App Check error"
            } else {
                "Cloud error"
            }
            return HybridResponse(
                text = buildLocalFallback(query, ranked, camps),
                sourceLabel = SOURCE_OFFLINE_RULES,
                engineDetail = "${localStatus.onDeviceStatusLabel}; $cloudPrefix: $lastCloudError",
                tier = AiInferenceTier.OFFLINE_RULES,
                ranOnDevice = false
            )
        }

        // Tier 3: Honest deterministic offline rules fallback
        val fallbackReason = when {
            localFailureNote.startsWith("Local Gemma 4 error:") ->
                "$localFailureNote; answered with offline rules engine"
            !firebaseAvailable && localGemmaEngine?.isModelDownloaded() != true ->
                "Firebase not configured and Local Gemma 4 not downloaded"
            offlineStrict ->
                "${localStatus.onDeviceStatusLabel}; offline strict mode active (answered with offline rules engine)"
            else ->
                "${localStatus.onDeviceStatusLabel}; $localFailureNote"
        }

        return HybridResponse(
            text = buildLocalFallback(query, ranked, camps),
            sourceLabel = SOURCE_OFFLINE_RULES,
            engineDetail = fallbackReason,
            tier = AiInferenceTier.OFFLINE_RULES,
            ranOnDevice = false
        )
    }

    private fun summarizeError(err: Throwable): String {
        val raw = err.message?.trim().orEmpty().ifBlank { err::class.simpleName ?: "Error" }
        return raw.replace("\n", " ").replace(Regex("\\s+"), " ").take(120)
    }

    /**
     * Deterministic offline responder grounded in live [camps], [SafePathRouter], and [CrisisSeedData.protocols].
     * Always surfaced under `Offline rules fallback` so responders know no neural LLM generated the reply.
     */
    internal fun buildLocalFallback(
        query: String,
        ranked: List<RankedCampRoute>,
        camps: List<AidCampRecord>
    ): String {
        val qLower = query.lowercase()
        val operational = camps.filter { it.status != "DESTROYED" }
        val destroyed = camps.filter { it.status == "DESTROYED" }
        val damaged = camps.filter { it.status == "DAMAGED" }

        // 1. Direct query about a specific named camp or code
        val mentionedCamp = matchSpecificCamp(qLower, camps)
        if (mentionedCamp != null) {
            val route = ranked.firstOrNull { it.camp.id == mentionedCamp.id }
            val alternative = ranked.firstOrNull { it.camp.id != mentionedCamp.id }
            val requestedAttrs = detectRequestedCampAttributes(qLower)

            // Focused answer when responder asks for specific metric(s) of a camp (saves critical time)
            if (requestedAttrs.isNotEmpty() && !isBroadQuery(qLower)) {
                val facts = mutableListOf<String>()
                if (CampAttribute.TRAUMA_KITS in requestedAttrs) {
                    facts.add("${mentionedCamp.traumaKits} trauma kits")
                }
                if (CampAttribute.BEDS in requestedAttrs) {
                    facts.add("${mentionedCamp.availableBeds}/${mentionedCamp.totalBeds} open beds")
                }
                if (CampAttribute.WATER in requestedAttrs) {
                    facts.add("${mentionedCamp.waterLiters} L water")
                }
                if (CampAttribute.POWER in requestedAttrs) {
                    facts.add("${mentionedCamp.powerHoursLeft}h backup power")
                }
                if (CampAttribute.SAFETY in requestedAttrs) {
                    facts.add("safety ${mentionedCamp.safetyLevel}/10 (uncertainty ${mentionedCamp.uncertaintyScore}%)")
                }
                if (CampAttribute.ROUTE in requestedAttrs) {
                    if (route != null) {
                        facts.add("${route.distanceKm} km (~${route.etaMinutes} min)")
                    } else {
                        facts.add("excluded from safe routes (${mentionedCamp.status.lowercase()})")
                    }
                }
                if (CampAttribute.STATUS in requestedAttrs) {
                    facts.add("status ${mentionedCamp.status}")
                }
                return buildString {
                    append("${mentionedCamp.name} (${mentionedCamp.code}): ${facts.joinToString(" · ")}.")
                    if (mentionedCamp.status == "DESTROYED") {
                        append("\nAlert: ${mentionedCamp.code} is DESTROYED")
                        if (alternative != null) {
                            append(". Divert to ${alternative.camp.name} (${alternative.camp.code}, ${alternative.camp.availableBeds} open beds, ${alternative.etaMinutes} min).")
                        } else {
                            append(".")
                        }
                    }
                }
            }

            return buildString {
                appendLine("${mentionedCamp.name} (${mentionedCamp.code}) status: ${mentionedCamp.status}")
                appendLine("Beds: ${mentionedCamp.availableBeds}/${mentionedCamp.totalBeds} open · Safety ${mentionedCamp.safetyLevel}/10 · Uncertainty ${mentionedCamp.uncertaintyScore}%")
                appendLine("Supplies: ${mentionedCamp.waterLiters} L water · ${mentionedCamp.traumaKits} trauma kits · ${mentionedCamp.powerHoursLeft}h backup power")
                if (route != null) {
                    appendLine("Route: ${route.distanceKm} km (~${route.etaMinutes} min)")
                } else {
                    appendLine("Route: excluded from safe evacuation ranking (${mentionedCamp.status.lowercase()} or zero beds).")
                }
                if (mentionedCamp.uncertaintyNotes.isNotBlank()) {
                    appendLine("Field note: ${mentionedCamp.uncertaintyNotes}")
                }
                if (mentionedCamp.status != "ACTIVE" && alternative != null) {
                    append("Recommended alternative: ${alternative.camp.name} (${alternative.camp.code}), ${alternative.camp.availableBeds} open beds, safety ${alternative.camp.safetyLevel}/10, ${alternative.distanceKm} km (~${alternative.etaMinutes} min).")
                }
            }.trimEnd()
        }

        // 1B. Comparative / superlative queries across operational (non-destroyed) camps
        // Handles "least/fewest/most/highest beds, trauma kits, water, power, safety, closest/farthest"
        val asksMin = listOf("least", "fewest", "lowest", "minimum", "smallest", "worst", "most crowded")
            .any { qLower.contains(it) }
        val asksMax = listOf("most", "highest", "maximum", "largest", "greatest")
            .any { qLower.contains(it) } && !qLower.contains("most crowded")
        val asksClosest = listOf("closest", "nearest").any { qLower.contains(it) }
        val asksFarthest = listOf("farthest", "furthest").any { qLower.contains(it) }
        if ((asksMin || asksMax || asksClosest || asksFarthest) && operational.isNotEmpty()) {
            val pool = if (qLower.contains("active only") || qLower.contains("only active")) {
                operational.filter { it.status == "ACTIVE" }.ifEmpty { operational }
            } else {
                operational
            }
            val asksBeds = Regex("\\bbeds?\\b").containsMatchIn(qLower) || qLower.contains("capacity") || qLower.contains("crowded")
            val asksKits = qLower.contains("trauma kit") || qLower.contains("kit")
            val asksWater = qLower.contains("water") || qLower.contains("liter")
            val asksPower = listOf("power", "generator", "battery", "fuel").any { qLower.contains(it) }
            val asksSafety = listOf("safety", "safe", "danger", "dangerous").any { qLower.contains(it) }

            fun formatWinners(
                winners: List<AidCampRecord>,
                metricLabel: String,
                valueFn: (AidCampRecord) -> String
            ): String {
                val scopeNote = if (qLower.contains("not destroyed") || destroyed.isNotEmpty()) {
                    "among non-destroyed camps"
                } else {
                    "across operational camps"
                }
                return if (winners.size == 1) {
                    val w = winners.first()
                    "${w.name} (${w.code}) has the $metricLabel $scopeNote: ${valueFn(w)} (${w.status})."
                } else {
                    val list = winners.joinToString(", ") { "${it.name} (${it.code}: ${valueFn(it)}, ${it.status})" }
                    "Tied for $metricLabel $scopeNote: $list."
                }
            }

            when {
                asksBeds && (asksMin || asksMax) -> {
                    val target = if (asksMin) pool.minOf { it.availableBeds } else pool.maxOf { it.availableBeds }
                    val winners = pool.filter { it.availableBeds == target }
                    return formatWinners(
                        winners,
                        if (asksMin) "fewest open beds" else "most open beds"
                    ) { "${it.availableBeds}/${it.totalBeds} open beds" }
                }
                asksKits && (asksMin || asksMax) -> {
                    val target = if (asksMin) pool.minOf { it.traumaKits } else pool.maxOf { it.traumaKits }
                    val winners = pool.filter { it.traumaKits == target }
                    return formatWinners(
                        winners,
                        if (asksMin) "fewest trauma kits" else "most trauma kits"
                    ) { "${it.traumaKits} trauma kits" }
                }
                asksWater && !qLower.contains("purif") && (asksMin || asksMax) -> {
                    val target = if (asksMin) pool.minOf { it.waterLiters } else pool.maxOf { it.waterLiters }
                    val winners = pool.filter { it.waterLiters == target }
                    return formatWinners(
                        winners,
                        if (asksMin) "least water reserves" else "most water reserves"
                    ) { "${it.waterLiters} L water" }
                }
                asksPower && (asksMin || asksMax) -> {
                    val target = if (asksMin) pool.minOf { it.powerHoursLeft } else pool.maxOf { it.powerHoursLeft }
                    val winners = pool.filter { it.powerHoursLeft == target }
                    return formatWinners(
                        winners,
                        if (asksMin) "least backup power" else "most backup power"
                    ) { "${it.powerHoursLeft} h backup power" }
                }
                asksSafety && (asksMin || asksMax) -> {
                    val wantsLowestSafety = (asksMin && !qLower.contains("danger")) || (asksMax && qLower.contains("danger"))
                    val target = if (wantsLowestSafety) pool.minOf { it.safetyLevel } else pool.maxOf { it.safetyLevel }
                    val winners = pool.filter { it.safetyLevel == target }
                    return formatWinners(
                        winners,
                        if (wantsLowestSafety) "lowest safety score" else "highest safety score"
                    ) { "safety ${it.safetyLevel}/10" }
                }
                (asksClosest || asksFarthest) && ranked.isNotEmpty() -> {
                    val chosen = if (asksClosest) ranked.minByOrNull { it.distanceKm } else ranked.maxByOrNull { it.distanceKm }
                    if (chosen != null) {
                        val label = if (asksClosest) "Closest" else "Farthest"
                        return "$label operational camp: ${chosen.camp.name} (${chosen.camp.code}) · ${chosen.distanceKm} km (~${chosen.etaMinutes} min), ${chosen.camp.availableBeds}/${chosen.camp.totalBeds} open beds, safety ${chosen.camp.safetyLevel}/10."
                    }
                }
            }
        }

        // 2. Water purification or camp water reserve queries
        val asksWaterProtocol = listOf("purif", "boil", "bleach", "cholera", "flood", "sanitation", "clean water", "potable")
            .any { qLower.contains(it) }
        val asksWaterSupply = qLower.contains("water") || qLower.contains("liter") || qLower.contains("drink")
        if (asksWaterProtocol || asksWaterSupply) {
            val byWater = operational.sortedByDescending { it.waterLiters }
            val waterSummary = if (byWater.isNotEmpty()) {
                byWater.take(3).joinToString("\n") { c ->
                    "- ${c.name} (${c.code}): ${c.waterLiters} L water · ${c.availableBeds} open beds · Safety ${c.safetyLevel}/10"
                }
            } else {
                "No operational camps with water reserves remain in the local cache."
            }
            val waterProto = CrisisSeedData.protocols.firstOrNull { it.id == "proto-water" }
            return buildString {
                appendLine("Live camp water reserves (highest first):")
                appendLine(waterSummary)
                val lowWater = operational.filter { it.waterLiters <= 700 }
                if (lowWater.isNotEmpty()) {
                    appendLine("Low water alert: ${lowWater.joinToString(", ") { "${it.code} (${it.waterLiters} L)" }}")
                }
                if (asksWaterProtocol && waterProto != null) {
                    appendLine()
                    appendLine(waterProto.title)
                    waterProto.steps.forEachIndexed { idx, step ->
                        appendLine("${idx + 1}. $step")
                    }
                    append("Warnings: ${waterProto.warnings.joinToString(" · ")}")
                }
            }.trimEnd()
        }

        // 3. Emergency medical / trauma protocol match (CPR, hemorrhage, triage, crush, burns)
        val asksSupplies = listOf("supply", "supplies", "trauma kit", "kits", "power", "battery", "generator", "resource", "stock", "inventory", "fuel")
            .any { qLower.contains(it) }
        val matchedProtocol = CrisisSeedData.protocols.firstOrNull { proto ->
            proto.keywords.any { kw -> qLower.contains(kw) } ||
                (!asksSupplies && qLower.contains(proto.category.lowercase()))
        }
        if (matchedProtocol != null) {
            val steps = matchedProtocol.steps.mapIndexed { idx, s -> "${idx + 1}. $s" }.joinToString("\n")
            val bestMedical = if (matchedProtocol.category == "Trauma" || matchedProtocol.category == "Cardiac") {
                ranked.firstOrNull { it.camp.traumaKits > 0 } ?: ranked.firstOrNull()
            } else {
                ranked.firstOrNull()
            }
            val evacLine = bestMedical?.let { r ->
                "\n\nNearest safe evacuation camp: ${r.camp.name} (${r.camp.code}), ${r.camp.availableBeds} open beds, ${r.camp.traumaKits} trauma kits, safety ${r.camp.safetyLevel}/10, ${r.distanceKm} km (~${r.etaMinutes} min)."
            } ?: "\n\nNo operational aid camps with available beds remain in the local cache."
            return "${matchedProtocol.title}\n${matchedProtocol.summary}\n\n$steps\n\nWarnings: ${matchedProtocol.warnings.joinToString(" · ")}$evacLine"
        }

        // 4. Supplies, trauma kits, power/generator/battery inventory queries
        if (asksSupplies) {
            val sorted = operational.sortedByDescending { it.traumaKits * 20 + it.waterLiters + it.powerHoursLeft * 50 }
            val lowPower = operational.filter { it.powerHoursLeft <= 10 }
            val lowKits = operational.filter { it.traumaKits <= 15 }
            return buildString {
                appendLine("Operational camp supply status:")
                sorted.forEach { c ->
                    appendLine("- ${c.name} (${c.code}): ${c.traumaKits} trauma kits · ${c.waterLiters} L water · ${c.powerHoursLeft}h power · ${c.availableBeds} beds")
                }
                if (lowPower.isNotEmpty()) {
                    appendLine("Low power warning: ${lowPower.joinToString(", ") { "${it.code} (${it.powerHoursLeft}h)" }}")
                }
                if (lowKits.isNotEmpty()) {
                    append("Low trauma kits: ${lowKits.joinToString(", ") { "${it.code} (${it.traumaKits} kits)" }}")
                }
            }.trimEnd()
        }

        // 5. Sector status, hazards, damaged/destroyed camps, bed capacity, or evacuation routing
        val totalOpenBeds = operational.sumOf { it.availableBeds }
        val totalCapacity = operational.sumOf { it.totalBeds }
        val best = ranked.firstOrNull()
            ?: return "No operational aid camps with available beds remain in the local cache."

        return buildString {
            appendLine("Recommended safest camp: ${best.camp.name} (${best.camp.code})")
            appendLine("Route: ${best.distanceKm} km (~${best.etaMinutes} min) · ${best.camp.availableBeds}/${best.camp.totalBeds} open beds · Safety ${best.camp.safetyLevel}/10")
            appendLine("Supplies at ${best.camp.code}: ${best.camp.waterLiters} L water · ${best.camp.traumaKits} trauma kits · ${best.camp.powerHoursLeft}h power")
            if (ranked.size > 1) {
                val backup = ranked[1]
                appendLine("Backup camp: ${backup.camp.name} (${backup.camp.code}), ${backup.camp.availableBeds} open beds, safety ${backup.camp.safetyLevel}/10, ${backup.distanceKm} km (~${backup.etaMinutes} min)")
            }
            append("Sector total: $totalOpenBeds/$totalCapacity open beds across ${operational.size} operational camps")
            if (damaged.isNotEmpty()) {
                append("\nDamaged caution: ${damaged.joinToString(", ") { "${it.name} (${it.code}, safety ${it.safetyLevel}/10)" }}")
            }
            if (destroyed.isNotEmpty()) {
                append("\nExcluded destroyed camps: ${destroyed.joinToString(", ") { "${it.name} (${it.code})" }}")
            }
        }
    }

    private fun buildCampDocumentMap(camp: AidCampRecord, nowIso: String, updatedBy: String): Map<String, Any> {
        return mapOf(
            "id" to camp.id,
            "code" to camp.code,
            "name" to camp.name,
            "sector" to camp.sector,
            "coords" to mapOf("x" to camp.x, "y" to camp.y),
            "status" to camp.status,
            "availableBeds" to camp.availableBeds,
            "totalBeds" to camp.totalBeds,
            "safetyLevel" to camp.safetyLevel,
            "dangerLevel" to (11 - camp.safetyLevel).coerceIn(1, 10),
            "uncertaintyScore" to camp.uncertaintyScore,
            "lastUpdated" to nowIso,
            "lastUpdatedBy" to updatedBy,
            "version" to camp.version,
            "isMainBase" to camp.isMainBase
        )
    }

    private fun isoFromCamp(camp: AidCampRecord): String {
        val ms = camp.lastUpdatedMs.takeIf { it > 0L } ?: System.currentTimeMillis()
        return Instant.ofEpochMilli(ms).toString()
    }

    /**
     * Broadcasts a Camp Destroyed emergency alert to Firestore using merge-set (safe on empty DBs
     * and preserves full cross-platform schema for Web and iOS).
     */
    suspend fun broadcastCampDestroyed(destroyedCamp: AidCampRecord) {
        if (!firebaseAvailable) return
        if (!ensureAuthenticated()) return
        runCatching {
            val nowIso = isoFromCamp(destroyedCamp)
            firestore.collection("aidCamps")
                .document(destroyedCamp.id)
                .set(buildCampDocumentMap(destroyedCamp, nowIso, "Android Field Unit"), SetOptions.merge())

            val alertId = "alert-android-${destroyedCamp.id}-v${destroyedCamp.version}-${UUID.randomUUID().toString().take(4)}"
            firestore.collection("emergencyAlerts")
                .document(alertId)
                .set(
                    mapOf(
                        "id" to alertId,
                        "severity" to "CRITICAL",
                        "title" to "Camp destroyed: ${destroyedCamp.name} (${destroyedCamp.code})",
                        "message" to "Reported destroyed via Android field handset. Evacuation routes recalculated.",
                        "campId" to destroyedCamp.id,
                        "timestamp" to nowIso,
                        "source" to "Android Field Unit",
                        "acknowledged" to false,
                        "propagatedViaMesh" to true
                    )
                )
        }
    }

    /**
     * Updates open bed count on a camp and logs a field observation for Base Camp reconciliation.
     */
    suspend fun updateCampBeds(updatedCamp: AidCampRecord) {
        if (!firebaseAvailable) return
        if (!ensureAuthenticated()) return
        runCatching {
            val nowIso = isoFromCamp(updatedCamp)
            firestore.collection("aidCamps")
                .document(updatedCamp.id)
                .set(buildCampDocumentMap(updatedCamp, nowIso, "Android Field Unit"), SetOptions.merge())

            val reportId = "rep-android-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(5)}"
            firestore.collection("fieldReports")
                .document(reportId)
                .set(
                    mapOf(
                        "id" to reportId,
                        "campId" to updatedCamp.id,
                        "campName" to updatedCamp.name,
                        "workerId" to "android-handset",
                        "workerName" to "Android Field Unit",
                        "timestamp" to nowIso,
                        "reportedBeds" to updatedCamp.availableBeds,
                        "reportedSafety" to updatedCamp.safetyLevel,
                        "reportedStatus" to updatedCamp.status,
                        "notes" to "Updated open beds to ${updatedCamp.availableBeds}/${updatedCamp.totalBeds} from Android handset.",
                        "source" to "FIELD_WORKER",
                        "syncedToCloud" to true,
                        "resolved" to false
                    )
                )
        }
    }

    /**
     * Reverts a camp document in Firestore when the responder taps Undo.
     */
    suspend fun restoreCamp(restoredCamp: AidCampRecord) {
        if (!firebaseAvailable) return
        if (!ensureAuthenticated()) return
        runCatching {
            val nowIso = isoFromCamp(restoredCamp)
            firestore.collection("aidCamps")
                .document(restoredCamp.id)
                .set(buildCampDocumentMap(restoredCamp, nowIso, "Android Field Unit (Undo)"), SetOptions.merge())
        }
    }

    /**
     * Resets all aid camps in Firestore in a single batch using merge-set (preserving cross-platform
     * schema and echo-loop callsign attribution) and clears stale demo-generated emergency alerts.
     */
    suspend fun resetDemoInCloud(
        resetCamps: List<AidCampRecord>,
        callsign: String = ""
    ) {
        if (!firebaseAvailable) return
        if (!ensureAuthenticated()) return
        runCatching {
            val updatedBy = if (callsign.isNotBlank()) {
                "Android Field Unit ($callsign) (Undo)"
            } else {
                "Android Field Unit (Undo)"
            }
            val batch = firestore.batch()
            resetCamps.forEach { camp ->
                val nowIso = isoFromCamp(camp)
                val docRef = firestore.collection("aidCamps").document(camp.id)
                batch.set(docRef, buildCampDocumentMap(camp, nowIso, updatedBy), SetOptions.merge())
            }
            batch.commit().await()

            runCatching {
                val alertSnap = firestore.collection("emergencyAlerts").get().await()
                if (!alertSnap.isEmpty) {
                    val alertBatch = firestore.batch()
                    var ops = 0
                    for (doc in alertSnap.documents) {
                        val id = doc.id
                        val title = doc.getString("title").orEmpty()
                        if (
                            id.startsWith("alert-android-") ||
                            id.startsWith("alert-ble-") ||
                            id.startsWith("alert-ios-") ||
                            title.contains("destroyed", ignoreCase = true)
                        ) {
                            alertBatch.delete(doc.reference)
                            ops++
                        }
                    }
                    if (ops > 0) {
                        alertBatch.commit().await()
                    }
                }
            }
        }
    }

    /**
     * Bridges an accepted incoming BLE mesh camp update into Firestore when this handset is online,
     * allowing nearby offline peers to reach the server through this phone.
     */
    suspend fun bridgeBleCampUpdate(
        updatedCamp: AidCampRecord,
        sourceCallsign: String,
        isUndo: Boolean = false
    ) {
        if (!firebaseAvailable) return
        if (!ensureAuthenticated()) return
        runCatching {
            val nowIso = isoFromCamp(updatedCamp)
            val updatedBy = if (isUndo) {
                "Android BLE Bridge ($sourceCallsign) (Undo)"
            } else {
                "Android BLE Bridge ($sourceCallsign)"
            }
            firestore.collection("aidCamps")
                .document(updatedCamp.id)
                .set(buildCampDocumentMap(updatedCamp, nowIso, updatedBy), SetOptions.merge())

            if (updatedCamp.status == "DESTROYED" && !isUndo) {
                val alertId = "alert-ble-${updatedCamp.id}-v${updatedCamp.version}"
                firestore.collection("emergencyAlerts")
                    .document(alertId)
                    .set(
                        mapOf(
                            "id" to alertId,
                            "severity" to "CRITICAL",
                            "title" to "Camp destroyed (BLE mesh): ${updatedCamp.name} (${updatedCamp.code})",
                            "message" to "Relayed from offline peer $sourceCallsign via Android BLE bridge.",
                            "campId" to updatedCamp.id,
                            "timestamp" to nowIso,
                            "source" to updatedBy,
                            "acknowledged" to false,
                            "propagatedViaMesh" to true
                        ),
                        SetOptions.merge()
                    )
            }
        }
    }
}
