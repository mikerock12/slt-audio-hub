package br.com.smellsliketech.audiohub.core.platform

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

    fun hasActiveOutput(
        hasAudioOutput: Boolean,
        isSelectedMediaRoute: Boolean,
        isA2dpStreaming: Boolean
    ): Boolean = hasAudioOutput || isSelectedMediaRoute || isA2dpStreaming
}
