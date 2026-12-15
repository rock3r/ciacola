package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.JsonMergePatch
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * Sets the font family of the selected text at the active build, or clears it back to the theme
 * default when [family] is `null`. The faces in [declare] (a built-in family the deck does not
 * declare yet) join the deck's fonts in the same undo step.
 */
fun DocumentElementInspectorController.setTextFont(
    family: String?,
    declare: List<DeckFontDeclaration> = emptyList(),
): Boolean {
    val value = family?.let(::JsonPrimitive) ?: JsonNull
    if (declare.isEmpty()) return setTextProperty("font", value)
    val ids = targetsFor(null)
    if (ids.isEmpty()) return false
    val patch = JsonMergePatch.nestedPatch(listOf("text", "font"), value)
    return applyPatchesToNodes(
        label = "Edit text.font",
        patches = ids.associateWith { patch },
        prepare = { doc -> doc.copy(fonts = doc.fonts + declare.filter { it !in doc.fonts }) },
    )
}
