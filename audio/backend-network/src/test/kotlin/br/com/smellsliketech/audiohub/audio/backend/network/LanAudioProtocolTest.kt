package br.com.smellsliketech.audiohub.audio.backend.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class LanAudioProtocolTest {

    @Test
    fun `AES-256-GCM session cipher authenticates payload and blocks replay or tampering`() {
        val tx = LanSessionCipher(pairingCode = "849201", sessionId = "sess-poco-01")
        val rx = LanSessionCipher(pairingCode = "849201", sessionId = "sess-poco-01")
        val wrongKeyRx = LanSessionCipher(pairingCode = "000000", sessionId = "sess-poco-01")

        val pcm = byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8)
        val packet = tx.sealFrame(sequenceNumber = 42L, playoutDeadlineUs = 500_000L, pcmPayload = pcm)

        // Wrong pairing code must fail authentication
        assertNull(wrongKeyRx.openFrameAndCheckReplay(packet))

        // Valid receiver opens once
        val opened = rx.openFrameAndCheckReplay(packet)
        assertNotNull(opened)
        assertEquals(42L, opened!!.sequenceNumber)
        assertEquals(500_000L, opened.playoutDeadlineUs)
        assertArrayEquals(pcm, opened.pcmPayload)

        // Exact replay must be rejected
        assertNull(rx.openFrameAndCheckReplay(packet))

        // Tampered ciphertext must be rejected
        val packetNext = tx.sealFrame(43L, 520_000L, pcm)
        packetNext[packetNext.lastIndex] = (packetNext.last().toInt() xor 0xFF).toByte()
        assertNull(rx.openFrameAndCheckReplay(packetNext))
    }

    @Test
    fun `NTP 4-timestamp calculation and LAN scope check work accurately`() {
        // Client sends at 1000, server receives at 1550 (+500 offset, 50 transit), sends at 1600, client gets at 1100
        val sample = NtpClockSample.compute(t1Us = 1000L, t2Us = 1550L, t3Us = 1600L, t4Us = 1100L)
        assertEquals(50L, sample.rttUs)
        assertEquals(525L, sample.clockOffsetUs)

        assertTrue(LanScopeValidator.isAllowedLanAddress(InetAddress.getByName("192.168.1.45")))
        assertTrue(LanScopeValidator.isAllowedLanAddress(InetAddress.getByName("127.0.0.1")))
        assertFalse(LanScopeValidator.isAllowedLanAddress(InetAddress.getByName("8.8.8.8")))
    }
}
