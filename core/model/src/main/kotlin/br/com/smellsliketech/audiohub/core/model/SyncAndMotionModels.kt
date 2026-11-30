package br.com.smellsliketech.audiohub.core.model

import kotlinx.serialization.Serializable

/**
 * Calibration profile states per specification §6.7.
 */
@Serializable
enum class SyncProfileStatus(val labelPt: String) {
    NOT_CALIBRATED("Não calibrado"),
    CALIBRATING("Calibrando (12 sinais)"),
    PARTIAL("Parcial (< 12 válidos)"),
    MEASURED_ONLY("Somente medido (sem delay individual no modo atual)"),
    READY_TO_APPLY("Pronto para aplicar"),
    APPLIED_UNVERIFIED("Aplicado (aguardando validação de grupo)"),
    SYNC_VERIFIED("Sincronização validada"),
    NATIVE_SYNC_OBSERVED("Sincronia nativa OEM observada"),
    STALE("Desatualizado (rota/sessão alterada)"),
    FAILED("Falhou")
}

@Serializable
data class ProbeMeasurementSummary(
    val probeIndexOneBased: Int, // 1..12 (plus up to 6 retries)
    val latencyUs: Long,
    val confidence: Float,
    val snrDb: Float,
    val clipped: Boolean,
    val accepted: Boolean,
    val rejectionReason: String? = null
)

@Serializable
data class EndpointCalibrationRecord(
    val endpointId: EndpointId,
    val speakerName: String,
    val medianLatencyUs: Long,
    val madUs: Long,
    val jitterP95MinusP05Us: Long,
    val meanConfidence: Float,
    val acceptedCount: Int,
    val rejectedCount: Int,
    val recommendedDelayUs: Long,
    val manualTrimUs: Long = 0L,
    val appliedDelayUs: Long? = null,
    val verifiedResidualUs: Long? = null
) {
    val totalTargetDelayUs: Long
        get() = (recommendedDelayUs + manualTrimUs).coerceIn(0L, 2_000_000L)
}

@Serializable
data class SyncProfileModel(
    val profileId: String,
    val environmentName: String,
    val groupId: String,
    val backendKind: BackendKind,
    val sampleRateHz: Int,
    val microphoneTypeLabel: String,
    val routeGenerationAtCapture: Long,
    val status: SyncProfileStatus,
    val endpoints: List<EndpointCalibrationRecord>,
    val beforeSpreadUs: Long? = null,
    val afterSpreadUs: Long? = null,
    val createdAtEpochMs: Long
) {
    /**
     * Never transport calibration delays blindly across changed routes or mismatched speaker sets (§6.7).
     */
    fun canAutoApplyTo(
        currentGroupId: String,
        currentBackend: BackendKind,
        currentMemberIds: List<EndpointId>,
        currentRouteGeneration: Long
    ): Boolean {
        if (groupId != currentGroupId || backendKind != currentBackend) return false
        if (!currentBackend.supportsIndividualControlWhenVerified) return false
        if (status != SyncProfileStatus.SYNC_VERIFIED && status != SyncProfileStatus.READY_TO_APPLY) return false
        if (routeGenerationAtCapture != currentRouteGeneration) return false
        val profileIds = endpoints.map { it.endpointId }
        return profileIds == currentMemberIds
    }
}

@Serializable
enum class MotionModeModel(val labelPt: String, val rustOrdinal: Int) {
    CROSS_SWAP("Cross-Swap (Troca Suave L↔R)", 0),
    PAN_TRAVEL("Pan Travel (Viagem Mono Equal-Power)", 1),
    CENTER_FLOW("Center Flow (L → C → R → C → L)", 2),
    ORBIT("Orbit (Trajetória Circular)", 3),
    MANUAL("Posição Manual", 4)
}

@Serializable
enum class MotionPresetModel(
    val labelPt: String,
    val mode: MotionModeModel,
    val periodSec: Float,
    val depthPercent: Int
) {
    SLOW_WAVE("Slow Wave (20 s · 60%)", MotionModeModel.CROSS_SWAP, 20f, 60),
    STEREO_RIVER("Stereo River (12 s · 100%)", MotionModeModel.CROSS_SWAP, 12f, 100),
    FAST_PULSE("Fast Pulse (4 s · 70%)", MotionModeModel.CROSS_SWAP, 4f, 70),
    WIDE_DRIFT("Wide Drift (35 s · 50%)", MotionModeModel.PAN_TRAVEL, 35f, 50),
    MANUAL("Manual", MotionModeModel.MANUAL, 12f, 100)
}

@Serializable
data class MotionConfig(
    val enabled: Boolean = false,
    val paused: Boolean = false,
    val preset: MotionPresetModel = MotionPresetModel.STEREO_RIVER,
    val mode: MotionModeModel = MotionModeModel.CROSS_SWAP,
    val periodSec: Float = 12.0f,
    val depthZeroToOne: Float = 1.0f,
    val manualPositionZeroToOne: Float = 0.5f,
    val wetMixZeroToOne: Float = 1.0f,
    val headroomDb: Float = -3.0f
)

/**
 * Operational lifecycle states per §10:
 * IDLE -> DISCOVERING -> GROUP_READY -> PREPARING -> PLAYING/PAUSED -> STOPPING
 * plus CALIBRATING, RECONNECTING, DEGRADED, ERROR.
 */
@Serializable
enum class OperationalPhase(val labelPt: String) {
    IDLE("Inativo"),
    DISCOVERING("Descobrindo saídas"),
    GROUP_READY("Grupo pronto"),
    PREPARING("Preparando pipeline"),
    PLAYING("Reproduzindo"),
    PAUSED("Pausado"),
    CALIBRATING("Calibrando SLT Sync"),
    RECONNECTING("Reconectando saída"),
    DEGRADED("Modo degradado seguro"),
    STOPPING("Encerrando"),
    ERROR("Erro operacional")
}

@Serializable
enum class QaVerdict {
    PASS,
    FAIL,
    BLOCKED,
    NOT_TESTED
}

@Serializable
enum class BenchExperimentId(val code: String, val titlePt: String, val procedurePt: String) {
    T0("T0", "Uma caixa A2DP", "Tocar sinal seguro e confirmar rota audível em 1 caixa."),
    T1("T1", "Duas caixas A2DP (OEM)", "Tocar mesma música por >= 60 s em 2 caixas de modelos diferentes."),
    T2("T2", "App externo de mídia", "Confirmar reprodução e pausa/retomada de app externo no grupo OEM."),
    T3("T3", "Terceira+ caixas", "Adicionar caixas uma por vez e anotar limite real audível sem forçar."),
    T4("T4", "Desconexão e reconexão", "Desligar/religar uma caixa e validar estado coerente sem pico de volume."),
    T5("T5", "Dois AudioTracks independentes", "Testar preferências distintas e checar se a ROM mistura ou isola."),
    T6("T6", "Isolamento exclusivo A / B", "Emitir sinal A só em A e sinal B só em B com ambas conectadas."),
    T7("T7", "Atraso controlado +50 ms", "Aplicar +50 ms apenas em A e medir deslocamento relativo real."),
    T8("T8", "Microfone simultâneo", "Confirmar TYPE_BUILTIN_MIC com mídia ativa sem cair em SCO/HFP."),
    T9("T9", "LE Audio / Auracast", "Testar grupo LE Audio ou broadcast Auracast se houver receptores."),
    T10("T10", "Estabilidade 30–60 min", "Tela apagada e Wi-Fi ativo; registrar dropouts, bateria e temperatura.")
}

@Serializable
data class BenchExperimentRecord(
    val experiment: BenchExperimentId,
    val verdict: QaVerdict = QaVerdict.NOT_TESTED,
    val notes: String = "Aguardando execução em bancada física no POCO X7 Pro.",
    val updatedAtEpochMs: Long = 0L
)

/**
 * Redacts sensitive hardware identifiers by default when exporting diagnostics (§3.1, §11).
 */
object RedactionPolicy {
    private val macRegex = Regex("([0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2}")

    fun redactMacAddress(rawMac: String?, redact: Boolean = true): String {
        if (rawMac.isNullOrBlank()) return "N/D"
        if (!redact) return rawMac
        val parts = rawMac.split(":")
        return if (parts.size == 6) {
            "XX:XX:XX:XX:${parts[4].uppercase()}:${parts[5].uppercase()}"
        } else {
            "REDACTED-ID"
        }
    }

    fun redactFreeText(input: String, redact: Boolean = true): String {
        if (!redact) return input
        return macRegex.replace(input) { match ->
            redactMacAddress(match.value, redact = true)
        }
    }

    fun redactFingerprint(fingerprint: String?, redact: Boolean = true): String {
        if (fingerprint.isNullOrBlank()) return "N/D"
        if (!redact) return fingerprint
        val segments = fingerprint.split("/")
        return if (segments.size >= 3) {
            "${segments[0]}/${segments[1]}/<redacted-build>"
        } else {
            "<redacted-fingerprint>"
        }
    }
}
