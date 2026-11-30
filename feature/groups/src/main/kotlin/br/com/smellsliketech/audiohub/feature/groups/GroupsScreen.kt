package br.com.smellsliketech.audiohub.feature.groups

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
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.SpeakerDevice
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun GroupsScreen(
    discoveredSpeakers: List<SpeakerDevice>,
    selectedSpeakerIds: Set<EndpointId>,
    selectedBackend: BackendKind,
    capabilities: CapabilitySnapshot,
    savedGroups: List<SpeakerGroup>,
    activeGroup: SpeakerGroup?,
    onToggleSpeakerSelection: (EndpointId) -> Unit,
    onSelectBackend: (BackendKind) -> Unit,
    onAddSimulatedBenchPairForDemo: () -> Unit,
    onAddLanReceiverEndpoint: (String) -> Unit,
    onSaveAndActivateGroup: (String) -> Unit,
    onActivateExistingGroup: (SpeakerGroup) -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var groupName by rememberSaveable { mutableStateOf("Sala Principal") }
    var lanReceiverLabel by rememberSaveable { mutableStateOf("SLT Receiver Secundário (LAN)") }

    LazyColumn(
        modifier = modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Text(
                text = "Caixas e Grupos de Reprodução",
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.semantics { heading() }
            )
            Text(
                text = "Prioridade P0/P1: tocar a mesma música simultaneamente em 2+ caixas via OEM_SHARED sem exigir isolamento individual como pré-requisito.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("1. Selecionar Destinos para o Grupo", fontWeight = FontWeight.SemiBold)
                    if (discoveredSpeakers.isEmpty()) {
                        Text(
                            text = "Nenhuma caixa Bluetooth ativa detectada. Conecte suas caixas nas configurações do Android ou adicione um SLT Receiver LAN.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        discoveredSpeakers.forEach { spk ->
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Checkbox(
                                    checked = spk.id in selectedSpeakerIds,
                                    onCheckedChange = { onToggleSpeakerSelection(spk.id) }
                                )
                                Column {
                                    Text("${spk.aliasName} (${spk.transport.name})", fontWeight = FontWeight.Medium)
                                    Text(
                                        "ID redigido: ${spk.redactedAddress} · Conectada: ${if (spk.isConnected) "Sim" else "Não"}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                            }
                        }
                    }

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onOpenBluetoothSettings) {
                            Text("Abrir Bluetooth do Sistema")
                        }
                        OutlinedButton(onClick = { onAddLanReceiverEndpoint(lanReceiverLabel) }) {
                            Text("+ Adicionar SLT Receiver (LAN)")
                        }
                        OutlinedButton(onClick = onAddSimulatedBenchPairForDemo) {
                            Text("+ Carregar Fixture Virtual (Simulação Host)")
                        }
                    }
                    OutlinedTextField(
                        value = lanReceiverLabel,
                        onValueChange = { lanReceiverLabel = it },
                        label = { Text("Nome do SLT Receiver LAN opcional") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("2. Modo de Operação (Sem Troca Silenciosa)", fontWeight = FontWeight.SemiBold)
                    val selectableBackends = listOf(
                        BackendKind.OEM_SHARED,
                        BackendKind.APP_SINGLE,
                        BackendKind.APP_FANOUT,
                        BackendKind.LE_SHARED,
                        BackendKind.WIFI_RECEIVER
                    )
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        selectableBackends.forEach { backend ->
                            val enabled = backend != BackendKind.APP_FANOUT || capabilities.isGateG2Passed
                            FilterChip(
                                selected = selectedBackend == backend,
                                enabled = enabled,
                                onClick = { onSelectBackend(backend) },
                                label = { Text(backend.displayNamePt) }
                            )
                        }
                    }
                    if (!capabilities.isGateG2Passed) {
                        Text(
                            text = "Nota: APP_FANOUT permanece desabilitado até que o isolamento físico T5/T6 (Gate G2) seja comprovado em Diagnóstico. Para compartilhamento imediato use Compartilhamento Nativo (OEM).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.secondary
                        )
                    }
                    OutlinedTextField(
                        value = groupName,
                        onValueChange = { groupName = it },
                        label = { Text("Nome do Grupo / Ambiente") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Button(
                        onClick = { onSaveAndActivateGroup(groupName) },
                        enabled = selectedSpeakerIds.isNotEmpty() && groupName.isNotBlank()
                    ) {
                        Text("Salvar e Ativar Grupo (${selectedSpeakerIds.size} saída(s))")
                    }
                }
            }
        }

        item {
            Text(
                text = "Grupos Salvos (${savedGroups.size})",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
        }

        items(savedGroups, key = { it.groupId }) { grp ->
            val isCurrent = activeGroup?.groupId == grp.groupId
            Card(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "${grp.name} ${if (isCurrent) "(Ativo)" else ""}",
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "${grp.members.size} caixa(s) · Backend: ${grp.preferredBackend.displayNamePt}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    OutlinedButton(onClick = { onActivateExistingGroup(grp) }) {
                        Text(if (isCurrent) "Reaplicar" else "Ativar")
                    }
                }
            }
        }
    }
}
