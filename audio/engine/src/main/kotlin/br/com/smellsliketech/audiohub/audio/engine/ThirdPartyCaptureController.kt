package br.com.smellsliketech.audiohub.audio.engine

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import br.com.smellsliketech.audiohub.core.model.BackendResult
import br.com.smellsliketech.audiohub.core.model.CapabilityKey
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot

/**
 * Manages optional authorized third-party audio capture via `AudioPlaybackCaptureConfiguration` + `MediaProjection` (§5.3, ADR 0002).
 * - Never required for `OEM_SHARED` native dual audio.
 * - Never circumvents DRM or `ALLOW_CAPTURE_BY_NONE`.
 * - Refuses activation if source isolation is unverified (preventing echo/double playback).
 * - Discards transient RAM buffers immediately on stop/revocation.
 */
class ThirdPartyCaptureController {

    private var activeRecord: AudioRecord? = null
    private var activeProjection: MediaProjection? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stopAndRevokeImmediately()
        }
    }

    @SuppressLint("MissingPermission")
    fun startAuthorizedCapture(
        mediaProjection: MediaProjection,
        hasRecordAudioPermission: Boolean,
        capabilities: CapabilitySnapshot,
        sampleRateHz: Int = 48_000
    ): BackendResult {
        if (!hasRecordAudioPermission) {
            return BackendResult.PermissionDenied(listOf(android.Manifest.permission.RECORD_AUDIO))
        }
        if (!capabilities.stateOf(CapabilityKey.SOURCE_ISOLATION).isConfirmedOperational) {
            return BackendResult.Unsupported(
                "Isolamento da fonte original nao comprovado: ativar DSP sob captura causaria duplicacao/eco. Use Compartilhamento Nativo (OEM) para Spotify/YouTube."
            )
        }

        return runCatching {
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(mediaProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()

            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                .setSampleRate(sampleRateHz)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()

            val minBuf = AudioRecord.getMinBufferSize(
                sampleRateHz,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_FLOAT
            ).coerceAtLeast(4096)

            val record = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setAudioFormat(format)
                .setBufferSizeInBytes(minBuf * 2)
                .build()

            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                return BackendResult.Error("Falha ao inicializar AudioPlaybackCapture (verifique politica do app de origem).")
            }

            mediaProjection.registerCallback(projectionCallback, null)
            record.startRecording()
            activeProjection = mediaProjection
            activeRecord = record
            BackendResult.Ok
        }.getOrElse { err ->
            stopAndRevokeImmediately()
            BackendResult.Error("Captura autorizada indisponivel: ${err.message ?: "bloqueada pela politica do sistema"}")
        }
    }

    fun stopAndRevokeImmediately() {
        runCatching {
            activeRecord?.stop()
        }
        runCatching {
            activeRecord?.release()
        }
        activeRecord = null
        runCatching {
            activeProjection?.unregisterCallback(projectionCallback)
            activeProjection?.stop()
        }
        activeProjection = null
    }
}
