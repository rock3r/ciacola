package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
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
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.FontOrigin
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.render.createDocumentFontResolver
import dev.sebastiano.ciacola.document.render.documentFontFile
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorTokens
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.formatInspectorNumber
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.studioStatusInks
import java.awt.Desktop
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Icon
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

    /** Whether the author can work with [files] in their folder. Not for a document: they are Studio's unpacked copies. */
    val canRevealFiles: Boolean get() = true

    /** Why text in [family] draws in another font, or `null` when the font loads. */
    fun problem(family: String): String? = null

    /** [family]'s license, or `null` when Ciacola cannot tell. It may read files: call it off the UI thread. */
    fun license(family: String): DeckFontLicense? = null

    companion object {
        val None: DeckFontFaces = object : DeckFontFaces {
            override fun fontFamily(family: String): FontFamily? = null

            override fun files(family: String): List<Path> = emptyList()
        }
    }
}

/**
 * [DeckFontFaces] backed by the renderer's shared font resolver for the document [document] returns
 * and the folder [deckDir] returns (the one that holds the `.deck.json`). [inDocument] says whether
 * the deck comes from a `.ciacola` document. All are read on every lookup, so the list follows font
 * edits and deck switches.
 */
fun documentDeckFontFaces(
    document: () -> DeckDocument,
    deckDir: () -> Path?,
    inDocument: () -> Boolean = { false },
): DeckFontFaces = object : DeckFontFaces {
    override val canRevealFiles: Boolean get() = !inDocument()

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

    override fun problem(family: String): String? {
        val doc = document()
        val resolved = createDocumentFontResolver(doc, deckDir()?.toString())?.resolveFamily(family) ?: return null
        val drawnIn = when (resolved.origin) {
            FontOrigin.Bundled, FontOrigin.System -> return null
            FontOrigin.FallbackToBundled -> resolved.resolvedFamilyName
            FontOrigin.DefaultFallback -> "the default font"
        }
        val cause = when {
            doc.fonts.any { it.family == family && it.system } -> "Not found on this computer"
            files(family).isEmpty() -> "Font file not found"
            else -> "The font file cannot be read"
        }
        return "$cause. Text uses $drawnIn."
    }

    override fun license(family: String): DeckFontLicense? =
        DeckFontLicense.find(family, files(family)) { GoogleFontsCatalogResource.catalog }
}

/**
 * The Type tab's Deck fonts list: one row per family the deck declares, drawn in its own face. Each
 * row's info button opens a popover with the face's variable axes, where its file is or why it does
 * not load, its license with a link to the license text, and the actions to show the file and to remove the family from
 * the deck. While the deck still uses the family, the popover says where, and Remove stays off. The list is hidden while the deck
 * declares no fonts: the Font picker above adds the first one.
 */
@Composable
internal fun ThemeDeckFontsSection(controller: DocumentThemeInspectorController) {
    val fonts by remember(controller) { derivedStateOf(structuralEqualityPolicy()) { controller.store.document.fonts } }
    val families = remember(fonts) { DeckFontFamilyChoices.declaredFamilies(fonts) }
    if (families.isEmpty()) return
    InspectorSection(title = "Deck fonts", testTag = "ciacola-doc-theme-deck-fonts-section") {
        for (family in families) DeckFontRow(controller, family, fonts)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun DeckFontRow(controller: DocumentThemeInspectorController, family: String, fonts: List<DeckFontDeclaration>) {
    val isSystem = fonts.any { it.family == family && it.system }
    // All the deck's fonts, because a family that does not load is drawn in its fallback.
    val face = remember(controller.deckFontFaces, family, fonts) { controller.deckFontFaces.fontFamily(family) }
    var menuOpen by remember { mutableStateOf(false) }
    // The license may read a file or the offline Google Fonts catalog, so it loads off the UI thread.
    val license by produceState<DeckFontLicense?>(null, controller.deckFontFaces, family, menuOpen, isSystem) {
        value = if (menuOpen && !isSystem) withContext(Dispatchers.IO) { controller.deckFontFaces.license(family) } else null
    }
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
                    deckFontDetails(controller, family, isSystem, license, tag, close = { menuOpen = false })
                }
            }
        }
    }
}

private fun MenuScope.deckFontDetails(
    controller: DocumentThemeInspectorController,
    family: String,
    isSystem: Boolean,
    license: DeckFontLicense?,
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
    val problem = controller.deckFontFaces.problem(family)
    val sourceLine = problem ?: when {
        isSystem -> "Installed on this computer"
        files.isNotEmpty() -> files.joinToString(", ") { it.fileName.toString() }
        else -> "Built into Ciacola"
    }
    // The axes of a font that does not load are not known.
    if (problem == null) detailLine(axesLine, "$tag-axes")
    detailLine(sourceLine, "$tag-source", warning = problem != null)
    if (license != null) {
        selectableItem(selected = false, onClick = {
            close()
            openExternalUrl(license.url)
        }) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(license.name, style = inspectorBodyStyle(), modifier = Modifier.testTag("$tag-license"))
                Icon(AllIconsKeys.Ide.External_link_arrow, contentDescription = "Opens in your browser")
            }
        }
    }
    separator()
    if (controller.deckFontFaces.canRevealFiles) {
        selectableItem(
            selected = false,
            enabled = files.isNotEmpty(),
            onClick = {
                close()
                files.firstOrNull()?.let(::revealInFileManager)
            },
        ) { Text(revealInFileManagerLabel(), style = inspectorBodyStyle(), modifier = Modifier.testTag("$tag-reveal")) }
    }
    val inUse = controller.isDeckFontInUse(family)
    deckFontUseSummary(controller.store.document, family, inUse)?.let { uses ->
        detailLine(uses, "$tag-in-use", warning = true)
    }
    selectableItem(
        selected = false,
        enabled = !controller.store.isReadOnly && !inUse,
        onClick = {
            close()
            controller.removeDeckFont(family)
        },
    ) {
        Text(
            "Remove from deck",
            style = inspectorBodyStyle(),
            modifier = Modifier.testTag("$tag-remove"),
        )
    }
}

private fun MenuScope.detailLine(text: String, tag: String, warning: Boolean = false) {
    passiveItem {
        Text(
            text = text,
            style = inspectorBodyStyle(),
            color = if (warning) studioStatusInks(JewelTheme.isDark).warning else JewelTheme.globalColors.text.info,
            modifier = Modifier.widthIn(max = 300.dp).padding(horizontal = 4.dp, vertical = 2.dp).testTag(tag),
        )
    }
}

private val osName: String = System.getProperty("os.name").orEmpty().lowercase()

/** The platform's name for showing a file in its folder. */
fun revealInFileManagerLabel(): String = when {
    "mac" in osName -> "Show in Finder"
    "win" in osName -> "Show in Explorer"
    else -> "Show in Files"
}

/** Shows [file] in the file manager. Does nothing when it is not there or the system has no way to show it. */
fun revealInFileManager(file: Path) {
    if (!Desktop.isDesktopSupported() || !Files.exists(file)) return
    val desktop = Desktop.getDesktop()
    runCatching {
        when {
            desktop.isSupported(Desktop.Action.BROWSE_FILE_DIR) -> desktop.browseFileDirectory(file.toFile())
            desktop.isSupported(Desktop.Action.OPEN) -> file.parent?.let { desktop.open(it.toFile()) }
        }
    }
}
