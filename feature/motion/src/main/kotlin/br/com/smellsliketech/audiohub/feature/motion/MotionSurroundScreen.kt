package br.com.smellsliketech.audiohub.feature.motion

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.MotionConfig
import br.com.smellsliketech.audiohub.core.model.MotionModeModel
import br.com.smellsliketech.audiohub.core.model.MotionPresetModel
import kotlin.math.PI
import kotlin.math.cos

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MotionSurroundScreen(
    config: MotionConfig,
    capabilities: CapabilitySnapshot,
    reduceMotionAccessibility: Boolean,
    monoInputDetected: Boolean,
    onUpdateConfig: (MotionConfig) -> Unit,
    onSelectPreset: (MotionPresetModel) -> Unit,
    modifier: Modifier = Modifier
) {
    val isPhysicalMultiSpeakerMotion = capabilities.isGateG2Passed
    val infinite = rememberInfiniteTransition(label = "slt_motion_preview")
    val animPhase by infinite.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = (config.periodSec * 1000f).toInt().coerceIn(2_000, 60_000),
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "motion_phase"
    )

    val displayPhase = when {
        !config.enabled || reduceMotionAccessibility || config.paused -> config.manualPositionZeroToOne
        else -> animPhase
    }
    val w = (config.depthZeroToOne * 0.5f * (1f - cos(2.0 * PI * displayPhase).toFloat())).coerceIn(0f, 1f)

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "SLT Motion Surround — Espacialização Criativa",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.semantics { heading() }
        )
        Text(
            text = "Move suavemente a imagem estéreo entre grupos sem alterar BPM, pitch ou a timeline. Não afirma Dolby Atmos, DTS ou surround discreto inexistente.",
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )

        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = if (isPhysicalMultiSpeakerMotion) {
                        "Escopo Ativo: Movimento Físico entre Destinos Isolados (Gate G2 Comprovado)"
                    } else {
                        "Escopo Ativo: Efeito Estéreo Local (Sem isolamento físico entre caixas no modo atual)"
                    },
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (isPhysicalMultiSpeakerMotion) {
                        "Os grupos físicos recebem envelopes complementares calculados amostra a amostra em Rust."
                    } else {
                        "Transparência: sem Gate G2, a matriz Cross-Swap/Pan Travel atua apenas nos canais L/R do player local e toca igualmente nas caixas espelhadas."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(150.dp)
                .background(Color(0xFF141618), RoundedCornerShape(12.dp))
                .semantics {
                    contentDescription = "Visualizador de fase do SLT Motion Surround (animação ilustrativa da matriz DSP)"
                }
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val leftPos = Offset(size.width * 0.18f, size.height * 0.5f)
                val rightPos = Offset(size.width * 0.82f, size.height * 0.5f)
                val imgX = leftPos.x + (rightPos.x - leftPos.x) * w
                drawLine(Color(0x44FF6D00), leftPos, rightPos, strokeWidth = 4.dp.toPx())
                drawCircle(Color(0xFFADB5BD), radius = 16.dp.toPx(), center = leftPos)
                drawCircle(Color(0xFFADB5BD), radius = 16.dp.toPx(), center = rightPos)
                drawCircle(Color(0xFFFF6D00), radius = 22.dp.toPx(), center = Offset(imgX, size.height * 0.5f))
            }
        }

        if (monoInputDetected && config.mode == MotionModeModel.CROSS_SWAP) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Fonte Mono Detectada (L ≈ R)", fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "Em conteúdo puramente mono, a troca Cross-Swap preserva L+R sem deslocamento perceptível. Alterne para Pan Travel para mover a imagem mono.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = { onUpdateConfig(config.copy(mode = MotionModeModel.PAN_TRAVEL)) }) {
                        Text("Mudar para Pan Travel")
                    }
                }
            }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text("Ativar SLT Motion Surround", fontWeight = FontWeight.SemiBold)
                    Switch(
                        checked = config.enabled,
                        onCheckedChange = { onUpdateConfig(config.copy(enabled = it)) }
                    )
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { onUpdateConfig(config.copy(paused = !config.paused)) }) {
                        Text(if (config.paused) "Retomar Ciclo" else "Congelar Fase")
                    }
                    Button(onClick = { onUpdateConfig(config.copy(enabled = false)) }) {
                        Text("Bypass Instantâneo (Rampa Suave)")
                    }
                }

                Text("Presets Iniciais", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MotionPresetModel.entries.forEach { preset ->
                        FilterChip(
                            selected = config.preset == preset,
                            onClick = { onSelectPreset(preset) },
                            label = { Text(preset.labelPt) }
                        )
                    }
                }

                Text("Modo Espacial", fontWeight = FontWeight.SemiBold)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    MotionModeModel.entries.forEach { mode ->
                        FilterChip(
                            selected = config.mode == mode,
                            onClick = { onUpdateConfig(config.copy(mode = mode)) },
                            label = { Text(mode.labelPt) }
                        )
                    }
                }

                Text("Período completo (ida e volta): ${"%.1f".format(config.periodSec)} s (2–60 s)")
                Slider(
                    value = config.periodSec,
                    onValueChange = { onUpdateConfig(config.copy(periodSec = it)) },
                    valueRange = 2f..60f
                )

                Text("Intensidade / Profundidade: ${(config.depthZeroToOne * 100).toInt()}% (nota: 50% atenua conteúdo antifásico)")
                Slider(
                    value = config.depthZeroToOne,
                    onValueChange = { onUpdateConfig(config.copy(depthZeroToOne = it)) },
                    valueRange = 0f..1f
                )

                if (config.mode == MotionModeModel.MANUAL) {
                    Text("Posição Manual: ${(config.manualPositionZeroToOne * 100).toInt()}%")
                    Slider(
                        value = config.manualPositionZeroToOne,
                        onValueChange = { onUpdateConfig(config.copy(manualPositionZeroToOne = it)) },
                        valueRange = 0f..1f
                    )
                }

                Text("Headroom de Segurança (Limiter ativo < 0 dBFS): ${"%.1f".format(config.headroomDb)} dB")
                Slider(
                    value = config.headroomDb,
                    onValueChange = { onUpdateConfig(config.copy(headroomDb = it)) },
                    valueRange = -6f..0f
                )
            }
        }
    }
}
