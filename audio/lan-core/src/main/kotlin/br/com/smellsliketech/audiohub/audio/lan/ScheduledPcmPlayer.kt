package br.com.smellsliketech.audiohub.audio.lan

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTimestamp
import android.media.AudioTrack
import android.os.Process
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Relógio monotônico comum ao AudioTimestamp (CLOCK_MONOTONIC), em µs. */
fun monotonicNowUs(): Long = System.nanoTime() / 1_000L

data class PlayerStats(
    val isPlaying: Boolean = false,
    val bufferedMs: Int = 0,
    val lastErrorMs: Float = 0f,
    val corrections: Int = 0,
    val sampleRate: Int = 0
)

/**
 * Toca blocos PCM no instante combinado com o emissor, aplicando o DSP da caixa.
 *
 * O instante em que o próximo quadro vai soar é estimado com [AudioTrack.getTimestamp].
 * Desvios pequenos (acima de 4 ms) são corrigidos removendo ou repetindo um único quadro por
 * bloco, o que é inaudível; desvios grandes (acima de 25 ms) descartam áudio atrasado ou
 * inserem silêncio. O atraso da caixa ([EndpointSettings.delayMs]) desloca o alvo.
 */
class ScheduledPcmPlayer(
    private val label: String,
    /** Diferença emissor − este aparelho, em µs; null enquanto o relógio não foi sincronizado. */
    private val senderMinusLocalUs: () -> Long?
) {
    private class Chunk(val audio: LanMessage.Audio, val playAtSenderUs: Long)

    @Volatile
    var settings: EndpointSettings = EndpointSettings()

    private val lock = Object()
    private val queue = ArrayDeque<Chunk>()
    private var flushRequested = false

    @Volatile
    private var running = false
    private var thread: Thread? = null

    private val _stats = MutableStateFlow(PlayerStats())
    val stats: StateFlow<PlayerStats> = _stats.asStateFlow()

    // Estado exclusivo da thread de áudio
    private var track: AudioTrack? = null
    private var trackSampleRate = 0
    private var trackStreamId = Int.MIN_VALUE
    private var framesWritten = 0L
    private var dsp: EndpointDsp? = null
    private var corrections = 0
    private var lastErrorUs = 0L
    private var idleSinceUs = 0L
    private val timestamp by lazy { AudioTimestamp() }
    private val work = ShortArray((LanWire.FRAMES_PER_PACKET + 4) * 2)
    private val silence = ShortArray(SILENCE_CHUNK_FRAMES * 2)

    fun start() {
        if (running) return
        running = true
        thread = Thread({ loop() }, "slt-player-$label").also { it.start() }
    }

    fun release() {
        running = false
        synchronized(lock) {
            queue.clear()
            lock.notifyAll()
        }
        thread?.let { runCatching { it.join(1_000) } }
        thread = null
        _stats.value = PlayerStats()
    }

    fun enqueue(audio: LanMessage.Audio, playAtSenderUs: Long) {
        synchronized(lock) {
            val chunk = Chunk(audio, playAtSenderUs)
            val last = queue.lastOrNull()
            if (last == null || last.audio.streamId != audio.streamId || last.audio.startFrame < audio.startFrame) {
                queue.addLast(chunk)
            } else {
                // Pacote fora de ordem: insere na posição certa e ignora duplicados.
                val idx = queue.indexOfFirst { it.audio.streamId == audio.streamId && it.audio.startFrame >= audio.startFrame }
                if (idx >= 0 && queue[idx].audio.startFrame == audio.startFrame) return
                if (idx >= 0) queue.add(idx, chunk) else queue.addLast(chunk)
            }
            while (queue.size > MAX_QUEUED_CHUNKS) queue.removeFirst()
            lock.notifyAll()
        }
    }

    /** Descarta tudo o que está na fila e silencia imediatamente. */
    fun flush() {
        synchronized(lock) {
            queue.clear()
            flushRequested = true
            lock.notifyAll()
        }
    }

    private fun loop() {
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO) }
        try {
            while (running) {
                val doFlush: Boolean
                val chunk: Chunk?
                synchronized(lock) {
                    doFlush = flushRequested
                    flushRequested = false
                    chunk = queue.firstOrNull()
                    if (chunk == null && !doFlush) {
                        lock.wait(IDLE_WAIT_MS)
                    }
                }
                if (doFlush) releaseTrack()
                if (chunk == null) {
                    onIdle()
                    continue
                }
                idleSinceUs = 0L
                val offset = senderMinusLocalUs()
                if (offset == null) {
                    Thread.sleep(10)
                    continue
                }
                playChunk(chunk, offset)
            }
        } catch (_: InterruptedException) {
            // encerrando
        } finally {
            releaseTrack()
        }
    }

    private fun onIdle() {
        val now = monotonicNowUs()
        if (idleSinceUs == 0L) idleSinceUs = now
        // Sem dados por um tempo: o AudioTrack entrou em underrun e os timestamps ficaram velhos.
        if (track != null && now - idleSinceUs > IDLE_RELEASE_US) releaseTrack()
        publishStats(0)
    }

    private fun playChunk(chunk: Chunk, offsetUs: Long) {
        val audio = chunk.audio
        val current = settings
        if (track == null || trackSampleRate != audio.sampleRate || trackStreamId != audio.streamId) {
            releaseTrack()
            if (!createTrack(audio.sampleRate)) {
                removeHead(chunk)
                return
            }
            trackStreamId = audio.streamId
        }
        val t = track ?: return
        val dspNow = dsp ?: EndpointDsp(audio.sampleRate).also { dsp = it }
        dspNow.update(current)

        val sr = audio.sampleRate
        val targetUs = chunk.playAtSenderUs - offsetUs + current.delayMs * 1_000L
        val nowUs = monotonicNowUs()
        if (targetUs < nowUs - STALE_US) {
            removeHead(chunk)
            return
        }
        val predictedUs = predictNextFramePlayUs(t, nowUs, sr)
        val errorUs = predictedUs - targetUs // > 0: atrasado, < 0: adiantado
        lastErrorUs = errorUs

        val frames = audio.frames
        when {
            errorUs > HARD_TOLERANCE_US -> {
                val drop = (errorUs * sr / 1_000_000L).toInt()
                corrections++
                if (drop >= frames) {
                    removeHead(chunk)
                } else {
                    writeProcessed(t, dspNow, audio.pcm, drop, frames - drop, duplicateFirst = false)
                    removeHead(chunk)
                }
            }
            errorUs < -HARD_TOLERANCE_US -> {
                val gapFrames = ((-errorUs) * sr / 1_000_000L).toInt().coerceAtMost(SILENCE_CHUNK_FRAMES)
                if (gapFrames > 0) {
                    val written = t.write(silence, 0, gapFrames * 2, AudioTrack.WRITE_BLOCKING)
                    if (written > 0) framesWritten += written / 2
                }
                // não remove: o bloco é reavaliado depois do silêncio
            }
            errorUs > SOFT_TOLERANCE_US -> {
                writeProcessed(t, dspNow, audio.pcm, 1, frames - 1, duplicateFirst = false)
                removeHead(chunk)
            }
            errorUs < -SOFT_TOLERANCE_US -> {
                writeProcessed(t, dspNow, audio.pcm, 0, frames, duplicateFirst = true)
                removeHead(chunk)
            }
            else -> {
                writeProcessed(t, dspNow, audio.pcm, 0, frames, duplicateFirst = false)
                removeHead(chunk)
            }
        }
        val bufferedMs = synchronized(lock) {
            val last = queue.lastOrNull()
            if (last == null) 0 else ((last.playAtSenderUs - offsetUs - nowUs) / 1_000L).toInt().coerceAtLeast(0)
        }
        publishStats(bufferedMs)
    }

    private fun writeProcessed(
        t: AudioTrack,
        engine: EndpointDsp,
        pcm: ShortArray,
        startFrame: Int,
        count: Int,
        duplicateFirst: Boolean
    ) {
        if (count <= 0) return
        var outFrames = 0
        if (duplicateFirst) {
            work[0] = pcm[startFrame * 2]
            work[1] = pcm[startFrame * 2 + 1]
            outFrames = 1
        }
        System.arraycopy(pcm, startFrame * 2, work, outFrames * 2, count * 2)
        outFrames += count
        engine.process(work, work, outFrames)
        val written = t.write(work, 0, outFrames * 2, AudioTrack.WRITE_BLOCKING)
        if (written > 0) framesWritten += written / 2
    }

    private fun predictNextFramePlayUs(t: AudioTrack, nowUs: Long, sr: Int): Long {
        val ok = runCatching { t.getTimestamp(timestamp) }.getOrDefault(false)
        if (ok && timestamp.framePosition > 0) {
            val tsUs = timestamp.nanoTime / 1_000L
            if (nowUs - tsUs < TIMESTAMP_MAX_AGE_US) {
                return tsUs + (framesWritten - timestamp.framePosition) * 1_000_000L / sr
            }
        }
        val head = t.playbackHeadPosition.toLong() and 0xFFFFFFFFL
        val pending = (framesWritten - head).coerceAtLeast(0L)
        return nowUs + pending * 1_000_000L / sr
    }

    private fun createTrack(sampleRate: Int): Boolean {
        val minBuf = AudioTrack.getMinBufferSize(sampleRate, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return false
        val created = runCatching {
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
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build()
                )
                .setBufferSizeInBytes(maxOf(minBuf * 3, sampleRate / 10 * 4))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
        }.getOrNull() ?: return false
        if (created.state != AudioTrack.STATE_INITIALIZED) {
            created.release()
            return false
        }
        created.play()
        track = created
        trackSampleRate = sampleRate
        framesWritten = 0L
        dsp = EndpointDsp(sampleRate)
        return true
    }

    private fun releaseTrack() {
        track?.let { t ->
            runCatching { t.pause() }
            runCatching { t.flush() }
            runCatching { t.release() }
        }
        track = null
        trackSampleRate = 0
        trackStreamId = Int.MIN_VALUE
        framesWritten = 0L
    }

    private fun removeHead(chunk: Chunk) {
        synchronized(lock) {
            if (queue.firstOrNull() === chunk) queue.removeFirst()
        }
    }

    private fun publishStats(bufferedMs: Int) {
        val next = PlayerStats(
            isPlaying = track != null,
            bufferedMs = bufferedMs,
            lastErrorMs = lastErrorUs / 1000f,
            corrections = corrections,
            sampleRate = trackSampleRate
        )
        val prev = _stats.value
        if (prev.isPlaying != next.isPlaying || prev.corrections != next.corrections ||
            kotlin.math.abs(prev.bufferedMs - next.bufferedMs) >= 50 ||
            kotlin.math.abs(prev.lastErrorMs - next.lastErrorMs) >= 2f
        ) {
            _stats.value = next
        }
    }

    companion object {
        private const val MAX_QUEUED_CHUNKS = 2_400
        private const val IDLE_WAIT_MS = 20L
        private const val IDLE_RELEASE_US = 200_000L
        private const val STALE_US = 1_500_000L
        private const val HARD_TOLERANCE_US = 25_000L
        private const val SOFT_TOLERANCE_US = 4_000L
        private const val TIMESTAMP_MAX_AGE_US = 1_000_000L
        private const val SILENCE_CHUNK_FRAMES = 1_920
    }
}
