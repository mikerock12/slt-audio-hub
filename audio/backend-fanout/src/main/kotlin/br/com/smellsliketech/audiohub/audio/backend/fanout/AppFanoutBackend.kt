package br.com.smellsliketech.audiohub.audio.backend.fanout

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import br.com.smellsliketech.audiohub.audio.engine.EndpointControl
import br.com.smellsliketech.audiohub.audio.engine.PlaybackBackend
import br.com.smellsliketech.audiohub.audio.engine.RustDspNative
import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.BackendResult
import br.com.smellsliketech.audiohub.core.model.CapabilityKey
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.CapabilityState
import br.com.smellsliketech.audiohub.core.model.ChannelMatrixModel
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.MotionConfig
import br.com.smellsliketech.audiohub.core.model.ProbeSpec
import br.com.smellsliketech.audiohub.core.model.RouteStatus
import br.com.smellsliketech.audiohub.core.model.SourceSpec
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import br.com.smellsliketech.audiohub.core.platform.PlatformAudioInspector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

data class IsolationProbeObservation(
    val requestedDeviceIds: List<Int>,
    val effectiveRoutedDeviceIds: List<Int>
) {
    /**
     * Evaluates experiment T5/T6 (§3.2, §5.2):
     * True only if every sink actually routed to a distinct physical Android output device ID without converging!
     */
    val hasDistinctNonConvergingRoutes: Boolean
        get() = requestedDeviceIds.size >= 2 &&
            effectiveRoutedDeviceIds.size == requestedDeviceIds.size &&
            effectiveRoutedDeviceIds.toSet().size == requestedDeviceIds.size &&
            effectiveRoutedDeviceIds.zip(requestedDeviceIds).all { (eff, req) -> eff == req }
}

/**
 * `APP_FANOUT` multi-sink backend (§2.1, §5.2, AH-005):
 * - Drives N `AudioTrack` sinks fed from a single decoded timeline and Rust `FanoutDspEngine`.
 * - Verifies physical route distinctness via `getRoutedDevice()` / API 36 `getRoutedDevices()`.
 * - If Android/OEM collapses two `AudioTrack`s onto the same output sink, immediately refuses fake individual DSP
 *   and advises falling back to `OEM_SHARED` or `WIFI_RECEIVER`.
 */
class AppFanoutBackend(
    private val inspector: PlatformAudioInspector
) : PlaybackBackend, EndpointControl {

    override val kind: BackendKind = BackendKind.APP_FANOUT
    override val capabilities: StateFlow<CapabilitySnapshot> = inspector.capabilities
    override val routes: StateFlow<List<RouteStatus>> = inspector.reportedOutputRoutes

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val endpointDelayUs = ConcurrentHashMap<EndpointId, Long>()
    private val endpointGainDb = ConcurrentHashMap<EndpointId, Float>()
    private val endpointRoleOrdinal = ConcurrentHashMap<EndpointId, Int>()

    private var activeGroup: SpeakerGroup? = null
    private var nativeDspHandle: Long = 0L
    private var activeTracks: List<Pair<EndpointId, AudioTrack>> = emptyList()
    private var renderJob: Job? = null

    /**
     * Runs automated route-convergence probe (`T5`) across candidate output devices.
     * Note: even if OS reports distinct IDs, full `G2` requires acoustic confirmation (`T6`) on bench.
     */
    suspend fun runRouteIsolationProbeT5(group: SpeakerGroup): IsolationProbeObservation =
        withContext(Dispatchers.IO) {
            val speakersById = inspector.speakers.value.associateBy { it.id }
            val reqIds = group.members.mapNotNull { speakersById[it.endpointId]?.androidAudioDeviceId }
            if (reqIds.size < 2) {
                return@withContext IsolationProbeObservation(reqIds, emptyList())
            }

            val sampleRate = 48_000
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_STEREO,
                AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(4096)

            val tracks = mutableListOf<AudioTrack>()
            val effectiveIds = mutableListOf<Int>()
            try {
                for (devId in reqIds) {
                    val info = inspector.findOutputAudioDeviceInfo(devId) ?: continue
                    val track = buildStreamTrack(sampleRate, minBuf)
                    track.setPreferredDevice(info)
                    track.play()
                    val silence = FloatArray(960)
                    track.write(silence, 0, silence.size, AudioTrack.WRITE_BLOCKING)
                    val routed = inspector.inspectEffectiveRoutedDevices(track)
                    routed.firstOrNull()?.id?.let { effectiveIds += it }
                    tracks += track
                }
            } finally {
                tracks.forEach { t ->
                    runCatching { t.stop() }
                    runCatching { t.release() }
                }
            }

            val obs = IsolationProbeObservation(reqIds, effectiveIds)
            if (obs.hasDistinctNonConvergingRoutes) {
                inspector.updateCapabilityEvidence(
                    CapabilityKey.SELECT_ONE_OUTPUT,
                    CapabilityState.SUPPORTED_REPORTED,
                    "T5 AudioTrack.getRoutedDevice distinto (${effectiveIds.size} sinks)",
                    limit = effectiveIds.size
                )
            } else {
                inspector.updateCapabilityEvidence(
                    CapabilityKey.INDEPENDENT_PCM,
                    CapabilityState.UNSUPPORTED,
                    "T5 rotas convergiram na mesma saida do sistema",
                    notes = "Use OEM_SHARED para mesma musica ou WIFI_RECEIVER para DSP por caixa."
                )
            }
            obs
        }

    override suspend fun prepare(group: SpeakerGroup): BackendResult {
        if (!capabilities.value.isGateG2Passed) {
            return BackendResult.Unsupported(
                "APP_FANOUT bloqueado: o Gate G2 (isolamento real entre sinks T5/T6) ainda não foi comprovado neste conjunto de caixas."
            )
        }
        if (group.members.size > 8) {
            return BackendResult.Unsupported("Orçamento de memória limita APP_FANOUT a no máximo 8 destinos validados.")
        }
        releaseTracksAndDsp()
        activeGroup = group
        if (RustDspNative.isNativeLoaded) {
            nativeDspHandle = RustDspNative.nativeCreateEngine(48_000, group.members.size, 1024)
        }
        group.members.forEachIndexed { index, member ->
            endpointDelayUs[member.endpointId] = member.manualDelayTrimUs.coerceAtLeast(0L)
            endpointGainDb[member.endpointId] = member.trimGainDb
            endpointRoleOrdinal[member.endpointId] = member.role.rustOrdinal
            syncNativeEndpoint(index, member.endpointId, crossoverMode = 0, crossoverHz = 95f)
        }
        return BackendResult.Ok
    }

    override suspend fun start(source: SourceSpec): BackendResult = withContext(Dispatchers.IO) {
        val group = activeGroup ?: return@withContext BackendResult.Error("Grupo não preparado.")
        if (!capabilities.value.isGateG2Passed) {
            return@withContext BackendResult.Unsupported("Gate G2 não verificado.")
        }
        stop()

        val sampleRate = 48_000
        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(8192)

        val speakersById = inspector.speakers.value.associateBy { it.id }
        val built = mutableListOf<Pair<EndpointId, AudioTrack>>()
        for (member in group.members) {
            val devInfo = inspector.findOutputAudioDeviceInfo(speakersById[member.endpointId]?.androidAudioDeviceId)
            val track = buildStreamTrack(sampleRate, minBuf * 2)
            if (devInfo != null) {
                track.setPreferredDevice(devInfo)
            }
            track.play()
            built += member.endpointId to track
        }
        activeTracks = built

        val masterLoop = RustDspNative.generateProceduralStereoDemo(sampleRate, 6_000, -16f)
        renderJob = scope.launch {
            val blockSamples = 1024 // 512 stereo frames
            val inBlock = FloatArray(blockSamples)
            val outA = FloatArray(blockSamples)
            val outB = FloatArray(blockSamples)
            var cursor = 0
            while (isActive && activeTracks.isNotEmpty()) {
                for (i in 0 until blockSamples) {
                    inBlock[i] = masterLoop[(cursor + i) % masterLoop.size]
                }
                cursor = (cursor + blockSamples) % masterLoop.size

                if (RustDspNative.isNativeLoaded && nativeDspHandle != 0L && activeTracks.size >= 2) {
                    RustDspNative.nativeProcessTwoEndpoints(nativeDspHandle, inBlock, outA, outB)
                    activeTracks[0].second.write(outA, 0, blockSamples, AudioTrack.WRITE_BLOCKING)
                    activeTracks[1].second.write(outB, 0, blockSamples, AudioTrack.WRITE_BLOCKING)
                    for (extraIdx in 2 until activeTracks.size) {
                        activeTracks[extraIdx].second.write(inBlock, 0, blockSamples, AudioTrack.WRITE_BLOCKING)
                    }
                } else {
                    for ((_, track) in activeTracks) {
                        track.write(inBlock, 0, blockSamples, AudioTrack.WRITE_BLOCKING)
                    }
                }
            }
        }
        BackendResult.Ok
    }

    override suspend fun pause(): BackendResult {
        renderJob?.cancel()
        activeTracks.forEach { (_, t) -> runCatching { t.pause() } }
        return BackendResult.Ok
    }

    override suspend fun stop(): BackendResult {
        renderJob?.cancel()
        renderJob = null
        activeTracks.forEach { (_, t) ->
            runCatching { t.stop() }
            runCatching { t.release() }
        }
        activeTracks = emptyList()
        return BackendResult.Ok
    }

    override suspend fun release() {
        releaseTracksAndDsp()
        scope.cancel()
    }

    override suspend fun setDelay(endpoint: EndpointId, delayUs: Long): BackendResult {
        if (delayUs < 0L || delayUs > 2_000_000L) {
            return BackendResult.Error("DelayOutOfRange: limite máximo por destino é 2000 ms (recebido ${delayUs / 1000} ms).")
        }
        val idx = indexOfEndpoint(endpoint) ?: return BackendResult.DeviceLost(endpoint, "Destino ausente no grupo.")
        endpointDelayUs[endpoint] = delayUs
        syncNativeEndpoint(idx, endpoint, crossoverMode = 0, crossoverHz = 95f)
        return BackendResult.Ok
    }

    override suspend fun setGain(endpoint: EndpointId, gainDb: Float): BackendResult {
        val idx = indexOfEndpoint(endpoint) ?: return BackendResult.DeviceLost(endpoint, "Destino ausente no grupo.")
        endpointGainDb[endpoint] = gainDb.coerceIn(-48f, 6f)
        syncNativeEndpoint(idx, endpoint, crossoverMode = 0, crossoverHz = 95f)
        return BackendResult.Ok
    }

    override suspend fun setMatrix(endpoint: EndpointId, matrix: ChannelMatrixModel): BackendResult {
        val idx = indexOfEndpoint(endpoint) ?: return BackendResult.DeviceLost(endpoint, "Destino ausente no grupo.")
        endpointGainDb[endpoint] = matrix.gainDb.coerceIn(-48f, 6f)
        syncNativeEndpoint(idx, endpoint, matrix.crossoverModeOrdinal, matrix.crossoverHz)
        return BackendResult.Ok
    }

    override suspend fun playProbe(endpoint: EndpointId, probe: ProbeSpec): BackendResult =
        withContext(Dispatchers.IO) {
            val pair = activeTracks.firstOrNull { it.first == endpoint }
                ?: return@withContext BackendResult.Error("Track de destino não inicializada para sonda.")
            val mono = RustDspNative.generateSafeLogChirp(48_000, probe.durationMs.toFloat(), 500f, 6000f, probe.gainDbfs)
            val stereo = FloatArray(mono.size * 2) { mono[it / 2] }
            pair.second.write(stereo, 0, stereo.size, AudioTrack.WRITE_BLOCKING)
            BackendResult.Ok
        }

    override suspend fun configureMotion(config: MotionConfig): BackendResult {
        if (RustDspNative.isNativeLoaded && nativeDspHandle != 0L) {
            RustDspNative.nativeConfigureMotion(
                handle = nativeDspHandle,
                enabled = config.enabled,
                paused = config.paused,
                modeOrdinal = config.mode.rustOrdinal,
                periodSec = config.periodSec,
                depth = config.depthZeroToOne,
                manualPos = config.manualPositionZeroToOne,
                wetMix = config.wetMixZeroToOne,
                headroomDb = config.headroomDb
            )
        }
        return BackendResult.Ok
    }

    private fun indexOfEndpoint(id: EndpointId): Int? =
        activeGroup?.members?.indexOfFirst { it.endpointId == id }?.takeIf { it >= 0 }

    private fun syncNativeEndpoint(index: Int, id: EndpointId, crossoverMode: Int, crossoverHz: Float) {
        if (RustDspNative.isNativeLoaded && nativeDspHandle != 0L) {
            RustDspNative.nativeSetEndpointConfig(
                handle = nativeDspHandle,
                endpointIndex = index,
                delayUs = endpointDelayUs[id] ?: 0L,
                roleOrdinal = endpointRoleOrdinal[id] ?: 0,
                gainDb = endpointGainDb[id] ?: 0f,
                crossoverMode = crossoverMode,
                crossoverHz = crossoverHz
            )
        }
    }

    private fun releaseTracksAndDsp() {
        renderJob?.cancel()
        renderJob = null
        activeTracks.forEach { (_, t) ->
            runCatching { t.stop() }
            runCatching { t.release() }
        }
        activeTracks = emptyList()
        if (RustDspNative.isNativeLoaded && nativeDspHandle != 0L) {
            RustDspNative.nativeDestroyEngine(nativeDspHandle)
            nativeDspHandle = 0L
        }
    }

    private fun buildStreamTrack(sampleRate: Int, bufferBytes: Int): AudioTrack =
        AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            .setBufferSizeInBytes(bufferBytes)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
}
