package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.ParamResolver
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.inspector.design.toHexString
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

// Declared specimen parameters of the selected specimens, as edits on [DocumentElementInspectorController].


fun DocumentElementInspectorController.setSpecimenFloatParam(
    spec: ParamSpec.FloatParam,
    rawValue: Float,
    useActiveGesture: Boolean = false,
    allBeats: Boolean = false,
    at: NodeEditTarget? = null,
): Boolean = setSpecimenParamRaw(spec.name, JsonPrimitive(steppedFloatParam(spec, rawValue).toDouble()), useActiveGesture, allBeats, at)

fun DocumentElementInspectorController.setSpecimenIntParam(
    spec: ParamSpec.IntParam,
    rawValue: Int,
    useActiveGesture: Boolean = false,
    allBeats: Boolean = false,
    at: NodeEditTarget? = null,
): Boolean = setSpecimenParamRaw(spec.name, JsonPrimitive(steppedIntParam(spec, rawValue)), useActiveGesture, allBeats, at)

fun DocumentElementInspectorController.setSpecimenBooleanParam(
    spec: ParamSpec.BooleanParam,
    value: Boolean,
    allBeats: Boolean = false,
): Boolean {
    val at = choiceTarget(value, specimenPeerIds()) { it.specimen?.let { s -> ParamResolver.resolve(spec, s.params[spec.name]).value } }
    return setSpecimenParamRaw(spec.name, JsonPrimitive(value), allBeats = allBeats, at = at.takeUnless { allBeats })
}

fun DocumentElementInspectorController.setSpecimenColorParam(
    spec: ParamSpec.ColorParam,
    colorTokenOrHex: String,
    useActiveGesture: Boolean = false,
    allBeats: Boolean = false,
): Boolean {
    val at = choiceTarget(colorTokenOrHex, specimenPeerIds()) { it.specimen?.let { s -> shownSpecimenColor(spec, s.params[spec.name]) } }
    return setSpecimenParamRaw(spec.name, JsonPrimitive(colorTokenOrHex), useActiveGesture, allBeats, at.takeUnless { allBeats })
}

/** What the colour row of [spec] shows for the stored value [raw]: a token or a hex colour. */
internal fun shownSpecimenColor(spec: ParamSpec.ColorParam, raw: JsonElement?): String =
    (raw as? JsonPrimitive)?.content ?: ParamResolver.resolve(spec, raw).value.toHexString()

/**
 * What the row of [spec] shows for the stored value [raw], to tell whether specimens differ. A missing
 * value is its default, and a hex colour is the same in any spelling.
 */
internal fun shownSpecimenParam(spec: ParamSpec<*>, raw: JsonElement?): Any? =
    if (spec is ParamSpec.ColorParam) {
        shownSpecimenColor(spec, raw).let { ParamResolver.parseHexColorOrNull(it) ?: it }
    } else {
        ParamResolver.resolve(spec, raw).value
    }

fun DocumentElementInspectorController.setSpecimenChoiceParam(
    spec: ParamSpec.ChoiceParam,
    choice: String,
    allBeats: Boolean = false,
): Boolean {
    val at = choiceTarget(choice, specimenPeerIds()) { it.specimen?.let { s -> ParamResolver.resolve(spec, s.params[spec.name]).value } }
    return setSpecimenParamRaw(spec.name, JsonPrimitive(choice), allBeats = allBeats, at = at.takeUnless { allBeats })
}

fun DocumentElementInspectorController.setSpecimenStringParam(
    spec: ParamSpec.StringParam,
    value: String,
    allBeats: Boolean = false,
    at: NodeEditTarget? = null,
): Boolean = setSpecimenParamRaw(spec.name, JsonPrimitive(value), useActiveGesture = false, allBeats = allBeats, at = at)

fun DocumentElementInspectorController.setSpecimenParamRaw(
    paramName: String,
    value: JsonElement,
    useActiveGesture: Boolean = false,
    allBeats: Boolean = false,
    // The specimens, slide and build to write to; by default, the selected ones on the active build.
    // A field passes the ones it showed, so an edit saved after the selection or build changes goes there.
    at: NodeEditTarget? = null,
): Boolean {
    val patch = JsonMergePatch.nestedPatch(listOf("specimen", "params", paramName), value)
    // Only selected specimens of the SAME ref as the shown one share a parameter edit; another
    // specimen type never gains a foreign `specimen.params.<name>`.
    val ids = at?.nodeIds ?: specimenPeerIds()
    if (ids.isEmpty()) return false
    val name = specimenParamWords(paramName)
    if (!allBeats) return applyPatchesToNodes("Edit $name", ids.associateWith { patch }, useActiveGesture, at)
    val slideId = at?.slideId ?: activeSlide()?.id ?: return false
    return applyMutation("Edit $name on all Build Steps", useActiveGesture = false) { doc ->
        val slide = doc.slides.firstOrNull { it.id == slideId }
        ids.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) {
                JsonMergePatch.applyToAllBeats(it, patch, anchorBeats)
            }
        }
    }
}

/**
 * Selected node ids on this build whose `specimen.ref` is the one the Parameters section shows: that
 * of the first present node, which is not the primary selection when that one is absent.
 */
internal fun DocumentElementInspectorController.specimenPeerIds(): List<String> {
    val ids = targetsFor(null)
    val shownRef = ids.firstOrNull()?.let(::shownSpecimenRef) ?: return emptyList()
    return ids.filter { shownSpecimenRef(it) == shownRef }
}

/** The `specimen.ref` that [nodeId] shows on the active build: a `change` build can set another one. */
private fun DocumentElementInspectorController.shownSpecimenRef(nodeId: String): String? {
    val node = activeSlide()?.let { DocumentThemeResolver.findNode(it.nodes, nodeId) } ?: return null
    return JsonMergePatch.resolveNodeAtBeat(node, activeBeat).specimen?.ref
}

/** Resets a declared parameter on the specimens in [specimenPeerIds] only. */
fun DocumentElementInspectorController.resetSpecimenParam(paramName: String): Boolean {
    val ids = specimenPeerIds()
    if (ids.isEmpty()) return false
    return resetPropertyAtCurrentBeat("Reset ${specimenParamWords(paramName)}", listOf("specimen", "params", paramName), nodeIds = ids)
}

/**
 * The name of specimen parameter [paramName] for an undo label: its declared label on the shown
 * specimen, else the key as words. Never `specimen.<key>` (#180).
 */
internal fun DocumentElementInspectorController.specimenParamWords(paramName: String): String {
    val ref = targetsFor(null).firstOrNull()?.let(::shownSpecimenRef)
    val declared = ref?.let { specimens.find(it)?.param(paramName)?.label }?.trim()?.takeIf { it.isNotEmpty() && it != paramName }
    return declared?.replaceFirstChar { it.lowercaseChar() } ?: InspectorDisplayNames.fieldWords(paramName)
}
