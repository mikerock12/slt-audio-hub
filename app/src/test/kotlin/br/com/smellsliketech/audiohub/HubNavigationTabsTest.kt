package br.com.smellsliketech.audiohub

import org.junit.Assert.assertEquals
import org.junit.Test

class HubNavigationTabsTest {
    @Test
    fun `all 10 navigation sections including Sound Check and EQ are exposed in primary navigation`() {
        val expected = listOf(
            "Início",
            "Caixas",
            "Sincronia",
            "Canais",
            "Motion",
            "Teste & EQ",
            "Player",
            "Perfis",
            "Diagnóstico",
            "Configurações"
        )
        assertEquals(expected, HubTab.entries.map { it.labelPt })
    }
}
