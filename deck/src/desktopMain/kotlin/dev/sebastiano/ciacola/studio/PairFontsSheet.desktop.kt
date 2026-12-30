package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.pairing.PairingKit
import dev.sebastiano.ciacola.core.fonts.pairing.PairingRegister
import dev.sebastiano.ciacola.core.fonts.sheets.FontSheetPreviewDocuments
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsState
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsSuggestions
import dev.sebastiano.ciacola.core.fonts.sheets.PairFontsSuggestionsKey
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.inspector.document.DocumentThemeResolver
import dev.sebastiano.ciacola.ui.InspectorChoiceControl
import dev.sebastiano.ciacola.ui.InspectorMenuComboBox
import dev.sebastiano.ciacola.ui.clipDisabledFilter
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.rememberGoogleFontsOffline
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.CheckboxRow
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.ToggleableIconActionButton
import org.jetbrains.jewel.ui.icons.AllIconsKeys

/** Size of the Pair Fonts sheet's window, title bar included. */
internal val PairFontsSheetSize = DpSize(900.dp, 640.dp)

/**
 * The Pair Fonts sheet (#39). The anchor bar holds the Display, Body and Code fonts, each with a
 * dropdown and a lock; one or two roles can be locked. The left column shows four suggested pairings
 * as small sample slides, with only the family names under them, and `Shuffle`, which shows four new
 * ones without the companions of earlier rounds. The right column shows the current slide in the
 * selected pairing. `Use pairing` downloads and embeds what the deck needs and sets the theme's
 * Display, Body and Code roles in one undo step. It leaves out a locked role that nobody changed.
 * After a change to a lock, the style range or Shuffle, the pairings on screen are old until the engine
 * answers. They stay visible, but nothing uses them: not `Use pairing`, a click on a card, or `Shuffle`.
 *
 * Every preview is drawn by the deck renderer. A candidate family comes from the app's font cache,
 * so nothing is written to the deck until `Use pairing`. Until a family is ready, its preview shows
 * the muted placeholder.
 */
@Composable
internal fun PairFontsSheet(sheets: StudioFontSheets, request: FontSheetRequest.Pair) {
    val initial = remember(request) {
        val current = sheets.currentRoleFamilies()
        val lock = request.lock
        if (lock != null) {
            PairFontsState.forChoice(current, lock.first, lock.second)
        } else {
            PairFontsState.forPicker(current, request.target.pairRole, request.target.family)
        }
    }
    var state by remember(request) { mutableStateOf(initial) }
    var suggestions by remember(request) { mutableStateOf<PairFontsSuggestions?>(null) }
    // The state that [suggestions] answer.
    var answered by remember(request) { mutableStateOf<PairFontsSuggestionsKey?>(null) }
    var faces by remember { mutableStateOf(emptyMap<String, List<DeckFontDeclaration>>()) }
    var work by remember { mutableStateOf<FontSheetWork>(FontSheetWork.Idle) }
    val scope = rememberCoroutineScope()
    val suggester = remember(sheets) { sheets.suggester() }
    // A deck with no themes entry draws with an implicit theme; the previews set fonts in a concrete copy of it.
    val document = DocumentThemeResolver.withConcreteTheme(sheets.store.document, sheets.themeName)
    val source = sheets.source

    val failure = work as? FontSheetWork.Failed
    val offline = rememberGoogleFontsOffline(source, failure, failedOffline = failure?.offline == true)
    // The candidates download through the font cache. Its HTTP client is built now, off the UI thread, so the first one does not wait for it.
    LaunchedEffect(source) { withContext(Dispatchers.IO) { source?.warmUpDownloads() } }
    // Locks, the style range and Shuffle change the suggestions at once; the engine runs off the UI thread.
    LaunchedEffect(state.suggestionsKey) {
        val asked = state
        val next = withContext(Dispatchers.Default) { suggester.suggest(asked) }
        suggestions = next
        answered = asked.suggestionsKey
    }
    val kits = suggestions?.kits.orEmpty()
    // The fonts each preview needs: from the deck, the bundled files or the app's font cache.
    // The ones that failed offline are fetched again when the network is back.
    val files = rememberDeckFontFiles(sheets)
    LaunchedEffect(kits, state.families, offline, files) {
        val wanted = (kits.flatMap { suggester.familiesOf(it).values } + state.families.values).distinct()
        val declared = DeckFontFamilyChoices.declaredFamilies(document.fonts)
        val permits = Semaphore(PREVIEW_DOWNLOADS)
        for (family in wanted) {
            // A declared family that needs files gets them with Use pairing, so its preview shows them too.
            val loads = DeckFontFamilyChoices.isDeclared(family, declared) && !files.needsFiles(family)
            if (loads || faces.keys.any { DeckFontFamilyChoices.sameFamily(it, family) }) continue
            val bundled = bundledFaces(family)
            if (bundled.isNotEmpty()) {
                faces = faces + (family to bundled)
                continue
            }
            // The deck can spell a family another way (`LobsterTwo` for `Lobster Two`), as Use pairing knows too.
            val catalog = sheets.pairing.catalog
            val entry = catalog.family(family)
                ?: catalog.families.firstOrNull { DeckFontFamilyChoices.sameFamily(it.family, family) }
                ?: continue
            val previewSource = source ?: continue
            launch {
                val loaded = permits.withPermit {
                    runCatching { runInterruptible(Dispatchers.IO) { previewSource.previewFaces(entry) {} } }.getOrNull()
                }
                if (!loaded.isNullOrEmpty()) faces = faces + (entry.family to loaded)
            }
        }
    }

    val previewFaces = remember(sheets, faces, files) { sheets.facesWithLoadingOnes(faces, files) }

    val isCurrent = answered == state.suggestionsKey
    // Old pairings turn the buttons off only after a moment, so a quick answer makes nothing blink.
    var isWaiting by remember(request) { mutableStateOf(false) }
    LaunchedEffect(isCurrent) {
        if (!isCurrent) delay(OLD_PAIRINGS_GRACE_MILLIS)
        isWaiting = !isCurrent
    }
    val shownKit = kits.getOrNull(state.selected)
    val selectedKit = shownKit.takeIf { isCurrent }
    // The open roles' dropdowns show the selected pairing, so the bar names what Use pairing applies.
    LaunchedEffect(selectedKit, state.picked) {
        if (selectedKit != null) state = state.showingKit(suggester.familiesOf(selectedKit))
    }
    // Without a pairing for this state, the audition shows the fonts that the bar shows.
    val kitFamilies = selectedKit?.let(suggester::familiesOf) ?: state.families
    val roles = state.rolesFor(kitFamilies)
    // What Use pairing sets, and so what the audition shows: a locked role that nobody changed stays as the deck has it.
    val applied = state.appliedRoles(kitFamilies)
    val config = remember(sheets.deckDir, sheets.themeName, source) { sheets.renderConfig() }
    val busy = work is FontSheetWork.Working

    fun usePairing() {
        // The state can be newer than this composition, so it is read again.
        if (busy || selectedKit == null || answered != state.suggestionsKey) return
        val chosen = state.appliedRoles(suggester.familiesOf(selectedKit))
        scope.launch {
            val names = chosen.values.distinct().joinToString(", ")
            val done = sheets.runSheetWork(names, "Could not use this pairing", { work = it }) { progress ->
                sheets.usePairing(chosen, progress)
            }
            if (done) sheets.close()
        }
    }

    StudioSettingsDialog(
        title = FontSheetTags.PAIR_TITLE,
        subtitle = null,
        size = PairFontsSheetSize,
        testTag = FontSheetTags.PAIR,
        closeTestTag = FontSheetTags.PAIR_CANCEL,
        onClose = sheets::close,
        footer = {
            OutlinedButton(onClick = sheets::close, modifier = Modifier.testTag(FontSheetTags.PAIR_CANCEL)) { Text("Cancel") }
            DefaultButton(
                onClick = ::usePairing,
                enabled = shownKit != null && !isWaiting && !busy,
                modifier = Modifier.testTag(FontSheetTags.PAIR_USE),
            ) { Text("Use pairing") }
        },
    ) {
        Column(Modifier.fillMaxSize().padding(12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            AnchorBar(
                state = state,
                kits = kits,
                declared = DeckFontFamilyChoices.declaredFamilies(document.fonts),
                onState = { state = it },
                suggester = suggester,
            )
            Row(Modifier.weight(1f).fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                Column(Modifier.width(KIT_COLUMN_WIDTH).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val message = suggestions?.message
                    when {
                        suggestions == null -> InfoLine("Finding pairings…", FontSheetTags.PAIR_MESSAGE)
                        message != null -> InfoLine(message, FontSheetTags.PAIR_MESSAGE)
                        else -> KitGrid(kits, state.selected, document, previewFaces, config, sheets.themeName, suggester::familiesOf) {
                            if (answered == state.suggestionsKey) state = state.select(it)
                        }
                    }
                    Spacer(Modifier.weight(1f))
                    OutlinedButton(
                        onClick = { if (answered == state.suggestionsKey) state = state.shuffled(kits) },
                        enabled = kits.isNotEmpty() && !isWaiting && !busy,
                        modifier = Modifier.testTag(FontSheetTags.PAIR_SHUFFLE),
                    ) { Text("Shuffle") }
                }
                Audition(
                    document = document,
                    roles = roles,
                    applied = applied,
                    faces = previewFaces,
                    config = config,
                    sheets = sheets,
                    kit = shownKit.takeIf { state.options.showDetails },
                    modifier = Modifier.weight(1f).fillMaxHeight(),
                )
            }
            FontSheetStatusStrip(
                work = work,
                offline = offline,
                offlineText = "This computer is offline. Pairings that need a download show no preview and cannot be used.",
                tag = FontSheetTags.PAIR_STATUS,
                onRetry = ::usePairing,
            )
        }
    }
}

/** The Display, Body and Code fonts, each with a dropdown and a lock, and the `Options ▾` popover. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun AnchorBar(
    state: PairFontsState,
    kits: List<PairingKit>,
    declared: List<String>,
    onState: (PairFontsState) -> Unit,
    suggester: dev.sebastiano.ciacola.core.fonts.sheets.PairFontsSuggester,
) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(16.dp)) {
        for (role in FontRole.entries) {
            val family = state.families[role].orEmpty()
            val locked = role in state.locked
            val tag = role.name.lowercase()
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(role.name, style = inspectorBodyStyle(), color = JewelTheme.globalColors.text.info)
                val choices = remember(declared, kits, family, role) {
                    val suggested = kits.map { suggester.familiesOf(it).getValue(role) }
                    val bundled = DeckFontFamilyChoices.builtInFamilies(declared)
                    FamilyChoices(declared, (suggested + family).distinct().filter { !DeckFontFamilyChoices.isDeclared(it, declared) }, bundled)
                }
                InspectorMenuComboBox(
                    labelContent = { Text(family, style = inspectorBodyStyle(), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    modifier = Modifier.width(ROLE_DROPDOWN_WIDTH).testTag(FontSheetTags.PAIR_FAMILY + tag),
                ) {
                    fun group(header: String, items: List<String>) {
                        if (items.isEmpty()) return
                        passiveItem { Text(header, style = inspectorCaptionStyle(), color = JewelTheme.globalColors.text.info) }
                        for (item in items) {
                            selectableItem(selected = item == family, onClick = { onState(state.withFamily(role, item)) }) {
                                Text(item, style = inspectorBodyStyle(), modifier = Modifier.testTag("${FontSheetTags.PAIR_FAMILY}$tag-item-$item"))
                            }
                        }
                    }
                    group("In this deck", choices.deck)
                    group("Suggested", choices.suggested)
                    group("Bundled with Ciacola", choices.bundled)
                }
                val description = when {
                    locked -> "Unlock ${role.name}"
                    state.canLock(role) -> "Lock ${role.name}"
                    else -> "Two roles are locked. Unlock one to lock ${role.name}."
                }
                ToggleableIconActionButton(
                    key = if (locked) AllIconsKeys.Ide.Readonly else AllIconsKeys.Ide.Readwrite,
                    contentDescription = description,
                    value = locked,
                    onValueChange = { onState(state.toggleLock(role)) },
                    enabled = state.canLock(role),
                    modifier = Modifier.testTag(FontSheetTags.PAIR_LOCK + tag).clipDisabledFilter(),
                    tooltip = { Text(description) },
                )
            }
        }
        Spacer(Modifier.weight(1f))
        SheetPopoverButton(label = "Options", tag = FontSheetTags.PAIR_OPTIONS) {
            Text("Style range", style = inspectorBodyStyle())
            InspectorChoiceControl(
                options = PairingRegister.entries,
                selected = state.options.register,
                label = { it.name },
                onSelect = { onState(state.withOptions(state.options.copy(register = it))) },
                enabled = true,
                controlTag = FontSheetTags.PAIR_STYLE_RANGE,
                tag = { "${FontSheetTags.PAIR_STYLE_RANGE}-${it.name.lowercase()}" },
                tagSegmentsForWindowTests = true,
                textStyle = inspectorBodyStyle(),
                modifier = Modifier.width(260.dp),
            )
            CheckboxRow(
                text = "Prefer variable fonts",
                checked = state.options.preferVariable,
                onCheckedChange = { onState(state.withOptions(state.options.copy(preferVariable = it))) },
                modifier = Modifier.testTag(FontSheetTags.PAIR_PREFER_VARIABLE),
            )
            CheckboxRow(
                text = "Show proportion details",
                checked = state.options.showDetails,
                onCheckedChange = { onState(state.withOptions(state.options.copy(showDetails = it))) },
                modifier = Modifier.testTag(FontSheetTags.PAIR_SHOW_DETAILS),
            )
        }
    }
}

private class FamilyChoices(val deck: List<String>, val suggested: List<String>, val bundled: List<String>)

/** The four suggested kits as small sample slides, two by two, with only the family names under them. */
@Composable
private fun KitGrid(
    kits: List<PairingKit>,
    selected: Int,
    document: DeckDocument,
    faces: Map<String, List<DeckFontDeclaration>>,
    config: DocumentRenderConfig,
    themeName: String,
    familiesOf: (PairingKit) -> Map<FontRole, String>,
    onSelect: (Int) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        for (rowKits in kits.withIndex().chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for ((index, kit) in rowKits) {
                    val roles = familiesOf(kit)
                    val names = roles.values.distinct().joinToString(" · ")
                    val preview = remember(document, roles, faces, themeName) {
                        if (FontSheetPreviewDocuments.isReady(document, roles, faces)) FontSheetPreviewDocuments.sample(document, roles, faces, themeName) else null
                    }
                    val isSelected = index == selected
                    val shape = RoundedCornerShape(6.dp)
                    Column(
                        modifier = Modifier
                            .width(KIT_WIDTH)
                            .border(2.dp, if (isSelected) JewelTheme.globalColors.outlines.focused else Color.Transparent, shape)
                            // Selection follows the keyboard: Tab to a kit selects it, and its border shows it.
                            .onFocusChanged { if (it.isFocused && !isSelected) onSelect(index) }
                            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(index) }
                            .semantics {
                                this.selected = isSelected
                                contentDescription = names
                            }
                            .padding(4.dp)
                            .testTag(FontSheetTags.PAIR_KIT + index),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        FontSheetSlidePreview(preview, config, beat = 0, modifier = Modifier.fillMaxWidth())
                        Text(names, style = inspectorCaptionStyle(), maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

/** The current slide with the fonts in [applied] set, the names of the fonts in [roles] under it, and the engine's reasons when [kit] is set. */
@Composable
private fun Audition(
    document: DeckDocument,
    roles: Map<FontRole, String>,
    applied: Map<FontRole, String>,
    faces: Map<String, List<DeckFontDeclaration>>,
    config: DocumentRenderConfig,
    sheets: StudioFontSheets,
    kit: PairingKit?,
    modifier: Modifier,
) {
    val (slideId, beat) = sheets.currentSlide()
    val ready = remember(document, applied, faces) { FontSheetPreviewDocuments.isReady(document, applied, faces) }
    val preview = remember(document, slideId, applied, faces, sheets.themeName, ready) {
        if (ready) FontSheetPreviewDocuments.audition(document, slideId, applied, faces, sheets.themeName) else null
    }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        FontSheetSlidePreview(preview, config, beat, modifier = Modifier.fillMaxWidth().testTag(FontSheetTags.PAIR_AUDITION))
        // Fonts that are loaded but cannot be set in this deck's theme get a message, never the old fonts.
        if (ready && preview == null) InfoLine("Studio cannot preview these fonts in this deck's theme.", FontSheetTags.PAIR_AUDITION + "-failed")
        Text(
            FontRole.entries.joinToString("   ") { "${it.name}: ${roles[it].orEmpty()}" },
            style = inspectorBodyStyle(),
            modifier = Modifier.testTag(FontSheetTags.PAIR_AUDITION_NAMES),
        )
        if (kit != null) {
            for ((role, choice) in kit.choices) {
                // The reasons are about the suggested font, not one the author picked in its place.
                if (choice.locked || roles[role] != choice.candidate.family) continue
                for (line in choice.rationale) {
                    Text("${role.name}: $line", style = inspectorCaptionStyle(), color = JewelTheme.globalColors.text.info)
                }
            }
        }
    }
}

private val KIT_WIDTH = 160.dp
private val KIT_COLUMN_WIDTH = 340.dp
private val ROLE_DROPDOWN_WIDTH = 150.dp

/** How long pairings of an earlier state leave the buttons on, in milliseconds. A click does nothing in that time. */
private const val OLD_PAIRINGS_GRACE_MILLIS = 150L

/** At most this many preview families download at once. */
private const val PREVIEW_DOWNLOADS = 3
