package br.com.smellsliketech.audiohub.audio.backend.fanout

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IsolationProbeObservationTest {

    @Test
    fun `detects when OS collapses two preferred AudioTracks onto a single output sink`() {
        val converged = IsolationProbeObservation(
            requestedDeviceIds = listOf(10, 11),
            effectiveRoutedDeviceIds = listOf(10, 10)
        )
        assertFalse(converged.hasDistinctNonConvergingRoutes)

        val isolated = IsolationProbeObservation(
            requestedDeviceIds = listOf(10, 11),
            effectiveRoutedDeviceIds = listOf(10, 11)
        )
        assertTrue(isolated.hasDistinctNonConvergingRoutes)
    }
}
