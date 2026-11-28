package com.crisisconnection.android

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
    CLOUD_GEMINI,
    OFFLINE_RULES
}

data class AiEngineStatus(
    val onDeviceStatusLabel: String,
    val onDeviceReady: Boolean,
    val cloudModelLabel: String,
    val detail: String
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

/**
 * Android Hybrid AI and Firestore Repository powered by Firebase AI Logic (`firebase-ai` + `firebase-ai-ondevice`).
 * - Offline Field Mode: InferenceMode.ONLY_ON_DEVICE (Gemini Nano via AICore) + cloud listener detached
 * - Online Hybrid Mode: InferenceMode.PREFER_ON_DEVICE + live Firestore `aidCamps` listener
 * - Honest Fallback: Deterministic offline responder always labeled `Offline rules fallback` with exact diagnostic reason
 */
@OptIn(PublicPreviewAPI::class)
class HybridAiRepository {
    companion object {
        const val DEFAULT_CLOUD_MODEL = "gemini-3.5-flash-lite"
        const val SOURCE_ON_DEVICE_NANO = "On-device · Gemini Nano"
        const val SOURCE_OFFLINE_RULES = "Offline rules fallback"

        fun formatCloudModelLabel(modelName: String): String {
            return when (modelName.trim().lowercase()) {
                "gemini-3.5-flash-lite" -> "Gemini 3.5 Flash-Lite"
                "gemini-3.8-flash" -> "Gemini 3.8 Flash"
                "gemini-3-flash" -> "Gemini 3 Flash"
                else -> modelName.trim().ifBlank { "Gemini 3.5 Flash-Lite" }
            }
        }
    }

    private val firebaseAvailable: Boolean
        get() = runCatching { FirebaseApp.getInstance(); true }.getOrDefault(false)

    private val ai by lazy {
        val targetApp = runCatching { FirebaseApp.getInstance("crisis-ai") }
            .getOrElse { FirebaseApp.getInstance() }
        Firebase.ai(app = targetApp, backend = GenerativeBackend.googleAI())
    }
    private val firestore by lazy { FirebaseFirestore.getInstance() }
    private val remoteConfig by lazy { FirebaseRemoteConfig.getInstance() }
    private val auth by lazy { FirebaseAuth.getInstance() }

    private var cloudModelName: String = DEFAULT_CLOUD_MODEL
    private var cachedNanoModelName: String? = null
    private var lastNanoDiagnostic: String = "AICore status not checked yet"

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
        if (!firebaseAvailable) {
            lastNanoDiagnostic = "Firebase not configured (missing google-services.json)"
            return AiEngineStatus(
                onDeviceStatusLabel = "AICore unconfigured",
                onDeviceReady = false,
                cloudModelLabel = cloudLabel,
                detail = lastNanoDiagnostic
            ).also { _aiEngineStatus.value = it }
        }

        val status = runCatching {
            val model = ai.generativeModel(
                modelName = cloudModelName,
                onDeviceConfig = OnDeviceConfig(mode = InferenceMode.ONLY_ON_DEVICE)
            )
            val ext = model.onDeviceExtension
                ?: return@runCatching AiEngineStatus(
                    onDeviceStatusLabel = "AICore extension missing",
                    onDeviceReady = false,
                    cloudModelLabel = cloudLabel,
                    detail = "firebase-ai-ondevice extension is not registered in this build"
                )

            when (val modelStatus = ext.checkStatus()) {
                OnDeviceModelStatus.AVAILABLE -> {
                    val nanoName = runCatching { ext.getModelName() }.getOrNull()
                        ?.takeIf { it.isNotBlank() }
                    cachedNanoModelName = nanoName
                    lastNanoDiagnostic = "AICore Gemini Nano ready${nanoName?.let { " ($it)" } ?: ""}"
                    AiEngineStatus(
                        onDeviceStatusLabel = "Gemini Nano ready",
                        onDeviceReady = true,
                        cloudModelLabel = cloudLabel,
                        detail = lastNanoDiagnostic
                    )
                }

                OnDeviceModelStatus.DOWNLOADABLE -> {
                    lastNanoDiagnostic = "Gemini Nano downloadable via AICore (tap Cache offline field pack)"
                    AiEngineStatus(
                        onDeviceStatusLabel = "Gemini Nano downloadable",
                        onDeviceReady = false,
                        cloudModelLabel = cloudLabel,
                        detail = lastNanoDiagnostic
                    )
                }

                OnDeviceModelStatus.DOWNLOADING -> {
                    lastNanoDiagnostic = "AICore is downloading Gemini Nano in background"
                    AiEngineStatus(
                        onDeviceStatusLabel = "Gemini Nano downloading",
                        onDeviceReady = false,
                        cloudModelLabel = cloudLabel,
                        detail = lastNanoDiagnostic
                    )
                }

                OnDeviceModelStatus.UNAVAILABLE -> {
                    lastNanoDiagnostic = "AICore unavailable on this device"
                    AiEngineStatus(
                        onDeviceStatusLabel = "AICore unavailable",
                        onDeviceReady = false,
                        cloudModelLabel = cloudLabel,
                        detail = "AICore / Gemini Nano unsupported on this device; offline queries use rules fallback"
                    )
                }

                else -> {
                    lastNanoDiagnostic = "AICore status: $modelStatus"
                    AiEngineStatus(
                        onDeviceStatusLabel = "AICore unavailable",
                        onDeviceReady = false,
                        cloudModelLabel = cloudLabel,
                        detail = lastNanoDiagnostic
                    )
                }
            }
        }.getOrElse { err ->
            val reason = summarizeError(err)
            lastNanoDiagnostic = "AICore check failed: $reason"
            AiEngineStatus(
                onDeviceStatusLabel = "AICore unavailable",
                onDeviceReady = false,
                cloudModelLabel = cloudLabel,
                detail = lastNanoDiagnostic
            )
        }

        _aiEngineStatus.value = status
        return status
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
                val detail = when (status) {
                    OnDeviceModelStatus.DOWNLOADING -> "AICore is still downloading Gemini Nano"
                    else -> "AICore unavailable on this device"
                }
                lastNanoDiagnostic = detail
                _aiEngineStatus.value = AiEngineStatus(
                    onDeviceStatusLabel = if (status == OnDeviceModelStatus.DOWNLOADING) {
                        "Gemini Nano downloading"
                    } else {
                        "AICore unavailable"
                    },
                    onDeviceReady = false,
                    cloudModelLabel = cloudLabel,
                    detail = "$detail; offline queries use deterministic rules fallback"
                )
                WarmUpResult(
                    warmed = false,
                    summary = "Offline pack cached. $detail (rules fallback active offline).",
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
     * Field Worker Hybrid Query: attempts real on-device Gemini Nano via AICore first,
     * falls through to Cloud Gemini 3.5 Flash-Lite when online (`PREFER_ON_DEVICE`),
     * and only falls back to `Offline rules fallback` with explicit diagnostic cause when neither ran.
     */
    suspend fun askFieldAssistant(
        query: String,
        camps: List<AidCampRecord>,
        offlineStrict: Boolean,
        workerX: Double = SafePathRouter.WORKER_X,
        workerY: Double = SafePathRouter.WORKER_Y
    ): HybridResponse {
        val ranked = SafePathRouter.rankOperationalCamps(workerX, workerY, camps, _dangerWeight.value)
        val cloudLabel = formatCloudModelLabel(cloudModelName)

        if (!firebaseAvailable) {
            return HybridResponse(
                text = buildLocalFallback(query, ranked, camps),
                sourceLabel = SOURCE_OFFLINE_RULES,
                engineDetail = "Firebase not configured on this build (missing google-services.json)",
                tier = AiInferenceTier.OFFLINE_RULES,
                ranOnDevice = false
            )
        }

        val nanoStatus = probeOnDeviceStatus()

        val attempt = runCatching {
            val mode = if (offlineStrict) InferenceMode.ONLY_ON_DEVICE else InferenceMode.PREFER_ON_DEVICE
            val model = ai.generativeModel(
                modelName = cloudModelName,
                onDeviceConfig = OnDeviceConfig(mode = mode)
            )
            val campContext = camps.joinToString("\n") { c ->
                val route = ranked.firstOrNull { it.camp.id == c.id }
                val routeText = route?.let { "Dist=${it.distanceKm}km, ETA=${it.etaMinutes}m" } ?: "Excluded from safe routes"
                "- [${c.code}] ${c.name}: Status=${c.status}, Beds=${c.availableBeds}/${c.totalBeds}, Safety=${c.safetyLevel}/10, Water=${c.waterLiters}L, TraumaKits=${c.traumaKits}, Power=${c.powerHoursLeft}h, $routeText"
            }
            val promptText = """
                YOU ARE CRISIS CONNECTION ANDROID FIELD AI.
                Use the live aid camp data below to give concise, actionable triage, supply, and evacuation guidance.
                Do not invent numbers that contradict the camp data.

                FIELD WORKER POSITION: (${workerX.toInt()}, ${workerY.toInt()}) in Sector Meridian (1000x580)

                LIVE AID CAMPS:
                $campContext

                FIELD WORKER QUERY:
                $query
            """.trimIndent()

            val response = model.generateContent(promptText)
            val generatedText = response.text?.trim()
            if (generatedText.isNullOrBlank()) {
                throw IllegalStateException("Model returned an empty response")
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
                val modelId = response.modelVersion?.takeIf { it.isNotBlank() } ?: cloudModelName
                val nanoNote = if (!nanoStatus.onDeviceReady) {
                    "; on-device skipped (${nanoStatus.onDeviceStatusLabel})"
                } else {
                    ""
                }
                HybridResponse(
                    text = generatedText,
                    sourceLabel = "Cloud · $cloudLabel",
                    engineDetail = "Cloud LLM via Firebase AI Logic ($modelId)$nanoNote",
                    tier = AiInferenceTier.CLOUD_GEMINI,
                    ranOnDevice = false
                )
            }
        }

        attempt.getOrNull()?.let { return it }

        val err = attempt.exceptionOrNull()
        val errorSummary = err?.let { summarizeError(it) } ?: "Unknown inference error"
        val fallbackReason = if (offlineStrict) {
            "${nanoStatus.onDeviceStatusLabel}; offline strict blocked cloud fallback ($errorSummary)"
        } else {
            val cloudPrefix = if (
                errorSummary.contains("app check", ignoreCase = true) ||
                errorSummary.contains("appcheck", ignoreCase = true) ||
                errorSummary.contains("403")
            ) {
                "Cloud App Check error"
            } else {
                "Cloud error"
            }
            "${nanoStatus.onDeviceStatusLabel}; $cloudPrefix: $errorSummary"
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
        val mentionedCamp = camps.firstOrNull { camp ->
            qLower.contains(camp.code.lowercase()) ||
                qLower.contains(camp.id.lowercase()) ||
                qLower.contains(camp.name.lowercase()) ||
                camp.name.lowercase().split(" ").any { token ->
                    token.length >= 5 && token !in setOf("field", "camp", "site", "center", "central", "shelter", "clinic", "annex", "bridge", "ridge") &&
                        qLower.contains(token)
                }
        }
        if (mentionedCamp != null) {
            val route = ranked.firstOrNull { it.camp.id == mentionedCamp.id }
            val alternative = ranked.firstOrNull { it.camp.id != mentionedCamp.id }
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
