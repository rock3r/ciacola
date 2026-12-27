package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.DeckDocument

/**
 * The animation or Build Step that a field of the Animate inspector edits. Both are known by a number, which
 * changes when others come or go before them, for example in a reload of the deck file. [EditedTimings] moves
 * [now] along then, so a field that keeps this object saves what was typed in it where it was typed.
 */
internal class EditedTiming<T : Any>(now: T) {
    /** Where the animation or step is now; `null` once it is gone. */
    var now: T? = now
        internal set
}

/** The [EditedTiming]s of a [DocumentTimelineController]: one for each animation or step, until it is gone. */
internal class EditedTimings {
    private var tracks = HashMap<String, EditedTiming<DocumentTimelineTrackRef>>()
    private var steps = HashMap<DocumentTimelineSelection.BeatHeader, EditedTiming<DocumentTimelineSelection.BeatHeader>>()

    // The id of a track tells its kind, so the kept object always has a ref of the kind of [ref].
    @Suppress("UNCHECKED_CAST")
    fun <R : DocumentTimelineTrackRef> of(ref: R): EditedTiming<R> = tracks.getOrPut(ref.trackId) { EditedTiming(ref) } as EditedTiming<R>

    fun of(step: DocumentTimelineSelection.BeatHeader): EditedTiming<DocumentTimelineSelection.BeatHeader> =
        steps.getOrPut(step) { EditedTiming(step) }

    /** Moves everything along after a re-plan; see [keepSelectionOnSameBuilds] for the parameters. */
    fun follow(controller: DocumentTimelineController, before: DocumentTimelineSnapshot, oldDocument: DeckDocument, newDocument: DeckDocument) {
        val refs = controller.snapshot.trackRefsByTrackId
        val nextTracks = HashMap<String, EditedTiming<DocumentTimelineTrackRef>>()
        for ((id, track) in tracks) {
            val ref = controller.rowOfSameBuild(id, before, oldDocument, newDocument)?.let(refs::get)
            // Only an animation has a number that can go to another one: other bars keep their ref.
            if (ref != null || track.now is DocumentTimelineTrackRef.SlideBuildTrack) track.now = ref
            track.now?.let { nextTracks[it.trackId] = track }
        }
        tracks = nextTracks
        val nextSteps = HashMap<DocumentTimelineSelection.BeatHeader, EditedTiming<DocumentTimelineSelection.BeatHeader>>()
        for ((step, edited) in steps) {
            edited.now = step.after(oldDocument, newDocument)?.also { nextSteps[it] = edited }
        }
        steps = nextSteps
    }
}

/** Runs [edit] on what [edited] is now, planned from the current document; does nothing once it is gone. */
internal inline fun <T : Any> DocumentTimelineController.editTiming(edited: EditedTiming<T>, edit: (T) -> Unit) {
    if (snapshotSync.isBehindStore()) refreshSnapshot()
    edited.now?.let(edit)
}
