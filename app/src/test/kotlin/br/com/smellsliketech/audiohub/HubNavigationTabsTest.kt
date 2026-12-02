package br.com.smellsliketech.audiohub

import org.junit.Assert.assertEquals
import org.junit.Test

class HubNavigationTabsTest {
    @Test
    fun `all navigation sections including About and Sound Check are exposed`() {
        val expected = listOf(
            "Início",
            "Multicaixas",
            "Caixas",
            "Sincronia",
            "Canais",
            "Motion",
            "Teste & EQ",
            "Player",
            "Perfis",
            "Diagnóstico",
            "Configurações",
            "Sobre"
        )
        assertEquals(expected, HubTab.entries.map { it.labelPt })
    }
}
