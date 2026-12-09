package br.com.smellsliketech.audiohub.multi

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.MediaRecorder
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import br.com.smellsliketech.audiohub.audio.lan.AcousticPulse
import br.com.smellsliketech.audiohub.audio.lan.ChannelMode
import br.com.smellsliketech.audiohub.audio.lan.DiscoveredReceiver
import br.com.smellsliketech.audiohub.audio.lan.EndpointSettings
import br.com.smellsliketech.audiohub.audio.lan.LanMessage
import br.com.smellsliketech.audiohub.audio.lan.LanNetworkWatcher
import br.com.smellsliketech.audiohub.audio.lan.lanSocketBinder
import br.com.smellsliketech.audiohub.audio.lan.localIpv4Address
import br.com.smellsliketech.audiohub.audio.lan.localLanNetwork
import br.com.smellsliketech.audiohub.audio.lan.LanReceiverBrowser
import br.com.smellsliketech.audiohub.audio.lan.LanStreamSender
import br.com.smellsliketech.audiohub.audio.lan.LanWire
import br.com.smellsliketech.audiohub.audio.lan.PcmFileDecoder
import br.com.smellsliketech.audiohub.audio.lan.PlayerStats
import br.com.smellsliketech.audiohub.audio.lan.RemoteLinkStatus
import br.com.smellsliketech.audiohub.audio.lan.RemoteReceiver
import br.com.smellsliketech.audiohub.audio.lan.ScheduledPcmPlayer
import br.com.smellsliketech.audiohub.audio.lan.monotonicNowUs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

data class PlaylistItem(val uri: String, val title: String)

/** Resultado da medição acústica de uma caixa. */
data class SyncMeasurement(
    /** Atraso real da caixa (rede + Bluetooth + caixa), sem o ajuste de atraso. Null se não foi ouvida. */
    val latencyMs: Float?,
    val validPulses: Int,
    val totalPulses: Int,
    /** Variação entre os pulsos aceitos (máximo − mínimo), em ms. */
    val spreadMs: Float? = null
)

data class SyncCalibrationState(
    val running: Boolean = false,
    val currentId: String? = null,
    val progress: String? = null,
    val results: Map<String, SyncMeasurement> = emptyMap(),
    val summary: String? = null
)

data class MultiSpeakerState(
    val localEnabled: Boolean = true,
    val localSettings: EndpointSettings = EndpointSettings(),
    val remotes: List<RemoteReceiver> = emptyList(),
    val linkStatus: Map<String, RemoteLinkStatus> = emptyMap(),
    val discovered: List<DiscoveredReceiver> = emptyList(),
    val playlist: List<PlaylistItem> = emptyList(),
    val currentIndex: Int = 0,
    val isPlaying: Boolean = false,
    val positionMs: Long = 0L,
    val durationMs: Long = 0L,
    val soloId: String? = null,
    val localStats: PlayerStats = PlayerStats(),
    val message: String? = null,
    /** Caixa tocando o som de teste agora (null = nenhuma; "*" = todas juntas). */
    val testingId: String? = null,
    /** Endereço deste celular no Wi-Fi; null quando ele não está em nenhuma rede Wi-Fi/cabo. */
    val localAddress: String? = null,
    val networkError: String? = null,
    val captureActive: Boolean = false,
    val captureMessage: String? = null,
    val calibration: SyncCalibrationState = SyncCalibrationState()
)

/**
 * Modo Multicaixas Wi-Fi: decodifica a música neste aparelho e a distribui, no mesmo instante,
 * para a saída de mídia local e para cada SLT Receiver da rede. Cada caixa tem volume, EQ,
 * canal e atraso próprios, aplicados no aparelho que a toca.
 */
object MultiSpeakerController {
    const val LOCAL_ID = "local"

    private const val PREFS = "slt_multi_speaker"
    private const val START_LEAD_US = 1_200_000L
    private const val SEND_AHEAD_US = 1_000_000L
    private const val TEST_LEAD_US = 900_000L
    private const val MEASURE_LEAD_US = 1_200_000L
    private const val MIN_VALID_PULSES = 4

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
            _state.update { it.copy(isPlaying = false, message = "Erro no modo multicaixas: ${e.message ?: e.javaClass.simpleName}") }
        }
    )
    private lateinit var appContext: Context
    private var sender: LanStreamSender? = null
    private val localPlayer = ScheduledPcmPlayer("local") { 0L }
    private var browser: LanReceiverBrowser? = null
    private var networkWatcher: LanNetworkWatcher? = null
    @Volatile
    private var boundNetwork: android.net.Network? = null
    private var streamJob: Job? = null
    private var configJob: Job? = null
    private var lastJob: Job? = null
    private var streamId = 0
    private var resumePositionUs = 0L
    private var captureTimeline: CaptureAudioTimeline? = null
    private val externalCapture by lazy {
        ExternalAudioCapture(
            appContext,
            onPcm = ::onCapturedPcm,
            onStopped = ::onCaptureStopped
        )
    }

    private val _state = MutableStateFlow(MultiSpeakerState())
    val state: StateFlow<MultiSpeakerState> = _state.asStateFlow()

    @Synchronized
    fun init(context: Context) {
        if (::appContext.isInitialized) return
        appContext = context.applicationContext
        load()
        localPlayer.settings = effectiveSettings(LOCAL_ID)
        localPlayer.start()
        scope.launch {
            val s = LanStreamSender()
            sender = s
            boundNetwork = localLanNetwork(appContext)
            runCatching { s.rebind(lanSocketBinder(appContext)) }.onFailure { e ->
                _state.update { it.copy(networkError = "Falha ao vincular o envio ao Wi-Fi: ${e.message ?: e.javaClass.simpleName}") }
            }
            _state.update { it.copy(localAddress = localIpv4LanOnly()) }
            s.setRemotes(_state.value.remotes)
            networkWatcher = LanNetworkWatcher(appContext) {
                // A rede Wi-Fi mudou: prende o envio à rede nova e reconecta os receptores.
                scope.launch {
                    delay(300)
                    val current = localLanNetwork(appContext)
                    if (current == boundNetwork) return@launch
                    boundNetwork = current
                    runCatching { sender?.rebind(lanSocketBinder(appContext)) }.onFailure { e ->
                        _state.update { it.copy(networkError = "Falha ao acompanhar a mudança de Wi-Fi: ${e.message ?: e.javaClass.simpleName}") }
                    }
                    sender?.setRemotes(_state.value.remotes)
                    _state.update { it.copy(localAddress = localIpv4LanOnly()) }
                    pushConfig()
                }
            }.also { it.start() }
            launch { s.status.collect { st -> _state.update { it.copy(linkStatus = st) } } }
            launch { localPlayer.stats.collect { st -> _state.update { it.copy(localStats = st) } } }
        }
        configJob = scope.launch {
            var attempt = 0
            while (isActive) {
                val now = System.currentTimeMillis()
                val enabledRemotes = _state.value.remotes.filter { it.enabled }
                val allRemotesOffline = enabledRemotes.isNotEmpty() && enabledRemotes.none {
                    _state.value.linkStatus[it.id]?.isOnline(now) == true
                }
                if (allRemotesOffline && attempt % 5 == 0) {
                    runCatching { sender?.rebind(lanSocketBinder(appContext)) }.onFailure { e ->
                        _state.update { it.copy(networkError = "Nova tentativa de Wi-Fi falhou: ${e.message ?: e.javaClass.simpleName}") }
                    }
                }
                pushConfig()
                attempt++
                delay(2_000)
            }
        }
    }

    // ---------- Receptores ----------

    fun startDiscovery() {
        if (browser != null) return
        browser = LanReceiverBrowser(appContext) { found ->
            _state.update { st ->
                val others = st.discovered.filterNot { it.serviceName == found.serviceName || it.host == found.host }
                st.copy(discovered = others + found)
            }
        }.also { it.start() }
    }

    fun stopDiscovery() {
        browser?.stop()
        browser = null
    }

    fun addRemote(label: String, host: String, pairingCode: String) {
        val cleanHost = host.trim()
        val cleanCode = pairingCode.filter { it.isDigit() }
        if (cleanHost.isEmpty() || cleanCode.length != 6) {
            setMessage("Informe o endereço do receptor e o código de 6 dígitos que aparece nele.")
            return
        }
        val id = "rx-" + cleanHost
        val name = label.trim().ifEmpty { "Receptor $cleanHost" }
        _state.update { st ->
            val existing = st.remotes.firstOrNull { it.id == id }
            val remote = RemoteReceiver(
                id = id,
                label = name,
                host = cleanHost,
                pairingCode = cleanCode,
                enabled = true,
                settings = existing?.settings ?: EndpointSettings()
            )
            st.copy(remotes = st.remotes.filterNot { it.id == id } + remote, message = "Caixa '$name' adicionada.")
        }
        remotesChanged()
    }

    /** Troca nome, endereço e código de um receptor, mantendo os ajustes da caixa. */
    fun updateRemote(id: String, label: String, host: String, pairingCode: String) {
        val cleanHost = host.trim()
        val cleanCode = pairingCode.filter { it.isDigit() }
        if (cleanHost.isEmpty() || cleanCode.length != 6) {
            setMessage("Informe o endereço do receptor e o código de 6 dígitos que aparece nele.")
            return
        }
        val newId = "rx-$cleanHost"
        _state.update { st ->
            val old = st.remotes.firstOrNull { it.id == id } ?: return@update st
            val updated = old.copy(id = newId, label = label.trim().ifEmpty { old.label }, host = cleanHost, pairingCode = cleanCode)
            st.copy(
                remotes = st.remotes.filterNot { it.id == id || it.id == newId } + updated,
                soloId = if (st.soloId == id) newId else st.soloId,
                message = "Receptor '${updated.label}' atualizado. Reconectando…"
            )
        }
        remotesChanged(forceReconnect = true)
    }

    fun removeRemote(id: String) {
        _state.update { st -> st.copy(remotes = st.remotes.filterNot { it.id == id }, soloId = st.soloId.takeIf { it != id }) }
        remotesChanged()
    }

    fun setRemoteEnabled(id: String, enabled: Boolean) {
        _state.update { st -> st.copy(remotes = st.remotes.map { if (it.id == id) it.copy(enabled = enabled) else it }) }
        remotesChanged()
    }

    fun renameRemote(id: String, label: String) {
        if (label.isBlank()) return
        _state.update { st -> st.copy(remotes = st.remotes.map { if (it.id == id) it.copy(label = label.trim()) else it }) }
        remotesChanged()
    }

    fun setLocalEnabled(enabled: Boolean) {
        _state.update { it.copy(localEnabled = enabled) }
        if (!enabled) localPlayer.flush()
        settingsChanged()
    }

    // ---------- Ajustes por caixa ----------

    fun updateSettings(id: String, change: (EndpointSettings) -> EndpointSettings) {
        _state.update { st ->
            if (id == LOCAL_ID) {
                st.copy(localSettings = change(st.localSettings).normalized())
            } else {
                st.copy(remotes = st.remotes.map { if (it.id == id) it.copy(settings = change(it.settings).normalized()) else it })
            }
        }
        settingsChanged()
    }

    fun toggleSolo(id: String) {
        _state.update { it.copy(soloId = if (it.soloId == id) null else id) }
        settingsChanged()
    }

    /** Distribui L e R alternadamente entre as caixas ativas (com uma caixa só, fica em estéreo). */
    fun applyAlternatingStereo() {
        val ids = activeEndpointIds()
        if (ids.size < 2) {
            setMessage("Ative pelo menos duas caixas para separar esquerdo e direito.")
            return
        }
        ids.forEachIndexed { index, id ->
            val mode = if (index % 2 == 0) ChannelMode.LEFT else ChannelMode.RIGHT
            updateSettings(id) { it.copy(channelMode = mode) }
        }
        setMessage("Estéreo distribuído: " + ids.mapIndexed { i, id -> labelOf(id) + if (i % 2 == 0) " = L" else " = R" }.joinToString(", "))
    }

    fun applyAllStereo() {
        activeEndpointIds().forEach { id -> updateSettings(id) { it.copy(channelMode = ChannelMode.STEREO) } }
        setMessage("Todas as caixas em estéreo completo.")
    }

    fun resetEq() {
        (listOf(LOCAL_ID) + _state.value.remotes.map { it.id }).forEach { id ->
            updateSettings(id) { it.copy(bassDb = 0f, midDb = 0f, trebleDb = 0f) }
        }
        setMessage("Equalização zerada em todas as caixas.")
    }

    // ---------- Reprodução ----------

    fun addToPlaylist(uris: List<Uri>) {
        if (uris.isEmpty()) return
        val items = uris.map { uri ->
            runCatching {
                appContext.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            PlaylistItem(uri.toString(), displayName(uri))
        }
        _state.update { it.copy(playlist = it.playlist + items, message = "${items.size} música(s) adicionada(s).") }
        save()
    }

    fun clearPlaylist() {
        stop()
        _state.update { it.copy(playlist = emptyList(), currentIndex = 0, positionMs = 0L, durationMs = 0L) }
        save()
    }

    fun playIndex(index: Int) {
        if (index !in _state.value.playlist.indices) return
        stopStream()
        resumePositionUs = 0L
        _state.update { it.copy(currentIndex = index, positionMs = 0L) }
        play()
    }

    fun play() {
        if (_state.value.captureActive) stopExternalCapture()
        val st = _state.value
        if (st.playlist.isEmpty()) {
            setMessage("Escolha uma ou mais músicas do aparelho para tocar nas caixas.")
            return
        }
        if (streamJob?.isActive == true) return
        MultiSpeakerService.start(appContext)
        val previous = lastJob
        val job = scope.launch { streamLoop(previous) }
        lastJob = job
        streamJob = job
    }

    fun pause() {
        val position = currentPositionUs()
        stopStream()
        resumePositionUs = position
        _state.update { it.copy(isPlaying = false, positionMs = position / 1_000L) }
        MultiSpeakerService.stop(appContext)
    }

    fun stop() {
        if (_state.value.captureActive) stopExternalCapture()
        stopStream()
        resumePositionUs = 0L
        _state.update { it.copy(isPlaying = false, positionMs = 0L) }
        MultiSpeakerService.stop(appContext)
    }

    fun next() {
        val st = _state.value
        if (st.playlist.isEmpty()) return
        playIndex((st.currentIndex + 1) % st.playlist.size)
    }

    fun seekTo(positionMs: Long) {
        val wasPlaying = _state.value.isPlaying
        stopStream()
        resumePositionUs = positionMs.coerceAtLeast(0L) * 1_000L
        _state.update { it.copy(positionMs = positionMs) }
        if (wasPlaying) play()
    }

    fun clearMessage() = _state.update { it.copy(message = null) }

    // ---------- Captura autorizada de outros apps ----------

    fun capturePermissionDenied() {
        _state.update {
            it.copy(
                captureMessage = "A captura não foi iniciada. Autorize o microfone e a captura do Android para usar este modo.",
                message = "Permissão de captura não concedida. Nenhum áudio foi acessado."
            )
        }
    }

    fun startExternalCapture(resultCode: Int, data: Intent) {
        stopStream()
        externalCapture.stop()
        streamId++
        captureTimeline = CaptureAudioTimeline(
            streamId,
            ExternalAudioCapture.SAMPLE_RATE,
            monotonicNowUs() + START_LEAD_US
        )
        try {
            externalCapture.start(resultCode, data)
            _state.update {
                it.copy(
                    isPlaying = false,
                    captureActive = true,
                    captureMessage = "Captura autorizada ativa. Os SLT Receivers conectados tocam com os ajustes individuais.",
                    message = "Captura iniciada. O app de origem também pode tocar neste celular; silencie essa saída original para evitar eco."
                )
            }
        } catch (e: Exception) {
            captureTimeline = null
            _state.update {
                it.copy(
                    captureActive = false,
                    captureMessage = "Não foi possível capturar: ${e.message ?: e.javaClass.simpleName}. O app de origem pode bloquear compartilhamento de áudio.",
                    message = "A captura de áudio não foi autorizada ou não é suportada pelo app de origem."
                )
            }
            MultiSpeakerService.stop(appContext)
        }
    }

    fun stopExternalCapture() {
        externalCapture.stop()
        captureTimeline = null
        scope.launch { sender?.sendStop(streamId) }
        _state.update {
            it.copy(
                captureActive = false,
                captureMessage = "Captura parada. Os ajustes das caixas continuam salvos."
            )
        }
        MultiSpeakerService.stop(appContext)
    }

    private fun onCapturedPcm(pcm: ShortArray) {
        val timeline = captureTimeline ?: return
        if (!_state.value.captureActive) return
        for ((audio, playAt) in timeline.next(pcm)) {
            sender?.sendAudio(audio, playAt)
        }
    }

    private fun onCaptureStopped(reason: String) {
        captureTimeline = null
        scope.launch {
            externalCapture.stop()
            _state.update { it.copy(captureActive = false, captureMessage = reason) }
            MultiSpeakerService.stop(appContext)
        }
    }

    // ---------- Teste de som e sincronia ----------

    private var testJob: Job? = null

    /** Ajuste fino do atraso de uma caixa, em ms (positivo = mais atraso). */
    fun nudgeDelay(id: String, deltaMs: Int) {
        updateSettings(id) { it.copy(delayMs = it.delayMs + deltaMs) }
    }

    /**
     * Toca a sequência de estalos de teste só na caixa [id], ou em todas as ativas ao mesmo tempo
     * quando [id] é null (para conferir a sincronia de ouvido).
     */
    fun playTestSound(id: String?) {
        if (!::appContext.isInitialized) return
        val targets = if (id == null) reachableEndpointIds() else listOf(id).filter { it in reachableEndpointIds() }
        if (targets.isEmpty()) {
            setMessage(
                if (id == null) "Nenhuma caixa ativa e conectada para testar."
                else "${labelOf(id)} está desligada ou o SLT Receiver não está conectado."
            )
            return
        }
        if (_state.value.calibration.running) return
        pauseForTest()
        val previous = testJob
        testJob = scope.launch {
            previous?.cancelAndJoin()
            _state.update { it.copy(testingId = id ?: "*") }
            settingsChanged()
            try {
                val train = AcousticPulse.train(amplitude = 0.3f)
                sendTrain(targets, monotonicNowUs() + TEST_LEAD_US, train)
                delay(train.durationUs / 1_000L + 300L)
            } finally {
                _state.update { it.copy(testingId = null) }
                settingsChanged()
            }
        }
    }

    /**
     * Calibra todas as caixas ativas: cada uma toca sozinha 8 estalos, o microfone deste celular
     * mede quando cada estalo chega e o atraso de cada caixa é ajustado para todas soarem juntas.
     * Precisa da permissão de microfone.
     */
    fun calibrateAll() {
        if (!::appContext.isInitialized) return
        if (_state.value.calibration.running) return
        val targets = reachableEndpointIds()
        if (targets.size < 2) {
            setMessage("Para sincronizar, deixe pelo menos duas caixas ativas e conectadas (este celular e um SLT Receiver, por exemplo).")
            return
        }
        pauseForTest()
        val previous = testJob
        testJob = scope.launch {
            previous?.cancelAndJoin()
            val results = linkedMapOf<String, SyncMeasurement>()
            val latencies = linkedMapOf<String, Long>()
            _state.update { it.copy(calibration = SyncCalibrationState(running = true, progress = "Preparando o microfone…")) }
            try {
                for ((i, id) in targets.withIndex()) {
                    _state.update {
                        it.copy(
                            testingId = id,
                            calibration = it.calibration.copy(
                                currentId = id,
                                progress = "Medindo ${labelOf(id)} (${i + 1} de ${targets.size}). Fique em silêncio."
                            )
                        )
                    }
                    settingsChanged()
                    val m = measureEndpoint(id)
                    results[id] = m.first
                    m.second?.let { latencies[id] = it }
                    _state.update { it.copy(calibration = it.calibration.copy(results = results.toMap())) }
                    delay(400)
                }
                val missing = targets.filter { it !in latencies }
                val summary = if (latencies.size >= 2) {
                    val delays = AcousticPulse.alignDelays(latencies)
                    delays.forEach { (id, ms) -> updateSettings(id) { it.copy(delayMs = ms) } }
                    "Sincronia aplicada: " + delays.entries.joinToString(", ") { "${labelOf(it.key)} +${it.value} ms" } +
                        (if (missing.isNotEmpty()) ". Não ouvi: ${missing.joinToString { labelOf(it) }}." else ".")
                } else {
                    "Não consegui ouvir caixas suficientes" +
                        (if (missing.isNotEmpty()) " (${missing.joinToString { labelOf(it) }})" else "") +
                        ". Aumente o volume, aproxime este celular das caixas e tente de novo em silêncio."
                }
                _state.update { it.copy(calibration = it.calibration.copy(summary = summary)) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                _state.update { it.copy(calibration = it.calibration.copy(summary = "Permita o uso do microfone para calibrar.")) }
            } catch (e: Exception) {
                _state.update { it.copy(calibration = it.calibration.copy(summary = "A calibração falhou: ${e.message ?: e.javaClass.simpleName}")) }
            } finally {
                _state.update { it.copy(testingId = null, calibration = it.calibration.copy(running = false, currentId = null, progress = null)) }
                settingsChanged()
            }
        }
    }

    fun cancelTest() {
        testJob?.cancel()
        testJob = null
        localPlayer.flush()
        val id = streamId
        scope.launch { sender?.sendStop(id) }
    }

    /**
     * Mede uma caixa: devolve o resumo e o atraso em µs (sem o ajuste atual), ou null se não ouviu.
     */
    @SuppressLint("MissingPermission")
    private suspend fun measureEndpoint(id: String): Pair<SyncMeasurement, Long?> = coroutineScope {
        val sr = AcousticPulse.SAMPLE_RATE
        val train = AcousticPulse.train(sr)
        val currentDelayUs = effectiveSettings(id).delayMs * 1_000L
        val totalFrames = ((MEASURE_LEAD_US + train.durationUs + currentDelayUs) * sr / 1_000_000L).toInt() + sr / 2
        val capture = ShortArray(totalFrames)
        val record = openRecorder(sr)
        val ts = AudioTimestamp()
        var tsOk = false
        // Estimativa de reserva: o início da gravação é o menor (agora − quadros lidos).
        var startEstimateUs = Long.MAX_VALUE
        var scheduledStartUs = 0L
        try {
            record.startRecording()
            var pos = 0
            var sendJob: Job? = null
            while (pos < capture.size) {
                val n = record.read(capture, pos, minOf(960, capture.size - pos))
                if (n <= 0) break
                pos += n
                val now = monotonicNowUs()
                startEstimateUs = minOf(startEstimateUs, now - pos * 1_000_000L / sr)
                if (sendJob == null && pos >= sr / 5) {
                    scheduledStartUs = now + MEASURE_LEAD_US - pos * 1_000_000L / sr
                    val start = scheduledStartUs
                    sendJob = launch { sendTrain(listOf(id), start, train) }
                }
                if (!tsOk && pos >= sr / 2) {
                    tsOk = record.getTimestamp(ts, AudioTimestamp.TIMEBASE_MONOTONIC) == AudioRecord.SUCCESS
                }
            }
            sendJob?.join()
        } finally {
            runCatching { record.stop() }
            record.release()
        }
        // Relógio da gravação: quadro f soou em tsUs + (f − tsFrame)/sr.
        val tsUsable = tsOk && kotlin.math.abs((ts.nanoTime / 1_000L - ts.framePosition * 1_000_000L / sr) - startEstimateUs) < 250_000L
        val (refFrame, refUs) = if (tsUsable) ts.framePosition to ts.nanoTime / 1_000L else 0L to startEstimateUs
        fun frameAt(us: Long): Int = (refFrame + (us - refUs) * sr / 1_000_000L).toInt()
        fun usAt(frame: Int): Long = refUs + (frame - refFrame) * 1_000_000L / sr

        val signal = withContext(Dispatchers.Default) { FloatArray(capture.size) { capture[it] / 32_768f } }
        val latencies = mutableListOf<Long>()
        withContext(Dispatchers.Default) {
            for (k in train.pulseStartFrames.indices) {
                val expectedUs = scheduledStartUs + train.pulseOffsetUs(k) + currentDelayUs
                val det = AcousticPulse.detect(
                    signal,
                    train.template,
                    frameAt(expectedUs - AcousticPulse.SEARCH_BEFORE_MS * 1_000L),
                    frameAt(expectedUs + AcousticPulse.SEARCH_AFTER_MS * 1_000L)
                ) ?: continue
                if (det.accepted) latencies += usAt(det.frame) - (scheduledStartUs + train.pulseOffsetUs(k)) - currentDelayUs
            }
        }
        // Descarta pulsos que fogem mais de 5 ms da mediana (eco, ruído).
        val med = if (latencies.isEmpty()) null else AcousticPulse.median(latencies)
        val good = if (med == null) emptyList() else latencies.filter { kotlin.math.abs(it - med) <= 5_000L }
        val total = train.pulseStartFrames.size
        if (good.size < MIN_VALID_PULSES) {
            SyncMeasurement(null, good.size, total) to null
        } else {
            val final = AcousticPulse.median(good)
            SyncMeasurement(final / 1_000f, good.size, total, (good.max() - good.min()) / 1_000f) to final
        }
    }

    @SuppressLint("MissingPermission")
    private fun openRecorder(sr: Int): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val size = maxOf(minBuf * 4, sr)
        for (source in listOf(MediaRecorder.AudioSource.UNPROCESSED, MediaRecorder.AudioSource.MIC)) {
            val rec = runCatching { AudioRecord(source, sr, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size) }.getOrNull()
            if (rec != null && rec.state == AudioRecord.STATE_INITIALIZED) return rec
            rec?.release()
        }
        throw IllegalStateException("não foi possível abrir o microfone")
    }

    /** Envia a sequência de teste para as caixas, no ritmo da música (um pouco à frente). */
    private suspend fun sendTrain(targets: List<String>, startUs: Long, train: AcousticPulse.PulseTrain) {
        streamId++
        val id = streamId
        val fpp = LanWire.FRAMES_PER_PACKET
        var frame = 0
        while (frame < train.frames) {
            val n = minOf(fpp, train.frames - frame)
            val chunk = train.pcm.copyOfRange(frame * 2, (frame + n) * 2)
            val playAt = LanWire.playAtUs(startUs, frame.toLong(), train.sampleRate)
            val wait = playAt - SEND_AHEAD_US - monotonicNowUs()
            if (wait > 2_000L) delay(wait / 1_000L)
            currentCoroutineContext().ensureActive()
            val audio = LanMessage.Audio(id, train.sampleRate, frame.toLong(), chunk)
            for (t in targets) {
                if (t == LOCAL_ID) localPlayer.enqueue(audio, playAt) else sender?.sendAudioTo(t, audio, playAt)
            }
            frame += n
        }
    }

    private fun pauseForTest() {
        if (_state.value.isPlaying || streamJob?.isActive == true) pause()
    }

    /** Caixas ativas que podem tocar agora (este celular e receptores conectados). */
    private fun reachableEndpointIds(): List<String> {
        val st = _state.value
        val now = System.currentTimeMillis()
        return (if (st.localEnabled) listOf(LOCAL_ID) else emptyList()) +
            st.remotes.filter { it.enabled && st.linkStatus[it.id]?.isOnline(now) == true }.map { it.id }
    }

    // ---------- Internos ----------

    private var streamStartUs = 0L
    private var streamBasePositionUs = 0L

    private fun currentPositionUs(): Long {
        if (!_state.value.isPlaying) return resumePositionUs
        val elapsed = (monotonicNowUs() - streamStartUs).coerceAtLeast(0L)
        return streamBasePositionUs + elapsed
    }

    private suspend fun streamLoop(previous: Job?) {
        previous?.join()
        var index = _state.value.currentIndex
        try {
            while (currentCoroutineContext().isActive) {
                val playlist = _state.value.playlist
                if (index !in playlist.indices) return
                val dec = runCatching { PcmFileDecoder(appContext, Uri.parse(playlist[index].uri)) }.getOrNull()
                if (dec == null) {
                    setMessage("Não foi possível abrir '${playlist[index].title}'.")
                    if (playlist.size == 1) return
                    index = (index + 1) % playlist.size
                    continue
                }
                val finished = try {
                    playTrack(dec, index)
                } finally {
                    dec.close()
                }
                if (!finished) return
                val nextIndex = index + 1
                if (nextIndex >= _state.value.playlist.size) {
                    _state.update { it.copy(isPlaying = false, positionMs = 0L, currentIndex = 0) }
                    MultiSpeakerService.stop(appContext)
                    return
                }
                index = nextIndex
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(isPlaying = false, message = "A reprodução parou: ${e.message ?: e.javaClass.simpleName}") }
            MultiSpeakerService.stop(appContext)
        }
    }

    /** Toca uma faixa inteira. Devolve true quando chega ao fim do arquivo. */
    private suspend fun playTrack(dec: PcmFileDecoder, index: Int): Boolean {
        if (resumePositionUs > 0L) dec.seekTo(resumePositionUs)
        streamId++
        val id = streamId
        streamStartUs = monotonicNowUs() + START_LEAD_US
        streamBasePositionUs = resumePositionUs
        resumePositionUs = 0L
        _state.update { it.copy(isPlaying = true, currentIndex = index, durationMs = dec.durationUs / 1_000L) }

        var frame = 0L
        var lastUiUpdate = 0L
        while (true) {
            val pcm = dec.readChunk() ?: break
            val playAt = LanWire.playAtUs(streamStartUs, frame, dec.sampleRate)
            val wait = playAt - SEND_AHEAD_US - monotonicNowUs()
            if (wait > 2_000L) delay(wait / 1_000L)
            currentCoroutineContext().ensureActive()
            val audio = LanMessage.Audio(id, dec.sampleRate, frame, pcm)
            sender?.sendAudio(audio, playAt)
            if (_state.value.localEnabled) localPlayer.enqueue(audio, playAt)
            frame += audio.frames
            val now = System.currentTimeMillis()
            if (now - lastUiUpdate > 500) {
                lastUiUpdate = now
                _state.update { it.copy(positionMs = currentPositionUs() / 1_000L) }
            }
        }
        // Fim do arquivo: aguarda o que já foi enviado tocar antes de abrir a próxima faixa.
        val endAt = LanWire.playAtUs(streamStartUs, frame, dec.sampleRate)
        val remaining = endAt - monotonicNowUs()
        if (remaining > 0) delay(remaining / 1_000L)
        return true
    }

    private fun stopStream() {
        val job = streamJob
        streamJob = null
        job?.cancel()
        val id = streamId
        scope.launch { sender?.sendStop(id) }
        localPlayer.flush()
    }

    private fun remotesChanged(forceReconnect: Boolean = false) {
        save()
        scope.launch {
            val rebindError = if (forceReconnect) {
                boundNetwork = localLanNetwork(appContext)
                runCatching { sender?.rebind(lanSocketBinder(appContext)) }.exceptionOrNull()
            } else {
                null
            }
            _state.update {
                it.copy(
                    localAddress = localIpv4LanOnly(),
                    networkError = rebindError?.let { e -> "Não foi possível usar o Wi-Fi para reconectar: ${e.message ?: e.javaClass.simpleName}" }
                )
            }
            sender?.setRemotes(_state.value.remotes)
            pushConfig()
            if (forceReconnect) {
                delay(250)
                pushConfig()
                delay(500)
                pushConfig()
            }
        }
    }

    private fun settingsChanged() {
        localPlayer.settings = effectiveSettings(LOCAL_ID)
        save()
        scope.launch {
            sender?.setRemotes(_state.value.remotes)
            pushConfig()
        }
    }

    private fun pushConfig() {
        val st = _state.value
        val map = st.remotes.associate { it.id to effectiveSettings(it.id) }
        sender?.sendConfig(map)
    }

    private fun effectiveSettings(id: String): EndpointSettings {
        val st = _state.value
        val base = if (id == LOCAL_ID) st.localSettings else st.remotes.firstOrNull { it.id == id }?.settings ?: EndpointSettings()
        // Durante o teste de uma caixa, ela toca mesmo se estiver no mudo ou fora do solo.
        if (st.testingId == id || st.testingId == "*") return base.copy(muted = false)
        val soloMuted = st.soloId != null && st.soloId != id
        return if (soloMuted) base.copy(muted = true) else base
    }

    private fun activeEndpointIds(): List<String> {
        val st = _state.value
        return (if (st.localEnabled) listOf(LOCAL_ID) else emptyList()) + st.remotes.filter { it.enabled }.map { it.id }
    }

    private fun labelOf(id: String): String =
        if (id == LOCAL_ID) "Este celular" else _state.value.remotes.firstOrNull { it.id == id }?.label ?: id

    private fun localIpv4LanOnly(): String? =
        if (localLanNetwork(appContext) == null) null else localIpv4Address(appContext)

    private fun setMessage(text: String) = _state.update { it.copy(message = text) }

    private fun displayName(uri: Uri): String = runCatching {
        appContext.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) c.getString(0) else null
        }
    }.getOrNull() ?: (uri.lastPathSegment ?: "Música")

    // ---------- Persistência ----------

    private fun save() {
        if (!::appContext.isInitialized) return
        val st = _state.value
        val json = JSONObject()
        json.put("localEnabled", st.localEnabled)
        json.put("local", settingsToJson(st.localSettings))
        json.put("remotes", JSONArray().apply {
            st.remotes.forEach { r ->
                put(JSONObject().apply {
                    put("id", r.id)
                    put("label", r.label)
                    put("host", r.host)
                    put("code", r.pairingCode)
                    put("enabled", r.enabled)
                    put("settings", settingsToJson(r.settings))
                })
            }
        })
        json.put("playlist", JSONArray().apply {
            st.playlist.forEach { p -> put(JSONObject().apply { put("uri", p.uri); put("title", p.title) }) }
        })
        appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("state", json.toString()).apply()
    }

    private fun load() {
        val raw = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("state", null) ?: return
        runCatching {
            val json = JSONObject(raw)
            val remotes = json.optJSONArray("remotes")?.let { arr ->
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    RemoteReceiver(
                        id = o.getString("id"),
                        label = o.optString("label", "Receptor"),
                        host = o.getString("host"),
                        pairingCode = o.getString("code"),
                        enabled = o.optBoolean("enabled", true),
                        settings = settingsFromJson(o.optJSONObject("settings"))
                    )
                }
            }.orEmpty()
            val playlist = json.optJSONArray("playlist")?.let { arr ->
                (0 until arr.length()).map { i ->
                    val o = arr.getJSONObject(i)
                    PlaylistItem(o.getString("uri"), o.optString("title", "Música"))
                }
            }.orEmpty()
            _state.value = MultiSpeakerState(
                localEnabled = json.optBoolean("localEnabled", true),
                localSettings = settingsFromJson(json.optJSONObject("local")),
                remotes = remotes,
                playlist = playlist
            )
        }
    }

    private fun settingsToJson(s: EndpointSettings) = JSONObject().apply {
        put("volume", s.volumePercent)
        put("muted", s.muted)
        put("bass", s.bassDb.toDouble())
        put("mid", s.midDb.toDouble())
        put("treble", s.trebleDb.toDouble())
        put("channel", s.channelMode.code)
        put("delay", s.delayMs)
    }

    private fun settingsFromJson(o: JSONObject?): EndpointSettings {
        if (o == null) return EndpointSettings()
        return EndpointSettings(
            volumePercent = o.optInt("volume", 80),
            muted = o.optBoolean("muted", false),
            bassDb = o.optDouble("bass", 0.0).toFloat(),
            midDb = o.optDouble("mid", 0.0).toFloat(),
            trebleDb = o.optDouble("treble", 0.0).toFloat(),
            channelMode = ChannelMode.fromCode(o.optInt("channel", 0)),
            delayMs = o.optInt("delay", 0)
        ).normalized()
    }
}
