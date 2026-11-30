package br.com.smellsliketech.audiohub.audio.backend.le

import android.provider.Settings
import br.com.smellsliketech.audiohub.audio.engine.EndpointControl
import br.com.smellsliketech.audiohub.audio.engine.PlaybackBackend
import br.com.smellsliketech.audiohub.core.model.BackendKind
import br.com.smellsliketech.audiohub.core.model.BackendResult
import br.com.smellsliketech.audiohub.core.model.CapabilityKey
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.ChannelMatrixModel
import br.com.smellsliketech.audiohub.core.model.EndpointId
import br.com.smellsliketech.audiohub.core.model.MotionConfig
import br.com.smellsliketech.audiohub.core.model.ProbeSpec
import br.com.smellsliketech.audiohub.core.model.RouteStatus
import br.com.smellsliketech.audiohub.core.model.SourceSpec
import br.com.smellsliketech.audiohub.core.model.SpeakerGroup
import br.com.smellsliketech.audiohub.core.platform.PlatformAudioInspector
import kotlinx.coroutines.flow.StateFlow

/**
 * Public LE Audio / Auracast integration (`LE_SHARED`, §2, §2.1, AH-014).
 * - Never pretends a Bluetooth Classic A2DP speaker is an LE Audio / Auracast receiver.
 * - Never uses hidden reflection; relies strictly on Android 13+/14+ public capabilities and system broadcast settings.
 */
class LeSharedBackend(
    private val inspector: PlatformAudioInspector,
    private val delegateSystemPlayback: PlaybackBackend
) : PlaybackBackend, EndpointControl {

    override val kind: BackendKind = BackendKind.LE_SHARED
    override val capabilities: StateFlow<CapabilitySnapshot> = inspector.capabilities
    override val routes: StateFlow<List<RouteStatus>> = inspector.reportedOutputRoutes

    override suspend fun prepare(group: SpeakerGroup): BackendResult {
        inspector.refreshSnapshot("LeSharedBackend.prepare")
        val snap = capabilities.value
        val leSupported = snap.stateOf(CapabilityKey.LE_UNICAST).isAvailableToTry ||
            snap.stateOf(CapabilityKey.BROADCAST_SOURCE).isAvailableToTry

        if (!leSupported) {
            return BackendResult.Unsupported(
                "LE Audio / Auracast não reportado como disponível nesta ROM ou hardware."
            )
        }

        val activeLeRoutes = routes.value.filter {
            it.transport == br.com.smellsliketech.audiohub.core.model.TransportKind.BLUETOOTH_LE_AUDIO ||
                it.transport == br.com.smellsliketech.audiohub.core.model.TransportKind.AURACAST_BROADCAST
        }
        if (activeLeRoutes.isEmpty()) {
            return BackendResult.NeedsUserAction(
                instructionPt = "Conecte receptores compatíveis com LE Audio ou inicie transmissão Auracast nas configurações Bluetooth do aparelho. Caixas A2DP clássicas não recebem Auracast.",
                settingsAction = Settings.ACTION_BLUETOOTH_SETTINGS
            )
        }
        return delegateSystemPlayback.prepare(group)
    }

    override suspend fun start(source: SourceSpec): BackendResult = delegateSystemPlayback.start(source)
    override suspend fun pause(): BackendResult = delegateSystemPlayback.pause()
    override suspend fun stop(): BackendResult = delegateSystemPlayback.stop()
    override suspend fun release() = delegateSystemPlayback.release()

    override suspend fun setDelay(endpoint: EndpointId, delayUs: Long): BackendResult =
        BackendResult.Unsupported(
            "Em LE Audio / Auracast, a coordenação temporal de apresentação pertence ao perfil Bluetooth/firmware e não expõe delay arbitrário por receptor ao APK."
        )

    override suspend fun setGain(endpoint: EndpointId, gainDb: Float): BackendResult =
        BackendResult.Unsupported("Ganho individual por receptor Auracast não é exposto à camada de mídia pública.")

    override suspend fun setMatrix(endpoint: EndpointId, matrix: ChannelMatrixModel): BackendResult =
        BackendResult.Unsupported("Um broadcast Auracast transmite programação comum; atribuição individual por APK requer APP_FANOUT ou WIFI_RECEIVER.")

    override suspend fun playProbe(endpoint: EndpointId, probe: ProbeSpec): BackendResult =
        BackendResult.Unsupported("Sonda individual indisponível em broadcast LE compartilhado.")

    override suspend fun configureMotion(config: MotionConfig): BackendResult =
        BackendResult.Unsupported("Motion Surround físico por receptor indisponível em broadcast LE único.")
}
