package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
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
import dev.sebastiano.ciacola.inspector.design.FontSheetTarget
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

/** What a font sheet's footer or status strip shows about Add or Use pairing. */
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
 * [onProgress]; a bundled family is declared from the bundled files. Returns `false` when the deck
 * did not change. Throws when the family cannot be fetched or the deck refuses the edit; nothing is
 * left in the deck folder then.
 */
internal suspend fun StudioFontSheets.addFamily(
    family: GoogleFontFamily,
    target: FontSheetTarget,
    onProgress: (GoogleFontsProgress) -> Unit,
): Boolean {
    val label = target.applyLabel?.invoke(family.family) ?: "Add font “${family.family}”"
    val then: (DeckDocument) -> DeckDocument = { doc -> target.apply?.invoke(doc, family.family) ?: doc }
    val declared = DeckFontFamilyChoices.declaredFamilies(store.document.fonts)
    if (DeckFontFamilyChoices.isDeclared(family.family, declared)) {
        val name = declared.first { DeckFontFamilyChoices.sameFamily(it, family.family) }
        return editOrThrow(label) { doc -> target.apply?.invoke(doc, name) ?: doc }
    }
    val bundled = bundledFaces(family.family)
    if (bundled.isNotEmpty()) {
        return editOrThrow(label) { doc ->
            val withFaces = doc.copy(fonts = doc.fonts + bundled.filter { it !in doc.fonts })
            target.apply?.invoke(withFaces, bundled.first().family) ?: withFaces
        }
    }
    val source = checkNotNull(source) { "Google Fonts are not available for this deck." }
    var prepared: PreparedGoogleFontFamily? = null
    var committed = false
    try {
        // An interrupt stops a download when the sheet closes.
        runInterruptible(Dispatchers.IO) { prepared = source.prepare(family, onProgress) }
        committed = checkNotNull(prepared).commit(store, label, then)
        return committed
    } finally {
        if (!committed) prepared?.discard()
    }
}

/**
 * Sets the fonts in [roles] (Display, Body and Code, or some of them) in the theme the sheets edit, in one edit
 * named `Use font pairing`. Google Fonts families download first, reporting [onProgress]; bundled
 * families are declared from the bundled files. Throws when a family cannot be fetched or the deck
 * refuses the edit; nothing is left in the deck folder then.
 */
internal suspend fun StudioFontSheets.usePairing(
    roles: Map<FontRole, String>,
    onProgress: (GoogleFontsProgress) -> Unit,
): Boolean {
    val declared = DeckFontFamilyChoices.declaredFamilies(store.document.fonts)
    val plan = withContext(Dispatchers.Default) { PairFontsApplyPlan.of(roles, declared, pairing.catalog) }
    val theme = themeName
    var prepared: PreparedGoogleFontFamilies? = null
    var committed = false
    try {
        if (plan.download.isNotEmpty()) {
            val source = checkNotNull(source) { "Google Fonts are not available for this deck." }
            runInterruptible(Dispatchers.IO) { prepared = source.prepareFamilies(plan.download, onProgress) }
        }
        val declarations = plan.builtIn + prepared?.declarations.orEmpty()
        committed = editOrThrow(USE_PAIRING_LABEL) { doc -> usePairingEdit(doc, declarations, plan.roles, theme, fontAxisCatalog) }
        return committed
    } finally {
        if (!committed) prepared?.discard()
    }
}

/**
 * The edit that Use pairing makes: [declarations] added and [roles] set in the theme [themeName].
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

/** The undo label of Use pairing. */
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
