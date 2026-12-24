package dev.sebastiano.ciacola.document

/*
 * Node ids inside typed payloads, renamed for a copy. Duplicating elements, pasting them and
 * duplicating a slide share these. Ids that are not in the map stay as they are. Change patches
 * carry the same ids as plain JSON: see [DeckSlideEdits.remapIdReferences].
 */

/** The goal targets of the particle fields, and the `text` and `node` of the physics bodies. */
internal fun ParticlesPayload.remapNodeIds(idMap: Map<String, String>): ParticlesPayload {
    fun remap(id: String?): String? = id?.let { idMap[it] ?: it }
    return copy(
        fields = fields.map { f -> f.copy(target = remap(f.target)) },
        physics = physics?.let { ph ->
            ph.copy(bodies = ph.bodies.map { b -> b.copy(text = remap(b.text), node = remap(b.node)) })
        },
    )
}

/** The keys of the `manual` delays. Use it only where those keys are node ids. */
internal fun Stagger.remapNodeIds(idMap: Map<String, String>): Stagger =
    if (manual.keys.none { it in idMap }) this else copy(manual = manual.mapKeys { (key, _) -> idMap[key] ?: key })

/** This beat without the manual stagger delays of [nodeIds]; a stagger with nothing left goes too. */
internal fun BeatSpec.withoutManualDelays(nodeIds: Set<String>): BeatSpec =
    if (stagger == null || stagger.manual.keys.none { it in nodeIds }) this else copy(stagger = stagger.without(nodeIds))

/** This stagger without the manual delays of [nodeIds], or `null` when nothing is left of it. */
internal fun Stagger.without(nodeIds: Set<String>): Stagger? = copy(manual = manual - nodeIds).takeIf { it != Stagger() }

/**
 * The `manual` delays of a build delivered `by: child`, which are keyed by child id. Other
 * deliveries key text fragments or chart pieces, which are not node ids.
 */
internal fun Build.remapChildStaggerIds(idMap: Map<String, String>): Build = when (this) {
    is Build.Enter -> if (by == DeliveryBy.Child) copy(stagger = stagger?.remapNodeIds(idMap)) else this
    is Build.Exit -> if (by == DeliveryBy.Child) copy(stagger = stagger?.remapNodeIds(idMap)) else this
    is Build.Emphasis -> if (by == DeliveryBy.Child) copy(stagger = stagger?.remapNodeIds(idMap)) else this
    else -> this
}

/** This build without the `manual` delays of the children [nodeIds], when it is delivered `by: child`. */
internal fun Build.withoutChildDelays(nodeIds: Set<String>): Build = when (this) {
    is Build.Enter -> if (by.isChildDelayOf(nodeIds, stagger)) copy(stagger = stagger?.without(nodeIds)) else this
    is Build.Exit -> if (by.isChildDelayOf(nodeIds, stagger)) copy(stagger = stagger?.without(nodeIds)) else this
    is Build.Emphasis -> if (by.isChildDelayOf(nodeIds, stagger)) copy(stagger = stagger?.without(nodeIds)) else this
    else -> this
}

private fun DeliveryBy?.isChildDelayOf(nodeIds: Set<String>, stagger: Stagger?): Boolean =
    this == DeliveryBy.Child && stagger != null && stagger.manual.keys.any { it in nodeIds }
