package br.com.smellsliketech.audiohub.feature.calibration

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import br.com.smellsliketech.audiohub.audio.engine.RustDspNative
import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.EndpointCalibrationRecord
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.ProbeMeasurementSummary
import br.com.smellsliketech.audiohub.core.model.SyncProfileModel
import br.com.smellsliketech.audiohub.core.model.SyncProfileStatus
import br.com.smellsliketech.audiohub.core.platform.PlatformAudioInspector
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.coroutines.coroutineContext
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Pure Kotlin + Rust JNI statistical planner for SLT Sync 12-probe calibration (§6.2–6.7).
 * Testable deterministically on JVM host without requiring physical microphone hardware.
 */
object CalibrationStatsPlanner {
    const val TARGET_VALID_PROBES = 12
    const val MAX_EXTRA_RETRIES = 6
    const val MAX_DELAY_US = 2_000_000L

    data class RobustSummary(
        val medianUs: Long,
        val madUs: Long,
        val jitterP95MinusP05Us: Long,
        val meanConfidence: Float,
        val acceptedCount: Int,
        val rejectedCount: Int,
        val isCompleteTwelve: Boolean
    )

    fun summarizeProbes(events: List<ProbeMeasurementSummary>): RobustSummary {
        val validInitial = events.filter { it.accepted && !it.clipped && it.latencyUs >= 0L }
        val initialRejected = events.size - validInitial.size
        if (validInitial.isEmpty()) {
            return RobustSummary(0L, 0L, 0L, 0f, 0, events.size, false)
        }

        val sortedLat = validInitial.map { it.latencyUs }.sorted()
        val med0 = medianSorted(sortedLat)
        val absDevs = sortedLat.map { abs(it - med0) }.sorted()
        val mad = medianSorted(absDevs)
        // Spec §6.2 step 8: max(3 * 1.4826 * MAD, 2000 us)
        val thresholdUs = max((mad * 3.0 * 1.4826).roundToLong(), 2_000L)

        val inliers = validInitial.filter { abs(it.latencyUs - med0) <= thresholdUs }
        val outlierRejected = validInitial.size - inliers.size
        if (inliers.isEmpty()) {
            return RobustSummary(med0, mad, 0L, 0f, 0, initialRejected + outlierRejected, false)
        }

        val inlierSorted = inliers.map { it.latencyUs }.sorted()
        val finalMedian = medianSorted(inlierSorted)
        val p05 = percentileSorted(inlierSorted, 0.05)
        val p95 = percentileSorted(inlierSorted, 0.95)
        val meanConf = inliers.map { it.confidence }.average().toFloat()

        return RobustSummary(
            medianUs = finalMedian,
            madUs = mad,
            jitterP95MinusP05Us = (p95 - p05).coerceAtLeast(0L),
            meanConfidence = meanConf,
            acceptedCount = inliers.size,
            rejectedCount = initialRejected + outlierRejected,
            isCompleteTwelve = inliers.size >= TARGET_VALID_PROBES
        )
    }

    fun buildProfileFromSpeakerSummaries(
        environmentName: String,
        groupId: String,
        backendKind: BackendKind,
        canControlIndividualDelay: Boolean,
        sampleRateHz: Int,
        microphoneLabel: String,
        routeGeneration: Long,
        speakerRawSummaries: List<Triple<EndpointId, String, RobustSummary>>,
        safetyMarginUs: Long = 0L
    ): SyncProfileModel {
        val allComplete = speakerRawSummaries.isNotEmpty() && speakerRawSummaries.all { it.third.isCompleteTwelve }
        val maxMedian = speakerRawSummaries.maxOfOrNull { it.third.medianUs } ?: 0L
        val minMedian = speakerRawSummaries.minOfOrNull { it.third.medianUs } ?: 0L
        val targetUs = maxMedian + safetyMarginUs.coerceAtLeast(0L)

        var delayOutOfRange = false
        val records = speakerRawSummaries.map { (id, name, sum) ->
            val recDelay = (targetUs - sum.medianUs).coerceAtLeast(0L)
            if (recDelay > MAX_DELAY_US) {
                delayOutOfRange = true
            }
            EndpointCalibrationRecord(
                endpointId = id,
                speakerName = name,
                medianLatencyUs = sum.medianUs,
                madUs = sum.madUs,
                jitterP95MinusP05Us = sum.jitterP95MinusP05Us,
                meanConfidence = sum.meanConfidence,
                acceptedCount = sum.acceptedCount,
                rejectedCount = sum.rejectedCount,
                recommendedDelayUs = recDelay.coerceAtMost(MAX_DELAY_US)
            )
        }

        val status = when {
            delayOutOfRange -> SyncProfileStatus.FAILED
            !allComplete -> SyncProfileStatus.PARTIAL
            !canControlIndividualDelay -> SyncProfileStatus.MEASURED_ONLY
            else -> SyncProfileStatus.READY_TO_APPLY
        }

        return SyncProfileModel(
            profileId = "sync-${UUID.randomUUID().toString().take(8)}",
            environmentName = environmentName.ifBlank { "Ambiente Principal" },
            groupId = groupId,
            backendKind = backendKind,
            sampleRateHz = sampleRateHz,
            microphoneTypeLabel = microphoneLabel,
            routeGenerationAtCapture = routeGeneration,
            status = status,
            endpoints = records,
            beforeSpreadUs = (maxMedian - minMedian).coerceAtLeast(0L),
            afterSpreadUs = null,
            createdAtEpochMs = System.currentTimeMillis()
        )
    }

    private fun medianSorted(sorted: List<Long>): Long {
        if (sorted.isEmpty()) return 0L
        val mid = sorted.size / 2
        return if (sorted.size % 2 == 1) sorted[mid] else (sorted[mid - 1] + sorted[mid]) / 2L
    }

    private fun percentileSorted(sorted: List<Long>, p: Double): Long {
        if (sorted.isEmpty()) return 0L
        val pos = p.coerceIn(0.0, 1.0) * (sorted.size - 1)
        val lo = pos.toInt()
        val hi = kotlin.math.ceil(pos).toInt().coerceAtMost(sorted.lastIndex)
        val frac = pos - lo
        return (sorted[lo] * (1.0 - frac) + sorted[hi] * frac).roundToLong()
    }
}

/**
 * Executes the real 12-probe acoustic calibration sequence on Android hardware (`TYPE_BUILTIN_MIC` + `AudioTrack`, §6.2).
 * Uses a continuous full-duplex 20 ms lockstep loop with 400 ms A2DP pre-warm, 2.0 s capture window per probe,
 * and continuous AudioRecord draining during guard intervals so the mic buffer never overflows and A2DP stays awake.
 * Never stores recorded microphone audio to disk — buffers are zeroed and released immediately upon completion or cancellation.
 */
class AcousticCalibrationRunner(
    private val inspector: PlatformAudioInspector
) {
    @SuppressLint("MissingPermission")
    suspend fun measureSingleSpeakerTwelveProbes(
        preferredOutputDeviceId: Int?,
        probeGainDbfs: Float = -24f,
        onProgress: (currentOneBased: Int, validSoFar: Int, latestEvent: ProbeMeasurementSummary) -> Unit
    ): Result<Pair<String, List<ProbeMeasurementSummary>>> = withContext(Dispatchers.IO) {
        val builtInMic: AudioDeviceInfo = inspector.findBuiltInMicrophone()
            ?: return@withContext Result.failure(
                IllegalStateException("Microfone físico embutido (TYPE_BUILTIN_MIC) não encontrado.")
            )

        val sampleRate = 48_000
        val useUnprocessed = inspector.supportsUnprocessedMicProperty()
        val audioSource = if (useUnprocessed) {
            MediaRecorder.AudioSource.UNPROCESSED
        } else {
            MediaRecorder.AudioSource.MIC
        }
        val micLabel = if (useUnprocessed) "TYPE_BUILTIN_MIC (UNPROCESSED)" else "TYPE_BUILTIN_MIC (MIC)"

        val chunkFrames = 960 // 20 ms lockstep chunks @ 48 kHz
        val captureWindowChunks = 100 // 2.0 s capture window per probe (§6.2 step 6)
        val captureWindowSamples = chunkFrames * captureWindowChunks // 96,000 samples

        val minRecBytes = AudioRecord.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(chunkFrames * 4 * 4)

        val minPlayBytes = AudioTrack.getMinBufferSize(
            sampleRate,
            AudioFormat.CHANNEL_OUT_STEREO,
            AudioFormat.ENCODING_PCM_FLOAT
        ).coerceAtLeast(chunkFrames * 8 * 2)

        val record = AudioRecord.Builder()
            .setAudioSource(audioSource)
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            .setBufferSizeInBytes((minRecBytes * 4).coerceAtLeast(chunkFrames * 4 * 8))
            .build()

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .build()
            )
            .setBufferSizeInBytes((minPlayBytes * 2).coerceAtLeast(chunkFrames * 8 * 4))
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        val captureBuf = FloatArray(captureWindowSamples)
        val discardMicChunk = FloatArray(chunkFrames)
        val silentStereoChunk = FloatArray(chunkFrames * 2)

        try {
            record.setPreferredDevice(builtInMic)
            preferredOutputDeviceId?.let { id ->
                inspector.findOutputAudioDeviceInfo(id)?.let { outInfo ->
                    track.setPreferredDevice(outInfo)
                }
            }

            record.startRecording()
            track.play()

            // Verify effective input route did not fall back to Bluetooth SCO/HFP (§6.2 step 2)
            val effectiveIn = inspector.inspectEffectiveRoutedDevices(record).firstOrNull()
            if (effectiveIn != null && effectiveIn.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO) {
                return@withContext Result.failure(
                    IllegalStateException("Rota de entrada caiu em microfone Bluetooth SCO; calibração abortada.")
                )
            }

            val expectedRouteGen = inspector.currentRouteGeneration()
            val chirpMono = RustDspNative.generateSafeLogChirp(sampleRate, 80f, 500f, 6000f, probeGainDbfs)
            val chirpStereo = FloatArray(chirpMono.size * 2) { chirpMono[it / 2] }
            val chirpChunkCount = (chirpMono.size + chunkFrames - 1) / chunkFrames

            // Pre-warm both A2DP AudioTrack and built-in mic AudioRecord for 400 ms (20 chunks of 20 ms)
            // so Bluetooth wakes up from standby and ADC/AGC stabilizes before Probe #1.
            repeat(20) {
                coroutineContext.ensureActive()
                track.write(silentStereoChunk, 0, silentStereoChunk.size, AudioTrack.WRITE_BLOCKING)
                drainMicChunk(record, discardMicChunk)
            }

            val collected = mutableListOf<ProbeMeasurementSummary>()
            var validCount = 0
            var extraRetriesUsed = 0
            var attemptIndex = 0
            val outChunkBuf = FloatArray(chunkFrames * 2)

            while (validCount < CalibrationStatsPlanner.TARGET_VALID_PROBES &&
                attemptIndex < (CalibrationStatsPlanner.TARGET_VALID_PROBES + CalibrationStatsPlanner.MAX_EXTRA_RETRIES)
            ) {
                coroutineContext.ensureActive()
                attemptIndex++

                // Probe starts on the exact lockstep boundary after the mic was freshly drained;
                // both reference emission and captureBuf[0] share this monotonic stream anchor.
                val probeStartUs = System.nanoTime() / 1_000L

                for (c in 0 until captureWindowChunks) {
                    coroutineContext.ensureActive()
                    if (c < chirpChunkCount) {
                        val stereoOffset = c * chunkFrames * 2
                        val available = (chirpStereo.size - stereoOffset).coerceIn(0, outChunkBuf.size)
                        outChunkBuf.fill(0f)
                        if (available > 0) {
                            chirpStereo.copyInto(outChunkBuf, 0, stereoOffset, stereoOffset + available)
                        }
                        track.write(outChunkBuf, 0, outChunkBuf.size, AudioTrack.WRITE_BLOCKING)
                    } else {
                        track.write(silentStereoChunk, 0, silentStereoChunk.size, AudioTrack.WRITE_BLOCKING)
                    }

                    val capOffset = c * chunkFrames
                    var readInChunk = 0
                    while (readInChunk < chunkFrames) {
                        coroutineContext.ensureActive()
                        val r = record.read(
                            captureBuf,
                            capOffset + readInChunk,
                            chunkFrames - readInChunk,
                            AudioRecord.READ_BLOCKING
                        )
                        if (r <= 0) break
                        readInChunk += r
                    }
                }

                val observedGen = inspector.currentRouteGeneration()
                val summary = evaluateCapturedWindow(
                    probeIndex = attemptIndex,
                    reference = chirpMono,
                    capture = captureBuf,
                    sampleRate = sampleRate,
                    refStartUs = probeStartUs,
                    capStartUs = probeStartUs,
                    expectedGen = expectedRouteGen,
                    observedGen = observedGen
                )

                collected += summary
                if (summary.accepted) {
                    validCount++
                } else {
                    extraRetriesUsed++
                    if (extraRetriesUsed > CalibrationStatsPlanner.MAX_EXTRA_RETRIES) break
                }

                onProgress(validCount.coerceAtMost(12), validCount, summary)

                // Variable guard spacing 560–840 ms (28–42 chunks of 20 ms) while continuously feeding
                // silence to A2DP and draining AudioRecord so the capture buffer never overflows!
                val guardChunks = 28 + ((attemptIndex * 7) % 15)
                repeat(guardChunks) {
                    coroutineContext.ensureActive()
                    track.write(silentStereoChunk, 0, silentStereoChunk.size, AudioTrack.WRITE_BLOCKING)
                    drainMicChunk(record, discardMicChunk)
                }
            }

            Result.success(micLabel to collected)
        } finally {
            // Transient privacy guarantee: zero out capture RAM buffers immediately (§11)
            captureBuf.fill(0f)
            discardMicChunk.fill(0f)
            runCatching { track.stop() }
            runCatching { track.release() }
            runCatching { record.stop() }
            runCatching { record.release() }
        }
    }

    private suspend fun drainMicChunk(record: AudioRecord, scratch: FloatArray) {
        var readInChunk = 0
        while (readInChunk < scratch.size) {
            coroutineContext.ensureActive()
            val r = record.read(
                scratch,
                readInChunk,
                scratch.size - readInChunk,
                AudioRecord.READ_BLOCKING
            )
            if (r <= 0) break
            readInChunk += r
        }
    }

    private fun evaluateCapturedWindow(
        probeIndex: Int,
        reference: FloatArray,
        capture: FloatArray,
        sampleRate: Int,
        refStartUs: Long,
        capStartUs: Long,
        expectedGen: Long,
        observedGen: Long
    ): ProbeMeasurementSummary {
        if (RustDspNative.isNativeLoaded) {
            val res = RustDspNative.nativeEstimateProbe(
                reference = reference,
                capture = capture,
                sampleRate = sampleRate,
                refStartUs = refStartUs,
                capStartUs = capStartUs,
                expectedRouteGen = expectedGen,
                observedRouteGen = observedGen
            )
            val latencyUs = (res[0] * 1000f).roundToLong()
            val conf = res[1]
            val snr = res[2]
            val clipped = res[3] >= 0.5f
            val valid = res[4] >= 0.5f
            return ProbeMeasurementSummary(
                probeIndexOneBased = probeIndex,
                latencyUs = latencyUs,
                confidence = conf,
                snrDb = snr,
                clipped = clipped,
                accepted = valid,
                rejectionReason = if (valid) null else "SNR/confiança insuficiente, clipping ou rota alterada"
            )
        }

        // Fallback energy peak estimator when native library is not loaded
        val peak = capture.maxOfOrNull { abs(it) } ?: 0f
        val rms = sqrt(capture.map { (it * it).toDouble() }.average()).toFloat().coerceAtLeast(1e-6f)
        val snrDb = (20.0 * kotlin.math.log10((peak / rms).toDouble().coerceAtLeast(1.0))).toFloat()
        val clipped = peak >= 0.985f
        val peakIdx = capture.indices.maxByOrNull { abs(capture[it]) } ?: 0
        val lagUs = (peakIdx * 1_000_000L) / sampleRate
        val accepted = !clipped && expectedGen == observedGen && snrDb >= 6f
        return ProbeMeasurementSummary(
            probeIndexOneBased = probeIndex,
            latencyUs = lagUs,
            confidence = (peak / 0.2f).coerceIn(0f, 1f),
            snrDb = snrDb,
            clipped = clipped,
            accepted = accepted,
            rejectionReason = if (accepted) null else "Rejeitado no fallback"
        )
    }
}
