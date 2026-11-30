package br.com.smellsliketech.audiohub.audio.backend.nativeaudio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.provider.Settings
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import br.com.smellsliketech.audiohub.audio.engine.EndpointControl
import br.com.smellsliketech.audiohub.audio.engine.PlaybackBackend
import br.com.smellsliketech.audiohub.audio.engine.RustDspNative
import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.BackendResult
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.ChannelMatrixModel
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.MotionConfig
import br.com.smellsliketech.audiohub.core.model.ProbeSpec
import br.com.smellsliketech.audiohub.core.model.RouteStatus
import br.com.smellsliketech.audiohub.core.model.SourceSpec
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import br.com.smellsliketech.audiohub.core.model.TestSignalKind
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
import kotlin.math.PI
import kotlin.math.sin

/**
 * Implements `OEM_SHARED` and `APP_SINGLE` playback backends (§2.1, §5.1).
 * - Uses AndroidX Media3 ExoPlayer for local SAF files and `AudioTrack` for deterministic bench tones.
 * - Preserves system media routing in `OEM_SHARED` so HyperOS / Android native Dual Audio distributes a single stream.
 * - Explicitly returns [BackendResult.Unsupported] on [EndpointControl] per §4.1 (zero fake DSP claims).
 */
class NativePlaybackBackend(
    private val context: Context,
    private val inspector: PlatformAudioInspector,
    override val kind: BackendKind = BackendKind.OEM_SHARED
) : PlaybackBackend, EndpointControl {

    override val capabilities: StateFlow<CapabilitySnapshot> = inspector.capabilities
    override val routes: StateFlow<List<RouteStatus>> = inspector.reportedOutputRoutes

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var exoPlayer: ExoPlayer? = null
    private var toneTrack: AudioTrack? = null
    private var toneJob: Job? = null
    private var preparedGroup: SpeakerGroup? = null

    override suspend fun prepare(group: SpeakerGroup): BackendResult {
        inspector.refreshSnapshot("NativeBackend.prepare")
        preparedGroup = group

        val connectedCount = inspector.speakers.value.count { it.isConnected }
        if (kind == BackendKind.OEM_SHARED && group.members.size >= 2 && connectedCount < 2) {
            return BackendResult.NeedsUserAction(
                instructionPt = "Conecte pelo menos duas caixas Bluetooth e ative o Compartilhamento de Áudio nas configurações Bluetooth da HyperOS/Android.",
                settingsAction = Settings.ACTION_BLUETOOTH_SETTINGS
            )
        }
        ensureExoPlayer()
        return BackendResult.Ok
    }

    override suspend fun start(source: SourceSpec): BackendResult {
        return when (source) {
            is SourceSpec.LocalSafUri -> {
                stopToneTrack()
                val player = ensureExoPlayer()
                player.setMediaItem(MediaItem.fromUri(Uri.parse(source.uriString)))
                player.prepare()
                player.play()
                BackendResult.Ok
            }
            is SourceSpec.ProceduralTestTone -> {
                exoPlayer?.pause()
                playProceduralSignal(source.kind, source.durationMs, source.gainDbfs)
            }
            is SourceSpec.SystemNativeExternalApp -> {
                // In OEM_SHARED, do not recreate or duplicate Spotify/YouTube: the OS routes the original stream (§5.1).
                exoPlayer?.pause()
                stopToneTrack()
                BackendResult.Ok
            }
            is SourceSpec.AuthorizedPlaybackCapture -> {
                BackendResult.Unsupported(
                    "No modo ${kind.displayNamePt}, o próprio sistema roteia apps externos sem precisar de captura."
                )
            }
        }
    }

    override suspend fun pause(): BackendResult {
        exoPlayer?.pause()
        stopToneTrack()
        return BackendResult.Ok
    }

    override suspend fun stop(): BackendResult {
        exoPlayer?.stop()
        stopToneTrack()
        return BackendResult.Ok
    }

    override suspend fun release() {
        stopToneTrack()
        exoPlayer?.release()
        exoPlayer = null
        scope.cancel()
    }

    fun getExoPlayerOrNull(): ExoPlayer? = exoPlayer

    override suspend fun setDelay(endpoint: EndpointId, delayUs: Long): BackendResult =
        BackendResult.Unsupported(
            "O modo ${kind.displayNamePt} envia um fluxo único espelhado pelo sistema e não expõe atraso individual por caixa."
        )

    override suspend fun setGain(endpoint: EndpointId, gainDb: Float): BackendResult =
        BackendResult.Unsupported(
            "O modo ${kind.displayNamePt} não expõe controle individual de ganho por caixa ao APK."
        )

    override suspend fun setMatrix(endpoint: EndpointId, matrix: ChannelMatrixModel): BackendResult =
        BackendResult.Unsupported(
            "Atribuição de canais por caixa exige backend isolado verificado (Gate G2)."
        )

    override suspend fun playProbe(endpoint: EndpointId, probe: ProbeSpec): BackendResult =
        BackendResult.Unsupported(
            "Sonda exclusiva por caixa indisponível em ${kind.displayNamePt} sem silenciamento físico guiado."
        )

    override suspend fun configureMotion(config: MotionConfig): BackendResult =
        BackendResult.Unsupported(
            "Motion Surround físico entre caixas exige destinos isolados (APP_FANOUT ou WIFI_RECEIVER)."
        )

    private fun ensureExoPlayer(): ExoPlayer {
        exoPlayer?.let { return it }
        return ExoPlayer.Builder(context.applicationContext).build().also { player ->
            exoPlayer = player
        }
    }

    private suspend fun playProceduralSignal(
        signalKind: TestSignalKind,
        durationMs: Int,
        gainDbfs: Float
    ): BackendResult = withContext(Dispatchers.Default) {
        stopToneTrack()
        val sampleRate = 48_000
        val pcmStereo: FloatArray = when (signalKind) {
            TestSignalKind.SAFE_CHIRP_500_6000 -> {
                val mono = RustDspNative.generateSafeLogChirp(sampleRate, 80f, 500f, 6000f, gainDbfs)
                FloatArray(mono.size * 2) { idx -> mono[idx / 2] }
            }
            TestSignalKind.PROCEDURAL_STEREO_DEMO -> {
                RustDspNative.generateProceduralStereoDemo(sampleRate, durationMs, gainDbfs)
            }
            TestSignalKind.LEFT_RIGHT_ALTERNATING -> {
                generateLeftRightAlternating(sampleRate, durationMs)
            }
            TestSignalKind.EXCLUSIVE_PROBE_A_LOW -> {
                val mono = RustDspNative.generateSafeLogChirp(sampleRate, 120f, 350f, 1200f, gainDbfs)
                FloatArray(mono.size * 2) { idx -> mono[idx / 2] }
            }
            TestSignalKind.EXCLUSIVE_PROBE_B_HIGH -> {
                val mono = RustDspNative.generateSafeLogChirp(sampleRate, 120f, 2200f, 5500f, gainDbfs)
                FloatArray(mono.size * 2) { idx -> mono[idx / 2] }
            }
        }

        val minBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(8192)

        val track = AudioTrack.Builder()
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
            .setBufferSizeInBytes(minBytes * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        if (track.state != AudioTrack.STATE_INITIALIZED) {
            track.release()
            return@withContext BackendResult.Error("Falha ao inicializar AudioTrack de teste.")
        }

        // Apply preferred single device when operating in APP_SINGLE and device id is known
        if (kind == BackendKind.APP_SINGLE) {
            val targetId = preparedGroup?.members?.firstOrNull()?.endpointId
            val dev = inspector.speakers.value.firstOrNull { it.id == targetId }
            val devInfo = inspector.findOutputAudioDeviceInfo(dev?.androidAudioDeviceId)
            if (devInfo != null) {
                track.setPreferredDevice(devInfo)
            }
        }

        toneTrack = track
        track.play()
        // Query real effective route(s) via API 31..36+ guard (§2, §3.1)
        inspector.inspectEffectiveRoutedDevices(track)

        toneJob = scope.launch(Dispatchers.IO) {
            var offset = 0
            val chunkSize = 2048
            while (isActive && offset < pcmStereo.size) {
                val count = (pcmStereo.size - offset).coerceAtMost(chunkSize)
                val written = track.write(pcmStereo, offset, count, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
            }
        }
        BackendResult.Ok
    }

    private fun stopToneTrack() {
        toneJob?.cancel()
        toneJob = null
        runCatching { toneTrack?.pause() }
        runCatching { toneTrack?.flush() }
        runCatching { toneTrack?.release() }
        toneTrack = null
    }

    private fun generateLeftRightAlternating(sampleRate: Int, durationMs: Int): FloatArray {
        val frames = ((durationMs.toLong() * sampleRate) / 1000L).toInt().coerceAtLeast(sampleRate)
        val halfCycle = sampleRate // 1 second Left, 1 second Right
        val out = FloatArray(frames * 2)
        for (f in 0 until frames) {
            val leftTurn = ((f / halfCycle) % 2) == 0
            val tone = (0.12 * sin(2.0 * PI * 523.25 * f / sampleRate)).toFloat()
            out[2 * f] = if (leftTurn) tone else 0f
            out[2 * f + 1] = if (!leftTurn) tone else 0f
        }
        return out
    }
}
