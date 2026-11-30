package br.com.smellsliketech.audiohub.feature.calibration

import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.ProbeMeasurementSummary
import br.com.smellsliketech.audiohub.core.model.SyncProfileStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CalibrationStatsPlannerTest {

    @Test
    fun `12 valid probes reject outlier via MAD and mark MEASURED_ONLY when OEM_SHARED lacks delay control`() {
        val events = (1..12).map { idx ->
            ProbeMeasurementSummary(
                probeIndexOneBased = idx,
                latencyUs = 125_000L + (idx % 3) * 100L,
                confidence = 0.91f,
                snrDb = 24f,
                clipped = false,
                accepted = true
            )
        } + ProbeMeasurementSummary(
            probeIndexOneBased = 13,
            latencyUs = 480_000L, // Severe reflection outlier
            confidence = 0.50f,
            snrDb = 12f,
            clipped = false,
            accepted = true
        )

        val summaryA = CalibrationStatsPlanner.summarizeProbes(events)
        assertTrue(summaryA.isCompleteTwelve)
        assertEquals(12, summaryA.acceptedCount)
        assertEquals(1, summaryA.rejectedCount)

        val summaryB = summaryA.copy(medianUs = 340_000L)

        // When OEM_SHARED cannot control per-endpoint delay, status must honestly be MEASURED_ONLY
        val oemProfile = CalibrationStatsPlanner.buildProfileFromSpeakerSummaries(
            environmentName = "Varanda",
            groupId = "grp-oem",
            backendKind = BackendKind.OEM_SHARED,
            canControlIndividualDelay = false,
            sampleRateHz = 48_000,
            microphoneLabel = "TYPE_BUILTIN_MIC",
            routeGeneration = 4L,
            speakerRawSummaries = listOf(
                Triple(EndpointId("a"), "JBL", summaryA),
                Triple(EndpointId("b"), "Philips", summaryB)
            )
        )
        assertEquals(SyncProfileStatus.MEASURED_ONLY, oemProfile.status)
        assertEquals(214_900L, oemProfile.endpoints[0].recommendedDelayUs)
        assertEquals(0L, oemProfile.endpoints[1].recommendedDelayUs)

        // Fewer than 12 valid probes must produce PARTIAL, never READY_TO_APPLY
        val partialSummary = CalibrationStatsPlanner.summarizeProbes(events.take(9))
        assertFalse(partialSummary.isCompleteTwelve)
        val partialProfile = CalibrationStatsPlanner.buildProfileFromSpeakerSummaries(
            environmentName = "Sala",
            groupId = "grp-fanout",
            backendKind = BackendKind.APP_FANOUT,
            canControlIndividualDelay = true,
            sampleRateHz = 48_000,
            microphoneLabel = "TYPE_BUILTIN_MIC",
            routeGeneration = 4L,
            speakerRawSummaries = listOf(Triple(EndpointId("a"), "JBL", partialSummary))
        )
        assertEquals(SyncProfileStatus.PARTIAL, partialProfile.status)
    }
}
