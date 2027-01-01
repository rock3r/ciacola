package dev.sebastiano.ciacola.inspector.element

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.FontFamilySource
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.TextFontChange
import dev.sebastiano.ciacola.document.TextFormat
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.inspector.design.FontSheetTarget
import dev.sebastiano.ciacola.inspector.design.humanizeTokenKey
import dev.sebastiano.ciacola.inspector.design.pairRoleOfTypography
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive

/**
 * [doc] with the faces of the built-in font that [format] names, when the deck does not declare it yet.
 * The renderer draws only the fonts that a deck declares, so the text toolbar adds them in the same
 * undo step as the font. Returns [doc] itself for any other format or font.
 */
internal fun withBuiltInFontOf(doc: DeckDocument, format: TextFormat?): DeckDocument {
    val family = (format as? TextFormat.Font)?.value ?: return doc
    val added = DeckFontFamilyChoices.declarationsFor(family, FontFamilySource.BuiltIn, doc.fonts)
    return if (added.isEmpty()) doc else doc.copy(fonts = doc.fonts + added)
}

/**
 * Sets the font family of the selected text at the active build, or clears it back to the theme
 * default when [family] is `null`. The faces in [declare] (a built-in family the deck does not
 * declare yet) join the deck's fonts in the same undo step. The text keeps the weight that it shows, and
 * its own variable axes that the new font has too (see [TextFontChange]). The font list of the text
 * toolbar changes them in the same way.
 */
fun DocumentElementInspectorController.setTextFont(
    family: String?,
    declare: List<DeckFontDeclaration> = emptyList(),
): Boolean {
    val ids = targetsFor(null)
    if (ids.isEmpty() || activeSlide() == null) return false
    return applyMutation("Edit text font", useActiveGesture = false) { doc ->
        val fonts = doc.fonts + declare.filter { it !in doc.fonts }
        withFontOfTexts(if (fonts == doc.fonts) doc else doc.copy(fonts = fonts), ids, family)
    }
}

/** [doc] with the font of the texts [ids] set to [family] on the active build, or on every build with **All builds**. */
private fun DocumentElementInspectorController.withFontOfTexts(doc: DeckDocument, ids: List<String>, family: String?): DeckDocument {
    val slideId = activeSlide()?.id ?: return doc
    val slide = doc.slides.firstOrNull { it.id == slideId } ?: return doc
    val beat = activeBeat
    val allBuilds = editAllBuilds && beat > 0
    val roles = documentTextRoles(doc, stageThemeName(), drawnFontWeights, fontAxisCatalog)
    val patch = JsonMergePatch.nestedPatch(listOf("text", "font"), family?.let(::JsonPrimitive) ?: JsonNull)
    return ids.fold(doc) { acc, id ->
        val edited = DocumentThemeResolver.updateNodeInSlide(acc, slideId, id) { node ->
            // A word with a font of its own keeps it here. The text toolbar gives it the new font too.
            TextFontChange.setFont(
                node = node,
                family = family,
                beat = beat.takeUnless { allBuilds },
                anchorBeats = JsonMergePatch.referencedNodeAnchorBeats(slide, id),
                clearWords = false,
                roleAt = roles,
            )
        }
        growFrameAfterTextEdit(acc, edited, slideId, id, beat, allBuilds, patch)
    }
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
 * picks the role that Pair Fonts locks first, with [family], the font that the picker shows. A text
 * without a style has no font from the theme, so it picks no role.
 */
fun DocumentElementInspectorController.textFontSheetTarget(style: String?, family: String? = null): FontSheetTarget {
    val ids = targetsFor(null)
    return FontSheetTarget(
        pairRole = style?.let(::pairRoleOfTypography),
        applyLabel = { added -> "Add font “$added” to the text" },
        apply = if (ids.isEmpty()) null else { doc, added -> withFontOfTexts(doc, ids, added) },
        family = family,
    )
}
