package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalStudioReducedMotion
import dev.sebastiano.ciacola.ui.ProvideStudioMotion
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The App Bar that the top edge reveals while presenting only fades, with StudioMotion.Quick, and
 * appears at once with Reduce motion on (#507). Frame by frame, with the test clock stopped.
 */
@OptIn(ExperimentalTestApi::class)
class StudioRevealBarMotionTest {

    /** How red the bar's centre is a few frames after the pointer touches the top edge, and once settled. */
    private fun ComposeUiTest.revealRedness(reducedMotion: Boolean): Pair<Float, Float> {
        val store = createLoadedTestDeckStore()
        lateinit var shellWorkspace: StudioWorkspaceController
        setContent {
            val specimens = AllDocumentDecks.foundation.specimens
            val timelineController = remember { DocumentTimelineController(store = store, specimens = specimens) }
            val elementController = remember { DocumentElementInspectorController(store = store, specimens = specimens) }
            val workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = timelineController,
                    elementController = elementController,
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                )
            }
            workspace.timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true)
            shellWorkspace = workspace
            CompositionLocalProvider(LocalStudioReducedMotion provides reducedMotion) {
                ProvideStudioMotion {
                    CiacolaJewelTheme(isDark = true) {
                        Box(Modifier.size(800.dp, 500.dp)) {
                            StudioShell(
                                workspace = workspace,
                                appBar = { Box(Modifier.size(800.dp, 36.dp).background(Color.Red).testTag("fake-app-bar")) },
                                themeSheet = {},
                            ) {
                                Box(Modifier.fillMaxSize().background(Color.Black))
                            }
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { shellWorkspace.switchMode(StudioMode.Present) }
        waitForIdle()
        mainClock.autoAdvance = false
        onNodeWithTag("ciacola-present-reveal-zone").performMouseInput { moveTo(center) }
        repeat(3) { mainClock.advanceTimeByFrame() }
        val early = barRedness()
        mainClock.advanceTimeBy(300)
        val settled = barRedness()
        return early to settled
    }

    private fun ComposeUiTest.barRedness(): Float {
        val pixels = onRoot().captureToImage().toPixelMap()
        // Below the 6dp reveal zone, inside the 36dp bar.
        return pixels[pixels.width / 2, 20].red
    }

    @Test
    fun `with Reduce motion on the reveal bar is fully shown on the first frames`() = runComposeUiTest {
        val (early, settled) = revealRedness(reducedMotion = true)
        assertTrue(settled > 0.95f, "the bar is shown once settled (red $settled)")
        assertTrue(early > 0.95f, "the bar must not fade in with Reduce motion on (red $early after 3 frames)")
    }

    @Test
    fun `with Reduce motion off the reveal bar fades in`() = runComposeUiTest {
        val (early, settled) = revealRedness(reducedMotion = false)
        assertTrue(settled > 0.95f, "the bar is shown once settled (red $settled)")
        assertTrue(early < 0.9f, "the bar fades in with StudioMotion.Quick (red $early after 3 frames)")
    }
}
