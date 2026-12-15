package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.PopupProperties
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.FontOrigin
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.document.render.documentFontFile
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.formatInspectorNumber
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.IconActionButton
import org.jetbrains.jewel.ui.component.MenuScope
import org.jetbrains.jewel.ui.component.PopupMenu
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.separator
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Looks up a deck font family's face and its files, for the Deck fonts list of the Type tab. */
interface DeckFontFaces {
    /** [family]'s face as the renderer loads it, or `null` when the deck cannot load it. */
    fun fontFamily(family: String): FontFamily?

    /** The files on disk that [family]'s faces load from; empty for built-in and system fonts. */
    fun files(family: String): List<Path>

    companion object {
        val None: DeckFontFaces = object : DeckFontFaces {
            override fun fontFamily(family: String): FontFamily? = null

            override fun files(family: String): List<Path> = emptyList()
        }
    }
}

/**
 * [DeckFontFaces] backed by the renderer's shared font resolver for the document [document] returns
 * and the folder [deckDir] returns (the one that holds the `.deck.json`). Both are read on every
 * lookup, so the list follows font edits and deck switches.
 */
fun documentDeckFontFaces(document: () -> DeckDocument, deckDir: () -> Path?): DeckFontFaces = object : DeckFontFaces {
    override fun fontFamily(family: String): FontFamily? =
        createDocumentFontResolver(document(), deckDir()?.toString())?.resolveFamily(family)
            ?.takeIf { it.origin != FontOrigin.DefaultFallback }
            ?.fontFamily

    override fun files(family: String): List<Path> {
        val doc = document()
        val dir = deckDir()?.toString()
        return doc.fonts
            .filter { it.family == family && it.isBundled }
            .mapNotNull { decl -> decl.src?.let { documentFontFile(doc, dir, it)?.toPath() } }
            .distinct()
    }
}

/**
 * The Type tab's Deck fonts list: one row per family the deck declares, drawn in its own face. Each
 * row's info button opens a menu with the face's variable axes, where its file is, and the actions
 * to show the file and to remove the family from the deck. The list is hidden while the deck
 * declares no fonts: the Family picker above adds the first one.
 */
@Composable
internal fun ThemeDeckFontsSection(controller: DocumentThemeInspectorController) {
    val fonts by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.store.document.fonts } }
    val families = remember(fonts) { DeckFontFamilyChoices.declaredFamilies(fonts) }
    if (families.isEmpty()) return
    InspectorSection(title = "Deck fonts", testTag = "ciacola-doc-theme-deck-fonts-section") {
        for (family in families) DeckFontRow(controller, family, isSystem = fonts.any { it.family == family && it.system })
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeckFontRow(controller: DocumentThemeInspectorController, family: String, isSystem: Boolean) {
    val face = remember(controller.deckFontFaces, family) { controller.deckFontFaces.fontFamily(family) }
    var menuOpen by remember { mutableStateOf(false) }
    val tag = "ciacola-doc-theme-deck-font-$family"
    Row(
        modifier = Modifier.fillMaxWidth().height(InspectorTokens.RowHeight).testTag(tag),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = family,
            style = inspectorBodyStyle().let { if (face != null) it.copy(fontFamily = face) else it },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 6.dp).testTag("$tag-name"),
        )
        Box {
            IconActionButton(
                key = AllIconsKeys.General.Information,
                contentDescription = "About $family",
                onClick = { menuOpen = !menuOpen },
                modifier = Modifier.size(24.dp).testTag("$tag-info").clipDisabledFilter(),
                tooltip = { Text("Font details") },
            )
            if (menuOpen) {
                PopupMenu(
                    onDismissRequest = {
                        menuOpen = false
                        true
                    },
                    horizontalAlignment = Alignment.End,
                    popupProperties = PopupProperties(focusable = true),
                    modifier = Modifier.testTag("$tag-menu"),
                ) {
                    deckFontDetails(controller, family, isSystem, tag, close = { menuOpen = false })
                }
            }
        }
    }
}

private fun MenuScope.deckFontDetails(
    controller: DocumentThemeInspectorController,
    family: String,
    isSystem: Boolean,
    tag: String,
    close: () -> Unit,
) {
    val axes = FontAxes.editableAxes(controller.fontAxisCatalog.axesFor(family, italic = false))
    val files = controller.deckFontFaces.files(family)
    val axesLine = if (axes.isEmpty()) {
        "Static font"
    } else {
        axes.joinToString(", ") { "${FontAxes.displayName(it)} ${formatInspectorNumber(it.minValue.toDouble(), 0)}–${formatInspectorNumber(it.maxValue.toDouble(), 0)}" }
    }
    val sourceLine = when {
        isSystem -> "Installed on this computer"
        files.isNotEmpty() -> files.joinToString(", ") { it.fileName.toString() }
        else -> "Built into Ciacola"
    }
    detailLine(axesLine, "$tag-axes")
    detailLine(sourceLine, "$tag-source")
    separator()
    selectableItem(
        selected = false,
        enabled = files.isNotEmpty(),
        onClick = {
            close()
            files.firstOrNull()?.let(::revealInFileManager)
        },
    ) { Text(revealInFileManagerLabel(), style = inspectorBodyStyle(), modifier = Modifier.testTag("$tag-reveal")) }
    val inUse = controller.isDeckFontInUse(family)
    selectableItem(
        selected = false,
        enabled = !controller.store.isReadOnly && !inUse,
        onClick = {
            close()
            controller.removeDeckFont(family)
        },
    ) {
        Text(
            if (inUse) "Remove from deck (in use)" else "Remove from deck",
            style = inspectorBodyStyle(),
            modifier = Modifier.testTag("$tag-remove"),
        )
    }
}

private fun MenuScope.detailLine(text: String, tag: String) {
    passiveItem {
        Text(
            text = text,
            style = inspectorBodyStyle(),
            color = JewelTheme.globalColors.text.info,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 2.dp).testTag(tag),
        )
    }
}

private val osName: String = System.getProperty("os.name").orEmpty().lowercase()

/** The platform's name for showing a file in its folder. */
internal fun revealInFileManagerLabel(): String = when {
    "mac" in osName -> "Show in Finder"
    "win" in osName -> "Show in Explorer"
    else -> "Show in Files"
}

private fun revealInFileManager(file: Path) {
    if (!Desktop.isDesktopSupported() || !Files.exists(file)) return
    val desktop = Desktop.getDesktop()
    runCatching {
        when {
            desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR) -> desktop.browseFileDirectory(file.toFile())
            desktop.isSupported(Desktop.Action.OPEN) -> file.parent?.let { desktop.open(it.toFile()) }
        }
    }
}
