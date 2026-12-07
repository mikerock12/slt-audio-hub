package br.com.smellsliketech.audiohub.audio.lan

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Sinais de teste e medição acústica usados para alinhar as caixas do modo Multicaixas.
 *
 * Cada caixa toca, sozinha, uma sequência de pulsos curtos (varredura de 1,5 a 6 kHz com janela
 * Hann) em instantes agendados. O microfone deste celular grava, e a chegada de cada pulso é
 * localizada por correlação cruzada normalizada. A diferença entre a chegada e o instante
 * agendado é o atraso real daquela caixa (rede + Bluetooth + caixa). Atrasos comuns a todas as
 * caixas, como o do microfone, se cancelam no alinhamento.
 */
object AcousticPulse {
    const val SAMPLE_RATE = 48_000
    const val PULSE_COUNT = 8
    const val PULSE_SPACING_MS = 800
    const val FIRST_PULSE_MS = 150
    const val PULSE_MS = 30
    const val TAIL_MS = 900
    private const val F_START = 1_500.0
    private const val F_END = 6_000.0

    /** Busca a chegada de cada pulso de 30 ms antes até 700 ms depois do instante esperado. */
    const val SEARCH_BEFORE_MS = 30
    const val SEARCH_AFTER_MS = 700

    const val MIN_NCC = 0.25f
    const val MIN_PROMINENCE = 4f

    class PulseTrain(
        /** PCM 16 bits estéreo intercalado, pronto para [LanMessage.Audio]. */
        val pcm: ShortArray,
        val sampleRate: Int,
        /** Quadro (dentro de [pcm]) em que cada pulso começa. */
        val pulseStartFrames: IntArray,
        /** Forma de onda de referência de um pulso, para a correlação. */
        val template: FloatArray
    ) {
        val frames: Int get() = pcm.size / 2
        val durationUs: Long get() = frames * 1_000_000L / sampleRate
        fun pulseOffsetUs(index: Int): Long = pulseStartFrames[index] * 1_000_000L / sampleRate
    }

    data class Detection(val frame: Int, val ncc: Float, val prominence: Float) {
        val accepted: Boolean get() = ncc >= MIN_NCC && prominence >= MIN_PROMINENCE
    }

    fun template(sampleRate: Int = SAMPLE_RATE): FloatArray {
        val n = sampleRate * PULSE_MS / 1_000
        val k = ln(F_END / F_START)
        val dur = n.toDouble() / sampleRate
        return FloatArray(n) { i ->
            val t = i.toDouble() / sampleRate
            // Varredura logarítmica: fase = 2π f0 T/k (e^{k t/T} − 1)
            val phase = 2.0 * PI * F_START * dur / k * (exp(k * t / dur) - 1.0)
            val window = 0.5 - 0.5 * cos(2.0 * PI * i / (n - 1))
            (sin(phase) * window).toFloat()
        }
    }

    /** Sequência de [count] pulsos com amplitude [amplitude] (0..1), nos dois canais. */
    fun train(
        sampleRate: Int = SAMPLE_RATE,
        count: Int = PULSE_COUNT,
        spacingMs: Int = PULSE_SPACING_MS,
        amplitude: Float = 0.35f
    ): PulseTrain {
        val tpl = template(sampleRate)
        val firstFrame = sampleRate * FIRST_PULSE_MS / 1_000
        val spacingFrames = sampleRate * spacingMs / 1_000
        val starts = IntArray(count) { firstFrame + it * spacingFrames }
        val totalFrames = starts.last() + tpl.size + sampleRate * TAIL_MS / 1_000
        val pcm = ShortArray(totalFrames * 2)
        val gain = amplitude.coerceIn(0f, 1f) * 32_767f
        for (start in starts) {
            for (i in tpl.indices) {
                val s = (tpl[i] * gain).roundToInt().coerceIn(-32_768, 32_767).toShort()
                pcm[(start + i) * 2] = s
                pcm[(start + i) * 2 + 1] = s
            }
        }
        return PulseTrain(pcm, sampleRate, starts, tpl)
    }

    /**
     * Procura o [template] em [capture] entre os quadros [from] e [to] (início do pulso).
     * Devolve o melhor ponto, com a correlação normalizada (0..1) e quanto ela se destaca da média.
     */
    fun detect(capture: FloatArray, template: FloatArray, from: Int, to: Int): Detection? {
        val n = template.size
        val start = from.coerceAtLeast(0)
        val end = to.coerceAtMost(capture.size - n)
        if (end <= start) return null
        var tplEnergy = 0.0
        for (v in template) tplEnergy += v * v
        if (tplEnergy <= 0.0) return null

        // Energia móvel da gravação para normalizar cada posição.
        var winEnergy = 0.0
        for (i in start until start + n) winEnergy += capture[i] * capture[i]

        var best = -1f
        var bestAt = start
        var sum = 0.0
        var count = 0
        for (lag in start..end) {
            var dot = 0.0
            for (i in 0 until n) dot += capture[lag + i] * template[i]
            val denom = sqrt(tplEnergy * winEnergy)
            val ncc = if (denom > 1e-9) (abs(dot) / denom).toFloat() else 0f
            sum += ncc
            count++
            if (ncc > best) {
                best = ncc
                bestAt = lag
            }
            if (lag + n < capture.size) {
                val out = capture[lag]
                val inc = capture[lag + n]
                winEnergy += inc * inc - out * out
                if (winEnergy < 0.0) winEnergy = 0.0
            }
        }
        val mean = if (count > 0) (sum / count).toFloat() else 0f
        val prominence = if (mean > 1e-6f) best / mean else 0f
        return Detection(bestAt, best, prominence)
    }

    /** Mediana de uma lista não vazia. */
    fun median(values: List<Long>): Long {
        val s = values.sorted()
        val m = s.size / 2
        return if (s.size % 2 == 1) s[m] else (s[m - 1] + s[m]) / 2
    }

    /**
     * Atraso a aplicar em cada caixa para que todas soem junto com a mais lenta.
     * [latencyUs]: atraso medido de cada caixa sem o ajuste atual. Resultado em ms, 0..1000.
     */
    fun alignDelays(latencyUs: Map<String, Long>): Map<String, Int> {
        if (latencyUs.isEmpty()) return emptyMap()
        val slowest = latencyUs.values.max()
        return latencyUs.mapValues { (_, us) ->
            ((slowest - us) / 1_000.0).roundToInt().coerceIn(0, EndpointSettings.MAX_DELAY_MS)
        }
    }
}
