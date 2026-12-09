package br.com.smellsliketech.audiohub

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import br.com.smellsliketech.audiohub.audio.lan.ChannelMode
import br.com.smellsliketech.audiohub.audio.lan.EndpointSettings
import br.com.smellsliketech.audiohub.audio.lan.LanReceiverEngine
import br.com.smellsliketech.audiohub.audio.lan.LanStreamSender
import br.com.smellsliketech.audiohub.audio.lan.RemoteReceiver
import br.com.smellsliketech.audiohub.audio.lan.lanSocketBinder
import br.com.smellsliketech.audiohub.audio.lan.localIpv4Address
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LanAndroidLoopbackTest {
    @Test
    fun realAndroidNetworkBindingConnectsAndAppliesIndependentSettings() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val host = localIpv4Address(context)
        assertNotNull("O emulador precisa de uma rede Wi-Fi/cabo ativa", host)
        val receiver = LanReceiverEngine("246810", "Android real", lanSocketBinder(context))
        val sender = LanStreamSender()
        try {
            receiver.start()
            assertTrue(receiver.status.value.error ?: "Receiver ouvindo", receiver.status.value.listening)
            sender.rebind(lanSocketBinder(context))
            val expected = EndpointSettings(volumePercent = 37, bassDb = 5.5f, midDb = -2f, channelMode = ChannelMode.RIGHT, delayMs = 90)
            sender.setRemotes(listOf(RemoteReceiver("rx-android", "Caixa Android", host!!, "246810", true, expected)))
            assertTrue("Receiver não recebeu configuração pelo socket Android", waitUntil {
                sender.sendConfig(emptyMap())
                receiver.status.value.label == "Caixa Android"
            })
            assertEquals(expected, receiver.status.value.settings)
            assertTrue("Relógio não sincronizou pelo socket Android", waitUntil { receiver.status.value.clockSynced })
            assertTrue("Hub não confirmou o Receiver", waitUntil {
                sender.status.value["rx-android"]?.isOnline(System.currentTimeMillis()) == true
            })

            sender.rebind(lanSocketBinder(context))
            val acceptedBefore = receiver.status.value.acceptedPackets
            assertTrue("Reconexão não reabriu a comunicação", waitUntil {
                sender.sendConfig(emptyMap())
                receiver.status.value.acceptedPackets > acceptedBefore
            })
        } finally {
            sender.close()
            receiver.stop()
        }
    }

    private fun waitUntil(condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + 6_000
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(50)
        }
        return condition()
    }
}
