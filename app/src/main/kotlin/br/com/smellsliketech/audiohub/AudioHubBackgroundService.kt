package br.com.smellsliketech.audiohub

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import br.com.smellsliketech.audiohub.core.model.BackgroundHubStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Persistent foreground service (`mediaPlayback`) keeping SLT Audio Hub alive in the background
 * on Android / HyperOS while the user plays music from YouTube, Spotify, Deezer, or any other app.
 * - Never requests `AUDIOFOCUS_GAIN` so external players are never paused or interrupted.
 * - Monitors Bluetooth A2DP / LE Audio routes continuously and applies configured EQ/Limiter via
 *   [AudioHubServiceCoordinator.externalEffects] (`DynamicsProcessing`).
 */
class AudioHubBackgroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var statusObserverJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        AudioHubServiceCoordinator.ensureInitialized(applicationContext)
        ensureNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_BACKGROUND -> {
                AudioHubServiceCoordinator.onServiceStopped()
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_TOGGLE_BYPASS -> {
                AudioHubServiceCoordinator.toggleExternalEffectsBypass()
                updateNotification(AudioHubServiceCoordinator.backgroundStatus.value)
                return START_STICKY
            }
            else -> {
                AudioHubServiceCoordinator.onServiceStarted()
                val initial = AudioHubServiceCoordinator.backgroundStatus.value
                ServiceCompat.startForeground(
                    this,
                    NOTIFICATION_ID,
                    buildNotification(initial),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
                observeStatusUpdates()
                return START_STICKY
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        statusObserverJob?.cancel()
        serviceScope.cancel()
        AudioHubServiceCoordinator.onServiceStopped()
        super.onDestroy()
    }

    private fun observeStatusUpdates() {
        if (statusObserverJob != null) return
        statusObserverJob = serviceScope.launch {
            AudioHubServiceCoordinator.backgroundStatus.collect { status ->
                if (status.isRunningInBackground) {
                    updateNotification(status)
                }
            }
        }
    }

    private fun updateNotification(status: BackgroundHubStatus) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        runCatching { nm.notify(NOTIFICATION_ID, buildNotification(status)) }
    }

    private fun buildNotification(status: BackgroundHubStatus): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openAppPending = PendingIntent.getActivity(
            this,
            100,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val toggleBypassIntent = Intent(this, AudioHubBackgroundService::class.java).apply {
            action = ACTION_TOGGLE_BYPASS
        }
        val toggleBypassPending = PendingIntent.getService(
            this,
            101,
            toggleBypassIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, AudioHubBackgroundService::class.java).apply {
            action = ACTION_STOP_BACKGROUND
        }
        val stopPending = PendingIntent.getService(
            this,
            102,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val groupName = AudioHubServiceCoordinator.activeGroupSnapshot.value?.name ?: "Central Multicaixas"
        val title = "SLT Audio Hub Ativo · $groupName"
        val bypassLabel = if (status.bypassExternalEffects) "Reativar EQ" else "Bypass EQ"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(status.statusSummaryPt)
            .setStyle(NotificationCompat.BigTextStyle().bigText(status.statusSummaryPt))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(openAppPending)
            .addAction(0, bypassLabel, toggleBypassPending)
            .addAction(0, "Parar 2º Plano", stopPending)
            .build()
    }

    private fun ensureNotificationChannel() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val channel = NotificationChannel(
            CHANNEL_ID,
            "SLT Audio Hub — Operação em Segundo Plano",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Mantém o gerenciamento Bluetooth e os ajustes de som ativos enquanto você usa YouTube, Spotify ou Deezer."
            setShowBadge(false)
        }
        nm.createNotificationChannel(channel)
    }

    companion object {
        const val ACTION_START_BACKGROUND = "br.com.smellsliketech.audiohub.action.START_BACKGROUND"
        const val ACTION_STOP_BACKGROUND = "br.com.smellsliketech.audiohub.action.STOP_BACKGROUND"
        const val ACTION_TOGGLE_BYPASS = "br.com.smellsliketech.audiohub.action.TOGGLE_BYPASS"

        private const val CHANNEL_ID = "slt_hub_background"
        private const val NOTIFICATION_ID = 4102
    }
}
