package com.crisisconnection.android

import android.content.Context
import android.os.StatFs
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface LocalGemmaState {
    data object NotDownloaded : LocalGemmaState
    data class Downloading(
        val downloadedMb: Long,
        val totalMb: Long,
        val percent: Int
    ) : LocalGemmaState
    data class Ready(
        val modelName: String,
        val modelPath: String
    ) : LocalGemmaState
    data class Error(val message: String) : LocalGemmaState
}

/**
 * Universal on-device Gemma 4 runtime powered by Google AI Edge LiteRT-LM (`litertlm-android`).
 * Enables true offline neural LLM inference on Android phones that do not support AICore / Gemini Nano.
 * Uses the official Apache 2.0 ungated `litert-community/gemma-4-E2B-it-litert-lm` bundle or any
 * `.litertlm` model present in app storage (or `/data/local/tmp/llm/` for ADB sideloading).
 */
class LocalGemmaEngine(private val context: Context) {
    companion object {
        const val MODEL_DISPLAY_NAME = "Gemma 4 E2B"
        const val MODEL_FILENAME = "gemma-4-E2B-it.litertlm"
        const val MODEL_DOWNLOAD_URL =
            "https://huggingface.co/litert-community/gemma-4-E2B-it-litert-lm/resolve/main/gemma-4-E2B-it.litertlm"
        private const val MIN_FREE_BYTES = 3_000_000_000L // ~3 GB headroom for 2.58 GB model
        private const val MIN_VALID_MODEL_BYTES = 50_000_000L // Reject tiny error HTML pages
    }

    private val inferenceMutex = Mutex()
    private val cancelRequested = AtomicBoolean(false)
    private var engine: Engine? = null
    private var loadedModelPath: String? = null
    private var activeBackendLabel: String = "CPU"

    private val _state = MutableStateFlow<LocalGemmaState>(LocalGemmaState.NotDownloaded)
    val state: StateFlow<LocalGemmaState> = _state.asStateFlow()

    init {
        refreshModelPresence()
    }

    private fun modelsDir(): File = File(context.filesDir, "models").apply { mkdirs() }

    private fun targetModelFile(): File = File(modelsDir(), MODEL_FILENAME)

    /**
     * Checks app-private models dir, external app files dir, and `/data/local/tmp/llm`
     * for a valid `.litertlm` bundle.
     */
    fun findInstalledModelFile(): File? {
        val candidateDirs = listOfNotNull(
            modelsDir(),
            context.getExternalFilesDir("models"),
            File("/data/local/tmp/llm")
        )
        for (dir in candidateDirs) {
            if (!dir.exists() || !dir.isDirectory || !dir.canRead()) continue
            val exact = File(dir, MODEL_FILENAME)
            if (exact.isFile && exact.canRead() && exact.length() >= MIN_VALID_MODEL_BYTES) {
                return exact
            }
            val anyBundle = dir.listFiles()
                ?.firstOrNull { f ->
                    f.isFile &&
                        f.canRead() &&
                        f.name.endsWith(".litertlm", ignoreCase = true) &&
                        f.length() >= MIN_VALID_MODEL_BYTES
                }
            if (anyBundle != null) return anyBundle
        }
        return null
    }

    fun isRuntimeSupported(): Boolean = !BleMeshManager.isAndroidEmulator()

    fun isModelDownloaded(): Boolean = isRuntimeSupported() && findInstalledModelFile() != null

    fun refreshModelPresence(): LocalGemmaState {
        if (!isRuntimeSupported()) {
            _state.value = LocalGemmaState.NotDownloaded
            return _state.value
        }
        if (_state.value is LocalGemmaState.Downloading) return _state.value
        val existing = findInstalledModelFile()
        val next = if (existing != null) {
            LocalGemmaState.Ready(
                modelName = displayNameForFile(existing),
                modelPath = existing.absolutePath
            )
        } else {
            LocalGemmaState.NotDownloaded
        }
        _state.value = next
        return next
    }

    private fun displayNameForFile(file: File): String {
        return if (file.name.equals(MODEL_FILENAME, ignoreCase = true)) {
            MODEL_DISPLAY_NAME
        } else {
            file.nameWithoutExtension
        }
    }

    fun cancelDownload() {
        cancelRequested.set(true)
    }

    /**
     * Downloads the Apache 2.0 Gemma 4 E2B `.litertlm` model into app storage with live progress.
     */
    suspend fun downloadModel(
        onProgress: ((downloadedMb: Long, totalMb: Long, percent: Int) -> Unit)? = null
    ): Result<File> = withContext(Dispatchers.IO) {
        if (!isRuntimeSupported()) {
            val err = IllegalStateException("Android Emulator virtual CPU does not support LiteRT-LM SIMD instructions")
            _state.value = LocalGemmaState.NotDownloaded
            return@withContext Result.failure(err)
        }
        findInstalledModelFile()?.let { existing ->
            _state.value = LocalGemmaState.Ready(displayNameForFile(existing), existing.absolutePath)
            return@withContext Result.success(existing)
        }

        val target = targetModelFile()
        val partFile = File(modelsDir(), "$MODEL_FILENAME.part")
        cancelRequested.set(false)

        val stat = StatFs(modelsDir().absolutePath)
        if (stat.availableBytes < MIN_FREE_BYTES) {
            val freeGb = String.format("%.1f", stat.availableBytes / 1_000_000_000.0)
            val err = IllegalStateException("Need ~3.0 GB free storage for Gemma 4 E2B (only $freeGb GB free)")
            _state.value = LocalGemmaState.Error(err.message ?: "Insufficient storage")
            return@withContext Result.failure(err)
        }

        _state.value = LocalGemmaState.Downloading(0L, 2580L, 0)
        onProgress?.invoke(0L, 2580L, 0)

        try {
            val conn = openFollowingRedirects(MODEL_DOWNLOAD_URL)
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("Model download HTTP $code")
                }
                val totalBytes = conn.contentLengthLong.takeIf { it > 0L } ?: 2_580_000_000L
                val totalMb = (totalBytes / (1024L * 1024L)).coerceAtLeast(1L)

                if (partFile.exists()) partFile.delete()
                BufferedInputStream(conn.inputStream, 64 * 1024).use { input ->
                    FileOutputStream(partFile).use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var downloaded = 0L
                        var lastEmittedPct = -1
                        var lastEmittedMb = -1L

                        while (true) {
                            if (cancelRequested.get()) {
                                throw CancellationException("Download cancelled")
                            }
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read

                            val dlMb = downloaded / (1024L * 1024L)
                            val pct = ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 99)
                            if (pct != lastEmittedPct || dlMb >= lastEmittedMb + 8L) {
                                lastEmittedPct = pct
                                lastEmittedMb = dlMb
                                _state.value = LocalGemmaState.Downloading(dlMb, totalMb, pct)
                                onProgress?.invoke(dlMb, totalMb, pct)
                            }
                        }
                        output.flush()
                    }
                }

                if (partFile.length() < MIN_VALID_MODEL_BYTES) {
                    partFile.delete()
                    throw IllegalStateException("Downloaded model file was incomplete")
                }

                if (target.exists()) target.delete()
                if (!partFile.renameTo(target)) {
                    partFile.copyTo(target, overwrite = true)
                    partFile.delete()
                }

                _state.value = LocalGemmaState.Ready(MODEL_DISPLAY_NAME, target.absolutePath)
                onProgress?.invoke(totalMb, totalMb, 100)
                Result.success(target)
            } finally {
                conn.disconnect()
            }
        } catch (ce: CancellationException) {
            partFile.delete()
            _state.value = LocalGemmaState.NotDownloaded
            Result.failure(ce)
        } catch (t: Throwable) {
            partFile.delete()
            val msg = t.message?.take(120) ?: "Download failed"
            _state.value = LocalGemmaState.Error(msg)
            Result.failure(t)
        }
    }

    private fun openFollowingRedirects(initialUrl: String): HttpURLConnection {
        var currentUrl = initialUrl
        repeat(8) {
            val conn = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 20_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "CrisisConnection-Android/1.0")
            }
            val code = conn.responseCode
            if (code in setOf(301, 302, 303, 307, 308)) {
                val location = conn.getHeaderField("Location")
                conn.disconnect()
                if (location.isNullOrBlank()) {
                    throw IllegalStateException("Redirect missing Location header")
                }
                currentUrl = URL(URL(currentUrl), location).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many HTTP redirects downloading model")
    }

    /**
     * Initializes the LiteRT-LM Engine once (trying GPU acceleration first, then falling back to CPU).
     */
    suspend fun warmUp(): Result<String> = withContext(Dispatchers.IO) {
        if (!isRuntimeSupported()) {
            return@withContext Result.failure(
                IllegalStateException("Android Emulator virtual CPU does not support LiteRT-LM SIMD instructions")
            )
        }
        inferenceMutex.withLock {
            runCatching {
                val file = findInstalledModelFile()
                    ?: throw IllegalStateException("Local Gemma 4 model not downloaded yet")
                ensureEngineInitialized(file)
                "${displayNameForFile(file)} ($activeBackendLabel)"
            }
        }
    }

    /**
     * Runs a single-turn grounded inference pass through the local LiteRT-LM Gemma engine.
     */
    suspend fun generate(systemInstruction: String, prompt: String): Pair<String, String> =
        withContext(Dispatchers.IO) {
            if (!isRuntimeSupported()) {
                throw IllegalStateException("Android Emulator virtual CPU does not support LiteRT-LM SIMD instructions")
            }
            inferenceMutex.withLock {
                val file = findInstalledModelFile()
                    ?: throw IllegalStateException("Local Gemma 4 model not downloaded yet")
                val activeEngine = ensureEngineInitialized(file)
                val convConfig = ConversationConfig(
                    systemInstruction = Contents.of(systemInstruction)
                )
                val reply = activeEngine.createConversation(convConfig).use { conversation ->
                    val responseMessage: Message = conversation.sendMessage(Message.of(prompt))
                    responseMessage.toString().trim()
                }
                if (reply.isBlank()) {
                    throw IllegalStateException("Local Gemma 4 returned an empty response")
                }
                reply to "${displayNameForFile(file)} · LiteRT-LM ($activeBackendLabel)"
            }
        }

    private fun ensureEngineInitialized(modelFile: File): Engine {
        if (!isRuntimeSupported()) {
            throw IllegalStateException("Android Emulator virtual CPU does not support LiteRT-LM SIMD instructions")
        }
        val current = engine
        if (current != null && loadedModelPath == modelFile.absolutePath) {
            return current
        }
        closeEngineLocked()

        val cachePath = context.cacheDir.absolutePath
        // On Android Emulators, virtual SwiftShader GPU lacks full OpenCL/LiteRT GPU support; use CPU directly.
        val candidates = if (BleMeshManager.isAndroidEmulator()) {
            listOf("CPU" to Backend.CPU())
        } else {
            listOf(
                "GPU" to Backend.GPU(),
                "CPU" to Backend.CPU()
            )
        }
        var lastError: Throwable? = null
        for ((label, backend) in candidates) {
            val attempt = runCatching {
                val config = EngineConfig(
                    modelPath = modelFile.absolutePath,
                    backend = backend,
                    cacheDir = cachePath
                )
                val created = Engine(config)
                try {
                    created.initialize()
                    created
                } catch (initErr: Throwable) {
                    Log.e("LocalGemmaEngine", "LiteRT-LM $label init failed: ${initErr.message}", initErr)
                    runCatching { created.close() }
                    throw initErr
                }
            }
            val initialized = attempt.getOrNull()
            if (initialized != null) {
                engine = initialized
                loadedModelPath = modelFile.absolutePath
                activeBackendLabel = label
                return initialized
            }
            lastError = attempt.exceptionOrNull()
        }
        throw lastError ?: IllegalStateException("Failed to initialize LiteRT-LM engine")
    }

    private fun closeEngineLocked() {
        runCatching { engine?.close() }
        engine = null
        loadedModelPath = null
    }

    fun close() {
        cancelDownload()
        runCatching { engine?.close() }
        engine = null
        loadedModelPath = null
    }
}
