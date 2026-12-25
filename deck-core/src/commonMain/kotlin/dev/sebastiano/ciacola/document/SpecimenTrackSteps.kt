package dev.sebastiano.ciacola.document

/**
 * The step of each track of this specimen, by name: the `beat` written in the deck, or else the step that the
 * specimen declares. For a specimen that [specimens] does not know, only the written ones.
 */
internal fun SpecimenPayload.trackSteps(specimens: DeckSpecimenRegistry): Map<String, Int> {
    val declared = specimens.find(ref)?.tracks.orEmpty().associate { it.name to it.beat }
    return declared + tracks.mapNotNull { (name, own) -> own.beat?.let { name to it } }
}

/**
 * [slide]'s elements, those in containers too, with the declared step written out for each specimen track that
 * plays on step [fromBeat] or later, so that an edit that renumbers these steps moves the track along.
 *
 * Nothing is written for a track that has a `beat`, or that is declared on an earlier step. A track that is
 * declared after the last step does not play, so there is nothing to move: it still waits for its step to exist.
 */
internal fun nodesWithTrackSteps(slide: SlideSpec, fromBeat: Int, specimens: DeckSpecimenRegistry): List<NodeSpec> {
    val moving = fromBeat..slide.beats.lastIndex
    fun written(payload: SpecimenPayload): SpecimenPayload {
        val steps = payload.trackSteps(specimens).filter { (name, step) -> step in moving && payload.tracks[name]?.beat == null }
        if (steps.isEmpty()) return payload
        return payload.copy(tracks = payload.tracks + steps.mapValues { (name, step) -> (payload.tracks[name] ?: SpecimenTrackOverride()).copy(beat = step) })
    }
    fun visit(node: NodeSpec): NodeSpec {
        val own = node.specimen?.let { node.copy(specimen = written(it)) } ?: node
        return if (own.children.isEmpty()) own else own.withChildren(own.children.map(::visit))
    }
    return slide.nodes.map(::visit)
}
