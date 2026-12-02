package br.com.smellsliketech.audiohub.audio.lan

import br.com.smellsliketech.audiohub.audio.backend.network.LanSessionCipher
import br.com.smellsliketech.audiohub.audio.backend.network.NtpClockSample
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlin.math.sqrt

class LanCoreTest {

    @Test
    fun `audio, config, ping, pong and stop survive the wire format`() {
        val pcm = ShortArray(LanWire.FRAMES_PER_PACKET * 2) { (it * 37 - 4000).toShort() }
        val audio = LanWire.decode(LanWire.encode(LanMessage.Audio(7, 44_100, 123_456L, pcm))) as LanMessage.Audio
        assertEquals(7, audio.streamId)
        assertEquals(44_100, audio.sampleRate)
        assertEquals(123_456L, audio.startFrame)
        assertArrayEquals(pcm, audio.pcm)

        val settings = EndpointSettings(55, false, 6f, -3f, 2.5f, ChannelMode.RIGHT, 180)
        val config = LanWire.decode(LanWire.encode(LanMessage.Config(settings, "Caixa da sala"))) as LanMessage.Config
        assertEquals(settings, config.settings)
        assertEquals("Caixa da sala", config.label)

        assertEquals(LanMessage.Ping(99L, "Moto G"), LanWire.decode(LanWire.encode(LanMessage.Ping(99L, "Moto G"))))
        assertEquals(LanMessage.Pong(1L, 2L, 3L), LanWire.decode(LanWire.encode(LanMessage.Pong(1L, 2L, 3L))))
        assertEquals(LanMessage.Stop(4), LanWire.decode(LanWire.encode(LanMessage.Stop(4))))
    }

    @Test
    fun `wire packet stays under a single Wi-Fi datagram`() {
        val pcm = ShortArray(LanWire.FRAMES_PER_PACKET * 2)
        val payload = LanWire.encode(LanMessage.Audio(1, 48_000, 0L, pcm))
        val sealed = LanSessionCipher("123456", LanWire.SESSION_ID, LanSessionCipher.DIRECTION_SENDER_TO_RECEIVER)
            .sealFrame(1L, 0L, payload)
        assertTrue("datagram ${sealed.size} bytes", sealed.size < 1_400)
    }

    @Test
    fun `malformed and truncated payloads are rejected`() {
        assertNull(LanWire.decode(ByteArray(0)))
        assertNull(LanWire.decode(byteArrayOf(99)))
        val audio = LanWire.encode(LanMessage.Audio(1, 48_000, 0L, ShortArray(8)))
        assertNull(LanWire.decode(audio.copyOf(audio.size - 1)))
    }

    @Test
    fun `each direction uses its own nonce space`() {
        val code = "654321"
        val s2r = LanSessionCipher(code, LanWire.SESSION_ID, LanSessionCipher.DIRECTION_SENDER_TO_RECEIVER)
        val r2s = LanSessionCipher(code, LanWire.SESSION_ID, LanSessionCipher.DIRECTION_RECEIVER_TO_SENDER)
        val payload = byteArrayOf(1, 2, 3)
        val a = s2r.sealFrame(10L, 0L, payload)
        val b = r2s.sealFrame(10L, 0L, payload)
        assertTrue(!a.contentEquals(b))
        // Um pacote do emissor não pode ser aceito como se viesse do receptor
        assertNull(LanSessionCipher(code, LanWire.SESSION_ID, LanSessionCipher.DIRECTION_RECEIVER_TO_SENDER).openFrameAndCheckReplay(a))
        assertNotNull(LanSessionCipher(code, LanWire.SESSION_ID, LanSessionCipher.DIRECTION_SENDER_TO_RECEIVER).openFrameAndCheckReplay(a))
    }

    @Test
    fun `clock estimator prefers low round-trip samples`() {
        val est = ClockOffsetEstimator()
        assertNull(est.offsetUs())
        // offset real = +5000 us; amostras congestionadas trazem erro grande
        repeat(6) { est.add(NtpClockSample(rttUs = 2_000L, clockOffsetUs = 5_000L + it)) }
        repeat(18) { est.add(NtpClockSample(rttUs = 80_000L, clockOffsetUs = 40_000L)) }
        val offset = est.offsetUs()!!
        assertTrue("offset=$offset", abs(offset - 5_000L) < 10)
        est.add(NtpClockSample(rttUs = 900_000L, clockOffsetUs = -1L)) // descartada
        assertEquals(2_000L, est.bestRttUs())
    }

    @Test
    fun `channel modes route left and right as requested`() {
        val input = shortArrayOf(1000, -2000, 3000, 5000)
        fun run(mode: ChannelMode): ShortArray {
            val dsp = EndpointDsp(48_000)
            dsp.update(EndpointSettings(volumePercent = 100, channelMode = mode))
            val warm = ShortArray(4)
            dsp.process(input, warm, 2) // primeira chamada faz a rampa a partir do silêncio
            val out = ShortArray(4)
            dsp.process(input, out, 2)
            return out
        }
        assertArrayEquals(input, run(ChannelMode.STEREO))
        assertArrayEquals(shortArrayOf(1000, 1000, 3000, 3000), run(ChannelMode.LEFT))
        assertArrayEquals(shortArrayOf(-2000, -2000, 5000, 5000), run(ChannelMode.RIGHT))
        assertArrayEquals(shortArrayOf(-500, -500, 4000, 4000), run(ChannelMode.MONO))
    }

    @Test
    fun `mute and volume scale the output`() {
        val input = ShortArray(200) { 10_000 }
        val dsp = EndpointDsp(48_000)
        dsp.update(EndpointSettings(volumePercent = 50))
        val out = ShortArray(200)
        dsp.process(input, out, 100)
        dsp.process(input, out, 100)
        assertEquals(2_500.0, out[198].toDouble(), 2.0)
        dsp.update(EndpointSettings(volumePercent = 50, muted = true))
        dsp.process(input, out, 100)
        dsp.process(input, out, 100)
        assertEquals(0, out[198].toInt())
    }

    @Test
    fun `bass boost raises low frequencies more than treble`() {
        fun rms(freq: Double, settings: EndpointSettings): Double {
            val sr = 48_000
            val dsp = EndpointDsp(sr)
            dsp.update(settings)
            val frames = 9_600
            val input = ShortArray(frames * 2) { i ->
                val v = sin(2 * PI * freq * (i / 2) / sr) * 8_000
                v.toInt().toShort()
            }
            val out = ShortArray(frames * 2)
            dsp.process(input, out, frames)
            var acc = 0.0
            for (i in frames until frames * 2) acc += out[i].toDouble() * out[i]
            return sqrt(acc / frames)
        }
        val flatLow = rms(60.0, EndpointSettings(volumePercent = 100))
        val boostLow = rms(60.0, EndpointSettings(volumePercent = 100, bassDb = 9f))
        val flatHigh = rms(10_000.0, EndpointSettings(volumePercent = 100))
        val boostHigh = rms(10_000.0, EndpointSettings(volumePercent = 100, bassDb = 9f))
        assertTrue("grave: $flatLow -> $boostLow", boostLow > flatLow * 1.4)
        assertTrue("agudo: $flatHigh -> $boostHigh", boostHigh < flatHigh * 1.05)
    }

    @Test
    fun `play time follows the frame index`() {
        assertEquals(1_000_000L, LanWire.playAtUs(0L, 48_000L, 48_000))
        assertEquals(500_000L + 10_000L, LanWire.playAtUs(500_000L, 441L, 44_100))
    }
}
