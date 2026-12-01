package br.com.smellsliketech.audiohub.core.model

import kotlinx.serialization.Serializable

@JvmInline
@Serializable
value class EndpointId(val value: String)

@Serializable
enum class TransportKind {
    BLUETOOTH_A2DP,
    BLUETOOTH_LE_AUDIO,
    AURACAST_BROADCAST,
    WIFI_LAN_RECEIVER,
    WIRED_OR_BUILTIN,
    VIRTUAL_FIXTURE
}

@Serializable
enum class BackendKind(val displayNamePt: String, val supportsIndividualControlWhenVerified: Boolean) {
    OEM_SHARED("Compartilhamento Nativo (OEM)", false),
    APP_SINGLE("Saída Única (Player SLT)", false),
    APP_FANOUT("Fan-out Multipista Isolado (SLT)", true),
    LE_SHARED("LE Audio / Auracast", false),
    WIFI_RECEIVER("Receptores Wi-Fi LAN (SLT Receiver)", true),
    HYBRID("Modo Híbrido (Bluetooth + LAN)", true),
    LAB_SHIZUKU("Laboratório Shizuku (Isolado)", false)
}

@Serializable
enum class SpeakerRoleModel(val labelPt: String, val rustOrdinal: Int) {
    STEREO_MIRROR("Estéreo Completo (Festa)", 0),
    LEFT("Esquerda (L)", 1),
    RIGHT("Direita (R)", 2),
    CENTER("Centro (C)", 3),
    MONO("Mono Soma (L+R)/2", 4),
    SUBWOOFER_LFE("Subwoofer (Low-Pass)", 5),
    SURROUND_LEFT("Surround L (Upmix rotulado)", 6),
    SURROUND_RIGHT("Surround R (Upmix rotulado)", 7)
}

@Serializable
enum class ChannelPresetKind(val titlePt: String, val requiresGateG2: Boolean, val minSpeakers: Int) {
    PARTY_MIRROR("Festa / Espelhado", false, 1),
    SEPARATED_STEREO("Estéreo Separado (L / R)", true, 2),
    THREE_CHANNEL_LCR("3.0 (L / Centro / R)", true, 3),
    QUAD_2L_2R("4 Caixas (2×L + 2×R)", true, 4),
    FIVE_2L_C_2R("5 Caixas (2×L + C + 2×R)", true, 5),
    STEREO_2_1("2.1 com Crossover (80–120 Hz)", true, 3),
    FREE_LAYOUT("Layout Livre 2D", true, 2)
}

@Serializable
data class ChannelMatrixModel(
    val lToOutL: Float = 1.0f,
    val rToOutL: Float = 0.0f,
    val lToOutR: Float = 0.0f,
    val rToOutR: Float = 1.0f,
    val gainDb: Float = 0.0f,
    val crossoverHz: Float = 95.0f,
    val crossoverModeOrdinal: Int = 0 // 0=Bypass, 1=MainHighPass, 2=SubLowPass
)

@Serializable
enum class EqPresetKind(
    val labelPt: String,
    val bassDb: Float,
    val midDb: Float,
    val trebleDb: Float
) {
    FLAT("Flat (Neutro)", 0.0f, 0.0f, 0.0f),
    BASS_PUNCH("+Graves (Punch)", 5.5f, 0.0f, 1.0f),
    VOCAL_GUITAR_MID("+Médios (Voz/Guitarra)", -1.0f, 4.5f, 1.5f),
    TREBLE_DETAIL("+Agudos (Brilho)", 0.5f, 0.5f, 5.5f),
    LIVE_STAGE_V("Palco Vivo (V-Shape)", 4.5f, -1.5f, 4.0f)
}

@Serializable
enum class SoundCheckMixKind(val labelPt: String, val rustOrdinal: Int) {
    FULL_BAND("Banda Completa (Baixo + Bateria + Guitarra Estéreo)", 0),
    DRUMS_AND_BASS("Só Bateria & Baixo (Graves e Sincronia)", 1),
    STEREO_GUITARS("Só Guitarras Estéreo (Médios / Agudos L-R)", 2),
    LEFT_RIGHT_VERIFY("Verificação L / R Alternada", 3)
}

@Serializable
data class BackgroundHubStatus(
    val isRunningInBackground: Boolean = false,
    val externalAppsModeEnabled: Boolean = false,
    val bypassExternalEffects: Boolean = false,
    val connectedBluetoothCount: Int = 0,
    val activeOutputRouteCount: Int = 0,
    val activeExternalPlayersCount: Int = 0,
    val attachedEffectSessionsCount: Int = 0,
    val attachedPackages: List<String> = emptyList(),
    val statusSummaryPt: String = "Central em 2º plano desativada."
)

object SpeakerNameSanitizer {
    private val hyperOsVolumePrefixes = listOf(
        "dontapplycevolume",
        "dontapplyabsvolume",
        "dontapplyabs"
    )

    fun clean(rawName: String?): String {
        if (rawName.isNullOrBlank()) return ""
        var result = rawName.trim()
        for (prefix in hyperOsVolumePrefixes) {
            if (result.startsWith(prefix, ignoreCase = true)) {
                result = result.substring(prefix.length).trim()
            }
        }
        return result
    }

    fun canonicalKey(rawName: String?): String = clean(rawName).lowercase()
}

@Serializable
data class SpeakerDevice(
    val id: EndpointId,
    val aliasName: String,
    val transport: TransportKind,
    val redactedAddress: String,
    val isBonded: Boolean,
    val isConnected: Boolean,
    val isActiveOutputRoute: Boolean,
    val androidAudioDeviceId: Int? = null,
    val reportedCodec: String = "Desconhecido",
    val connectionStatusLabelPt: String = when {
        isActiveOutputRoute -> "Conectada · Rota Ativa"
        isConnected -> "Conectada no Bluetooth (Standby — ative Saída Dupla)"
        else -> "Salva (Desconectada)"
    }
)

@Serializable
data class GroupMemberConfig(
    val endpointId: EndpointId,
    val displayName: String,
    val orderIndex: Int,
    val role: SpeakerRoleModel = SpeakerRoleModel.STEREO_MIRROR,
    val posXNormalized: Float = 0.5f,
    val posYNormalized: Float = 0.3f,
    val trimGainDb: Float = 0.0f,
    val manualDelayTrimUs: Long = 0L,
    val muted: Boolean = false,
    val eqBassDb: Float = 0.0f,
    val eqMidDb: Float = 0.0f,
    val eqTrebleDb: Float = 0.0f
)

@Serializable
data class SpeakerGroup(
    val groupId: String,
    val name: String,
    val preferredBackend: BackendKind,
    val members: List<GroupMemberConfig>,
    val channelPreset: ChannelPresetKind = ChannelPresetKind.PARTY_MIRROR,
    val activeSyncProfileId: String? = null,
    val createdAtEpochMs: Long = 0L
)

@Serializable
data class RouteStatus(
    val endpointId: EndpointId,
    val label: String,
    val transport: TransportKind,
    val reportedByOs: Boolean,
    val confirmedAudibleByUserOrProbe: Boolean,
    val androidDeviceType: Int = 0
)

@Serializable
sealed interface SourceSpec {
    @Serializable
    data class LocalSafUri(val uriString: String, val displayTitle: String) : SourceSpec

    @Serializable
    data class ProceduralTestTone(
        val kind: TestSignalKind,
        val durationMs: Int = 8_000,
        val gainDbfs: Float = -18.0f
    ) : SourceSpec

    @Serializable
    data class SystemNativeExternalApp(val hintPackageName: String? = null) : SourceSpec

    @Serializable
    data class AuthorizedPlaybackCapture(val projectionConsentGranted: Boolean) : SourceSpec
}

@Serializable
enum class TestSignalKind(val labelPt: String) {
    SAFE_CHIRP_500_6000("Chirp Seguro 500–6000 Hz (-24 dBFS)"),
    PROCEDURAL_STEREO_DEMO("Amostra Musical Sintética Licenciada"),
    LEFT_RIGHT_ALTERNATING("Alternância Esquerda / Direita"),
    EXCLUSIVE_PROBE_A_LOW("Sinal Exclusivo Caixa A (Grave/Médio)"),
    EXCLUSIVE_PROBE_B_HIGH("Sinal Exclusivo Caixa B (Médio/Agudo)")
}

@Serializable
data class ProbeSpec(
    val signalKind: TestSignalKind = TestSignalKind.SAFE_CHIRP_500_6000,
    val durationMs: Int = 80,
    val gainDbfs: Float = -24.0f
)

/**
 * Explicit backend outcomes per §4.1 — never return a fake success when an action is unsupported.
 */
sealed interface BackendResult {
    data object Ok : BackendResult
    data class Unsupported(val reasonPt: String) : BackendResult
    data class NeedsUserAction(val instructionPt: String, val settingsAction: String? = null) : BackendResult
    data class RouteChanged(val newGeneration: Long, val detailPt: String) : BackendResult
    data class PermissionDenied(val missingPermissions: List<String>) : BackendResult
    data class DeviceLost(val endpointId: EndpointId, val detailPt: String) : BackendResult
    data class Error(val messagePt: String, val recoverable: Boolean = true) : BackendResult
}

/**
 * Conservative backend selection policy (§2.1):
 * - Prefer OEM_SHARED for simple shared playback;
 * - Prefer APP_FANOUT only if independent PCM control was verified (G2);
 * - LE_SHARED when explicitly verified/reported with LE endpoints;
 * - WIFI_RECEIVER when all members are LAN receivers;
 * - APP_SINGLE explicit fallback;
 * - Never switch silently behind the user's back.
 */
object BackendSelectionPolicy {
    fun recommendBackend(
        members: List<SpeakerDevice>,
        capabilities: CapabilitySnapshot,
        needsIndividualDsp: Boolean
    ): BackendKind {
        if (members.isEmpty()) return BackendKind.APP_SINGLE
        if (members.all { it.transport == TransportKind.WIFI_LAN_RECEIVER }) {
            return BackendKind.WIFI_RECEIVER
        }
        val hasWifi = members.any { it.transport == TransportKind.WIFI_LAN_RECEIVER }
        val hasBt = members.any {
            it.transport == TransportKind.BLUETOOTH_A2DP || it.transport == TransportKind.BLUETOOTH_LE_AUDIO
        }
        if (hasWifi && hasBt && capabilities.isGateG2Passed) {
            return BackendKind.HYBRID
        }
        if (needsIndividualDsp && capabilities.isGateG2Passed) {
            return BackendKind.APP_FANOUT
        }
        if (members.size >= 2 && members.all {
                it.transport == TransportKind.BLUETOOTH_LE_AUDIO || it.transport == TransportKind.AURACAST_BROADCAST
            } && capabilities.stateOf(CapabilityKey.LE_UNICAST).isAvailableToTry
        ) {
            return BackendKind.LE_SHARED
        }
        if (members.size >= 2) {
            return BackendKind.OEM_SHARED
        }
        return BackendKind.APP_SINGLE
    }
}
