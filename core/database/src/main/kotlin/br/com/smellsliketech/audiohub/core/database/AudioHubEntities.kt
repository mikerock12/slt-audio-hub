package br.com.smellsliketech.audiohub.core.database

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Complete Room persistence schema covering all 12 entities specified in §9.1:
 * SpeakerEntity, GroupEntity, GroupMember, CalibrationSession, CalibrationEndpointStats,
 * ProbeMeasurement, SyncProfile, ChannelPreset, MotionPreset, PlaybackSession,
 * CapabilityEvidence, DiagnosticEvent.
 */

@Entity(tableName = "speakers")
data class SpeakerEntity(
    @PrimaryKey val speakerId: String,
    val aliasName: String,
    val transport: String,
    val redactedAddress: String,
    val capabilitiesJson: String,
    val lastSeenEpochMs: Long
)

@Entity(tableName = "speaker_groups")
data class GroupEntity(
    @PrimaryKey val groupId: String,
    val groupName: String,
    val preferredBackend: String,
    val channelPreset: String,
    val activeSyncProfileId: String?,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "group_members",
    primaryKeys = ["groupId", "speakerId"],
    foreignKeys = [
        ForeignKey(
            entity = GroupEntity::class,
            parentColumns = ["groupId"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.CASCADE
        ),
        ForeignKey(
            entity = SpeakerEntity::class,
            parentColumns = ["speakerId"],
            childColumns = ["speakerId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("groupId"), Index("speakerId")]
)
data class GroupMemberEntity(
    val groupId: String,
    val speakerId: String,
    val displayName: String,
    val orderIndex: Int,
    val role: String,
    val posX: Float,
    val posY: Float,
    val gainDb: Float,
    val manualDelayTrimUs: Long,
    val muted: Boolean = false,
    val eqBassDb: Float = 0.0f,
    val eqMidDb: Float = 0.0f,
    val eqTrebleDb: Float = 0.0f
)

@Entity(
    tableName = "calibration_sessions",
    foreignKeys = [
        ForeignKey(
            entity = GroupEntity::class,
            parentColumns = ["groupId"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("groupId")]
)
data class CalibrationSessionEntity(
    @PrimaryKey val sessionId: String,
    val groupId: String,
    val environmentName: String,
    val backendKind: String,
    val sampleRateHz: Int,
    val microphoneType: String,
    val routeGeneration: Long,
    val status: String,
    val startedAtEpochMs: Long,
    val completedAtEpochMs: Long?
)

@Entity(
    tableName = "calibration_endpoint_stats",
    primaryKeys = ["sessionId", "speakerId"],
    foreignKeys = [
        ForeignKey(
            entity = CalibrationSessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sessionId"), Index("speakerId")]
)
data class CalibrationEndpointStatsEntity(
    val sessionId: String,
    val speakerId: String,
    val medianLatencyUs: Long,
    val madUs: Long,
    val jitterUs: Long,
    val meanConfidence: Float,
    val acceptedCount: Int,
    val rejectedCount: Int,
    val recommendedDelayUs: Long,
    val appliedDelayUs: Long?,
    val verifiedResidualUs: Long?
)

/** Numerical probe summary only — never stores recorded microphone PCM (§6.7, §9.1, §11). */
@Entity(
    tableName = "probe_measurements",
    primaryKeys = ["sessionId", "speakerId", "probeSequence"],
    foreignKeys = [
        ForeignKey(
            entity = CalibrationSessionEntity::class,
            parentColumns = ["sessionId"],
            childColumns = ["sessionId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("sessionId")]
)
data class ProbeMeasurementEntity(
    val sessionId: String,
    val speakerId: String,
    val probeSequence: Int,
    val latencyUs: Long,
    val confidence: Float,
    val snrDb: Float,
    val clipped: Boolean,
    val accepted: Boolean,
    val rejectionReason: String?
)

@Entity(
    tableName = "sync_profiles",
    foreignKeys = [
        ForeignKey(
            entity = GroupEntity::class,
            parentColumns = ["groupId"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [Index("groupId")]
)
data class SyncProfileEntity(
    @PrimaryKey val profileId: String,
    val environmentName: String,
    val groupId: String,
    val backendKind: String,
    val sampleRateHz: Int,
    val microphoneType: String,
    val routeGenerationAtCapture: Long,
    val status: String,
    val measuredEndpointsJson: String,
    val appliedDelaysJson: String?,
    val verifiedReportJson: String?,
    val createdAtEpochMs: Long
)

@Entity(tableName = "channel_presets")
data class ChannelPresetEntity(
    @PrimaryKey val presetId: String,
    val title: String,
    val presetKind: String,
    val crossoverHz: Float,
    val mappingJson: String,
    val updatedAtEpochMs: Long
)

@Entity(tableName = "motion_presets")
data class MotionPresetEntity(
    @PrimaryKey val presetId: String,
    val title: String,
    val mode: String,
    val periodSec: Float,
    val depthZeroToOne: Float,
    val wetMixZeroToOne: Float,
    val headroomDb: Float,
    val updatedAtEpochMs: Long
)

@Entity(tableName = "playback_sessions")
data class PlaybackSessionEntity(
    @PrimaryKey val playbackSessionId: String,
    val groupId: String?,
    val backendKind: String,
    val sourceUriOrLabel: String,
    val startedAtEpochMs: Long,
    val endedAtEpochMs: Long?,
    val underrunCount: Int,
    val maxThermalStatus: Int
)

@Entity(tableName = "capability_evidences")
data class CapabilityEvidenceEntity(
    @PrimaryKey val capabilityKey: String,
    val state: String,
    val evidenceSource: String,
    val numericLimit: Int?,
    val notes: String,
    val recordedAtEpochMs: Long
)

@Entity(tableName = "diagnostic_events")
data class DiagnosticEventEntity(
    @PrimaryKey(autoGenerate = true) val eventId: Long = 0L,
    val category: String,
    val experimentCode: String?,
    val verdict: String?,
    val redactedSummary: String,
    val createdAtEpochMs: Long
)
