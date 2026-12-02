package br.com.smellsliketech.audiohub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AudioHubUpdatesTest {
    private val hash = "a".repeat(64)

    private fun manifest(version: String, code: Int, sha256: String = hash) =
        """{"version":"$version","versionCode":$code,"sha256":"$sha256","name":"portal.apk"}"""

    @Test
    fun `higher Android build is offered even across beta tags`() {
        assertEquals(
            AppUpdateStatus.Available("0.4.0-beta.10"),
            AudioHubUpdates.evaluate(manifest("v0.4.0-beta.10", 16), 15)
        )
    }

    @Test
    fun `equal and older builds are not offered`() {
        val payload = manifest("v0.4.0-beta.1", 6)
        assertEquals(AppUpdateStatus.Current, AudioHubUpdates.evaluate(payload, 6))
        assertEquals(AppUpdateStatus.Current, AudioHubUpdates.evaluate(payload, 7))
    }

    @Test
    fun `malformed metadata cannot result in an update prompt`() {
        assertThrows(IllegalArgumentException::class.java) {
            AudioHubUpdates.evaluate(manifest("v0.4.0", 7, ""), 6)
        }
    }
}
