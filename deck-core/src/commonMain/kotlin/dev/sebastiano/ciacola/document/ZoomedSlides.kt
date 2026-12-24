package dev.sebastiano.ciacola.document

/**
 * The slides that the zoom thumbnails on [slide] can draw, on any of its beats, in the order they are
 * found. A return slide (see [ZoomNavigation]), as [slide] or as a target, is filled in from its hub.
 *
 * Only the direct targets are listed: a thumbnail inside a thumbnail draws only its frame.
 */
fun DeckDocument.zoomedSlides(slide: SlideSpec): List<SlideSpec> {
    if (slide.reprise == null && slide.nodes.none { it.canDrawZoom() }) return emptyList()
    val byId = slides.associateBy { it.id }
    val targets = LinkedHashSet<String>()
    fun collect(node: NodeSpec) {
        node.zoom?.let { targets += it.target }
        node.builds.forEachIndexed { index, build ->
            if (build is Build.Change && "zoom" in build.set) {
                // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
                runCatching { JsonMergePatch.resolveNodeAfterBuild(node, index) }
                    .onSuccess { changed -> changed.zoom?.let { targets += it.target } }
            }
        }
        node.children.forEach(::collect)
    }
    ZoomNavigation.resolveReprise(slide, byId).nodes.forEach(::collect)
    return targets.mapNotNull { byId[it] }.map { ZoomNavigation.resolveReprise(it, byId) }
}

private fun NodeSpec.canDrawZoom(): Boolean = zoom != null || children.any { it.canDrawZoom() }
