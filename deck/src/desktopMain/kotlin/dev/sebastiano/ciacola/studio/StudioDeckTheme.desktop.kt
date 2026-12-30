package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.DeckEntry
import dev.sebastiano.ciacola.decks.DECKS_DIR_SYSTEM_PROPERTY
import dev.sebastiano.ciacola.decks.DeckSource
import dev.sebastiano.ciacola.decks.resolveDeckSource
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.isSameFile
import java.nio.file.Path

/**
 * The key under which `session.json` stores what Studio remembers for [deck]: its theme, slide and
 * Build Step.
 *
 * It is the id for a deck of the [catalog], also when Open… gave the path of its file. Any other file
 * can have the same id as another deck, for example a copy of it. So its key is its path. A path is
 * never equal to an id, because an id has no path separator.
 */
internal fun sessionKeyFor(
    deck: DeckEntry,
    catalog: List<DeckEntry> = DeckCatalog.entries,
    decksDirProperty: String? = System.getProperty(DECKS_DIR_SYSTEM_PROPERTY),
): String {
    val path = deck.externalFilePath?.trim()?.takeIf { it.isNotEmpty() } ?: return deck.id
    val file = Path.of(path).toAbsolutePath().normalize()
    val isInCatalog = catalog.any { entry ->
        val listed = if (entry.id == deck.id) resolveDeckSource(entry, decksDirProperty) as? DeckSource.File else null
        listed != null && isSameFile(listed.file, file)
    }
    return if (isInCatalog) deck.id else file.toString()
}

/** The theme that the open deck shows, and the controller that picks and edits it. */
internal class StudioDeckTheme(val name: String, val controller: DocumentThemeInspectorController)

/**
 * The theme of the deck in [store]. The author's pick belongs to [deckKey] (see [sessionKeyFor]): it stays
 * when the same deck reloads or opens again, and never reaches another deck, also not one with the same id.
 * Without a pick, the deck shows its `defaultTheme`, also after an undo or an outside edit changes it. The
 * default stands in for a picked theme that is gone, until that theme is back.
 */
@Composable
internal fun rememberStudioDeckTheme(
    rootStoryboardDir: Path,
    deckKey: String,
    store: DeckDocumentStore,
    envTheme: String? = System.getenv("CIACOLA_THEME"),
): StudioDeckTheme {
    val document = store.document
    var pickedName by remember(deckKey) { mutableStateOf<String?>(null) }
    // The names and not the themes: a colour drag must not read `session.json` again.
    val themeNames = document.themes.keys.toList()
    val storedName = remember(rootStoryboardDir, deckKey, themeNames, document.defaultTheme) {
        lazy { resolveSelectedThemeForDeck(rootStoryboardDir, deckKey, document, envTheme) }
    }
    val name = pickedName?.takeIf { it in themeNames } ?: storedName.value
    val controller = remember(store, deckKey) {
        createDeckThemeController(store, rootStoryboardDir, deckKey, name, onPicked = { pickedName = it })
    }
    LaunchedEffect(controller, name) { controller.activeThemeName = name }
    return StudioDeckTheme(name, controller)
}
