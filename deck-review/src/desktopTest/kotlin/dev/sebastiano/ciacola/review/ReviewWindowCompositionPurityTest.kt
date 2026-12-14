package dev.sebastiano.ciacola.review

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import org.junit.Rule

/**
 * The Review window takes its arguments once each frame is applied, never while composing (#228). The
 * test reads the fields in the same composition, right after the call that used to set them there:
 * they must still hold the values from before.
 */
@OptIn(ExperimentalTestApi::class)
class ReviewWindowCompositionPurityTest {

    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    @Test
    fun theWindowTakesItsArgumentsOnlyAfterTheFrameIsApplied() = runComposeUiTest {
        val root = Files.createTempDirectory("ciacola-review-purity-")
        val store = reviewStores.track(
            ReviewCommentStore(storyboardDir = root.resolve(".storyboard"), workspaceRoot = root, useWatchService = false),
        )
        val coordinator = ReviewStageCoordinator()
        var deckTitle by mutableStateOf("First")
        val deckWhileComposing = mutableListOf<String>()
        val deckIdWhileComposing = mutableListOf<String?>()
        lateinit var window: SlideReviewWindow
        lateinit var latest: Animatic
        setContent {
            val title = deckTitle
            val board = remember(title) { Storyboard.build(title = title) { scene(frames = listOf(0)) {} } }
            val animatic = rememberAnimatic(storyboard = { board })
            latest = animatic
            window = rememberSlideReviewWindow(
                animatic = animatic,
                store = store,
                stageCoordinator = coordinator,
                deckIdProvider = { title },
            )
            Snapshot.withoutReadObservation {
                deckWhileComposing += window.animatic.storyboard.title
                deckIdWhileComposing += window.deckIdProvider()
            }
        }
        waitForIdle()
        runOnIdle { deckTitle = "Second" }
        waitForIdle()

        assertEquals(listOf("First", "First"), deckWhileComposing.take(2), "the deck changes after the frame is applied")
        assertEquals(listOf<String?>("First", "First"), deckIdWhileComposing.take(2))
        assertSame(latest, window.animatic)
        assertEquals("Second", window.deckIdProvider())
    }
}
