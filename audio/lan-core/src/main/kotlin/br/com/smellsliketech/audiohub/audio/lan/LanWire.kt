package br.com.smellsliketech.audiohub.audio.lan

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Como uma caixa reproduz os dois canais da música.
 * Caixas Bluetooth portáteis costumam ser um único ponto de som; por isso L e R tocam
 * o canal escolhido nos dois alto-falantes internos.
 */
enum class ChannelMode(val code: Int, val labelPt: String, val shortPt: String) {
    STEREO(0, "Estéreo completo", "Estéreo"),
    LEFT(1, "Somente canal esquerdo", "L"),
    RIGHT(2, "Somente canal direito", "R"),
    MONO(3, "Mono (L + R somados)", "Mono");

    companion object {
        fun fromCode(code: Int): ChannelMode = entries.firstOrNull { it.code == code } ?: STEREO
    }
}

/** Ajustes independentes de uma caixa. Aplicados no aparelho que toca aquela caixa. */
data class EndpointSettings(
    val volumePercent: Int = 80,
    val muted: Boolean = false,
    val bassDb: Float = 0f,
    val midDb: Float = 0f,
    val trebleDb: Float = 0f,
    val channelMode: ChannelMode = ChannelMode.STEREO,
    val delayMs: Int = 0
) {
    fun normalized(): EndpointSettings = copy(
        volumePercent = volumePercent.coerceIn(0, MAX_VOLUME_PERCENT),
        bassDb = bassDb.coerceIn(-MAX_EQ_DB, MAX_EQ_DB),
        midDb = midDb.coerceIn(-MAX_EQ_DB, MAX_EQ_DB),
        trebleDb = trebleDb.coerceIn(-MAX_EQ_DB, MAX_EQ_DB),
        delayMs = delayMs.coerceIn(0, MAX_DELAY_MS)
    )

    /** Curva perceptiva: 100% = ganho unitário; 0% = silêncio. */
    fun linearGain(): Float {
        if (muted) return 0f
        val p = volumePercent.coerceIn(0, MAX_VOLUME_PERCENT) / 100f
        return p * p
    }

    companion object {
        const val MAX_VOLUME_PERCENT = 100
        const val MAX_EQ_DB = 12f
        const val MAX_DELAY_MS = 1000
    }
}

/** Mensagens trocadas entre o SLT Audio Hub (emissor) e cada SLT Receiver. */
sealed interface LanMessage {
    /** Bloco PCM 16 bits estéreo intercalado. [startFrame] conta quadros desde o início do fluxo [streamId]. */
    class Audio(
        val streamId: Int,
        val sampleRate: Int,
        val startFrame: Long,
        val pcm: ShortArray
    ) : LanMessage {
        val frames: Int get() = pcm.size / 2
    }

    data class Config(val settings: EndpointSettings, val label: String) : LanMessage

    /** Pedido de relógio do receptor. [t1Us] no relógio do receptor. */
    data class Ping(val t1Us: Long, val receiverName: String) : LanMessage

    /** Resposta do emissor: [t2Us] recepção e [t3Us] envio, no relógio do emissor. */
    data class Pong(val t1Us: Long, val t2Us: Long, val t3Us: Long) : LanMessage

    /** Interrompe e descarta o que estiver no buffer do fluxo [streamId]. */
    data class Stop(val streamId: Int) : LanMessage
}

object LanWire {
    const val RECEIVER_PORT = 49320
    const val SERVICE_TYPE = "_sltaudio._udp."
    const val SESSION_ID = "slt-lan-v3"
    const val FRAMES_PER_PACKET = 240

    private const val TYPE_AUDIO: Byte = 1
    private const val TYPE_CONFIG: Byte = 2
    private const val TYPE_PING: Byte = 3
    private const val TYPE_PONG: Byte = 4
    private const val TYPE_STOP: Byte = 5
    private const val MAX_TEXT_BYTES = 64

    fun encode(message: LanMessage): ByteArray = when (message) {
        is LanMessage.Audio -> {
            val buf = ByteBuffer.allocate(1 + 4 + 4 + 8 + 2 + message.pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            buf.put(TYPE_AUDIO)
            buf.putInt(message.streamId)
            buf.putInt(message.sampleRate)
            buf.putLong(message.startFrame)
            buf.putShort(message.frames.toShort())
            for (s in message.pcm) buf.putShort(s)
            buf.array()
        }
        is LanMessage.Config -> {
            val label = truncatedUtf8(message.label)
            val s = message.settings.normalized()
            val buf = ByteBuffer.allocate(1 + 2 + 1 + 4 * 3 + 1 + 2 + 1 + label.size).order(ByteOrder.LITTLE_ENDIAN)
            buf.put(TYPE_CONFIG)
            buf.putShort(s.volumePercent.toShort())
            buf.put(if (s.muted) 1 else 0)
            buf.putFloat(s.bassDb)
            buf.putFloat(s.midDb)
            buf.putFloat(s.trebleDb)
            buf.put(s.channelMode.code.toByte())
            buf.putShort(s.delayMs.toShort())
            buf.put(label.size.toByte())
            buf.put(label)
            buf.array()
        }
        is LanMessage.Ping -> {
            val name = truncatedUtf8(message.receiverName)
            val buf = ByteBuffer.allocate(1 + 8 + 1 + name.size).order(ByteOrder.LITTLE_ENDIAN)
            buf.put(TYPE_PING)
            buf.putLong(message.t1Us)
            buf.put(name.size.toByte())
            buf.put(name)
            buf.array()
        }
        is LanMessage.Pong -> ByteBuffer.allocate(1 + 24).order(ByteOrder.LITTLE_ENDIAN)
            .put(TYPE_PONG).putLong(message.t1Us).putLong(message.t2Us).putLong(message.t3Us).array()
        is LanMessage.Stop -> ByteBuffer.allocate(1 + 4).order(ByteOrder.LITTLE_ENDIAN)
            .put(TYPE_STOP).putInt(message.streamId).array()
    }

    fun decode(bytes: ByteArray): LanMessage? = runCatching {
        if (bytes.isEmpty()) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        when (buf.get()) {
            TYPE_AUDIO -> {
                val streamId = buf.int
                val sampleRate = buf.int
                val startFrame = buf.long
                val frames = buf.short.toInt() and 0xFFFF
                if (sampleRate !in 8_000..192_000 || frames <= 0 || buf.remaining() != frames * 4 || startFrame < 0) {
                    return null
                }
                val pcm = ShortArray(frames * 2)
                for (i in pcm.indices) pcm[i] = buf.short
                LanMessage.Audio(streamId, sampleRate, startFrame, pcm)
            }
            TYPE_CONFIG -> {
                val volume = buf.short.toInt()
                val muted = buf.get().toInt() != 0
                val bass = buf.float
                val mid = buf.float
                val treble = buf.float
                val mode = ChannelMode.fromCode(buf.get().toInt())
                val delay = buf.short.toInt()
                val label = readText(buf) ?: return null
                if (bass.isNaN() || mid.isNaN() || treble.isNaN()) return null
                LanMessage.Config(
                    EndpointSettings(volume, muted, bass, mid, treble, mode, delay).normalized(),
                    label
                )
            }
            TYPE_PING -> {
                val t1 = buf.long
                val name = readText(buf) ?: return null
                LanMessage.Ping(t1, name)
            }
            TYPE_PONG -> LanMessage.Pong(buf.long, buf.long, buf.long)
            TYPE_STOP -> LanMessage.Stop(buf.int)
            else -> null
        }
    }.getOrNull()

    /** Instante (relógio do emissor) em que o quadro [frame] do fluxo iniciado em [streamStartUs] deve soar. */
    fun playAtUs(streamStartUs: Long, frame: Long, sampleRate: Int): Long =
        streamStartUs + frame * 1_000_000L / sampleRate

    private fun truncatedUtf8(text: String): ByteArray {
        var bytes = text.toByteArray(Charsets.UTF_8)
        var cut = text
        while (bytes.size > MAX_TEXT_BYTES && cut.isNotEmpty()) {
            cut = cut.dropLast(1)
            bytes = cut.toByteArray(Charsets.UTF_8)
        }
        return bytes
    }

    private fun readText(buf: ByteBuffer): String? {
        val len = buf.get().toInt() and 0xFF
        if (len > MAX_TEXT_BYTES || buf.remaining() != len) return null
        val arr = ByteArray(len)
        buf.get(arr)
        return String(arr, Charsets.UTF_8)
    }
}
