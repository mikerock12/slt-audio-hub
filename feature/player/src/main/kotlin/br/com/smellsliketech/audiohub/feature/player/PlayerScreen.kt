package br.com.smellsliketech.audiohub.feature.player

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
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.core.model.BackgroundHubStatus
import br.com.smellsliketech.audiohub.core.model.OperationalPhase
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    activeGroup: SpeakerGroup?,
    operationalPhase: OperationalPhase,
    selectedTrackTitle: String?,
    statusMessage: String,
    backgroundStatus: BackgroundHubStatus,
    onPickSafAudioFile: () -> Unit,
    onPlayLocalOrDemo: () -> Unit,
    onPausePlayback: () -> Unit,
    onStopPlayback: () -> Unit,
    onUseNativeExternalAppMode: () -> Unit,
    onToggleBackgroundHub: (Boolean) -> Unit,
    onOpenMediaOutputSwitcher: () -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "Player Unificado e Operação em 2º Plano",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = "Toque arquivos locais pelo player SLT ou mantenha o hub rodando em segundo plano para YouTube, Spotify, Deezer e qualquer outro app do celular.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Funcionamento em 2º Plano (YouTube, Spotify, Deezer)",
                            fontWeight = FontWeight.Bold
                        )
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
                Text(
                    text = "• Caixas Bluetooth conectadas: ${backgroundStatus.connectedBluetoothCount} · Rotas ativas: ${backgroundStatus.activeOutputRouteCount}\n• Players externos detectados: ${backgroundStatus.activeExternalPlayersCount} · Sessões EQ vinculadas: ${backgroundStatus.attachedEffectSessionsCount}",
                    style = MaterialTheme.typography.bodySmall
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onUseNativeExternalAppMode) {
                        Text("Ativar 2º Plano para Apps Externos")
                    }
                    OutlinedButton(onClick = onOpenMediaOutputSwitcher) {
                        Text("Seletor de Saída (troca de rota)")
                    }
                }
                Text(
                    text = "O serviço em 2º plano nunca rouba foco de áudio do YouTube, Spotify ou Deezer, mantém o monitoramento Bluetooth ativo na HyperOS/Android e aplica seu EQ/limiter automaticamente nas sessões compatíveis.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Player Local SAF — Sessão: ${operationalPhase.labelPt}",
                    fontWeight = FontWeight.SemiBold
                )
                Text("Grupo: ${activeGroup?.name ?: "Nenhum grupo selecionado (usando saída padrão)"}")
                Text("Backend: ${activeGroup?.preferredBackend?.displayNamePt ?: "OEM_SHARED"}")
                Text("Faixa selecionada: ${selectedTrackTitle ?: "Amostra sintética procedural SLT (sem áudio comercial)"}")
                Text(
                    text = statusMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = onPickSafAudioFile) {
                        Text("Selecionar Áudio Local (SAF)")
                    }
                    Button(onClick = onPlayLocalOrDemo) {
                        Text("Reproduzir")
                    }
                    OutlinedButton(onClick = onPausePlayback) {
                        Text("Pausar")
                    }
                    OutlinedButton(onClick = onStopPlayback) {
                        Text("Parar")
                    }
                }
            }
        }
    }
}
