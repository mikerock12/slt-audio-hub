package br.com.smellsliketech.audiohub

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import br.com.smellsliketech.audiohub.audio.engine.ExternalAudioEffectProcessor
import br.com.smellsliketech.audiohub.core.model.BackgroundHubStatus
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import br.com.smellsliketech.audiohub.core.platform.PlatformAudioInspector
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Process-scoped coordinator shared between [AudioHubViewModel] and [AudioHubBackgroundService]
 * so Bluetooth route monitoring, active speaker group configuration, and external player
 * `DynamicsProcessing` effects keep running seamlessly even after the user leaves the app
 * to use YouTube, Spotify, Deezer, or any other media player.
 */
object AudioHubServiceCoordinator {

    private val lock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    @Volatile
    private var initialized = false

    lateinit var inspector: PlatformAudioInspector
        private set

    lateinit var externalEffects: ExternalAudioEffectProcessor
        private set

    private val _serviceRunning = MutableStateFlow(false)
    private val _activeGroup = MutableStateFlow<SpeakerGroup?>(null)
    val activeGroupSnapshot: StateFlow<SpeakerGroup?> = _activeGroup.asStateFlow()

    private val _backgroundStatus = MutableStateFlow(BackgroundHubStatus())
    val backgroundStatus: StateFlow<BackgroundHubStatus> = _backgroundStatus.asStateFlow()

    fun ensureInitialized(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val appCtx = context.applicationContext
            inspector = PlatformAudioInspector(appCtx)
            externalEffects = ExternalAudioEffectProcessor(appCtx)
            inspector.startObserving()
            initialized = true

            scope.launch {
                combine(
                    _serviceRunning,
                    inspector.speakers,
                    externalEffects.snapshot,
                    _activeGroup
                ) { running, speakers, fx, group ->
                    val connectedBt = speakers.count { it.isConnected }
                    val activeRoutes = speakers.count { it.isActiveOutputRoute }
                    val groupLabel = group?.name ?: "Sem grupo"
                    val summary = if (!running) {
                        "Central em 2º plano desativada ($connectedBt caixa(s) Bluetooth conectada(s))."
                    } else if (fx.bypassEnabled) {
                        "2º plano ativo ($groupLabel · $connectedBt conectada(s)) — EQ em Bypass."
                    } else if (fx.attachedSessionIds.isNotEmpty()) {
                        "2º plano ativo ($groupLabel · $connectedBt conectada(s)) — EQ aplicado em ${fx.attachedPackages.joinToString(", ")}."
                    } else if (fx.activeExternalPlaybackCount > 0) {
                        "2º plano ativo ($groupLabel · $connectedBt conectada(s)) — ${fx.activeExternalPlaybackCount} player(s) externo(s) reproduzindo."
                    } else {
                        "2º plano ativo ($groupLabel · $connectedBt conectada(s)) — pronto para YouTube, Spotify, Deezer."
                    }
                    BackgroundHubStatus(
                        isRunningInBackground = running,
                        externalAppsModeEnabled = running,
                        bypassExternalEffects = fx.bypassEnabled,
                        connectedBluetoothCount = connectedBt,
                        activeOutputRouteCount = activeRoutes,
                        activeExternalPlayersCount = fx.activeExternalPlaybackCount,
                        attachedEffectSessionsCount = fx.attachedSessionIds.size,
                        attachedPackages = fx.attachedPackages,
                        statusSummaryPt = summary
                    )
                }.collect { status ->
                    _backgroundStatus.value = status
                }
            }
        }
    }

    fun updateActiveGroup(group: SpeakerGroup?) {
        _activeGroup.value = group
        if (initialized) {
            externalEffects.updateActiveGroupTuning(group)
        }
    }

    fun startBackgroundHub(context: Context, group: SpeakerGroup?) {
        ensureInitialized(context)
        updateActiveGroup(group)
        val intent = Intent(context.applicationContext, AudioHubBackgroundService::class.java).apply {
            action = AudioHubBackgroundService.ACTION_START_BACKGROUND
        }
        ContextCompat.startForegroundService(context.applicationContext, intent)
    }

    fun stopBackgroundHub(context: Context) {
        if (!initialized) return
        externalEffects.stopMonitoringAndReleaseAll()
        _serviceRunning.value = false
        val intent = Intent(context.applicationContext, AudioHubBackgroundService::class.java).apply {
            action = AudioHubBackgroundService.ACTION_STOP_BACKGROUND
        }
        runCatching { context.applicationContext.stopService(intent) }
    }

    fun toggleExternalEffectsBypass() {
        if (!initialized) return
        val next = !externalEffects.snapshot.value.bypassEnabled
        externalEffects.setBypass(next)
    }

    internal fun onServiceStarted() {
        if (!initialized) return
        inspector.startObserving()
        inspector.refreshSnapshot("BackgroundService:start")
        externalEffects.startMonitoring()
        externalEffects.updateActiveGroupTuning(_activeGroup.value)
        _serviceRunning.value = true
    }

    internal fun onServiceStopped() {
        if (!initialized) return
        externalEffects.stopMonitoringAndReleaseAll()
        _serviceRunning.value = false
    }
}
