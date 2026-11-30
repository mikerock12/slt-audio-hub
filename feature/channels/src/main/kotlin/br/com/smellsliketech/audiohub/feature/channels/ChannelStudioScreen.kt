package br.com.smellsliketech.audiohub.feature.channels

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.ChannelPresetKind
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import br.com.smellsliketech.audiohub.core.model.SpeakerRoleModel

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ChannelStudioScreen(
    activeGroup: SpeakerGroup?,
    capabilities: CapabilitySnapshot,
    onSelectPreset: (ChannelPresetKind) -> Unit,
    onAssignSpeakerRole: (EndpointId, SpeakerRoleModel) -> Unit,
    onMoveSpeaker2D: (EndpointId, Float, Float) -> Unit,
    onIdentifySpeaker: (EndpointId) -> Unit,
    onTestStereoAlternating: () -> Unit,
    onNavigateToDiagnostics: () -> Unit,
    modifier: Modifier = Modifier
) {
    var crossoverHz by rememberSaveable { mutableFloatStateOf(95f) }
    val gateG2Unlocked = capabilities.canAssignPerEndpointChannels

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "SLT Channel Studio — Atribuição de Canais",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "O modo padrão é Festa / Espelhado (mesma música em todas). Papéis discretos L/R/C/2.1 exigem isolamento físico verificado (Gate G2).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!gateG2Unlocked) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Modo Festa Ativo — Controle Individual Bloqueado (Sem G2)",
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "No compartilhamento nativo OEM, todas as caixas recebem o mesmo fluxo PCM. Nunca anunciamos separação L/R falsa sem isolamento comprovado.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedButton(onClick = onNavigateToDiagnostics) {
                            Text("Ir para Diagnóstico (Testar T5/T6 ou SLT Receiver)")
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Presets de Distribuição", fontWeight = FontWeight.SemiBold)
                    val memberCount = activeGroup?.members?.size ?: 0
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        ChannelPresetKind.entries.forEach { preset ->
                            val enabled = !preset.requiresGateG2 || (gateG2Unlocked && memberCount >= preset.minSpeakers)
                            FilterChip(
                                selected = activeGroup?.channelPreset == preset,
                                enabled = enabled,
                                onClick = { onSelectPreset(preset) },
                                label = { Text(preset.titlePt) }
                            )
                        }
                    }
                    if (activeGroup?.channelPreset == ChannelPresetKind.STEREO_2_1) {
                        Text("Frequência de Crossover Linkwitz-Riley (LR4): ${crossoverHz.toInt()} Hz (80–120 Hz)")
                        Slider(
                            value = crossoverHz,
                            onValueChange = { crossoverHz = it },
                            valueRange = 80f..120f,
                            enabled = gateG2Unlocked
                        )
                    }
                    OutlinedButton(onClick = onTestStereoAlternating) {
                        Text("Testar Estéreo (Alternar L / R)")
                    }
                }
            }
        }

        item {
            val members = activeGroup?.members.orEmpty()
            Text("Plano Físico 2D da Sala", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(210.dp)
                    .background(Color(0xFF1A1C1E), RoundedCornerShape(12.dp))
                    .semantics {
                        contentDescription = "Mapa 2D da sala com ${members.size} caixas e ponto central de escuta"
                    }
                    .pointerInput(members, gateG2Unlocked) {
                        if (!gateG2Unlocked || members.isEmpty()) return@pointerInput
                        detectDragGestures { change, _ ->
                            val nx = (change.position.x / size.width.coerceAtLeast(1)).coerceIn(0.08f, 0.92f)
                            val ny = (change.position.y / size.height.coerceAtLeast(1)).coerceIn(0.08f, 0.92f)
                            val nearest = members.minByOrNull { m ->
                                val dx = m.posXNormalized - nx
                                val dy = m.posYNormalized - ny
                                dx * dx + dy * dy
                            }
                            if (nearest != null) {
                                onMoveSpeaker2D(nearest.endpointId, nx, ny)
                            }
                        }
                    }
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    // Listener sweet-spot marker at bottom-center
                    val listenerCenter = Offset(size.width * 0.5f, size.height * 0.78f)
                    drawCircle(color = Color(0xFF6C757D), radius = 14.dp.toPx(), center = listenerCenter)

                    members.forEach { m ->
                        val pos = Offset(
                            x = size.width * m.posXNormalized.coerceIn(0.08f, 0.92f),
                            y = size.height * m.posYNormalized.coerceIn(0.08f, 0.92f)
                        )
                        drawLine(
                            color = Color(0x55FF6D00),
                            start = listenerCenter,
                            end = pos,
                            strokeWidth = 2.dp.toPx()
                        )
                        drawCircle(
                            color = Color(0xFFFF6D00),
                            radius = 18.dp.toPx(),
                            center = pos
                        )
                    }
                }
            }
        }

        val members = activeGroup?.members.orEmpty()
        items(members, key = { it.endpointId.value }) { member ->
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("${member.displayName} — ${member.role.labelPt}", fontWeight = FontWeight.SemiBold)
                        OutlinedButton(
                            onClick = { onIdentifySpeaker(member.endpointId) },
                            enabled = gateG2Unlocked
                        ) {
                            Text("Identificar")
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf(
                            SpeakerRoleModel.STEREO_MIRROR,
                            SpeakerRoleModel.LEFT,
                            SpeakerRoleModel.RIGHT,
                            SpeakerRoleModel.CENTER,
                            SpeakerRoleModel.MONO,
                            SpeakerRoleModel.SUBWOOFER_LFE
                        ).forEach { role ->
                            FilterChip(
                                selected = member.role == role,
                                enabled = role == SpeakerRoleModel.STEREO_MIRROR || gateG2Unlocked,
                                onClick = { onAssignSpeakerRole(member.endpointId, role) },
                                label = { Text(role.labelPt) }
                            )
                        }
                    }
                }
            }
        }
    }
}
