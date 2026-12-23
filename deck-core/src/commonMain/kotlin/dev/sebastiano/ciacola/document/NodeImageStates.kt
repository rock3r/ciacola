package dev.sebastiano.ciacola.document

/**
 * This node once for each different image it shows: as written, then after each `change` build that
 * sets another one, in build order. Empty for a node without an image.
 */
fun NodeSpec.imageStates(): List<NodeSpec> {
    if (image == null) return emptyList()
    val swapped = builds.withIndex()
        .filter { (_, build) -> build is Build.Change && "image" in build.set }
        .sortedBy { (_, build) -> build.beat }
        // A patch that does not decode is reported as SET_INVALID_PATCH by the build checks.
        .mapNotNull { (index, _) -> runCatching { JsonMergePatch.resolveNodeAfterBuild(this, index) }.getOrNull() }
        .filter { it.image != null }
    return (listOf(this) + swapped).distinctBy { it.image }
}
