package br.com.smellsliketech.audiohub.audio.engine

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.MotionConfig
import br.com.smellsliketech.audiohub.core.model.SoundCheckMixKind
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import br.com.smellsliketech.audiohub.core.platform.PlatformAudioInspector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

data class SoundCheckEngineState(
    val isPlaying: Boolean = false,
    val mixKind: SoundCheckMixKind = SoundCheckMixKind.FULL_BAND,
    val soloEndpointId: EndpointId? = null,
    val isolatedPerSpeakerActive: Boolean = false,
    val statusDetailPt: String = "Pronto para iniciar o teste musical com baixo, bateria, guitarra e estéreo."
)

/**
 * Real-time interactive Sound Check & Per-Speaker 3-Band EQ engine (`48 kHz` PCM Float).
 * - Uses the Rust `FanoutDspEngine` (`nativeLoadMasterBlock` / `nativeRenderEndpointBlock`) for
 *   click-free live Mute, Solo, Volume, 3-Band EQ (Graves/Médios/Agudos), Sync Delay, and Motion Surround.
 * - When `Gate G2` is verified (or distinct output `AudioDeviceInfo` routes exist), drives independent
 *   `AudioTrack` sinks per speaker.
 * - In shared OEM/single-route mode, transparently drives the active route while letting the user
 *   switch Solo/Compare to audition each speaker's EQ & gain curve live without false hardware claims.
 */
class SoundCheckAudioEngine(
    private val inspector: PlatformAudioInspector
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _state = MutableStateFlow(SoundCheckEngineState())
    val state: StateFlow<SoundCheckEngineState> = _state.asStateFlow()

    @Volatile
    private var currentGroup: SpeakerGroup? = null

    @Volatile
    private var currentMotion: MotionConfig = MotionConfig()

    @Volatile
    private var currentMix: SoundCheckMixKind = SoundCheckMixKind.FULL_BAND

    @Volatile
    private var soloEndpointId: EndpointId? = null

    @Volatile
    private var masterLoopPcm: FloatArray = FloatArray(0)

    private var nativeHandle: Long = 0L
    private var renderJob: Job? = null
    private var tracks: List<Pair<EndpointId?, AudioTrack>> = emptyList()

    private val dspLock = Any()

    fun startLoop(
        group: SpeakerGroup?,
        motion: MotionConfig,
        mixKind: SoundCheckMixKind = currentMix
    ) {
        stop()
        currentGroup = group
        currentMotion = motion
        currentMix = mixKind

        val sampleRate = 48_000
        masterLoopPcm = RustDspNative.generateBandSoundCheck(
            sampleRate = sampleRate,
            bars = 4,
            gainDbfs = -14f,
            mixModeOrdinal = mixKind.rustOrdinal
        )

        val members = group?.members.orEmpty()
        val speakersById = inspector.speakers.value.associateBy { it.id }
        val distinctOutputIds = members
            .mapNotNull { speakersById[it.endpointId]?.androidAudioDeviceId }
            .distinct()
        val canUseMultiSink = inspector.capabilities.value.isGateG2Passed &&
            members.size >= 2 &&
            distinctOutputIds.size >= 2

        val minBuf = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(8192)

        val endpointCount = members.size.coerceIn(1, 8)
        synchronized(dspLock) {
            if (RustDspNative.isNativeLoaded) {
                nativeHandle = RustDspNative.nativeCreateEngine(sampleRate, endpointCount, 512)
            }
            pushAllConfigsLocked()
        }

        val createdTracks = mutableListOf<Pair<EndpointId?, AudioTrack>>()
        if (canUseMultiSink) {
            for (m in members) {
                val track = buildTrack(sampleRate, minBuf * 2)
                val devInfo = inspector.findOutputAudioDeviceInfo(speakersById[m.endpointId]?.androidAudioDeviceId)
                if (devInfo != null) {
                    track.setPreferredDevice(devInfo)
                }
                track.play()
                createdTracks += m.endpointId to track
            }
        } else {
            val sharedTrack = buildTrack(sampleRate, minBuf * 2)
            sharedTrack.play()
            createdTracks += null to sharedTrack
        }
        tracks = createdTracks

        _state.value = SoundCheckEngineState(
            isPlaying = true,
            mixKind = mixKind,
            soloEndpointId = soloEndpointId,
            isolatedPerSpeakerActive = canUseMultiSink,
            statusDetailPt = if (canUseMultiSink) {
                "Teste de som ativo em ${createdTracks.size} saídas físicas isoladas (Mute, Volume e EQ independentes por caixa)."
            } else {
                "Teste de som ativo no fluxo compartilhado do sistema (use Solo/Comparar para audição de curva EQ e Seletor de Mídia nativo para volume/mute Bluetooth)."
            }
        )

        renderJob = scope.launch {
            val blockSamples = 1024 // 512 stereo frames (~10.67 ms)
            val inBlock = FloatArray(blockSamples)
            val outBlock = FloatArray(blockSamples)
            var cursor = 0

            while (isActive && tracks.isNotEmpty()) {
                val loop = masterLoopPcm
                if (loop.size < 2) break
                for (i in 0 until blockSamples) {
                    inBlock[i] = loop[(cursor + i) % loop.size]
                }
                cursor = (cursor + blockSamples) % loop.size

                if (RustDspNative.isNativeLoaded && nativeHandle != 0L) {
                    synchronized(dspLock) {
                        if (nativeHandle != 0L) {
                            RustDspNative.nativeLoadMasterBlock(nativeHandle, inBlock)
                        }
                    }
                    if (canUseMultiSink) {
                        for ((idx, pair) in tracks.withIndex()) {
                            val ok = synchronized(dspLock) {
                                nativeHandle != 0L && RustDspNative.nativeRenderEndpointBlock(nativeHandle, idx, outBlock)
                            }
                            if (ok) {
                                pair.second.write(outBlock, 0, blockSamples, AudioTrack.WRITE_BLOCKING)
                            }
                        }
                    } else {
                        val activeIdx = resolveSharedAuditionIndex()
                        val ok = synchronized(dspLock) {
                            nativeHandle != 0L && RustDspNative.nativeRenderEndpointBlock(nativeHandle, activeIdx, outBlock)
                        }
                        if (ok) {
                            tracks[0].second.write(outBlock, 0, blockSamples, AudioTrack.WRITE_BLOCKING)
                        }
                    }
                } else {
                    for ((_, track) in tracks) {
                        track.write(inBlock, 0, blockSamples, AudioTrack.WRITE_BLOCKING)
                    }
                }
            }
        }
    }

    fun updateMix(mixKind: SoundCheckMixKind) {
        if (currentMix == mixKind && masterLoopPcm.isNotEmpty()) return
        currentMix = mixKind
        masterLoopPcm = RustDspNative.generateBandSoundCheck(
            sampleRate = 48_000,
            bars = 4,
            gainDbfs = -14f,
            mixModeOrdinal = mixKind.rustOrdinal
        )
        _state.value = _state.value.copy(mixKind = mixKind)
    }

    fun updateGroupLive(group: SpeakerGroup?) {
        currentGroup = group
        synchronized(dspLock) {
            pushAllConfigsLocked()
        }
    }

    fun updateMotionLive(motion: MotionConfig) {
        currentMotion = motion
        synchronized(dspLock) {
            pushMotionLocked()
        }
    }

    fun setSoloEndpoint(endpointId: EndpointId?) {
        soloEndpointId = endpointId
        synchronized(dspLock) {
            pushAllConfigsLocked()
        }
        _state.value = _state.value.copy(soloEndpointId = endpointId)
    }

    fun stop() {
        renderJob?.cancel()
        renderJob = null
        tracks.forEach { (_, t) ->
            runCatching { t.pause() }
            runCatching { t.flush() }
            runCatching { t.release() }
        }
        tracks = emptyList()
        synchronized(dspLock) {
            if (RustDspNative.isNativeLoaded && nativeHandle != 0L) {
                RustDspNative.nativeDestroyEngine(nativeHandle)
                nativeHandle = 0L
            }
        }
        _state.value = _state.value.copy(
            isPlaying = false,
            statusDetailPt = "Teste de som encerrado."
        )
    }

    fun release() {
        stop()
        scope.cancel()
    }

    private fun resolveSharedAuditionIndex(): Int {
        val members = currentGroup?.members.orEmpty()
        val solo = soloEndpointId
        if (solo != null) {
            val found = members.indexOfFirst { it.endpointId == solo }
            if (found >= 0) return found
        }
        val firstUnmuted = members.indexOfFirst { !it.muted }
        return if (firstUnmuted >= 0) firstUnmuted else 0
    }

    private fun pushMotionLocked() {
        if (!RustDspNative.isNativeLoaded || nativeHandle == 0L) return
        val m = currentMotion
        RustDspNative.nativeConfigureMotion(
            handle = nativeHandle,
            enabled = m.enabled,
            paused = m.paused,
            modeOrdinal = m.mode.rustOrdinal,
            periodSec = m.periodSec,
            depth = m.depthZeroToOne,
            manualPos = m.manualPositionZeroToOne,
            wetMix = m.wetMixZeroToOne,
            headroomDb = m.headroomDb
        )
    }

    private fun pushAllConfigsLocked() {
        if (!RustDspNative.isNativeLoaded || nativeHandle == 0L) return
        pushMotionLocked()
        val members = currentGroup?.members.orEmpty()
        val solo = soloEndpointId
        if (members.isEmpty()) {
            RustDspNative.nativeSetEndpointConfig(nativeHandle, 0, 0L, 0, 0f, 0, 95f)
            RustDspNative.nativeSetEndpointEqAndMute(nativeHandle, 0, false, 0f, 0f, 0f, 0f)
            return
        }
        val allMuted = members.all { it.muted }
        members.forEachIndexed { index, m ->
            val effectiveMute = if (solo != null) {
                m.endpointId != solo
            } else {
                m.muted || allMuted
            }
            RustDspNative.nativeSetEndpointConfig(
                handle = nativeHandle,
                endpointIndex = index,
                delayUs = m.manualDelayTrimUs.coerceAtLeast(0L),
                roleOrdinal = m.role.rustOrdinal,
                gainDb = m.trimGainDb,
                crossoverMode = 0,
                crossoverHz = 95f
            )
            RustDspNative.nativeSetEndpointEqAndMute(
                handle = nativeHandle,
                endpointIndex = index,
                muted = effectiveMute,
                gainDb = m.trimGainDb,
                bassDb = m.eqBassDb,
                midDb = m.eqMidDb,
                trebleDb = m.eqTrebleDb
            )
        }
    }

    private fun buildTrack(sampleRate: Int, bufferBytes: Int): AudioTrack =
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
