package br.com.smellsliketech.audiohub

import android.Manifest
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalUriHandler
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import br.com.smellsliketech.audiohub.core.model.BackgroundHubStatus
import br.com.smellsliketech.audiohub.core.model.ChannelPresetKind
import br.com.smellsliketech.audiohub.core.model.SyncProfileModel
import br.com.smellsliketech.audiohub.core.model.TestSignalKind
import br.com.smellsliketech.audiohub.core.platform.PermissionHelper
import br.com.smellsliketech.audiohub.feature.calibration.CalibrationScreen
import br.com.smellsliketech.audiohub.feature.channels.ChannelStudioScreen
import br.com.smellsliketech.audiohub.feature.diagnostics.DiagnosticsScreen
import br.com.smellsliketech.audiohub.feature.groups.GroupsScreen
import br.com.smellsliketech.audiohub.feature.motion.MotionSurroundScreen
import br.com.smellsliketech.audiohub.feature.player.PlayerScreen
import br.com.smellsliketech.audiohub.feature.soundcheck.SoundCheckScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class HubTab(val labelPt: String) {
    HOME("Início"),
    MULTI("Multicaixas"),
    GROUPS("Caixas"),
    SYNC("Sincronia"),
    CHANNELS("Canais"),
    MOTION("Motion"),
    SOUND_CHECK("Teste & EQ"),
    PLAYER("Player"),
    PROFILES("Perfis"),
    DIAGNOSTICS("Diagnóstico"),
    SETTINGS("Configurações"),
    ABOUT("Sobre")
}

class MainActivity : ComponentActivity() {
    private val vm: AudioHubViewModel by viewModels()

    override fun onResume() {
        super.onResume()
        vm.inspector.refreshSnapshot("Retorno ao aplicativo")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        br.com.smellsliketech.audiohub.multi.MultiSpeakerController.init(applicationContext)
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (isActive) {
                    vm.checkForUpdates()
                    delay(300_000L)
                }
            }
        }
        setContent {
            val darkTheme by vm.prefs.darkThemeFlow.collectAsState(initial = true)
            val reduceMotion by vm.prefs.reduceMotionFlow.collectAsState(initial = false)

            SltAudioHubTheme(darkTheme = darkTheme) {
                AudioHubRootApp(
                    vm = vm,
                    darkTheme = darkTheme,
                    reduceMotion = reduceMotion,
                    onLaunchSystemBluetooth = {
                        runCatching { startActivity(PermissionHelper.bluetoothSettingsIntent()) }
                    },
                    onOpenMediaOutputSwitcher = {
                        vm.openSystemMediaOutputSwitcher(this)
                    },
                    onRequestGroupSharing = {
                        vm.requestGroupSharing(this)
                    },
                    onTakePersistableUri = { uri ->
                        runCatching {
                            contentResolver.takePersistableUriPermission(
                                uri,
                                Intent.FLAG_GRANT_READ_URI_PERMISSION
                            )
                        }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AudioHubRootApp(
    vm: AudioHubViewModel,
    darkTheme: Boolean,
    reduceMotion: Boolean,
    onLaunchSystemBluetooth: () -> Unit,
    onOpenMediaOutputSwitcher: () -> Unit,
    onRequestGroupSharing: () -> Unit,
    onTakePersistableUri: (android.net.Uri) -> Unit
) {
    var currentTab by rememberSaveable { mutableStateOf(HubTab.HOME) }
    var initialBtPermRequested by rememberSaveable { mutableStateOf(false) }
    var permissionCheckTick by rememberSaveable { mutableIntStateOf(0) }

    val speakers by vm.inspector.speakers.collectAsState()
    val routes by vm.inspector.reportedOutputRoutes.collectAsState()
    val capabilities by vm.inspector.capabilities.collectAsState()
    val opState by vm.stateMachine.state.collectAsState()
    val activeGroup by vm.activeGroup.collectAsState()
    val savedGroups by vm.savedGroups.collectAsState()
    val selectedIds by vm.selectedSpeakerIds.collectAsState()
    val selectedBackend by vm.selectedBackend.collectAsState()
    val selectedSaf by vm.selectedSafUri.collectAsState()
    val experiments by vm.experiments.collectAsState()
    val lastExport by vm.lastExportMessage.collectAsState()
    val isCalibrating by vm.isCalibrating.collectAsState()
    val calSpeaker by vm.calibratingSpeakerName.collectAsState()
    val calValidCount by vm.calibrationValidCount.collectAsState()
    val latestProbe by vm.latestProbe.collectAsState()
    val draftProfile by vm.draftSyncProfile.collectAsState()
    val savedProfiles by vm.savedSyncProfiles.collectAsState()
    val motionConfig by vm.motionConfig.collectAsState()
    val soundCheckState by vm.soundCheckState.collectAsState()
    val backgroundStatus by vm.backgroundStatus.collectAsState()
    val bannerMessage by vm.uiBannerMessage.collectAsState()
    val sharingMessage by vm.sharingMessage.collectAsState()
    val updateState by vm.updateState.collectAsState()

    val btPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permissionCheckTick++
        vm.refreshRoutes()
    }

    // Automatically request BLUETOOTH_CONNECT & BLUETOOTH_SCAN on first launch so all connected speakers appear immediately
    LaunchedEffect(Unit) {
        if (!initialBtPermRequested && !vm.hasBluetoothPermission()) {
            initialBtPermRequested = true
            btPermissionLauncher.launch(PermissionHelper.requiredBluetoothPermissions().toTypedArray())
        }
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        permissionCheckTick++
        vm.refreshRoutes()
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        vm.toggleBackgroundHub(true)
    }

    val requestEnableBackgroundHub: (Boolean) -> Unit = { enable ->
        if (enable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !vm.hasNotificationPermission()) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.toggleBackgroundHub(enable)
        }
    }

    val safPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onTakePersistableUri(uri)
            vm.onSafUriSelected(uri.toString(), uri.lastPathSegment ?: "Áudio Local SAF")
        }
    }

    Scaffold(
        topBar = {
            Column {
                TopAppBar(
                    title = {
                        Column {
                            Text("SLT Audio Hub", fontWeight = FontWeight.Bold)
                            val bgTag = if (backgroundStatus.isRunningInBackground) " · 2º Plano ATIVO" else ""
                            Text(
                                text = "${opState.phase.labelPt} · ${activeGroup?.preferredBackend?.displayNamePt ?: "OEM_SHARED"}$bgTag",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }
                    },
                    actions = {
                        // Always-accessible Emergency Stop / Restore button per §9
                        Button(
                            onClick = { vm.emergencyStopAllAudio() },
                            colors = ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFC92A2A),
                                contentColor = Color.White
                            ),
                            modifier = Modifier
                                .padding(end = 8.dp)
                                .semantics {
                                    contentDescription = "Botão de emergência: parar todo o áudio e restaurar estado seguro"
                                }
                        ) {
                            Text("Parar Áudio")
                        }
                    }
                )
                val available = updateState as? AppUpdateStatus.Available
                if (available != null && currentTab != HubTab.ABOUT) {
                    Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                "Atualização disponível · ${available.version}",
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodySmall
                            )
                            OutlinedButton(onClick = { currentTab = HubTab.ABOUT }) {
                                Text("Ver atualização")
                            }
                        }
                    }
                }
            }
        },
        bottomBar = {
            Surface(tonalElevation = 4.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HubTab.entries.forEach { tab ->
                        FilterChip(
                            selected = currentTab == tab,
                            onClick = { currentTab = tab },
                            label = { Text(tab.labelPt) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            val mergedSpeakers = (speakers + vm.combinedSpeakers()).distinctBy { it.id }
            val hasBtPermissionNow = permissionCheckTick >= 0 && vm.hasBluetoothPermission()
            val hasMicPermissionNow = permissionCheckTick >= 0 && vm.hasMicPermission()
            // Nome da caixa Bluetooth que toca neste celular (a saída de mídia ativa), se houver.
            val localOutputName = mergedSpeakers.firstOrNull {
                it.isConnected && it.isActiveOutputRoute && it.transport == br.com.smellsliketech.audiohub.core.model.TransportKind.BLUETOOTH_A2DP
            }?.aliasName ?: mergedSpeakers.firstOrNull { it.isConnected && it.transport == br.com.smellsliketech.audiohub.core.model.TransportKind.BLUETOOTH_A2DP }?.aliasName
            val requestBtPermissionsAction: () -> Unit = {
                btPermissionLauncher.launch(PermissionHelper.requiredBluetoothPermissions().toTypedArray())
            }

            when (currentTab) {
                HubTab.HOME -> HomeOverviewScreen(
                    activeSpeakersCount = mergedSpeakers.count { it.isConnected },
                    activeGroup = activeGroup,
                    capabilities = capabilities,
                    backgroundStatus = backgroundStatus,
                    hasBtPermission = hasBtPermissionNow,
                    bannerMessage = bannerMessage,
                    onRequestBtPermission = requestBtPermissionsAction,
                    onQuickPartyMode = {
                        vm.selectChannelPreset(ChannelPresetKind.PARTY_MIRROR)
                        vm.playActiveSource()
                    },
                    onToggleBackgroundHub = requestEnableBackgroundHub,
                    onOpenMediaOutputSwitcher = onOpenMediaOutputSwitcher,
                    onOpenDiagnostics = { currentTab = HubTab.DIAGNOSTICS },
                    onOpenGroups = { currentTab = HubTab.GROUPS },
                    onOpenMulti = { currentTab = HubTab.MULTI },
                    onOpenSync = { currentTab = HubTab.SYNC },
                    onOpenSoundCheck = { currentTab = HubTab.SOUND_CHECK },
                    onOpenPlayer = { currentTab = HubTab.PLAYER }
                )
                HubTab.MULTI -> br.com.smellsliketech.audiohub.multi.MultiSpeakerScreen(
                    onOpenBluetoothSettings = onLaunchSystemBluetooth,
                    localOutputName = localOutputName
                )
                HubTab.GROUPS -> GroupsScreen(
                    discoveredSpeakers = mergedSpeakers,
                    selectedSpeakerIds = selectedIds,
                    selectedBackend = selectedBackend,
                    capabilities = capabilities,
                    savedGroups = savedGroups,
                    activeGroup = activeGroup,
                    hasBtPermission = hasBtPermissionNow,
                    onRequestBtPermission = requestBtPermissionsAction,
                    onToggleSpeakerSelection = vm::toggleSpeakerSelection,
                    onSelectAllConnectedSpeakers = vm::selectAllConnectedSpeakers,
                    sharingMessage = sharingMessage,
                    onRequestGroupSharing = onRequestGroupSharing,
                    onSelectBackend = vm::selectBackendExplicitly,
                    onAddSimulatedBenchPairForDemo = vm::addVirtualBenchFixturePair,
                    onAddLanReceiverEndpoint = vm::addLanReceiverEndpoint,
                    onSaveAndActivateGroup = vm::saveAndActivateGroup,
                    onActivateExistingGroup = vm::activateExistingGroup,
                    onOpenMediaOutputSwitcher = onOpenMediaOutputSwitcher,
                    onOpenBluetoothSettings = onLaunchSystemBluetooth,
                    onRefreshSpeakers = vm::refreshRoutes,
                    multiSpeakerContent = {
                        br.com.smellsliketech.audiohub.multi.WifiSpeakersGroupSection(
                            localOutputName = localOutputName,
                            onOpenMulti = { currentTab = HubTab.MULTI }
                        )
                    }
                )
                HubTab.SYNC -> CalibrationScreen(
                    activeGroup = activeGroup,
                    capabilities = capabilities,
                    hasMicPermission = hasMicPermissionNow,
                    isCalibrating = isCalibrating,
                    calibratingSpeakerName = calSpeaker,
                    validCountZeroToTwelve = calValidCount,
                    latestProbe = latestProbe,
                    currentDraftProfile = draftProfile,
                    savedProfiles = savedProfiles,
                    onRequestMicPermission = {
                        micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
                    },
                    onPreviewProbeTone = { dbfs ->
                        vm.playDiagnosticSignal(TestSignalKind.SAFE_CHIRP_500_6000, dbfs)
                    },
                    onStartSpeakerCalibration = vm::startSpeakerCalibration,
                    onSimulateSyntheticBenchCalibration = vm::runSyntheticBenchCalibrationFixture,
                    onCancelCalibration = vm::cancelCalibrationImmediately,
                    onApplyAndValidateDraftProfile = vm::applyAndValidateDraftProfile,
                    onSaveDraftProfile = vm::saveDraftSyncProfile,
                    onAdjustManualTrimMs = vm::adjustDraftManualTrimMs,
                    onOpenMediaOutputSwitcher = onOpenMediaOutputSwitcher,
                    multiSpeakerContent = {
                        br.com.smellsliketech.audiohub.multi.WifiSyncSection(
                            localOutputName = localOutputName,
                            hasMicPermission = hasMicPermissionNow,
                            onRequestMicPermission = { micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO) }
                        )
                    }
                )
                HubTab.CHANNELS -> ChannelStudioScreen(
                    activeGroup = activeGroup,
                    capabilities = capabilities,
                    onSelectPreset = vm::selectChannelPreset,
                    onAssignSpeakerRole = vm::assignSpeakerRole,
                    onMoveSpeaker2D = vm::moveSpeaker2D,
                    onIdentifySpeaker = vm::identifySpeaker,
                    onTestStereoAlternating = {
                        vm.playDiagnosticSignal(TestSignalKind.LEFT_RIGHT_ALTERNATING)
                    },
                    onNavigateToDiagnostics = { currentTab = HubTab.DIAGNOSTICS }
                )
                HubTab.MOTION -> MotionSurroundScreen(
                    config = motionConfig,
                    capabilities = capabilities,
                    reduceMotionAccessibility = reduceMotion,
                    monoInputDetected = false,
                    onUpdateConfig = vm::updateMotionConfig,
                    onSelectPreset = vm::selectMotionPreset
                )
                HubTab.SOUND_CHECK -> SoundCheckScreen(
                    activeGroup = activeGroup,
                    capabilities = capabilities,
                    isPlayingSoundCheck = soundCheckState.isPlaying,
                    isolatedPerSpeakerActive = soundCheckState.isolatedPerSpeakerActive,
                    selectedMixKind = soundCheckState.mixKind,
                    soloEndpointId = soundCheckState.soloEndpointId,
                    soundCheckStatusText = soundCheckState.statusDetailPt,
                    backgroundStatus = backgroundStatus,
                    onStartSoundCheck = vm::startSoundCheckLoop,
                    onStopSoundCheck = vm::stopSoundCheckLoop,
                    onSelectMixKind = vm::selectSoundCheckMix,
                    onSetSoloEndpoint = vm::setSoundCheckSoloEndpoint,
                    onToggleSpeakerMute = vm::toggleSpeakerMute,
                    onUpdateSpeakerGainDb = vm::updateSpeakerGainDb,
                    onUpdateSpeakerEq = vm::updateSpeakerEq,
                    onApplySpeakerEqPreset = vm::applySpeakerEqPreset,
                    onAdjustSpeakerDelayTrimMs = vm::adjustSpeakerDelayTrimMs,
                    onSaveFineTuning = vm::saveFineTuningToGroup,
                    onToggleBackgroundHub = requestEnableBackgroundHub,
                    onOpenMediaOutputSwitcher = onOpenMediaOutputSwitcher
                )
                HubTab.PLAYER -> PlayerScreen(
                    activeGroup = activeGroup,
                    operationalPhase = opState.phase,
                    selectedTrackTitle = selectedSaf?.displayTitle,
                    statusMessage = bannerMessage,
                    backgroundStatus = backgroundStatus,
                    onPickSafAudioFile = { safPickerLauncher.launch(arrayOf("audio/*")) },
                    onPlayLocalOrDemo = vm::playActiveSource,
                    onPausePlayback = vm::pausePlayback,
                    onStopPlayback = vm::stopPlayback,
                    onUseNativeExternalAppMode = { requestEnableBackgroundHub(true) },
                    onToggleBackgroundHub = requestEnableBackgroundHub,
                    onOpenMediaOutputSwitcher = onOpenMediaOutputSwitcher
                )
                HubTab.PROFILES -> ProfilesScreen(
                    profiles = savedProfiles,
                    currentRouteGeneration = capabilities.routeGeneration
                )
                HubTab.DIAGNOSTICS -> DiagnosticsScreen(
                    speakers = mergedSpeakers,
                    routes = routes,
                    capabilities = capabilities,
                    experiments = experiments,
                    hasBtPermission = hasBtPermissionNow,
                    lastExportMessage = lastExport,
                    onRequestBtPermission = {
                        btPermissionLauncher.launch(PermissionHelper.requiredBluetoothPermissions().toTypedArray())
                    },
                    onOpenOemBluetoothSettings = onLaunchSystemBluetooth,
                    onRefreshSnapshot = vm::refreshRoutes,
                    onPlayTestSignal = { kind -> vm.playDiagnosticSignal(kind) },
                    onRunFanoutProbeT5 = vm::runFanoutProbeT5,
                    onUpdateExperimentVerdict = vm::updateExperimentVerdict,
                    onExportRedactedReport = vm::exportRedactedDiagnosticReports
                )
                HubTab.ABOUT -> AboutScreen(updateState = updateState, onCheck = { vm.checkForUpdates(force = true) })
                HubTab.SETTINGS -> SettingsScreen(
                    darkTheme = darkTheme,
                    reduceMotion = reduceMotion,
                    onToggleDarkTheme = { enabled ->
                        CoroutineScope(Dispatchers.IO).launch { vm.prefs.setDarkTheme(enabled) }
                    },
                    onToggleReduceMotion = { enabled ->
                        CoroutineScope(Dispatchers.IO).launch { vm.prefs.setReduceMotion(enabled) }
                    }
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeOverviewScreen(
    activeSpeakersCount: Int,
    activeGroup: br.com.smellsliketech.audiohub.core.model.SpeakerGroup?,
    capabilities: br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot,
    backgroundStatus: BackgroundHubStatus,
    hasBtPermission: Boolean,
    bannerMessage: String,
    onRequestBtPermission: () -> Unit,
    onQuickPartyMode: () -> Unit,
    onToggleBackgroundHub: (Boolean) -> Unit,
    onOpenMediaOutputSwitcher: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenGroups: () -> Unit,
    onOpenMulti: () -> Unit,
    onOpenSync: () -> Unit,
    onOpenSoundCheck: () -> Unit,
    onOpenPlayer: () -> Unit
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!hasBtPermission) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Permissão Bluetooth Pendente", fontWeight = FontWeight.Bold)
                        Text(
                            text = "Conceda acesso a Dispositivos Próximos para que todas as caixas Bluetooth conectadas apareçam juntas.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(onClick = onRequestBtPermission) {
                            Text("Permitir Acesso Bluetooth")
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Central de Som Multicaixas — Smells Like Tech",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = bannerMessage,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.primary
            )
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Várias caixas com controle por caixa", fontWeight = FontWeight.Bold)
                    Text(
                        text = "Use o modo Multicaixas Wi-Fi para tocar em 2, 3, 4 ou mais caixas com volume, EQ, " +
                            "canal L/R e atraso independentes. Cada caixa extra usa um Android com o SLT Receiver.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Button(onClick = onOpenMulti) { Text("Abrir Multicaixas") }
                }
            }
        }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Resumo da Sessão Real", fontWeight = FontWeight.Bold)
                    Text("• Caixas Bluetooth/Externas conectadas agora: $activeSpeakersCount")
                    Text("• Grupo selecionado: ${activeGroup?.name ?: "Nenhum (abra a aba Caixas)"}")
                    Text("• Gate G1 (Mesma música em 2+ caixas): ${if (capabilities.isGateG1Passed) "VERIFIED" else "Aguardando confirmação T1"}")
                    Text("• Gate G2 (Isolamento individual DSP): ${if (capabilities.isGateG2Passed) "VERIFIED" else "Modo compartilhado simples ativo"}")
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Modo 2º Plano (YouTube, Spotify, Deezer)", fontWeight = FontWeight.SemiBold)
                            Text(
                                text = backgroundStatus.statusSummaryPt,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Switch(
                            checked = backgroundStatus.isRunningInBackground,
                            onCheckedChange = onToggleBackgroundHub
                        )
                    }
                    OutlinedButton(onClick = onOpenMediaOutputSwitcher) {
                        Text("Abrir Seletor de Saída (troca de rota)")
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text("Ações Rápidas", fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenSoundCheck) {
                            Text("Teste de Som & Equalizador")
                        }
                        Button(onClick = onQuickPartyMode) {
                            Text("Iniciar Modo Festa")
                        }
                        OutlinedButton(onClick = onOpenGroups) {
                            Text("Configurar Caixas")
                        }
                        OutlinedButton(onClick = onOpenSync) {
                            Text("SLT Sync (12 Sinais)")
                        }
                        OutlinedButton(onClick = onOpenPlayer) {
                            Text("Player & 2º Plano")
                        }
                        OutlinedButton(onClick = onOpenDiagnostics) {
                            Text("Diagnóstico P0 (T0–T10)")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProfilesScreen(
    profiles: List<SyncProfileModel>,
    currentRouteGeneration: Long
) {
    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Perfis de Sincronização de Caixas",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Distingue valores medidos, aplicados e validados. Perfis capturados em rotas antigas exigem revalidação antes de aplicação automática.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        if (profiles.isEmpty()) {
            item {
                Text("Nenhum perfil salvo ainda. Execute a medição de 12 sinais na aba Sincronia.")
            }
        } else {
            items(profiles, key = { it.profileId }) { p ->
                val isStale = p.routeGenerationAtCapture != currentRouteGeneration
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = "${p.environmentName} — ${if (isStale) "STALE (Rota alterada, revalidar)" else p.status.labelPt}",
                            fontWeight = FontWeight.Bold
                        )
                        Text("Backend: ${p.backendKind.displayNamePt} · Microfone: ${p.microphoneTypeLabel}")
                        p.endpoints.forEach { ep ->
                            Text(
                                text = "• ${ep.speakerName}: Mediana ${"%.1f".format(ep.medianLatencyUs / 1000.0)} ms · Compensação +${"%.1f".format(ep.totalTargetDelayUs / 1000.0)} ms",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsScreen(
    darkTheme: Boolean,
    reduceMotion: Boolean,
    onToggleDarkTheme: (Boolean) -> Unit,
    onToggleReduceMotion: (Boolean) -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "Configurações, Acessibilidade e Privacidade",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Tema Escuro SLT (Preto & Laranja)", fontWeight = FontWeight.Medium)
                    Switch(checked = darkTheme, onCheckedChange = onToggleDarkTheme)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Reduzir Animações Visuais (Acessibilidade)", fontWeight = FontWeight.Medium)
                    Switch(checked = reduceMotion, onCheckedChange = onToggleReduceMotion)
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Compromissos de Segurança e Privacidade", fontWeight = FontWeight.SemiBold)
                Text("• Sem root, sem modificação de firmware e sem reflexão de APIs ocultas.", style = MaterialTheme.typography.bodySmall)
                Text("• Zero telemetria externa e zero gravação permanente de microfone.", style = MaterialTheme.typography.bodySmall)
                Text("• Relatórios de diagnóstico redigem endereços MAC e build fingerprint por padrão.", style = MaterialTheme.typography.bodySmall)
                Text("• Idioma padrão: Português (pt-BR) · Smells Like Tech v${BuildConfig.VERSION_NAME}", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}


@Composable
private fun AboutScreen(updateState: AppUpdateStatus, onCheck: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    LazyColumn(
        modifier = Modifier.fillMaxSize().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text("Sobre", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.semantics { heading() })
            Text("SLT Audio Hub · ${BuildConfig.VERSION_NAME}", fontWeight = FontWeight.Bold)
            Text("Build ${BuildConfig.VERSION_CODE} · Smells Like Tech", style = MaterialTheme.typography.bodySmall)
        }
        item {
            Text("Central multicaixas com SLT Receiver por Wi-Fi, sincronização por relógio e calibração acústica, volume/EQ/canal/atraso por caixa, arquivos locais e captura autorizada de players compatíveis.")
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Novidades na 0.6.0-beta.1", fontWeight = FontWeight.Bold)
                    Text("• Reconexão real do Receiver: socket recriado, retry automático e erros de Wi-Fi visíveis.")
                    Text("• Captura autorizada de áudio de outros apps para os SLT Receivers, sem contornar DRM.")
                    Text("• Mesma timeline e ajustes individuais em 2 ou mais Receivers. A saída original do aparelho principal não é anunciada como isolada/sincronizada.")
                    Text("• Sobre e verificação de atualização também no SLT Receiver.")
                }
            }
        }
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Atualizações", fontWeight = FontWeight.Bold)
                    Text(
                        when (updateState) {
                            AppUpdateStatus.Idle -> "Consulte a versão publicada no portal."
                            AppUpdateStatus.Checking -> "Consultando o portal…"
                            AppUpdateStatus.Current -> "Você já tem a versão mais recente do portal."
                            AppUpdateStatus.Unavailable -> "Não foi possível consultar o portal. Tente novamente."
                            is AppUpdateStatus.Available -> "A versão ${updateState.version} está disponível."
                        }
                    )
                    if (updateState is AppUpdateStatus.Available) {
                        Button(onClick = { uriHandler.openUri(AudioHubUpdates.DOWNLOAD_URL) }) {
                            Text("Baixar atualização")
                        }
                    }
                    OutlinedButton(onClick = onCheck, enabled = updateState != AppUpdateStatus.Checking) {
                        Text("Verificar agora")
                    }
                }
            }
        }
        item {
            OutlinedButton(onClick = { uriHandler.openUri(AudioHubUpdates.PORTAL_PAGE) }) {
                Text("Abrir página no portal")
            }
        }
    }
}
