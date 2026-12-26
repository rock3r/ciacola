package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.FontSheetTarget
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.design.pairRoleOfTypography
import kotlinx.serialization.json.JsonElement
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
        label = "Edit text font",
        patches = ids.associateWith { patch },
        prepare = { doc -> doc.copy(fonts = doc.fonts + declare.filter { it !in doc.fonts }) },
    )
}

/** The name of "no text style" in the style menus. Such a text has the preset's body style, without the theme's own `body` values. */
internal const val NO_TEXT_STYLE = "None"

/** What the style menus show for a text with [style]. */
internal fun textStyleLabel(style: String?): String = style?.let(::humanizeTokenKey) ?: NO_TEXT_STYLE

/**
 * Writes [value] to `text.<field>` when a choice row picks [picked]. [shown] reads what the row
 * shows for a text, with the default of a value the deck leaves out (see [choiceTarget]). It goes to
 * the texts [ids], by default every selected one.
 */
internal fun <T> DocumentElementInspectorController.setTextChoice(
    field: String,
    value: JsonElement,
    picked: T,
    useActiveGesture: Boolean = false,
    ids: List<String> = targetsFor(null),
    shown: (TextPayload) -> T?,
): Boolean = applyPatchAtCurrentBeat(
    label = "Edit text ${InspectorDisplayNames.fieldWords(field)}",
    patch = JsonMergePatch.nestedPatch(listOf("text", field), value),
    useActiveGesture = useActiveGesture,
    at = choiceTarget(picked, ids) { it.text?.let(shown) },
)

/**
 * The target of Design → Text → Font for the font sheets: Add sets the selected text's font at the
 * active build, as [setTextFont] does. [style] is the text's typography role, which
 * picks the role that Pair Fonts locks first. A text without a style has no font from the theme, so
 * it picks no role.
 */
fun DocumentElementInspectorController.textFontSheetTarget(style: String?): FontSheetTarget {
    val ids = targetsFor(null)
    return FontSheetTarget(
        pairRole = style?.let(::pairRoleOfTypography),
        applyLabel = { family -> "Add font “$family” to the text" },
        apply = if (ids.isEmpty()) null else { doc, family ->
            val patch = JsonMergePatch.nestedPatch(listOf("text", "font"), JsonPrimitive(family))
            patchNodesTransform(ids.associateWith { patch })?.invoke(doc) ?: doc
        },
    )
}
