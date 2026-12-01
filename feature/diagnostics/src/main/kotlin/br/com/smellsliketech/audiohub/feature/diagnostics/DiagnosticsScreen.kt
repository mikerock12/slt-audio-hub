package br.com.smellsliketech.audiohub.feature.diagnostics

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.core.model.BenchExperimentId
import br.com.smellsliketech.audiohub.core.model.BenchExperimentRecord
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.QaVerdict
import br.com.smellsliketech.audiohub.core.model.RouteStatus
import br.com.smellsliketech.audiohub.core.model.SpeakerDevice
import br.com.smellsliketech.audiohub.core.model.TestSignalKind

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DiagnosticsScreen(
    speakers: List<SpeakerDevice>,
    routes: List<RouteStatus>,
    capabilities: CapabilitySnapshot,
    experiments: List<BenchExperimentRecord>,
    hasBtPermission: Boolean,
    lastExportMessage: String?,
    onRequestBtPermission: () -> Unit,
    onOpenOemBluetoothSettings: () -> Unit,
    onRefreshSnapshot: () -> Unit,
    onPlayTestSignal: (TestSignalKind) -> Unit,
    onRunFanoutProbeT5: () -> Unit,
    onUpdateExperimentVerdict: (BenchExperimentId, QaVerdict) -> Unit,
    onExportRedactedReport: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Diagnóstico P0 e Matriz de Bancada",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Distingue capacidades reportadas pelo sistema (SUPPORTED_REPORTED) de capacidades comprovadas fisicamente (VERIFIED).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                ),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Gates Independentes (G0–G5)", fontWeight = FontWeight.SemiBold)
                    Text("• G0 (Diagnóstico e permissões): ${if (hasBtPermission) "VERIFIED" else "AGUARDANDO PERMISSÃO BLUETOOTH"}")
                    Text("• G1 (Compartilhamento simultâneo >= 2 caixas): ${if (capabilities.isGateG1Passed) "VERIFIED (${capabilities.maxVerifiedSharedOutputs} saídas)" else "NOT_TESTED — execute T1"}")
                    Text("• G2 (Isolamento real por caixa T5/T6): ${if (capabilities.isGateG2Passed) "VERIFIED" else "UNVERIFIED — recursos P3/P4 físicos bloqueados"}")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!hasBtPermission) {
                            Button(onClick = onRequestBtPermission) {
                                Text("Conceder Permissão Bluetooth")
                            }
                        }
                        Button(onClick = onOpenOemBluetoothSettings) {
                            Text("Configurações Bluetooth / Compartilhar Áudio OEM")
                        }
                        OutlinedButton(onClick = onRefreshSnapshot) {
                            Text("Atualizar Rotas")
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Gerador de Sinais Seguros de Bancada (Sem Áudio Comercial)", fontWeight = FontWeight.SemiBold)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = { onPlayTestSignal(TestSignalKind.SAFE_CHIRP_500_6000) }) {
                            Text("Chirp Seguro (-24 dBFS)")
                        }
                        OutlinedButton(onClick = { onPlayTestSignal(TestSignalKind.PROCEDURAL_STEREO_DEMO) }) {
                            Text("Amostra Musical Sintética")
                        }
                        OutlinedButton(onClick = { onPlayTestSignal(TestSignalKind.LEFT_RIGHT_ALTERNATING) }) {
                            Text("Alternar L / R")
                        }
                        OutlinedButton(onClick = onRunFanoutProbeT5) {
                            Text("Executar Prova T5 (Rotas)")
                        }
                    }
                    Button(onClick = onExportRedactedReport) {
                        Text("Exportar Relatório JSON + Markdown (MAC Redigido)")
                    }
                    if (!lastExportMessage.isNullOrBlank()) {
                        Text(
                            text = lastExportMessage,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }
        }

        item {
            Text(
                text = "Dispositivos Pareados (${speakers.size}) vs. Rotas Ativas (${routes.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            if (speakers.isEmpty()) {
                Text(
                    text = "Nenhuma caixa Bluetooth enumerada no momento. Pareie nas configurações do sistema ou conceda BLUETOOTH_CONNECT.",
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                speakers.forEach { spk ->
                    Text(
                        text = "• ${spk.aliasName} [${spk.redactedAddress}] — Conectada: ${if (spk.isConnected) "Sim" else "Não"} | Rota Ativa: ${if (spk.isActiveOutputRoute) "Sim" else "Não"}",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        item {
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Matriz Experimental de Bancada (T0–T10)",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        items(experiments, key = { it.experiment.code }) { exp ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "${exp.experiment.code} — ${exp.experiment.titlePt} [${exp.verdict.name}]",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(text = exp.experiment.procedurePt, style = MaterialTheme.typography.bodySmall)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        QaVerdict.entries.forEach { v ->
                            FilterChip(
                                selected = exp.verdict == v,
                                onClick = { onUpdateExperimentVerdict(exp.experiment, v) },
                                label = { Text(v.name) }
                            )
                        }
                    }
                }
            }
        }
    }
}
