package br.com.smellsliketech.audiohub.audio.engine

import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.OperationalPhase
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OperationalStateMachineTest {

    @Test
    fun `stale generation tokens are rejected and emergency stop resets cleanly`() = runTest {
        val sm = OperationalStateMachine()
        val initialGen = sm.state.value.generationToken

        val genPlaying = sm.transition(
            targetPhase = OperationalPhase.PLAYING,
            detailPt = "Tocando grupo Sala",
            backend = BackendKind.OEM_SHARED,
            expectedGeneration = initialGen
        )
        assertTrue(genPlaying != null && genPlaying > initialGen)

        // Callback arriving late with stale initialGen must be ignored
        val staleAttempt = sm.transition(
            targetPhase = OperationalPhase.ERROR,
            detailPt = "Callback atrasado",
            expectedGeneration = initialGen
        )
        assertNull(staleAttempt)
        assertEquals(OperationalPhase.PLAYING, sm.state.value.phase)

        // Bounded backoff check
        assertEquals(500L, sm.computeReconnectBackoffMs(1))
        assertEquals(1000L, sm.computeReconnectBackoffMs(2))
        assertEquals(8000L, sm.computeReconnectBackoffMs(99))

        sm.emergencyStopAndReset("Parada de emergencia acionada")
        assertEquals(OperationalPhase.IDLE, sm.state.value.phase)
    }

    @Test
    fun `safe chirp fallback stays strictly below safety dBFS ceiling`() {
        val chirp = RustDspNative.generateSafeLogChirp(
            sampleRate = 48_000,
            durationMs = 80f,
            fStartHz = 500f,
            fEndHz = 6_000f,
            gainDbfs = -24f
        )
        assertEquals(3840, chirp.size)
        val peak = chirp.maxOf { kotlin.math.abs(it) }
        assertTrue("Expected -24 dBFS (~0.063), got $peak", peak in 0.04f..0.08f)
    }
}
