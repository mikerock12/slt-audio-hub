package br.com.smellsliketech.audiohub.multi

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import br.com.smellsliketech.audiohub.audio.lan.LanMessage
import br.com.smellsliketech.audiohub.audio.lan.LanWire

class ExternalAudioCapture(
    context: Context,
    private val onPcm: (ShortArray) -> Unit,
    private val onStopped: (String) -> Unit
) {
    private val appContext = context.applicationContext

    @Volatile
    private var running = false
    private var record: AudioRecord? = null
    private var projection: MediaProjection? = null
    private var readThread: Thread? = null

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            stop()
            onStopped("A permissão de captura foi encerrada. Toque em Usar áudio de outros apps para autorizar novamente.")
        }
    }

    @SuppressLint("MissingPermission")
    fun start(resultCode: Int, data: Intent) {
        stop()
        var newRecord: AudioRecord? = null
        var newProjection: MediaProjection? = null
        try {
            val manager = appContext.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            newProjection = manager.getMediaProjection(resultCode, data)
                ?: throw IllegalStateException("o Android não concedeu a captura")
            val captureConfig = AudioPlaybackCaptureConfiguration.Builder(newProjection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .build()
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val minBuffer = AudioRecord.getMinBufferSize(
                SAMPLE_RATE,
                AudioFormat.CHANNEL_IN_STEREO,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBuffer <= 0) throw IllegalStateException("formato de captura não suportado")
            newRecord = AudioRecord.Builder()
                .setAudioPlaybackCaptureConfig(captureConfig)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(minBuffer * 2, SAMPLE_RATE / 5 * 4))
                .build()
            if (newRecord.state != AudioRecord.STATE_INITIALIZED) {
                throw IllegalStateException("não foi possível inicializar a captura; o app de origem pode bloquear este recurso")
            }
            newProjection.registerCallback(projectionCallback, null)
            newRecord.startRecording()
            if (newRecord.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                throw IllegalStateException("o Android não iniciou a captura")
            }
            projection = newProjection
            record = newRecord
            running = true
            readThread = Thread({ readLoop(newRecord) }, "slt-external-audio-capture").apply {
                isDaemon = true
                start()
            }
        } catch (error: Exception) {
            runCatching { newRecord?.stop() }
            runCatching { newRecord?.release() }
            runCatching { newProjection?.stop() }
            record = null
            projection = null
            running = false
            throw error
        }
    }

    fun stop() {
        running = false
        runCatching { record?.stop() }
        runCatching { record?.release() }
        record = null
        val currentProjection = projection
        projection = null
        runCatching { currentProjection?.unregisterCallback(projectionCallback) }
        runCatching { currentProjection?.stop() }
        if (Thread.currentThread() != readThread) runCatching { readThread?.join(1_000) }
        readThread = null
    }

    private fun readLoop(activeRecord: AudioRecord) {
        val buffer = ShortArray(LanWire.FRAMES_PER_PACKET * 8)
        while (running) {
            val count = try {
                activeRecord.read(buffer, 0, buffer.size)
            } catch (_: Exception) {
                break
            }
            if (count > 1) {
                onPcm(buffer.copyOf(count - count % 2))
            } else if (count < 0 && count != AudioRecord.ERROR_INVALID_OPERATION) {
                break
            }
        }
        if (running) {
            running = false
            onStopped("A captura parou. Confira se o app de origem permite compartilhar o áudio e tente novamente.")
        }
    }

    companion object {
        const val SAMPLE_RATE = 48_000
    }
}

internal class CaptureAudioTimeline(
    private val streamId: Int,
    private val sampleRate: Int,
    private val startUs: Long
) {
    private var nextFrame = 0L

    fun next(pcm: ShortArray): List<Pair<LanMessage.Audio, Long>> {
        require(pcm.size % 2 == 0)
        val packets = mutableListOf<Pair<LanMessage.Audio, Long>>()
        var offset = 0
        while (offset < pcm.size) {
            val samples = minOf(LanWire.FRAMES_PER_PACKET * 2, pcm.size - offset)
            val audio = LanMessage.Audio(
                streamId,
                sampleRate,
                nextFrame,
                pcm.copyOfRange(offset, offset + samples)
            )
            packets += audio to LanWire.playAtUs(startUs, nextFrame, sampleRate)
            nextFrame += audio.frames
            offset += samples
        }
        return packets
    }
}
