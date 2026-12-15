package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator

/**
 * The items of a font family picker, shared by the Deck Theme Type tab and the Design inspector's
 * Text section: the default entry, then `In this deck` (the families the deck declares, plus
 * [current] when the deck does not declare it), then `Built-in` (the bundled families the deck does
 * not declare yet).
 *
 * [onPick] gets the family, or `null` for the default entry, and whether the family is built-in:
 * the caller then adds its faces to the deck in the same undo step.
 */
fun MenuScope.fontFamilyItems(
    defaultLabel: String,
    current: String?,
    declaredFamilies: List<String>,
    onPick: (family: String?, builtIn: Boolean) -> Unit,
    tagPrefix: String,
) {
    selectableItem(selected = current == null, onClick = { if (current != null) onPick(null, false) }) {
        Text(defaultLabel, style = inspectorBodyStyle(), modifier = Modifier.testTag("$tagPrefix-default"))
    }
    val inDeck = DeckFontFamilyChoices.choices(declaredFamilies, listOfNotNull(current))
    if (inDeck.isNotEmpty()) {
        separator()
        fontGroupHeader("In this deck")
        for (family in inDeck) {
            selectableItem(selected = current == family, onClick = { if (current != family) onPick(family, false) }) {
                Text(family, style = inspectorBodyStyle(), modifier = Modifier.testTag("$tagPrefix-deck-$family"))
            }
        }
    }
    val builtIn = DeckFontFamilyChoices.builtInFamilies(inDeck)
    if (builtIn.isNotEmpty()) {
        separator()
        fontGroupHeader("Built-in")
        for (family in builtIn) {
            selectableItem(selected = false, onClick = { onPick(family, true) }) {
                Text(family, style = inspectorBodyStyle(), modifier = Modifier.testTag("$tagPrefix-builtin-$family"))
            }
        }
    }
}

private fun MenuScope.fontGroupHeader(title: String) {
    passiveItem {
        Text(
            text = title,
            style = inspectorCaptionStyle(),
            fontWeight = FontWeight.SemiBold,
            color = JewelTheme.globalColors.text.info,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp),
        )
    }
}
