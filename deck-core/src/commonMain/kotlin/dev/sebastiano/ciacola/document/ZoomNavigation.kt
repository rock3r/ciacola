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
     * [doc] with every reprise slide filled in from its hub (see [resolveReprise]); [doc] itself
     * when it has none, so callers can memoize on identity.
     */
    fun resolveReprises(doc: DeckDocument): DeckDocument {
        if (doc.slides.none { it.reprise != null }) return doc
        val byId = doc.slides.associateBy { it.id }
        return doc.copy(slides = doc.slides.map { resolveReprise(it, byId) })
    }

    /**
     * A reprise shows its hub's nodes as they rest on the hub's last beat (without builds, so it
     * has a single settled beat), with [SlideSpec.overrides] merged onto them by id, under its own
     * id, notes and transition. Background and palette come from the hub unless the reprise sets
     * them. An unknown hub or a reprise of a reprise leaves the slide as it is (lint flags both).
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
        )
    }

    private fun settle(raw: NodeSpec, beat: Int, overrides: Map<String, JsonObject>): NodeSpec? {
        if (!JsonMergePatch.isNodePresentAtBeat(raw, beat)) return null
        val resolved = JsonMergePatch.resolveNodeAtBeat(raw, beat)
        fun kids(list: List<NodeSpec>) = list.mapNotNull { settle(it, beat, overrides) }
        var node = resolved.copy(
            builds = emptyList(),
            stack = resolved.stack?.let { it.copy(children = kids(raw.stack?.children ?: it.children)) },
            row = resolved.row?.let { it.copy(children = kids(raw.row?.children ?: it.children)) },
            column = resolved.column?.let { it.copy(children = kids(raw.column?.children ?: it.children)) },
            loupe = resolved.loupe?.let { it.copy(children = kids(raw.loupe?.children ?: it.children)) },
        )
        val patch = overrides[node.id]
        if (patch != null) {
            val json = JsonMergePatch.strictJson.encodeToJsonElement(NodeSpec.serializer(), node)
            node = runCatching {
                JsonMergePatch.strictJson.decodeFromJsonElement(NodeSpec.serializer(), JsonMergePatch.apply(json, patch))
            }.getOrDefault(node)
        }
        return node
    }

    /** The zoom node [id] on [slide] (at any depth), or `null`. */
    fun zoomNode(slide: SlideSpec, id: String?): NodeSpec? {
        if (id == null) return null
        fun find(nodes: List<NodeSpec>): NodeSpec? {
            for (n in nodes) {
                if (n.id == id && n.zoom != null) return n
                find(n.children)?.let { return it }
            }
            return null
        }
        return find(slide.nodes)
    }

    private fun titleOf(slide: SlideSpec?, fallbackId: String): String =
        slide?.title?.trim()?.takeIf { it.isNotEmpty() } ?: fallbackId

    /** Overview badge for a reprise slide: "Return to <hub title>", or `null` for other slides. */
    fun repriseBadge(slide: SlideSpec, slidesById: Map<String, SlideSpec>): String? {
        val hubId = slide.reprise ?: return null
        return "Return to ${titleOf(slidesById[hubId], hubId)}"
    }

    /**
     * Presenter line for a slide that leaves by a zoom transition into [next]: "Zooms into <target
     * title>" through the `via` node, or "Returns to <hub title>" for a zoom out. `null` otherwise.
     */
    fun departureLine(slide: SlideSpec, next: SlideSpec?, slidesById: Map<String, SlideSpec>): String? {
        val t = slide.transition?.takeIf { it.type == TransitionType.Zoom } ?: return null
        return if (t.direction?.trim().equals("out", ignoreCase = true)) {
            val hubId = next?.let { it.reprise ?: it.id } ?: return null
            "Returns to ${titleOf(slidesById[hubId], hubId)}"
        } else {
            val targetId = zoomNode(resolveReprise(slide, slidesById), t.via)?.zoom?.target ?: next?.id ?: return null
            "Zooms into ${titleOf(slidesById[targetId], targetId)}"
        }
    }
}
