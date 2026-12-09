package br.com.smellsliketech.audiohub.audio.lan

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Emissor e receptor reais conversando pela interface de loopback: pareamento, ajustes por caixa,
 * sincronia de relógio e rejeição de código errado. Não envia áudio (o AudioTrack não existe na JVM).
 */
class LanLoopbackTest {

    private fun waitUntil(timeoutMs: Long, condition: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            if (condition()) return true
            Thread.sleep(20)
        }
        return condition()
    }

    @Test
    fun `receiver applies settings and synchronizes its clock with the sender`() {
        val receiver = LanReceiverEngine(pairingCode = "246810", deviceName = "Teste JVM")
        val sender = LanStreamSender()
        try {
            receiver.start()
            assertTrue(receiver.status.value.listening)
            val settings = EndpointSettings(volumePercent = 42, bassDb = 4f, channelMode = ChannelMode.LEFT, delayMs = 120)
            sender.setRemotes(listOf(RemoteReceiver("rx-1", "Caixa teste", "127.0.0.1", "246810", true, settings)))

            val gotConfig = waitUntil(5_000) {
                sender.sendConfig(emptyMap())
                receiver.status.value.label == "Caixa teste"
            }
            assertTrue("receptor não recebeu os ajustes", gotConfig)
            assertEquals(settings, receiver.status.value.settings)

            assertTrue("relógio não sincronizou", waitUntil(5_000) { receiver.status.value.clockSynced })
            assertTrue("emissor não viu o receptor", waitUntil(5_000) { sender.status.value["rx-1"]?.isOnline(System.currentTimeMillis()) == true })
            assertEquals("Teste JVM", sender.status.value["rx-1"]?.reportedName)
        } finally {
            sender.close()
            receiver.stop()
        }
    }

    @Test
    fun `sender keeps talking to the receiver after its socket is rebound`() {
        val receiver = LanReceiverEngine(pairingCode = "135790", deviceName = "Teste JVM")
        val sender = LanStreamSender()
        try {
            receiver.start()
            sender.setRemotes(listOf(RemoteReceiver("rx-3", "Antes", "127.0.0.1", "135790", true, EndpointSettings())))
            assertTrue(waitUntil(5_000) { sender.sendConfig(emptyMap()); receiver.status.value.label == "Antes" })
            // A rede Wi-Fi mudou: o Hub troca de socket e o receptor passa a responder para o novo.
            sender.rebind(null)
            sender.setRemotes(listOf(RemoteReceiver("rx-3", "Depois", "127.0.0.1", "135790", true, EndpointSettings())))
            assertTrue("config não chegou após trocar o socket", waitUntil(5_000) { sender.sendConfig(emptyMap()); receiver.status.value.label == "Depois" })
            val seenAfter = System.currentTimeMillis()
            assertTrue("emissor não voltou a ouvir o receptor", waitUntil(5_000) { (sender.status.value["rx-3"]?.lastSeenMs ?: 0L) > seenAfter })
        } finally {
            sender.close()
            receiver.stop()
        }
    }

    @Test
    fun `sender keeps the working socket when a network rebind fails`() {
        val receiver = LanReceiverEngine(pairingCode = "135790", deviceName = "Teste JVM")
        val sender = LanStreamSender()
        try {
            receiver.start()
            sender.setRemotes(listOf(RemoteReceiver("rx-4", "Caixa", "127.0.0.1", "135790", true, EndpointSettings())))
            assertTrue(waitUntil(5_000) { sender.sendConfig(emptyMap()); receiver.status.value.label == "Caixa" })
            val failure = runCatching { sender.rebind { throw java.net.SocketException("Wi-Fi desconectado") } }.exceptionOrNull()
            assertTrue(failure is java.net.SocketException)
            val acceptedBefore = receiver.status.value.acceptedPackets
            assertTrue("socket anterior não foi preservado", waitUntil(5_000) {
                sender.sendConfig(emptyMap())
                receiver.status.value.acceptedPackets > acceptedBefore
            })
        } finally {
            sender.close()
            receiver.stop()
        }
    }

    @Test
    fun `receiver binds its local port before binding the socket to a network`() {
        var binderSawBoundSocket = false
        val receiver = LanReceiverEngine(
            pairingCode = "246810",
            deviceName = "Teste JVM",
            socketBinder = { socket ->
                binderSawBoundSocket = socket.isBound && socket.localPort == LanWire.RECEIVER_PORT
            }
        )
        try {
            receiver.start()
            assertTrue(receiver.status.value.listening)
            assertTrue("Network.bindSocket foi chamado antes da porta local existir", binderSawBoundSocket)
        } finally {
            receiver.stop()
        }
    }

    @Test
    fun `receiver reports a network binding failure instead of pretending to listen`() {
        val receiver = LanReceiverEngine(
            pairingCode = "246810",
            deviceName = "Teste JVM",
            socketBinder = { throw java.net.SocketException("rede indisponível") }
        )
        try {
            receiver.start()
            assertFalse(receiver.status.value.listening)
            assertTrue(receiver.status.value.error?.contains("rede indisponível") == true)
        } finally {
            receiver.stop()
        }
    }

    @Test
    fun `wrong pairing code is rejected`() {
        val receiver = LanReceiverEngine(pairingCode = "111111", deviceName = "Teste JVM")
        val sender = LanStreamSender()
        try {
            receiver.start()
            sender.setRemotes(listOf(RemoteReceiver("rx-2", "Intrusa", "127.0.0.1", "999999", true, EndpointSettings(volumePercent = 5))))
            repeat(5) {
                sender.sendConfig(emptyMap())
                Thread.sleep(50)
            }
            waitUntil(1_500) { receiver.status.value.rejectedPackets >= 5 }
            assertTrue(receiver.status.value.rejectedPackets >= 1)
            assertFalse(receiver.status.value.label == "Intrusa")
            assertEquals(0L, receiver.status.value.acceptedPackets)
        } finally {
            sender.close()
            receiver.stop()
        }
    }
}
