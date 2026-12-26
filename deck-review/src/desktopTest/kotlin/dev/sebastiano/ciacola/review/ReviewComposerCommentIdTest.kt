package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import org.junit.Rule

/** The ID that a copied prompt and the saved comment share. */
@OptIn(ExperimentalTestApi::class)
class ReviewComposerCommentIdTest {
    @get:Rule
    val reviewStores = ReviewStoreLeakRule()

    private val root: Path = Files.createTempDirectory("ciacola-review-composer-id-")

    @AfterTest
    fun tearDown() {
        reviewStores.closeAll()
        root.toFile().deleteRecursively()
    }

    @Test
    fun aCopiedPromptNamesTheQueuedCommentAndTheNextCommentGetsAnotherId() = runComposeUiTest {
        val copied = mutableListOf<String>()
        val store = reviewStores.track(
            ReviewCommentStore(
                storyboardDir = root.resolve("talk"),
                workspaceRoot = root,
                envProvider = { null },
                systemPropertyProvider = { null },
                useWatchService = false,
                configFile = root.resolve("config").resolve(ReviewCommentStore.CONFIG_FILE_NAME),
                clipboardWriter = { copied += it },
            ),
        )
        val queued = mutableListOf<SlideReviewComment>()
        val pending = PendingReviewSelection(
            stageX = 100f,
            stageY = 100f,
            selectionBounds = null,
            target = ReviewTargetHit(kind = "Text", label = "Title"),
            sceneHeader = "",
            stageFormatSize = IntSize(1280, 720),
            capturedBitmap = null,
        )
        setContent {
            val note = rememberTextFieldState("first")
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(960.dp, 540.dp)) {
                    // The composer stays on screen, as when an equal selection opens at once.
                    AnchoredCommentComposerPopup(
                        pending = pending,
                        store = store,
                        themePresetName = "Dark",
                        outerBoundsInRoot = Rect(0f, 0f, 960f, 540f),
                        stageBoundsInRoot = Rect(0f, 0f, 960f, 540f),
                        noteState = note,
                        onDismiss = {},
                        onSubmit = { comment, _, _ ->
                            queued += comment
                            note.setTextAndPlaceCursorAtEnd("second")
                        },
                    )
                }
            }
        }
        waitForIdle()

        repeat(2) { round ->
            onNodeWithTag("ciacola-review-composer-copy-prompt").performClick()
            waitUntil(timeoutMillis = 10_000) { copied.size == round + 1 }
            onNodeWithTag("ciacola-review-queue-button").performClick()
            waitForIdle()
            assertEquals(round + 1, queued.size)
            assertContains(copied[round], "Comment ID: `${queued[round].id}`")
            assertContains(copied[round], "Stage position (1280x720): (100, 100)")
            assertContains(store.formatAgentMessage(listOf(queued[round])), "Stage position (1280x720): (100, 100)")
        }

        assertEquals(listOf("first", "second"), queued.map { it.note })
        assertNotEquals(queued[0].id, queued[1].id, "two saved comments never share an ID")
    }
}
