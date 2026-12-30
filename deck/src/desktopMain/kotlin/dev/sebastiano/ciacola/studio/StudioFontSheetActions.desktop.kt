package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.DeckFontFiles
import dev.sebastiano.ciacola.core.fonts.FontAxes
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontDeckEdit
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsException
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontsProgress
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamilies
import dev.sebastiano.ciacola.core.fonts.google.PreparedGoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsApplyPlan
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.render.DocumentFontFilesRevision
import dev.sebastiano.ciacola.inspector.design.FontSheetTarget
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** What a font sheet's footer or status strip shows about Add or Use Pairing. */
internal sealed interface FontSheetWork {
    data object Idle : FontSheetWork

    /** Getting [what] ready, with the download [progress] when there is one. */
    data class Working(val what: String, val progress: GoogleFontsProgress?) : FontSheetWork

    /** It failed with [message]. [offline] is true when the computer has no network. */
    data class Failed(val title: String, val message: String, val offline: Boolean) : FontSheetWork
}

/** The text of the quiet progress line for [work]. */
internal fun fontSheetProgressText(work: FontSheetWork.Working): String {
    val progress = work.progress
    return if (progress == null || progress.total <= 0) {
        "Adding ${work.what}…"
    } else {
        "Downloading ${progress.family}: ${progress.done} of ${progress.total} files"
    }
}

/** The faces of a family that Ciacola bundles, by the resolver's name rules; empty when it is not bundled. */
internal fun bundledFaces(family: String): List<DeckFontDeclaration> = BundledFontCatalog.AllBundled.filter {
    it.role != DeckFontDeclaration.ROLE_EMOJI && DeckFontFamilyChoices.sameFamily(it.family, family)
}

/**
 * Adds [family] to the deck and, when [target] has one, sets the picker's value to it, in one edit
 * that one undo removes. A Google Fonts family downloads first (off the UI thread), reporting
 * [onProgress]; a bundled family is declared from the bundled files. A declared family that needs files
 * ([files]) gets them the same way: the new faces replace its declaration, and a face that still loads
 * stays when the new files have none for it ([DeckFontFiles.withLoadingFaces]). Returns `false` when nothing
 * changed. Throws when the family cannot be fetched or the deck refuses the edit; nothing is
 * left in the deck folder then.
 */
internal suspend fun StudioFontSheets.addFamily(
    family: GoogleFontFamily,
    target: FontSheetTarget,
    onProgress: (GoogleFontsProgress) -> Unit,
    files: DeckFontFiles = DeckFontFiles.Complete,
): Boolean {
    val repairs = files.needsFiles(family.family)
    val label = target.applyLabel?.invoke(family.family)
        ?: if (repairs) "Add files for “${family.family}”" else "Add font “${family.family}”"
    val then: (DeckDocument) -> DeckDocument = { doc ->
        val complete = if (repairs) keepLoadingFaces(doc, family, files) else doc
        target.apply?.invoke(complete, family.family) ?: complete
    }
    val declared = DeckFontFamilyChoices.declaredFamilies(store.document.fonts)
    if (!repairs && DeckFontFamilyChoices.isDeclared(family.family, declared)) {
        val name = declared.first { DeckFontFamilyChoices.sameFamily(it, family.family) }
        return editOrThrow(label) { doc -> target.apply?.invoke(doc, name) ?: doc }
    }
    val bundled = bundledFaces(family.family)
    if (bundled.isNotEmpty()) {
        return editOrThrow(label) { doc ->
            val name = bundled.first().family
            val withFaces = if (repairs) {
                GoogleFontDeckEdit.apply(doc, mapOf(name to files.withLoadingFaces(name, bundled, family.weightRange)))
            } else {
                doc.copy(fonts = doc.fonts + bundled.filter { it !in doc.fonts })
            }
            target.apply?.invoke(withFaces, name) ?: withFaces
        }
    }
    val source = checkNotNull(source) { "Google Fonts are not available for this deck." }
    var prepared: PreparedGoogleFontFamily? = null
    var done = false
    try {
        // An interrupt stops a download when the sheet closes.
        runInterruptible(Dispatchers.IO) { prepared = source.prepare(family, onProgress) }
        val committed = checkNotNull(prepared).commit(store, label, then)
        // The deck can already name exactly these files, which were gone: it stays the same and needs them.
        done = committed || repairs
        if (repairs) DocumentFontFilesRevision.filesChanged()
        return done
    } finally {
        if (!done) prepared?.discard()
    }
}

/** The weights of the family's variable files, or `null` when it has none. */
private val GoogleFontFamily.weightRange: IntRange?
    get() = axis(FontAxes.WEIGHT)?.let { it.minWeightInt..it.maxWeightInt }

/** [document], whose [family] has new files, with the faces of [files] that still load and have weights that the new files lack. */
private fun keepLoadingFaces(document: DeckDocument, family: GoogleFontFamily, files: DeckFontFiles): DeckDocument {
    val added = document.fonts.filter { DeckFontFamilyChoices.sameFamily(it.family, family.family) }
    val faces = files.withLoadingFaces(family.family, added, family.weightRange)
    return if (faces.size == added.size) document else document.copy(fonts = document.fonts - added.toSet() + faces)
}

/**
 * The new faces of each family in [added], with those of [files] that still load and have weights that the
 * new ones lack. Use Pairing declares these, and the previews of Pair Fonts draw with them.
 */
internal fun StudioFontSheets.facesWithLoadingOnes(
    added: Map<String, List<DeckFontDeclaration>>,
    files: DeckFontFiles,
): Map<String, List<DeckFontDeclaration>> =
    added.mapValues { (family, faces) -> files.withLoadingFaces(family, faces, pairing.catalog.family(family)?.weightRange) }

/**
 * Sets the fonts in [roles] (Display, Body and Code, or some of them) in the theme the sheets edit, in one edit
 * named `Use font pairing`, with the theme when the deck has more than one. Google Fonts families download first, reporting [onProgress]; bundled
 * families are declared from the bundled files. A declared family that needs files gets them the same way,
 * as in [addFamily]. Throws when a family cannot be fetched or the deck
 * refuses the edit; nothing is left in the deck folder then.
 */
internal suspend fun StudioFontSheets.usePairing(
    roles: Map<FontRole, String>,
    onProgress: (GoogleFontsProgress) -> Unit,
): Boolean {
    val declared = DeckFontFamilyChoices.declaredFamilies(store.document.fonts)
    val files = loadFontFiles()
    val plan = withContext(Dispatchers.Default) { PairFontsApplyPlan.of(roles, declared, pairing.catalog, files.incomplete) }
    val theme = themeName
    var prepared: PreparedGoogleFontFamilies? = null
    var done = false
    try {
        if (plan.download.isNotEmpty()) {
            val source = checkNotNull(source) { "Google Fonts are not available for this deck." }
            runInterruptible(Dispatchers.IO) { prepared = source.prepareFamilies(plan.download, onProgress) }
        }
        val declarations = facesWithLoadingOnes(plan.builtIn + prepared?.declarations.orEmpty(), files)
        val label = DocumentThemeResolver.themeEditLabel(store.document, theme, USE_PAIRING_LABEL)
        val committed = editOrThrow(label) { doc -> usePairingEdit(doc, declarations, plan.roles, theme, fontAxisCatalog) }
        val repairs = declarations.keys.any(files::needsFiles)
        // The deck can already name exactly these files and use these fonts: it stays the same and needs the files.
        done = committed || repairs
        if (repairs) DocumentFontFilesRevision.filesChanged()
        return done
    } finally {
        if (!done) prepared?.discard()
    }
}

/**
 * The edit that Use Pairing makes: [declarations] added and [roles] set in the theme [themeName].
 * A deck with no `themes` entry draws with an implicit theme; this writes that theme out first, in
 * the same edit, so one undo takes both back. [catalog] knows the axes of the deck's fonts.
 */
internal fun usePairingEdit(
    document: DeckDocument,
    declarations: Map<String, List<DeckFontDeclaration>>,
    roles: Map<FontRole, String>,
    themeName: String,
    catalog: FontAxisCatalog = FontAxisCatalog.Empty,
): DeckDocument = GoogleFontDeckEdit.apply(DocumentThemeResolver.withConcreteTheme(document, themeName), declarations, roles, themeName, catalog)

/** The undo label of Use Pairing. */
internal const val USE_PAIRING_LABEL: String = "Use font pairing"

private fun StudioFontSheets.editOrThrow(label: String, edit: (DeckDocument) -> DeckDocument): Boolean {
    val before = store.committedDocument
    val after = try {
        edit(before)
    } catch (error: IllegalArgumentException) {
        throw GoogleFontsException(GoogleFontsException.Reason.Rejected, error.message ?: "The fonts cannot be applied to this deck.", error)
    }
    if (after == before) return false
    if (!store.edit(label, edit)) {
        val reason = store.lastRejectedEditErrors.firstOrNull()?.message ?: "the deck is read-only or the result would not load"
        throw GoogleFontsException(GoogleFontsException.Reason.Rejected, "The deck did not accept the fonts: $reason")
    }
    return true
}

/**
 * Runs [block] for a sheet: [onWork] gets the progress, then [FontSheetWork.Idle] when it worked,
 * or [FontSheetWork.Failed] with a message for the author. Returns whether [block] worked.
 */
internal suspend fun StudioFontSheets.runSheetWork(
    what: String,
    failureTitle: String,
    onWork: (FontSheetWork) -> Unit,
    block: suspend ((GoogleFontsProgress) -> Unit) -> Unit,
): Boolean {
    onWork(FontSheetWork.Working(what, null))
    return try {
        block { progress -> onWork(FontSheetWork.Working(what, progress)) }
        onWork(FontSheetWork.Idle)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        val offline = withContext(Dispatchers.IO) { source?.isOffline() == true }
        val message = when {
            offline -> "This computer is offline. Connect to the internet and try again."
            error is GoogleFontsException -> error.message ?: "The fonts could not be added."
            else -> error.message ?: error.javaClass.simpleName
        }
        onWork(FontSheetWork.Failed(failureTitle, message, offline))
        false
    }
}
