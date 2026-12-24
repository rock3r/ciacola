package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.FontFamilySource
import dev.sebastiano.ciacola.core.fonts.InstalledFontFamilies
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator

/** The installed font families a font picker can offer. Tests provide a fixed list. */
val LocalInstalledFontFamilies = staticCompositionLocalOf { InstalledFontFamilies.System }

/**
 * The installed families from [LocalInstalledFontFamilies], read off the UI thread. Empty until
 * the first read finishes.
 */
@Composable
fun rememberInstalledFontFamilies(): List<String> {
    val source = LocalInstalledFontFamilies.current
    var families by remember(source) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(source) {
        families = if (source === InstalledFontFamilies.System) withContext(Dispatchers.Default) { source.families() } else source.families()
    }
    return families
}

/**
 * The items of a font family picker, shared by the Deck Theme Type tab, the Design inspector's
 * Text section and the Font cycle list of the Animate inspector. In order:
 *
 * - the default entry, when [defaultLabel] is not `null`;
 * - `In this deck`: the families the deck declares, plus [current] when the deck does not declare it;
 * - `Google Fonts`: one item that opens a search of the Google Fonts catalog, when
 *   [onBrowseGoogleFonts] is not `null`, labelled [browseGoogleFontsLabel]. The catalog holds too
 *   many families for a menu, so the caller shows the search in its own popup or sheet and embeds
 *   the family the author picks there. [onPairFonts] adds `Pair fonts…`, which opens the Pair
 *   Fonts sheet. The group comes before the long groups, so it is in view when the menu opens;
 * - `Built-in`: the bundled families the deck does not declare yet;
 * - `Installed`: the families in [installedFamilies] that the deck does not declare and Ciacola
 *   does not bundle. A caller that passes no installed families shows no such group.
 *
 * With [mixed], the edited texts have different fonts and [current] is only the first one's: no item is
 * selected, and each one can be picked.
 *
 * A family in [taken] (such as one another Font cycle entry holds) is listed but disabled.
 * [onPick] gets the family, or `null` for the default entry, and the [FontFamilySource] it comes
 * from: the caller then adds [DeckFontFamilyChoices.declarationsFor] to the deck in the same undo
 * step. A new source joins as one more group here.
 */
fun MenuScope.fontFamilyItems(
    defaultLabel: String?,
    current: String?,
    declaredFamilies: List<String>,
    onPick: (family: String?, source: FontFamilySource) -> Unit,
    tagPrefix: String,
    installedFamilies: List<String> = emptyList(),
    taken: Collection<String> = emptyList(),
    onBrowseGoogleFonts: (() -> Unit)? = null,
    browseGoogleFontsLabel: String = "Search Google Fonts…",
    onPairFonts: (() -> Unit)? = null,
    mixed: Boolean = false,
) {
    fun isTaken(family: String) = family != current && taken.any { DeckFontFamilyChoices.sameFamily(it, family) }
    var needsSeparator = false
    if (defaultLabel != null) {
        selectableItem(selected = !mixed && current == null, onClick = { if (mixed || current != null) onPick(null, FontFamilySource.Deck) }) {
            Text(defaultLabel, style = inspectorBodyStyle(), modifier = Modifier.testTag("$tagPrefix-default"))
        }
        needsSeparator = true
    }

    fun group(title: String, families: List<String>, source: FontFamilySource, tag: String) {
        if (families.isEmpty()) return
        if (needsSeparator) separator()
        needsSeparator = true
        fontGroupHeader(title)
        for (family in families) {
            selectableItem(
                selected = !mixed && current == family,
                enabled = !isTaken(family),
                onClick = { if (mixed || current != family) onPick(family, source) },
            ) {
                Text(family, style = inspectorBodyStyle(), modifier = Modifier.testTag("$tagPrefix-$tag-$family"))
            }
        }
    }

    val inDeck = DeckFontFamilyChoices.choices(declaredFamilies, listOfNotNull(current))
    group("In this deck", inDeck, FontFamilySource.Deck, "deck")
    if (onBrowseGoogleFonts != null || onPairFonts != null) {
        if (needsSeparator) separator()
        needsSeparator = true
        fontGroupHeader("Google Fonts")
        if (onBrowseGoogleFonts != null) {
            selectableItem(selected = false, onClick = onBrowseGoogleFonts) {
                Text(browseGoogleFontsLabel, style = inspectorBodyStyle(), modifier = Modifier.testTag("$tagPrefix-google"))
            }
        }
        if (onPairFonts != null) {
            selectableItem(selected = false, onClick = onPairFonts) {
                Text("Pair fonts…", style = inspectorBodyStyle(), modifier = Modifier.testTag("$tagPrefix-pair"))
            }
        }
    }
    group("Built-in", DeckFontFamilyChoices.builtInFamilies(inDeck), FontFamilySource.BuiltIn, "builtin")
    group("Installed", DeckFontFamilyChoices.installedFamilies(installedFamilies, inDeck), FontFamilySource.Installed, "installed")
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
