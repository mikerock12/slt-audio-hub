package br.com.smellsliketech.audiohub.feature.player

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.core.model.OperationalPhase
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerScreen(
    activeGroup: SpeakerGroup?,
    operationalPhase: OperationalPhase,
    selectedTrackTitle: String?,
    statusMessage: String,
    onPickSafAudioFile: () -> Unit,
    onPlayLocalOrDemo: () -> Unit,
    onPausePlayback: () -> Unit,
    onStopPlayback: () -> Unit,
    onUseNativeExternalAppMode: () -> Unit,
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
            text = "Player Unificado e Controle de Fonte",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = "Uma única timeline alimenta todas as caixas ativas sem recriar fluxos duplicados em paralelo.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Sessão Atual: ${operationalPhase.labelPt}",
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

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Apps Externos (Spotify, YouTube, Deezer etc.)", fontWeight = FontWeight.SemiBold)
                Text(
                    text = "No modo Compartilhamento Nativo (OEM_SHARED), o próprio Android/HyperOS distribui o áudio original de qualquer player externo para as caixas agrupadas — sem latência extra e sem esbarrar em bloqueios de captura/DRM.",
                    style = MaterialTheme.typography.bodySmall
                )
                OutlinedButton(onClick = onUseNativeExternalAppMode) {
                    Text("Ativar Modo Passivo para App Externo (OEM_SHARED)")
                }
                Text(
                    text = "Transparência sobre captura: AudioPlaybackCapture só funciona em apps que declaram permissão explícita sem DRM e quando o isolamento da origem evita eco/duplicação.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
