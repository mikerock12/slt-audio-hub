package br.com.smellsliketech.audiohub.audio.backend.network

import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Authenticated LAN audio transport & NTP-like clock sync protocol (§11, §12, AH-016):
 * - Enforces private LAN IP scope (`isSiteLocalAddress || isLoopbackAddress`) — never exposes or targets public WAN IPs.
 * - Encrypts and authenticates every frame with `AES-256-GCM` derived from session pairing code + session salt.
 * - Rejects replay packets via sliding 64-packet sequence bitmap.
 * - Computes NTP 4-timestamp RTT & clock offset (`((t2 - t1) + (t3 - t4)) / 2`).
 * - Orders incoming audio frames in a bounded playout jitter buffer.
 */
object LanScopeValidator {
    fun isAllowedLanAddress(address: InetAddress): Boolean =
        address.isLoopbackAddress || address.isSiteLocalAddress || address.isLinkLocalAddress
}

data class NtpClockSample(
    val rttUs: Long,
    val clockOffsetUs: Long
) {
    companion object {
        /**
         * Classic 4-timestamp NTP exchange:
         * `t1`: client request tx, `t2`: server rx, `t3`: server tx, `t4`: client rx (all monotonic us).
         */
        fun compute(t1Us: Long, t2Us: Long, t3Us: Long, t4Us: Long): NtpClockSample {
            val rtt = ((t4Us - t1Us) - (t3Us - t2Us)).coerceAtLeast(0L)
            val offset = ((t2Us - t1Us) + (t3Us - t4Us)) / 2L
            return NtpClockSample(rttUs = rtt, clockOffsetUs = offset)
        }
    }
}

class LanSessionCipher(
    pairingCode: String,
    sessionId: String,
    /**
     * Prefixo do nonce GCM. Cada sentido da conversa usa um prefixo próprio
     * ([DIRECTION_SENDER_TO_RECEIVER] / [DIRECTION_RECEIVER_TO_SENDER]) para que a mesma chave
     * nunca repita um nonce quando os dois lados usam o mesmo número de sequência.
     */
    private val direction: Int = DIRECTION_LEGACY
) {
    companion object {
        const val DIRECTION_LEGACY: Int = 0x534C5432
        const val DIRECTION_SENDER_TO_RECEIVER: Int = 0x534C5433 // 'SLT3'
        const val DIRECTION_RECEIVER_TO_SENDER: Int = 0x534C5233 // 'SLR3'
    }

    private val keySpec: SecretKeySpec = run {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update("SLT-LAN-AUDIO-V2:".toByteArray(Charsets.UTF_8))
        digest.update(sessionId.toByteArray(Charsets.UTF_8))
        digest.update(":".toByteArray(Charsets.UTF_8))
        val keyBytes = digest.digest(pairingCode.trim().toByteArray(Charsets.UTF_8))
        SecretKeySpec(keyBytes, "AES")
    }

    private var highestSeqSeen: Long = -1L
    private var replayBitmap: Long = 0L

    fun sealFrame(sequenceNumber: Long, playoutDeadlineUs: Long, pcmPayload: ByteArray): ByteArray {
        require(sequenceNumber >= 0L) { "Sequence number must be non-negative" }
        val iv = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
            .putInt(direction)
            .putLong(sequenceNumber)
            .array()

        val aad = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .putLong(sequenceNumber)
            .putLong(playoutDeadlineUs)
            .array()

        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
        cipher.updateAAD(aad)
        val cipherText = cipher.doFinal(pcmPayload)

        return ByteBuffer.allocate(16 + cipherText.size).order(ByteOrder.BIG_ENDIAN)
            .putLong(sequenceNumber)
            .putLong(playoutDeadlineUs)
            .put(cipherText)
            .array()
    }

    data class OpenedFrame(
        val sequenceNumber: Long,
        val playoutDeadlineUs: Long,
        val pcmPayload: ByteArray
    )

    fun openFrameAndCheckReplay(packet: ByteArray): OpenedFrame? {
        if (packet.size < 32) return null
        val buf = ByteBuffer.wrap(packet).order(ByteOrder.BIG_ENDIAN)
        val seq = buf.long
        val deadline = buf.long
        if (seq < 0L || isReplay(seq)) return null

        val cipherBytes = ByteArray(packet.size - 16)
        buf.get(cipherBytes)

        val iv = ByteBuffer.allocate(12).order(ByteOrder.BIG_ENDIAN)
            .putInt(direction)
            .putLong(seq)
            .array()
        val aad = ByteBuffer.allocate(16).order(ByteOrder.BIG_ENDIAN)
            .putLong(seq)
            .putLong(deadline)
            .array()

        val plain = runCatching {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, keySpec, GCMParameterSpec(128, iv))
            cipher.updateAAD(aad)
            cipher.doFinal(cipherBytes)
        }.getOrNull() ?: return null

        markSeen(seq)
        return OpenedFrame(seq, deadline, plain)
    }

    private fun isReplay(seq: Long): Boolean {
        if (highestSeqSeen < 0L) return false
        if (seq > highestSeqSeen) return false
        val diff = highestSeqSeen - seq
        if (diff >= 64L) return true
        val mask = 1L shl diff.toInt()
        return (replayBitmap and mask) != 0L
    }

    private fun markSeen(seq: Long) {
        if (highestSeqSeen < 0L) {
            highestSeqSeen = seq
            replayBitmap = 1L
            return
        }
        if (seq > highestSeqSeen) {
            val shift = (seq - highestSeqSeen).coerceAtMost(64L).toInt()
            replayBitmap = if (shift >= 64) 1L else ((replayBitmap shl shift) or 1L)
            highestSeqSeen = seq
        } else {
            val diff = (highestSeqSeen - seq).toInt()
            if (diff in 0..63) {
                replayBitmap = replayBitmap or (1L shl diff)
            }
        }
    }
}

/**
 * Bounded playout jitter buffer sorting decrypted LAN audio frames by playout deadline (§12).
 */
class PlayoutJitterBuffer(private val maxFrames: Int = 64) {
    private val queue = ArrayDeque<LanSessionCipher.OpenedFrame>()

    @Synchronized
    fun push(frame: LanSessionCipher.OpenedFrame) {
        if (queue.any { it.sequenceNumber == frame.sequenceNumber }) return
        if (queue.size >= maxFrames) {
            queue.removeFirst()
        }
        queue.addLast(frame)
        val sorted = queue.sortedBy { it.sequenceNumber }
        queue.clear()
        queue.addAll(sorted)
    }

    @Synchronized
    fun popReady(nowMasterClockUs: Long): LanSessionCipher.OpenedFrame? {
        val head = queue.firstOrNull() ?: return null
        return if (head.playoutDeadlineUs <= nowMasterClockUs) {
            queue.removeFirst()
        } else {
            null
        }
    }

    @Synchronized
    fun bufferedCount(): Int = queue.size
}

