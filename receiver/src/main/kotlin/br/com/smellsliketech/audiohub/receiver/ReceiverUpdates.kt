package br.com.smellsliketech.audiohub.receiver

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URI

sealed interface ReceiverUpdateStatus {
    data object Checking : ReceiverUpdateStatus
    data object Current : ReceiverUpdateStatus
    data object Unavailable : ReceiverUpdateStatus
    data class Available(val version: String) : ReceiverUpdateStatus
}

object ReceiverUpdates {
    const val PORTAL_PAGE = "https://softwares.smellsliketech.com.br/apps/slt-audio-hub/"
    const val DOWNLOAD_URL = "https://softwares.smellsliketech.com.br/download/slt-audio-hub-receiver"
    private const val METADATA_URL = "https://softwares.smellsliketech.com.br/api/releases/slt-audio-hub-receiver"

    suspend fun check(installedVersionCode: Int): ReceiverUpdateStatus = withContext(Dispatchers.IO) {
        val connection = URI.create(METADATA_URL).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 8_000
            connection.readTimeout = 8_000
            connection.setRequestProperty("Accept", "application/json")
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                ReceiverUpdateStatus.Unavailable
            } else {
                val payload = connection.inputStream.bufferedReader().use { it.readText() }
                val release = JSONObject(payload)
                val version = release.getString("version")
                val code = release.getInt("versionCode")
                val hash = release.getString("sha256")
                require(version.matches(Regex("v[0-9]+[.][0-9]+[.][0-9]+(?:-beta[.][0-9]+)?")))
                require(hash.matches(Regex("[a-f0-9]{64}")))
                if (code > installedVersionCode) {
                    ReceiverUpdateStatus.Available(version.removePrefix("v"))
                } else {
                    ReceiverUpdateStatus.Current
                }
            }
        } catch (_: Exception) {
            ReceiverUpdateStatus.Unavailable
        } finally {
            connection.disconnect()
        }
    }
}
