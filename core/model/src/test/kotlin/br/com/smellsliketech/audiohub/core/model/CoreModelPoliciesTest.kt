package br.com.smellsliketech.audiohub.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreModelPoliciesTest {

    @Test
    fun `capability gates separate G1 shared playback from G2 endpoint isolation`() {
        var snapshot = CapabilitySnapshot()
        assertFalse(snapshot.isGateG1Passed)
        assertFalse(snapshot.isGateG2Passed)

        snapshot = snapshot
            .withUpdated(CapabilityKey.SHARED_PLAYBACK, CapabilityState.VERIFIED, "Bench T1", 1000L)
            .withUpdated(CapabilityKey.MAX_VERIFIED_SHARED_OUTPUTS, CapabilityState.VERIFIED, "Bench T1", 1000L, numericLimit = 2)

        assertTrue("G1 must pass when 2 shared outputs are verified", snapshot.isGateG1Passed)
        assertFalse("G1 alone must never unlock G2", snapshot.isGateG2Passed)
        assertFalse(snapshot.canApplyPerEndpointDelay)
        assertFalse(snapshot.canAssignPerEndpointChannels)

        snapshot = snapshot
            .withUpdated(CapabilityKey.SELECT_ONE_OUTPUT, CapabilityState.VERIFIED, "Bench T5", 2000L)
            .withUpdated(CapabilityKey.INDEPENDENT_PCM, CapabilityState.VERIFIED, "Bench T6", 2000L)
            .withUpdated(CapabilityKey.MAX_VERIFIED_INDEPENDENT_OUTPUTS, CapabilityState.VERIFIED, "Bench T6", 2000L, numericLimit = 2)
            .withUpdated(CapabilityKey.PER_ENDPOINT_DELAY, CapabilityState.VERIFIED, "Bench T7", 2000L)
            .withUpdated(CapabilityKey.PER_ENDPOINT_CHANNEL, CapabilityState.VERIFIED, "Bench T6", 2000L)

        assertTrue(snapshot.isGateG2Passed)
        assertTrue(snapshot.canApplyPerEndpointDelay)
        assertTrue(snapshot.canAssignPerEndpointChannels)
    }

    @Test
    fun `conservative backend selection prefers OEM_SHARED until G2 is verified`() {
        val spkA = SpeakerDevice(EndpointId("bt-1"), "JBL", TransportKind.BLUETOOTH_A2DP, "XX:XX:XX:XX:AA:01", true, true, true)
        val spkB = SpeakerDevice(EndpointId("bt-2"), "Sony", TransportKind.BLUETOOTH_A2DP, "XX:XX:XX:XX:BB:02", true, true, true)

        val unverifiedSnap = CapabilitySnapshot()
        assertEquals(
            BackendKind.OEM_SHARED,
            BackendSelectionPolicy.recommendBackend(listOf(spkA, spkB), unverifiedSnap, needsIndividualDsp = true)
        )

        val verifiedG2Snap = unverifiedSnap
            .withUpdated(CapabilityKey.SELECT_ONE_OUTPUT, CapabilityState.VERIFIED, "T5", 1L)
            .withUpdated(CapabilityKey.INDEPENDENT_PCM, CapabilityState.VERIFIED, "T6", 1L)
            .withUpdated(CapabilityKey.MAX_VERIFIED_INDEPENDENT_OUTPUTS, CapabilityState.VERIFIED, "T6", 1L, 2)

        assertEquals(
            BackendKind.APP_FANOUT,
            BackendSelectionPolicy.recommendBackend(listOf(spkA, spkB), verifiedG2Snap, needsIndividualDsp = true)
        )
    }

    @Test
    fun `sync profile refuses automatic application when route generation or backend changes`() {
        val profile = SyncProfileModel(
            profileId = "prof-1",
            environmentName = "Sala",
            groupId = "grp-1",
            backendKind = BackendKind.APP_FANOUT,
            sampleRateHz = 48_000,
            microphoneTypeLabel = "TYPE_BUILTIN_MIC",
            routeGenerationAtCapture = 10L,
            status = SyncProfileStatus.SYNC_VERIFIED,
            endpoints = listOf(
                EndpointCalibrationRecord(EndpointId("a"), "A", 125_000, 300, 1200, 0.9f, 12, 0, 85_000),
                EndpointCalibrationRecord(EndpointId("b"), "B", 210_000, 400, 1400, 0.9f, 12, 0, 0)
            ),
            createdAtEpochMs = 5000L
        )

        assertTrue(
            profile.canAutoApplyTo(
                currentGroupId = "grp-1",
                currentBackend = BackendKind.APP_FANOUT,
                currentMemberIds = listOf(EndpointId("a"), EndpointId("b")),
                currentRouteGeneration = 10L
            )
        )
        assertFalse(
            "Changed route generation must mark auto-apply ineligible (STALE)",
            profile.canAutoApplyTo(
                currentGroupId = "grp-1",
                currentBackend = BackendKind.APP_FANOUT,
                currentMemberIds = listOf(EndpointId("a"), EndpointId("b")),
                currentRouteGeneration = 11L
            )
        )
        assertFalse(
            "OEM_SHARED must never auto-apply per-endpoint delays",
            profile.copy(backendKind = BackendKind.OEM_SHARED).canAutoApplyTo(
                currentGroupId = "grp-1",
                currentBackend = BackendKind.OEM_SHARED,
                currentMemberIds = listOf(EndpointId("a"), EndpointId("b")),
                currentRouteGeneration = 10L
            )
        )
    }

    @Test
    fun `redaction policy masks MAC addresses and build fingerprints by default`() {
        assertEquals("XX:XX:XX:XX:9E:F1", RedactionPolicy.redactMacAddress("a4:c1:38:12:9e:f1"))
        assertEquals(
            "Dispositivo XX:XX:XX:XX:00:FF conectado",
            RedactionPolicy.redactFreeText("Dispositivo 11:22:33:44:00:ff conectado")
        )
        assertEquals(
            "POCO/duchamp_global/<redacted-build>",
            RedactionPolicy.redactFingerprint("POCO/duchamp_global/duchamp:15/AP3A.240905/OS2.0:user/release-keys")
        )
    }

    @Test
    fun `speaker eq presets and per-speaker mute defaults stay within safe bounds`() {
        val member = GroupMemberConfig(EndpointId("spk-1"), "SP600", 0)
        assertFalse(member.muted)
        assertEquals(0.0f, member.eqBassDb, 1e-4f)
        assertEquals(0.0f, member.eqMidDb, 1e-4f)
        assertEquals(0.0f, member.eqTrebleDb, 1e-4f)

        for (preset in EqPresetKind.entries) {
            assertTrue(preset.bassDb in -12f..12f)
            assertTrue(preset.midDb in -12f..12f)
            assertTrue(preset.trebleDb in -12f..12f)
        }
        assertEquals(4, SoundCheckMixKind.entries.size)
    }

    @Test
    fun `speaker name sanitizer strips HyperOS dontapplycevolume prefix for clean display and matching`() {
        assertEquals("AG-04", SpeakerNameSanitizer.clean("dontapplycevolumeAG-04"))
        assertEquals("AG-04", SpeakerNameSanitizer.clean("DONTAPPLYCEVOLUME AG-04 "))
        assertEquals("SP600", SpeakerNameSanitizer.clean("SP600"))
        assertEquals(
            SpeakerNameSanitizer.canonicalKey("dontapplycevolumeAG-04"),
            SpeakerNameSanitizer.canonicalKey("AG-04")
        )
    }
}
