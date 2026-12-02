package br.com.smellsliketech.audiohub.audio.lan

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import java.io.Closeable
import java.nio.ByteOrder

/**
 * Decodifica um arquivo de áudio local (MP3, AAC/M4A, FLAC, OGG, WAV…) para PCM 16 bits estéreo,
 * na taxa original do arquivo, entregando blocos de [LanWire.FRAMES_PER_PACKET] quadros.
 */
class PcmFileDecoder(context: Context, uri: Uri) : Closeable {
    private val extractor = MediaExtractor()
    private val codec: MediaCodec
    val sampleRate: Int
    val durationUs: Long
    private var channels: Int
    private var floatOutput = false
    private var inputDone = false
    private var outputDone = false
    private val pending = ShortArrayQueue()
    private val info = MediaCodec.BufferInfo()

    init {
        extractor.setDataSource(context, uri, null)
        var trackIndex = -1
        var format: MediaFormat? = null
        for (i in 0 until extractor.trackCount) {
            val f = extractor.getTrackFormat(i)
            if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) {
                trackIndex = i
                format = f
                break
            }
        }
        require(trackIndex >= 0 && format != null) { "O arquivo não tem faixa de áudio." }
        extractor.selectTrack(trackIndex)
        sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
        channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
        durationUs = if (format.containsKey(MediaFormat.KEY_DURATION)) format.getLong(MediaFormat.KEY_DURATION) else 0L
        val mime = format.getString(MediaFormat.KEY_MIME)!!
        codec = MediaCodec.createDecoderByType(mime)
        codec.configure(format, null, null, 0)
        codec.start()
    }

    /** Reposiciona a leitura (aproximado ao quadro-chave anterior, exato em MP3/AAC/FLAC na prática). */
    fun seekTo(positionUs: Long) {
        extractor.seekTo(positionUs.coerceAtLeast(0L), MediaExtractor.SEEK_TO_CLOSEST_SYNC)
        codec.flush()
        pending.clear()
        inputDone = false
        outputDone = false
    }

    /** Próximo bloco estéreo intercalado, ou null no fim do arquivo. */
    fun readChunk(): ShortArray? {
        val needed = LanWire.FRAMES_PER_PACKET * 2
        while (pending.size < needed && !outputDone) {
            pump()
        }
        if (pending.size == 0) return null
        val count = minOf(needed, pending.size - pending.size % 2)
        if (count <= 0) return null
        return pending.take(count)
    }

    private fun pump() {
        if (!inputDone) {
            val inIndex = codec.dequeueInputBuffer(10_000)
            if (inIndex >= 0) {
                val buffer = codec.getInputBuffer(inIndex)!!
                val size = extractor.readSampleData(buffer, 0)
                if (size < 0) {
                    codec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    inputDone = true
                } else {
                    codec.queueInputBuffer(inIndex, 0, size, extractor.sampleTime, 0)
                    extractor.advance()
                }
            }
        }
        val outIndex = codec.dequeueOutputBuffer(info, 10_000)
        when {
            outIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                val f = codec.outputFormat
                channels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                floatOutput = f.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            }
            outIndex >= 0 -> {
                val out = codec.getOutputBuffer(outIndex)
                if (out != null && info.size > 0) {
                    out.position(info.offset)
                    out.limit(info.offset + info.size)
                    appendAsStereo(out.order(ByteOrder.nativeOrder()))
                }
                codec.releaseOutputBuffer(outIndex, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
            }
        }
    }

    private fun appendAsStereo(buffer: java.nio.ByteBuffer) {
        val ch = channels.coerceAtLeast(1)
        if (floatOutput) {
            val fb = buffer.asFloatBuffer()
            val frames = fb.remaining() / ch
            for (f in 0 until frames) {
                val l = fb.get(f * ch)
                val r = if (ch > 1) fb.get(f * ch + 1) else l
                pending.add(floatToPcm(l))
                pending.add(floatToPcm(r))
            }
        } else {
            val sb = buffer.asShortBuffer()
            val frames = sb.remaining() / ch
            for (f in 0 until frames) {
                val l = sb.get(f * ch)
                val r = if (ch > 1) sb.get(f * ch + 1) else l
                pending.add(l)
                pending.add(r)
            }
        }
    }

    private fun floatToPcm(x: Float): Short = (x.coerceIn(-1f, 1f) * 32767f).toInt().toShort()

    override fun close() {
        runCatching { codec.stop() }
        runCatching { codec.release() }
        runCatching { extractor.release() }
    }
}

/** Fila simples de amostras sem caixas (boxing). */
internal class ShortArrayQueue {
    private var data = ShortArray(16_384)
    private var head = 0
    private var tail = 0
    val size: Int get() = tail - head

    fun add(value: Short) {
        if (tail == data.size) {
            val live = size
            if (head > 0 && live < data.size / 2) {
                System.arraycopy(data, head, data, 0, live)
            } else {
                data = data.copyOf(data.size * 2).also { System.arraycopy(data, head, it, 0, live) }
            }
            head = 0
            tail = live
        }
        data[tail++] = value
    }

    fun clear() {
        head = 0
        tail = 0
    }

    fun take(count: Int): ShortArray {
        val out = data.copyOfRange(head, head + count)
        head += count
        if (head == tail) {
            head = 0
            tail = 0
        }
        return out
    }
}
