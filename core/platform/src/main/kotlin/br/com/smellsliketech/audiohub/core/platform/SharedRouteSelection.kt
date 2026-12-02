package br.com.smellsliketech.audiohub.core.platform

import br.com.smellsliketech.audiohub.core.model.EndpointId

enum class SharedRouteSelectionStatus {
    REQUESTED,
    ALREADY_SELECTED,
    NOT_SELECTABLE,
    ROUTE_NOT_FOUND,
    ROUTER_UNAVAILABLE,
    REQUEST_FAILED
}

internal object SharedRouteSelectionPlanner {
    fun routeIdsToSelect(
        targetRouteIds: Collection<String>,
        selectedRouteIds: Set<String>,
        selectableRouteIds: Set<String>
    ): List<String> = targetRouteIds.distinct().filter {
        it !in selectedRouteIds && it in selectableRouteIds
    }

    fun hasCommonEvidence(
        targets: Set<EndpointId>,
        streaming: Set<EndpointId>,
        mediaPolicy: Set<EndpointId>,
        selectedRoutes: Set<EndpointId>
    ): Boolean = targets.size >= 2 && (
        streaming.containsAll(targets) || mediaPolicy.containsAll(targets) || selectedRoutes.containsAll(targets)
    )
}
