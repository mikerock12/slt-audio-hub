package br.com.smellsliketech.audiohub.audio.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

class AcousticPulseTest {

    /** Simula a gravação: a caixa toca a sequência com [latencyFrames] de atraso, [gain] de volume e ruído. */
    private fun simulateCapture(train: AcousticPulse.PulseTrain, latencyFrames: Int, gain: Float, noise: Float, seed: Long = 7): FloatArray {
        val out = FloatArray(train.frames + latencyFrames + 4_800)
        val rnd = Random(seed)
        for (i in out.indices) out[i] = (rnd.nextGaussian() * noise).toFloat()
        for (f in 0 until train.frames) {
            out[f + latencyFrames] += train.pcm[f * 2] / 32_768f * gain
            // Eco da sala, 7 ms depois e mais fraco.
            val echo = f + latencyFrames + 336
            if (echo < out.size) out[echo] += train.pcm[f * 2] / 32_768f * gain * 0.3f
        }
        return out
    }

    @Test
    fun `finds every pulse at the real latency despite noise and echo`() {
        val train = AcousticPulse.train()
        val latency = 48 * 237 + 11 // 237,23 ms
        val capture = simulateCapture(train, latency, gain = 0.05f, noise = 0.01f)
        for (k in train.pulseStartFrames.indices) {
            val expected = train.pulseStartFrames[k]
            val det = AcousticPulse.detect(
                capture, train.template,
                expected - 48 * AcousticPulse.SEARCH_BEFORE_MS,
                expected + 48 * AcousticPulse.SEARCH_AFTER_MS
            )
            assertNotNull(det)
            assertTrue("pulso $k não aceito: $det", det!!.accepted)
            assertEquals(expected + latency, det.frame)
        }
    }

    @Test
    fun `silence is not accepted as a pulse`() {
        val train = AcousticPulse.train()
        val capture = simulateCapture(train, 0, gain = 0f, noise = 0.01f)
        val det = AcousticPulse.detect(capture, train.template, 0, 48 * 700)
        assertNotNull(det)
        assertFalse(det!!.accepted)
    }

    @Test
    fun `delays align every speaker with the slowest one`() {
        val delays = AcousticPulse.alignDelays(mapOf("local" to 180_400L, "rx-1" to 312_000L, "rx-2" to 250_600L))
        assertEquals(132, delays["local"])
        assertEquals(0, delays["rx-1"])
        assertEquals(61, delays["rx-2"])
        assertEquals(1_000, AcousticPulse.alignDelays(mapOf("a" to 0L, "b" to 2_000_000L))["a"])
    }

    @Test
    fun `train fits the wire and has the expected pulses`() {
        val train = AcousticPulse.train()
        assertEquals(AcousticPulse.PULSE_COUNT, train.pulseStartFrames.size)
        assertEquals(0, train.pcm.size % 2)
        assertTrue(train.pcm.maxOf { it.toInt() } in 10_000..12_000)
        assertEquals(150_000L, train.pulseOffsetUs(0))
        assertEquals(950_000L, train.pulseOffsetUs(1))
    }
}
