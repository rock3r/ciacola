package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.DeckFontFiles
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsPickerSource
import dev.sebastiano.ciacola.core.fonts.pairing.FontPairing
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsSuggester
import dev.sebastiano.ciacola.document.render.DocumentFontFilesRevision
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.documentFontFile
import dev.sebastiano.ciacola.document.render.documentFontFiles
import dev.sebastiano.ciacola.inspector.design.FontSheetLauncher
import dev.sebastiano.ciacola.inspector.design.FontSheetTarget
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import java.io.File
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Which font sheet is open, and the picker it came from. */
internal sealed interface FontSheetRequest {
    val target: FontSheetTarget

    /** Pair Fonts. [lock] is a family to lock first in a role, such as the row that Browse's `Pair…` came from. */
    data class Pair(override val target: FontSheetTarget, val lock: kotlin.Pair<FontRole, String>? = null) : FontSheetRequest

    /** Browse Google Fonts. */
    data class Browse(override val target: FontSheetTarget) : FontSheetRequest
}

/**
 * The Pair Fonts and Browse Google Fonts sheets (#39) of one Studio window: which one is open, and
 * what they need from the open deck. The Deck Theme Type tab and Design → Text → Font open them
 * through [FontSheetLauncher]; [StudioFontSheetHost] draws the open one as a modal dialog.
 *
 * The sheets reach the network only through the deck's [GoogleFontsPickerSource]
 * ([DocumentTimelineController.googleFonts]), so a test that sets a fake source runs offline.
 * When a sheet closes, the stage gets the keyboard, unless the Deck Theme dialog that opened the
 * sheet is still open: that dialog gets it back instead.
 */
@Stable
class StudioFontSheets internal constructor(private val workspace: StudioWorkspaceController) : FontSheetLauncher {
    internal var request: FontSheetRequest? by mutableStateOf(null)
        private set

    /** The folder that holds the open deck's `.deck.json`, or `null` for a deck that is not a file. */
    var deckDir: Path? by mutableStateOf(null)

    /** Where the open deck's fonts load from, for the previews. */
    var fontsDir: String? by mutableStateOf(null)

    /** Where the open deck's images load from, for the previews. */
    var assetsRootDir: String? by mutableStateOf(null)

    /** The pairing engine over the offline catalog. Built on first use, off the UI thread. */
    internal val pairing: FontPairing by lazy { FontPairing() }

    /** The suggester for the open deck: a family that only the deck embeds is measured from its file. */
    internal fun suggester(): PairFontsSuggester = PairFontsSuggester(pairing) { family -> localFontFile(family) }

    internal val source: GoogleFontsPickerSource?
        get() = workspace.timelineController.googleFonts

    internal val store get() = workspace.store

    val isOpen: Boolean
        get() = request != null

    override fun pairFonts(target: FontSheetTarget) = open(FontSheetRequest.Pair(target))

    override fun browseGoogleFonts(target: FontSheetTarget) = open(FontSheetRequest.Browse(target))

    /** Switches from Browse to Pair Fonts with [family] locked in [role], keeping the picker target. */
    internal fun pairFrom(target: FontSheetTarget, role: FontRole, family: String) =
        open(FontSheetRequest.Pair(target, role to family))

    internal fun open(next: FontSheetRequest) {
        request = next
    }

    /** Closes the open sheet: Esc, Cancel, a finished Use pairing or Add, or the window's close button. */
    fun close() {
        if (request == null) return
        request = null
        if (!workspace.themeSheetOpen) workspace.restoreStageFocusSettled()
    }

    /**
     * Closes the open sheet when another deck opens: the sheet belongs to the picker it came from. A
     * download stops and changes neither deck. This runs during composition, so it only asks for the
     * stage focus, which moves in the next frames.
     */
    internal fun closeForNewDeck() {
        if (request == null) return
        request = null
        if (!workspace.themeSheetOpen) workspace.stageFocusRequests++
    }

    /** The name of the theme the sheets edit: the one the Deck Theme dialog shows. */
    internal val themeName: String
        get() = workspace.themeController.activeThemeName

    /** The axes of the deck's fonts, as the Type tab reads them. */
    internal val fontAxisCatalog: FontAxisCatalog
        get() = workspace.themeController.fontAxisCatalog

    /** The deck's current Display, Body and Code fonts in [themeName]: its `title`, `body` and `code` roles. */
    internal fun currentRoleFamilies(): Map<FontRole, String> {
        val spec = DocumentThemeResolver.resolveThemeSpec(store.document, themeName)
        return mapOf(
            FontRole.Display to DocumentThemeResolver.resolveTypographyRole("title", spec).font,
            FontRole.Body to DocumentThemeResolver.resolveTypographyRole("body", spec).font,
            FontRole.Code to DocumentThemeResolver.resolveTypographyRole("code", spec).font,
        )
    }

    /** The slide and build the audition shows: the ones the inspector edits. */
    internal fun currentSlide(): kotlin.Pair<String?, Int> {
        val element = workspace.elementController
        val slide = element.activeSlide()
        return slide?.id to element.activeBeat.coerceIn(0, ((slide?.beats?.size ?: 1) - 1).coerceAtLeast(0))
    }

    /**
     * The render settings of a sheet preview: the deck's theme, specimens and font folders, plus the
     * app's font cache, so a candidate family renders before it is in the deck. Motion is off: the
     * previews are stills.
     */
    internal fun renderConfig(): DocumentRenderConfig = DocumentRenderConfig(
        themeName = themeName,
        specimens = workspace.timelineController.specimens,
        reducedMotion = true,
        assetsRootDir = assetsRootDir,
        fontsDir = fontsDir,
        extraFontDirs = listOfNotNull(source?.previewFontsDir?.toString()),
    )

    /** The declared families of the open deck that need font files. Looks at the files off the UI thread. */
    internal suspend fun loadFontFiles(): DeckFontFiles {
        val document = store.document
        val dir = fontsDir
        return withContext(Dispatchers.IO) { documentFontFiles(document, dir) }
    }

    private fun localFontFile(family: String): File? {
        val document = store.document
        val face = document.fonts.firstOrNull { DeckFontFamilyChoices.sameFamily(it.family, family) && !it.src.isNullOrBlank() && !it.italic }
            ?: return null
        return documentFontFile(document, fontsDir, face.src!!)
    }
}

/**
 * The declared families that need font files, for an open sheet. The files are looked at once, and again when
 * the deck's fonts change, never for each frame or row. Until the first look is done, every family counts as complete.
 */
@Composable
internal fun rememberDeckFontFiles(sheets: StudioFontSheets): DeckFontFiles {
    var files by remember(sheets) { mutableStateOf(DeckFontFiles.Complete) }
    val document = sheets.store.document
    LaunchedEffect(sheets, document.id, document.fonts, sheets.fontsDir, DocumentFontFilesRevision.current) {
        files = sheets.loadFontFiles()
    }
    return files
}

/** Draws the open font sheet, if any. Put it once in the Studio window, next to the Deck Theme dialog. */
@Composable
internal fun StudioFontSheetHost(sheets: StudioFontSheets) {
    when (val request = sheets.request) {
        is FontSheetRequest.Browse -> BrowseGoogleFontsSheet(sheets, request)
        is FontSheetRequest.Pair -> PairFontsSheet(sheets, request)
        null -> Unit
    }
}
