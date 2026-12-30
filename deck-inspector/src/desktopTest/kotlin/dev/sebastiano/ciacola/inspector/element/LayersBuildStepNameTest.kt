package dev.sebastiano.ciacola.inspector.element

import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * The Layers tree names a step as the App Bar, the timeline and the review comments do. The `deck` module's
 * `BuildStepNameEverywhereTest` checks the App Bar and the timeline, and `ReviewAnimationCommentTest` the comments.
 */
class LayersBuildStepNameTest {
    @Test
    fun `Layers counts Build Steps from one`() {
        assertEquals("Build Step 1", buildLabel(0))
        assertEquals("Build Step 2", buildLabel(1))
    }
}
