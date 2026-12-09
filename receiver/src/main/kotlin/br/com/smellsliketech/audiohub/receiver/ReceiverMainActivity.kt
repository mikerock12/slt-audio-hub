package br.com.smellsliketech.audiohub.receiver

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import br.com.smellsliketech.audiohub.audio.lan.localIpv4Address
import kotlinx.coroutines.delay

/**
 * SLT Receiver: transforma um Android (pode ser um celular antigo) em destino do modo
 * Multicaixas Wi-Fi. Conecte a caixa Bluetooth a este aparelho, toque em Iniciar e adicione
 * este receptor no SLT Audio Hub com o código mostrado aqui.
 */
class ReceiverMainActivity : ComponentActivity() {
    private val notificationPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        setContent {
            MaterialTheme(
                colorScheme = darkColorScheme(
                    primary = Color(0xFFFF6D00),
                    background = Color(0xFF0E1012),
                    surface = Color(0xFF181B1F)
                )
            ) {
                Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    ReceiverScreen()
                }
            }
        }
    }
}

@Composable
private fun ReceiverScreen() {
    val context = LocalContext.current
    val prefs = remember { ReceiverPrefs(context) }
    val running by ReceiverService.running.collectAsState()
    val status by ReceiverService.status.collectAsState()
    var code by remember { mutableStateOf(prefs.pairingCode) }
    var name by remember { mutableStateOf(prefs.deviceName) }
    var ip by remember { mutableStateOf(localIpv4Address(context)) }
    var nowMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var updateStatus by remember { mutableStateOf<ReceiverUpdateStatus?>(null) }
    var updateCheck by remember { mutableStateOf(0) }
    val uriHandler = LocalUriHandler.current
    LaunchedEffect(updateCheck) {
        updateStatus = ReceiverUpdateStatus.Checking
        updateStatus = ReceiverUpdates.check(BuildConfig.VERSION_CODE)
    }
    LaunchedEffect(Unit) {
        while (true) {
            nowMs = System.currentTimeMillis()
            ip = localIpv4Address(context)
            delay(1_000)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("SLT Receiver", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, color = Color.White)
        Text(
            "Conecte a caixa Bluetooth a este aparelho. Depois toque em Iniciar e, no SLT Audio Hub, " +
                "abra Multicaixas e adicione este receptor com o endereço e o código abaixo.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFCED4DA)
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Endereço deste aparelho", style = MaterialTheme.typography.labelMedium)
                Text(ip ?: "Sem Wi-Fi", fontSize = 26.sp, fontWeight = FontWeight.Bold)
                Text("Código de pareamento", style = MaterialTheme.typography.labelMedium)
                Text(code, fontSize = 34.sp, fontWeight = FontWeight.Bold, letterSpacing = 4.sp)
                if (!running) {
                    OutlinedButton(onClick = { code = prefs.regenerateCode() }) { Text("Gerar novo código") }
                }
            }
        }

        if (!running) {
            OutlinedTextField(
                value = name,
                onValueChange = { name = it.take(40) },
                label = { Text("Nome que aparece no SLT Audio Hub") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(enabled = !running, onClick = {
                prefs.deviceName = name
                ReceiverService.start(context)
            }) { Text("Iniciar") }
            OutlinedButton(enabled = running, onClick = { ReceiverService.stop(context) }) { Text("Encerrar") }
        }

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                val receiving = status.lastPacketMs > 0 && nowMs - status.lastPacketMs < 3_000
                Text(
                    when {
                        status.error != null -> status.error!!
                        !running -> "Parado"
                        receiving && status.player.isPlaying -> "Tocando"
                        receiving -> "Conectado ao SLT Audio Hub"
                        status.rejectedPackets > 0 && status.acceptedPackets == 0L ->
                            "O SLT Audio Hub está chamando, mas com outro código. No Hub, corrija o código deste receptor para $code."
                        else -> "Aguardando o SLT Audio Hub nesta rede"
                    },
                    fontWeight = FontWeight.SemiBold
                )
                status.label?.let { Text("Caixa: $it") }
                if (running) {
                    Text("Volume ${status.settings.volumePercent}%${if (status.settings.muted) " (mudo)" else ""} · Canal ${status.settings.channelMode.shortPt} · Atraso ${status.settings.delayMs} ms")
                    Text(
                        "Relógio: ${if (status.clockSynced) "sincronizado" else "sincronizando"}" +
                            (status.rttMs?.let { " · rede ${"%.1f".format(it)} ms" } ?: "") +
                            " · erro ${"%.1f".format(status.player.lastErrorMs)} ms",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text("Pacotes: ${status.acceptedPackets} aceitos · ${status.rejectedPackets} recusados", style = MaterialTheme.typography.bodySmall)
                }
            }
        }

        Text(
            "O volume, a equalização, o canal e o atraso desta caixa são ajustados no SLT Audio Hub. " +
                "Deixe o volume de mídia deste aparelho alto e a tela pode ficar apagada.",
            style = MaterialTheme.typography.bodySmall,
            color = Color(0xFFADB5BD)
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Sobre e atualização", fontWeight = FontWeight.Bold)
                Text("SLT Receiver ${BuildConfig.VERSION_NAME} · Build ${BuildConfig.VERSION_CODE}")
                Text(
                    when (val current = updateStatus) {
                        null -> "Consulte a versão publicada no portal."
                        ReceiverUpdateStatus.Checking -> "Consultando o portal…"
                        ReceiverUpdateStatus.Current -> "Você já tem a versão mais recente do portal."
                        ReceiverUpdateStatus.Unavailable -> "Não foi possível consultar o portal. Tente novamente."
                        is ReceiverUpdateStatus.Available -> "A versão ${current.version} está disponível. Atualize também o SLT Audio Hub."
                    },
                    style = MaterialTheme.typography.bodySmall
                )
                if (updateStatus is ReceiverUpdateStatus.Available) {
                    Button(onClick = { uriHandler.openUri(ReceiverUpdates.DOWNLOAD_URL) }) { Text("Baixar atualização") }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { updateCheck++ }, enabled = updateStatus != ReceiverUpdateStatus.Checking) {
                        Text("Verificar agora")
                    }
                    OutlinedButton(onClick = { uriHandler.openUri(ReceiverUpdates.PORTAL_PAGE) }) { Text("Portal") }
                }
            }
        }
    }
}
