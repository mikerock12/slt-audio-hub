package br.com.smellsliketech.audiohub.audio.lan

import br.com.smellsliketech.audiohub.audio.backend.network.LanScopeValidator
import br.com.smellsliketech.audiohub.audio.backend.network.LanSessionCipher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Destino remoto (um SLT Receiver na rede local). */
data class RemoteReceiver(
    val id: String,
    val label: String,
    val host: String,
    val pairingCode: String,
    val enabled: Boolean,
    val settings: EndpointSettings
)

data class RemoteLinkStatus(
    val lastSeenMs: Long = 0L,
    val reportedName: String? = null,
    val lastError: String? = null,
    /** Último erro ao enviar para este receptor (por exemplo, rede inalcançável). */
    val sendError: String? = null
) {
    fun isOnline(nowMs: Long): Boolean = lastSeenMs > 0 && nowMs - lastSeenMs < 4_000L
}

/**
 * Lado emissor da LAN: envia áudio e ajustes para cada SLT Receiver e responde aos pedidos de
 * relógio deles. Cada receptor tem a própria chave (código de pareamento) e o próprio contador.
 */
class LanStreamSender {
    private class Link(
        val remote: RemoteReceiver,
        val address: InetAddress,
        val txCipher: LanSessionCipher,
        val rxCipher: LanSessionCipher,
        val sequence: AtomicLong
    ) {
        @Volatile
        var lastSendError: String? = null
    }

    @Volatile
    private var socket: DatagramSocket = DatagramSocket().apply { soTimeout = 500 }
    private val links = ConcurrentHashMap<String, Link>()

    @Volatile
    private var running = true
    private val receiveThread = Thread({ receiveLoop() }, "slt-lan-sender-rx").apply {
        isDaemon = true
        start()
    }

    private val _status = MutableStateFlow<Map<String, RemoteLinkStatus>>(emptyMap())
    val status: StateFlow<Map<String, RemoteLinkStatus>> = _status.asStateFlow()

    /**
     * Atualiza a lista de receptores. A resolução de nomes pode bloquear: chame fora da thread principal.
     */
    fun setRemotes(remotes: List<RemoteReceiver>) {
        val wanted = remotes.associateBy { it.id }
        links.keys.filter { it !in wanted }.forEach { links.remove(it) }
        for (remote in remotes) {
            val existing = links[remote.id]
            if (existing != null && existing.remote.host == remote.host && existing.remote.pairingCode == remote.pairingCode) {
                links[remote.id] = Link(remote, existing.address, existing.txCipher, existing.rxCipher, existing.sequence)
                continue
            }
            val address = runCatching { InetAddress.getByName(remote.host) }.getOrNull()
            if (address == null || !LanScopeValidator.isAllowedLanAddress(address)) {
                updateStatus(remote.id) { it.copy(lastError = "Endereço fora da rede local ou inválido: ${remote.host}") }
                links.remove(remote.id)
                continue
            }
            links[remote.id] = Link(
                remote = remote,
                address = address,
                txCipher = LanSessionCipher(remote.pairingCode, LanWire.SESSION_ID, LanSessionCipher.DIRECTION_SENDER_TO_RECEIVER),
                rxCipher = LanSessionCipher(remote.pairingCode, LanWire.SESSION_ID, LanSessionCipher.DIRECTION_RECEIVER_TO_SENDER),
                sequence = AtomicLong(System.currentTimeMillis() * 1_000L)
            )
            updateStatus(remote.id) { it.copy(lastError = null) }
        }
    }

    /**
     * Troca o socket por um novo preso à rede indicada por [binder] (Wi-Fi), ou solto quando null.
     * Chame quando a rede Wi-Fi mudar.
     */
    fun rebind(binder: ((DatagramSocket) -> Unit)?) {
        val fresh = DatagramSocket().apply { soTimeout = 500 }
        try {
            binder?.invoke(fresh)
        } catch (error: Exception) {
            runCatching { fresh.close() }
            throw error
        }
        val old = socket
        socket = fresh
        runCatching { old.close() }
        links.keys.forEach { id -> updateStatus(id) { RemoteLinkStatus() } }
    }

    fun sendAudio(audio: LanMessage.Audio, playAtSenderUs: Long) {
        val payload = LanWire.encode(audio)
        for (link in links.values) {
            if (!link.remote.enabled) continue
            send(link, payload, playAtSenderUs)
        }
    }

    /** Envia áudio só para um receptor (teste de som e calibração de uma caixa). */
    fun sendAudioTo(id: String, audio: LanMessage.Audio, playAtSenderUs: Long) {
        val link = links[id] ?: return
        send(link, LanWire.encode(audio), playAtSenderUs)
    }

    fun sendConfig(effective: Map<String, EndpointSettings>) {
        for (link in links.values) {
            val settings = effective[link.remote.id] ?: link.remote.settings
            send(link, LanWire.encode(LanMessage.Config(settings, link.remote.label)), 0L)
        }
    }

    fun sendStop(streamId: Int) {
        val payload = LanWire.encode(LanMessage.Stop(streamId))
        for (link in links.values) send(link, payload, 0L)
    }

    fun close() {
        running = false
        runCatching { socket.close() }
        runCatching { receiveThread.join(1_000) }
    }

    private fun send(link: Link, payload: ByteArray, playAtUs: Long) {
        val packet = link.txCipher.sealFrame(link.sequence.incrementAndGet(), playAtUs, payload)
        val result = runCatching {
            socket.send(DatagramPacket(packet, packet.size, link.address, LanWire.RECEIVER_PORT))
        }
        val error = result.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName }
        if (error != link.lastSendError) {
            link.lastSendError = error
            updateStatus(link.remote.id) { it.copy(sendError = error) }
        }
    }

    private fun receiveLoop() {
        val buf = ByteArray(2048)
        while (running) {
            val pkt = DatagramPacket(buf, buf.size)
            val current = socket
            try {
                current.receive(pkt)
            } catch (_: SocketTimeoutException) {
                continue
            } catch (_: Exception) {
                if (!running) break
                continue
            }
            val t2 = monotonicNowUs()
            val from = pkt.address ?: continue
            if (!LanScopeValidator.isAllowedLanAddress(from)) continue
            val link = links.values.firstOrNull { it.address == from } ?: continue
            val raw = pkt.data.copyOfRange(0, pkt.length)
            val opened = link.rxCipher.openFrameAndCheckReplay(raw) ?: continue
            val ping = LanWire.decode(opened.pcmPayload) as? LanMessage.Ping ?: continue
            val pong = LanWire.encode(LanMessage.Pong(ping.t1Us, t2, monotonicNowUs()))
            val sealed = link.txCipher.sealFrame(link.sequence.incrementAndGet(), 0L, pong)
            runCatching { current.send(DatagramPacket(sealed, sealed.size, from, pkt.port)) }
            updateStatus(link.remote.id) {
                it.copy(lastSeenMs = System.currentTimeMillis(), reportedName = ping.receiverName, lastError = null)
            }
        }
    }

    private fun updateStatus(id: String, change: (RemoteLinkStatus) -> RemoteLinkStatus) {
        synchronized(_status) {
            val current = _status.value
            _status.value = current + (id to change(current[id] ?: RemoteLinkStatus()))
        }
    }
}
