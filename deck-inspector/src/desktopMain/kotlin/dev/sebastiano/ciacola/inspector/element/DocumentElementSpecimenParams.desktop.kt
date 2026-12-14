package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.ParamSpec
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive

// Declared specimen parameters of the selected specimens, as edits on [DocumentElementInspectorController].


fun DocumentElementInspectorController.setSpecimenFloatParam(
    spec: ParamSpec.FloatParam,
    rawValue: Float,
    useActiveGesture: Boolean = false,
    allBeats: Boolean = false,
    ids: List<String>? = null,
    onSlide: String? = null,
): Boolean = setSpecimenParamRaw(spec.name, JsonPrimitive(steppedFloatParam(spec, rawValue).toDouble()), useActiveGesture, allBeats, ids, onSlide)

fun DocumentElementInspectorController.setSpecimenIntParam(
    spec: ParamSpec.IntParam,
    rawValue: Int,
    useActiveGesture: Boolean = false,
    allBeats: Boolean = false,
    ids: List<String>? = null,
    onSlide: String? = null,
): Boolean = setSpecimenParamRaw(spec.name, JsonPrimitive(steppedIntParam(spec, rawValue)), useActiveGesture, allBeats, ids, onSlide)

fun DocumentElementInspectorController.setSpecimenBooleanParam(
    spec: ParamSpec.BooleanParam,
    value: Boolean,
    allBeats: Boolean = false,
): Boolean = setSpecimenParamRaw(spec.name, JsonPrimitive(value), useActiveGesture = false, allBeats = allBeats)

fun DocumentElementInspectorController.setSpecimenColorParam(
    spec: ParamSpec.ColorParam,
    colorTokenOrHex: String,
    useActiveGesture: Boolean = false,
    allBeats: Boolean = false,
): Boolean = setSpecimenParamRaw(spec.name, JsonPrimitive(colorTokenOrHex), useActiveGesture, allBeats)

fun DocumentElementInspectorController.setSpecimenChoiceParam(
    spec: ParamSpec.ChoiceParam,
    choice: String,
    allBeats: Boolean = false,
): Boolean = setSpecimenParamRaw(spec.name, JsonPrimitive(choice), useActiveGesture = false, allBeats = allBeats)

fun DocumentElementInspectorController.setSpecimenStringParam(
    spec: ParamSpec.StringParam,
    value: String,
    allBeats: Boolean = false,
): Boolean = setSpecimenParamRaw(spec.name, JsonPrimitive(value), useActiveGesture = false, allBeats = allBeats)

fun DocumentElementInspectorController.setSpecimenParamRaw(
    paramName: String,
    value: JsonElement,
    useActiveGesture: Boolean = false,
    allBeats: Boolean = false,
    // The specimens and slide to write to; by default, the selected ones. A field passes the ones it
    // showed, so an edit saved after the selection moves still goes to them.
    nodeIds: List<String>? = null,
    onSlide: String? = null,
): Boolean {
    val patch = JsonMergePatch.nestedPatch(listOf("specimen", "params", paramName), value)
    // Only selected specimens of the SAME ref as the primary share a parameter edit; another
    // specimen type never gains a foreign `specimen.params.<name>`.
    val ids = nodeIds ?: specimenPeerIds()
    if (ids.isEmpty()) return false
    if (!allBeats) return applyPatchesToNodes("Edit specimen.$paramName", ids.associateWith { patch }, useActiveGesture, onSlide)
    val slideId = onSlide ?: activeSlide()?.id ?: return false
    return applyMutation("Apply specimen.$paramName to all beats", useActiveGesture = false) { doc ->
        val slide = doc.slides.firstOrNull { it.id == slideId }
        ids.fold(doc) { acc, id ->
            val anchorBeats = slide?.let { JsonMergePatch.referencedNodeAnchorBeats(it, id) }.orEmpty()
            DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) {
                JsonMergePatch.applyToAllBeats(it, patch, anchorBeats)
            }
        }
    }
}

/** Selected node ids whose `specimen.ref` matches the primary selection's ref (primary first). */
internal fun DocumentElementInspectorController.specimenPeerIds(): List<String> {
    val slide = activeSlide() ?: return emptyList()
    val primaryRef = selectedBaseNode()?.specimen?.ref ?: return emptyList()
    return editTargetIds().filter { id -> DocumentThemeResolver.findNode(slide.nodes, id)?.specimen?.ref == primaryRef }
}

/** Resets a declared parameter on the selected specimens sharing the primary's `ref` only. */
fun DocumentElementInspectorController.resetSpecimenParam(paramName: String): Boolean {
    val ids = specimenPeerIds()
    if (ids.isEmpty()) return false
    return resetPropertyAtCurrentBeat("Reset specimen.$paramName", listOf("specimen", "params", paramName), nodeIds = ids)
}
