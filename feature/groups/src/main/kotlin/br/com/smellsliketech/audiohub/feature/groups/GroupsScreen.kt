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
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
    hasBtPermission: Boolean,
    onRequestBtPermission: () -> Unit,
    onToggleSpeakerSelection: (EndpointId) -> Unit,
    onSelectAllConnectedSpeakers: () -> Unit,
    onAddSpeakerToSharedPlayback: (EndpointId) -> Unit,
    onTryDualAudioMultiRoute: () -> Unit,
    onSelectBackend: (BackendKind) -> Unit,
    onAddSimulatedBenchPairForDemo: () -> Unit,
    onAddLanReceiverEndpoint: (String) -> Unit,
    onSaveAndActivateGroup: (String) -> Unit,
    onActivateExistingGroup: (SpeakerGroup) -> Unit,
    onOpenMediaOutputSwitcher: () -> Unit,
    onOpenBluetoothSettings: () -> Unit,
    onRefreshSpeakers: () -> Unit,
    modifier: Modifier = Modifier
) {
    var groupName by rememberSaveable { mutableStateOf(activeGroup?.name ?: "Sala Principal") }
    var lanReceiverLabel by rememberSaveable { mutableStateOf("SLT Receiver Secundário (LAN)") }
    var showOfflineSaved by rememberSaveable { mutableStateOf(false) }

    val connectedSpeakers = discoveredSpeakers.filter { it.isConnected }
    val offlineSpeakers = discoveredSpeakers.filter { !it.isConnected }
    val activeMemberIds = activeGroup?.members?.map { it.endpointId }?.toSet().orEmpty()
    val hasUnincludedConnected = connectedSpeakers.any { it.id !in activeMemberIds }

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
                text = "Todas as caixas conectadas no Bluetooth (A2DP / LE Audio) aparecem no topo, inclusive quando uma está como rota ativa e outra em standby aguardando Saída Dupla.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        if (!hasBtPermission) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "Permissão Bluetooth Necessária (Dispositivos Próximos)",
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Sem a permissão Bluetooth do Android 12+, o sistema oculta as caixas pareadas e os perfis A2DP conectados. Conceda agora para detectar todas as caixas juntas.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Button(onClick = onRequestBtPermission) {
                            Text("Permitir Acesso Bluetooth Agora")
                        }
                    }
                }
            }
        }

        if (connectedSpeakers.size >= 2 && connectedSpeakers.any { !it.isActiveOutputRoute }) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "${connectedSpeakers.size} Caixas Conectadas no Bluetooth — Ative a Saída Dupla",
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Nesta ROM, o Seletor de Mídia apenas troca a caixa ativa: não selecione a segunda caixa nele. Use 'Configurar Compartilhar Áudio' e, no Bluetooth, ative 'Compartilhar áudio' na caixa conectada; confirme a segunda caixa quando a HyperOS solicitar. Durante a música, o app verifica o estado A2DP de cada caixa.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onTryDualAudioMultiRoute) {
                                Text("Configurar Compartilhar Áudio (HyperOS)")
                            }
                            OutlinedButton(onClick = onOpenMediaOutputSwitcher) {
                                Text("Trocar Saída (uma por vez)")
                            }
                        }
                    }
                }
            }
        }

        item {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "1. Caixas Conectadas Agora (${connectedSpeakers.size})",
                            fontWeight = FontWeight.SemiBold
                        )
                        OutlinedButton(onClick = onRefreshSpeakers) {
                            Text("Atualizar")
                        }
                    }

                    if (connectedSpeakers.isEmpty()) {
                        Text(
                            text = "Nenhuma caixa Bluetooth conectada agora. Conecte suas caixas no Bluetooth do celular ou adicione um SLT Receiver LAN.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        connectedSpeakers.forEach { spk ->
                            SpeakerSelectionRow(
                                speaker = spk,
                                checked = spk.id in selectedSpeakerIds,
                                onToggle = { onToggleSpeakerSelection(spk.id) },
                                onAddRouteToSharedSession = if (!spk.isActiveOutputRoute) {
                                    { onAddSpeakerToSharedPlayback(spk.id) }
                                } else {
                                    null
                                }
                            )
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(onClick = onSelectAllConnectedSpeakers) {
                                Text(
                                    if (hasUnincludedConnected) {
                                        "Selecionar Todas Conectadas (${connectedSpeakers.size})"
                                    } else {
                                        "Marcar Todas Conectadas (${connectedSpeakers.size})"
                                    }
                                )
                            }
                            OutlinedButton(onClick = onOpenMediaOutputSwitcher) {
                                Text("Trocar Saída (uma por vez)")
                            }
                        }
                    }

                    HorizontalDivider()

                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onOpenBluetoothSettings) {
                            Text("Configurações Bluetooth")
                        }
                        OutlinedButton(onClick = { onAddLanReceiverEndpoint(lanReceiverLabel) }) {
                            Text("+ Adicionar SLT Receiver (LAN)")
                        }
                        OutlinedButton(onClick = onAddSimulatedBenchPairForDemo) {
                            Text("+ Fixture Virtual (Simulação)")
                        }
                    }

                    if (offlineSpeakers.isNotEmpty()) {
                        OutlinedButton(
                            onClick = { showOfflineSaved = !showOfflineSaved },
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                if (showOfflineSaved) {
                                    "Ocultar Dispositivos Salvos Offline (${offlineSpeakers.size})"
                                } else {
                                    "Mostrar Dispositivos Salvos Offline (${offlineSpeakers.size})"
                                }
                            )
                        }
                        if (showOfflineSaved) {
                            offlineSpeakers.forEach { spk ->
                                SpeakerSelectionRow(
                                    speaker = spk,
                                    checked = spk.id in selectedSpeakerIds,
                                    onToggle = { onToggleSpeakerSelection(spk.id) }
                                )
                            }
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
                            text = "Nota: APP_FANOUT permanece desabilitado até que o isolamento físico T5/T6 (Gate G2) seja comprovado em Diagnóstico. Para 2+ caixas Bluetooth use Compartilhamento Nativo (OEM).",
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
                            text = "${grp.members.size} caixa(s): ${grp.members.joinToString(", ") { it.displayName }} · ${grp.preferredBackend.displayNamePt}",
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

@Composable
private fun SpeakerSelectionRow(
    speaker: SpeakerDevice,
    checked: Boolean,
    onToggle: () -> Unit,
    onAddRouteToSharedSession: (() -> Unit)? = null
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth()
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = { onToggle() }
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "${speaker.aliasName} (${speaker.reportedCodec})",
                fontWeight = FontWeight.Medium
            )
            Text(
                text = "${speaker.connectionStatusLabelPt} · ID ${speaker.redactedAddress}",
                style = MaterialTheme.typography.bodySmall,
                color = if (speaker.isConnected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                }
            )
        }
        if (onAddRouteToSharedSession != null) {
            OutlinedButton(onClick = onAddRouteToSharedSession) {
                Text("Configurar Compartilhamento")
            }
        }
    }
}
