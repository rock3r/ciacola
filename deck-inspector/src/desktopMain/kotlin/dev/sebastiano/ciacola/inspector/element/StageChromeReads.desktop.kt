package dev.sebastiano.ciacola.inspector.element

import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import dev.sebastiano.ciacola.document.BuildTimingEquivalence
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DocumentBuildTimingPolicy
import dev.sebastiano.ciacola.document.SlideBuildTimingPolicy
import dev.sebastiano.ciacola.document.SlideSpec

/**
 * What the stage overlay and its chrome read from a [DocumentElementInspectorController] while they
 * compose, as derived states.
 *
 * A Timeline bar drag edits the document on every pointer move, and each edit opens and closes a
 * transaction. The overlay composes its stage key bindings and its chrome from these values. A
 * derived state invalidates its readers only when its value changes, so a move that changes nothing
 * the overlay shows does not recompose it.
 */
internal class StageChromeReads(controller: DocumentElementInspectorController) {

    /** [DocumentElementInspectorController.activeSlide], kept while only build timing changes (see [BuildTimingEquivalence]). */
    val slide: State<SlideSpec?> = derivedStateOf(SlideBuildTimingPolicy) { controller.activeSlide() }

    /** The live document, kept while only build timing changes (see [BuildTimingEquivalence]). */
    val document: State<DeckDocument> = derivedStateOf(DocumentBuildTimingPolicy) { controller.store.document }

    /** Whether the arrows nudge the selection ([DocumentElementInspectorController.canNudgeSelection]). */
    val canNudge: State<Boolean> = derivedStateOf { controller.canNudgeSelection() }

    /** Whether Enter edits the selected text ([DocumentElementInspectorController.canStartInlineEditForSelection]). */
    val canStartInlineEdit: State<Boolean> = derivedStateOf { controller.canStartInlineEditForSelection() }

    /** Whether `Esc` has something to end ([hasSomethingToCancel]). It reads the open transaction. */
    val hasSomethingToCancel: State<Boolean> = derivedStateOf { controller.hasSomethingToCancel() }

    /**
     * Whether the deck is read-only ([dev.sebastiano.ciacola.document.DeckDocumentStore.isReadOnly]).
     * The store works this out from its sync state, and the first edit on a saved deck moves that
     * state from saved to unsaved. The answer stays the same, so the chrome must not recompose.
     */
    val isReadOnly: State<Boolean> = derivedStateOf { controller.store.isReadOnly }
}

/** The active slide for the stage chrome, kept while only build timing changes. Never read a time from it. */
internal fun DocumentElementInspectorController.chromeSlide(): SlideSpec? = stageChromeReads.slide.value

/** The live document for the stage chrome, kept while only build timing changes. Never read a time from it. */
internal fun DocumentElementInspectorController.chromeDocument(): DeckDocument = stageChromeReads.document.value

/** Whether the deck is read-only, for the stage chrome: it changes only when the answer changes, not on every sync state change. */
internal fun DocumentElementInspectorController.chromeIsReadOnly(): Boolean = stageChromeReads.isReadOnly.value

/**
 * Whether a drag that edits elements is open: a move on the stage, or a gesture that this controller
 * began (a resize, a rotation, an inspector slider). A live text edit does not count: the next
 * location saves it. It reads snapshot state, so a flow can wait for the end of the drag.
 */
val DocumentElementInspectorController.isDragOpen: Boolean
    get() = dragPreviewNodeId != null ||
        (store.hasOpenTransaction && activeGestureStartDocument() != null && !isLiveTextEditOpen)
