package br.com.smellsliketech.audiohub.multi

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.audio.lan.RemoteLinkStatus
import kotlinx.coroutines.delay

@Composable
private fun rememberNowMs(): Long {
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000)
        }
    }
    return nowMs
}

private fun countOnline(state: MultiSpeakerState, nowMs: Long): Int =
    (if (state.localEnabled) 1 else 0) +
        state.remotes.count { it.enabled && (state.linkStatus[it.id] ?: RemoteLinkStatus()).isOnline(nowMs) }

@Composable
private fun MessageCard(message: String?) {
    if (message == null) return
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = MultiSpeakerController::clearMessage) { Text("OK") }
        }
    }
}

/**
 * Aba Caixas: as caixas do modo Multicaixas (este celular e cada caixa Wi-Fi com SLT Receiver),
 * cada uma com volume, mudo, solo, canal, atraso, equalizador e teste de som próprios.
 */
@Composable
fun WifiSpeakersGroupSection(localOutputName: String?, onOpenMulti: () -> Unit) {
    val state by MultiSpeakerController.state.collectAsState()
    val nowMs = rememberNowMs()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        MultiSpeakerController.addToPlaylist(uris)
    }
    val startCapture = rememberExternalCaptureStarter()
    val total = 1 + state.remotes.size
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Caixas tocando juntas ($total)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    "${countOnline(state, nowMs)} de $total prontas agora. A caixa deste celular e cada caixa Wi-Fi " +
                        "(SLT Receiver) tocam a mesma música ao mesmo tempo, cada uma com seus próprios ajustes.",
                    style = MaterialTheme.typography.bodySmall
                )
                if (state.remotes.isEmpty()) {
                    Text(
                        "Nenhuma caixa Wi-Fi adicionada ainda. Abra o SLT Receiver no outro celular e adicione-o em Multicaixas.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                OutlinedButton(onClick = onOpenMulti) { Text(if (state.remotes.isEmpty()) "Adicionar caixa Wi-Fi" else "Abrir Multicaixas") }
            }
        }
        MessageCard(state.message)
        PlayerCard(state, onPick = { picker.launch(arrayOf("audio/*")) }, onStartCapture = startCapture)
        PresetRow()
        EndpointList(state, nowMs, localOutputName)
    }
}

/**
 * Aba Sincronia: alinha automaticamente todas as caixas do modo Multicaixas pelo microfone
 * e permite o ajuste fino do atraso de cada uma.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun WifiSyncSection(localOutputName: String?, hasMicPermission: Boolean, onRequestMicPermission: () -> Unit) {
    val state by MultiSpeakerController.state.collectAsState()
    val nowMs = rememberNowMs()
    val cal = state.calibration
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Sincronia das caixas (Multicaixas)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Text(
                "Deixe este celular no ponto de escuta, em silêncio. Cada caixa toca 8 estalos sozinha, o microfone " +
                    "mede quando o som chega e o atraso de cada caixa é ajustado para todas soarem juntas.",
                style = MaterialTheme.typography.bodySmall
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                if (!hasMicPermission) {
                    Button(onClick = onRequestMicPermission) { Text("Permitir microfone") }
                } else if (cal.running) {
                    OutlinedButton(onClick = MultiSpeakerController::cancelTest) { Text("Cancelar") }
                } else {
                    Button(onClick = MultiSpeakerController::calibrateAll) { Text("Sincronizar automaticamente") }
                }
                OutlinedButton(onClick = { MultiSpeakerController.playTestSound(null) }, enabled = !cal.running && state.testingId == null) {
                    Text("Tocar estalos em todas")
                }
            }
            if (cal.running) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            cal.progress?.let { Text(it, style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold) }
            cal.summary?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            MessageCardInline(state.message)

            val rows = buildList {
                add(Triple(MultiSpeakerController.LOCAL_ID, if (localOutputName != null) "Este celular · $localOutputName" else "Este celular", state.localSettings.delayMs to state.localEnabled))
                state.remotes.forEach { add(Triple(it.id, it.label, it.settings.delayMs to it.enabled)) }
            }
            rows.forEach { (id, label, info) ->
                val (delayMs, enabled) = info
                HorizontalDivider()
                val online = id == MultiSpeakerController.LOCAL_ID ||
                    (state.linkStatus[id] ?: RemoteLinkStatus()).isOnline(nowMs)
                Text(label, fontWeight = FontWeight.SemiBold)
                val measurement = cal.results[id]
                Text(
                    buildString {
                        append(
                            when {
                                !enabled -> "Desligada"
                                !online -> "Caixa Wi-Fi desconectada"
                                else -> "Pronta"
                            }
                        )
                        append(" · atraso aplicado $delayMs ms")
                        if (measurement != null) {
                            append(" · medido: ")
                            append(
                                measurement.latencyMs?.let { "%.1f ms (%d/%d estalos, variação %.1f ms)".format(it, measurement.validPulses, measurement.totalPulses, measurement.spreadMs ?: 0f) }
                                    ?: "não ouvida (${measurement.validPulses}/${measurement.totalPulses})"
                            )
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    listOf(-10, -1, 1, 10).forEach { d ->
                        OutlinedButton(onClick = { MultiSpeakerController.nudgeDelay(id, d) }, enabled = !cal.running) {
                            Text((if (d > 0) "+" else "") + "$d ms")
                        }
                    }
                    TextButton(onClick = { MultiSpeakerController.playTestSound(id) }, enabled = enabled && online && !cal.running && state.testingId == null) {
                        Text(if (state.testingId == id) "Tocando…" else "Testar")
                    }
                }
            }
            Text(
                "Dica: depois de sincronizar, toque os estalos em todas. Se ainda ouvir eco, aumente alguns ms o atraso da caixa que soa primeiro.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun MessageCardInline(message: String?) {
    if (message == null) return
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(message, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = MultiSpeakerController::clearMessage) { Text("OK") }
    }
}
