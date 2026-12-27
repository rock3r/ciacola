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

/** This stagger with the `manual` delays of the copied elements also under the ids of their copies. */
internal fun Stagger.withCopiedDelays(idMap: Map<String, String>): Stagger =
    if (manual.keys.none { it in idMap }) {
        this
    } else {
        copy(manual = manual + manual.mapNotNull { (key, delay) -> idMap[key]?.let { it to delay } })
    }

/** This beat with [delays] added to its manual stagger delays. */
internal fun BeatSpec.withManualDelays(delays: Map<String, Int>): BeatSpec {
    if (delays.isEmpty()) return this
    val base = stagger ?: Stagger()
    return copy(stagger = base.copy(manual = base.manual + delays))
}

/**
 * The entries of this `loopPeriodsMs` or `loopConfigs` map that belong to elements on [fromSlideId], under
 * their keys on [toSlideId]. [copyId] gives the new id of an element, or `null` to leave its loops out.
 *
 * Such a key is `slide/element/name` ([LoopHandle.loopId]). A key with two parts, `specimen/name`, is a
 * loop that all slides share, and a slide can have the name of a specimen.
 */
internal fun <T> Map<String, T>.copiedLoops(fromSlideId: String, toSlideId: String, copyId: (String) -> String?): Map<String, T> =
    entries.mapNotNull { (key, value) ->
        if (!key.startsWith("$fromSlideId/")) return@mapNotNull null
        val rest = key.removePrefix("$fromSlideId/")
        val nameAt = rest.lastIndexOf('/')
        if (nameAt < 0) return@mapNotNull null
        copyId(rest.substring(0, nameAt))?.let { "$toSlideId/$it${rest.substring(nameAt)}" to value }
    }.toMap()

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

/** This build with the `manual` delays of the copied children also under the ids of their copies, when it is delivered `by: child`. */
internal fun Build.withCopiedChildDelays(idMap: Map<String, String>): Build = when (this) {
    is Build.Enter -> if (by == DeliveryBy.Child) copy(stagger = stagger?.withCopiedDelays(idMap)) else this
    is Build.Exit -> if (by == DeliveryBy.Child) copy(stagger = stagger?.withCopiedDelays(idMap)) else this
    is Build.Emphasis -> if (by == DeliveryBy.Child) copy(stagger = stagger?.withCopiedDelays(idMap)) else this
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
