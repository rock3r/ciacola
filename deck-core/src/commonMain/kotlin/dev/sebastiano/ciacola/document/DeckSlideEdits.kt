package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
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
 * - [retargetedZooms]: `slideId/nodeId` of zoom nodes that showed the deleted slide. They now show
 *   the slide that took its place.
 * - [orphanedZooms]: zoom nodes that showed the deleted slide when no slide follows it. Lint reports
 *   them (`ZOOM_TARGET_UNKNOWN`).
 * - [removedLoopKeys]: the deleted slide's keys in `loopPeriodsMs` and `loopConfigs`.
 * - [relinkedMagicMove]: `(previous, next)` when the slide before the deleted one leaves with Magic
 *   Move: it now morphs into `next` (or into nothing, when `next` is `null`).
 */
@Immutable
data class SlideDeleteReport(
    val slideId: String,
    val materializedReprises: List<String> = emptyList(),
    val retargetedZooms: List<String> = emptyList(),
    val orphanedZooms: List<String> = emptyList(),
    val removedLoopKeys: List<String> = emptyList(),
    val relinkedMagicMove: Pair<String, String?>? = null,
) {
    /** Whether anything else in the deck referred to the slide. */
    val hasReferences: Boolean
        get() = materializedReprises.isNotEmpty() || retargetedZooms.isNotEmpty() || orphanedZooms.isNotEmpty() ||
            removedLoopKeys.isNotEmpty() || relinkedMagicMove != null

    /** One plain sentence per change, for the confirmation toast. */
    fun describe(): List<String> = buildList {
        if (materializedReprises.isNotEmpty()) {
            add("${materializedReprises.size} reprise slide(s) now keep the hub's content as their own")
        }
        if (retargetedZooms.isNotEmpty()) add("${retargetedZooms.size} zoom(s) now show the next slide")
        if (orphanedZooms.isNotEmpty()) add("${orphanedZooms.size} zoom(s) have no slide to show")
        if (removedLoopKeys.isNotEmpty()) add("${removedLoopKeys.size} loop setting(s) removed")
        relinkedMagicMove?.let { (from, to) ->
            add(if (to != null) "Magic Move from '$from' now morphs into '$to'" else "Magic Move from '$from' has no next slide")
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
    ): SlideDeleteReport = deleteSlide(document, slideId, specimens).second

    /**
     * Turns the reprise [slide] into an ordinary slide that looks like the reprise does: the hub's
     * nodes as they rest on its last beat, on a single beat of its own.
     *
     * A resolved reprise keeps the hub's clip playback and particle simulation builds on their hub
     * beats and replays them as if resting on the hub's last beat (`settledFromBeat`, which is never
     * saved). An ordinary slide has no such field, and those beats would be out of its range. So
     * every kept build moves to beat 0, where the slide rests, in its original order, and every
     * specimen track (declared in [specimens] or overridden on the node) runs on beat 0 too. The
     * slide then settles into the same state, with the same builds and tracks applied.
     */
    fun materializeReprise(
        slide: SlideSpec,
        slidesById: Map<String, SlideSpec>,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    ): SlideSpec {
        val resolved = ZoomNavigation.resolveReprise(slide, slidesById)
        if (resolved.settledFromBeat == null) return slide
        fun rebase(node: NodeSpec): NodeSpec {
            val specimen = node.specimen?.let { payload ->
                val declared = specimens.find(payload.ref)?.tracks?.map { it.name }.orEmpty()
                val names = (declared + payload.tracks.keys).distinct()
                payload.copy(tracks = names.associateWith { (payload.tracks[it] ?: SpecimenTrackOverride()).copy(beat = 0) })
            }
            val rebased = node.copy(builds = node.builds.map { it.withBeat(0) }, specimen = specimen)
            return rebased.withChildren(rebased.children.map(::rebase))
        }
        return resolved.copy(
            reprise = null,
            overrides = emptyMap(),
            settledFromBeat = null,
            beats = listOf(resolved.beats.firstOrNull() ?: BeatSpec()),
            nodes = resolved.nodes.map(::rebase),
        )
    }

    /**
     * Removes [slideId] and fixes what pointed at it (see [SlideDeleteReport]): reprises of it are
     * turned into ordinary slides, zoom nodes that showed it show the slide that took its place, and
     * its loop keys go. A Magic Move into it from the previous slide is reported, not changed.
     */
    fun deleteSlide(
        document: DeckDocument,
        slideId: String,
        specimens: DeckSpecimenRegistry = DeckSpecimenRegistry.Empty,
    ): Pair<DeckDocument, SlideDeleteReport> {
        val index = document.slides.indexOfFirst { it.id == slideId }
        require(index >= 0) { "Slide '$slideId' not found." }
        require(canDeleteSlide(document, slideId)) { "Cannot delete the last slide that plays." }
        val deleted = document.slides[index]
        val byId = document.slides.associateBy { it.id }
        val replacement = document.slides.drop(index + 1).firstOrNull { !it.skipped && it.reprise != slideId }?.id
            ?: document.slides.drop(index + 1).firstOrNull()?.id

        val materialized = ArrayList<String>()
        val retargeted = ArrayList<String>()
        val orphaned = ArrayList<String>()
        val remaining = document.slides.filter { it.id != slideId }.map { slide ->
            val base = if (slide.reprise == slideId) {
                materialized += slide.id
                materializeReprise(slide, byId, specimens)
            } else {
                slide
            }
            fun retarget(node: NodeSpec): NodeSpec {
                val zoom = node.zoom
                val updated = if (zoom != null && zoom.target == slideId) {
                    if (replacement != null) {
                        retargeted += "${slide.id}/${node.id}"
                        node.copy(zoom = zoom.copy(target = replacement))
                    } else {
                        orphaned += "${slide.id}/${node.id}"
                        node
                    }
                } else {
                    node
                }
                return updated.withChildren(updated.children.map(::retarget))
            }
            base.copy(nodes = base.nodes.map(::retarget))
        }

        val prefix = "$slideId/"
        val removedKeys = (document.loopPeriodsMs.keys + document.loopConfigs.keys).filter { it.startsWith(prefix) }.distinct()

        val relinked = if (!deleted.skipped) {
            val previous = document.slides.take(index).lastOrNull { !it.skipped }
            if (previous?.transition?.type == TransitionType.MagicMove) {
                previous.id to document.slides.drop(index + 1).firstOrNull { !it.skipped }?.id
            } else {
                null
            }
        } else {
            null
        }

        val updated = document.copy(
            slides = remaining,
            loopPeriodsMs = document.loopPeriodsMs.filterKeys { !it.startsWith(prefix) },
            loopConfigs = document.loopConfigs.filterKeys { !it.startsWith(prefix) },
        )
        return updated to SlideDeleteReport(
            slideId = slideId,
            materializedReprises = materialized,
            retargetedZooms = retargeted,
            orphanedZooms = orphaned,
            removedLoopKeys = removedKeys,
            relinkedMagicMove = relinked,
        )
    }

    /**
     * Inserts a copy of [slideId] right after it and returns `(document, newSlideId)`.
     *
     * The copy and every node in it get fresh ids that no other slide uses (`<id>-copy`, then
     * `<id>-copy-2`, …), and references inside the slide (`after`, connector ends, loupe and
     * particle targets, the same references inside `change` patches, the transition's `via` and
     * text morphs) follow them. Magic Move `match`
     * keys are kept, so keyed nodes still morph with the neighbouring slides; nodes that paired by
     * `id` alone no longer do. The slide's loop settings are copied under the new ids.
     */
    fun duplicateSlide(document: DeckDocument, slideId: String): Pair<DeckDocument, String> {
        val index = document.slides.indexOfFirst { it.id == slideId }
        require(index >= 0) { "Slide '$slideId' not found." }
        val source = document.slides[index]
        val newSlideId = nextCopyId(slideId, document.slides.mapTo(HashSet()) { it.id })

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
            val moved = build.withAfter(remapAfter(build.after))
            return if (moved is Build.Change) moved.copy(set = remapPatchReferences(moved.set) { idMap[it] }) else moved
        }
        fun copyNode(node: NodeSpec): NodeSpec {
            val particles = node.particles?.let { p ->
                p.copy(
                    fields = p.fields.map { f -> f.copy(target = remap(f.target)) },
                    physics = p.physics?.let { ph ->
                        ph.copy(bodies = ph.bodies.map { b -> b.copy(text = remap(b.text), node = remap(b.node)) })
                    },
                )
            }
            val copied = node.copy(
                id = idMap.getValue(node.id),
                builds = node.builds.map(::copyBuild),
                connector = node.connector?.let { c -> c.copy(from = remap(c.from)!!, to = remap(c.to)!!) },
                loupe = node.loupe?.let { l -> l.copy(target = remap(l.target)!!) },
                particles = particles,
            )
            return copied.withChildren(node.children.map(::copyNode))
        }

        val copy = source.copy(
            id = newSlideId,
            nodes = source.nodes.map(::copyNode),
            transition = source.transition?.let { t ->
                t.copy(via = remap(t.via), text = t.text.mapKeys { (key, _) -> idMap[key] ?: key })
            },
        )

        fun copiedLoopKey(key: String): String? {
            if (!key.startsWith("$slideId/")) return null
            val rest = key.removePrefix("$slideId/")
            val nodeId = rest.substringBefore('/')
            val tail = rest.substring(nodeId.length)
            return "$newSlideId/${idMap[nodeId] ?: nodeId}$tail"
        }
        val loopPeriods = document.loopPeriodsMs + document.loopPeriodsMs.mapNotNull { (k, v) -> copiedLoopKey(k)?.let { it to v } }
        val loopConfigs = document.loopConfigs + document.loopConfigs.mapNotNull { (k, v) -> copiedLoopKey(k)?.let { it to v } }

        val slides = document.slides.toMutableList().apply { add(index + 1, copy) }
        return document.copy(slides = slides, loopPeriodsMs = loopPeriods, loopConfigs = loopConfigs) to newSlideId
    }

    /**
     * [patch] (a `change` build's merge patch on a node) with the node ids it names renamed by
     * [rename]: connector `from` / `to`, loupe `target`, particle field `target` and physics body
     * `text` / `node`. These are the same references [duplicateSlide] follows in a node's own
     * payloads. Ids [rename] maps to `null` stay as they are.
     */
    internal fun remapPatchReferences(patch: JsonObject, rename: (String) -> String?): JsonObject {
        fun renamed(element: JsonElement?): JsonElement? {
            val id = (element as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull ?: return element
            return rename(id)?.let(::JsonPrimitive) ?: element
        }
        fun JsonObject.withIds(vararg keys: String): JsonObject =
            JsonObject(mapValues { (key, value) -> if (key in keys) renamed(value) ?: value else value })
        fun JsonElement.objects(transform: (JsonObject) -> JsonObject): JsonElement =
            (this as? JsonArray)?.let { array -> JsonArray(array.map { (it as? JsonObject)?.let(transform) ?: it }) } ?: this
        return JsonObject(
            patch.mapValues { (key, value) ->
                val obj = value as? JsonObject ?: return@mapValues value
                when (key) {
                    "connector" -> obj.withIds("from", "to")
                    "loupe" -> obj.withIds("target")
                    "particles" -> JsonObject(
                        obj.mapValues { (pKey, pValue) ->
                            when (pKey) {
                                "fields" -> pValue.objects { it.withIds("target") }
                                "physics" -> (pValue as? JsonObject)?.let { physics ->
                                    JsonObject(physics.mapValues { (k, v) -> if (k == "bodies") v.objects { it.withIds("text", "node") } else v })
                                } ?: pValue
                                else -> pValue
                            }
                        },
                    )
                    else -> value
                }
            },
        )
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

    /** Moves [slideId] to just before (or, with [after], just after) [anchorSlideId]. */
    fun moveSlideNextTo(document: DeckDocument, slideId: String, anchorSlideId: String, after: Boolean): DeckDocument {
        if (slideId == anchorSlideId) return document
        val slide = document.slides.firstOrNull { it.id == slideId } ?: error("Slide '$slideId' not found.")
        val without = document.slides.filter { it.id != slideId }.toMutableList()
        val anchorIndex = without.indexOfFirst { it.id == anchorSlideId }
        require(anchorIndex >= 0) { "Slide '$anchorSlideId' not found." }
        without.add(if (after) anchorIndex + 1 else anchorIndex, slide)
        return document.copy(slides = without)
    }

    /** Whether [slideId] can be skipped: at least one other slide must still play. */
    fun canSkipSlide(document: DeckDocument, slideId: String): Boolean =
        document.slides.any { it.id != slideId && !it.skipped } && document.slides.any { it.id == slideId }

    /** Sets `skipped` on [slideId]. Skipping the last slide that plays is refused. */
    fun setSkipped(document: DeckDocument, slideId: String, skipped: Boolean): DeckDocument {
        if (skipped) require(canSkipSlide(document, slideId)) { "Cannot skip the last slide that plays." }
        return DeckStructureEdits.updateSlide(document, slideId) { it.copy(skipped = skipped) }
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
