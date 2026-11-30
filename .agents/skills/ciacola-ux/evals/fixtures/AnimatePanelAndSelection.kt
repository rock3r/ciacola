package dev.sebastiano.ciacola.timeline

sealed interface TimelineSelection {
    data object None : TimelineSelection
    data class Track(val trackId: String) : TimelineSelection
    data class Loop(val loopId: String) : TimelineSelection
}

data class TrackBar(val id: String, val nodeId: String, val isTransition: Boolean)

class SelectionModel(private val tracks: List<TrackBar>) {
    var selection: TimelineSelection = TimelineSelection.None
        private set

    fun trackIdsForNode(nodeId: String): List<String> =
        tracks.filter { it.nodeId == nodeId }.map { it.id }

    fun selectTracksForNode(nodeId: String) {
        val primary = trackIdsForNode(nodeId).firstOrNull()
        if (primary != null) {
            selection = TimelineSelection.Track(primary)
        } else if (selection is TimelineSelection.Track) {
            selection = TimelineSelection.None
        }
    }
}

fun inspectorSectionsForNode(kind: String): List<String> = buildList {
    if (kind == "specimen") add("DocumentSpecimenParamsSection")
    if (kind == "loupe") add("DocumentLoupeSection")
    if (kind == "particles") add("DocumentParticlesSection")
    add("DocumentLayoutSection")
    add("DocumentFillStrokeSurfaceSection")
    if (kind == "text") add("DocumentTextSection")
}

object HeaderLabels {
    const val plusTooltip = "Add a build to Ambient Loop"
    const val plusContentDescription = "Add beat to Ambient Loop"
    const val deleteTrackItem = "Delete Build"
    const val prevTooltip = "Previous beat"
}
