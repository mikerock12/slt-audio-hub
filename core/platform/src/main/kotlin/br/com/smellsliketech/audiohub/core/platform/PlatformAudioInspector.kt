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
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.MediaRoute2Info
import android.media.MediaRouter2
import android.media.RouteDiscoveryPreference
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
import br.com.smellsliketech.audiohub.core.model.SpeakerNameSanitizer
import br.com.smellsliketech.audiohub.core.model.TransportKind
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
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
 * Observes real Android audio routes by fusing ALL three public platform sources without reflection:
 * 1. `MediaRouter2` (`routes`, `systemController.selectedRoutes`, `transferableRoutes`, `selectableRoutes`) —
 *    enumerates ALL connected Bluetooth speakers even before `BLUETOOTH_CONNECT` is granted!
 * 2. `BluetoothProfile.A2DP` & `BluetoothProfile.LE_AUDIO` proxies + `bondedDevices` + `BroadcastReceiver`.
 * 3. `AudioManager.getDevices(GET_DEVICES_OUTPUTS)` & `AudioDeviceCallback` (with HyperOS `dontapplycevolume` prefix sanitization).
 */
class PlatformAudioInspector(private val context: Context) {

    private val appContext = context.applicationContext
    private val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val bluetoothManager = appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    private val powerManager = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val mediaRouter2: MediaRouter2? = runCatching { MediaRouter2.getInstance(appContext) }.getOrNull()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val mediaAttributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private var a2dpStreamingEndpoints = emptySet<EndpointId>()
    private var mediaPolicyEndpoints = emptySet<EndpointId>()
    private var selectedMediaEndpoints = emptySet<EndpointId>()

    fun hasReportedSharedPlayback(targets: Set<EndpointId>): Boolean =
        SharedRouteSelectionPlanner.hasCommonEvidence(
            targets, a2dpStreamingEndpoints, mediaPolicyEndpoints, selectedMediaEndpoints
        )

    private val routeGenerationCounter = AtomicLong(1L)
    private val mediaRouteByEndpoint = ConcurrentHashMap<EndpointId, MediaRoute2Info>()
    private val macRegex = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")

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
            // Read the actual profile rather than trusting extras supplied by a broadcast.
            if (action == BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED) {
                refreshSnapshot("BT:A2DP playback")
            } else {
                bumpRouteGenerationAndRefresh("BT:$action")
            }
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

    @Suppress("OVERRIDE_DEPRECATION")
    private val mediaRouteCallback = object : MediaRouter2.RouteCallback() {
        override fun onRoutesAdded(routes: MutableList<MediaRoute2Info>) {
            bumpRouteGenerationAndRefresh("MediaRouter2:onRoutesAdded")
        }

        override fun onRoutesChanged(routes: MutableList<MediaRoute2Info>) {
            bumpRouteGenerationAndRefresh("MediaRouter2:onRoutesChanged")
        }

        override fun onRoutesRemoved(routes: MutableList<MediaRoute2Info>) {
            bumpRouteGenerationAndRefresh("MediaRouter2:onRoutesRemoved")
        }

        override fun onRoutesUpdated(routes: MutableList<MediaRoute2Info>) {
            bumpRouteGenerationAndRefresh("MediaRouter2:onRoutesUpdated")
        }
    }

    private val mediaControllerCallback = object : MediaRouter2.ControllerCallback() {
        override fun onControllerUpdated(controller: MediaRouter2.RoutingController) {
            bumpRouteGenerationAndRefresh("MediaRouter2:onControllerUpdated")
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
        registerMediaRouterCallbacks()
        registerBluetoothBroadcastReceiver()
        ensureProfileProxiesIfPermitted()
        refreshSnapshot("Inicializacao")
    }

    fun stopObserving() {
        if (!started) return
        started = false
        runCatching { audioManager.unregisterAudioDeviceCallback(deviceCallback) }
        runCatching { powerManager?.removeThermalStatusListener(thermalListener) }
        runCatching { mediaRouter2?.unregisterRouteCallback(mediaRouteCallback) }
        runCatching { mediaRouter2?.unregisterControllerCallback(mediaControllerCallback) }
        runCatching { appContext.unregisterReceiver(bluetoothStateReceiver) }
        closeProfileProxies()
    }

    private fun registerMediaRouterCallbacks() {
        val router = mediaRouter2 ?: return
        runCatching {
            val pref = RouteDiscoveryPreference.Builder(
                listOf(
                    MediaRoute2Info.FEATURE_LIVE_AUDIO,
                    MediaRoute2Info.FEATURE_REMOTE_AUDIO_PLAYBACK
                ),
                /* activeScan = */ true
            ).build()
            router.registerRouteCallback(appContext.mainExecutor, mediaRouteCallback, pref)
            router.registerControllerCallback(appContext.mainExecutor, mediaControllerCallback)
        }
    }

    private fun registerBluetoothBroadcastReceiver() {
        val filter = IntentFilter().apply {
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothA2dp.ACTION_PLAYING_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        runCatching {
            // The Bluetooth service can run under a different UID from system_server.
            ContextCompat.registerReceiver(
                appContext,
                bluetoothStateReceiver,
                filter,
                ContextCompat.RECEIVER_EXPORTED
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
     * Programmatically transfers system media playback to a specific connected Bluetooth speaker
     * using official public `MediaRouter2.transferTo(route)` (available since API 30).
     */
    fun transferToSpeaker(endpointId: EndpointId): Boolean {
        val router = mediaRouter2 ?: return false
        val directRoute = mediaRouteByEndpoint[endpointId]
        val route = directRoute ?: run {
            val spk = _speakers.value.firstOrNull { it.id == endpointId } ?: return false
            val targetKey = SpeakerNameSanitizer.canonicalKey(spk.aliasName)
            collectExternalMediaRoutes().first.firstOrNull {
                SpeakerNameSanitizer.canonicalKey(it.name?.toString()) == targetKey
            }
        } ?: return false

        return runCatching {
            router.transferTo(route)
            true
        }.getOrDefault(false)
    }

    /**
     * Adds routes to the current system media session without removing the active route.
     * `REQUESTED` only means that the asynchronous request was sent; confirmation arrives
     * through `ControllerCallback.onControllerUpdated`.
     */
    fun requestSharedPlayback(endpointIds: Set<EndpointId>): SharedRouteSelectionStatus {
        if (endpointIds.isEmpty()) return SharedRouteSelectionStatus.ROUTE_NOT_FOUND
        val router = mediaRouter2 ?: return SharedRouteSelectionStatus.ROUTER_UNAVAILABLE

        val targetRouteIds = endpointIds.map { endpointId ->
            mediaRouteByEndpoint[endpointId]?.id ?: return SharedRouteSelectionStatus.ROUTE_NOT_FOUND
        }
        if (targetRouteIds.distinct().size != endpointIds.size) return SharedRouteSelectionStatus.ROUTE_NOT_FOUND
        val sysCtrl = runCatching { router.systemController }.getOrNull()
            ?: return SharedRouteSelectionStatus.ROUTER_UNAVAILABLE
        val selectedIds = sysCtrl.selectedRoutes.map { it.id }.toSet()
        if (targetRouteIds.all { it in selectedIds }) {
            return SharedRouteSelectionStatus.ALREADY_SELECTED
        }

        val selectableById = sysCtrl.selectableRoutes.associateBy { it.id }
        val routeIdsToSelect = SharedRouteSelectionPlanner.routeIdsToSelect(
            targetRouteIds = targetRouteIds,
            selectedRouteIds = selectedIds,
            selectableRouteIds = selectableById.keys
        )
        if (routeIdsToSelect.isEmpty()) return SharedRouteSelectionStatus.NOT_SELECTABLE

        var requestedAny = false
        var failedAny = false
        for (routeId in routeIdsToSelect) {
            val route = selectableById.getValue(routeId)
            val requested = runCatching {
                sysCtrl.selectRoute(route)
                true
            }.getOrDefault(false)
            requestedAny = requestedAny || requested
            failedAny = failedAny || !requested
        }
        return when {
            requestedAny -> SharedRouteSelectionStatus.REQUESTED
            failedAny -> SharedRouteSelectionStatus.REQUEST_FAILED
            else -> SharedRouteSelectionStatus.NOT_SELECTABLE
        }
    }

    /**
     * Opens the official Android 14+ / HyperOS System Media Output Switcher,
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

    private fun collectExternalMediaRoutes(): Pair<List<MediaRoute2Info>, Set<String>> {
        val router = mediaRouter2 ?: return emptyList<MediaRoute2Info>() to emptySet()
        return runCatching {
            val sysCtrl = router.systemController
            val selected = sysCtrl.selectedRoutes
            val selectedIds = selected.map { it.id }.toSet()
            val transferable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                sysCtrl.transferableRoutes
            } else {
                emptyList()
            }
            val combined = (
                router.routes +
                    selected +
                    transferable +
                    sysCtrl.selectableRoutes
                ).distinctBy { it.id }
            val externalOnly = combined.filter { isExternalBluetoothOrSpeakerRoute(it) }
            externalOnly to selectedIds
        }.getOrDefault(emptyList<MediaRoute2Info>() to emptySet())
    }

    private fun isExternalBluetoothOrSpeakerRoute(route: MediaRoute2Info): Boolean {
        val cleanedName = SpeakerNameSanitizer.clean(route.name?.toString())
        if (cleanedName.isBlank()) return false
        val idUpper = route.id.uppercase()
        if (idUpper == "DEFAULT_ROUTE" || idUpper.endsWith(":DEFAULT_ROUTE")) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return when (route.type) {
                MediaRoute2Info.TYPE_BLUETOOTH_A2DP,
                MediaRoute2Info.TYPE_BLE_HEADSET,
                MediaRoute2Info.TYPE_HEARING_AID,
                MediaRoute2Info.TYPE_GROUP,
                MediaRoute2Info.TYPE_REMOTE_SPEAKER -> true
                MediaRoute2Info.TYPE_BUILTIN_SPEAKER,
                MediaRoute2Info.TYPE_WIRED_HEADSET,
                MediaRoute2Info.TYPE_WIRED_HEADPHONES,
                MediaRoute2Info.TYPE_DOCK,
                MediaRoute2Info.TYPE_HDMI,
                MediaRoute2Info.TYPE_USB_DEVICE,
                MediaRoute2Info.TYPE_USB_HEADSET,
                MediaRoute2Info.TYPE_USB_ACCESSORY -> false
                else -> route.isSystemRoute && !isPhoneInternalName(cleanedName)
            }
        }
        return route.isSystemRoute && !isPhoneInternalName(cleanedName)
    }

    private fun isPhoneInternalName(name: String): Boolean {
        val lower = name.lowercase()
        return lower == "este telefone" ||
            lower == "this phone" ||
            lower == "phone" ||
            lower == "telefone" ||
            lower == "speaker" ||
            lower == "alto-falante" ||
            lower.contains("built-in")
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
        val mediaOutputIds = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            runCatching { audioManager.getAudioDevicesForAttributes(mediaAttributes).map { it.id }.toSet() }
                .getOrDefault(emptySet())
        } else {
            emptySet()
        }
        val streamingEndpoints = mutableSetOf<EndpointId>()
        val policyEndpoints = mutableSetOf<EndpointId>()
        val selectedEndpoints = mutableSetOf<EndpointId>()
        val connectedBtOutputs = outputs.filter {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                it.type == AudioDeviceInfo.TYPE_BLE_BROADCAST
        }

        val (externalMediaRoutes, selectedMediaRouteIds) = collectExternalMediaRoutes()
        mediaRouteByEndpoint.clear()

        val routeList = outputs.map { info ->
            val cleanedLabel = SpeakerNameSanitizer.clean(info.productName?.toString())
                .ifBlank { "Saída Android #${info.id}" }
            val transport = when (info.type) {
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> TransportKind.BLUETOOTH_A2DP
                AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_HEADSET -> TransportKind.BLUETOOTH_LE_AUDIO
                AudioDeviceInfo.TYPE_BLE_BROADCAST -> TransportKind.AURACAST_BROADCAST
                else -> TransportKind.WIRED_OR_BUILTIN
            }
            RouteStatus(
                endpointId = stableLocalId(cleanedLabel, info.addressIfAvailable(), info.id),
                label = cleanedLabel,
                transport = transport,
                reportedByOs = true,
                confirmedAudibleByUserOrProbe = false,
                androidDeviceType = info.type
            )
        }
        _reportedOutputRoutes.value = routeList

        val a2dpConnectedAddresses = mutableSetOf<String>()
        val a2dpPlayingAddresses = mutableSetOf<String>()
        val leConnectedAddresses = mutableSetOf<String>()
        val extraConnectedDevices = mutableListOf<BluetoothDevice>()

        if (hasBtPerm && adapter != null && adapter.isEnabled) {
            val a2dpDevices = runCatching { a2dpProxy?.connectedDevices.orEmpty() }.getOrDefault(emptyList())
            for (d in a2dpDevices) {
                runCatching { d.address }.getOrNull()?.uppercase()?.let { address ->
                    a2dpConnectedAddresses += address
                    val isPlaying = runCatching {
                        (a2dpProxy as? BluetoothA2dp)?.isA2dpPlaying(d) == true
                    }.getOrDefault(false)
                    if (isPlaying) a2dpPlayingAddresses += address
                }
                extraConnectedDevices += d
            }
            val leDevices = runCatching { leAudioProxy?.connectedDevices.orEmpty() }.getOrDefault(emptyList())
            for (d in leDevices) {
                runCatching { d.address }.getOrNull()?.uppercase()?.let { leConnectedAddresses += it }
                extraConnectedDevices += d
            }
        }

        val discoveredSpeakers = mutableListOf<SpeakerDevice>()
        val matchedMediaRouteIds = mutableSetOf<String>()
        val matchedAudioDeviceIds = mutableSetOf<Int>()

        // 1) Primary source when BLUETOOTH_CONNECT is granted: bonded + A2DP/LE connected devices
        if (hasBtPerm && adapter != null && adapter.isEnabled) {
            val bonded: Set<BluetoothDevice> = runCatching { adapter.bondedDevices }.getOrDefault(emptySet())
            val allKnownBt = (bonded + extraConnectedDevices).distinctBy {
                runCatching { it.address }.getOrNull()?.uppercase() ?: it.hashCode().toString()
            }
            val aliases = allKnownBt.associateWith { device ->
                SpeakerNameSanitizer.clean(runCatching { device.alias ?: device.name }.getOrNull())
            }
            val aliasCounts = aliases.values.groupingBy { SpeakerNameSanitizer.canonicalKey(it) }.eachCount()
            for (bt in allKnownBt) {
                val rawAddr = runCatching { bt.address }.getOrNull()
                val upperAddr = rawAddr?.uppercase()
                val cleanName = aliases.getValue(bt).ifBlank { "Caixa Bluetooth" }
                val cleanKey = SpeakerNameSanitizer.canonicalKey(cleanName)
                val aliasIsUnique = aliasCounts[cleanKey] == 1
                val matchingAudioOut = connectedBtOutputs.firstOrNull {
                    upperAddr != null && it.addressIfAvailable().equals(upperAddr, ignoreCase = true)
                } ?: connectedBtOutputs.singleOrNull {
                    aliasIsUnique && it.addressIfAvailable().isNullOrBlank() &&
                        SpeakerNameSanitizer.canonicalKey(it.productName?.toString()) == cleanKey
                }
                val matchingMediaRoute = externalMediaRoutes.firstOrNull {
                    upperAddr != null && extractMacFromRouteId(it.id) == upperAddr
                } ?: externalMediaRoutes.singleOrNull {
                    aliasIsUnique && extractMacFromRouteId(it.id) == null &&
                        SpeakerNameSanitizer.canonicalKey(it.name?.toString()) == cleanKey
                }

                matchingAudioOut?.let { matchedAudioDeviceIds += it.id }
                matchingMediaRoute?.let { matchedMediaRouteIds += it.id }

                val inA2dp = upperAddr != null && upperAddr in a2dpConnectedAddresses
                val inLe = upperAddr != null && upperAddr in leConnectedAddresses
                val isConnectedProfileOrRoute = inA2dp || inLe || matchingAudioOut != null || matchingMediaRoute != null
                val isA2dpStreaming = upperAddr != null && upperAddr in a2dpPlayingAddresses
                val routesMedia = matchingAudioOut?.id in mediaOutputIds
                val selectedForMedia = matchingMediaRoute?.id in selectedMediaRouteIds
                val isActiveRoute = routesMedia || selectedForMedia || isA2dpStreaming

                val transport = when {
                    matchingAudioOut?.type == AudioDeviceInfo.TYPE_BLE_BROADCAST -> TransportKind.AURACAST_BROADCAST
                    matchingAudioOut?.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                        matchingAudioOut?.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        inLe ||
                        isLeAudioMediaRoute(matchingMediaRoute) -> TransportKind.BLUETOOTH_LE_AUDIO
                    else -> TransportKind.BLUETOOTH_A2DP
                }
                val statusLabel = when {
                    isA2dpStreaming -> "Conectada · Reproduzindo via A2DP (estado reportado pelo Bluetooth)"
                    isActiveRoute -> "Conectada · Rota de mídia reportada"
                    isConnectedProfileOrRoute -> "Conectada no Bluetooth (sem reprodução/rota ativa reportada)"
                    else -> "Salva (Desconectada)"
                }
                val id = stableLocalId(cleanName, rawAddr, matchingAudioOut?.id ?: 0)
                if (isA2dpStreaming) streamingEndpoints += id
                if (routesMedia) policyEndpoints += id
                if (selectedForMedia) selectedEndpoints += id
                if (matchingMediaRoute != null) {
                    mediaRouteByEndpoint[id] = matchingMediaRoute
                }
                discoveredSpeakers += SpeakerDevice(
                    id = id,
                    aliasName = cleanName,
                    transport = transport,
                    redactedAddress = RedactionPolicy.redactMacAddress(rawAddr, redact = true),
                    isBonded = true,
                    isConnected = isConnectedProfileOrRoute,
                    isActiveOutputRoute = isActiveRoute,
                    androidAudioDeviceId = matchingAudioOut?.id,
                    reportedCodec = if (transport == TransportKind.BLUETOOTH_LE_AUDIO) "LC3 (LE Audio)" else "Bluetooth A2DP",
                    connectionStatusLabelPt = statusLabel
                )
            }
        }

        // 2) Secondary source: MediaRouter2 connected Bluetooth routes (works EVEN BEFORE BLUETOOTH_CONNECT!)
        for (mr in externalMediaRoutes) {
            if (mr.id in matchedMediaRouteIds) continue
            val cleanName = SpeakerNameSanitizer.clean(mr.name?.toString()).ifBlank { "Caixa Bluetooth" }
            val cleanKey = SpeakerNameSanitizer.canonicalKey(cleanName)
            val mrMac = extractMacFromRouteId(mr.id)

            val matchingAudioOut = connectedBtOutputs.singleOrNull { out ->
                out.id !in matchedAudioDeviceIds && (
                    (mrMac != null && out.addressIfAvailable().equals(mrMac, ignoreCase = true)) ||
                        (mrMac == null && SpeakerNameSanitizer.canonicalKey(out.productName?.toString()) == cleanKey)
                    )
            }
            matchingAudioOut?.let { matchedAudioDeviceIds += it.id }

            val effectiveAddr = mrMac ?: matchingAudioOut?.addressIfAvailable()
            val id = stableLocalId(cleanName, effectiveAddr, matchingAudioOut?.id ?: mr.id.hashCode())
            if (discoveredSpeakers.any { it.id == id }) continue
            val routesMedia = matchingAudioOut?.id in mediaOutputIds
            val selectedForMedia = mr.id in selectedMediaRouteIds
            if (routesMedia) policyEndpoints += id
            if (selectedForMedia) selectedEndpoints += id
            val isActiveRoute = routesMedia || selectedForMedia
            val transport = if (isLeAudioMediaRoute(mr) ||
                matchingAudioOut?.type == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
                matchingAudioOut?.type == AudioDeviceInfo.TYPE_BLE_HEADSET
            ) {
                TransportKind.BLUETOOTH_LE_AUDIO
            } else {
                TransportKind.BLUETOOTH_A2DP
            }
            mediaRouteByEndpoint[id] = mr
            discoveredSpeakers += SpeakerDevice(
                id = id,
                aliasName = cleanName,
                transport = transport,
                redactedAddress = RedactionPolicy.redactMacAddress(effectiveAddr, redact = true),
                isBonded = true,
                isConnected = true,
                isActiveOutputRoute = isActiveRoute,
                androidAudioDeviceId = matchingAudioOut?.id,
                reportedCodec = if (transport == TransportKind.BLUETOOTH_LE_AUDIO) "LC3 (LE Audio)" else "Bluetooth A2DP",
                connectionStatusLabelPt = if (isActiveRoute) {
                    "Conectada · Rota de mídia reportada"
                } else {
                    "Conectada no Bluetooth (sem reprodução/rota ativa reportada)"
                }
            )
        }

        // 3) Remaining Bluetooth outputs enumerated by AudioManager.
        for (out in connectedBtOutputs) {
            if (out.id in matchedAudioDeviceIds) continue
            val cleanName = SpeakerNameSanitizer.clean(out.productName?.toString())
                .ifBlank { "Saída Bluetooth #${out.id}" }
            val id = stableLocalId(cleanName, out.addressIfAvailable(), out.id)
            if (discoveredSpeakers.none { it.id == id || it.androidAudioDeviceId == out.id }) {
                val routesMedia = out.id in mediaOutputIds
                if (routesMedia) policyEndpoints += id
                val transport = if (out.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                    TransportKind.BLUETOOTH_A2DP
                } else {
                    TransportKind.BLUETOOTH_LE_AUDIO
                }
                discoveredSpeakers += SpeakerDevice(
                    id = id,
                    aliasName = cleanName,
                    transport = transport,
                    redactedAddress = RedactionPolicy.redactMacAddress(out.addressIfAvailable(), redact = true),
                    isBonded = true,
                    isConnected = true,
                    isActiveOutputRoute = routesMedia,
                    androidAudioDeviceId = out.id,
                    reportedCodec = if (transport == TransportKind.BLUETOOTH_LE_AUDIO) "LC3 (LE Audio)" else "Bluetooth A2DP",
                    connectionStatusLabelPt = if (routesMedia) {
                        "Conectada · Rota de mídia reportada"
                    } else {
                        "Conectada · Sem rota de mídia reportada"
                    }
                )
            }
        }

        val sortedSpeakers = discoveredSpeakers.sortedWith(
            compareByDescending<SpeakerDevice> { it.isActiveOutputRoute }
                .thenByDescending { it.isConnected }
                .thenBy { it.aliasName.lowercase() }
        )
        a2dpStreamingEndpoints = streamingEndpoints
        mediaPolicyEndpoints = policyEndpoints
        selectedMediaEndpoints = selectedEndpoints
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
                !hasBtPerm && sortedSpeakers.isEmpty() -> CapabilityState.UNKNOWN
                sortedSpeakers.any { it.isBonded } -> CapabilityState.SUPPORTED_REPORTED
                else -> CapabilityState.UNKNOWN
            },
            evidenceSource = if (hasBtPerm) "BluetoothAdapter.bondedDevices + MediaRouter2" else "MediaRouter2 (Sem BLUETOOTH_CONNECT)",
            recordedAtEpochMs = now,
            numericLimit = sortedSpeakers.count { it.isBonded }
        )
        snap = snap.withUpdated(
            key = CapabilityKey.CONNECTED,
            state = if (connectedCount > 0) CapabilityState.SUPPORTED_REPORTED else CapabilityState.UNKNOWN,
            evidenceSource = "MediaRouter2 + BluetoothProfile(A2DP/LE) + AudioManager",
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

        val hasBuiltInMic = findBuiltInMicrophone() != null
        snap = snap.withUpdated(
            CapabilityKey.PHONE_MIC_CONCURRENT_WITH_MEDIA,
            if (hasBuiltInMic) CapabilityState.SUPPORTED_REPORTED else CapabilityState.UNSUPPORTED,
            "AudioManager.GET_DEVICES_INPUTS(TYPE_BUILTIN_MIC)",
            now
        )

        snap = snap.withUpdated(
            CapabilityKey.THIRD_PARTY_CAPTURE,
            CapabilityState.SUPPORTED_REPORTED,
            "AudioPlaybackCaptureConfiguration (API ${Build.VERSION.SDK_INT})",
            now
        )

        _capabilities.value = snap
    }

    private fun isLeAudioMediaRoute(route: MediaRoute2Info?): Boolean {
        if (route == null) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            route.type == MediaRoute2Info.TYPE_BLE_HEADSET
        } else {
            false
        }
    }

    private fun extractMacFromRouteId(routeId: String?): String? {
        if (routeId.isNullOrBlank()) return null
        return macRegex.find(routeId)?.value?.uppercase()
    }

    private fun AudioDeviceInfo.addressIfAvailable(): String? =
        runCatching { address }.getOrNull()

    /**
     * Generates a local deterministic non-reversible hash ID so we do not rely solely on Bluetooth display names
     * and never store raw MAC addresses in exports (§9.1).
     */
    private fun stableLocalId(name: String, rawAddr: String?, fallbackId: Int): EndpointId {
        val clean = SpeakerNameSanitizer.canonicalKey(name)
        val seed = when {
            !rawAddr.isNullOrBlank() -> "bt:${rawAddr.uppercase()}"
            clean.isNotBlank() -> "name:$clean"
            else -> "dev:$fallbackId"
        }
        val digest = MessageDigest.getInstance("SHA-256").digest(seed.toByteArray(Charsets.UTF_8))
        val hex = digest.take(6).joinToString("") { "%02x".format(it) }
        return EndpointId("spk-$hex")
    }
}
