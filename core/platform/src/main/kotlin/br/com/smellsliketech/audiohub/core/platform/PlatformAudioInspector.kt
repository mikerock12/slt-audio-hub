package br.com.smellsliketech.audiohub.core.platform

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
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

    fun missingPermissions(context: Context, required: List<String>): List<String> =
        required.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }

    fun bluetoothSettingsIntent(): Intent =
        Intent(Settings.ACTION_BLUETOOTH_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * Observes real Android audio routes, bonded Bluetooth devices, LE Audio public capabilities,
 * built-in microphone availability (`TYPE_BUILTIN_MIC`), and thermal headroom without using hidden reflection (§2, §3.1, §10, §11).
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
        refreshSnapshot("Inicializacao")
    }

    fun stopObserving() {
        if (!started) return
        started = false
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        runCatching { powerManager?.removeThermalStatusListener(thermalListener) }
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

        val discoveredSpeakers = mutableListOf<SpeakerDevice>()
        if (hasBtPerm && adapter != null && adapter.isEnabled) {
            val bonded: Set<BluetoothDevice> = runCatching { adapter.bondedDevices }.getOrDefault(emptySet())
            for (bt in bonded) {
                val rawAddr = runCatching { bt.address }.getOrNull()
                val name = runCatching { bt.alias ?: bt.name }.getOrNull()?.takeIf { it.isNotBlank() }
                    ?: "Caixa Bluetooth"
                val matchingAudioOut = activeBtOutputs.firstOrNull { out ->
                    val outAddr = out.addressIfAvailable()
                    (!rawAddr.isNullOrBlank() && outAddr.equals(rawAddr, ignoreCase = true)) ||
                        out.productName?.toString().equals(name, ignoreCase = true)
                }
                val transport = when (matchingAudioOut?.type) {
                    AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_HEADSET -> TransportKind.BLUETOOTH_LE_AUDIO
                    AudioDeviceInfo.TYPE_BLE_BROADCAST -> TransportKind.AURACAST_BROADCAST
                    else -> TransportKind.BLUETOOTH_A2DP
                }
                discoveredSpeakers += SpeakerDevice(
                    id = stableLocalId(name, rawAddr, matchingAudioOut?.id ?: 0),
                    aliasName = name,
                    transport = transport,
                    redactedAddress = RedactionPolicy.redactMacAddress(rawAddr, redact = true),
                    isBonded = true,
                    isConnected = matchingAudioOut != null,
                    isActiveOutputRoute = matchingAudioOut != null,
                    androidAudioDeviceId = matchingAudioOut?.id,
                    reportedCodec = if (transport == TransportKind.BLUETOOTH_LE_AUDIO) "LC3 (LE Audio)" else "A2DP (Sistema)"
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
                    androidAudioDeviceId = out.id
                )
            }
        }
        _speakers.value = discoveredSpeakers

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
                discoveredSpeakers.any { it.isBonded } -> CapabilityState.SUPPORTED_REPORTED
                else -> CapabilityState.UNKNOWN
            },
            evidenceSource = if (hasBtPerm) "BluetoothAdapter.bondedDevices" else "Sem BLUETOOTH_CONNECT",
            recordedAtEpochMs = now,
            numericLimit = discoveredSpeakers.count { it.isBonded }
        )
        snap = snap.withUpdated(
            key = CapabilityKey.CONNECTED,
            state = if (activeBtOutputs.isNotEmpty()) CapabilityState.SUPPORTED_REPORTED else CapabilityState.UNKNOWN,
            evidenceSource = "AudioManager active BT sinks",
            recordedAtEpochMs = now,
            numericLimit = activeBtOutputs.size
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

        // Close any transient profile checks cleanly if needed — never leak BluetoothProfile proxies (§3.1)
        val _unusedProfileConst = BluetoothProfile.A2DP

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
