package br.com.smellsliketech.audiohub.receiver

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import br.com.smellsliketech.audiohub.audio.backend.network.LanScopeValidator
import br.com.smellsliketech.audiohub.audio.backend.network.LanSessionCipher
import br.com.smellsliketech.audiohub.audio.backend.network.PlayoutJitterBuffer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.security.SecureRandom

/**
 * Companion SLT Receiver APK (`AH-016`, §12):
 * Receives authenticated LAN `AES-256-GCM` audio frames on opt-in local UDP port 49320,
 * rejects non-LAN IPs and replayed sequence numbers, buffers until playout deadline,
 * and outputs to its local speaker / connected Bluetooth sink.
 */
class ReceiverMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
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
    val scope = rememberCoroutineScope()
    var pairingCode by remember {
        val rnd = SecureRandom().nextInt(900_000) + 100_000
        mutableStateOf(rnd.toString())
    }
    var sessionId by remember { mutableStateOf("slt-lan-default") }
    var isListening by remember { mutableStateOf(false) }
    var acceptedPackets by remember { mutableIntStateOf(0) }
    var rejectedPackets by remember { mutableIntStateOf(0) }
    var listenerJob by remember { mutableStateOf<Job?>(null) }

    DisposableEffect(Unit) {
        onDispose {
            listenerJob?.cancel()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text(
            text = "SLT Receiver — Receptor LAN Autenticado",
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground
        )
        Text(
            text = "Transforma um segundo Android conectado a uma caixa Bluetooth em destino sincronizável (SLT Sync, Channel Studio e Motion Surround) via Wi-Fi local.",
            style = MaterialTheme.typography.bodyMedium,
            color = Color(0xFFCED4DA)
        )

        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Pareamento Autenticado (AES-256-GCM · Escopo LAN)", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(
                    value = sessionId,
                    onValueChange = { if (!isListening) sessionId = it },
                    label = { Text("Identificador da Sessão") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = pairingCode,
                    onValueChange = { if (!isListening) pairingCode = it },
                    label = { Text("Código de Pareamento (6 dígitos)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Text("Porta UDP local (opt-in): 49320 · Nenhuma porta exposta à internet.")
                Text("Pacotes autenticados: $acceptedPackets · Rejeitados/Replay: $rejectedPackets")

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Button(
                        enabled = !isListening && pairingCode.length >= 4,
                        onClick = {
                            isListening = true
                            listenerJob = scope.launch(Dispatchers.IO) {
                                runLanReceiverLoop(
                                    pairingCode = pairingCode,
                                    sessionId = sessionId,
                                    onAccepted = { acceptedPackets++ },
                                    onRejected = { rejectedPackets++ }
                                )
                            }
                        }
                    ) {
                        Text("Iniciar Recepção (Consentimento Local)")
                    }
                    OutlinedButton(
                        enabled = isListening,
                        onClick = {
                            listenerJob?.cancel()
                            listenerJob = null
                            isListening = false
                        }
                    ) {
                        Text("Encerrar")
                    }
                }
            }
        }
    }
}

private suspend fun kotlinx.coroutines.CoroutineScope.runLanReceiverLoop(
    pairingCode: String,
    sessionId: String,
    onAccepted: () -> Unit,
    onRejected: () -> Unit
) {
    val cipher = LanSessionCipher(pairingCode, sessionId)
    val jitter = PlayoutJitterBuffer(maxFrames = 64)
    val sampleRate = 48_000
    val minBuf = AudioTrack.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_OUT_STEREO,
        AudioFormat.ENCODING_PCM_16BIT
    ).coerceAtLeast(8192)

    val track = AudioTrack.Builder()
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                .build()
        )
        .setAudioFormat(
            AudioFormat.Builder()
                .setSampleRate(sampleRate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()
        )
        .setBufferSizeInBytes(minBuf * 2)
        .setTransferMode(AudioTrack.MODE_STREAM)
        .build()

    val socket = DatagramSocket(49320).apply { soTimeout = 400 }
    val rxBuf = ByteArray(4096)
    try {
        track.play()
        while (isActive) {
            val pkt = DatagramPacket(rxBuf, rxBuf.size)
            val received = runCatching {
                socket.receive(pkt)
                true
            }.getOrDefault(false)

            if (received) {
                val sender = pkt.address
                if (sender == null || !LanScopeValidator.isAllowedLanAddress(sender)) {
                    onRejected()
                    continue
                }
                val raw = pkt.data.copyOfRange(0, pkt.length)
                val opened = cipher.openFrameAndCheckReplay(raw)
                if (opened == null) {
                    onRejected()
                    continue
                }
                onAccepted()
                jitter.push(opened)
            }

            val nowUs = System.nanoTime() / 1_000L
            while (true) {
                val ready = jitter.popReady(nowUs) ?: break
                track.write(ready.pcmPayload, 0, ready.pcmPayload.size)
            }
        }
    } finally {
        runCatching { socket.close() }
        runCatching { track.stop() }
        runCatching { track.release() }
    }
}
