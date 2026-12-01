package br.com.smellsliketech.audiohub.core.platform

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.MediaRouter2
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import br.com.smellsliketech.audiohub.core.model.CapabilityKey
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.CapabilityState
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.RedactionPolicy
import br.com.smellsliketech.audiohub.core.model.RouteStatus
import br.com.smellsliketech.audiohub.core.model.SpeakerDevice
import br.com.smellsliketech.audiohub.core.model.TransportKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicLong

/**
 * Runtime permission helper aligned with Android 12+ (`minSdk 31`) rules (§10):
 * - Requests BLUETOOTH_CONNECT & BLUETOOTH_SCAN in context without asking for fine location.
 * - Requests RECORD_AUDIO only when starting SLT Sync calibration or authorized capture.
 * - Requests POST_NOTIFICATIONS on Android 13+ when activating persistent background mode.
 */
object PermissionHelper {
    fun requiredBluetoothPermissions(): List<String> = listOf(
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_SCAN
    )

    fun hasBluetoothConnect(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.BLUETOOTH_CONNECT
        ) == PackageManager.PERMISSION_GRANTED

    fun hasRecordAudio(context: Context): Boolean =
        ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED

    fun hasPostNotifications(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    fun missingPermissions(context: Context, required: List<String>): List<String> =
        required.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }

    fun bluetoothSettingsIntent(): Intent =
        Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Observes real Android audio routes, bonded AND connected Bluetooth A2DP / LE Audio speakers
 * via official public `BluetoothProfile` proxies + BroadcastReceivers + `AudioManager`,
 * built-in microphone availability (`TYPE_BUILTIN_MIC`), and thermal headroom without hidden reflection (§2, §3.1, §10, §11).
 */
class PlatformAudioInspector(private val context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val mainHandler = Handler(Looper.getMainLooper())

    private val routeGenerationCounter = AtomicLong(1L)

    private val _speakers = MutableStateFlow<List<SpeakerDevice>>(emptyList())
    val speakers: StateFlow<List<SpeakerDevice>> = _speakers.asStateFlow()

    private val _reportedOutputRoutes = MutableStateFlow<List<RouteStatus>>(emptyList())
    val reportedOutputRoutes: StateFlow<List<RouteStatus>> = _reportedOutputRoutes.asStateFlow()

    private val _capabilities = MutableStateFlow(CapabilitySnapshot())
    val capabilities: StateFlow<CapabilitySnapshot> = _capabilities.asStateFlow()

    private val _thermalStatus = MutableStateFlow(0)
    val thermalStatus: StateFlow<Int> = _thermalStatus.asStateFlow()

    @Volatile
    private var a2dpProxy: BluetoothProfile? = null

    @Volatile
    private var leAudioProxy: BluetoothProfile? = null

    private var a2dpProxyRequested = false
    private var leAudioProxyRequested = false

    private val profileServiceListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) {
            if (profile == BluetoothProfile.A2DP) {
                a2dpProxy = proxy
                bumpRouteGenerationAndRefresh("BluetoothProfile.A2DP:connected")
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && profile == BluetoothProfile.LE_AUDIO) {
                leAudioProxy = proxy
                bumpRouteGenerationAndRefresh("BluetoothProfile.LE_AUDIO:connected")
            }
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                a2dpProxy = null
                a2dpProxyRequested = false
                bumpRouteGenerationAndRefresh("BluetoothProfile.A2DP:disconnected")
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && profile == BluetoothProfile.LE_AUDIO) {
                leAudioProxy = null
                leAudioProxyRequested = false
                bumpRouteGenerationAndRefresh("BluetoothProfile.LE_AUDIO:disconnected")
            }
        }
    }

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            bumpRouteGenerationAndRefresh("BT:$action")
        }
    }

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            bumpRouteGenerationAndRefresh("AudioDeviceCallback:onAdded")
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            bumpRouteGenerationAndRefresh("AudioDeviceCallback:onRemoved")
        }
    }

    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        _thermalStatus.value = status
    }

    private var started = false

    fun startObserving() {
        if (started) return
        started = true
        audioManager.registerAudioDeviceCallback(deviceCallback, mainHandler)
        powerManager?.addThermalStatusListener(appContext.mainExecutor, thermalListener)
        registerBluetoothBroadcastReceiver()
        ensureProfileProxiesIfPermitted()
        refreshSnapshot("Inicializacao")
    }

    fun stopObserving() {
        if (!started) return
        started = false
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        runCatching { powerManager?.removeThermalStatusListener(thermalListener) }
        runCatching { appContext.unregisterReceiver(bluetoothStateReceiver) }
        closeProfileProxies()
    }

    private fun registerBluetoothBroadcastReceiver() {
        val filter = IntentFilter().apply {
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                addAction("android.bluetooth.action.LE_AUDIO_CONNECTION_STATE_CHANGED")
            }
        }
        runCatching {
            ContextCompat.registerReceiver(
                appContext,
                bluetoothStateReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun ensureProfileProxiesIfPermitted() {
        if (!PermissionHelper.hasBluetoothConnect(appContext)) return
        val adapter = bluetoothManager?.adapter ?: return
        if (!adapter.isEnabled) return

        if (a2dpProxy == null && !a2dpProxyRequested) {
            a2dpProxyRequested = runCatching {
                adapter.getProfileProxy(appContext, profileServiceListener, BluetoothProfile.A2DP)
            }.getOrDefault(false)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && leAudioProxy == null && !leAudioProxyRequested) {
            leAudioProxyRequested = runCatching {
                adapter.getProfileProxy(appContext, profileServiceListener, BluetoothProfile.LE_AUDIO)
            }.getOrDefault(false)
        }
    }

    private fun closeProfileProxies() {
        val adapter = bluetoothManager?.adapter
        a2dpProxy?.let { proxy ->
            runCatching { adapter?.closeProfileProxy(BluetoothProfile.A2DP, proxy) }
        }
        a2dpProxy = null
        a2dpProxyRequested = false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            leAudioProxy?.let { proxy ->
                runCatching { adapter?.closeProfileProxy(BluetoothProfile.LE_AUDIO, proxy) }
            }
        }
        leAudioProxy = null
        leAudioProxyRequested = false
    }

    /**
     * Opens the official Android 14+ / HyperOS System Media Output Switcher (where Dual Audio /
     * multi-speaker simultaneous checkboxes and per-speaker Bluetooth volume sliders live),
     * falling back cleanly to system Media Output panel or Bluetooth settings.
     */
    fun openSystemMediaOutputSwitcher(uiContext: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            val opened = runCatching {
                MediaRouter2.getInstance(appContext).showSystemOutputSwitcher()
            }.getOrDefault(false)
            if (opened) return true
        }
        val mediaOutputPanel = Intent("com.android.settings.panel.action.MEDIA_OUTPUT")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val canResolvePanel = runCatching {
            mediaOutputPanel.resolveActivity(appContext.packageManager) != null
        }.getOrDefault(false)
        if (canResolvePanel) {
            val launched = runCatching {
                uiContext.startActivity(mediaOutputPanel)
                true
            }.getOrDefault(false)
            if (launched) return true
        }
        return runCatching {
            uiContext.startActivity(PermissionHelper.bluetoothSettingsIntent())
            true
        }.getOrDefault(false)
    }

    fun currentRouteGeneration(): Long = routeGenerationCounter.get()

    private fun bumpRouteGenerationAndRefresh(reason: String) {
        val nextGen = routeGenerationCounter.incrementAndGet()
        refreshSnapshot(reason, nextGen)
    }

    /**
     * Queries effective route(s) on an active [AudioRouting] (`AudioTrack` / `AudioRecord`),
     * using `getRoutedDevices()` on API 36+ and `getRoutedDevice()` on API 31–35 (§2).
     */
    fun inspectEffectiveRoutedDevices(routing: AudioRouting): List<AudioDeviceInfo> {
        return if (Build.VERSION.SDK_INT >= 36) {
            runCatching { routing.routedDevices.filterNotNull() }.getOrElse {
                listOfNotNull(routing.routedDevice)
            }
        } else {
            listOfNotNull(routing.routedDevice)
        }
    }

    fun findBuiltInMicrophone(): AudioDeviceInfo? =
        audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }

    fun supportsUnprocessedMicProperty(): Boolean =
        audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED)
            ?.equals("true", ignoreCase = true) == true

    fun findOutputAudioDeviceInfo(androidDeviceId: Int?): AudioDeviceInfo? {
        if (androidDeviceId == null) return null
        return audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.id == androidDeviceId }
    }

    fun updateCapabilityEvidence(
        key: CapabilityKey,
        state: CapabilityState,
        source: String,
        limit: Int? = null,
        notes: String = ""
    ) {
        _capabilities.value = _capabilities.value.withUpdated(
            key = key,
            state = state,
            evidenceSource = source,
            recordedAtEpochMs = System.currentTimeMillis(),
            numericLimit = limit,
            notes = notes
        )
    }

    @SuppressLint("MissingPermission")
    fun refreshSnapshot(reason: String = "Manual", explicitGen: Long? = null) {
        val now = System.currentTimeMillis()
        val gen = explicitGen ?: routeGenerationCounter.get()
        val adapter: BluetoothAdapter? = bluetoothManager?.adapter
        val hasBtPerm = PermissionHelper.hasBluetoothConnect(appContext)
        if (hasBtPerm) {
            ensureProfileProxiesIfPermitted()
        }

        val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS).filter { it.isSink }
        val activeBtOutputs = outputs.filter {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                it.type == AudioDeviceInfo.TYPE_BLE_BROADCAST
        }

        val routeList = outputs.map { info ->
            val transport = when (info.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> TransportKind.BLUETOOTH_A2DP
                AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_HEADSET -> TransportKind.BLUETOOTH_LE_AUDIO
                AudioDeviceInfo.TYPE_BLE_BROADCAST -> TransportKind.AURACAST_BROADCAST
                else -> TransportKind.WIRED_OR_BUILTIN
            }
            RouteStatus(
                endpointId = stableLocalId(info.productName?.toString().orEmpty(), info.addressIfAvailable(), info.id),
                label = info.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Saída Android #${info.id}",
                transport = transport,
                reportedByOs = true,
                confirmedAudibleByUserOrProbe = false,
                androidDeviceType = info.type
            )
        }
        _reportedOutputRoutes.value = routeList

        // Collect all Bluetooth devices actively connected at the A2DP / LE Audio profile level,
        // even when Android AudioManager only surfaces one active A2DP route until Dual Audio is enabled.
        val a2dpConnectedAddresses = mutableSetOf<String>()
        val leConnectedAddresses = mutableSetOf<String>()
        val extraConnectedDevices = mutableListOf<BluetoothDevice>()

        if (hasBtPerm && adapter != null && adapter.isEnabled) {
            val a2dpDevices = runCatching { a2dpProxy?.connectedDevices.orEmpty() }.getOrDefault(emptyList())
            for (d in a2dpDevices) {
                runCatching { d.address }.getOrNull()?.uppercase()?.let { a2dpConnectedAddresses += it }
                extraConnectedDevices += d
            }
            val leDevices = runCatching { leAudioProxy?.connectedDevices.orEmpty() }.getOrDefault(emptyList())
            for (d in leDevices) {
                runCatching { d.address }.getOrNull()?.uppercase()?.let { leConnectedAddresses += it }
                extraConnectedDevices += d
            }
        }

        val discoveredSpeakers = mutableListOf<SpeakerDevice>()
        if (hasBtPerm && adapter != null && adapter.isEnabled) {
            val bonded: Set<BluetoothDevice> = runCatching { adapter.bondedDevices }.getOrDefault(emptySet())
            val allKnownBt = (bonded + extraConnectedDevices).distinctBy {
                runCatching { it.address }.getOrNull()?.uppercase() ?: it.hashCode().toString()
            }
            for (bt in allKnownBt) {
                val rawAddr = runCatching { bt.address }.getOrNull()
                val upperAddr = rawAddr?.uppercase()
                val name = runCatching { bt.alias ?: bt.name }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Caixa Bluetooth"
                val matchingAudioOut = activeBtOutputs.firstOrNull { out ->
                    val outAddr = out.addressIfAvailable()
                    (!rawAddr.isNullOrBlank() && outAddr.equals(rawAddr, ignoreCase = true)) ||
                        out.productName?.toString().equals(name, ignoreCase = true)
                }
                val inA2dp = upperAddr != null && upperAddr in a2dpConnectedAddresses
                val inLe = upperAddr != null && upperAddr in leConnectedAddresses
                val isConnectedProfileOrRoute = inA2dp || inLe || matchingAudioOut != null
                val isActiveRoute = matchingAudioOut != null

                val transport = when {
                    matchingAudioOut?.type == AudioDeviceInfo.TYPE_BLE_BROADCAST -> TransportKind.AURACAST_BROADCAST
                    matchingAudioOut?.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                        matchingAudioOut?.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        inLe -> TransportKind.BLUETOOTH_LE_AUDIO
                    else -> TransportKind.BLUETOOTH_A2DP
                }
                val statusLabel = when {
                    isActiveRoute -> "Conectada · Rota Ativa"
                    isConnectedProfileOrRoute -> "Conectada no Bluetooth (Standby — ative Saída Dupla)"
                    else -> "Salva (Desconectada)"
                }
                discoveredSpeakers += SpeakerDevice(
                    id = stableLocalId(name, rawAddr, matchingAudioOut?.id ?: 0),
                    aliasName = name,
                    transport = transport,
                    redactedAddress = RedactionPolicy.redactMacAddress(rawAddr, redact = true),
                    isBonded = true,
                    isConnected = isConnectedProfileOrRoute,
                    isActiveOutputRoute = isActiveRoute,
                    androidAudioDeviceId = matchingAudioOut?.id,
                    reportedCodec = if (transport == TransportKind.BLUETOOTH_LE_AUDIO) "LC3 (LE Audio)" else "A2DP (SBC/AAC)",
                    connectionStatusLabelPt = statusLabel
                )
            }
        }

        // Also include any active Bluetooth/external output sink not already matched to bonded list
        for (out in activeBtOutputs) {
            val id = stableLocalId(out.productName?.toString().orEmpty(), out.addressIfAvailable(), out.id)
            if (discoveredSpeakers.none { it.id == id || it.androidAudioDeviceId == out.id }) {
                discoveredSpeakers += SpeakerDevice(
                    id = id,
                    aliasName = out.productName?.toString()?.takeIf { it.isNotBlank() } ?: "Saída Bluetooth #${out.id}",
                    transport = if (out.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                        TransportKind.BLUETOOTH_A2DP
                    } else {
                        TransportKind.BLUETOOTH_LE_AUDIO
                    },
                    redactedAddress = RedactionPolicy.redactMacAddress(out.addressIfAvailable(), redact = true),
                    isBonded = true,
                    isConnected = true,
                    isActiveOutputRoute = true,
                    androidAudioDeviceId = out.id,
                    connectionStatusLabelPt = "Conectada · Rota Ativa"
                )
            }
        }

        val sortedSpeakers = discoveredSpeakers.sortedWith(
            compareByDescending<SpeakerDevice> { it.isActiveOutputRoute }
                .thenByDescending { it.isConnected }
                .thenBy { it.aliasName.lowercase() }
        )
        _speakers.value = sortedSpeakers

        val connectedCount = sortedSpeakers.count { it.isConnected }
        var snap = _capabilities.value.copy(routeGeneration = gen)
        snap = snap.withUpdated(
            key = CapabilityKey.ENUMERATED_OUTPUT,
            state = if (outputs.isNotEmpty()) CapabilityState.SUPPORTED_REPORTED else CapabilityState.UNSUPPORTED,
            evidenceSource = "AudioManager.getDevices($reason)",
            recordedAtEpochMs = now,
            numericLimit = outputs.size
        )
        snap = snap.withUpdated(
            key = CapabilityKey.PAIRED,
            state = when {
                !hasBtPerm -> CapabilityState.UNKNOWN
                sortedSpeakers.any { it.isBonded } -> CapabilityState.SUPPORTED_REPORTED
                else -> CapabilityState.UNKNOWN
            },
            evidenceSource = if (hasBtPerm) "BluetoothAdapter.bondedDevices" else "Sem BLUETOOTH_CONNECT",
            recordedAtEpochMs = now,
            numericLimit = sortedSpeakers.count { it.isBonded }
        )
        snap = snap.withUpdated(
            key = CapabilityKey.CONNECTED,
            state = if (connectedCount > 0) CapabilityState.SUPPORTED_REPORTED else CapabilityState.UNKNOWN,
            evidenceSource = "BluetoothProfile(A2DP/LE) + AudioManager",
            recordedAtEpochMs = now,
            numericLimit = connectedCount
        )

        // Query public LE Audio & Broadcast support on API 33+ without reflection (§3.1)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && adapter != null && hasBtPerm) {
            val leSupported = runCatching { adapter.isLeAudioSupported == BluetoothStatusCodes.FEATURE_SUPPORTED }
                .getOrDefault(false)
            val broadcastSourceSupported = runCatching {
                adapter.isLeAudioBroadcastSourceSupported == BluetoothStatusCodes.FEATURE_SUPPORTED
            }.getOrDefault(false)
            val broadcastAssistSupported = runCatching {
                adapter.isLeAudioBroadcastAssistantSupported == BluetoothStatusCodes.FEATURE_SUPPORTED
            }.getOrDefault(false)

            snap = snap
                .withUpdated(
                    CapabilityKey.LE_UNICAST,
                    if (leSupported) CapabilityState.SUPPORTED_REPORTED else CapabilityState.UNSUPPORTED,
                    "BluetoothAdapter.isLeAudioSupported",
                    now
                )
                .withUpdated(
                    CapabilityKey.BROADCAST_SOURCE,
                    if (broadcastSourceSupported) CapabilityState.SUPPORTED_REPORTED else CapabilityState.UNSUPPORTED,
                    "BluetoothAdapter.isLeAudioBroadcastSourceSupported",
                    now
                )
                .withUpdated(
                    CapabilityKey.BROADCAST_ASSISTANT,
                    if (broadcastAssistSupported) CapabilityState.SUPPORTED_REPORTED else CapabilityState.UNSUPPORTED,
                    "BluetoothAdapter.isLeAudioBroadcastAssistantSupported",
                    now
                )
        }

        // Check built-in microphone availability
        val hasBuiltInMic = findBuiltInMicrophone() != null
        snap = snap.withUpdated(
            CapabilityKey.PHONE_MIC_CONCURRENT_WITH_MEDIA,
            if (hasBuiltInMic) CapabilityState.SUPPORTED_REPORTED else CapabilityState.UNSUPPORTED,
            "AudioManager.GET_DEVICES_INPUTS(TYPE_BUILTIN_MIC)",
            now
        )

        // Third-party capture API is structurally available on Android 10+ (subject to source app policy & user consent)
        snap = snap.withUpdated(
            CapabilityKey.THIRD_PARTY_CAPTURE,
            CapabilityState.SUPPORTED_REPORTED,
            "AudioPlaybackCaptureConfiguration (API ${Build.VERSION.SDK_INT})",
            now
        )

        _capabilities.value = snap
    }

    private fun AudioDeviceInfo.addressIfAvailable(): String? =
        runCatching { address }.getOrNull()

    /**
     * Generates a local deterministic non-reversible hash ID so we do not rely solely on Bluetooth display names
     * and never store raw MAC addresses in exports (§9.1).
     */
    private fun stableLocalId(name: String, rawAddr: String?, fallbackId: Int): EndpointId {
        val seed = if (!rawAddr.isNullOrBlank()) "bt:$rawAddr" else "dev:$name:$fallbackId"
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
        val hex = digest.take(6).joinToString("") { "%02x".format(it) }
        return EndpointId("spk-$hex")
    }
}
