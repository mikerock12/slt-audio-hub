package br.com.smellsliketech.audiohub.audio.lan

import br.com.smellsliketech.audiohub.audio.backend.network.NtpClockSample

/**
 * Estima a diferença entre o relógio do emissor e o do receptor (emissor − receptor, em µs).
 * Usa as amostras de menor tempo de ida e volta, que são as menos afetadas por fila no Wi-Fi,
 * e devolve a mediana dos offsets delas.
 */
class ClockOffsetEstimator(private val window: Int = 32) {
    private val samples = ArrayDeque<NtpClockSample>()

    @Synchronized
    fun add(sample: NtpClockSample) {
        if (sample.rttUs > MAX_ACCEPTED_RTT_US) return
        samples.addLast(sample)
        while (samples.size > window) samples.removeFirst()
    }

    @Synchronized
    fun offsetUs(): Long? {
        if (samples.isEmpty()) return null
        val best = samples.sortedBy { it.rttUs }.take(maxOf(1, samples.size / 4))
        val offsets = best.map { it.clockOffsetUs }.sorted()
        return offsets[offsets.size / 2]
    }

    @Synchronized
    fun bestRttUs(): Long? = samples.minOfOrNull { it.rttUs }

    @Synchronized
    fun sampleCount(): Int = samples.size

    @Synchronized
    fun reset() = samples.clear()

    companion object {
        const val MAX_ACCEPTED_RTT_US = 250_000L
    }
}
