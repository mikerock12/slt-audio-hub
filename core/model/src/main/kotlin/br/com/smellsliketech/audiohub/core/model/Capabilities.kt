package br.com.smellsliketech.audiohub.core.model

import kotlinx.serialization.Serializable

/**
 * Capability state model per specification §2.2 — never reduce hardware support to a single boolean.
 */
@Serializable
enum class CapabilityState {
    UNKNOWN,
    SUPPORTED_REPORTED,
    VERIFIED,
    UNSUPPORTED,
    FAILED,
    STALE;

    val isConfirmedOperational: Boolean
        get() = this == VERIFIED

    val isAvailableToTry: Boolean
        get() = this == VERIFIED || this == SUPPORTED_REPORTED
}

@Serializable
enum class CapabilityKey {
    PAIRED,
    CONNECTED,
    ENUMERATED_OUTPUT,
    ACTIVE_AUDIBLE_OUTPUT,
    SHARED_PLAYBACK,
    MAX_VERIFIED_SHARED_OUTPUTS,
    SELECT_ONE_OUTPUT,
    INDEPENDENT_PCM,
    MAX_VERIFIED_INDEPENDENT_OUTPUTS,
    PER_ENDPOINT_DELAY,
    PER_ENDPOINT_GAIN,
    PER_ENDPOINT_CHANNEL,
    CONTINUOUS_TIMING_FEEDBACK,
    LE_UNICAST,
    BROADCAST_SOURCE,
    BROADCAST_ASSISTANT,
    PHONE_MIC_CONCURRENT_WITH_MEDIA,
    STABLE_ROUTE_DURING_CALIBRATION,
    THIRD_PARTY_CAPTURE,
    SOURCE_ISOLATION
}

@Serializable
data class CapabilityEntry(
    val key: CapabilityKey,
    val state: CapabilityState = CapabilityState.UNKNOWN,
    val evidenceSource: String = "Nao avaliado",
    val numericLimit: Int? = null,
    val recordedAtEpochMs: Long = 0L,
    val notes: String = ""
)

@Serializable
data class CapabilitySnapshot(
    val entries: Map<CapabilityKey, CapabilityEntry> = CapabilityKey.entries.associateWith {
        CapabilityEntry(key = it)
    },
    val maxReportedBluetoothAudioDevices: Int? = null,
    val maxVerifiedSharedOutputs: Int = 0,
    val maxVerifiedIndependentOutputs: Int = 0,
    val routeGeneration: Long = 1L
) {
    fun stateOf(key: CapabilityKey): CapabilityState =
        entries[key]?.state ?: CapabilityState.UNKNOWN

    fun withUpdated(
        key: CapabilityKey,
        state: CapabilityState,
        evidenceSource: String,
        recordedAtEpochMs: Long,
        numericLimit: Int? = null,
        notes: String = ""
    ): CapabilitySnapshot {
        val updated = entries.toMutableMap()
        updated[key] = CapabilityEntry(
            key = key,
            state = state,
            evidenceSource = evidenceSource,
            numericLimit = numericLimit,
            recordedAtEpochMs = recordedAtEpochMs,
            notes = notes
        )
        return copy(
            entries = updated,
            maxVerifiedSharedOutputs = if (key == CapabilityKey.MAX_VERIFIED_SHARED_OUTPUTS && numericLimit != null) {
                numericLimit
            } else {
                maxVerifiedSharedOutputs
            },
            maxVerifiedIndependentOutputs = if (key == CapabilityKey.MAX_VERIFIED_INDEPENDENT_OUTPUTS && numericLimit != null) {
                numericLimit
            } else {
                maxVerifiedIndependentOutputs
            }
        )
    }

    /** Gate G1: at least 2 speakers playing the same music simultaneously verified. */
    val isGateG1Passed: Boolean
        get() = stateOf(CapabilityKey.SHARED_PLAYBACK) == CapabilityState.VERIFIED &&
            maxVerifiedSharedOutputs >= 2

    /** Gate G2: real independent endpoint selection & isolation proven. */
    val isGateG2Passed: Boolean
        get() = stateOf(CapabilityKey.SELECT_ONE_OUTPUT) == CapabilityState.VERIFIED &&
            stateOf(CapabilityKey.INDEPENDENT_PCM) == CapabilityState.VERIFIED &&
            maxVerifiedIndependentOutputs >= 2

    val canApplyPerEndpointDelay: Boolean
        get() = isGateG2Passed && stateOf(CapabilityKey.PER_ENDPOINT_DELAY) == CapabilityState.VERIFIED

    val canAssignPerEndpointChannels: Boolean
        get() = isGateG2Passed && stateOf(CapabilityKey.PER_ENDPOINT_CHANNEL) == CapabilityState.VERIFIED
}
