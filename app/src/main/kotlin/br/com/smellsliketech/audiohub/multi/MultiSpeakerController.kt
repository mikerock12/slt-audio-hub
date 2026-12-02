package br.com.smellsliketech.audiohub.multi

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import br.com.smellsliketech.audiohub.audio.lan.ChannelMode
import br.com.smellsliketech.audiohub.audio.lan.DiscoveredReceiver
import br.com.smellsliketech.audiohub.audio.lan.EndpointSettings
import br.com.smellsliketech.audiohub.audio.lan.LanMessage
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
    val message: String? = null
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

    private val scope = CoroutineScope(
        SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
            _state.update { it.copy(isPlaying = false, message = "Erro no modo multicaixas: ${e.message ?: e.javaClass.simpleName}") }
        }
    )
    private lateinit var appContext: Context
    private var sender: LanStreamSender? = null
    private val localPlayer = ScheduledPcmPlayer("local") { 0L }
    private var browser: LanReceiverBrowser? = null
    private var streamJob: Job? = null
    private var configJob: Job? = null
    private var lastJob: Job? = null
    private var streamId = 0
    private var resumePositionUs = 0L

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
            s.setRemotes(_state.value.remotes)
            launch { s.status.collect { st -> _state.update { it.copy(linkStatus = st) } } }
            launch { localPlayer.stats.collect { st -> _state.update { it.copy(localStats = st) } } }
        }
        configJob = scope.launch {
            while (isActive) {
                pushConfig()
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

    private fun remotesChanged() {
        save()
        scope.launch {
            sender?.setRemotes(_state.value.remotes)
            pushConfig()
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
        val soloMuted = st.soloId != null && st.soloId != id
        return if (soloMuted) base.copy(muted = true) else base
    }

    private fun activeEndpointIds(): List<String> {
        val st = _state.value
        return (if (st.localEnabled) listOf(LOCAL_ID) else emptyList()) + st.remotes.filter { it.enabled }.map { it.id }
    }

    private fun labelOf(id: String): String =
        if (id == LOCAL_ID) "Este celular" else _state.value.remotes.firstOrNull { it.id == id }?.label ?: id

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
