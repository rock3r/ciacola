package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonObject

/**
 * The document change that [DocumentElementInspectorController.applyPatchesToNodes] makes, without
 * making it: [prepare], then each patch on its node at the active build (or [at]). `null` when there
 * is nothing to patch, so a caller can fold the change into an edit of its own, in one undo step.
 */
fun DocumentElementInspectorController.patchNodesTransform(
    patches: Map<String, JsonObject>,
    at: NodeEditTarget? = null,
    prepare: (DeckDocument) -> DeckDocument = { it },
): ((DeckDocument) -> DeckDocument)? {
    if (patches.isEmpty()) return null
    val slideId = at?.slideId ?: activeSlide()?.id ?: return null
    val beat = at?.beat ?: activeBeat
    val allBuilds = at?.allBuilds ?: (editAllBuilds && beat > 0)
    return { doc ->
        val slide = doc.slides.firstOrNull { it.id == slideId }
        patches.entries.fold(prepare(doc)) { acc, (id, patch) ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
                when {
                    !isPatchCompatible(node, patch.keys) -> node
                    allBuilds -> JsonMergePatch.applyToAllBeats(node, patch, anchorBeats)
                    else -> JsonMergePatch.applyEditAtBeat(node, beat, patch, anchorBeats)
                }
            }
        }
    }
}

/**
 * Multi-selection guard: a patch touching a payload key (`text`, `shape`, `specimen`, …) only
 * applies to nodes that already carry that payload, so mixed selections never gain a second payload.
 */
internal fun isPatchCompatible(node: NodeSpec, keys: Collection<String>): Boolean =
    keys.none { key -> key in PAYLOAD_KEYS && node.payloadKinds.none { it.payloadKey == key } }

private val PAYLOAD_KEYS: Set<String> = NodeKind.entries.mapTo(HashSet()) { it.payloadKey }
