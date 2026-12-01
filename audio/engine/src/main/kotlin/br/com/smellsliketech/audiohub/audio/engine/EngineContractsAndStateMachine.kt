package br.com.smellsliketech.audiohub.audio.engine

import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.BackendResult
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.ChannelMatrixModel
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.MotionConfig
import br.com.smellsliketech.audiohub.core.model.OperationalPhase
import br.com.smellsliketech.audiohub.core.model.ProbeSpec
import br.com.smellsliketech.audiohub.core.model.RouteStatus
import br.com.smellsliketech.audiohub.core.model.SourceSpec
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Core playback backend contract per specification §4.1.
 */
interface PlaybackBackend {
    val kind: BackendKind
    val capabilities: StateFlow<CapabilitySnapshot>
    val routes: StateFlow<List<RouteStatus>>

    suspend fun prepare(group: SpeakerGroup): BackendResult
    suspend fun start(source: SourceSpec): BackendResult
    suspend fun pause(): BackendResult
    suspend fun stop(): BackendResult
    suspend fun release()
}

/**
 * Per-endpoint DSP control contract per §4.1.
 * Shared OEM / single-output backends MUST return [BackendResult.Unsupported] rather than faking success.
 */
interface EndpointControl {
    suspend fun setDelay(endpoint: EndpointId, delayUs: Long): BackendResult
    suspend fun setGain(endpoint: EndpointId, gainDb: Float): BackendResult
    suspend fun setMatrix(endpoint: EndpointId, matrix: ChannelMatrixModel): BackendResult
    suspend fun playProbe(endpoint: EndpointId, probe: ProbeSpec): BackendResult
    suspend fun configureMotion(config: MotionConfig): BackendResult
}

data class OperationalSnapshot(
    val phase: OperationalPhase = OperationalPhase.IDLE,
    val generationToken: Long = 1L,
    val activeBackend: BackendKind = BackendKind.OEM_SHARED,
    val activeGroup: SpeakerGroup? = null,
    val reconnectAttempt: Int = 0,
    val statusDetailPt: String = "Pronto para selecionar caixas"
)

/**
 * Serialized operational state machine outside DSP threads (§10).
 * Uses a Mutex and monotonically increasing `generationToken` so delayed callbacks from stale routes are ignored.
 */
class OperationalStateMachine {
    private val mutex = Mutex()
    private val generation = AtomicLong(1L)

    private val _state = MutableStateFlow(OperationalSnapshot())
    val state: StateFlow<OperationalSnapshot> = _state.asStateFlow()

    suspend fun transition(
        targetPhase: OperationalPhase,
        detailPt: String,
        backend: BackendKind? = null,
        group: SpeakerGroup? = null,
        expectedGeneration: Long? = null
    ): Long? = mutex.withLock {
        val current = _state.value
        if (expectedGeneration != null && expectedGeneration != current.generationToken) {
            return@withLock null // Ignore stale callback
        }
        val nextGen = generation.incrementAndGet()
        _state.value = current.copy(
            phase = targetPhase,
            generationToken = nextGen,
            activeBackend = backend ?: current.activeBackend,
            activeGroup = group ?: current.activeGroup,
            reconnectAttempt = if (targetPhase == OperationalPhase.RECONNECTING) {
                current.reconnectAttempt + 1
            } else if (targetPhase == OperationalPhase.PLAYING || targetPhase == OperationalPhase.IDLE) {
                0
            } else {
                current.reconnectAttempt
            },
            statusDetailPt = detailPt
        )
        nextGen
    }

    suspend fun emergencyStopAndReset(reasonPt: String): Long = mutex.withLock {
        val nextGen = generation.incrementAndGet()
        _state.value = OperationalSnapshot(
            phase = OperationalPhase.IDLE,
            generationToken = nextGen,
            activeBackend = _state.value.activeBackend,
            activeGroup = _state.value.activeGroup,
            reconnectAttempt = 0,
            statusDetailPt = reasonPt
        )
        nextGen
    }

    /** Bounded exponential backoff in milliseconds (500 ms .. 8000 ms) per §10. */
    fun computeReconnectBackoffMs(attemptOneBased: Int): Long {
        val clamped = attemptOneBased.coerceIn(1, 5)
        return (500L shl (clamped - 1)).coerceAtMost(8_000L)
    }
}

/**
 * JNI bridge to `libslt_dsp_jni.so` with deterministic Kotlin math fallback when running inside host JVM tests.
 */
object RustDspNative {
    val isNativeLoaded: Boolean = runCatching {
        System.loadLibrary("slt_dsp_jni")
        true
    }.getOrDefault(false)

    @JvmStatic
    external fun nativeGenerateLogChirp(
        sampleRate: Int,
        durationMs: Float,
        fStartHz: Float,
        fEndHz: Float,
        gainDbfs: Float
    ): FloatArray

    @JvmStatic
    external fun nativeGenerateDemoStereo(
        sampleRate: Int,
        durationMs: Int,
        gainDbfs: Float
    ): FloatArray

    @JvmStatic
    external fun nativeGenerateBandSoundCheck(
        sampleRate: Int,
        bars: Int,
        gainDbfs: Float,
        mixModeOrdinal: Int
    ): FloatArray

    @JvmStatic
    external fun nativeEstimateProbe(
        reference: FloatArray,
        capture: FloatArray,
        sampleRate: Int,
        refStartUs: Long,
        capStartUs: Long,
        expectedRouteGen: Long,
        observedRouteGen: Long
    ): FloatArray

    @JvmStatic
    external fun nativeRobustEstimate(
        latenciesUs: LongArray,
        requireTwelve: Boolean
    ): LongArray

    @JvmStatic
    external fun nativeCreateEngine(
        sampleRate: Int,
        endpointCount: Int,
        maxBlockFrames: Int
    ): Long

    @JvmStatic
    external fun nativeDestroyEngine(handle: Long)

    @JvmStatic
    external fun nativeConfigureMotion(
        handle: Long,
        enabled: Boolean,
        paused: Boolean,
        modeOrdinal: Int,
        periodSec: Float,
        depth: Float,
        manualPos: Float,
        wetMix: Float,
        headroomDb: Float
    )

    @JvmStatic
    external fun nativeSetEndpointConfig(
        handle: Long,
        endpointIndex: Int,
        delayUs: Long,
        roleOrdinal: Int,
        gainDb: Float,
        crossoverMode: Int,
        crossoverHz: Float
    ): Boolean

    @JvmStatic
    external fun nativeSetEndpointEqAndMute(
        handle: Long,
        endpointIndex: Int,
        muted: Boolean,
        gainDb: Float,
        bassDb: Float,
        midDb: Float,
        trebleDb: Float
    ): Boolean

    @JvmStatic
    external fun nativeLoadMasterBlock(
        handle: Long,
        masterIn: FloatArray
    ): FloatArray

    @JvmStatic
    external fun nativeRenderEndpointBlock(
        handle: Long,
        endpointIndex: Int,
        endpointOut: FloatArray
    ): Boolean

    @JvmStatic
    external fun nativeProcessTwoEndpoints(
        handle: Long,
        masterIn: FloatArray,
        outA: FloatArray,
        outB: FloatArray
    ): FloatArray

    fun generateSafeLogChirp(
        sampleRate: Int = 48_000,
        durationMs: Float = 80f,
        fStartHz: Float = 500f,
        fEndHz: Float = 6_000f,
        gainDbfs: Float = -24f
    ): FloatArray {
        if (isNativeLoaded) {
            return nativeGenerateLogChirp(sampleRate, durationMs, fStartHz, fEndHz, gainDbfs)
        }
        val n = ((durationMs * sampleRate) / 1000f).roundToInt().coerceAtLeast(16)
        val safeDb = gainDbfs.coerceIn(-60f, -3f)
        val amp = 10.0.pow(safeDb / 20.0)
        val tSec = n.toDouble() / sampleRate.toDouble()
        val ratio = (fEndHz / fStartHz).toDouble()
        val lnRatio = ln(ratio)
        return FloatArray(n) { idx ->
            val t = idx.toDouble() / sampleRate.toDouble()
            val phase = 2.0 * PI * fStartHz * tSec * ((ratio.pow(t / tSec) - 1.0) / lnRatio)
            val hann = 0.5 * (1.0 - cos(2.0 * PI * idx / (n - 1).coerceAtLeast(1)))
            (amp * hann * sin(phase)).toFloat()
        }
    }

    fun generateProceduralStereoDemo(
        sampleRate: Int = 48_000,
        durationMs: Int = 4_000,
        gainDbfs: Float = -18f
    ): FloatArray {
        if (isNativeLoaded) {
            return nativeGenerateDemoStereo(sampleRate, durationMs, gainDbfs)
        }
        val frames = ((durationMs.toLong() * sampleRate) / 1000L).toInt().coerceAtLeast(64)
        val amp = 10.0.pow(gainDbfs.coerceIn(-48f, -6f) / 20.0).toFloat()
        val out = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val t = f.toFloat() / sampleRate.toFloat()
            out[2 * f] = (0.35f * amp * sin(2.0 * PI * 220.0 * t)).toFloat()
            out[2 * f + 1] = (0.35f * amp * sin(2.0 * PI * 329.63 * t)).toFloat()
        }
        return out
    }

    fun generateBandSoundCheck(
        sampleRate: Int = 48_000,
        bars: Int = 4,
        gainDbfs: Float = -14f,
        mixModeOrdinal: Int = 0
    ): FloatArray {
        if (isNativeLoaded) {
            return nativeGenerateBandSoundCheck(sampleRate, bars, gainDbfs, mixModeOrdinal)
        }
        // Pure JVM fallback for host unit tests
        val durationMs = (bars.coerceIn(1, 8) * 2143)
        return generateProceduralStereoDemo(sampleRate, durationMs, gainDbfs)
    }
}
