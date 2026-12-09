package br.com.smellsliketech.audiohub.multi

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
import br.com.smellsliketech.audiohub.MainActivity
import br.com.smellsliketech.audiohub.R

/**
 * Mantém o envio para as caixas funcionando com a tela apagada: serviço em primeiro plano
 * (mediaPlayback), CPU acordada e Wi-Fi em modo de baixa latência enquanto toca.
 */
class MultiSpeakerService : Service() {
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            MultiSpeakerController.init(applicationContext)
            MultiSpeakerController.stop()
            stopSelfAndRelease()
            return START_NOT_STICKY
        }
        ensureChannel()
        val startingCapture = intent?.action == ACTION_START_CAPTURE
        val foregroundType = if (startingCapture) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
        } else {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
        }
        ServiceCompat.startForeground(this, NOTIFICATION_ID, buildNotification(), foregroundType)
        acquireLocks()
        if (startingCapture) {
            val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
            val data = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(EXTRA_RESULT_DATA, Intent::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(EXTRA_RESULT_DATA)
            }
            if (data == null) {
                stopSelfAndRelease()
            } else {
                MultiSpeakerController.init(applicationContext)
                MultiSpeakerController.startExternalCapture(resultCode, data)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        if (MultiSpeakerController.state.value.captureActive) MultiSpeakerController.stopExternalCapture()
        releaseLocks()
        super.onDestroy()
    }

    private fun stopSelfAndRelease() {
        releaseLocks()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun acquireLocks() {
        if (wakeLock == null) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "SltAudioHub:MultiSpeaker").apply {
                setReferenceCounted(false)
                acquire(6 * 60 * 60 * 1000L)
            }
        }
        if (wifiLock == null) {
            val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
            wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_LOW_LATENCY, "SltAudioHub:MultiSpeaker").apply {
                setReferenceCounted(false)
                acquire()
            }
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
                .setName("Multicaixas Wi-Fi")
                .setDescription("Mostra quando a música está sendo enviada para as caixas.")
                .build()
        )
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 300,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stop = PendingIntent.getService(
            this, 301,
            Intent(this, MultiSpeakerService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(if (MultiSpeakerController.state.value.captureActive) "Multicaixas · captura autorizada" else "Multicaixas Wi-Fi tocando")
            .setContentText(
                if (MultiSpeakerController.state.value.captureActive) "Áudio permitido de outros apps sendo enviado aos SLT Receivers."
                else "A música está sendo enviada para as caixas."
            )
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(open)
            .addAction(0, "Parar", stop)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "slt_multi_speaker"
        private const val NOTIFICATION_ID = 4310
        private const val ACTION_STOP = "br.com.smellsliketech.audiohub.action.MULTI_STOP"
        private const val ACTION_START_CAPTURE = "br.com.smellsliketech.audiohub.action.MULTI_START_CAPTURE"
        private const val EXTRA_RESULT_CODE = "capture_result_code"
        private const val EXTRA_RESULT_DATA = "capture_result_data"

        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, MultiSpeakerService::class.java))
            }
        }

        fun startCapture(context: Context, resultCode: Int, data: Intent) {
            val intent = Intent(context, MultiSpeakerService::class.java)
                .setAction(ACTION_START_CAPTURE)
                .putExtra(EXTRA_RESULT_CODE, resultCode)
                .putExtra(EXTRA_RESULT_DATA, data)
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, MultiSpeakerService::class.java)) }
        }
    }
}
