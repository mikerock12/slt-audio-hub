package br.com.smellsliketech.audiohub

import org.junit.Assert.assertEquals
import org.junit.Test

class HubNavigationTabsTest {
    @Test
    fun `all 9 specification sections are exposed in primary navigation`() {
        val expected = listOf(
            "Início",
            "Caixas",
            "Sincronia",
            "Canais",
            "Motion",
            "Player",
            "Perfis",
            "Diagnóstico",
            "Configurações"
        )
        assertEquals(expected, HubTab.entries.map { it.labelPt })
    }
}
