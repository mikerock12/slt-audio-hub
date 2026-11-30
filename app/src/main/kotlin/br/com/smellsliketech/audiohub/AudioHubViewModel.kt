package br.com.smellsliketech.audiohub

import android.app.Application
import android.os.Build
import android.os.PowerManager
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import br.com.smellsliketech.audiohub.audio.backend.fanout.AppFanoutBackend
import br.com.smellsliketech.audiohub.audio.backend.le.LeSharedBackend
import br.com.smellsliketech.audiohub.audio.backend.nativeaudio.NativePlaybackBackend
import br.com.smellsliketech.audiohub.audio.backend.network.WifiReceiverBackend
import br.com.smellsliketech.audiohub.audio.engine.EndpointControl
import br.com.smellsliketech.audiohub.audio.engine.OperationalStateMachine
import br.com.smellsliketech.audiohub.audio.engine.PlaybackBackend
import br.com.smellsliketech.audiohub.core.database.AudioHubDatabase
import br.com.smellsliketech.audiohub.core.database.DiagnosticEventEntity
import br.com.smellsliketech.audiohub.core.database.DiagnosticReportExporter
import br.com.smellsliketech.audiohub.core.database.GroupEntity
import br.com.smellsliketech.audiohub.core.database.GroupMemberEntity
import br.com.smellsliketech.audiohub.core.database.SpeakerEntity
import br.com.smellsliketech.audiohub.core.database.SyncProfileEntity
import br.com.smellsliketech.audiohub.core.database.UserPreferencesStore
import br.com.smellsliketech.audiohub.core.database.VersionedDiagnosticExport
import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.BackendResult
import br.com.smellsliketech.audiohub.core.model.BackendSelectionPolicy
import br.com.smellsliketech.audiohub.core.model.BenchExperimentId
import br.com.smellsliketech.audiohub.core.model.BenchExperimentRecord
import br.com.smellsliketech.audiohub.core.model.CapabilityKey
import br.com.smellsliketech.audiohub.core.model.CapabilityState
import br.com.smellsliketech.audiohub.core.model.ChannelMatrixModel
import br.com.smellsliketech.audiohub.core.model.ChannelPresetKind
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.GroupMemberConfig
import br.com.smellsliketech.audiohub.core.model.MotionConfig
import br.com.smellsliketech.audiohub.core.model.MotionPresetModel
import br.com.smellsliketech.audiohub.core.model.OperationalPhase
import br.com.smellsliketech.audiohub.core.model.ProbeMeasurementSummary
import br.com.smellsliketech.audiohub.core.model.ProbeSpec
import br.com.smellsliketech.audiohub.core.model.QaVerdict
import br.com.smellsliketech.audiohub.core.model.RedactionPolicy
import br.com.smellsliketech.audiohub.core.model.SourceSpec
import br.com.smellsliketech.audiohub.core.model.SpeakerDevice
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import br.com.smellsliketech.audiohub.core.model.SpeakerRoleModel
import br.com.smellsliketech.audiohub.core.model.SyncProfileModel
import br.com.smellsliketech.audiohub.core.model.SyncProfileStatus
import br.com.smellsliketech.audiohub.core.model.TestSignalKind
import br.com.smellsliketech.audiohub.core.model.TransportKind
import br.com.smellsliketech.audiohub.core.platform.PermissionHelper
import br.com.smellsliketech.audiohub.core.platform.PlatformAudioInspector
import br.com.smellsliketech.audiohub.feature.calibration.AcousticCalibrationRunner
import br.com.smellsliketech.audiohub.feature.calibration.CalibrationStatsPlanner
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

class AudioHubViewModel(application: Application) : AndroidViewModel(application) {

    private val appContext = application.applicationContext
    val inspector = PlatformAudioInspector(appContext)
    private val database = AudioHubDatabase.getInstance(appContext)
    private val dao = database.dao()
    val prefs = UserPreferencesStore(appContext)
    val stateMachine = OperationalStateMachine()

    private val oemSharedBackend = NativePlaybackBackend(appContext, inspector, BackendKind.OEM_SHARED)
    private val appSingleBackend = NativePlaybackBackend(appContext, inspector, BackendKind.APP_SINGLE)
    private val appFanoutBackend = AppFanoutBackend(inspector)
    private val leSharedBackend = LeSharedBackend(inspector, oemSharedBackend)
    private val wifiReceiverBackend = WifiReceiverBackend()
    private val calibrationRunner = AcousticCalibrationRunner(inspector)

    private val jsonCodec = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _extraEndpoints = MutableStateFlow<List<SpeakerDevice>>(emptyList())
    private val _selectedSpeakerIds = MutableStateFlow<Set<EndpointId>>(emptySet())
    val selectedSpeakerIds: StateFlow<Set<EndpointId>> = _selectedSpeakerIds.asStateFlow()

    private val _selectedBackend = MutableStateFlow(BackendKind.OEM_SHARED)
    val selectedBackend: StateFlow<BackendKind> = _selectedBackend.asStateFlow()

    private val _savedGroups = MutableStateFlow<List<SpeakerGroup>>(emptyList())
    val savedGroups: StateFlow<List<SpeakerGroup>> = _savedGroups.asStateFlow()

    private val _activeGroup = MutableStateFlow<SpeakerGroup?>(null)
    val activeGroup: StateFlow<SpeakerGroup?> = _activeGroup.asStateFlow()

    private val _selectedSafUri = MutableStateFlow<SourceSpec.LocalSafUri?>(null)
    val selectedSafUri: StateFlow<SourceSpec.LocalSafUri?> = _selectedSafUri.asStateFlow()

    private val _experiments = MutableStateFlow(
        BenchExperimentId.entries.map { BenchExperimentRecord(experiment = it) }
    )
    val experiments: StateFlow<List<BenchExperimentRecord>> = _experiments.asStateFlow()

    private val _lastExportMessage = MutableStateFlow<String?>(null)
    val lastExportMessage: StateFlow<String?> = _lastExportMessage.asStateFlow()

    private val _isCalibrating = MutableStateFlow(false)
    val isCalibrating: StateFlow<Boolean> = _isCalibrating.asStateFlow()

    private val _calibratingSpeakerName = MutableStateFlow<String?>(null)
    val calibratingSpeakerName: StateFlow<String?> = _calibratingSpeakerName.asStateFlow()

    private val _calibrationValidCount = MutableStateFlow(0)
    val calibrationValidCount: StateFlow<Int> = _calibrationValidCount.asStateFlow()

    private val _latestProbe = MutableStateFlow<ProbeMeasurementSummary?>(null)
    val latestProbe: StateFlow<ProbeMeasurementSummary?> = _latestProbe.asStateFlow()

    private val _draftSyncProfile = MutableStateFlow<SyncProfileModel?>(null)
    val draftSyncProfile: StateFlow<SyncProfileModel?> = _draftSyncProfile.asStateFlow()

    private val _motionConfig = MutableStateFlow(MotionConfig())
    val motionConfig: StateFlow<MotionConfig> = _motionConfig.asStateFlow()

    private val _uiBannerMessage = MutableStateFlow("Pronto. Conecte duas ou mais caixas Bluetooth ou use o Diagnóstico P0.")
    val uiBannerMessage: StateFlow<String> = _uiBannerMessage.asStateFlow()

    private val speakerCalibrationAccumulator =
        mutableMapOf<EndpointId, Pair<String, CalibrationStatsPlanner.RobustSummary>>()
    private var calibrationJob: Job? = null

    val savedSyncProfiles: StateFlow<List<SyncProfileModel>> = dao.observeSyncProfiles()
        .map { rows ->
            rows.mapNotNull { entity ->
                runCatching {
                    val endpoints = jsonCodec.decodeFromString<List<br.com.smellsliketech.audiohub.core.model.EndpointCalibrationRecord>>(
                        entity.measuredEndpointsJson
                    )
                    SyncProfileModel(
                        profileId = entity.profileId,
                        environmentName = entity.environmentName,
                        groupId = entity.groupId,
                        backendKind = runCatching { BackendKind.valueOf(entity.backendKind) }.getOrDefault(BackendKind.OEM_SHARED),
                        sampleRateHz = entity.sampleRateHz,
                        microphoneTypeLabel = entity.microphoneType,
                        routeGenerationAtCapture = entity.routeGenerationAtCapture,
                        status = runCatching { SyncProfileStatus.valueOf(entity.status) }.getOrDefault(SyncProfileStatus.MEASURED_ONLY),
                        endpoints = endpoints,
                        createdAtEpochMs = entity.createdAtEpochMs
                    )
                }.getOrNull()
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    init {
        inspector.startObserving()
        // Monitor thermal severity per §11: automatically suspend optional Motion Surround under severe thermal stress
        viewModelScope.launch {
            inspector.thermalStatus.collect { status ->
                if (status >= PowerManager.THERMAL_STATUS_SEVERE && _motionConfig.value.enabled) {
                    _motionConfig.value = _motionConfig.value.copy(enabled = false)
                    _uiBannerMessage.value = "Proteção térmica ativa: Motion Surround suspenso temporariamente sob aquecimento severo."
                }
            }
        }
        viewModelScope.launch {
            dao.observeGroups().collect { entities ->
                val hydrated = entities.map { g ->
                    val members = dao.getMembersForGroup(g.groupId).map { m ->
                        GroupMemberConfig(
                            endpointId = EndpointId(m.speakerId),
                            displayName = m.displayName,
                            orderIndex = m.orderIndex,
                            role = runCatching { SpeakerRoleModel.valueOf(m.role) }.getOrDefault(SpeakerRoleModel.STEREO_MIRROR),
                            posXNormalized = m.posX,
                            posYNormalized = m.posY,
                            trimGainDb = m.gainDb,
                            manualDelayTrimUs = m.manualDelayTrimUs
                        )
                    }
                    SpeakerGroup(
                        groupId = g.groupId,
                        name = g.groupName,
                        preferredBackend = runCatching { BackendKind.valueOf(g.preferredBackend) }.getOrDefault(BackendKind.OEM_SHARED),
                        members = members,
                        channelPreset = runCatching { ChannelPresetKind.valueOf(g.channelPreset) }.getOrDefault(ChannelPresetKind.PARTY_MIRROR),
                        activeSyncProfileId = g.activeSyncProfileId,
                        createdAtEpochMs = g.createdAtEpochMs
                    )
                }
                _savedGroups.value = hydrated
                if (_activeGroup.value == null && hydrated.isNotEmpty()) {
                    _activeGroup.value = hydrated.first()
                }
            }
        }
    }

    fun combinedSpeakers(): List<SpeakerDevice> =
        (inspector.speakers.value + _extraEndpoints.value).distinctBy { it.id }

    fun hasBluetoothPermission(): Boolean = PermissionHelper.hasBluetoothConnect(appContext)
    fun hasMicPermission(): Boolean = PermissionHelper.hasRecordAudio(appContext)

    fun refreshRoutes() {
        inspector.refreshSnapshot("Atualizacao manual UI")
        _uiBannerMessage.value = "Rotas de áudio e Bluetooth atualizadas."
    }

    fun toggleSpeakerSelection(id: EndpointId) {
        val next = _selectedSpeakerIds.value.toMutableSet()
        if (!next.add(id)) next.remove(id)
        _selectedSpeakerIds.value = next
        val chosen = combinedSpeakers().filter { it.id in next }
        _selectedBackend.value = BackendSelectionPolicy.recommendBackend(
            members = chosen,
            capabilities = inspector.capabilities.value,
            needsIndividualDsp = false
        )
    }

    fun selectBackendExplicitly(kind: BackendKind) {
        _selectedBackend.value = kind
    }

    fun addLanReceiverEndpoint(label: String) {
        val clean = label.ifBlank { "SLT Receiver LAN" }
        val dev = SpeakerDevice(
            id = EndpointId("lan-${UUID.randomUUID().toString().take(6)}"),
            aliasName = clean,
            transport = TransportKind.WIFI_LAN_RECEIVER,
            redactedAddress = "LAN-AES256-GCM",
            isBonded = true,
            isConnected = true,
            isActiveOutputRoute = true,
            reportedCodec = "PCM/LAN Autenticado"
        )
        _extraEndpoints.value = _extraEndpoints.value + dev
        toggleSpeakerSelection(dev.id)
    }

    fun addVirtualBenchFixturePair() {
        val a = SpeakerDevice(
            id = EndpointId("fixture-a"),
            aliasName = "Fixture Virtual Caixa A (Simulação)",
            transport = TransportKind.VIRTUAL_FIXTURE,
            redactedAddress = "SIMULACAO-HOST",
            isBonded = true,
            isConnected = true,
            isActiveOutputRoute = false,
            reportedCodec = "Simulação (Não certifica hardware)"
        )
        val b = SpeakerDevice(
            id = EndpointId("fixture-b"),
            aliasName = "Fixture Virtual Caixa B (Simulação)",
            transport = TransportKind.VIRTUAL_FIXTURE,
            redactedAddress = "SIMULACAO-HOST",
            isBonded = true,
            isConnected = true,
            isActiveOutputRoute = false,
            reportedCodec = "Simulação (Não certifica hardware)"
        )
        _extraEndpoints.value = (_extraEndpoints.value + listOf(a, b)).distinctBy { it.id }
        _selectedSpeakerIds.value = setOf(a.id, b.id)
        _uiBannerMessage.value = "Par de simulação virtual carregado (marcado como SIMULAÇÃO — nunca certifica hardware físico)."
    }

    fun saveAndActivateGroup(name: String) {
        val all = combinedSpeakers().associateBy { it.id }
        val chosen = _selectedSpeakerIds.value.mapNotNull { all[it] }
        if (chosen.isEmpty()) return

        val groupId = "grp-${UUID.randomUUID().toString().take(8)}"
        val members = chosen.mapIndexed { idx, spk ->
            val x = if (chosen.size == 1) 0.5f else (0.2f + (0.6f * idx / (chosen.size - 1).coerceAtLeast(1)))
            GroupMemberConfig(
                endpointId = spk.id,
                displayName = spk.aliasName,
                orderIndex = idx,
                role = SpeakerRoleModel.STEREO_MIRROR,
                posXNormalized = x,
                posYNormalized = 0.28f
            )
        }
        val group = SpeakerGroup(
            groupId = groupId,
            name = name.trim(),
            preferredBackend = _selectedBackend.value,
            members = members,
            createdAtEpochMs = System.currentTimeMillis()
        )
        _activeGroup.value = group
        speakerCalibrationAccumulator.clear()

        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val spkEntities = chosen.map { spk ->
                SpeakerEntity(
                    speakerId = spk.id.value,
                    aliasName = spk.aliasName,
                    transport = spk.transport.name,
                    redactedAddress = spk.redactedAddress,
                    capabilitiesJson = "{}",
                    lastSeenEpochMs = now
                )
            }
            val grpEntity = GroupEntity(
                groupId = group.groupId,
                groupName = group.name,
                preferredBackend = group.preferredBackend.name,
                channelPreset = group.channelPreset.name,
                activeSyncProfileId = null,
                createdAtEpochMs = group.createdAtEpochMs
            )
            val memEntities = members.map { m ->
                GroupMemberEntity(
                    groupId = group.groupId,
                    speakerId = m.endpointId.value,
                    displayName = m.displayName,
                    orderIndex = m.orderIndex,
                    role = m.role.name,
                    posX = m.posXNormalized,
                    posY = m.posYNormalized,
                    gainDb = m.trimGainDb,
                    manualDelayTrimUs = m.manualDelayTrimUs
                )
            }
            dao.saveGroupAtomically(spkEntities, grpEntity, memEntities)
            stateMachine.transition(OperationalPhase.GROUP_READY, "Grupo '${group.name}' salvo e ativo.", group.preferredBackend, group)
            _uiBannerMessage.value = "Grupo '${group.name}' ativado (${members.size} saída(s), ${group.preferredBackend.displayNamePt})."
        }
    }

    fun activateExistingGroup(group: SpeakerGroup) {
        _activeGroup.value = group
        _selectedBackend.value = group.preferredBackend
        viewModelScope.launch {
            stateMachine.transition(OperationalPhase.GROUP_READY, "Grupo '${group.name}' ativado.", group.preferredBackend, group)
            _uiBannerMessage.value = "Grupo '${group.name}' carregado."
        }
    }

    fun onSafUriSelected(uriString: String, title: String) {
        _selectedSafUri.value = SourceSpec.LocalSafUri(uriString, title)
        _uiBannerMessage.value = "Arquivo selecionado via SAF: $title"
    }

    fun playActiveSource() {
        viewModelScope.launch {
            val group = _activeGroup.value
            val backend = backendFor(group?.preferredBackend ?: BackendKind.OEM_SHARED)
            if (group != null) {
                when (val prep = backend.prepare(group)) {
                    is BackendResult.NeedsUserAction -> {
                        _uiBannerMessage.value = prep.instructionPt
                    }
                    is BackendResult.Unsupported -> {
                        _uiBannerMessage.value = prep.reasonPt
                        return@launch
                    }
                    is BackendResult.Error -> {
                        _uiBannerMessage.value = prep.messagePt
                        return@launch
                    }
                    else -> Unit
                }
            }
            val src: SourceSpec = _selectedSafUri.value
                ?: SourceSpec.ProceduralTestTone(TestSignalKind.PROCEDURAL_STEREO_DEMO, durationMs = 15_000, gainDbfs = -16f)
            when (val res = backend.start(src)) {
                BackendResult.Ok -> {
                    stateMachine.transition(OperationalPhase.PLAYING, "Reproduzindo em ${backend.kind.displayNamePt}", backend.kind, group)
                    _uiBannerMessage.value = "Reproduzindo fonte única em ${backend.kind.displayNamePt}."
                }
                is BackendResult.Error -> _uiBannerMessage.value = res.messagePt
                is BackendResult.Unsupported -> _uiBannerMessage.value = res.reasonPt
                else -> Unit
            }
        }
    }

    fun pausePlayback() {
        viewModelScope.launch {
            activeBackendInstance().pause()
            stateMachine.transition(OperationalPhase.PAUSED, "Reprodução pausada.")
            _uiBannerMessage.value = "Reprodução pausada."
        }
    }

    fun stopPlayback() {
        viewModelScope.launch {
            activeBackendInstance().stop()
            stateMachine.transition(OperationalPhase.GROUP_READY, "Reprodução encerrada.")
            _uiBannerMessage.value = "Reprodução parada."
        }
    }

    fun activateExternalAppPassiveMode() {
        viewModelScope.launch {
            oemSharedBackend.start(SourceSpec.SystemNativeExternalApp())
            stateMachine.transition(
                OperationalPhase.PLAYING,
                "Modo nativo ativo: o sistema Android/HyperOS distribui o áudio do app externo.",
                BackendKind.OEM_SHARED
            )
            _uiBannerMessage.value = "Modo passivo OEM_SHARED pronto: abra seu player externo (Spotify/YouTube) com o Dual Audio ativo."
        }
    }

    fun emergencyStopAllAudio() {
        calibrationJob?.cancel()
        _isCalibrating.value = false
        viewModelScope.launch {
            oemSharedBackend.stop()
            appSingleBackend.stop()
            appFanoutBackend.stop()
            leSharedBackend.stop()
            wifiReceiverBackend.stop()
            stateMachine.emergencyStopAndReset("Parada de emergência acionada: áudio e sondas interrompidos.")
            _uiBannerMessage.value = "Parada de emergência concluída: todos os fluxos de áudio e calibração foram interrompidos."
        }
    }

    fun playDiagnosticSignal(kind: TestSignalKind, gainDbfs: Float = -20f) {
        viewModelScope.launch {
            oemSharedBackend.start(SourceSpec.ProceduralTestTone(kind, durationMs = 4_000, gainDbfs = gainDbfs))
            _uiBannerMessage.value = "Emitindo sinal seguro: ${kind.labelPt}"
        }
    }

    fun runFanoutProbeT5() {
        val group = _activeGroup.value
        if (group == null || group.members.size < 2) {
            _uiBannerMessage.value = "Selecione um grupo com pelo menos 2 caixas para executar a prova T5."
            return
        }
        viewModelScope.launch {
            val obs = appFanoutBackend.runRouteIsolationProbeT5(group)
            _uiBannerMessage.value = if (obs.hasDistinctNonConvergingRoutes) {
                "Prova T5: rotas reportadas distintas (${obs.effectiveRoutedDeviceIds}). Confirme T6 acusticamente para liberar Gate G2!"
            } else {
                "Prova T5: o Android convergiu os AudioTracks para a mesma saída (${obs.effectiveRoutedDeviceIds}). Use OEM_SHARED ou SLT Receiver LAN."
            }
        }
    }

    fun updateExperimentVerdict(id: BenchExperimentId, verdict: QaVerdict) {
        val now = System.currentTimeMillis()
        _experiments.value = _experiments.value.map {
            if (it.experiment == id) it.copy(verdict = verdict, notes = "Atualizado manualmente em bancada", updatedAtEpochMs = now)
            else it
        }
        if (id == BenchExperimentId.T1 && verdict == QaVerdict.PASS) {
            val count = (_activeGroup.value?.members?.size ?: 2).coerceAtLeast(2)
            inspector.updateCapabilityEvidence(CapabilityKey.SHARED_PLAYBACK, CapabilityState.VERIFIED, "Bancada T1 PASS", count)
            inspector.updateCapabilityEvidence(CapabilityKey.MAX_VERIFIED_SHARED_OUTPUTS, CapabilityState.VERIFIED, "Bancada T1 PASS", count)
        }
        if (id == BenchExperimentId.T6 && verdict == QaVerdict.PASS) {
            val count = (_activeGroup.value?.members?.size ?: 2).coerceAtLeast(2)
            inspector.updateCapabilityEvidence(CapabilityKey.SELECT_ONE_OUTPUT, CapabilityState.VERIFIED, "Bancada T6 PASS", count)
            inspector.updateCapabilityEvidence(CapabilityKey.INDEPENDENT_PCM, CapabilityState.VERIFIED, "Bancada T6 PASS", count)
            inspector.updateCapabilityEvidence(CapabilityKey.MAX_VERIFIED_INDEPENDENT_OUTPUTS, CapabilityState.VERIFIED, "Bancada T6 PASS", count)
            inspector.updateCapabilityEvidence(CapabilityKey.PER_ENDPOINT_CHANNEL, CapabilityState.VERIFIED, "Bancada T6 PASS", count)
        }
        if (id == BenchExperimentId.T7 && verdict == QaVerdict.PASS) {
            inspector.updateCapabilityEvidence(CapabilityKey.PER_ENDPOINT_DELAY, CapabilityState.VERIFIED, "Bancada T7 PASS")
        }
        viewModelScope.launch {
            dao.insertDiagnosticEvent(
                DiagnosticEventEntity(
                    category = "BENCH_MATRIX",
                    experimentCode = id.code,
                    verdict = verdict.name,
                    redactedSummary = "${id.code} marcado como ${verdict.name}",
                    createdAtEpochMs = now
                )
            )
        }
    }

    fun exportRedactedDiagnosticReports() {
        viewModelScope.launch {
            val export = VersionedDiagnosticExport(
                generatedAtIso = ZonedDateTime.now().format(DateTimeFormatter.ISO_OFFSET_DATE_TIME),
                deviceManufacturer = Build.MANUFACTURER,
                deviceModel = Build.MODEL,
                androidRelease = Build.VERSION.RELEASE ?: "N/D",
                sdkInt = Build.VERSION.SDK_INT,
                redactedFingerprint = RedactionPolicy.redactFingerprint(Build.FINGERPRINT, redact = true),
                capabilities = inspector.capabilities.value,
                experiments = _experiments.value,
                syncProfiles = savedSyncProfiles.value
            )
            val dir = File(appContext.filesDir, "diagnostics").apply { mkdirs() }
            val jsonFile = File(dir, "slt_diagnostic_report_redacted.json")
            val mdFile = File(dir, "slt_diagnostic_report_redacted.md")
            jsonFile.writeText(DiagnosticReportExporter.toRedactedJson(export))
            mdFile.writeText(DiagnosticReportExporter.toRedactedMarkdown(export))
            _lastExportMessage.value = "Relatórios redigidos salvos em: ${dir.absolutePath}"
        }
    }

    fun startSpeakerCalibration(member: GroupMemberConfig, probeGainDbfs: Float) {
        val group = _activeGroup.value ?: return
        calibrationJob?.cancel()
        calibrationJob = viewModelScope.launch {
            pausePlayback()
            _isCalibrating.value = true
            _calibratingSpeakerName.value = member.displayName
            _calibrationValidCount.value = 0
            stateMachine.transition(OperationalPhase.CALIBRATING, "Calibrando ${member.displayName} (12 sinais)")

            val devInfoId = combinedSpeakers().firstOrNull { it.id == member.endpointId }?.androidAudioDeviceId
            val result = calibrationRunner.measureSingleSpeakerTwelveProbes(
                preferredOutputDeviceId = devInfoId,
                probeGainDbfs = probeGainDbfs
            ) { validSoFar, _, latest ->
                _calibrationValidCount.value = validSoFar
                _latestProbe.value = latest
            }

            _isCalibrating.value = false
            result.onSuccess { (micLabel, events) ->
                val summary = CalibrationStatsPlanner.summarizeProbes(events)
                speakerCalibrationAccumulator[member.endpointId] = member.displayName to summary
                rebuildDraftProfile(group, micLabel)
                _uiBannerMessage.value = "Caixa '${member.displayName}' medida: ${summary.acceptedCount}/12 válidos (mediana ${"%.1f".format(summary.medianUs / 1000.0)} ms)."
            }.onFailure { err ->
                _uiBannerMessage.value = "Calibração interrompida: ${err.message}"
            }
            stateMachine.transition(OperationalPhase.GROUP_READY, "Calibração finalizada para ${member.displayName}")
        }
    }

    fun runSyntheticBenchCalibrationFixture(envName: String) {
        val group = _activeGroup.value ?: SpeakerGroup(
            groupId = "grp-fixture",
            name = "Grupo Fixture Simulação",
            preferredBackend = BackendKind.OEM_SHARED,
            members = listOf(
                GroupMemberConfig(EndpointId("fixture-a"), "Caixa A (Simulada 125 ms)", 0),
                GroupMemberConfig(EndpointId("fixture-b"), "Caixa B (Simulada 340 ms)", 1)
            )
        ).also { _activeGroup.value = it }

        val fakeLatencies = listOf(125_000L, 210_000L, 340_000L)
        speakerCalibrationAccumulator.clear()
        group.members.forEachIndexed { idx, member ->
            val baseUs = fakeLatencies[idx % fakeLatencies.size]
            val probes = (1..12).map { p ->
                ProbeMeasurementSummary(p, baseUs + (p % 3) * 80L, 0.94f, 25f, clipped = false, accepted = true)
            }
            speakerCalibrationAccumulator[member.endpointId] =
                member.displayName to CalibrationStatsPlanner.summarizeProbes(probes)
        }
        rebuildDraftProfile(group, "SIMULACAO_FIXTURE_HOST (Não certifica hardware)", envName)
        _uiBannerMessage.value = "Fixture sintética 12/12 processada (marcada como simulação)."
    }

    fun cancelCalibrationImmediately() {
        calibrationJob?.cancel()
        _isCalibrating.value = false
        _uiBannerMessage.value = "Calibração cancelada imediatamente pelo usuário."
    }

    fun adjustDraftManualTrimMs(endpointId: EndpointId, deltaMs: Float) {
        val draft = _draftSyncProfile.value ?: return
        val deltaUs = (deltaMs * 1000f).toLong()
        val updated = draft.copy(
            endpoints = draft.endpoints.map { ep ->
                if (ep.endpointId == endpointId) {
                    ep.copy(manualTrimUs = (ep.manualTrimUs + deltaUs).coerceIn(-200_000L, 200_000L))
                } else {
                    ep
                }
            }
        )
        _draftSyncProfile.value = updated
    }

    fun applyAndValidateDraftProfile() {
        val draft = _draftSyncProfile.value ?: return
        if (!inspector.capabilities.value.canApplyPerEndpointDelay) {
            _uiBannerMessage.value = "Controle individual de delay não suportado neste modo; perfil permanece MEASURED_ONLY."
            return
        }
        viewModelScope.launch {
            val ctrl = activeEndpointControl() ?: return@launch
            draft.endpoints.forEach { ep ->
                ctrl.setDelay(ep.endpointId, ep.totalTargetDelayUs)
            }
            _draftSyncProfile.value = draft.copy(status = SyncProfileStatus.APPLIED_UNVERIFIED)
            _uiBannerMessage.value = "Compensações de atraso aplicadas suavemente. Execute revalidação acústica com o grupo ativo para obter selo SYNC_VERIFIED."
        }
    }

    fun saveDraftSyncProfile(environmentName: String) {
        val draft = _draftSyncProfile.value?.copy(
            environmentName = environmentName.ifBlank { "Sala Principal" }
        ) ?: return
        _draftSyncProfile.value = draft
        viewModelScope.launch {
            // Ensure parent group exists in Room if saving from a virtual fixture
            val group = _activeGroup.value
            if (group != null) {
                dao.upsertGroup(
                    GroupEntity(
                        groupId = group.groupId,
                        groupName = group.name,
                        preferredBackend = group.preferredBackend.name,
                        channelPreset = group.channelPreset.name,
                        activeSyncProfileId = draft.profileId,
                        createdAtEpochMs = group.createdAtEpochMs
                    )
                )
            }
            dao.upsertSyncProfile(
                SyncProfileEntity(
                    profileId = draft.profileId,
                    environmentName = draft.environmentName,
                    groupId = draft.groupId,
                    backendKind = draft.backendKind.name,
                    sampleRateHz = draft.sampleRateHz,
                    microphoneType = draft.microphoneTypeLabel,
                    routeGenerationAtCapture = draft.routeGenerationAtCapture,
                    status = draft.status.name,
                    measuredEndpointsJson = jsonCodec.encodeToString(draft.endpoints),
                    appliedDelaysJson = if (draft.status == SyncProfileStatus.APPLIED_UNVERIFIED || draft.status == SyncProfileStatus.SYNC_VERIFIED) {
                        jsonCodec.encodeToString(draft.endpoints.associate { it.endpointId.value to it.totalTargetDelayUs })
                    } else {
                        null
                    },
                    verifiedReportJson = null,
                    createdAtEpochMs = draft.createdAtEpochMs
                )
            )
            _uiBannerMessage.value = "Perfil '${draft.environmentName}' salvo com status ${draft.status.name}."
        }
    }

    fun selectChannelPreset(preset: ChannelPresetKind) {
        val group = _activeGroup.value ?: return
        val updatedMembers = group.members.mapIndexed { idx, m ->
            val role = when (preset) {
                ChannelPresetKind.PARTY_MIRROR -> SpeakerRoleModel.STEREO_MIRROR
                ChannelPresetKind.SEPARATED_STEREO -> if (idx % 2 == 0) SpeakerRoleModel.LEFT else SpeakerRoleModel.RIGHT
                ChannelPresetKind.THREE_CHANNEL_LCR -> when (idx) {
                    0 -> SpeakerRoleModel.LEFT
                    1 -> SpeakerRoleModel.CENTER
                    else -> SpeakerRoleModel.RIGHT
                }
                ChannelPresetKind.QUAD_2L_2R -> if (idx < 2) SpeakerRoleModel.LEFT else SpeakerRoleModel.RIGHT
                ChannelPresetKind.FIVE_2L_C_2R -> when (idx) {
                    0, 1 -> SpeakerRoleModel.LEFT
                    2 -> SpeakerRoleModel.CENTER
                    else -> SpeakerRoleModel.RIGHT
                }
                ChannelPresetKind.STEREO_2_1 -> when (idx) {
                    0 -> SpeakerRoleModel.LEFT
                    1 -> SpeakerRoleModel.RIGHT
                    else -> SpeakerRoleModel.SUBWOOFER_LFE
                }
                ChannelPresetKind.FREE_LAYOUT -> m.role
            }
            m.copy(role = role)
        }
        val next = group.copy(channelPreset = preset, members = updatedMembers)
        _activeGroup.value = next
        pushMatricesToBackend(next)
    }

    fun assignSpeakerRole(endpointId: EndpointId, role: SpeakerRoleModel) {
        val group = _activeGroup.value ?: return
        val next = group.copy(
            channelPreset = ChannelPresetKind.FREE_LAYOUT,
            members = group.members.map { if (it.endpointId == endpointId) it.copy(role = role) else it }
        )
        _activeGroup.value = next
        pushMatricesToBackend(next)
    }

    fun moveSpeaker2D(endpointId: EndpointId, nx: Float, ny: Float) {
        val group = _activeGroup.value ?: return
        _activeGroup.value = group.copy(
            members = group.members.map {
                if (it.endpointId == endpointId) it.copy(posXNormalized = nx, posYNormalized = ny) else it
            }
        )
    }

    fun identifySpeaker(endpointId: EndpointId) {
        viewModelScope.launch {
            val ctrl = activeEndpointControl() ?: return@launch
            ctrl.playProbe(endpointId, ProbeSpec(TestSignalKind.SAFE_CHIRP_500_6000, durationMs = 120, gainDbfs = -20f))
            _uiBannerMessage.value = "Sinal de identificação enviado ao destino selecionado."
        }
    }

    fun updateMotionConfig(next: MotionConfig) {
        _motionConfig.value = next
        viewModelScope.launch {
            activeEndpointControl()?.configureMotion(next)
        }
    }

    fun selectMotionPreset(preset: MotionPresetModel) {
        val cur = _motionConfig.value
        updateMotionConfig(
            cur.copy(
                preset = preset,
                mode = preset.mode,
                periodSec = preset.periodSec,
                depthZeroToOne = preset.depthPercent / 100f
            )
        )
    }

    private fun pushMatricesToBackend(group: SpeakerGroup) {
        viewModelScope.launch {
            val ctrl = activeEndpointControl() ?: return@launch
            group.members.forEach { m ->
                val xoverMode = when {
                    group.channelPreset != ChannelPresetKind.STEREO_2_1 -> 0
                    m.role == SpeakerRoleModel.SUBWOOFER_LFE -> 2
                    else -> 1
                }
                ctrl.setMatrix(
                    m.endpointId,
                    ChannelMatrixModel(gainDb = m.trimGainDb, crossoverHz = 95f, crossoverModeOrdinal = xoverMode)
                )
            }
        }
    }

    private fun rebuildDraftProfile(group: SpeakerGroup, micLabel: String, envName: String = "Sala de Estar") {
        val summaries = group.members.mapNotNull { m ->
            val pair = speakerCalibrationAccumulator[m.endpointId] ?: return@mapNotNull null
            Triple(m.endpointId, pair.first, pair.second)
        }
        if (summaries.isEmpty()) return
        val canDelay = inspector.capabilities.value.canApplyPerEndpointDelay ||
            group.preferredBackend == BackendKind.WIFI_RECEIVER
        _draftSyncProfile.value = CalibrationStatsPlanner.buildProfileFromSpeakerSummaries(
            environmentName = envName,
            groupId = group.groupId,
            backendKind = group.preferredBackend,
            canControlIndividualDelay = canDelay,
            sampleRateHz = 48_000,
            microphoneLabel = micLabel,
            routeGeneration = inspector.currentRouteGeneration(),
            speakerRawSummaries = summaries
        )
    }

    private fun activeBackendInstance(): PlaybackBackend =
        backendFor(_activeGroup.value?.preferredBackend ?: _selectedBackend.value)

    private fun activeEndpointControl(): EndpointControl? =
        activeBackendInstance() as? EndpointControl

    private fun backendFor(kind: BackendKind): PlaybackBackend = when (kind) {
        BackendKind.OEM_SHARED -> oemSharedBackend
        BackendKind.APP_SINGLE -> appSingleBackend
        BackendKind.APP_FANOUT -> appFanoutBackend
        BackendKind.LE_SHARED -> leSharedBackend
        BackendKind.WIFI_RECEIVER, BackendKind.HYBRID -> wifiReceiverBackend
        BackendKind.LAB_SHIZUKU -> oemSharedBackend
    }

    override fun onCleared() {
        inspector.stopObserving()
        super.onCleared()
    }
}
