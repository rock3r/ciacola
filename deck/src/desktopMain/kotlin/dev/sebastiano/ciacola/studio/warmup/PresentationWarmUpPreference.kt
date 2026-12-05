package dev.sebastiano.ciacola.studio.warmup

import dev.sebastiano.ciacola.studio.studioSessionStore
import java.nio.file.Files
import java.nio.file.Path

/** Turns the warm-up off for one run, whatever the saved preference says (for measurements). */
const val WARM_UP_OFF_PROPERTY: String = "ciacola.debug.warmUp"

/** Reads whether presenting starts with a warm-up, from `.storyboard/session.json`. On by default. */
fun loadPresentationWarmUpEnabled(rootStoryboardDir: Path): Boolean {
    if (System.getProperty(WARM_UP_OFF_PROPERTY) == "off") return false
    return runCatching {
        val store = studioSessionStore(rootStoryboardDir)
        if (!Files.isRegularFile(store.sessionFile)) return@runCatching true
        store.load().workspaceLayout.presentationWarmUp
    }.getOrDefault(true)
}

/** Saves whether presenting starts with a warm-up to `.storyboard/session.json`. */
fun persistPresentationWarmUpEnabled(rootStoryboardDir: Path, enabled: Boolean) {
    runCatching {
        studioSessionStore(rootStoryboardDir).update { state ->
            state.copy(workspaceLayout = state.workspaceLayout.copy(presentationWarmUp = enabled))
        }
    }
}
