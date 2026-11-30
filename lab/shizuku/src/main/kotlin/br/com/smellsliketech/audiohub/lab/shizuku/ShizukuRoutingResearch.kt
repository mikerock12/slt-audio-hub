package br.com.smellsliketech.audiohub.lab.shizuku

import br.com.smellsliketech.audiohub.core.model.BackendResult

/**
 * Isolated optional research module (`AH-LAB`, ADR 0006, §2.1, §16).
 * IMPORTANT:
 * - Never linked into `:app` or `:receiver` production APKs.
 * - Shell UID (2000) via ADB/Shizuku is NOT System UID (1000) and does NOT automatically receive
 *   `MODIFY_AUDIO_ROUTING` on signed retail ROMs.
 * - Preserved strictly for reversible, opt-in diagnostic research without root or hidden reflection in production.
 */
object ShizukuRoutingResearch {
    const val IS_PRODUCTION_LINKED: Boolean = false

    fun describeLimitationsPt(): String =
        "Módulo experimental isolado: UID shell (2000) não equivale a system (1000) e não concede MODIFY_AUDIO_ROUTING em ROMs comerciais assinadas."

    fun attemptExperimentalRouteProbe(userExplicitOptIn: Boolean): BackendResult {
        if (!userExplicitOptIn) {
            return BackendResult.NeedsUserAction("Experimento de laboratório exige opt-in explícito em build isolada.")
        }
        return BackendResult.Unsupported(describeLimitationsPt())
    }
}
