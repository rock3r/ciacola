@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.presenter

import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.ui.LineFeedsOnly
import dev.sebastiano.ciacola.ui.NoTouchSelectionHandles
import dev.sebastiano.ciacola.ui.StudioScrollGutter
import dev.sebastiano.ciacola.ui.StudioVerticalScrollbar
import dev.sebastiano.ciacola.ui.multiLineTextFieldTabKeys
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import dev.sebastiano.ciacola.ui.shortcut.ShortcutTooltipContent
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.saveEditShortcut
import dev.sebastiano.ciacola.ui.shortcut.yieldShortcutsToEditor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.Orientation
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.Divider
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.OutlinedButton
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea
import org.jetbrains.jewel.ui.component.Tooltip
import org.jetbrains.jewel.ui.icons.AllIconsKeys
import org.jetbrains.jewel.ui.typography
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * Speaker notes pane with inline editing: a Build Step without notes shows an empty state with an
 * `Add Notes` action, and slides with notes get an `Edit` action. While editing, every key types
 * into the notes field (navigation and curtain shortcuts are suspended); `⌘↵` saves, `Esc` cancels.
 * Navigating away (either window), switching decks, or closing the Presenter window auto-commits a
 * changed draft to the build it was opened on. While the deck refuses that save, or when that build is gone from
 * the deck, the editor stays open with the draft, or opens again with it when the window does.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun PresenterSpeakerNotesPane(
    controller: PresenterController,
    editorFocus: FocusRequester,
    onEditorClosed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val globalColors = JewelTheme.globalColors
    LocalPresenterCompositionProbe.current?.invoke(PresenterCompositionSites.NOTES_PANE)
    val resolved = controller.resolvedCurrentNotes()
    val scrollState = rememberScrollState()

    // By slide id, not number: a reload can give the same slide another number, and another deck has
    // other notes at the same number.
    val noteTarget = controller.currentNoteTarget()
    LaunchedEffect(noteTarget?.deckId, noteTarget?.slideId ?: resolved.sceneIndex, resolved.beatIndex) {
        scrollState.scrollTo(0)
    }
    // Navigating away (Story window, deck switch) closes an editor bound to the previous build,
    // auto-committing a changed draft to that build.
    LaunchedEffect(
        controller.currentSceneIndex,
        controller.currentBeatIndex,
        controller.isEditingNotes,
        controller.currentNoteTarget(),
    ) {
        controller.commitOrCancelEditingNotesIfTargetMoved()
    }
    LaunchedEffect(controller) { controller.reopenRefusedNotes() }
    // However the editor closed (save, cancel, navigation auto-commit), hand focus back to the dashboard.
    var wasEditing by remember { mutableStateOf(controller.isEditingNotes) }
    LaunchedEffect(controller.isEditingNotes) {
        if (wasEditing && !controller.isEditingNotes) onEditorClosed()
        wasEditing = controller.isEditingNotes
    }

    Column(
        modifier = modifier.padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().height(28.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // The title and the zoom chip share one baseline; the group stays centred on the buttons (#220).
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "Speaker Notes",
                    style = JewelTheme.typography.h4TextStyle,
                    color = globalColors.text.normal,
                    maxLines = 1,
                    modifier = Modifier.alignByBaseline().testTag("ciacola-presenter-notes-title"),
                )
                val zoomLine = controller.currentZoomLine()
                if (zoomLine != null) {
                    Text(
                        text = zoomLine,
                        style = JewelTheme.typography.small,
                        color = globalColors.text.info,
                        maxLines = 1,
                        modifier = Modifier
                            .alignByBaseline()
                            .clip(RoundedCornerShape(4.dp))
                            .border(1.dp, globalColors.borders.normal, RoundedCornerShape(4.dp))
                            .padding(horizontal = 6.dp, vertical = 1.dp)
                            .testTag("ciacola-presenter-notes-zoom"),
                    )
                }
            }
            Spacer(Modifier.weight(1f))
            if (resolved.hasNotes && !controller.isEditingNotes && controller.canEditNotes) {
                PresenterNotesButton(
                    label = presenterNotesEditLabel(resolved),
                    tooltip = "Edit the notes for ${DeckDisplayNames.beatDisplayName(resolved.beatIndex)}",
                    testTag = "ciacola-presenter-notes-edit",
                    onClick = { controller.beginEditingNotes() },
                )
            }
            if (!controller.isEditingNotes) {
                PresenterIconButton(
                    icon = AllIconsKeys.General.Remove,
                    contentDescription = "Decrease speaker notes font size",
                    tooltip = "Decrease notes font size",
                    shortcut = StudioKeymap.Default.shortcutText(StudioActions.NotesFontSmaller),
                    enabled = controller.notesFontSizeSp > PresenterController.MIN_NOTES_FONT_SP,
                    testTag = "ciacola-presenter-notes-font-dec",
                    onClick = { controller.decreaseNotesFontSize() },
                )
                Text(
                    text = "${controller.notesFontSizeSp.toInt()} pt",
                    style = JewelTheme.typography.small.copy(fontFeatureSettings = "tnum"),
                    color = globalColors.text.info,
                    modifier = Modifier.testTag("ciacola-presenter-notes-font-size"),
                )
                PresenterIconButton(
                    icon = AllIconsKeys.General.Add,
                    contentDescription = "Increase speaker notes font size",
                    tooltip = "Increase notes font size",
                    shortcut = StudioKeymap.Default.shortcutText(StudioActions.NotesFontLarger),
                    enabled = controller.notesFontSizeSp < PresenterController.MAX_NOTES_FONT_SP,
                    testTag = "ciacola-presenter-notes-font-inc",
                    onClick = { controller.increaseNotesFontSize() },
                )
            }
        }

        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())

        Box(
            modifier = Modifier
                .fillMaxSize()
                .weight(1f)
                .clip(RoundedCornerShape(6.dp))
                .background(globalColors.panelBackground)
                .border(1.dp, globalColors.borders.normal, RoundedCornerShape(6.dp)),
        ) {
            when {
                controller.isEditingNotes -> SpeakerNotesEditor(
                    controller = controller,
                    focusRequester = editorFocus,
                )

                !resolved.hasNotes -> EmptyNotesState(controller, resolved)

                else -> NotesContent(controller, resolved, scrollState)
            }
        }
    }
}

/**
 * `Edit` when the step has its own notes; `Add Build Step N Notes` when only the slide context (the
 * notes of the first step) is showing, so the button never suggests it edits the text the speaker is reading.
 */
fun presenterNotesEditLabel(resolved: ResolvedSpeakerNotes): String =
    if (resolved.beatIndex > 0 && resolved.beatNote.isNullOrBlank() && resolved.slideNotes.isNotBlank()) {
        "Add ${DeckDisplayNames.beatDisplayName(resolved.beatIndex)} Notes"
    } else {
        "Edit"
    }

@Composable
private fun EmptyNotesState(controller: PresenterController, resolved: ResolvedSpeakerNotes) {
    val globalColors = JewelTheme.globalColors
    val withoutNotes = if (resolved.slideHasNotes) "Build Step" else "slide"
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(20.dp)
            .testTag("ciacola-presenter-notes-empty"),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "No notes for this $withoutNotes",
            style = JewelTheme.typography.h4TextStyle,
            color = globalColors.text.normal,
        )
        Spacer(Modifier.height(10.dp))
        if (controller.canEditNotes) {
            PresenterNotesButton(
                label = "Add Notes",
                tooltip = "Write speaker notes for this $withoutNotes",
                testTag = "ciacola-presenter-notes-add",
                onClick = { controller.beginEditingNotes() },
            )
        } else {
            if (controller.isNotesReadOnly) InfoText("This deck's notes are read-only.")
        }
    }
}

@Composable
private fun NotesContent(
    controller: PresenterController,
    resolved: ResolvedSpeakerNotes,
    scrollState: androidx.compose.foundation.ScrollState,
) {
    val globalColors = JewelTheme.globalColors
    val proseMaxWidth = with(LocalDensity.current) { speakerNotesProseMaxWidth(controller.notesFontSizeSp) }
    Box(modifier = Modifier.fillMaxSize()) {
        // The whole pane scrolls, but the prose stops at a readable line length (#220).
        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
                .padding(start = 16.dp, top = 16.dp, bottom = 16.dp, end = StudioScrollGutter.ContentEnd)
                .testTag("ciacola-presenter-notes-content"),
        ) {
            Column(
                modifier = Modifier
                    .widthIn(max = proseMaxWidth)
                    .fillMaxWidth()
                    .testTag("ciacola-presenter-notes-prose"),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                val noteFontSize = controller.notesFontSizeSp.sp
                val noteLineHeight = (controller.notesFontSizeSp * 1.45f).sp
                val beatNote = resolved.beatNote
                if (!beatNote.isNullOrBlank()) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = DeckDisplayNames.beatDisplayName(resolved.beatIndex),
                            style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                            color = globalColors.text.info,
                        )
                        Text(
                            text = beatNote,
                            style = JewelTheme.typography.regular.copy(
                                fontSize = noteFontSize,
                                lineHeight = noteLineHeight,
                            ),
                            color = globalColors.text.normal,
                        )
                    }
                }

                if (resolved.slideNotes.isNotBlank() && resolved.slideNotes != beatNote) {
                    if (!beatNote.isNullOrBlank()) {
                        Divider(Orientation.Horizontal, Modifier.fillMaxWidth())
                    }
                    val contextSize = (controller.notesFontSizeSp * 0.85f).coerceAtLeast(14f)
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "Slide context",
                            style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                            color = globalColors.text.info,
                        )
                        Text(
                            text = resolved.slideNotes,
                            style = JewelTheme.typography.regular.copy(
                                fontSize = contextSize.sp,
                                lineHeight = (contextSize * 1.42f).sp,
                            ),
                            color = if (beatNote.isNullOrBlank()) globalColors.text.normal else globalColors.text.info,
                        )
                    }
                }
            }
        }
        StudioVerticalScrollbar(scrollState)
    }
}

/**
 * The widest the speaker notes prose may grow: [SPEAKER_NOTES_MEASURE_EM] times the notes font
 * size, so a line holds about 65 to 75 characters at every font size. At the default 20 pt this
 * is 640dp.
 */
internal fun Density.speakerNotesProseMaxWidth(notesFontSizeSp: Float): Dp =
    (notesFontSizeSp * SPEAKER_NOTES_MEASURE_EM).sp.toDp()

internal const val SPEAKER_NOTES_MEASURE_EM = 32f

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SpeakerNotesEditor(
    controller: PresenterController,
    focusRequester: FocusRequester,
) {
    val target = controller.editingNoteTarget
    val session = controller.editingSessionId
    // Keyed per editing session so reopening the same target always starts from the stored note, or from the
    // draft that the deck refused. Not by target: the number of the note's step can change while the author types.
    val initial = remember(session) { controller.storedNote(target) }
    val state = key(session) { rememberTextFieldState(initialText = controller.editingNoteDraft) }
    LaunchedEffect(session) {
        runCatching { focusRequester.requestFocus() }
    }
    // Until the author types here, the editor follows the note, as Studio's notes field does.
    LaunchedEffect(session) {
        snapshotFlow { controller.notesOfSlide(controller.editingNoteTarget) }.collect {
            controller.followStoredNote(state.text.toString())?.let { state.setTextAndPlaceCursorAtEnd(it) }
        }
    }
    DisposableEffect(session) {
        controller.activeDraftProvider = { state.text.toString() }
        onDispose {
            // Leaving composition while still editing (Presenter window closed) auto-commits.
            // Explicit Esc/Cancel clear isEditingNotes first, so they never reach this path.
            if (controller.isEditingNotes && controller.editingSessionId == session) {
                val closed = controller.commitEditingNotesIfDirty()
                if (!closed) controller.keepRefusedNotesWithoutEditor(state.text.toString())
            }
            controller.activeDraftProvider = null
        }
    }

    // The pane's `isEditingNotes` effect owns handing focus back once the editor closes.
    fun save() {
        controller.commitEditingNotes(state.text.toString())
    }

    fun cancel() {
        controller.cancelEditingNotes()
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            // Esc cancels from the Cancel and Save buttons too. The field has its own binding, nearer to it.
            .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { cancel() }
            .padding(10.dp)
            .testTag("ciacola-presenter-notes-editor"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        // Code focuses this field after a click: keep ⌘A from showing touch handles (CMP-8946).
        // It adds no layout node, so the field keeps its Column weight.
        NoTouchSelectionHandles {
            TextArea(
                state = state,
                inputTransformation = LineFeedsOnly,
                lineLimits = TextFieldLineLimits.MultiLine(),
                placeholder = { Text("What do you want to say on ${DeckDisplayNames.beatDisplayName(target?.beatIndex ?: 0)}?") },
                textStyle = JewelTheme.typography.regular.copy(
                    fontSize = controller.notesFontSizeSp.sp,
                    lineHeight = (controller.notesFontSizeSp * 1.45f).sp,
                ),
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
                    // The notes editor owns every key but the Presenter View toggle (F2) and a clicker's start button (F5).
                    .yieldShortcutsToEditor(except = setOf(StudioActions.PresenterView, StudioActions.ClickerStart))
                    .focusRequester(focusRequester)
                    // Tab goes on to Cancel and Save, as in Studio's notes; ⌥Tab types a tab character.
                    .multiLineTextFieldTabKeys(state)
                    // ⌘⏎ / Ctrl+Enter saves the notes.
                    .saveEditShortcut { save() }
                    // Esc cancels the edit, once per press: a held Esc must not go on to stop presenting.
                    .shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { cancel() }
                    .testTag("ciacola-presenter-notes-input"),
            )
        }
        // Adding build notes on top of slide-wide context: keep that context visible while typing.
        // While the deck refuses the draft, the stage can be on another slide.
        val context = controller.resolvedCurrentNotes()
        val onItsSlide = controller.currentNoteTarget()?.slideId == target?.slideId
        if (onItsSlide && (target?.beatIndex ?: 0) > 0 && context.slideNotes.isNotBlank() && context.slideNotes != initial) {
            Column(
                verticalArrangement = Arrangement.spacedBy(2.dp),
                modifier = Modifier.testTag("ciacola-presenter-notes-editor-context"),
            ) {
                Text(
                    text = "Slide context",
                    style = JewelTheme.typography.small.copy(fontWeight = FontWeight.SemiBold),
                    color = JewelTheme.globalColors.text.info,
                )
                Text(
                    text = context.slideNotes,
                    style = JewelTheme.typography.small,
                    color = JewelTheme.globalColors.text.info,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val isNoteGone = controller.isEditedNoteGone
        if (isNoteGone) InfoText(NOTE_PLACE_GONE_TEXT, modifier = Modifier.testTag("ciacola-presenter-notes-gone"))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val saveShortcut = StudioKeymap.Default.shortcutText(StudioActions.SaveEdit)
            if (controller.isNotesReadOnly) {
                InfoText("This deck's notes are read-only.")
            } else {
                InfoText("$saveShortcut to save · ${StudioKeymap.Default.shortcutText(StudioActions.Cancel)} to cancel")
            }
            Spacer(Modifier.weight(1f))
            Tooltip(tooltip = { ShortcutTooltipContent("Discard changes", StudioKeymap.Default.shortcutText(StudioActions.Cancel)) }) {
                OutlinedButton(
                    onClick = { cancel() },
                    modifier = Modifier.testTag("ciacola-presenter-notes-cancel"),
                ) { Text("Cancel") }
            }
            Tooltip(tooltip = { ShortcutTooltipContent("Save notes to the deck file", saveShortcut) }) {
                DefaultButton(
                    onClick = { save() },
                    enabled = !isNoteGone,
                    modifier = Modifier.testTag("ciacola-presenter-notes-save"),
                ) { Text("Save") }
            }
        }
    }
}

/** Shown in the notes editor when the slide or Build Step of its note is gone from the deck, so Save has no place for it. */
internal const val NOTE_PLACE_GONE_TEXT =
    "This slide or Build Step is not in the deck any more, so Studio cannot save these notes. Copy them to keep them."

/** A notes command (`Edit`, `Add Notes`): a stock Jewel [OutlinedButton], with the Edit Notes shortcut in its tooltip. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PresenterNotesButton(label: String, tooltip: String, testTag: String, onClick: () -> Unit) {
    Tooltip(tooltip = { ShortcutTooltipContent(tooltip, StudioKeymap.Default.shortcutText(StudioActions.EditNotes)) }) {
        OutlinedButton(
            onClick = onClick,
            modifier = Modifier.semantics { contentDescription = tooltip }.testTag(testTag),
        ) {
            Text(label, maxLines = 1)
        }
    }
}
