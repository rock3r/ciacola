package dev.sebastiano.ciacola.review

import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasTestTag

/**
 * Waits until one element that matches [matcher] is in the UI.
 *
 * The review store changes its comments on its own thread. A test can see a change before Compose is
 * told about it, and `waitForIdle` then returns with the old UI. So after such a change, wait for
 * what the change shows and not only for the store.
 */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.waitUntilShown(matcher: SemanticsMatcher) {
    waitUntil("one element is shown: ${matcher.description}", timeoutMillis = 10_000) {
        onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().size == 1
    }
    waitForIdle()
}

/** [waitUntilShown] for the element with [tag]. */
@OptIn(ExperimentalTestApi::class)
internal fun ComposeUiTest.waitUntilShown(tag: String) = waitUntilShown(hasTestTag(tag))
