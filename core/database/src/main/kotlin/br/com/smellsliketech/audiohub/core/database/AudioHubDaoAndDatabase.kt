package br.com.smellsliketech.audiohub.core.database

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.Transaction
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import br.com.smellsliketech.audiohub.core.model.BenchExperimentRecord
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.RedactionPolicy
import br.com.smellsliketech.audiohub.core.model.SyncProfileModel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Dao
interface AudioHubDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSpeaker(entity: SpeakerEntity)

    @Query("SELECT * FROM speakers ORDER BY lastSeenEpochMs DESC")
    fun observeSpeakers(): Flow<List<SpeakerEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroup(entity: GroupEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertGroupMembers(members: List<GroupMemberEntity>)

    @Query("DELETE FROM group_members WHERE groupId = :groupId")
    suspend fun clearGroupMembers(groupId: String)

    @Transaction
    suspend fun saveGroupAtomically(
        speakerEntities: List<SpeakerEntity>,
        group: GroupEntity,
        members: List<GroupMemberEntity>
    ) {
        speakerEntities.forEach { upsertSpeaker(it) }
        upsertGroup(group)
        clearGroupMembers(group.groupId)
        upsertGroupMembers(members)
    }

    @Query("SELECT * FROM speaker_groups ORDER BY createdAtEpochMs DESC")
    fun observeGroups(): Flow<List<GroupEntity>>

    @Query("SELECT * FROM group_members WHERE groupId = :groupId ORDER BY orderIndex ASC")
    suspend fun getMembersForGroup(groupId: String): List<GroupMemberEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCalibrationSession(session: CalibrationSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEndpointStats(stats: List<CalibrationEndpointStatsEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertProbeMeasurements(probes: List<ProbeMeasurementEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSyncProfile(profile: SyncProfileEntity)

    @Query("SELECT * FROM sync_profiles ORDER BY createdAtEpochMs DESC")
    fun observeSyncProfiles(): Flow<List<SyncProfileEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChannelPreset(preset: ChannelPresetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMotionPreset(preset: MotionPresetEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPlaybackSession(session: PlaybackSessionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertCapabilityEvidence(evidence: CapabilityEvidenceEntity)

    @Query("SELECT * FROM capability_evidences")
    fun observeCapabilityEvidences(): Flow<List<CapabilityEvidenceEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDiagnosticEvent(event: DiagnosticEventEntity)

    @Query("SELECT * FROM diagnostic_events ORDER BY createdAtEpochMs DESC LIMIT 200")
    fun observeDiagnosticEvents(): Flow<List<DiagnosticEventEntity>>
}

@Database(
    entities = [
        SpeakerEntity::class,
        GroupEntity::class,
        GroupMemberEntity::class,
        CalibrationSessionEntity::class,
        CalibrationEndpointStatsEntity::class,
        ProbeMeasurementEntity::class,
        SyncProfileEntity::class,
        ChannelPresetEntity::class,
        MotionPresetEntity::class,
        PlaybackSessionEntity::class,
        CapabilityEvidenceEntity::class,
        DiagnosticEventEntity::class
    ],
    version = 3,
    exportSchema = true
)
abstract class AudioHubDatabase : RoomDatabase() {
    abstract fun dao(): AudioHubDao

    companion object {
        /** Explicit forward migration 1 -> 2 adding thermal & underrun telemetry index safety (§9.1). */
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_diagnostic_events_createdAtEpochMs ON diagnostic_events(createdAtEpochMs)"
                )
            }
        }

        /** Explicit forward migration 2 -> 3 adding per-speaker mute and 3-band EQ (Graves/Médios/Agudos). */
        val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE group_members ADD COLUMN muted INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE group_members ADD COLUMN eqBassDb REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE group_members ADD COLUMN eqMidDb REAL NOT NULL DEFAULT 0.0")
                db.execSQL("ALTER TABLE group_members ADD COLUMN eqTrebleDb REAL NOT NULL DEFAULT 0.0")
            }
        }

        @Volatile
        private var instance: AudioHubDatabase? = null

        fun getInstance(context: Context): AudioHubDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    AudioHubDatabase::class.java,
                    "slt_audio_hub.db"
                )
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                    .build()
                    .also { instance = it }
            }
    }
}

private val Context.sltPreferences by preferencesDataStore(name = "slt_audio_hub_prefs")

class UserPreferencesStore(private val context: Context) {
    private val keyDarkTheme = booleanPreferencesKey("dark_theme")
    private val keyReduceMotion = booleanPreferencesKey("reduce_motion")
    private val keyLanguageTag = stringPreferencesKey("language_tag")
    private val keyOnboardingDone = booleanPreferencesKey("onboarding_done")
    private val keyBackgroundHubEnabled = booleanPreferencesKey("background_hub_enabled")

    val darkThemeFlow: Flow<Boolean> = context.sltPreferences.data.map { it[keyDarkTheme] ?: true }
    val reduceMotionFlow: Flow<Boolean> = context.sltPreferences.data.map { it[keyReduceMotion] ?: false }
    val languageTagFlow: Flow<String> = context.sltPreferences.data.map { it[keyLanguageTag] ?: "pt-BR" }
    val onboardingDoneFlow: Flow<Boolean> = context.sltPreferences.data.map { it[keyOnboardingDone] ?: false }
    val backgroundHubEnabledFlow: Flow<Boolean> =
        context.sltPreferences.data.map { it[keyBackgroundHubEnabled] ?: false }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.sltPreferences.edit { it[keyDarkTheme] = enabled }
    }

    suspend fun setReduceMotion(enabled: Boolean) {
        context.sltPreferences.edit { it[keyReduceMotion] = enabled }
    }

    suspend fun setOnboardingDone(done: Boolean) {
        context.sltPreferences.edit { it[keyOnboardingDone] = done }
    }

    suspend fun setBackgroundHubEnabled(enabled: Boolean) {
        context.sltPreferences.edit { it[keyBackgroundHubEnabled] = enabled }
    }
}

@Serializable
data class VersionedDiagnosticExport(
    val schemaVersion: Int = 2,
    val generatedAtIso: String,
    val deviceManufacturer: String,
    val deviceModel: String,
    val androidRelease: String,
    val sdkInt: Int,
    val redactedFingerprint: String,
    val capabilities: CapabilitySnapshot,
    val experiments: List<BenchExperimentRecord>,
    val syncProfiles: List<SyncProfileModel>
)

/**
 * Redacted local JSON and Markdown diagnostic report builder (§3.1, §9.1, §11).
 */
object DiagnosticReportExporter {
    private val prettyJson = Json {
        prettyPrint = true
        encodeDefaults = true
    }

    fun toRedactedJson(export: VersionedDiagnosticExport): String =
        RedactionPolicy.redactFreeText(prettyJson.encodeToString(export), redact = true)

    fun toRedactedMarkdown(export: VersionedDiagnosticExport): String = buildString {
        appendLine("# Relatório de Diagnóstico — SLT Audio Hub")
        appendLine()
        appendLine("- **Schema:** v${export.schemaVersion}")
        appendLine("- **Gerado em:** ${export.generatedAtIso}")
        appendLine("- **Aparelho:** ${export.deviceManufacturer} ${export.deviceModel}")
        appendLine("- **Android:** ${export.androidRelease} (API ${export.sdkInt})")
        appendLine("- **Fingerprint (redigido):** `${export.redactedFingerprint}`")
        appendLine("- **Gate G1 (Compartilhamento):** ${if (export.capabilities.isGateG1Passed) "PASS (VERIFIED)" else "PENDENTE / NOT_TESTED"}")
        appendLine("- **Gate G2 (Isolamento Fan-out):** ${if (export.capabilities.isGateG2Passed) "PASS (VERIFIED)" else "PENDENTE / UNVERIFIED"}")
        appendLine()
        appendLine("## Capacidades Registradas")
        appendLine("| Capacidade | Estado | Origem | Limite |")
        appendLine("|---|---|---|---|")
        export.capabilities.entries.values.forEach { entry ->
            appendLine("| `${entry.key.name}` | `${entry.state.name}` | ${RedactionPolicy.redactFreeText(entry.evidenceSource)} | ${entry.numericLimit ?: "-"} |")
        }
        appendLine()
        appendLine("## Matriz de Experimentos (T0–T10)")
        appendLine("| Teste | Veredito | Notas |")
        appendLine("|---|---|---|")
        export.experiments.forEach { exp ->
            appendLine("| **${exp.experiment.code}** — ${exp.experiment.titlePt} | `${exp.verdict.name}` | ${RedactionPolicy.redactFreeText(exp.notes)} |")
        }
    }
}
