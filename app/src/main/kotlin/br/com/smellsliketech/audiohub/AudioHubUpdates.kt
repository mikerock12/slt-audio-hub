package br.com.smellsliketech.audiohub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

sealed interface AppUpdateStatus {
    data object Idle : AppUpdateStatus
    data object Checking : AppUpdateStatus
    data object Current : AppUpdateStatus
    data object Unavailable : AppUpdateStatus
    data class Available(val version: String) : AppUpdateStatus
}

internal object AudioHubUpdates {
    private const val ORIGIN = "https://softwares.smellsliketech.com.br"
    const val PORTAL_PAGE = "$ORIGIN/apps/slt-audio-hub/"
    const val DOWNLOAD_URL = "$ORIGIN/download/slt-audio-hub-android"
    private const val METADATA_URL = "$ORIGIN/api/releases/slt-audio-hub-android"
    private const val MAX_METADATA_BYTES = 16_384
    private val versionPattern = Regex("v[0-9]+[.][0-9]+[.][0-9]+(?:-beta[.][0-9]+)?")
    private val hashPattern = Regex("[a-f0-9]{64}")
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun check(installedVersionCode: Int): AppUpdateStatus = withContext(Dispatchers.IO) {
        val connection = URI.create(METADATA_URL).toURL().openConnection() as HttpURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Accept", "application/json")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) throw IOException("Portal indisponível")
            val payload = ByteArray(MAX_METADATA_BYTES + 1)
            val size = connection.inputStream.use { stream ->
                var count = 0
                while (count < payload.size) {
                    val read = stream.read(payload, count, payload.size - count)
                    if (read == -1) break
                    count += read
                }
                count
            }
            if (size > MAX_METADATA_BYTES) throw IOException("Metadados excedem o limite")
            evaluate(String(payload, 0, size, Charsets.UTF_8), installedVersionCode)
        } finally {
            connection.disconnect()
        }
    }

    internal fun evaluate(payload: String, installedVersionCode: Int): AppUpdateStatus {
        val release = json.decodeFromString<PortalRelease>(payload)
        require(versionPattern.matches(release.version) && release.versionCode > 0 &&
            hashPattern.matches(release.sha256))
        return if (release.versionCode > installedVersionCode) {
            AppUpdateStatus.Available(release.version.removePrefix("v"))
        } else {
            AppUpdateStatus.Current
        }
    }

    @Serializable
    private data class PortalRelease(val version: String, val versionCode: Int, val sha256: String)
}
