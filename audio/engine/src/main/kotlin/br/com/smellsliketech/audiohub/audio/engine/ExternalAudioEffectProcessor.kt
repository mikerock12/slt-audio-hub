package br.com.smellsliketech.audiohub.audio.engine

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.audiofx.AudioEffect
import android.media.audiofx.DynamicsProcessing
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import br.com.smellsliketech.audiohub.core.model.GroupMemberConfig
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import br.com.smellsliketech.audiohub.core.model.SpeakerRoleModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.concurrent.ConcurrentHashMap

data class ExternalEffectsSnapshot(
    val isMonitoring: Boolean = false,
    val bypassEnabled: Boolean = false,
    val activeExternalPlaybackCount: Int = 0,
    val attachedSessionIds: List<Int> = emptyList(),
    val attachedPackages: List<String> = emptyList(),
    val lastAppliedSummaryPt: String = "Aguardando sessões de players externos (Spotify, Deezer, YouTube Music...)"
)

/**
 * Applies the active SLT Audio Hub EQ (Graves 110 Hz / Médios 1.1 kHz / Agudos 5.5 kHz),
 * trim gain, stereo L/R balance, and < 0 dBFS safety limiter to external Android media players
 * (Spotify, Deezer, YouTube Music, VLC, local player, etc.) via official public `DynamicsProcessing`
 * + `ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION` + `AudioManager.AudioPlaybackCallback` without
 * requesting audio focus (never pausing external players) and without hidden APIs or DRM bypass.
 */
class ExternalAudioEffectProcessor(context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private data class AttachedSession(
        val sessionId: Int,
        val packageName: String,
        val processor: DynamicsProcessing
    )

    private val sessions = ConcurrentHashMap<Int, AttachedSession>()

    @Volatile
    private var monitoring = false

    @Volatile
    private var bypass = false

    @Volatile
    private var currentGroup: SpeakerGroup? = null

    private val _snapshot = MutableStateFlow(ExternalEffectsSnapshot())
    val snapshot: StateFlow<ExternalEffectsSnapshot> = _snapshot.asStateFlow()

    private val playbackCallback = object : AudioManager.AudioPlaybackCallback() {
        override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) {
            val mediaCount = configs.orEmpty().count { cfg ->
                val usage = cfg.audioAttributes.usage
                usage == AudioAttributes.USAGE_MEDIA || usage == AudioAttributes.USAGE_GAME
            }
            publishSnapshot(activePlaybackCount = mediaCount)
        }
    }

    private val sessionReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            if (action != AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION &&
                action != AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION
            ) {
                return
            }
            val sessionId = intent.getIntExtra(AudioEffect.EXTRA_AUDIO_SESSION, AudioEffect.ERROR)
            if (sessionId <= 0) return
            val pkg = intent.getStringExtra(AudioEffect.EXTRA_PACKAGE_NAME) ?: "app.externo"
            if (action == AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION) {
                attachToAudioSession(sessionId, pkg)
            } else {
                detachFromAudioSession(sessionId)
            }
        }
    }

    fun startMonitoring() {
        if (monitoring) return
        monitoring = true
        val filter = IntentFilter().apply {
            addAction(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION)
            addAction(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION)
        }
        // RECEIVER_EXPORTED is required on Android 14+ (targetSdk 35) so external apps
        // (Spotify, Deezer, YouTube Music, etc.) can broadcast official AudioEffect session intents.
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                sessionReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
            )
        }
        runCatching {
            audioManager.registerAudioPlaybackCallback(playbackCallback, mainHandler)
        }
        val initialActive = runCatching {
            audioManager.activePlaybackConfigurations.count { cfg ->
                val u = cfg.audioAttributes.usage
                u == AudioAttributes.USAGE_MEDIA || u == AudioAttributes.USAGE_GAME
            }
        }.getOrDefault(0)
        publishSnapshot(activePlaybackCount = initialActive)
    }

    fun stopMonitoringAndReleaseAll() {
        if (monitoring) {
            monitoring = false
            runCatching { appContext.unregisterReceiver(sessionReceiver) }
            runCatching { audioManager.unregisterAudioPlaybackCallback(playbackCallback) }
        }
        sessions.values.forEach { attached ->
            runCatching { attached.processor.enabled = false }
            runCatching { attached.processor.release() }
        }
        sessions.clear()
        publishSnapshot(activePlaybackCount = 0)
    }

    fun setBypass(enabled: Boolean) {
        bypass = enabled
        applyGroupTuningToAllSessions()
        publishSnapshot()
    }

    fun updateActiveGroupTuning(group: SpeakerGroup?) {
        currentGroup = group
        applyGroupTuningToAllSessions()
        publishSnapshot()
    }

    /**
     * Attaches `DynamicsProcessing` to an active playback `audioSessionId` (external app or local ExoPlayer).
     */
    fun attachToAudioSession(sessionId: Int, packageName: String) {
        if (sessionId <= 0) return
        if (sessions.containsKey(sessionId)) {
            applyGroupTuningToSession(sessions[sessionId]!!)
            publishSnapshot()
            return
        }
        val dp = runCatching {
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                /* channelCount = */ 2,
                /* preEqInUse = */ true,
                /* preEqBandCount = */ 3,
                /* mbcInUse = */ false,
                /* mbcBandCount = */ 0,
                /* postEqInUse = */ false,
                /* postEqBandCount = */ 0,
                /* limiterInUse = */ true
            ).build()
            DynamicsProcessing(0, sessionId, config).apply {
                val limiter = DynamicsProcessing.Limiter(
                    /* inUse = */ true,
                    /* enabled = */ true,
                    /* linkGroup = */ 0,
                    /* attackTime = */ 1.5f,
                    /* releaseTime = */ 60f,
                    /* ratio = */ 10f,
                    /* threshold = */ -0.3f,
                    /* postGain = */ 0f
                )
                setLimiterAllChannelsTo(limiter)
                enabled = !bypass
            }
        }.getOrNull() ?: return

        val entry = AttachedSession(sessionId, packageName, dp)
        sessions[sessionId] = entry
        applyGroupTuningToSession(entry)
        publishSnapshot()
    }

    fun detachFromAudioSession(sessionId: Int) {
        sessions.remove(sessionId)?.let { entry ->
            runCatching { entry.processor.enabled = false }
            runCatching { entry.processor.release() }
        }
        publishSnapshot()
    }

    private fun applyGroupTuningToAllSessions() {
        sessions.values.forEach { applyGroupTuningToSession(it) }
    }

    private fun applyGroupTuningToSession(entry: AttachedSession) {
        val group = currentGroup
        val members = group?.members.orEmpty()

        val leftMember: GroupMemberConfig? =
            members.firstOrNull { it.role == SpeakerRoleModel.LEFT } ?: members.firstOrNull()
        val rightMember: GroupMemberConfig? =
            members.firstOrNull { it.role == SpeakerRoleModel.RIGHT }
                ?: members.getOrNull(1)
                ?: leftMember

        // In PARTY_MIRROR (shared stereo stream), average active unmuted members across L & R;
        // when Left/Right roles are assigned, apply Left member to channel 0 and Right member to channel 1.
        val isSplitLR = members.any { it.role == SpeakerRoleModel.LEFT } &&
            members.any { it.role == SpeakerRoleModel.RIGHT }

        val ch0Params = if (isSplitLR && leftMember != null) {
            ChannelTuning.fromMember(leftMember)
        } else {
            ChannelTuning.averageOf(members)
        }
        val ch1Params = if (isSplitLR && rightMember != null) {
            ChannelTuning.fromMember(rightMember)
        } else {
            ChannelTuning.averageOf(members)
        }

        runCatching {
            entry.processor.enabled = !bypass
            if (!bypass) {
                applyChannelToDynamics(entry.processor, 0, ch0Params)
                applyChannelToDynamics(entry.processor, 1, ch1Params)
            }
        }
    }

    private fun applyChannelToDynamics(dp: DynamicsProcessing, channelIndex: Int, tuning: ChannelTuning) {
        val eq = DynamicsProcessing.Eq(/* inUse = */ true, /* enabled = */ true, /* bandCount = */ 3)
        eq.setBand(0, DynamicsProcessing.EqBand(true, 220f, tuning.bassDb.coerceIn(-12f, 12f)))
        eq.setBand(1, DynamicsProcessing.EqBand(true, 2_800f, tuning.midDb.coerceIn(-12f, 12f)))
        eq.setBand(2, DynamicsProcessing.EqBand(true, 20_000f, tuning.trebleDb.coerceIn(-12f, 12f)))
        dp.setPreEqByChannelIndex(channelIndex, eq)
        dp.setInputGainbyChannel(channelIndex, tuning.gainDb.coerceIn(-48f, 6f))
    }

    private data class ChannelTuning(
        val gainDb: Float,
        val bassDb: Float,
        val midDb: Float,
        val trebleDb: Float
    ) {
        companion object {
            fun fromMember(m: GroupMemberConfig): ChannelTuning = ChannelTuning(
                gainDb = if (m.muted) -48f else m.trimGainDb,
                bassDb = m.eqBassDb,
                midDb = m.eqMidDb,
                trebleDb = m.eqTrebleDb
            )

            fun averageOf(members: List<GroupMemberConfig>): ChannelTuning {
                if (members.isEmpty()) return ChannelTuning(0f, 0f, 0f, 0f)
                val active = members.filter { !it.muted }
                if (active.isEmpty()) return ChannelTuning(-48f, 0f, 0f, 0f)
                return ChannelTuning(
                    gainDb = active.map { it.trimGainDb }.average().toFloat(),
                    bassDb = active.map { it.eqBassDb }.average().toFloat(),
                    midDb = active.map { it.eqMidDb }.average().toFloat(),
                    trebleDb = active.map { it.eqTrebleDb }.average().toFloat()
                )
            }
        }
    }

    private fun publishSnapshot(activePlaybackCount: Int = _snapshot.value.activeExternalPlaybackCount) {
        val attachedList = sessions.values.toList()
        val pkgs = attachedList.map { it.packageName }.distinct()
        val summary = when {
            !monitoring -> "Monitoramento de players externos desativado."
            bypass -> "Central ativa em 2º plano (Bypass de EQ/efeitos ativado)."
            attachedList.isNotEmpty() ->
                "DSP/EQ ativo em ${attachedList.size} sessão(ões): ${pkgs.joinToString(", ")}."
            activePlaybackCount > 0 ->
                "$activePlaybackCount player(s) ativo(s) detectado(s) no sistema (áudio roteado via Bluetooth/OEM; DSP aplicado automaticamente quando o player expõe sessão de efeito)."
            else ->
                "Central ativa em 2º plano aguardando reprodução no YouTube, Spotify, Deezer ou player local."
        }
        _snapshot.value = ExternalEffectsSnapshot(
            isMonitoring = monitoring,
            bypassEnabled = bypass,
            activeExternalPlaybackCount = activePlaybackCount,
            attachedSessionIds = attachedList.map { it.sessionId },
            attachedPackages = pkgs,
            lastAppliedSummaryPt = summary
        )
    }
}
