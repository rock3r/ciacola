package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject

/**
 * A `zoom` node: a thumbnail of slide [target] at its first or last settled [beat], drawn inside the
 * node's frame (fitted to the stage's aspect). A `zoom` transition with `via` naming the node flies
 * into the target. [background] `hub` drops the target's own background so the thumbnail blends
 * into the slide it sits on (PowerPoint's Zoom Background).
 */
@Immutable
@Serializable
data class ZoomPayload(
    val target: String,
    val beat: ZoomBeat = ZoomBeat.First,
    val background: ZoomBackground = ZoomBackground.Target,
    val border: StrokeSpec? = null,
)

@Serializable
enum class ZoomBeat {
    @SerialName("first") First,
    @SerialName("last") Last,
}

@Serializable
enum class ZoomBackground {
    @SerialName("target") Target,
    @SerialName("hub") Hub,
}

/** Reprise slides and zoom navigation helpers shared by rendering, planning and lint. */
object ZoomNavigation {

    /**
     * Whether [transition] is a zoom out. The direction is trimmed and compared without case, as the
     * validator and the renderer do.
     */
    fun isZoomOut(transition: TransitionSpec): Boolean =
        transition.type == TransitionType.Zoom && transition.direction?.trim().equals("out", ignoreCase = true)

    /**
     * [doc] with every reprise slide filled in from its hub (see [resolveReprise]); [doc] itself
     * when it has none, so callers can memoize on identity.
     */
    fun resolveReprises(doc: DeckDocument): DeckDocument {
        if (doc.slides.none { it.reprise != null }) return doc
        val byId = doc.slides.associateBy { it.id }
        return doc.copy(slides = doc.slides.map { resolveReprise(it, byId) })
    }

    /**
     * The slides of [doc] that play, in order, each with the steps the stage shows: a reprise has one,
     * whatever its `beats` list. Its nodes stay as written; [resolveReprises] fills them in.
     */
    fun playedSlides(doc: DeckDocument): List<SlideSpec> {
        val byId = doc.slides.associateBy { it.id }
        return doc.slides.filterNot { it.skipped }.map { if (it.reprise == null) it else it.copy(beats = resolveReprise(it, byId).beats) }
    }

    /**
     * A reprise shows its hub's nodes as they rest on the hub's last beat (without builds, so it
     * has a single settled beat), with [SlideSpec.overrides] merged onto them by id, under its own
     * id, notes and transition. Background and palette come from the hub unless the reprise sets
     * them. Its particle systems simulate with the hub's own nodes (see [SlideSpec.simulation]).
     * An unknown hub or a reprise of a reprise leaves the slide as it is (lint flags both).
     */
    fun resolveReprise(slide: SlideSpec, slidesById: Map<String, SlideSpec>): SlideSpec {
        val hub = slide.reprise?.let { slidesById[it] }?.takeIf { it.reprise == null } ?: return slide
        val last = hub.beats.lastIndex.coerceAtLeast(0)
        val nodes = hub.nodes.mapNotNull { settle(it, last, slide.overrides) }
        return slide.copy(
            nodes = nodes,
            background = slide.background ?: hub.background,
            palette = slide.palette ?: hub.palette,
            beats = listOf(slide.beats.firstOrNull() ?: BeatSpec()),
            settledFromBeat = last,
            // Slides without particles pay nothing for this.
            simulation = if (nodes.any(::holdsParticles)) {
                SimulationSource(hub.id, hub.nodes.map { simulated(it, last, slide.overrides) })
            } else {
                null
            },
        )
    }

    private fun holdsParticles(node: NodeSpec): Boolean = node.particles != null || node.children.any(::holdsParticles)

    /**
     * [raw] as the particle systems of a reprise read it: the hub's own node with its builds, with the
     * values of its override merged on. So an override wins for the values it names, and every other
     * value stays the one the hub simulates with. An override's `builds` do not count: when a system
     * appears is up to the hub.
     */
    private fun simulated(raw: NodeSpec, beat: Int, overrides: Map<String, JsonObject>): NodeSpec {
        if (overrides.isEmpty()) return raw
        val children = raw.children
        val newChildren = children.map { simulated(it, beat, overrides) }
        val node = if (newChildren == children) raw else raw.withChildren(newChildren)
        val patch = overrides[raw.id] ?: return node
        // As in [settle], an override does not bring back the lens of a loupe that has left.
        val lensGone = raw.kind == NodeKind.Loupe && !JsonMergePatch.isNodePresentAtBeat(raw, beat)
        return patched(node, JsonObject(if (lensGone) patch - setOf("builds", "loupe", "stack") else patch - "builds"))
    }

    /** [node] with [patch] merged on, or [node] itself when the result does not decode. */
    private fun patched(node: NodeSpec, patch: JsonObject): NodeSpec {
        val json = JsonMergePatch.strictJson.encodeToJsonElement(NodeSpec.serializer(), node)
        return runCatching {
            JsonMergePatch.strictJson.decodeFromJsonElement(NodeSpec.serializer(), JsonMergePatch.apply(json, patch))
        }.getOrDefault(node)
    }

    /**
     * The palette that [slide] of [document] is drawn with, or `null` for the theme's own colours: a
     * reprise without one takes its hub's, as [resolveReprise] does.
     */
    fun drawnPalette(slide: SlideSpec, document: DeckDocument): SlidePaletteSpec? {
        val hub = slide.reprise?.let { id -> document.slides.firstOrNull { it.id == id } }?.takeIf { it.reprise == null }
        return (slide.palette ?: hub?.palette)?.let { document.palettes[it] }
    }

    private fun settle(raw: NodeSpec, beat: Int, overrides: Map<String, JsonObject>): NodeSpec? {
        // A loupe's enter and exit drive only its lens: what is under it stays on the slide.
        val lensGone = !JsonMergePatch.isNodePresentAtBeat(raw, beat)
        if (lensGone && raw.kind != NodeKind.Loupe) return null
        // A `set` patch that does not decode is a load error (`SET_INVALID_PATCH`), so such a deck never
        // renders; validation still settles reprises, so keep the authored node instead of throwing.
        val resolved = try {
            JsonMergePatch.resolveNodeAtBeat(raw, beat)
        } catch (_: Exception) {
            raw
        }
        fun kids(list: List<NodeSpec>) = list.mapNotNull { settle(it, beat, overrides) }
        var node = resolved.copy(
            builds = settledStateBuilds(raw.builds, beat),
            stack = resolved.stack?.let { it.copy(children = kids(raw.stack?.children ?: it.children)) },
            row = resolved.row?.let { it.copy(children = kids(raw.row?.children ?: it.children)) },
            column = resolved.column?.let { it.copy(children = kids(raw.column?.children ?: it.children)) },
            loupe = resolved.loupe?.let { it.copy(children = kids(raw.loupe?.children ?: it.children)) },
        )
        if (lensGone) {
            // Without its lens a loupe draws its children like a stack (and never its repeat copies).
            node = node.copy(loupe = null, repeat = null, stack = ContainerPayload(children = node.children))
        }
        val patch = overrides[node.id]?.let { if (lensGone) JsonObject(it - "loupe") else it }
        return if (patch != null) patched(node, patch) else node
    }

    /**
     * The builds a reprise keeps, unchanged: clip playback and particle simulation builds up to
     * [beat]. Their state is a timeline (where a clip has got to, what a simulation has done), so
     * the renderers replay them as if resting on [beat] of the hub (see [SlideSpec.settledFromBeat])
     * rather than starting over. Enter, exit, emphasis and change builds are settled into the node.
     */
    private fun settledStateBuilds(builds: List<Build>, beat: Int): List<Build> =
        builds.filter { (it is Build.Playback || it is Build.Sim) && it.beat <= beat }

    /**
     * The top-level zoom node [id] on [slide], or `null`. A transition's `via` must be top level: a
     * nested node's frame is relative to its parent, so the zoom cannot fly through it (lint
     * ZOOM_VIA_UNKNOWN; the transition dissolves).
     */
    fun zoomNode(slide: SlideSpec, id: String?): NodeSpec? =
        id?.let { slide.nodes.firstOrNull { n -> n.id == it && n.zoom != null } }

    /**
     * [node], a zoom node of [slide], as the slide shows it when it leaves: on its last build step. A
     * change build can give it another target, and a zoom in flies into the one on screen then.
     */
    fun whenLeaving(slide: SlideSpec, node: NodeSpec): NodeSpec = try {
        JsonMergePatch.resolveNodeAtBeat(node, slide.beats.lastIndex.coerceAtLeast(0))
    } catch (_: Exception) {
        node // Its patch does not decode: reported as `SET_INVALID_PATCH`.
    }

    /**
     * Overview badge for a reprise slide: "Return to <hub>", or `null` for other slides. [slides] are
     * all slides of the deck, in order (see [slideLabel]).
     */
    fun repriseBadge(slide: SlideSpec, slides: List<SlideSpec>): String? {
        val hubId = slide.reprise ?: return null
        return "Return to ${slideLabel(slides, hubId)}"
    }

    /**
     * Presenter line for a slide that leaves by a zoom transition into [next]: "Zooms into
     * <target>" through the `via` node, or "Returns to <hub>" for a zoom out. `null` otherwise. [slides]
     * are all slides of the deck, in order (see [slideLabel]).
     */
    fun departureLine(slide: SlideSpec, next: SlideSpec?, slides: List<SlideSpec>): String? {
        val t = slide.transition?.takeIf { it.type == TransitionType.Zoom } ?: return null
        return if (isZoomOut(t)) {
            val hubId = next?.let { it.reprise ?: it.id } ?: return null
            "Returns to ${slideLabel(slides, hubId)}"
        } else {
            val shown = resolveReprise(slide, slides.associateBy { it.id })
            val targetId = zoomNode(shown, t.via)?.let { whenLeaving(shown, it) }?.zoom?.target ?: next?.id ?: return null
            "Zooms into ${slideLabel(slides, targetId)}"
        }
    }
}
