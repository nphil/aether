package net.nateshome.thermal.ai

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.system.Os
import android.util.Log
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.nateshome.thermal.data.AiBackendPref
import net.nateshome.thermal.nativebridge.NativeThermalBridge
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min

enum class ActiveAiBackend(val displayName: String, val badgeLabel: String) {
    NONE("Initializing", "Wait"),
    NPU_QNN_HTP("Qualcomm Hexagon NPU (QNN HTP)", "HTP NPU 2x"),
    GPU_QNN("Qualcomm Adreno GPU (QNN GPU)", "QNN GPU 2x"),
    CPU_MLAS("ARM64 CPU (ORT SIMD)", "CPU 2x"),
    UNAVAILABLE("Unavailable (Vulkan MFSR only)", "MFSR Only")
}

data class AiUpscalerStatus(
    val activeBackend: ActiveAiBackend = ActiveAiBackend.NONE,
    val latencyMs: Float = 0f,
    val isInferring: Boolean = false,
    val sanityPassed: Boolean = false,
    val socInfo: String = Build.SOC_MODEL.ifBlank { Build.HARDWARE },
    val initLog: String = ""
)

data class BackendBenchmarkResult(
    val backend: ActiveAiBackend,
    val avgMs: Float,
    val p95Ms: Float,
    val sanityPassed: Boolean,
    val note: String
)

class NpuUpscaler(private val context: Context) {

    companion object {
        private const val TAG = "NpuUpscaler"
        private const val IN_H = NativeThermalBridge.SENSOR_HEIGHT // 192
        private const val IN_W = NativeThermalBridge.SENSOR_WIDTH  // 256
        private const val IN_SIZE = IN_H * IN_W
        private const val OUT_H = NativeThermalBridge.HR_HEIGHT    // 384
        private const val OUT_W = NativeThermalBridge.HR_WIDTH     // 512
        private const val OUT_SIZE = OUT_H * OUT_W
    }

    private val _status = MutableStateFlow(AiUpscalerStatus())
    val status: StateFlow<AiUpscalerStatus> = _status.asStateFlow()

    private val sessionLock = Any()
    private var env: OrtEnvironment? = null
    private var session: OrtSession? = null
    private var inputName: String = "thermal_lr"
    private var currentPref: AiBackendPref? = null
    private var loopJob: Job? = null

    private fun ensureModelFile(): File? {
        val assetModel = context.assets.list("models")?.firstOrNull { it.endsWith(".onnx") } ?: return null
        val outDir = File(context.filesDir, "models").apply { mkdirs() }
        val outFile = File(outDir, assetModel)
        if (!outFile.exists() || outFile.length() == 0L) {
            context.assets.open("models/$assetModel").use { input ->
                outFile.outputStream().use { output -> input.copyTo(output) }
            }
        }
        return outFile
    }

    private fun configureAdspEnv() {
        val nativeDir = context.applicationInfo.nativeLibraryDir
        val adspPath = "$nativeDir;/vendor/lib/rfsa/adsp;/vendor/dsp/cdsp;/system/lib/rfsa/adsp;/system/vendor/lib/rfsa/adsp;/dsp"
        runCatching { Os.setenv("ADSP_LIBRARY_PATH", adspPath, true) }
    }

    suspend fun initialize(pref: AiBackendPref) = withContext(Dispatchers.Default) {
        synchronized(sessionLock) {
            if (currentPref == pref && session != null) return@withContext
            currentPref = pref
            session?.close()
            session = null
        }

        val modelFile = ensureModelFile()
        if (modelFile == null) {
            _status.value = _status.value.copy(
                activeBackend = ActiveAiBackend.UNAVAILABLE,
                initLog = "ONNX model asset missing"
            )
            return@withContext
        }

        configureAdspEnv()
        val ortEnv = runCatching { OrtEnvironment.getEnvironment() }.getOrElse { e ->
            _status.value = _status.value.copy(
                activeBackend = ActiveAiBackend.UNAVAILABLE,
                initLog = "ORT init error: ${e.message}"
            )
            return@withContext
        }

        val order = when (pref) {
            AiBackendPref.AUTO -> listOf(
                ActiveAiBackend.NPU_QNN_HTP,
                ActiveAiBackend.GPU_QNN,
                ActiveAiBackend.CPU_MLAS
            )
            AiBackendPref.NPU -> listOf(ActiveAiBackend.NPU_QNN_HTP, ActiveAiBackend.CPU_MLAS)
            AiBackendPref.GPU -> listOf(ActiveAiBackend.GPU_QNN, ActiveAiBackend.CPU_MLAS)
            AiBackendPref.CPU -> listOf(ActiveAiBackend.CPU_MLAS)
        }

        val logs = StringBuilder()
        for (candidate in order) {
            val res = tryCreateAndProbe(ortEnv, modelFile.absolutePath, candidate)
            if (res.session != null && res.sanityPassed) {
                synchronized(sessionLock) {
                    env = ortEnv
                    session = res.session
                    inputName = res.session.inputNames.firstOrNull() ?: "thermal_lr"
                }
                _status.value = AiUpscalerStatus(
                    activeBackend = candidate,
                    latencyMs = res.latencyMs,
                    isInferring = false,
                    sanityPassed = true,
                    socInfo = Build.SOC_MODEL.ifBlank { Build.HARDWARE },
                    initLog = logs.append("Selected ${candidate.badgeLabel} (${"%.1f".format(res.latencyMs)} ms)").toString()
                )
                Log.i(TAG, "AI SR backend ready: ${candidate.displayName}, probe=${res.latencyMs}ms")
                return@withContext
            } else {
                res.session?.close()
                logs.append("${candidate.badgeLabel}: ${res.note}; ")
                Log.w(TAG, "Backend rejected (${candidate.badgeLabel}): ${res.note}")
            }
        }

        _status.value = AiUpscalerStatus(
            activeBackend = ActiveAiBackend.UNAVAILABLE,
            sanityPassed = false,
            initLog = logs.toString()
        )
    }

    private data class ProbeResult(
        val session: OrtSession?,
        val sanityPassed: Boolean,
        val latencyMs: Float,
        val note: String
    )

    private fun tryCreateAndProbe(
        ortEnv: OrtEnvironment,
        modelPath: String,
        backend: ActiveAiBackend
    ): ProbeResult {
        val opts = OrtSession.SessionOptions()
        return try {
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            opts.setIntraOpNumThreads(2)

            when (backend) {
                ActiveAiBackend.NPU_QNN_HTP -> {
                    val nativeLibDir = context.applicationInfo.nativeLibraryDir
                    val bundledQnn = File(nativeLibDir, "libQnnHtp.so")
                    val qnnBackendPath = if (bundledQnn.exists()) bundledQnn.absolutePath else "libQnnHtp.so"
                    opts.addQnn(
                        mapOf(
                            "backend_path" to qnnBackendPath,
                            "htp_performance_mode" to "burst",
                            "htp_graph_finalization_optimization_mode" to "3",
                            "enable_htp_fp16_precision" to "0",
                            "qnn_context_priority" to "high"
                        )
                    )
                }
                ActiveAiBackend.GPU_QNN -> {
                    val nativeLibDir = context.applicationInfo.nativeLibraryDir
                    val bundledGpu = File(nativeLibDir, "libQnnGpu.so")
                    if (!bundledGpu.exists()) {
                        return ProbeResult(null, false, 0f, "QNN GPU library not present")
                    }
                    opts.addQnn(mapOf("backend_path" to bundledGpu.absolutePath))
                }
                ActiveAiBackend.CPU_MLAS -> {
                    opts.setIntraOpNumThreads(4)
                }
                else -> return ProbeResult(null, false, 0f, "Unsupported")
            }

            val sess = ortEnv.createSession(modelPath, opts)
            val inName = sess.inputNames.firstOrNull() ?: "thermal_lr"

            // Build deterministic gradient sanity ramp [0..1]
            val probeIn = ByteBuffer.allocateDirect(IN_SIZE * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            for (y in 0 until IN_H) {
                for (x in 0 until IN_W) {
                    probeIn.put(((x.toFloat() / IN_W) + (y.toFloat() / IN_H)) * 0.5f)
                }
            }
            probeIn.rewind()

            val shape = longArrayOf(1L, 1L, IN_H.toLong(), IN_W.toLong())
            var ms = 0f
            var passed = false
            var failReason = "Invalid shape"

            // Warm-up run + timed probe run
            OnnxTensor.createTensor(ortEnv, probeIn, shape).use { tensor ->
                sess.run(mapOf(inName to tensor)).use { it.close() }
                val t0 = SystemClock.elapsedRealtimeNanos()
                sess.run(mapOf(inName to tensor)).use { result ->
                    ms = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6f
                    val outTensor = result[0] as? OnnxTensor
                    val fb = outTensor?.floatBuffer
                    if (fb != null && fb.remaining() >= OUT_SIZE) {
                        var mn = Float.POSITIVE_INFINITY
                        var mx = Float.NEGATIVE_INFINITY
                        var valid = true
                        for (i in 0 until OUT_SIZE) {
                            val v = fb.get(i)
                            if (v.isNaN() || v.isInfinite()) {
                                valid = false
                                failReason = "NaN/Inf output"
                                break
                            }
                            mn = min(mn, v)
                            mx = max(mx, v)
                        }
                        if (valid) {
                            if (mx - mn > 0.05f && mn >= -0.35f && mx <= 1.35f) {
                                passed = true
                                failReason = "OK"
                            } else {
                                failReason = "Degenerate range [$mn..$mx]"
                            }
                        }
                    }
                }
            }

            opts.close()
            ProbeResult(sess, passed, ms, failReason)
        } catch (t: Throwable) {
            runCatching { opts.close() }
            val rawMsg = (t.message ?: t.javaClass.simpleName).substringAfter("message: ").substringBefore('\n').take(64)
            ProbeResult(null, false, 0f, rawMsg.ifBlank { "Backend init failed" })
        }
    }

    fun startLoop(scope: CoroutineScope, enabledProvider: () -> Boolean) {
        loopJob?.cancel()
        loopJob = scope.launch(Dispatchers.Default) {
            val inBuf = FloatArray(IN_SIZE)
            val inDirect = ByteBuffer.allocateDirect(IN_SIZE * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
            val outCopy = FloatArray(OUT_SIZE)
            val shape = longArrayOf(1L, 1L, IN_H.toLong(), IN_W.toLong())

            while (isActive) {
                val active = enabledProvider() && NativeThermalBridge.isLoaded
                if (!active) {
                    if (NativeThermalBridge.isLoaded) {
                        NativeThermalBridge.nativeSubmitNpuOutput(null, false)
                    }
                    if (_status.value.isInferring) {
                        _status.value = _status.value.copy(isInferring = false)
                    }
                    delay(120)
                    continue
                }

                val hasInput = NativeThermalBridge.nativeCopyNpuInput(inBuf)
                val sess: OrtSession?
                val ortEnv: OrtEnvironment?
                val name: String
                synchronized(sessionLock) {
                    sess = session
                    ortEnv = env
                    name = inputName
                }

                if (!hasInput || sess == null || ortEnv == null) {
                    delay(40)
                    continue
                }

                inDirect.clear()
                inDirect.put(inBuf)
                inDirect.rewind()

                val t0 = SystemClock.elapsedRealtimeNanos()
                val ok = runCatching {
                    OnnxTensor.createTensor(ortEnv, inDirect, shape).use { tensor ->
                        sess.run(mapOf(name to tensor)).use { result ->
                            val fb = (result[0] as? OnnxTensor)?.floatBuffer ?: return@use false
                            if (fb.remaining() < OUT_SIZE) return@use false
                            for (i in 0 until OUT_SIZE) {
                                outCopy[i] = fb.get(i).coerceIn(0f, 1f)
                            }
                            true
                        }
                    }
                }.getOrDefault(false)

                val dtMs = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6f
                if (ok) {
                    NativeThermalBridge.nativeSubmitNpuOutput(outCopy, true)
                    val prev = _status.value.latencyMs
                    val ema = if (prev <= 0.1f) dtMs else prev * 0.85f + dtMs * 0.15f
                    _status.value = _status.value.copy(latencyMs = ema, isInferring = true)
                } else {
                    delay(40)
                }

                // Target ~25 Hz cadence without burning 100% DSP when camera is steady
                val sleepMs = (38L - dtMs.toLong()).coerceAtLeast(8L)
                delay(sleepMs)
            }
        }
    }

    suspend fun runBenchmark(): List<BackendBenchmarkResult> = withContext(Dispatchers.Default) {
        val modelFile = ensureModelFile() ?: return@withContext emptyList()
        val ortEnv = runCatching { OrtEnvironment.getEnvironment() }.getOrNull() ?: return@withContext emptyList()
        configureAdspEnv()

        val candidates = listOf(
            ActiveAiBackend.NPU_QNN_HTP,
            ActiveAiBackend.GPU_QNN,
            ActiveAiBackend.CPU_MLAS
        )
        val probeBuf = ByteBuffer.allocateDirect(IN_SIZE * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
        for (i in 0 until IN_SIZE) probeBuf.put((i % IN_W) / IN_W.toFloat())
        val shape = longArrayOf(1L, 1L, IN_H.toLong(), IN_W.toLong())

        candidates.map { backend ->
            val probe = tryCreateAndProbe(ortEnv, modelFile.absolutePath, backend)
            val sess = probe.session
            if (sess == null || !probe.sanityPassed) {
                sess?.close()
                BackendBenchmarkResult(backend, 0f, 0f, false, probe.note)
            } else {
                val times = FloatArray(15)
                val inName = sess.inputNames.firstOrNull() ?: "thermal_lr"
                for (iter in times.indices) {
                    probeBuf.rewind()
                    val t0 = SystemClock.elapsedRealtimeNanos()
                    OnnxTensor.createTensor(ortEnv, probeBuf, shape).use { t ->
                        sess.run(mapOf(inName to t)).use { }
                    }
                    times[iter] = (SystemClock.elapsedRealtimeNanos() - t0) / 1e6f
                }
                sess.close()
                times.sort()
                BackendBenchmarkResult(
                    backend = backend,
                    avgMs = times.average().toFloat(),
                    p95Ms = times[(times.size - 1).coerceAtLeast(0)],
                    sanityPassed = true,
                    note = "Verified 512x384 output"
                )
            }
        }
    }

    fun close() {
        loopJob?.cancel()
        synchronized(sessionLock) {
            runCatching { session?.close() }
            session = null
        }
    }
}
