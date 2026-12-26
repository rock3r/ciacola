package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.sim.SimClock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * What [DeckSlideEdits.deleteSlide] changed besides removing the slide, and what it left for lint.
 *
 * - [materializedReprises]: reprise slides of the deleted hub. Each one becomes an ordinary
 *   one-beat slide that keeps the hub's settled content, so it still looks the same (see
 *   [DeckSlideEdits.materializeReprise]).
 * - [retargetedZooms]: `slideId/nodeId` of zoom nodes that showed the deleted slide, in their own
 *   payload, in a `change` build's patch or in a reprise override. They now show the slide that
 *   took its place, or a later one when that slide would be a picture of the slide with the zoom.
 * - [orphanedZooms]: the same references when no slide follows the deleted one. Lint reports them
 *   (`ZOOM_TARGET_UNKNOWN`).
 * - [removedLoopKeys]: the deleted slide's keys in `loopPeriodsMs` and `loopConfigs`.
 * - [relinkedMagicMove]: `(previous, next)` when the slide before the deleted one leaves with Magic
 *   Move: it now morphs into `next` (or into nothing, when `next` is `null`). A Magic Move that is
 *   only the theme's default counts when there is a `next`.
 * - [relinkedZoomOut]: `(previous, next)` when the slide before the deleted one zooms out: its `via`
 *   names a node on the slide after it, which is now `next`. Lint reports a `via` that `next` lacks
 *   (`ZOOM_VIA_UNKNOWN`).
 */
@Immutable
data class SlideDeleteReport(
    val slideId: String,
    val materializedReprises: List<String> = emptyList(),
    val retargetedZooms: List<String> = emptyList(),
    val orphanedZooms: List<String> = emptyList(),
    val removedLoopKeys: List<String> = emptyList(),
    val relinkedMagicMove: Pair<String, String?>? = null,
    val relinkedZoomOut: Pair<String, String?>? = null,
) {
    /** Whether anything else in the deck referred to the slide. */
    val hasReferences: Boolean
        get() = materializedReprises.isNotEmpty() || retargetedZooms.isNotEmpty() || orphanedZooms.isNotEmpty() ||
            removedLoopKeys.isNotEmpty() || relinkedMagicMove != null || relinkedZoomOut != null

    /**
     * One plain sentence per change, for the message after Delete Slide. [slideName] turns a slide id
     * into the name the author knows, such as its title.
     */
    fun describe(slideName: (String) -> String = { "'$it'" }): List<String> = buildList {
        if (materializedReprises.isNotEmpty()) {
            add("${materializedReprises.size} reprise slide(s) now keep the hub's content as their own")
        }
        if (retargetedZooms.isNotEmpty()) add("${retargetedZooms.size} zoom(s) now show a later slide")
        if (orphanedZooms.isNotEmpty()) add("${orphanedZooms.size} zoom(s) have no slide to show")
        if (removedLoopKeys.isNotEmpty()) add("${removedLoopKeys.size} loop setting(s) removed")
        relinkedMagicMove?.let { (from, to) ->
            add(if (to != null) "Magic Move from ${slideName(from)} now morphs into ${slideName(to)}" else "Magic Move from ${slideName(from)} has no next slide")
        }
        relinkedZoomOut?.let { (from, to) ->
            add(if (to != null) "Zoom out from ${slideName(from)} now lands on ${slideName(to)}" else "Zoom out from ${slideName(from)} has no next slide")
        }
    }
}

/**
 * Slide-level authoring operations: delete, duplicate, reorder, skip, rename and the slide's own
 * properties. Each function is pure and returns a new [DeckDocument], so a caller wraps it in one
 * [DeckDocumentStore.edit] to make it one undo step.
 */
object DeckSlideEdits {

    /** Whether [slideId] can be deleted: some other slide must remain, and one of them must play. */
    fun canDeleteSlide(document: DeckDocument, slideId: String): Boolean {
        val slide = document.slides.firstOrNull { it.id == slideId } ?: return false
        return document.slides.any { it.id != slideId && !it.skipped } || (slide.skipped && document.slides.size > 1)
    }

    /** The references [deleteSlide] would fix, without changing the document. */
    fun deleteReport(
        document: DeckDocument,
        slideId: String,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        themeName: String? = null,
    ): SlideDeleteReport = deleteSlide(document, slideId, specimens, themeName).second

    /**
     * Turns the reprise [slide] into an ordinary slide that looks like the reprise does: the hub's
     * nodes as they rest on its last beat, on a beat of its own.
     *
     * A resolved reprise keeps the hub's clip playback and particle simulation builds on their hub
     * beats and replays them as if resting on the hub's last beat (`settledFromBeat`, which is never
     * saved). An ordinary slide has no such field, and those beats would be out of its range. So
     * every kept build moves to beat 0, where the slide rests. They are first sorted by their hub
     * beat (keeping the stored order within a beat), because clip playback and simulations apply
     * builds in beat order, so the same builds still apply in the same order.
     *
     * A particle system without such builds gets the time it had run on the hub as pre-warm, up to
     * [ParticlesDefaults.MAX_PRE_ROLL_MS], so it looks as it did on the reprise. With such builds this
     * is not possible: a build cannot act during the pre-warm. Links to elements that had left the hub
     * are dropped, because those elements are not on the new slide.
     *
     * Each specimen track (declared in [specimens] or overridden on the node) keeps the state it had
     * on the reprise. A track whose beat is at most the hub's last beat had run: it now runs on beat
     * 0. A track declared on a later beat had not run (an override beat is always a beat of the hub,
     * so only a declared beat can be later). It keeps its declared beat, with no override `beat`,
     * so it still has not run while the slide rests on beat 0.
     */
    fun materializeReprise(
        slide: SlideSpec,
        slidesById: Map<String, SlideSpec>,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    ): SlideSpec {
        val resolved = ZoomNavigation.resolveReprise(slide, slidesById)
        val settled = resolved.settledFromBeat ?: return slide
        // Particles can name an element that has left the hub by its last beat, and is not on this slide.
        val shownIds = HashSet<String>()
        fun collectIds(node: NodeSpec) {
            shownIds += node.id
            node.children.forEach(::collectIds)
        }
        resolved.nodes.forEach(::collectIds)
        fun rebaseTracks(payload: SpecimenPayload): SpecimenPayload {
            val declared = specimens.find(payload.ref)?.tracks.orEmpty()
            val names = (declared.map { it.name } + payload.tracks.keys).distinct()
            val tracks = names.mapNotNull { name ->
                val override = payload.tracks[name]
                val declaredBeat = declared.firstOrNull { it.name == name }?.beat ?: 0
                val rebased = if ((override?.beat ?: declaredBeat) <= settled) {
                    (override ?: SpecimenTrackOverride()).copy(beat = 0)
                } else {
                    override?.copy(beat = null)?.takeIf { it != SpecimenTrackOverride() }
                }
                rebased?.let { name to it }
            }
            return payload.copy(tracks = tracks.toMap())
        }
        // The slide's clock starts over. Without builds that act on it, a system that had run on the hub
        // for some steps gets that time as pre-warm.
        fun warmed(node: NodeSpec, payload: ParticlesPayload): ParticlesPayload {
            val source = resolved.simulation?.nodes
            if (source == null || node.builds.any { it is Build.Sim }) return payload
            val steps = settled - ParticlesSimMapping.appearance(source, node.id).beat
            val ranMs = steps * (payload.beatMs ?: SimClock.DEFAULT_BEAT_MS.toInt()).coerceAtLeast(1).toLong()
            if (ranMs <= 0) return payload
            val preRollMs = (ParticlesSimMapping.preRollMs(payload) + ranMs).coerceAtMost(ParticlesDefaults.MAX_PRE_ROLL_MS.toLong())
            return payload.copy(preRollMs = preRollMs.toInt())
        }
        fun rebase(node: NodeSpec): NodeSpec {
            val rebased = node.copy(
                builds = node.builds.sortedBy { it.beat }.map { it.withBeat(0) },
                specimen = node.specimen?.let(::rebaseTracks),
                particles = node.particles?.let { warmed(node, it) },
            )
            return rebased.withChildren(rebased.children.map(::rebase)).withoutParticleLinksTo { it !in shownIds }
        }
        return resolved.copy(
            reprise = null,
            overrides = emptyMap(),
            settledFromBeat = null,
            simulation = null,
            beats = listOf(resolved.beats.firstOrNull() ?: BeatSpec()),
            nodes = resolved.nodes.map(::rebase),
        )
    }

    /**
     * Removes [slideId] and fixes what pointed at it (see [SlideDeleteReport]).
     *
     * A slide id can appear in a deck in these places, and each one is handled:
     * - a reprise's `reprise` (its hub): the reprise becomes an ordinary slide ([materializeReprise]);
     * - a zoom node's `target`, in the node's own payload, inside a `change` build's `set` patch
     *   (also on nested nodes and on nodes a patch adds as container children), and inside a
     *   reprise's `overrides` patches: each shows the slide that took its place;
     * - the slide's own keys in `loopPeriodsMs` and `loopConfigs` (see [isLoopKeyOf]): removed.
     *
     * Two references depend on slide order rather than naming the slide, and are reported, not
     * changed: a Magic Move from the previous slide, and a zoom out from the previous slide (its
     * `via` names a node on the slide that follows it).
     *
     * The last slide of a section takes its zoom out to the hub along: it goes to the slide that ends
     * the section now, in place of the transition into the deleted slide (see [SectionZoomOuts]).
     *
     * [themeName] is the active theme, `null` for the deck's default one: the report counts its
     * default transition for a slide without its own.
     */
    fun deleteSlide(
        document: DeckDocument,
        slideId: String,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
        themeName: String? = null,
    ): Pair<DeckDocument, SlideDeleteReport> {
        val index = document.slides.indexOfFirst { it.id == slideId }
        require(index >= 0) { "Slide '$slideId' not found." }
        require(canDeleteSlide(document, slideId)) { "Cannot delete the last slide that plays." }
        val deleted = document.slides[index]
        val byId = document.slides.associateBy { it.id }
        val following = document.slides.drop(index + 1)
        // The slide a zoom on [onSlide] shows now. Not that slide itself while another one follows: a
        // recap right after the deleted slide would show a picture of itself. So would a hub that shows its
        // own return slide, which looks like the hub, after the only slide of a section is deleted.
        fun replacementFor(onSlide: String): String? {
            val hub = byId[onSlide]?.reprise ?: onSlide
            val others = following.filter { it.id != onSlide && it.id != hub && it.reprise != hub }.ifEmpty { following }
            return (others.firstOrNull { !it.skipped && it.reprise != slideId } ?: others.firstOrNull())?.id
        }

        val materialized = ArrayList<String>()
        val retargeted = ArrayList<String>()
        val orphaned = ArrayList<String>()
        val remaining = document.slides.filter { it.id != slideId }.map { slide ->
            val replacement = replacementFor(slide.id)
            val base = if (slide.reprise == slideId) {
                materialized += slide.id
                materializeReprise(slide, byId, specimens)
            } else {
                slide
            }
            // Records `slideId/key` once when anything [transform] renames names the deleted slide.
            fun track(key: String, transform: ((String) -> String?) -> Unit) {
                var refers = false
                transform { id -> if (id == slideId) replacement.also { refers = true } else null }
                if (refers) (if (replacement != null) retargeted else orphaned) += "${slide.id}/$key"
            }
            fun retarget(node: NodeSpec): NodeSpec {
                var updated = node
                track(node.id) { rename ->
                    updated = node.copy(
                        zoom = node.zoom?.let { z -> rename(z.target)?.let { z.copy(target = it) } ?: z },
                        builds = node.builds.map { b -> if (b is Build.Change) b.copy(set = remapIdReferences(b.set, slide = rename)) else b },
                    )
                }
                return updated.withChildren(updated.children.map(::retarget))
            }
            val overrides = base.overrides.mapValues { (nodeId, patch) ->
                var updated = patch
                track(nodeId) { rename -> updated = remapIdReferences(patch, slide = rename) }
                updated
            }
            base.copy(nodes = base.nodes.map(::retarget), overrides = overrides)
        }

        val removedKeys = (document.loopPeriodsMs.keys + document.loopConfigs.keys).filter { isLoopKeyOf(slideId, it) }

        val relinked = if (!deleted.skipped) {
            val previous = document.slides.take(index).lastOrNull { !it.skipped }
            val next = document.slides.drop(index + 1).firstOrNull { !it.skipped }
            val transition = previous?.transition ?: next?.let { document.themeTransition(themeName) }
            if (previous != null && transition?.type == TransitionType.MagicMove) {
                previous.id to next?.id
            } else {
                null
            }
        } else {
            null
        }

        val relinkedZoomOut = document.slides.take(index).lastOrNull { !it.skipped }
            ?.takeIf { !deleted.skipped && it.transition?.let(ZoomNavigation::isZoomOut) == true }
            ?.let { it.id to document.slides.drop(index + 1).firstOrNull { s -> !s.skipped }?.id }

        val withoutSlide = document.copy(
            slides = remaining,
            loopPeriodsMs = document.loopPeriodsMs - removedKeys,
            loopConfigs = document.loopConfigs - removedKeys,
        )
        val updated = SectionZoomOuts.follow(before = document, after = withoutSlide, edited = slideId)
        // The slide before can have the zoom out of the section now, in place of its Magic Move.
        val stillMorphs = relinked?.first?.let { id -> updated.slides.first { it.id == id }.transition == byId.getValue(id).transition } == true
        return updated to SlideDeleteReport(
            slideId = slideId,
            materializedReprises = materialized,
            retargetedZooms = retargeted,
            orphanedZooms = orphaned,
            removedLoopKeys = removedKeys,
            relinkedMagicMove = relinked.takeIf { stillMorphs },
            relinkedZoomOut = relinkedZoomOut,
        )
    }

    /**
     * Inserts a copy of [slideId] right after it and returns `(document, newSlideId)`.
     *
     * The copy and every node in it get fresh ids that no other slide uses (`<id>-copy`, then
     * `<id>-copy-2`, …). Every node id the slide names follows them: build `after`, connector ends,
     * loupe targets, particle goal targets and physics body `text` / `node`, the same references
     * inside `change` patches (also on nodes a patch adds as container children), a zoom in's
     * `via`, and the manual stagger delays of the build steps, the transition and the builds
     * delivered `by: child`. The slide's loop settings are copied under the new ids.
     *
     * Some references are kept on purpose. Slide ids (zoom targets, `reprise`) still name the same
     * slides. A zoom out's `via` and the keys of the transition's `text` and `elements` name nodes on
     * the next slide, not on this one. A reprise copy's `overrides` patch the hub's nodes by the
     * hub's ids. Magic Move `match` keys are kept, so keyed nodes still morph with the neighbouring
     * slides; nodes that paired by `id` alone no longer do.
     *
     * The source slide stays as it is, except that the last slide of a section gives its zoom out to
     * the copy, which ends the section now (see [SectionZoomOuts]).
     *
     * The new slide id is none of [reservedIds] (see [DeckStructureEdits.insertSlide]).
     */
    fun duplicateSlide(
        document: DeckDocument,
        slideId: String,
        reservedIds: Set<String> = emptySet(),
    ): Pair<DeckDocument, String> {
        val index = document.slides.indexOfFirst { it.id == slideId }
        require(index >= 0) { "Slide '$slideId' not found." }
        val source = document.slides[index]
        val newSlideId = nextCopyId(slideId, document.slides.mapTo(HashSet(reservedIds)) { it.id })

        val usedNodeIds = HashSet<String>()
        fun collect(nodes: List<NodeSpec>) {
            for (n in nodes) {
                usedNodeIds += n.id
                collect(n.children)
            }
        }
        document.slides.forEach { collect(it.nodes) }

        val idMap = LinkedHashMap<String, String>()
        fun assign(nodes: List<NodeSpec>) {
            for (n in nodes) {
                if (n.id !in idMap) {
                    val fresh = nextCopyId(n.id, usedNodeIds)
                    usedNodeIds += fresh
                    idMap[n.id] = fresh
                }
                assign(n.children)
            }
        }
        assign(source.nodes)

        fun remap(id: String?): String? = id?.let { idMap[it] ?: it }
        fun remapAfter(after: String?): String? {
            if (after == null) return null
            val node = after.substringBefore('#')
            val suffix = after.substring(node.length)
            return (idMap[node] ?: node) + suffix
        }
        fun copyBuild(build: Build): Build {
            val moved = build.withAfter(remapAfter(build.after)).remapChildStaggerIds(idMap)
            return if (moved is Build.Change) moved.copy(set = remapIdReferences(moved.set, node = { idMap[it] })) else moved
        }
        fun copyNode(node: NodeSpec): NodeSpec {
            val copied = node.copy(
                id = idMap.getValue(node.id),
                builds = node.builds.map(::copyBuild),
                connector = node.connector?.let { c -> c.copy(from = remap(c.from)!!, to = remap(c.to)!!) },
                loupe = node.loupe?.let { l -> l.copy(target = remap(l.target)!!) },
                mark = node.mark?.let { m -> m.copy(anchor = remap(m.anchor)!!) },
                particles = node.particles?.remapNodeIds(idMap),
            )
            return copied.withChildren(node.children.map(::copyNode))
        }

        val copy = source.copy(
            id = newSlideId,
            nodes = source.nodes.map(::copyNode),
            beats = source.beats.map { beat -> beat.copy(stagger = beat.stagger?.remapNodeIds(idMap)) },
            transition = source.transition?.let { t ->
                val zoomOut = ZoomNavigation.isZoomOut(t)
                // A manual delay names an element that leaves this slide, or one on the next slide. Both
                // can have the same id, so the copy's element gets the delay and the old key stays.
                t.copy(via = if (zoomOut) t.via else remap(t.via), stagger = t.stagger?.withCopiedDelays(idMap))
            },
        )

        fun copyId(nodeId: String) = idMap[nodeId] ?: nodeId
        val loopPeriods = document.loopPeriodsMs + document.loopPeriodsMs.copiedLoops(slideId, newSlideId, ::copyId)
        val loopConfigs = document.loopConfigs + document.loopConfigs.copiedLoops(slideId, newSlideId, ::copyId)

        val slides = document.slides.toMutableList().apply { add(index + 1, copy) }
        val duplicated = document.copy(slides = slides, loopPeriodsMs = loopPeriods, loopConfigs = loopConfigs)
        return SectionZoomOuts.follow(before = document, after = duplicated) to newSlideId
    }

    /**
     * Whether [key] is a loop of an element on [slideId], `slide/element/name`. A key with two parts,
     * `specimen/name`, is a loop that all slides share, and a slide can have the name of a specimen.
     */
    private fun isLoopKeyOf(slideId: String, key: String): Boolean =
        key.startsWith("$slideId/") && '/' in key.removePrefix("$slideId/")

    /**
     * [json] (a node, or a `change` build's or a reprise override's merge patch on one) with the ids
     * it names renamed: node ids by [node] and slide ids by [slide]. Ids a function maps to `null`
     * stay as they are. Patches carry these as plain JSON, so this covers what the typed payloads
     * hold:
     * - node ids: the node's `id`, connector `from` / `to`, loupe `target`, mark `anchor`, particle field `target`,
     *   physics body `text` / `node`, and the node part of build `after` (`node` or `node#build`);
     * - slide ids: zoom `target`;
     * - recursively, build `set` patches and the children of `stack`, `row`, `column` and `loupe`.
     */
    internal fun remapIdReferences(
        json: JsonObject,
        node: (String) -> String? = { null },
        slide: (String) -> String? = { null },
    ): JsonObject {
        fun JsonElement.renamed(rename: (String) -> String?): JsonElement {
            val id = (this as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return this
            return rename(id)?.let(::JsonPrimitive) ?: this
        }
        fun JsonElement.inObject(transform: (JsonObject) -> JsonObject): JsonElement = (this as? JsonObject)?.let(transform) ?: this
        fun JsonElement.eachObject(transform: (JsonObject) -> JsonObject): JsonElement =
            (this as? JsonArray)?.let { array -> JsonArray(array.map { it.inObject(transform) }) } ?: this
        fun JsonObject.at(key: String, transform: (JsonElement) -> JsonElement): JsonObject =
            get(key)?.let { JsonObject(this + (key to transform(it))) } ?: this
        fun JsonObject.ids(vararg keys: String, rename: (String) -> String?): JsonObject =
            keys.fold(this) { obj, key -> obj.at(key) { it.renamed(rename) } }
        val after: (String) -> String? = { value ->
            val id = value.substringBefore('#')
            node(id)?.let { it + value.substring(id.length) }
        }
        fun remap(obj: JsonObject): JsonObject {
            val children: (JsonElement) -> JsonElement = { container ->
                container.inObject { c -> c.at("children") { list -> list.eachObject { remap(it) } } }
            }
            return obj.ids("id", rename = node)
                .at("connector") { it.inObject { c -> c.ids("from", "to", rename = node) } }
                .at("loupe") { children(it.inObject { l -> l.ids("target", rename = node) }) }
                .at("mark") { it.inObject { m -> m.ids("anchor", rename = node) } }
                .at("stack", children).at("row", children).at("column", children)
                .at("particles") { p ->
                    p.inObject { particles ->
                        particles.at("fields") { f -> f.eachObject { it.ids("target", rename = node) } }
                            .at("physics") { ph -> ph.inObject { it.at("bodies") { b -> b.eachObject { body -> body.ids("text", "node", rename = node) } } } }
                    }
                }
                .at("zoom") { it.inObject { z -> z.ids("target", rename = slide) } }
                .at("builds") { b -> b.eachObject { build -> build.ids("after", rename = after).at("set") { set -> set.inObject { remap(it) } } } }
        }
        return remap(json)
    }

    /**
     * Moves [slideId] one playing slide earlier (`direction < 0`) or later (`direction > 0`): it goes
     * just before the previous playing slide, or just after the next one, so skipped slides in
     * between keep their place. Returns `null` when the slide is already first or last.
     */
    fun moveSlideBy(document: DeckDocument, slideId: String, direction: Int): DeckDocument? {
        require(direction != 0) { "direction must not be 0" }
        val index = document.slides.indexOfFirst { it.id == slideId }
        require(index >= 0) { "Slide '$slideId' not found." }
        val anchor = if (direction < 0) {
            document.slides.take(index).lastOrNull { !it.skipped }
        } else {
            document.slides.drop(index + 1).firstOrNull { !it.skipped }
        } ?: return null
        return moveSlideNextTo(document, slideId, anchor.id, after = direction > 0)
    }

    /** Whether [moveSlideBy] can move [slideId] in [direction]. */
    fun canMoveSlideBy(document: DeckDocument, slideId: String, direction: Int): Boolean {
        val index = document.slides.indexOfFirst { it.id == slideId }
        if (index < 0) return false
        return if (direction < 0) {
            document.slides.take(index).any { !it.skipped }
        } else {
            document.slides.drop(index + 1).any { !it.skipped }
        }
    }

    /**
     * Moves [slideId] to just before (or, with [after], just after) [anchorSlideId]. The zoom out of a
     * section stays on the slide that ends it (see [SectionZoomOuts]).
     */
    fun moveSlideNextTo(document: DeckDocument, slideId: String, anchorSlideId: String, after: Boolean): DeckDocument {
        if (slideId == anchorSlideId) return document
        val slide = document.slides.firstOrNull { it.id == slideId } ?: error("Slide '$slideId' not found.")
        val without = document.slides.filter { it.id != slideId }.toMutableList()
        val anchorIndex = without.indexOfFirst { it.id == anchorSlideId }
        require(anchorIndex >= 0) { "Slide '$anchorSlideId' not found." }
        without.add(if (after) anchorIndex + 1 else anchorIndex, slide)
        return SectionZoomOuts.follow(before = document, after = document.copy(slides = without), edited = slideId)
    }

    /** Whether [slideId] can be skipped: at least one other slide must still play. */
    fun canSkipSlide(document: DeckDocument, slideId: String): Boolean =
        document.slides.any { it.id != slideId && !it.skipped } && document.slides.any { it.id == slideId }

    /**
     * Sets `skipped` on [slideId]. Skipping the last slide that plays is refused. The zoom out of a
     * section goes to the slide that ends it now, and back (see [SectionZoomOuts]).
     */
    fun setSkipped(document: DeckDocument, slideId: String, skipped: Boolean): DeckDocument {
        if (skipped) require(canSkipSlide(document, slideId)) { "Cannot skip the last slide that plays." }
        val updated = DeckStructureEdits.updateSlide(document, slideId) { it.copy(skipped = skipped) }
        return SectionZoomOuts.follow(before = document, after = updated, edited = slideId)
    }

    /** Sets the slide's title; a blank [title] removes it, so Studio falls back to "Slide N". */
    fun setTitle(document: DeckDocument, slideId: String, title: String?): DeckDocument =
        DeckStructureEdits.updateSlide(document, slideId) { it.copy(title = title?.trim()?.takeIf(String::isNotEmpty)) }

    /** Sets the slide's background; `null` goes back to the theme's `background`. */
    fun setBackground(document: DeckDocument, slideId: String, background: Fill?): DeckDocument =
        DeckStructureEdits.updateSlide(document, slideId) { it.copy(background = background) }

    /** Sets the slide's palette to a key of the root `palettes`, or `null` for none. */
    fun setPalette(document: DeckDocument, slideId: String, palette: String?): DeckDocument {
        require(palette == null || palette in document.palettes) { "Unknown palette '$palette'." }
        return DeckStructureEdits.updateSlide(document, slideId) { it.copy(palette = palette) }
    }

    /** Sets [beat]'s `autoAdvanceMs`; `null` turns auto-advance off for that build step. */
    fun setBeatAutoAdvance(document: DeckDocument, slideId: String, beat: Int, autoAdvanceMs: Int?): DeckDocument =
        DeckStructureEdits.updateSlide(document, slideId) { slide ->
            require(beat in slide.beats.indices) { "Build step $beat is not on slide '$slideId'." }
            require(autoAdvanceMs == null || autoAdvanceMs >= 0) { "autoAdvanceMs must not be negative." }
            slide.copy(beats = slide.beats.toMutableList().apply { this[beat] = this[beat].copy(autoAdvanceMs = autoAdvanceMs) })
        }

    private fun nextCopyId(sourceId: String, usedIds: Set<String>): String {
        val stripped = sourceId.replace(Regex("-copy(?:-\\d+)?$"), "")
        val candidate = "$stripped-copy"
        if (candidate !in usedIds) return candidate
        return generateSequence(2) { it + 1 }.map { "$stripped-copy-$it" }.first { it !in usedIds }
    }
}
