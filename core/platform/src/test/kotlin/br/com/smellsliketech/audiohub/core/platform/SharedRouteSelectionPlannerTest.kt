package br.com.smellsliketech.audiohub.core.platform

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedRouteSelectionPlannerTest {
    @Test
    fun `adding standby speaker preserves the currently selected route`() {
        val routesToAdd = SharedRouteSelectionPlanner.routeIdsToSelect(
            targetRouteIds = listOf("AG-04", "SP600"),
            selectedRouteIds = setOf("AG-04"),
            selectableRouteIds = setOf("SP600")
        )

        assertEquals(listOf("SP600"), routesToAdd)
    }

    @Test
    fun `batch activation adds every missing selectable route`() {
        val routesToAdd = SharedRouteSelectionPlanner.routeIdsToSelect(
            targetRouteIds = listOf("AG-04", "SP600", "THIRD"),
            selectedRouteIds = setOf("AG-04"),
            selectableRouteIds = setOf("SP600", "THIRD", "UNRELATED")
        )

        assertEquals(listOf("SP600", "THIRD"), routesToAdd)
    }

    @Test
    fun `selected and non-selectable routes are never requested again`() {
        val routesToAdd = SharedRouteSelectionPlanner.routeIdsToSelect(
            targetRouteIds = listOf("AG-04", "SP600", "SP600"),
            selectedRouteIds = setOf("AG-04", "SP600"),
            selectableRouteIds = emptySet()
        )

        assertTrue(routesToAdd.isEmpty())
    }

    @Test
    fun `A2DP streaming is active even when MediaRouter exposes only another route`() {
        assertTrue(
            SharedRouteSelectionPlanner.hasActiveOutput(
                hasAudioOutput = false,
                isSelectedMediaRoute = false,
                isA2dpStreaming = true
            )
        )
    }

    @Test
    fun `connected without streaming or selected route is not reported as active`() {
        assertTrue(
            SharedRouteSelectionPlanner.hasActiveOutput(
                hasAudioOutput = false,
                isSelectedMediaRoute = true,
                isA2dpStreaming = false
            )
        )
        assertFalse(
            SharedRouteSelectionPlanner.hasActiveOutput(
                hasAudioOutput = false,
                isSelectedMediaRoute = false,
                isA2dpStreaming = false
            )
        )
    }

    @Test
    fun `unrelated routes are not added to the shared session`() {
        val routesToAdd = SharedRouteSelectionPlanner.routeIdsToSelect(
            targetRouteIds = listOf("AG-04"),
            selectedRouteIds = emptySet(),
            selectableRouteIds = setOf("AG-04", "SP600")
        )

        assertEquals(listOf("AG-04"), routesToAdd)
    }
}
