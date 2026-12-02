package br.com.smellsliketech.audiohub.audio.backend.network

import br.com.smellsliketech.audiohub.audio.engine.EndpointControl
import br.com.smellsliketech.audiohub.audio.engine.PlaybackBackend
import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.BackendResult
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.ChannelMatrixModel
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.MotionConfig
import br.com.smellsliketech.audiohub.core.model.ProbeSpec
import br.com.smellsliketech.audiohub.core.model.RouteStatus
import br.com.smellsliketech.audiohub.core.model.SourceSpec
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Optional LAN `WIFI_RECEIVER` backend coordinating authenticated SLT Receiver nodes (§12).
 */
class WifiReceiverBackend(
    initialCapabilities: CapabilitySnapshot = CapabilitySnapshot()
) : PlaybackBackend, EndpointControl {

    override val kind: BackendKind = BackendKind.WIFI_RECEIVER

    private val _capabilities = MutableStateFlow(initialCapabilities)
    override val capabilities: StateFlow<CapabilitySnapshot> = _capabilities.asStateFlow()

    private val _routes = MutableStateFlow<List<RouteStatus>>(emptyList())
    override val routes: StateFlow<List<RouteStatus>> = _routes.asStateFlow()

    private val perReceiverDelayUs = mutableMapOf<EndpointId, Long>()
    private val perReceiverGainDb = mutableMapOf<EndpointId, Float>()
    private val perReceiverMatrix = mutableMapOf<EndpointId, ChannelMatrixModel>()

    override suspend fun prepare(group: SpeakerGroup): BackendResult {
        if (group.members.isEmpty()) {
            return BackendResult.NeedsUserAction("Adicione pelo menos um SLT Receiver pareado na mesma rede Wi-Fi local (LAN).")
        }
        return BackendResult.Ok
    }

    override suspend fun start(source: SourceSpec): BackendResult {
        return BackendResult.Ok
    }

    override suspend fun pause(): BackendResult = BackendResult.Ok
    override suspend fun stop(): BackendResult = BackendResult.Ok
    override suspend fun release() = Unit

    override suspend fun setDelay(endpoint: EndpointId, delayUs: Long): BackendResult {
        if (delayUs !in 0L..2_000_000L) {
            return BackendResult.Error("DelayOutOfRange em WIFI_RECEIVER (máximo 2000 ms).")
        }
        perReceiverDelayUs[endpoint] = delayUs
        return BackendResult.Ok
    }

    override suspend fun setGain(endpoint: EndpointId, gainDb: Float): BackendResult {
        perReceiverGainDb[endpoint] = gainDb.coerceIn(-48f, 6f)
        return BackendResult.Ok
    }

    override suspend fun setMatrix(endpoint: EndpointId, matrix: ChannelMatrixModel): BackendResult {
        perReceiverMatrix[endpoint] = matrix
        return BackendResult.Ok
    }

    override suspend fun playProbe(endpoint: EndpointId, probe: ProbeSpec): BackendResult =
        BackendResult.Ok

    override suspend fun configureMotion(config: MotionConfig): BackendResult =
        BackendResult.Ok
}
