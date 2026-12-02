package br.com.smellsliketech.audiohub.audio.lan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Biquad estéreo em forma direta transposta II (coeficientes do RBJ Audio EQ Cookbook). */
class StereoBiquad {
    private var b0 = 1.0
    private var b1 = 0.0
    private var b2 = 0.0
    private var a1 = 0.0
    private var a2 = 0.0
    private var z1L = 0.0
    private var z2L = 0.0
    private var z1R = 0.0
    private var z2R = 0.0

    var isIdentity: Boolean = true
        private set

    fun setIdentity() {
        b0 = 1.0; b1 = 0.0; b2 = 0.0; a1 = 0.0; a2 = 0.0
        isIdentity = true
    }

    fun setLowShelf(sampleRate: Int, freqHz: Double, gainDb: Double) =
        design(sampleRate, freqHz, gainDb, Kind.LOW_SHELF, 0.707)

    fun setPeaking(sampleRate: Int, freqHz: Double, gainDb: Double, q: Double) =
        design(sampleRate, freqHz, gainDb, Kind.PEAKING, q)

    fun setHighShelf(sampleRate: Int, freqHz: Double, gainDb: Double) =
        design(sampleRate, freqHz, gainDb, Kind.HIGH_SHELF, 0.707)

    fun processLeft(x: Double): Double {
        val y = b0 * x + z1L
        z1L = b1 * x - a1 * y + z2L
        z2L = b2 * x - a2 * y
        return y
    }

    fun processRight(x: Double): Double {
        val y = b0 * x + z1R
        z1R = b1 * x - a1 * y + z2R
        z2R = b2 * x - a2 * y
        return y
    }

    private enum class Kind { LOW_SHELF, PEAKING, HIGH_SHELF }

    private fun design(sampleRate: Int, freqHz: Double, gainDb: Double, kind: Kind, q: Double) {
        if (abs(gainDb) < 0.05) {
            setIdentity()
            return
        }
        val a = 10.0.pow(gainDb / 40.0)
        val w0 = 2.0 * PI * freqHz.coerceAtMost(sampleRate * 0.45) / sampleRate
        val cosW = cos(w0)
        val alpha = sin(w0) / (2.0 * q)
        val nb0: Double
        val nb1: Double
        val nb2: Double
        val na0: Double
        val na1: Double
        val na2: Double
        when (kind) {
            Kind.PEAKING -> {
                nb0 = 1 + alpha * a
                nb1 = -2 * cosW
                nb2 = 1 - alpha * a
                na0 = 1 + alpha / a
                na1 = -2 * cosW
                na2 = 1 - alpha / a
            }
            Kind.LOW_SHELF -> {
                val s = 2 * sqrt(a) * alpha
                nb0 = a * ((a + 1) - (a - 1) * cosW + s)
                nb1 = 2 * a * ((a - 1) - (a + 1) * cosW)
                nb2 = a * ((a + 1) - (a - 1) * cosW - s)
                na0 = (a + 1) + (a - 1) * cosW + s
                na1 = -2 * ((a - 1) + (a + 1) * cosW)
                na2 = (a + 1) + (a - 1) * cosW - s
            }
            Kind.HIGH_SHELF -> {
                val s = 2 * sqrt(a) * alpha
                nb0 = a * ((a + 1) + (a - 1) * cosW + s)
                nb1 = -2 * a * ((a - 1) + (a + 1) * cosW)
                nb2 = a * ((a + 1) + (a - 1) * cosW - s)
                na0 = (a + 1) - (a - 1) * cosW + s
                na1 = 2 * ((a - 1) - (a + 1) * cosW)
                na2 = (a + 1) - (a - 1) * cosW - s
            }
        }
        b0 = nb0 / na0
        b1 = nb1 / na0
        b2 = nb2 / na0
        a1 = na1 / na0
        a2 = na2 / na0
        isIdentity = false
    }
}

/**
 * Processamento de uma caixa: EQ de 3 bandas (graves 120 Hz, médios 1 kHz, agudos 8 kHz),
 * modo de canal, volume com rampa (sem cliques) e proteção contra saturação.
 * Não aloca memória por bloco.
 */
class EndpointDsp(val sampleRate: Int) {
    private val bass = StereoBiquad()
    private val mid = StereoBiquad()
    private val treble = StereoBiquad()
    private var applied: EndpointSettings? = null
    private var channelMode = ChannelMode.STEREO
    private var targetGain = 1.0
    private var currentGain = 0.0
    private var headroom = 1.0

    fun update(settings: EndpointSettings) {
        val s = settings.normalized()
        if (s == applied) return
        val previous = applied
        if (previous == null || previous.bassDb != s.bassDb) bass.setLowShelf(sampleRate, 120.0, s.bassDb.toDouble())
        if (previous == null || previous.midDb != s.midDb) mid.setPeaking(sampleRate, 1000.0, s.midDb.toDouble(), 0.9)
        if (previous == null || previous.trebleDb != s.trebleDb) treble.setHighShelf(sampleRate, 8000.0, s.trebleDb.toDouble())
        val maxBoost = maxOf(0f, s.bassDb, s.midDb, s.trebleDb).toDouble()
        headroom = 10.0.pow(-maxBoost * 0.5 / 20.0)
        channelMode = s.channelMode
        targetGain = s.linearGain().toDouble()
        applied = s
    }

    /**
     * Processa [frames] quadros estéreo de [input] para [output] (podem ser o mesmo array).
     */
    fun process(input: ShortArray, output: ShortArray, frames: Int) {
        val start = currentGain
        val end = targetGain
        val step = if (frames > 0) (end - start) / frames else 0.0
        var gain = start
        val eqActive = !bass.isIdentity || !mid.isIdentity || !treble.isIdentity
        for (f in 0 until frames) {
            val i = f * 2
            var l = input[i] / 32768.0
            var r = input[i + 1] / 32768.0
            when (channelMode) {
                ChannelMode.STEREO -> Unit
                ChannelMode.LEFT -> r = l
                ChannelMode.RIGHT -> l = r
                ChannelMode.MONO -> {
                    val m = (l + r) * 0.5
                    l = m
                    r = m
                }
            }
            if (eqActive) {
                l *= headroom
                r *= headroom
                if (!bass.isIdentity) { l = bass.processLeft(l); r = bass.processRight(r) }
                if (!mid.isIdentity) { l = mid.processLeft(l); r = mid.processRight(r) }
                if (!treble.isIdentity) { l = treble.processLeft(l); r = treble.processRight(r) }
            }
            gain += step
            output[i] = toPcm16(l * gain)
            output[i + 1] = toPcm16(r * gain)
        }
        currentGain = end
    }

    private fun toPcm16(x: Double): Short {
        val v = (x * 32768.0).coerceIn(-32768.0, 32767.0)
        return v.toInt().toShort()
    }
}
