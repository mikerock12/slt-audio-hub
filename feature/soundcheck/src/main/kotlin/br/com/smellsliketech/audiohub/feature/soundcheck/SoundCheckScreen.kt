package br.com.smellsliketech.audiohub.feature.soundcheck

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
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.core.model.BackgroundHubStatus
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.EqPresetKind
import br.com.smellsliketech.audiohub.core.model.GroupMemberConfig
import br.com.smellsliketech.audiohub.core.model.SoundCheckMixKind
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SoundCheckScreen(
    activeGroup: SpeakerGroup?,
    capabilities: CapabilitySnapshot,
    isPlayingSoundCheck: Boolean,
    isolatedPerSpeakerActive: Boolean,
    selectedMixKind: SoundCheckMixKind,
    soloEndpointId: EndpointId?,
    soundCheckStatusText: String,
    backgroundStatus: BackgroundHubStatus,
    onStartSoundCheck: () -> Unit,
    onStopSoundCheck: () -> Unit,
    onSelectMixKind: (SoundCheckMixKind) -> Unit,
    onSetSoloEndpoint: (EndpointId?) -> Unit,
    onToggleSpeakerMute: (EndpointId) -> Unit,
    onUpdateSpeakerGainDb: (EndpointId, Float) -> Unit,
    onUpdateSpeakerEq: (EndpointId, Float, Float, Float) -> Unit,
    onApplySpeakerEqPreset: (EndpointId, EqPresetKind) -> Unit,
    onAdjustSpeakerDelayTrimMs: (EndpointId, Float) -> Unit,
    onSaveFineTuning: () -> Unit,
    onToggleBackgroundHub: (Boolean) -> Unit,
    onOpenMediaOutputSwitcher: () -> Unit,
    modifier: Modifier = Modifier
) {
    val members = activeGroup?.members.orEmpty()

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Teste de Som & Equalizador por Caixa",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Reproduza a faixa musical de teste (baixo, bateria, guitarra e estéreo), mute ou isole cada caixa, compare o som e faça o ajuste fino de volume, sincronia e equalizador (graves, médios e agudos).",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // Honest routing capability card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = if (capabilities.isGateG2Passed || isolatedPerSpeakerActive) {
                            "Modo de Isolamento Físico Ativo (Controle Individual por Caixa)"
                        } else {
                            "Modo Compartilhado OEM Ativo (Transparência de Roteamento)"
                        },
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (capabilities.isGateG2Passed || isolatedPerSpeakerActive) {
                            "Cada caixa recebe seu próprio fluxo DSP independente: Mute, Solo, Volume, Delay e Equalizador (Graves/Médios/Agudos) atuam fisicamente de forma separada."
                        } else {
                            "No compartilhamento nativo OEM, o Android envia um fluxo estéreo único para as caixas Bluetooth. Aqui você pode comparar a curva de EQ/volume de cada caixa ao vivo (Solo/Todas), salvar os perfis individuais para saídas isoladas/LAN e usar o Seletor de Mídia do sistema para mutar ou regular o volume Bluetooth nativo de cada caixa."
                        },
                        style = MaterialTheme.typography.bodySmall
                    )
                    OutlinedButton(onClick = onOpenMediaOutputSwitcher) {
                        Text("Abrir Seletor de Saída / Volume por Caixa (Sistema)")
                    }
                }
            }
        }

        // Multi-instrument musical stage & A/B compare bar
        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "1. Faixa Musical de Teste (Baixo, Bateria, Guitarra & Estéreo)",
                        fontWeight = FontWeight.SemiBold
                    )
                    Text(
                        text = soundCheckStatusText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(
                            onClick = onStartSoundCheck,
                            enabled = !isPlayingSoundCheck
                        ) {
                            Text("Tocar Música de Teste (Loop)")
                        }
                        OutlinedButton(
                            onClick = onStopSoundCheck,
                            enabled = isPlayingSoundCheck
                        ) {
                            Text("Parar Teste")
                        }
                    }

                    Text("Instrumentos / Foco do Teste", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SoundCheckMixKind.entries.forEach { mix ->
                            FilterChip(
                                selected = selectedMixKind == mix,
                                onClick = { onSelectMixKind(mix) },
                                label = { Text(mix.labelPt) }
                            )
                        }
                    }

                    if (members.isNotEmpty()) {
                        HorizontalDivider()
                        Text("Comparação Rápida (Ouvir Todas / Isolar Caixa)", style = MaterialTheme.typography.labelLarge)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = soloEndpointId == null,
                                onClick = { onSetSoloEndpoint(null) },
                                label = { Text("Ouvir Todas (${members.size})") }
                            )
                            members.forEach { m ->
                                FilterChip(
                                    selected = soloEndpointId == m.endpointId,
                                    onClick = { onSetSoloEndpoint(m.endpointId) },
                                    label = { Text("Só ${m.displayName}") }
                                )
                            }
                        }
                    }
                }
            }
        }

        if (members.isEmpty()) {
            item {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Text(
                            text = "Nenhum grupo ativo selecionado.",
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Abra a aba Caixas, selecione suas caixas conectadas e salve o grupo para liberar o console individual e o equalizador.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }
        } else {
            item {
                Text(
                    text = "2. Console Individual & Equalizador 3 Bandas (${members.size} caixa(s))",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
            }

            items(members, key = { it.endpointId.value }) { member ->
                SpeakerSoundCheckCard(
                    member = member,
                    isSoloed = soloEndpointId == member.endpointId,
                    isOtherSoloed = soloEndpointId != null && soloEndpointId != member.endpointId,
                    onToggleMute = { onToggleSpeakerMute(member.endpointId) },
                    onToggleSolo = {
                        val nextSolo = if (soloEndpointId == member.endpointId) null else member.endpointId
                        onSetSoloEndpoint(nextSolo)
                    },
                    onGainChange = { db -> onUpdateSpeakerGainDb(member.endpointId, db) },
                    onEqChange = { bass, mid, treble ->
                        onUpdateSpeakerEq(member.endpointId, bass, mid, treble)
                    },
                    onApplyPreset = { preset -> onApplySpeakerEqPreset(member.endpointId, preset) },
                    onAdjustDelayMs = { deltaMs -> onAdjustSpeakerDelayTrimMs(member.endpointId, deltaMs) }
                )
            }
        }

        // Save tuning + Keep active in background for YouTube / Spotify / Deezer
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "3. Salvar Ajustes & Manter Funcionando em 2º Plano",
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Após concluir o teste de som e equalização, salve no perfil e mantenha a central ativa em segundo plano para continuar gerenciando o Bluetooth e aplicando seus ajustes ao abrir YouTube, Spotify, Deezer ou qualquer outro player.",
                        style = MaterialTheme.typography.bodySmall
                    )

                    Button(
                        onClick = onSaveFineTuning,
                        enabled = members.isNotEmpty(),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Salvar Ajustes Finos e EQ no Grupo")
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "Manter Central Ativa em 2º Plano",
                                fontWeight = FontWeight.SemiBold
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
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SpeakerSoundCheckCard(
    member: GroupMemberConfig,
    isSoloed: Boolean,
    isOtherSoloed: Boolean,
    onToggleMute: () -> Unit,
    onToggleSolo: () -> Unit,
    onGainChange: (Float) -> Unit,
    onEqChange: (Float, Float, Float) -> Unit,
    onApplyPreset: (EqPresetKind) -> Unit,
    onAdjustDelayMs: (Float) -> Unit
) {
    val effectivelyMuted = member.muted || isOtherSoloed
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = member.displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Papel: ${member.role.labelPt} · Estado: ${
                            when {
                                isSoloed -> "SOLO ATIVO"
                                effectivelyMuted -> "MUTADA"
                                else -> "ATIVA"
                            }
                        }",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (effectivelyMuted) Color(0xFFE57373) else MaterialTheme.colorScheme.primary
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Button(
                        onClick = onToggleMute,
                        colors = if (member.muted) {
                            ButtonDefaults.buttonColors(
                                containerColor = Color(0xFFC92A2A),
                                contentColor = Color.White
                            )
                        } else {
                            ButtonDefaults.outlinedButtonColors()
                        }
                    ) {
                        Text(if (member.muted) "Mutada" else "Mutar")
                    }
                    OutlinedButton(onClick = onToggleSolo) {
                        Text(if (isSoloed) "Sair Solo" else "Solo")
                    }
                }
            }

            // Individual Volume
            val volumePercent = (((member.trimGainDb + 24f) / 30f) * 100f).toInt().coerceIn(0, 100)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "Volume: ${"%+.1f".format(member.trimGainDb)} dB ($volumePercent%)",
                    fontWeight = FontWeight.Medium
                )
                OutlinedButton(onClick = { onGainChange(0f) }) {
                    Text("0 dB")
                }
            }
            Slider(
                value = member.trimGainDb.coerceIn(-24f, 6f),
                onValueChange = onGainChange,
                valueRange = -24f..6f
            )

            HorizontalDivider()

            // Individual 3-Band Equalizer
            Text("Equalizador Individual (Graves · Médios · Agudos)", fontWeight = FontWeight.SemiBold)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EqPresetKind.entries.forEach { preset ->
                    FilterChip(
                        selected = kotlin.math.abs(member.eqBassDb - preset.bassDb) < 0.2f &&
                            kotlin.math.abs(member.eqMidDb - preset.midDb) < 0.2f &&
                            kotlin.math.abs(member.eqTrebleDb - preset.trebleDb) < 0.2f,
                        onClick = { onApplyPreset(preset) },
                        label = { Text(preset.labelPt) }
                    )
                }
            }

            Text("Graves (110 Hz): ${"%+.1f".format(member.eqBassDb)} dB", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = member.eqBassDb.coerceIn(-12f, 12f),
                onValueChange = { onEqChange(it, member.eqMidDb, member.eqTrebleDb) },
                valueRange = -12f..12f
            )

            Text("Médios (1,1 kHz): ${"%+.1f".format(member.eqMidDb)} dB", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = member.eqMidDb.coerceIn(-12f, 12f),
                onValueChange = { onEqChange(member.eqBassDb, it, member.eqTrebleDb) },
                valueRange = -12f..12f
            )

            Text("Agudos (5,5 kHz): ${"%+.1f".format(member.eqTrebleDb)} dB", style = MaterialTheme.typography.bodySmall)
            Slider(
                value = member.eqTrebleDb.coerceIn(-12f, 12f),
                onValueChange = { onEqChange(member.eqBassDb, member.eqMidDb, it) },
                valueRange = -12f..12f
            )

            HorizontalDivider()

            // Fine Sync Trim
            Text(
                text = "Ajuste Fino de Sincronia: ${"%+.1f".format(member.manualDelayTrimUs / 1000.0)} ms",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.Medium
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedButton(onClick = { onAdjustDelayMs(-1.0f) }) { Text("-1,0 ms") }
                OutlinedButton(onClick = { onAdjustDelayMs(-0.5f) }) { Text("-0,5 ms") }
                OutlinedButton(onClick = { onAdjustDelayMs(+0.5f) }) { Text("+0,5 ms") }
                OutlinedButton(onClick = { onAdjustDelayMs(+1.0f) }) { Text("+1,0 ms") }
            }
        }
    }
}
