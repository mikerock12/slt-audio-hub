package br.com.smellsliketech.audiohub

import br.com.smellsliketech.audiohub.audio.lan.LanWire
import br.com.smellsliketech.audiohub.multi.CaptureAudioTimeline
import org.junit.Assert.assertEquals
import org.junit.Test

class MultiSpeakerCaptureTimelineTest {
    @Test
    fun `captured pcm keeps one continuous clock across packet boundaries`() {
        val timeline = CaptureAudioTimeline(streamId = 7, sampleRate = 48_000, startUs = 10_000_000L)
        val first = timeline.next(ShortArray(LanWire.FRAMES_PER_PACKET * 3))
        val second = timeline.next(ShortArray(LanWire.FRAMES_PER_PACKET * 2))

        assertEquals(2, first.size)
        assertEquals(1, second.size)
        assertEquals(0L, first[0].first.startFrame)
        assertEquals(240L, first[1].first.startFrame)
        assertEquals(360L, second[0].first.startFrame)
        assertEquals(10_000_000L, first[0].second)
        assertEquals(10_005_000L, first[1].second)
        assertEquals(10_007_500L, second[0].second)
        assertEquals(7, second[0].first.streamId)
    }

    @Test
    fun `capture timeline preserves a final partial packet`() {
        val timeline = CaptureAudioTimeline(streamId = 3, sampleRate = 48_000, startUs = 1_000_000L)
        val packets = timeline.next(ShortArray(LanWire.FRAMES_PER_PACKET * 2 + 20))

        assertEquals(2, packets.size)
        assertEquals(240, packets[0].first.frames)
        assertEquals(10, packets[1].first.frames)
        assertEquals(240L, packets[1].first.startFrame)
        assertEquals(1_005_000L, packets[1].second)
    }
}
