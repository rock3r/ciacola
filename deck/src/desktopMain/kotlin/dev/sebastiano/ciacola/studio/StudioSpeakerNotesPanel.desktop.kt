@file:OptIn(ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.presenter.stepOfNote
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.LineFeedsOnly
import dev.sebastiano.ciacola.ui.LocalPendingTextEdits
import dev.sebastiano.ciacola.ui.RegisterPendingTextEdit
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.multiLineTextFieldTabKeys
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea

/** How long typing must pause before the notes are saved as one undo step. */
const val SPEAKER_NOTES_DEBOUNCE_MS: Long = 700L

/** The notes field never gets shorter than this, so a few lines always show. */
internal const val SPEAKER_NOTES_FIELD_MIN_HEIGHT_DP = 56f

/** Test tags of the Studio speaker notes panel. */
object SpeakerNotesPanelTags {
    const val SECTION = "ciacola-studio-speaker-notes"
    const val FIELD = "ciacola-studio-speaker-notes-field"
}

/**
 * Typed speaker notes for one slide and beat that are not saved yet. Each burst of typing is saved
 * as one undo step, once typing pauses for [debounceMs] or when [flush] runs (the field loses
 * focus, or the author moves to another slide or beat). [save] is given the whole text.
 */
class SpeakerNotesDraft(
    val slideId: String,
    val beatIndex: Int,
    private val scope: CoroutineScope,
    private val debounceMs: Long = SPEAKER_NOTES_DEBOUNCE_MS,
    private val save: (slideId: String, beatIndex: Int, text: String) -> Boolean,
) {
    private var pending: String? = null
    private var job: Job? = null

    /** The typed text that is waiting to be saved, or `null`. */
    val pendingText: String?
        get() = pending

    /** Whether typed text is waiting to be saved. */
    val hasPending: Boolean
        get() = pending != null

    /** Takes over [text] that the deck refused before. It waits for [flush] or for more typing. */
    fun restore(text: String) {
        pending = text
    }

    /** Records [text] and restarts the debounce; the save runs when typing pauses. */
    fun onEdited(text: String) {
        pending = text
        job?.cancel()
        job = scope.launch {
            delay(debounceMs)
            job = null
            saveNow()
        }
    }

    /**
     * The author changed the field to [text] while the document holds [saved]. A change back to
     * [saved] drops the pending draft, so a stale draft is never saved over it.
     */
    fun onTextChanged(text: String, saved: String) {
        if (text != saved) {
            onEdited(text)
        } else {
            job?.cancel()
            job = null
            pending = null
        }
    }

    /** Drops the pending text without saving it. */
    fun discard() {
        job?.cancel()
        job = null
        pending = null
    }

    /** Saves any pending text at once. Returns `false` when the save was refused (the text stays pending). */
    fun flush(): Boolean {
        job?.cancel()
        job = null
        return saveNow()
    }

    private fun saveNow(): Boolean {
        val text = pending ?: return true
        pending = null
        val saved = save(slideId, beatIndex, text)
        if (!saved) pending = text
        return saved
    }
}

/**
 * The collapsible **Speaker Notes** section under the Design and Animate tabs: plain, multi-line
 * notes for the slide and beat on the stage. While expanded it fills the height it is given, and the
 * notes field fills the space under the header and scrolls inside it. It saves through
 * [saveSpeakerNote], one undo step per burst of typing, and holds the Studio's single-key shortcuts
 * while it has focus. `Tab` and `Shift+Tab` leave the field, `⌥Tab` types a tab character, and
 * `Esc` saves and gives the keyboard to the stage through [onLeave] (#513).
 */
@Composable
internal fun StudioSpeakerNotesPanel(
    store: DeckDocumentStore,
    slideId: String,
    beatIndex: Int,
    modifier: Modifier = Modifier,
    onLeave: (() -> Unit)? = null,
) {
    val slide = store.document.slides.firstOrNull { it.id == slideId } ?: return
    if (beatIndex !in slide.beats.indices) return
    val documentNotes = slide.beats[beatIndex].notes.orEmpty()
    InspectorSection(
        title = "Speaker Notes",
        testTag = SpeakerNotesPanelTags.SECTION,
        modifier = modifier,
        fillHeight = true,
    ) {
        // Keyed by location: moving to another slide or beat disposes the field, which saves its own notes.
        // The deck is part of it: decks share slide ids, and undo in the field must not bring back
        // another deck's notes.
        key(store, slideId, beatIndex) {
            SpeakerNotesField(
                store,
                slideId,
                beatIndex,
                documentNotes,
                enabled = !store.isReadOnly,
                onLeave = onLeave,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun SpeakerNotesField(
    store: DeckDocumentStore,
    slideId: String,
    beatIndex: Int,
    documentNotes: String,
    enabled: Boolean,
    onLeave: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val latestStore by rememberUpdatedState(store)
    val scope = rememberCoroutineScope()
    val step = remember { TypedNoteStep(slideId, beatIndex) { latestStore } }
    val draft = remember { SpeakerNotesDraft(slideId, beatIndex, scope) { _, _, text -> step.save(text) } }
    val typing = LocalPendingTextEdits.current
    // The step of kept text can have another number now, or be gone. Then this field is not its place.
    val placeBefore = remember { typing?.refusedPlace { it is TypedNoteStep && it.isAt(store, slideId, beatIndex) } }
    val refusedBefore = remember { placeBefore?.let { typing?.refusedText(it) } }
    val state = remember { TextFieldState(refusedBefore ?: documentNotes) }
    var focused by remember { mutableStateOf(false) }

    // The last text the collector below handled. Newer text is typing that is not in [draft] yet.
    val handledText = remember { arrayOf(refusedBefore ?: documentNotes) }

    // Follow the document (undo, redo, the Presenter's editor) unless the author is typing here. While
    // the field has focus, a save that only dropped trailing spaces leaves the text and caret alone.
    LaunchedEffect(documentNotes, focused) {
        val text = state.text.toString()
        val differs = if (focused) {
            text == handledText[0] && text.trimEnd() != documentNotes.trimEnd()
        } else {
            text != documentNotes
        }
        if (!draft.hasPending && differs) {
            step.startOver()
            state.setTextAndPlaceCursorAtEnd(documentNotes)
        }
    }
    // Every change the author types starts or extends a burst; following the document is not one.
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { text ->
            handledText[0] = text
            if (focused) draft.onTextChanged(text, saved = step.savedNote())
        }
    }
    // Moving to another slide or beat disposes this field (it is keyed by location), which saves. When the
    // deck refuses that (a drag is open, or the deck became read-only), the text is kept until it does not.
    // Text whose slide or Build Step another program removed or renamed is kept too: Studio asks about it
    // before it leaves the deck.
    DisposableEffect(draft) {
        if (placeBefore != null && refusedBefore != null) {
            draft.restore(refusedBefore)
            typing?.takeBackRefused(placeBefore)
        }
        onDispose {
            val text = draft.pendingText
            if (!draft.flush() && text != null) typing?.keepRefused(step, store, text) { step.save(text) }
        }
    }
    // The deck refused the text of this open field, and now it takes edits again.
    LaunchedEffect(draft) {
        snapshotFlow { !latestStore.isReadOnly && !latestStore.hasOpenTransaction }.collect { takesEdits ->
            if (takesEdits) draft.flush()
        }
    }
    // Quitting, switching decks and starting Present do not wait for the pause: they flush it.
    // While Studio is leaving the deck the notes are read-only: the draft was already flushed.
    // Undo from the App Bar or a menu while typing here drops the text not saved yet, as `⌘Z` in the field does.
    val leaving = RegisterPendingTextEdit(
        flush = { draft.flush() },
        revert = {
            val typed = focused && draft.hasPending
            if (typed) {
                draft.discard()
                step.startOver()
                state.setTextAndPlaceCursorAtEnd(latestDocumentNotes(latestStore, slideId, beatIndex))
            }
            typed
        },
        refusedText = { draft.pendingText },
    )

    TextArea(
        state = state,
        enabled = enabled,
        readOnly = leaving,
        inputTransformation = LineFeedsOnly,
        lineLimits = TextFieldLineLimits.MultiLine(),
        placeholder = { Text("What do you want to say here?", style = inspectorBodyStyle(), color = JewelTheme.globalColors.text.info) },
        textStyle = inspectorBodyStyle(),
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = SPEAKER_NOTES_FIELD_MIN_HEIGHT_DP.dp)
            .onFocusChanged { s ->
                if (focused && !s.hasFocus) draft.flush()
                if (focused != s.hasFocus && !draft.hasPending) step.startOver()
                focused = s.hasFocus
            }
            // While it has focus, Studio's single-key shortcuts (B, W, Space, arrows) type into the notes.
            .trackAuthoringTextInputFocus()
            // Tab leaves the notes like any other field; ⌥Tab types a tab character.
            .multiLineTextFieldTabKeys(state)
            // Esc saves and hands the keyboard to the stage. Once per press: a held Esc must not go
            // on to clear the stage selection.
            .shortcut(StudioActions.Cancel, enabled = onLeave != null, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) {
                draft.flush()
                onLeave?.invoke()
            }
            .semantics { contentDescription = "Speaker notes" }
            .testTag(SpeakerNotesPanelTags.FIELD),
    )
}

/**
 * The Build Step that the notes field writes to. It is the one that the field shows, [beatIndex], until another
 * program adds or removes steps while the author types: the text then stays with its step (see [stepOfNote]).
 *
 * Once the step was gone, what the deck has in its place can be another step or another slide. So the text then
 * only goes to a slide that is exactly the one from before, for example after Undo.
 */
private class TypedNoteStep(private val slideId: String, private val beatIndex: Int, private val store: () -> DeckDocumentStore) {
    private var step = beatIndex
    private var slide = slideNow()
    private var wasGone = false

    private fun slideNow(): SlideSpec? = store().document.slides.firstOrNull { it.id == slideId }

    /** The number of the step in the deck now, or `null` when the deck does not have the step. */
    private fun stepNow(): Int? {
        val now = slideNow()
        val found = if (now == null || (wasGone && now != slide)) null else stepOfNote(slide.notes(), step, now.notes())
        if (found == null) wasGone = true
        return found
    }

    /** The field shows the note of its own step again. */
    fun startOver() = isNowAt(beatIndex)

    private fun isNowAt(number: Int) {
        step = number
        slide = slideNow()
        wasGone = false
    }

    /** Whether the step is the one that a field for [beatIndex] of [slideId] in [deck] shows now. */
    fun isAt(deck: DeckDocumentStore, slideId: String, beatIndex: Int): Boolean =
        deck === store() && slideId == this.slideId && stepNow() == beatIndex

    fun savedNote(): String = stepNow()?.let { latestDocumentNotes(store(), slideId, it) }.orEmpty()

    /** Saves [text] to the step. `false` when the step is gone or the deck refuses the edit. */
    fun save(text: String): Boolean {
        val now = stepNow() ?: return false
        if (!saveSpeakerNote(store(), slideId, now, text)) return false
        isNowAt(now)
        return true
    }
}

private fun SlideSpec?.notes(): List<String?> = this?.beats?.map { it.notes }.orEmpty()

/** The notes the document holds now for [slideId] at [beatIndex], read outside composition. */
private fun latestDocumentNotes(store: DeckDocumentStore, slideId: String, beatIndex: Int): String =
    store.document.slides.firstOrNull { it.id == slideId }?.beats?.getOrNull(beatIndex)?.notes.orEmpty()
