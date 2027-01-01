package dev.sebastiano.ciacola.review

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.rememberAnimatic
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Rule

/** The author clicks the slide while the Review window is open, so it must not open over the slide. */
@OptIn(ExperimentalTestApi::class)
class ReviewWindowPlaceTest {

    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Test
    fun itOpensAsANarrowColumnBesideTheStoryWindow() = runComposeUiTest {
        val root = Files.createTempDirectory("ciacola-review-place-")
        val store = reviewStores.track(
            ReviewCommentStore(storyboardDir = root.resolve(".storyboard"), workspaceRoot = root, useWatchService = false),
        )
        val storyboard = Storyboard.build(title = "Deck") { scene(frames = listOf(0)) {} }
        val coordinator = ReviewStageCoordinator()
        lateinit var window: SlideReviewWindow
        setContent {
            window = rememberSlideReviewWindow(
                animatic = rememberAnimatic(storyboard = { storyboard }),
                store = store,
                stageCoordinator = coordinator,
            )
        }
        waitForIdle()
        assertTrue(window.opensBesideStory)
        assertEquals(DpSize(440.dp, 680.dp), window.initialSize)
    }
}
