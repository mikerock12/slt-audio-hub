package br.com.smellsliketech.audiohub.core.platform

import br.com.smellsliketech.audiohub.core.model.EndpointId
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
    fun `A2DP can report both speakers even when only one is selected in the router`() {
        val left = EndpointId("AG-04")
        val right = EndpointId("SP600")
        assertTrue(SharedRouteSelectionPlanner.hasCommonEvidence(
            setOf(left, right), setOf(left, right), emptySet(), setOf(left)
        ))
    }

    @Test
    fun `one speaker in each source does not prove a shared route`() {
        val left = EndpointId("AG-04")
        val right = EndpointId("SP600")
        assertFalse(SharedRouteSelectionPlanner.hasCommonEvidence(
            setOf(left, right), setOf(left), setOf(right), setOf(right)
        ))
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
