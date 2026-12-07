package br.com.smellsliketech.audiohub.feature.calibration

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.GroupMemberConfig
import br.com.smellsliketech.audiohub.core.model.ProbeMeasurementSummary
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import br.com.smellsliketech.audiohub.core.model.SyncProfileModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CalibrationScreen(
    activeGroup: SpeakerGroup?,
    capabilities: CapabilitySnapshot,
    hasMicPermission: Boolean,
    isCalibrating: Boolean,
    calibratingSpeakerName: String?,
    validCountZeroToTwelve: Int,
    latestProbe: ProbeMeasurementSummary?,
    currentDraftProfile: SyncProfileModel?,
    savedProfiles: List<SyncProfileModel>,
    onRequestMicPermission: () -> Unit,
    onPreviewProbeTone: (Float) -> Unit,
    onStartSpeakerCalibration: (GroupMemberConfig, Float) -> Unit,
    onSimulateSyntheticBenchCalibration: (String) -> Unit,
    onCancelCalibration: () -> Unit,
    onApplyAndValidateDraftProfile: () -> Unit,
    onSaveDraftProfile: (String) -> Unit,
    onAdjustManualTrimMs: (EndpointId, Float) -> Unit,
    onOpenMediaOutputSwitcher: () -> Unit = {},
    modifier: Modifier = Modifier,
    /** Sincronia das caixas do modo Multicaixas (este celular + caixas Wi-Fi), mostrada no topo. */
    multiSpeakerContent: @Composable () -> Unit = {}
) {
    var envName by rememberSaveable { mutableStateOf("Sala de Estar") }
    var probeGainDbfs by rememberSaveable { mutableFloatStateOf(-24f) }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "SLT Sync — Sincronia Acústica (12 Sinais por Caixa)",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Posicione o aparelho no ponto de escuta, mantenha silêncio e calibre cada caixa com 12 estímulos suaves (-24 dBFS padrão). Nenhuma gravação é salva.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        item { multiSpeakerContent() }

        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Segurança Acústica e Permissão de Microfone", fontWeight = FontWeight.SemiBold)
                    if (!hasMicPermission) {
                        Button(onClick = onRequestMicPermission) {
                            Text("Conceder Permissão de Microfone (RECORD_AUDIO)")
                        }
                    }
                    Text("Nível digital do estímulo: ${"%.1f".format(probeGainDbfs)} dBFS (padrão -24 dBFS; máximo seguro -6 dBFS)")
                    Slider(
                        value = probeGainDbfs,
                        onValueChange = { probeGainDbfs = it },
                        valueRange = -36f..-6f
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onPreviewProbeTone(probeGainDbfs) }) {
                            Text("Ouvir Prévia Segura")
                        }
                        OutlinedButton(onClick = onOpenMediaOutputSwitcher) {
                            Text("Seletor de Saída (troca de rota)")
                        }
                        OutlinedButton(onClick = { onSimulateSyntheticBenchCalibration(envName) }) {
                            Text("Executar Fixture Sintética (12/12 Host)")
                        }
                        if (isCalibrating) {
                            Button(onClick = onCancelCalibration) {
                                Text("Cancelar Imediatamente")
                            }
                        }
                    }
                }
            }
        }

        if (isCalibrating) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Medindo: ${calibratingSpeakerName ?: "Caixa"} — Sinal $validCountZeroToTwelve/12 válidos",
                            fontWeight = FontWeight.Bold
                        )
                        LinearProgressIndicator(
                            progress = { (validCountZeroToTwelve / 12f).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth()
                        )
                        latestProbe?.let { p ->
                            Text(
                                text = "Último evento (#${p.probeIndexOneBased}): ${"%.1f".format(p.latencyUs / 1000.0)} ms · Confiança ${"%.0f".format(p.confidence * 100)}% · SNR ${"%.1f".format(p.snrDb)} dB · ${if (p.accepted) "ACEITO" else "REJEITADO"}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }

        item {
            Text(
                text = "Caixas do Grupo (${activeGroup?.name ?: "Sem grupo ativo"})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (activeGroup != null && activeGroup.members.size >= 2 && !capabilities.isGateG2Passed) {
                Text(
                    text = "Dica no modo compartilhado (OEM): ao calibrar uma caixa por vez, abaixe temporariamente o volume físico das outras caixas (sem desconectar o Bluetooth) ou selecione a saída desejada no Seletor de Saída para medir apenas a caixa escolhida. Se o estímulo ficar muito baixo, ajuste o slider acima até -12 ou -8 dBFS.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            if (activeGroup == null || activeGroup.members.isEmpty()) {
                Text(
                    text = "Crie ou ative um grupo na aba Caixas antes de iniciar a calibração.",
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                activeGroup.members.forEach { member ->
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(member.displayName, fontWeight = FontWeight.SemiBold)
                                Text(
                                    text = "Ajuste manual fino: ${"%.1f".format(member.manualDelayTrimUs / 1000.0)} ms",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Button(
                                onClick = { onStartSpeakerCalibration(member, probeGainDbfs) },
                                enabled = hasMicPermission && !isCalibrating
                            ) {
                                Text("Calibrar (12x)")
                            }
                        }
                    }
                }
            }
        }

        currentDraftProfile?.let { draft ->
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Resultado da Sessão — Status: ${draft.status.labelPt}",
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Microfone: ${draft.microphoneTypeLabel} · Backend: ${draft.backendKind.displayNamePt}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        draft.endpoints.forEach { ep ->
                            Text(
                                text = "• ${ep.speakerName}: Mediana ${"%.1f".format(ep.medianLatencyUs / 1000.0)} ms | Delay adicional +${"%.1f".format(ep.recommendedDelayUs / 1000.0)} ms (${ep.acceptedCount} aceitos / ${ep.rejectedCount} rejeitados)",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = { onAdjustManualTrimMs(ep.endpointId, -0.5f) }) {
                                    Text("-0,5 ms")
                                }
                                OutlinedButton(onClick = { onAdjustManualTrimMs(ep.endpointId, +0.5f) }) {
                                    Text("+0,5 ms")
                                }
                            }
                        }

                        if (!capabilities.canApplyPerEndpointDelay) {
                            Text(
                                text = "Honestidade de capacidade: no modo atual o sistema não expõe delay individual por caixa ao APK. O perfil é registrado como MEASURED_ONLY para orientação de posicionamento (~34,3 cm/ms) ou uso com SLT Receiver LAN.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.secondary
                            )
                        }

                        OutlinedTextField(
                            value = envName,
                            onValueChange = { envName = it },
                            label = { Text("Nome do Ambiente (Sincronização de caixas)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onApplyAndValidateDraftProfile,
                                enabled = capabilities.canApplyPerEndpointDelay
                            ) {
                                Text("Aplicar e Validar Grupo")
                            }
                            Button(onClick = { onSaveDraftProfile(envName) }) {
                                Text("Salvar Perfil")
                            }
                        }
                    }
                }
            }
        }

        if (savedProfiles.isNotEmpty()) {
            item {
                Text(
                    text = "Perfis Salvos (${savedProfiles.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }
            items(savedProfiles, key = { it.profileId }) { prof ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text("${prof.environmentName} — ${prof.status.labelPt}", fontWeight = FontWeight.SemiBold)
                        Text(
                            text = "${prof.endpoints.size} caixa(s) · Capturado na geração de rota #${prof.routeGenerationAtCapture}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        }
    }
}
