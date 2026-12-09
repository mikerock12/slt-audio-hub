package br.com.smellsliketech.audiohub.multi

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import br.com.smellsliketech.audiohub.audio.lan.ChannelMode
import br.com.smellsliketech.audiohub.audio.lan.EndpointSettings
import br.com.smellsliketech.audiohub.audio.lan.RemoteLinkStatus
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

@Composable
fun MultiSpeakerScreen(onOpenBluetoothSettings: () -> Unit, localOutputName: String? = null) {
    DisposableEffect(Unit) {
        MultiSpeakerController.startDiscovery()
        onDispose { MultiSpeakerController.stopDiscovery() }
    }
    val state by MultiSpeakerController.state.collectAsState()
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000)
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        MultiSpeakerController.addToPlaylist(uris)
    }
    val startCapture = rememberExternalCaptureStarter()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            "Multicaixas Wi-Fi",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            "Toque a mesma música em 2, 3, 4 ou mais caixas Bluetooth, com volume, equalização, canal " +
                "(esquerdo/direito) e atraso independentes em cada uma.",
            style = MaterialTheme.typography.bodyMedium
        )
        HowItWorksCard(onOpenBluetoothSettings)

        state.message?.let { msg ->
            Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(msg, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = MultiSpeakerController::clearMessage) { Text("OK") }
                }
            }
        }

        PlayerCard(
            state,
            onPick = { picker.launch(arrayOf("audio/*")) },
            onStartCapture = startCapture
        )

        SectionTitle("Caixas")
        PresetRow()
        EndpointList(state, nowMs, localOutputName)

        AddReceiverCard(state.discovered.filter { d -> state.remotes.none { it.host == d.host } })
        WhyNotBluetoothCard()
    }
}

@Composable
internal fun rememberExternalCaptureStarter(): () -> Unit {
    val context = LocalContext.current
    var projectionRequest by remember { mutableIntStateOf(0) }
    val projectionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val data = result.data
        if (result.resultCode == Activity.RESULT_OK && data != null) {
            MultiSpeakerService.startCapture(context, result.resultCode, data)
        } else {
            MultiSpeakerController.capturePermissionDenied()
        }
    }
    val capturePermissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) projectionRequest++ else MultiSpeakerController.capturePermissionDenied()
    }
    LaunchedEffect(projectionRequest) {
        if (projectionRequest > 0) {
            val manager = context.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager
            projectionLauncher.launch(manager.createScreenCaptureIntent())
        }
    }
    return {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            projectionRequest++
        } else {
            capturePermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }
}

@Composable
private fun SectionTitle(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.semantics { heading() })
}

@Composable
private fun HowItWorksCard(onOpenBluetoothSettings: () -> Unit) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Como montar", fontWeight = FontWeight.SemiBold)
            Text("1. Conecte uma caixa Bluetooth a este celular.", style = MaterialTheme.typography.bodySmall)
            Text(
                "2. Em cada outra caixa, use um Android (pode ser um celular antigo, Android 7 ou mais novo) " +
                    "com o app SLT Receiver, conectado por Bluetooth àquela caixa.",
                style = MaterialTheme.typography.bodySmall
            )
            Text("3. Deixe todos no mesmo Wi-Fi, abra o SLT Receiver e toque em Iniciar.", style = MaterialTheme.typography.bodySmall)
            Text("4. Aqui, adicione cada receptor com o código de 6 dígitos que aparece nele.", style = MaterialTheme.typography.bodySmall)
            if (expanded) {
                Text(
                    "O som sai sincronizado pela rede. Como cada caixa Bluetooth tem um atraso próprio, " +
                        "use o controle Atraso de cada caixa para alinhar o som de ouvido, se necessário.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onOpenBluetoothSettings) { Text("Abrir Bluetooth") }
            }
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Menos" else "Mais detalhes") }
        }
    }
}

@Composable
internal fun PlayerCard(state: MultiSpeakerState, onPick: () -> Unit, onStartCapture: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val current = state.playlist.getOrNull(state.currentIndex)
            Text(current?.title ?: "Nenhuma música escolhida", fontWeight = FontWeight.SemiBold)
            if (state.durationMs > 0) {
                var dragging by remember { mutableStateOf<Float?>(null) }
                Slider(
                    value = dragging ?: (state.positionMs.toFloat() / state.durationMs).coerceIn(0f, 1f),
                    onValueChange = { dragging = it },
                    onValueChangeFinished = {
                        dragging?.let { MultiSpeakerController.seekTo((it * state.durationMs).toLong()) }
                        dragging = null
                    }
                )
                Text("${formatTime(state.positionMs)} / ${formatTime(state.durationMs)}", style = MaterialTheme.typography.labelSmall)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (state.isPlaying) {
                    Button(onClick = MultiSpeakerController::pause) { Text("Pausar") }
                } else {
                    Button(onClick = MultiSpeakerController::play, enabled = state.playlist.isNotEmpty()) { Text("Tocar") }
                }
                OutlinedButton(onClick = MultiSpeakerController::next, enabled = state.playlist.size > 1) { Text("Próxima") }
                OutlinedButton(onClick = MultiSpeakerController::stop) { Text("Parar") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = onPick) { Text("Escolher músicas") }
                if (state.playlist.isNotEmpty()) {
                    TextButton(onClick = MultiSpeakerController::clearPlaylist) { Text("Limpar lista") }
                }
            }
            if (state.playlist.size > 1) {
                HorizontalDivider()
                state.playlist.forEachIndexed { i, item ->
                    TextButton(onClick = { MultiSpeakerController.playIndex(i) }) {
                        Text(
                            (if (i == state.currentIndex) "▶ " else "") + item.title,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 1
                        )
                    }
                }
            }
            Text(
                "Arquivos deste aparelho: MP3, M4A, FLAC, OGG e WAV.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            HorizontalDivider()
            Text("Áudio de outros apps (captura autorizada)", fontWeight = FontWeight.SemiBold)
            Text(
                "Envia aos SLT Receivers o áudio de players que permitem captura pelo Android. " +
                    "Cada Receiver mantém volume, EQ, canal e atraso próprios. O app de origem também pode tocar neste celular: " +
                    "silencie essa saída original para evitar eco; ela não entra como caixa sincronizada porque o Android não oferece isolamento universal.",
                style = MaterialTheme.typography.bodySmall
            )
            if (state.captureActive) {
                Button(onClick = MultiSpeakerController::stopExternalCapture) { Text("Parar captura de outros apps") }
            } else {
                OutlinedButton(onClick = onStartCapture) { Text("Usar áudio de outros apps") }
            }
            state.captureMessage?.let {
                Text(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
            }
            Text(
                "Spotify, YouTube e outros serviços podem bloquear captura ou conteúdo protegido. Nesse caso, o app avisa e não contorna a restrição.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PresetRow() {
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        OutlinedButton(onClick = MultiSpeakerController::applyAlternatingStereo) { Text("Estéreo L/R") }
        OutlinedButton(onClick = MultiSpeakerController::applyAllStereo) { Text("Todas em estéreo") }
        OutlinedButton(onClick = MultiSpeakerController::resetEq) { Text("Zerar EQ") }
    }
}

/** Cartões de todas as caixas do modo Multicaixas: este celular e cada SLT Receiver. */
@Composable
internal fun EndpointList(state: MultiSpeakerState, nowMs: Long, localOutputName: String?) {
    EndpointCard(
        title = if (localOutputName != null) "Este celular · $localOutputName" else "Este celular",
        subtitle = "Toca na saída de mídia atual deste aparelho (a caixa Bluetooth conectada a ele ou o alto-falante).",
        id = MultiSpeakerController.LOCAL_ID,
        enabled = state.localEnabled,
        onEnabledChange = MultiSpeakerController::setLocalEnabled,
        settings = state.localSettings,
        isSolo = state.soloId == MultiSpeakerController.LOCAL_ID,
        statusText = if (state.localEnabled) "Pronto" else "Desligado",
        statusOk = state.localEnabled,
        testing = state.testingId == MultiSpeakerController.LOCAL_ID,
        onRemove = null
    )
    state.remotes.forEach { remote ->
        val link = state.linkStatus[remote.id] ?: RemoteLinkStatus()
        val online = link.isOnline(nowMs)
        val statusText = when {
            online -> "Conectado pelo Wi-Fi · ${link.reportedName ?: remote.host}"
            state.networkError != null -> state.networkError
            link.lastError != null -> link.lastError
            state.localAddress == null -> "Este celular não está no Wi-Fi. Conecte-o à mesma rede do SLT Receiver."
            link.sendError != null -> "Não consegui enviar para ${remote.host}: ${link.sendError}"
            else -> "Aguardando o SLT Receiver em ${remote.host}. Este celular está em ${state.localAddress}. " +
                "Confira se o receptor está no mesmo Wi-Fi, com o app aberto em Iniciar, e se o código de 6 dígitos é o mesmo que aparece nele."
        }
        EndpointCard(
            title = remote.label,
            subtitle = "Caixa Wi-Fi · SLT Receiver em ${remote.host}",
            id = remote.id,
            enabled = remote.enabled,
            onEnabledChange = { MultiSpeakerController.setRemoteEnabled(remote.id, it) },
            settings = remote.settings,
            isSolo = state.soloId == remote.id,
            statusText = statusText ?: "",
            statusOk = online,
            testing = state.testingId == remote.id,
            onRemove = { MultiSpeakerController.removeRemote(remote.id) }
        )
        if (!online) FixReceiverCard(remote.id, remote.label, remote.host, remote.pairingCode)
    }
}

/** Corrige o nome, o endereço ou o código de um receptor que não conecta (o código muda se o app for reinstalado). */
@Composable
private fun FixReceiverCard(id: String, label: String, host: String, currentCode: String) {
    var newLabel by rememberSaveable(id) { mutableStateOf(label) }
    var newHost by rememberSaveable(id) { mutableStateOf(host) }
    var newCode by rememberSaveable(id) { mutableStateOf(currentCode) }
    var reconnectRequested by rememberSaveable(id) { mutableStateOf(false) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("$label não conecta?", fontWeight = FontWeight.SemiBold)
            Text(
                "Confira no SLT Receiver o endereço e o código de 6 dígitos. Se o app foi reinstalado, o código muda.",
                style = MaterialTheme.typography.bodySmall
            )
            OutlinedTextField(value = newLabel, onValueChange = { newLabel = it.take(40); reconnectRequested = false }, label = { Text("Nome da caixa") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(value = newHost, onValueChange = { newHost = it.trim(); reconnectRequested = false }, label = { Text("Endereço") }, singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(
                value = newCode,
                onValueChange = { newCode = it.filter { c -> c.isDigit() }.take(6); reconnectRequested = false },
                label = { Text("Código do receptor") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = newHost.isNotBlank() && newCode.length == 6,
                onClick = {
                    reconnectRequested = true
                    MultiSpeakerController.updateRemote(id, newLabel, newHost, newCode)
                }
            ) { Text(if (reconnectRequested) "Reconectando…" else "Salvar e reconectar") }
            if (reconnectRequested) {
                Text(
                    "Dados salvos. O socket Wi-Fi foi reaberto e o pareamento foi enviado novamente. Aguarde a confirmação acima.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EndpointCard(
    title: String,
    subtitle: String,
    id: String,
    enabled: Boolean,
    onEnabledChange: (Boolean) -> Unit,
    settings: EndpointSettings,
    isSolo: Boolean,
    statusText: String,
    statusOk: Boolean,
    testing: Boolean,
    onRemove: (() -> Unit)?
) {
    var showEq by rememberSaveable(id) { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold)
                    Text(subtitle, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Switch(checked = enabled, onCheckedChange = onEnabledChange)
            }
            Text(
                (if (statusOk) "● " else "○ ") + statusText,
                style = MaterialTheme.typography.labelSmall,
                color = if (statusOk) Color(0xFF51CF66) else MaterialTheme.colorScheme.onSurfaceVariant
            )
            LabeledSlider(
                label = "Volume ${settings.volumePercent}%",
                value = settings.volumePercent.toFloat(),
                range = 0f..100f,
                onChange = { v -> MultiSpeakerController.updateSettings(id) { it.copy(volumePercent = v.roundToInt()) } }
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(
                    selected = settings.muted,
                    onClick = { MultiSpeakerController.updateSettings(id) { it.copy(muted = !it.muted) } },
                    label = { Text("Mudo") }
                )
                FilterChip(selected = isSolo, onClick = { MultiSpeakerController.toggleSolo(id) }, label = { Text("Solo") })
                ChannelMode.entries.forEach { mode ->
                    FilterChip(
                        selected = settings.channelMode == mode,
                        onClick = { MultiSpeakerController.updateSettings(id) { it.copy(channelMode = mode) } },
                        label = { Text(mode.shortPt) }
                    )
                }
            }
            LabeledSlider(
                label = "Atraso ${settings.delayMs} ms",
                value = settings.delayMs.toFloat(),
                range = 0f..EndpointSettings.MAX_DELAY_MS.toFloat(),
                onChange = { v -> MultiSpeakerController.updateSettings(id) { it.copy(delayMs = (v / 5f).roundToInt() * 5) } }
            )
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { MultiSpeakerController.playTestSound(id) }, enabled = enabled && !testing) {
                    Text(if (testing) "Tocando teste…" else "Testar som")
                }
                Text("Toca estalos só nesta caixa", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = { showEq = !showEq }) {
                Text(if (showEq) "Ocultar equalizador" else "Equalizador (graves ${db(settings.bassDb)}, médios ${db(settings.midDb)}, agudos ${db(settings.trebleDb)})")
            }
            if (showEq) {
                LabeledSlider("Graves (120 Hz) ${db(settings.bassDb)}", settings.bassDb, -12f..12f) { v ->
                    MultiSpeakerController.updateSettings(id) { it.copy(bassDb = roundHalf(v)) }
                }
                LabeledSlider("Médios (1 kHz) ${db(settings.midDb)}", settings.midDb, -12f..12f) { v ->
                    MultiSpeakerController.updateSettings(id) { it.copy(midDb = roundHalf(v)) }
                }
                LabeledSlider("Agudos (8 kHz) ${db(settings.trebleDb)}", settings.trebleDb, -12f..12f) { v ->
                    MultiSpeakerController.updateSettings(id) { it.copy(trebleDb = roundHalf(v)) }
                }
            }
            if (onRemove != null) {
                TextButton(onClick = onRemove) { Text("Remover esta caixa", color = MaterialTheme.colorScheme.error) }
            }
        }
    }
}

@Composable
internal fun LabeledSlider(label: String, value: Float, range: ClosedFloatingPointRange<Float>, onChange: (Float) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.bodySmall)
        Slider(value = value.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range)
    }
}

@Composable
private fun AddReceiverCard(discovered: List<br.com.smellsliketech.audiohub.audio.lan.DiscoveredReceiver>) {
    var host by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var label by rememberSaveable { mutableStateOf("") }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Adicionar caixa (SLT Receiver)", fontWeight = FontWeight.SemiBold)
            if (discovered.isEmpty()) {
                Text(
                    "Procurando receptores no Wi-Fi… Se nenhum aparecer, digite o endereço mostrado no SLT Receiver.",
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                Text("Encontrados na rede (toque para preencher):", style = MaterialTheme.typography.bodySmall)
                discovered.forEach { d ->
                    OutlinedButton(onClick = {
                        host = d.host
                        label = d.serviceName
                    }) { Text("${d.serviceName} · ${d.host}") }
                }
            }
            OutlinedTextField(
                value = label, onValueChange = { label = it.take(40) },
                label = { Text("Nome da caixa (ex.: AG-04 sala)") }, singleLine = true, modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = host, onValueChange = { host = it.trim().take(45) },
                label = { Text("Endereço do receptor (ex.: 192.168.0.25)") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = code, onValueChange = { code = it.filter { c -> c.isDigit() }.take(6) },
                label = { Text("Código de 6 dígitos do receptor") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
                modifier = Modifier.fillMaxWidth()
            )
            Button(
                enabled = host.isNotBlank() && code.length == 6,
                onClick = {
                    MultiSpeakerController.addRemote(label, host, code)
                    host = ""
                    code = ""
                    label = ""
                }
            ) { Text("Adicionar") }
        }
    }
}

@Composable
private fun WhyNotBluetoothCard() {
    var expanded by rememberSaveable { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            TextButton(onClick = { expanded = !expanded }) {
                Text("Por que não dá para fazer tudo só pelo Bluetooth?")
            }
            if (expanded) {
                Text(
                    "Caixas Bluetooth comuns (como as que aparecem com SBC nas configurações) usam o Bluetooth clássico. " +
                        "O Android deixa um app comum enviar áudio para uma saída de mídia por vez. Tocar em várias " +
                        "ao mesmo tempo é uma função reservada ao sistema.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "O Compartilhar áudio da HyperOS pode espelhar o som em até duas caixas, mas é o sistema que decide " +
                        "se funciona com cada modelo de caixa, e não há equalização nem canal separado por caixa.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "O Auracast (LE Audio) do POCO X7 Pro só é recebido por caixas e fones compatíveis com LE Audio/Auracast. " +
                        "Caixas clássicas não recebem Auracast, e a transmissão é controlada pelo próprio sistema.",
                    style = MaterialTheme.typography.bodySmall
                )
                Text(
                    "Pelo Wi-Fi, cada caixa recebe o áudio no aparelho ao qual está conectada, e por isso cada uma pode ter " +
                        "volume, EQ, canal e atraso próprios, sem limite fixo de caixas.",
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }
    }
}

private fun db(v: Float): String = (if (v > 0) "+" else "") + "%.1f dB".format(v)

private fun roundHalf(v: Float): Float = (v * 2f).roundToInt() / 2f

private fun formatTime(ms: Long): String {
    val total = (ms / 1000).coerceAtLeast(0)
    return "%d:%02d".format(total / 60, total % 60)
}
