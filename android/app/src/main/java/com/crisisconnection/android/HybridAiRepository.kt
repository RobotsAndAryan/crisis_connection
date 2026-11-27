package com.crisisconnection.android

import com.crisisconnection.android.data.CrisisSeedData
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.InferenceMode
import com.google.firebase.ai.InferenceSource
import com.google.firebase.ai.OnDeviceConfig
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.PublicPreviewAPI
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.SetOptions
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.tasks.await

data class HybridResponse(
    val text: String,
    val sourceLabel: String,
    val ranOnDevice: Boolean
)

/**
 * Android Hybrid AI & Firestore Repository powered by Firebase AI Logic (`firebase-ai` + `firebase-ai-ondevice`).
 * - Offline Field Mode: InferenceMode.ONLY_ON_DEVICE (Gemini Nano 4 via AICore) + cloud listener detached
 * - Online Hybrid Mode: InferenceMode.PREFER_ON_DEVICE + live Firestore `aidCamps` listener
 * - Sandbox Fallback: Deterministic local router and offline protocol responder when Firebase isn't configured
 */
@OptIn(PublicPreviewAPI::class)
class HybridAiRepository {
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

    private var cloudModelName: String = "gemini-3.5-flash-lite"

    private val _dangerWeight = MutableStateFlow(0.45)
    val dangerWeight: StateFlow<Double> = _dangerWeight.asStateFlow()

    private fun normalizeCloudModel(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return if (
            trimmed.isEmpty() ||
            trimmed == "gemini-2.5-flash" ||
            trimmed == "gemini-2.5-flash-lite" ||
            trimmed == "gemini-2.0-flash" ||
            trimmed == "gemini-1.5-flash"
        ) {
            "gemini-3.5-flash-lite"
        } else {
            trimmed
        }
    }

    suspend fun bootstrapCloudConfig() {
        if (!firebaseAvailable) return
        runCatching {
            ensureAuthenticated()
            remoteConfig.setDefaultsAsync(
                mapOf(
                    "cloud_model_name" to "gemini-3.5-flash-lite",
                    "danger_weight" to 0.45,
                    "mesh_base_cycle_sec" to 15L
                )
            ).await()
            remoteConfig.fetchAndActivate().await()
            val remoteModel = remoteConfig.getString("cloud_model_name")
            if (remoteModel.isNotBlank()) cloudModelName = normalizeCloudModel(remoteModel)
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
     * Pre-departure warm-up: prepares Android Gemini Nano 4 before departing signal range.
     * Returns true only when the on-device extension is present and warmUp() succeeds.
     */
    suspend fun warmUpOnDeviceNano(): Boolean {
        if (!firebaseAvailable) return false
        return runCatching {
            val model = ai.generativeModel(
                modelName = cloudModelName,
                onDeviceConfig = OnDeviceConfig(mode = InferenceMode.ONLY_ON_DEVICE)
            )
            val ext = model.onDeviceExtension ?: return@runCatching false
            ext.warmUp()
            true
        }.getOrDefault(false)
    }

    /**
     * Subscribes to live Firestore `aidCamps` updates when online; returns null when Firebase
     * isn't configured. Callers remove the returned registration when entering Offline mode.
     */
    fun observeCamps(
        seedCamps: List<AidCampRecord>,
        onUpdate: (List<AidCampRecord>) -> Unit
    ): ListenerRegistration? {
        if (!firebaseAvailable) return null
        return runCatching {
            firestore.collection("aidCamps").addSnapshotListener { snapshot, error ->
                if (error != null || snapshot == null || snapshot.isEmpty) return@addSnapshotListener
                val remoteById = snapshot.documents.associateBy { it.id }
                val merged = seedCamps.map { base ->
                    val doc = remoteById[base.id] ?: return@map base
                    base.copy(
                        status = doc.getString("status") ?: base.status,
                        availableBeds = doc.getLong("availableBeds")?.toInt() ?: base.availableBeds,
                        totalBeds = doc.getLong("totalBeds")?.toInt() ?: base.totalBeds,
                        safetyLevel = doc.getLong("safetyLevel")?.toInt() ?: base.safetyLevel,
                        uncertaintyScore = doc.getLong("uncertaintyScore")?.toInt() ?: base.uncertaintyScore,
                        version = doc.getLong("version")?.toInt() ?: base.version
                    )
                }
                onUpdate(merged)
            }
        }.getOrNull()
    }

    /**
     * Field Worker Hybrid Query: queries local aid camps and offline emergency protocols.
     */
    suspend fun askFieldAssistant(
        query: String,
        camps: List<AidCampRecord>,
        offlineStrict: Boolean
    ): HybridResponse {
        val ranked = SafePathRouter.rankOperationalCamps(450.0, 265.0, camps, _dangerWeight.value)

        if (firebaseAvailable) {
            val live = runCatching {
                val mode = if (offlineStrict) InferenceMode.ONLY_ON_DEVICE else InferenceMode.PREFER_ON_DEVICE
                val model = ai.generativeModel(
                    modelName = cloudModelName,
                    onDeviceConfig = OnDeviceConfig(mode = mode)
                )
                val campContext = ranked.joinToString("\n") { r ->
                    "- [${r.camp.code}] ${r.camp.name}: Status=${r.camp.status}, Beds=${r.camp.availableBeds}/${r.camp.totalBeds}, Safety=${r.camp.safetyLevel}/10, Dist=${r.distanceKm}km"
                }
                val promptText = """
                    YOU ARE CRISIS CONNECTION ANDROID FIELD AI.
                    Use the local aid camp database below to give concise, actionable triage and evacuation guidance.
                    LOCAL CAMPS (sorted safest first):
                    $campContext

                    FIELD WORKER QUERY:
                    $query
                """.trimIndent()

                val response = model.generateContent(promptText)
                val onDevice = response.inferenceSource == InferenceSource.ON_DEVICE
                HybridResponse(
                    text = response.text ?: buildLocalFallback(query, ranked, camps),
                    sourceLabel = if (onDevice) "On-device" else "Cloud",
                    ranOnDevice = onDevice
                )
            }.getOrNull()

            if (live != null) return live
        }

        return HybridResponse(
            text = buildLocalFallback(query, ranked, camps),
            sourceLabel = "Offline cache",
            ranOnDevice = true
        )
    }

    private fun buildLocalFallback(
        query: String,
        ranked: List<RankedCampRoute>,
        camps: List<AidCampRecord>
    ): String {
        val qLower = query.lowercase()
        val protocol = CrisisSeedData.protocols.firstOrNull { proto ->
            proto.keywords.any { kw -> qLower.contains(kw) } ||
                qLower.contains(proto.category.lowercase())
        }

        if (protocol != null) {
            val steps = protocol.steps.mapIndexed { idx, s -> "${idx + 1}. $s" }.joinToString("\n")
            val nearest = ranked.firstOrNull()?.let { r ->
                "\n\nNearest safe evacuation camp: ${r.camp.name} (${r.camp.code}), ${r.camp.availableBeds} open beds, safety ${r.camp.safetyLevel}/10, ${r.distanceKm} km (~${r.etaMinutes} min)."
            } ?: ""
            return "${protocol.title}\n${protocol.summary}\n\n$steps\n\nWarnings: ${protocol.warnings.joinToString(" · ")}$nearest"
        }

        val best = ranked.firstOrNull()
            ?: return "No operational aid camps with available beds remain in the local cache."

        val destroyed = camps.filter { it.status == "DESTROYED" }
        val excluded = if (destroyed.isNotEmpty()) {
            "\nExcluded destroyed camps: ${destroyed.joinToString(", ") { it.name }}"
        } else {
            ""
        }

        return buildString {
            appendLine("Recommended safest camp: ${best.camp.name} (${best.camp.code})")
            appendLine("Distance: ${best.distanceKm} km (~${best.etaMinutes} min)")
            append("Availability: ${best.camp.availableBeds}/${best.camp.totalBeds} open beds · Safety ${best.camp.safetyLevel}/10")
            append(excluded)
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

    /**
     * Broadcasts a Camp Destroyed emergency alert to Firestore using merge-set (safe on empty DBs
     * and preserves full cross-platform schema for Web).
     */
    suspend fun broadcastCampDestroyed(camp: AidCampRecord) {
        if (!firebaseAvailable) return
        if (!ensureAuthenticated()) return
        runCatching {
            val nowIso = java.time.Instant.now().toString()
            val destroyed = camp.copy(
                status = "DESTROYED",
                availableBeds = 0,
                safetyLevel = 1,
                uncertaintyScore = 15,
                version = camp.version + 3
            )
            firestore.collection("aidCamps")
                .document(camp.id)
                .set(buildCampDocumentMap(destroyed, nowIso, "Android Field Unit"), SetOptions.merge())

            val alertId = "alert-android-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(6)}"
            firestore.collection("emergencyAlerts")
                .document(alertId)
                .set(
                    mapOf(
                        "id" to alertId,
                        "severity" to "CRITICAL",
                        "title" to "Camp destroyed: ${camp.name} (${camp.code})",
                        "message" to "Reported destroyed via Android field handset. Evacuation routes recalculated.",
                        "campId" to camp.id,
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
    suspend fun updateCampBeds(camp: AidCampRecord, newBeds: Int) {
        if (!firebaseAvailable) return
        if (!ensureAuthenticated()) return
        runCatching {
            val nowIso = java.time.Instant.now().toString()
            val clamped = newBeds.coerceIn(0, camp.totalBeds)
            val nextStatus = when {
                camp.status == "DESTROYED" -> "DESTROYED"
                clamped <= 4 -> "OVERCROWDED"
                else -> "ACTIVE"
            }
            val updated = camp.copy(
                availableBeds = clamped,
                status = nextStatus,
                version = camp.version + 1
            )
            firestore.collection("aidCamps")
                .document(camp.id)
                .set(buildCampDocumentMap(updated, nowIso, "Android Field Unit"), SetOptions.merge())

            val reportId = "rep-android-${System.currentTimeMillis()}-${UUID.randomUUID().toString().take(5)}"
            firestore.collection("fieldReports")
                .document(reportId)
                .set(
                    mapOf(
                        "id" to reportId,
                        "campId" to camp.id,
                        "campName" to camp.name,
                        "workerId" to "android-handset",
                        "workerName" to "Android Field Unit",
                        "timestamp" to nowIso,
                        "reportedBeds" to clamped,
                        "reportedSafety" to camp.safetyLevel,
                        "reportedStatus" to nextStatus,
                        "notes" to "Updated open beds to $clamped/${camp.totalBeds} from Android handset.",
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
    suspend fun restoreCamp(camp: AidCampRecord) {
        if (!firebaseAvailable) return
        if (!ensureAuthenticated()) return
        runCatching {
            val nowIso = java.time.Instant.now().toString()
            firestore.collection("aidCamps")
                .document(camp.id)
                .set(buildCampDocumentMap(camp, nowIso, "Android Field Unit (Undo)"), SetOptions.merge())
        }
    }
}
