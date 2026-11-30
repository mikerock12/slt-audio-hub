package br.com.smellsliketech.audiohub.core.database

import br.com.smellsliketech.audiohub.core.model.BenchExperimentId
import br.com.smellsliketech.audiohub.core.model.BenchExperimentRecord
import br.com.smellsliketech.audiohub.core.model.CapabilitySnapshot
import br.com.smellsliketech.audiohub.core.model.QaVerdict
import br.com.smellsliketech.audiohub.core.model.RedactionPolicy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticReportExporterTest {

    @Test
    fun `exporter produces versioned JSON and Markdown without leaking raw MAC addresses`() {
        val sample = VersionedDiagnosticExport(
            generatedAtIso = "2026-11-30T20:00:00-03:00",
            deviceManufacturer = "Xiaomi",
            deviceModel = "POCO X7 Pro",
            androidRelease = "15",
            sdkInt = 35,
            redactedFingerprint = RedactionPolicy.redactFingerprint("POCO/duchamp/duchamp:15/OS2.0"),
            capabilities = CapabilitySnapshot(),
            experiments = listOf(
                BenchExperimentRecord(
                    experiment = BenchExperimentId.T1,
                    verdict = QaVerdict.NOT_TESTED,
                    notes = "Caixa pareada em AA:BB:CC:DD:12:34 aguardando bancada"
                )
            ),
            syncProfiles = emptyList()
        )

        val json = DiagnosticReportExporter.toRedactedJson(sample)
        val md = DiagnosticReportExporter.toRedactedMarkdown(sample)

        assertFalse(json.contains("AA:BB:CC:DD:12:34"))
        assertTrue(json.contains("XX:XX:XX:XX:12:34"))
        assertFalse(md.contains("AA:BB:CC:DD:12:34"))
        assertTrue(md.contains("POCO X7 Pro"))
    }
}
