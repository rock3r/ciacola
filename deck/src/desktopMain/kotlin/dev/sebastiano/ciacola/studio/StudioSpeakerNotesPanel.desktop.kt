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
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.RegisterPendingTextEdit
import dev.sebastiano.ciacola.ui.inspectorBodyStyle
import dev.sebastiano.ciacola.ui.inspectorCaptionStyle
import dev.sebastiano.ciacola.ui.trackAuthoringTextInputFocus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.component.Text
import org.jetbrains.jewel.ui.component.TextArea

/** How long typing must pause before the notes are saved as one undo step. */
const val SPEAKER_NOTES_DEBOUNCE_MS: Long = 700L

/** Test tags of the Studio speaker notes panel. */
object SpeakerNotesPanelTags {
    const val SECTION = "ciacola-studio-speaker-notes"
    const val FIELD = "ciacola-studio-speaker-notes-field"
    const val CAPTION = "ciacola-studio-speaker-notes-caption"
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

    /** Whether typed text is waiting to be saved. */
    val hasPending: Boolean
        get() = pending != null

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
 * The collapsible **Speaker Notes** section pinned under the Design and Animate tabs: plain,
 * multi-line notes for the slide and beat on the stage. It saves through [saveSpeakerNote], one undo
 * step per burst of typing, and holds the Studio's single-key shortcuts while it has focus.
 */
@Composable
internal fun StudioSpeakerNotesPanel(
    store: DeckDocumentStore,
    slideId: String,
    beatIndex: Int,
    modifier: Modifier = Modifier,
) {
    val slide = store.document.slides.firstOrNull { it.id == slideId } ?: return
    if (beatIndex !in slide.beats.indices) return
    val documentNotes = slide.beats[beatIndex].notes.orEmpty()
    InspectorSection(title = "Speaker Notes", testTag = SpeakerNotesPanelTags.SECTION, modifier = modifier) {
        // Keyed by location: moving to another slide or beat disposes the field, which saves its own notes.
        key(slideId, beatIndex) {
            SpeakerNotesField(store, slideId, beatIndex, documentNotes, enabled = !store.isReadOnly)
        }
        Text(
            text = if (beatIndex <= 0) "Shown on the slide’s Base" else "Shown on Build $beatIndex",
            style = inspectorCaptionStyle(),
            color = JewelTheme.globalColors.text.info,
            modifier = Modifier.testTag(SpeakerNotesPanelTags.CAPTION),
        )
    }
}

@Composable
private fun SpeakerNotesField(
    store: DeckDocumentStore,
    slideId: String,
    beatIndex: Int,
    documentNotes: String,
    enabled: Boolean,
) {
    val latestStore by rememberUpdatedState(store)
    val scope = rememberCoroutineScope()
    val draft = remember {
        SpeakerNotesDraft(slideId, beatIndex, scope) { id, beat, text -> saveSpeakerNote(latestStore, id, beat, text) }
    }
    val state = remember { TextFieldState(documentNotes) }
    var focused by remember { mutableStateOf(false) }

    // Follow the document (undo, redo, the Presenter's editor) unless the author is typing here.
    LaunchedEffect(documentNotes, focused) {
        if (!focused && !draft.hasPending && state.text.toString() != documentNotes) {
            state.setTextAndPlaceCursorAtEnd(documentNotes)
        }
    }
    // Every change the author types starts or extends a burst; following the document is not one.
    LaunchedEffect(state) {
        snapshotFlow { state.text.toString() }.collect { text ->
            if (focused) draft.onTextChanged(text, saved = latestDocumentNotes(latestStore, slideId, beatIndex))
        }
    }
    // Moving to another slide or beat disposes this field (it is keyed by location), which saves.
    DisposableEffect(draft) { onDispose { draft.flush() } }
    // Quitting, switching decks and starting Present do not wait for the pause: they flush it.
    // While Studio is leaving the deck the notes are read-only: the draft was already flushed.
    val leaving = RegisterPendingTextEdit { draft.flush() }

    TextArea(
        state = state,
        enabled = enabled,
        readOnly = leaving,
        lineLimits = TextFieldLineLimits.MultiLine(minHeightInLines = 3, maxHeightInLines = 8),
        placeholder = { Text("What do you want to say here?", style = inspectorBodyStyle(), color = JewelTheme.globalColors.text.info) },
        textStyle = inspectorBodyStyle(),
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp, max = 180.dp)
            .onFocusChanged { s ->
                if (focused && !s.hasFocus) draft.flush()
                focused = s.hasFocus
            }
            // While it has focus, Studio's single-key shortcuts (B, W, Space, arrows) type into the notes.
            .trackAuthoringTextInputFocus()
            .semantics { contentDescription = "Speaker notes" }
            .testTag(SpeakerNotesPanelTags.FIELD),
    )
}

/** The notes the document holds now for [slideId] at [beatIndex], read outside composition. */
private fun latestDocumentNotes(store: DeckDocumentStore, slideId: String, beatIndex: Int): String =
    store.document.slides.firstOrNull { it.id == slideId }?.beats?.getOrNull(beatIndex)?.notes.orEmpty()
