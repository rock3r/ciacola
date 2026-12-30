package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.document.beatDisplayName
import dev.sebastiano.ciacola.review.ReviewAnimationKind
import dev.sebastiano.ciacola.review.ReviewAnimationRef
import dev.sebastiano.ciacola.timeline.TimelinePlayheadLocation
import dev.sebastiano.ciacola.timeline.description
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** One step has one name in the App Bar, the timeline, and a review comment on the step. */
class BuildStepNameEverywhereTest {
    @Test
    fun `the second step is Build Step 2 everywhere`() {
        val beat = 1
        val name = "Build Step 2"
        assertEquals(name, beatDisplayName(beat))
        val comment = ReviewAnimationRef(kind = ReviewAnimationKind.BuildStep, slideId = "s1", beat = beat)
        assertEquals(name, comment.displayLabel)
        for (text in listOf(
            formatStudioBreadcrumb(sceneIndex = 0, sceneCount = 1, title = null, beatIndex = beat, beatCount = 3),
            TimelinePlayheadLocation.Hold(scene = 0, beat = beat, beatCount = 3).description(),
        )) {
            assertTrue(text.endsWith("$name of 3"), text)
        }
    }
}
