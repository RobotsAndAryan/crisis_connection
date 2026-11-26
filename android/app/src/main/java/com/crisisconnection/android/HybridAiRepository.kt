package com.crisisconnection.android

import android.graphics.Bitmap
import com.crisisconnection.android.data.CrisisSeedData
import com.google.firebase.Firebase
import com.google.firebase.FirebaseApp
import com.google.firebase.ai.InferenceMode
import com.google.firebase.ai.OnDeviceConfig
import com.google.firebase.ai.ai
import com.google.firebase.ai.annotations.PublicPreviewAPI
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.content
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import kotlinx.coroutines.tasks.await

data class HybridResponse(
    val text: String,
    val inferenceSource: String,
    val latencyMs: Long
)

/**
 * Android Hybrid AI Repository powered by Firebase AI Logic (`firebase-ai` + `firebase-ai-ondevice`).
 * - Offline Field Mode: InferenceMode.ONLY_ON_DEVICE (Gemini Nano 4 via AICore)
 * - Hybrid Mode: InferenceMode.PREFER_ON_DEVICE (Nano 4 first, Cloud Gemini fallback)
 * - Sandbox Fallback: Deterministic local router and offline protocol responder when Firebase isn't configured
 */
@OptIn(PublicPreviewAPI::class)
class HybridAiRepository {
    private val firebaseAvailable: Boolean
        get() = runCatching { FirebaseApp.getInstance() != null }.getOrDefault(false)

    private val ai by lazy { Firebase.ai(backend = GenerativeBackend.googleAI()) }
    private val firestore by lazy { FirebaseFirestore.getInstance() }
    private val remoteConfig by lazy { FirebaseRemoteConfig.getInstance() }
    private val auth by lazy { FirebaseAuth.getInstance() }

    private var cloudModelName: String = "gemini-2.5-flash"
    var dangerWeight: Double = 0.45
        private set

    suspend fun bootstrapCloudConfig() {
        if (!firebaseAvailable) return
        runCatching {
            if (auth.currentUser == null) {
                auth.signInAnonymously().await()
            }
            remoteConfig.setDefaultsAsync(
                mapOf(
                    "cloud_model_name" to "gemini-2.5-flash",
                    "danger_weight" to 0.45,
                    "mesh_base_cycle_sec" to 15L
                )
            ).await()
            remoteConfig.fetchAndActivate().await()
            val remoteModel = remoteConfig.getString("cloud_model_name")
            if (remoteModel.isNotBlank()) cloudModelName = remoteModel
            val remoteWeight = remoteConfig.getDouble("danger_weight")
            if (remoteWeight in 0.1..1.5) dangerWeight = remoteWeight
        }
    }

    /**
     * Pre-departure warm-up: prepares Android Gemini Nano 4 before departing signal range.
     */
    suspend fun warmUpOnDeviceNano(): Boolean {
        if (!firebaseAvailable) return false
        return runCatching {
            val model = ai.generativeModel(
                modelName = cloudModelName,
                onDeviceConfig = OnDeviceConfig(mode = InferenceMode.ONLY_ON_DEVICE)
            )
            model.onDeviceExtension?.warmUp()
            true
        }.getOrDefault(false)
    }

    /**
     * Field Worker Hybrid Query: queries local aid camps and offline emergency protocols.
     */
    suspend fun askFieldAssistant(
        query: String,
        camps: List<AidCampRecord>,
        offlineStrict: Boolean,
        attachedPhoto: Bitmap? = null
    ): HybridResponse {
        val start = System.currentTimeMillis()
        val ranked = SafePathRouter.rankOperationalCamps(450.0, 265.0, camps, dangerWeight)

        if (firebaseAvailable) {
            val live = runCatching {
                val mode = if (offlineStrict) InferenceMode.ONLY_ON_DEVICE else InferenceMode.PREFER_ON_DEVICE
                val model = ai.generativeModel(
                    modelName = cloudModelName,
                    onDeviceConfig = OnDeviceConfig(mode = mode)
                )
                val campContext = ranked.joinToString("\n") { r ->
                    "- [${r.camp.code}] ${r.camp.name}: Status=${r.camp.status}, Beds=${r.camp.availableBeds}/${r.camp.totalBeds}, Safety=${r.camp.safetyLevel}/10, Dist=${r.distanceKm}km, Score=${r.weightedScore}"
                }
                val promptText = """
                    YOU ARE CRISIS CONNECTION ANDROID FIELD AI.
                    Use the local aid camp database below to give concise, actionable triage and evacuation guidance.
                    LOCAL CAMPS (sorted by distance x danger):
                    $campContext

                    FIELD WORKER QUERY:
                    $query
                """.trimIndent()

                val response = if (attachedPhoto != null) {
                    model.generateContent(
                        content {
                            image(attachedPhoto)
                            text(promptText)
                        }
                    )
                } else {
                    model.generateContent(promptText)
                }

                HybridResponse(
                    text = response.text ?: buildLocalFallback(query, ranked, camps),
                    inferenceSource = response.inferenceSource.name,
                    latencyMs = System.currentTimeMillis() - start
                )
            }.getOrNull()

            if (live != null) return live
        }

        return HybridResponse(
            text = buildLocalFallback(query, ranked, camps),
            inferenceSource = "LOCAL_FALLBACK_ENGINE",
            latencyMs = System.currentTimeMillis() - start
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
            return "${protocol.title} (${protocol.severity})\n${protocol.summary}\n\n$steps\n\nWarnings: ${protocol.warnings.joinToString(" · ")}$nearest"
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
            appendLine("Availability: ${best.camp.availableBeds}/${best.camp.totalBeds} open beds · Safety ${best.camp.safetyLevel}/10 · Uncertainty ${best.camp.uncertaintyScore}%")
            append("Weighted route cost: ${best.weightedScore}")
            append(excluded)
        }
    }

    /**
     * Broadcasts a Camp Destroyed emergency alert to Firestore when configured (queued offline automatically).
     */
    fun broadcastCampDestroyed(camp: AidCampRecord) {
        if (!firebaseAvailable) return
        runCatching {
            val nowIso = java.time.Instant.now().toString()
            firestore.collection("aidCamps").document(camp.id).update(
                mapOf(
                    "status" to "DESTROYED",
                    "availableBeds" to 0,
                    "safetyLevel" to 1,
                    "lastUpdated" to nowIso
                )
            )
            firestore.collection("emergencyAlerts")
                .document("alert-android-${System.currentTimeMillis()}")
                .set(
                    mapOf(
                        "severity" to "CRITICAL",
                        "title" to "Camp destroyed: ${camp.name} (${camp.code})",
                        "message" to "Reported destroyed via Android field handset. All nearby routes recalculated.",
                        "campId" to camp.id,
                        "timestamp" to nowIso,
                        "source" to "Android Field Unit",
                        "acknowledged" to false,
                        "propagatedViaMesh" to true
                    )
                )
        }
    }
}
