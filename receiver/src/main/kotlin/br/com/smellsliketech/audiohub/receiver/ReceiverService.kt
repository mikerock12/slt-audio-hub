package br.com.smellsliketech.audiohub.receiver

import android.app.Notification
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationChannelCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import br.com.smellsliketech.audiohub.audio.lan.LanReceiverEngine
import br.com.smellsliketech.audiohub.audio.lan.LanNetworkWatcher
import br.com.smellsliketech.audiohub.audio.lan.LanServiceAdvertiser
import br.com.smellsliketech.audiohub.audio.lan.lanSocketBinder
import br.com.smellsliketech.audiohub.audio.lan.localLanNetwork
import br.com.smellsliketech.audiohub.audio.lan.ReceiverStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Mantém o SLT Receiver ouvindo a rede e tocando com a tela apagada.
 */
class ReceiverService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var engine: LanReceiverEngine? = null
    private var advertiser: LanServiceAdvertiser? = null
    private var statusJob: Job? = null
    private var networkWatcher: LanNetworkWatcher? = null
    private var boundNetwork: android.net.Network? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown()
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel()
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        if (engine == null) {
            val prefs = ReceiverPrefs(this)
            startEngine()
            advertiser = LanServiceAdvertiser(this).also { it.register(prefs.deviceName) }
            acquireLocks()
            networkWatcher = LanNetworkWatcher(this) {
                // A rede Wi-Fi mudou: reabre a porta presa à rede nova.
                scope.launch {
                    kotlinx.coroutines.delay(500)
                    if (engine != null && localLanNetwork(this@ReceiverService) != boundNetwork) restartEngine()
                }
            }.also { it.start() }
        }
        _running.value = true
        return START_STICKY
    }

    override fun onDestroy() {
        shutdown()
        scope.cancel()
        super.onDestroy()
    }

    private fun startEngine() {
        val prefs = ReceiverPrefs(this)
        boundNetwork = localLanNetwork(this)
        val e = LanReceiverEngine(prefs.pairingCode, prefs.deviceName, lanSocketBinder(this))
        engine = e
        e.start()
        statusJob = scope.launch { e.status.collect { _status.value = it } }
    }

    private fun restartEngine() {
        statusJob?.cancel()
        val old = engine
        engine = null
        Thread {
            old?.stop()
            scope.launch { if (_running.value) startEngine() }
        }.start()
    }

    private fun shutdown() {
        networkWatcher?.stop()
        networkWatcher = null
        statusJob?.cancel()
        statusJob = null
        advertiser?.unregister()
        advertiser = null
        val e = engine
        engine = null
        // Encerrar o motor espera as threads de rede: faz fora da thread principal.
        if (e != null) Thread { e.stop() }.start()
        releaseLocks()
        _status.value = ReceiverStatus()
        _running.value = false
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    }

    private fun acquireLocks() {
        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SltReceiver:Playback").apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L)
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            @Suppress("DEPRECATION")
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm.createWifiLock(mode, "SltReceiver:Playback").apply {
            setReferenceCounted(false)
            acquire()
        }
    }

    private fun releaseLocks() {
        wakeLock?.let { if (it.isHeld) it.release() }
        wakeLock = null
        wifiLock?.let { if (it.isHeld) it.release() }
        wifiLock = null
    }

    private fun ensureChannel() {
        NotificationManagerCompat.from(this).createNotificationChannel(
            NotificationChannelCompat.Builder(CHANNEL_ID, NotificationManagerCompat.IMPORTANCE_LOW)
                .setName("SLT Receiver")
                .setDescription("Mostra quando este aparelho está recebendo música do SLT Audio Hub.")
                .build()
        )
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 200,
            Intent(this, ReceiverMainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 201,
            Intent(this, ReceiverService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle("SLT Receiver ativo")
            .setContentText("Pronto para tocar a música enviada pelo SLT Audio Hub.")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(0, "Encerrar", stop)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "slt_receiver"
        private const val NOTIFICATION_ID = 5320
        private const val ACTION_STOP = "br.com.smellsliketech.audiohub.receiver.STOP"

        private val _status = MutableStateFlow(ReceiverStatus())
        val status: StateFlow<ReceiverStatus> = _status.asStateFlow()

        private val _running = MutableStateFlow(false)
        val running: StateFlow<Boolean> = _running.asStateFlow()

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ReceiverService::class.java))
        }

        fun stop(context: Context) {
            context.startService(Intent(context, ReceiverService::class.java).setAction(ACTION_STOP))
        }
    }
}

/** Código de pareamento e nome deste receptor, guardados no aparelho. */
class ReceiverPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("slt_receiver", Context.MODE_PRIVATE)

    val pairingCode: String
        get() = prefs.getString(KEY_CODE, null) ?: newCode().also { prefs.edit().putString(KEY_CODE, it).apply() }

    var deviceName: String
        get() = prefs.getString(KEY_NAME, null) ?: defaultName()
        set(value) {
            prefs.edit().putString(KEY_NAME, value.trim().take(40).ifEmpty { defaultName() }).apply()
        }

    fun regenerateCode(): String = newCode().also { prefs.edit().putString(KEY_CODE, it).apply() }

    private fun newCode(): String = (java.security.SecureRandom().nextInt(900_000) + 100_000).toString()

    private fun defaultName(): String = "SLT Receiver ${Build.MODEL}".take(40)

    private companion object {
        const val KEY_CODE = "pairing_code"
        const val KEY_NAME = "device_name"
    }
}
