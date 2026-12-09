package br.com.smellsliketech.audiohub.audio.lan

import br.com.smellsliketech.audiohub.audio.backend.network.LanScopeValidator
import br.com.smellsliketech.audiohub.audio.backend.network.LanSessionCipher
import br.com.smellsliketech.audiohub.audio.backend.network.NtpClockSample
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.util.concurrent.atomic.AtomicLong

data class ReceiverStatus(
    val listening: Boolean = false,
    val senderAddress: String? = null,
    val lastPacketMs: Long = 0L,
    val acceptedPackets: Long = 0L,
    val rejectedPackets: Long = 0L,
    val clockSynced: Boolean = false,
    val rttMs: Float? = null,
    val label: String? = null,
    val settings: EndpointSettings = EndpointSettings(),
    val player: PlayerStats = PlayerStats(),
    val error: String? = null
)

/**
 * Lado receptor: recebe o áudio autenticado do SLT Audio Hub pela rede local, sincroniza o relógio
 * com o emissor e toca na saída de mídia deste aparelho (alto-falante ou caixa Bluetooth conectada).
 */
class LanReceiverEngine(
    private val pairingCode: String,
    private val deviceName: String,
    /** Prende o socket à rede Wi-Fi, para que as respostas não saiam pelos dados móveis. */
    private val socketBinder: ((DatagramSocket) -> Unit)? = null
) {
    private val rxCipher = LanSessionCipher(pairingCode, LanWire.SESSION_ID, LanSessionCipher.DIRECTION_SENDER_TO_RECEIVER)
    private val txCipher = LanSessionCipher(pairingCode, LanWire.SESSION_ID, LanSessionCipher.DIRECTION_RECEIVER_TO_SENDER)
    private val clock = ClockOffsetEstimator()
    private val sequence = AtomicLong(System.currentTimeMillis() * 1_000L)
    private val player = ScheduledPcmPlayer("receiver") { clock.offsetUs() }

    @Volatile
    private var running = false
    private var socket: DatagramSocket? = null
    private var rxThread: Thread? = null
    private var pingThread: Thread? = null

    @Volatile
    private var sender: InetSocketAddress? = null

    @Volatile
    private var lastAcceptedMs = 0L

    private val _status = MutableStateFlow(ReceiverStatus())
    val status: StateFlow<ReceiverStatus> = _status.asStateFlow()

    fun start() {
        if (running) return
        var candidate: DatagramSocket? = null
        val s = runCatching {
            DatagramSocket(null).also { candidate = it }.apply {
                reuseAddress = true
                soTimeout = 400
                bind(InetSocketAddress(LanWire.RECEIVER_PORT))
                socketBinder?.invoke(this)
            }
        }.getOrElse {
            runCatching { candidate?.close() }
            _status.value = _status.value.copy(error = "Não foi possível abrir a porta ${LanWire.RECEIVER_PORT} no Wi-Fi: ${it.message ?: it.javaClass.simpleName}")
            return
        }
        socket = s
        running = true
        player.start()
        _status.value = _status.value.copy(listening = true, error = null)
        rxThread = Thread({ receiveLoop(s) }, "slt-receiver-rx").apply { start() }
        pingThread = Thread({ pingLoop(s) }, "slt-receiver-clock").apply { start() }
    }

    fun stop() {
        running = false
        runCatching { socket?.close() }
        runCatching { rxThread?.join(1_000) }
        pingThread?.interrupt()
        runCatching { pingThread?.join(1_000) }
        player.release()
        socket = null
        _status.value = ReceiverStatus()
    }

    private fun receiveLoop(s: DatagramSocket) {
        val buf = ByteArray(4096)
        var accepted = 0L
        var rejected = 0L
        var lastPublishMs = 0L
        while (running) {
            val pkt = DatagramPacket(buf, buf.size)
            try {
                s.receive(pkt)
            } catch (_: SocketTimeoutException) {
                publish(accepted, rejected)
                continue
            } catch (_: Exception) {
                if (!running) break
                continue
            }
            val t4 = monotonicNowUs()
            val from = pkt.address
            if (from == null || !LanScopeValidator.isAllowedLanAddress(from)) {
                rejected++
                continue
            }
            val opened = rxCipher.openFrameAndCheckReplay(pkt.data.copyOfRange(0, pkt.length))
            val message = opened?.let { LanWire.decode(it.pcmPayload) }
            if (opened == null || message == null) {
                rejected++
                continue
            }
            accepted++
            lastAcceptedMs = System.currentTimeMillis()
            val origin = InetSocketAddress(from, pkt.port)
            if (sender != origin) {
                // Novo emissor (ou o app foi reaberto): recomeça a sincronia de relógio.
                sender = origin
                clock.reset()
                player.flush()
            }
            when (message) {
                is LanMessage.Audio -> player.enqueue(message, opened.playoutDeadlineUs)
                is LanMessage.Config -> {
                    player.settings = message.settings
                    _status.value = _status.value.copy(settings = message.settings, label = message.label)
                }
                is LanMessage.Stop -> player.flush()
                is LanMessage.Pong -> clock.add(NtpClockSample.compute(message.t1Us, message.t2Us, message.t3Us, t4))
                is LanMessage.Ping -> Unit
            }
            val nowMs = System.currentTimeMillis()
            if (nowMs - lastPublishMs > 250) {
                lastPublishMs = nowMs
                publish(accepted, rejected)
            }
        }
    }

    private fun publish(accepted: Long, rejected: Long) {
        val rtt = clock.bestRttUs()
        _status.value = _status.value.copy(
            senderAddress = sender?.address?.hostAddress,
            lastPacketMs = lastAcceptedMs,
            acceptedPackets = accepted,
            rejectedPackets = rejected,
            clockSynced = clock.offsetUs() != null,
            rttMs = rtt?.let { it / 1000f },
            player = player.stats.value
        )
    }

    private fun pingLoop(s: DatagramSocket) {
        try {
            while (running) {
                val target = sender
                if (target != null) {
                    val payload = LanWire.encode(LanMessage.Ping(monotonicNowUs(), deviceName))
                    val sealed = txCipher.sealFrame(sequence.incrementAndGet(), 0L, payload)
                    runCatching { s.send(DatagramPacket(sealed, sealed.size, target.address, target.port)) }
                }
                Thread.sleep(if (clock.sampleCount() < 12) 250L else 1_000L)
            }
        } catch (_: InterruptedException) {
            // encerrando
        }
    }

    companion object {
        fun isLanAddress(address: InetAddress): Boolean = LanScopeValidator.isAllowedLanAddress(address)
    }
}
