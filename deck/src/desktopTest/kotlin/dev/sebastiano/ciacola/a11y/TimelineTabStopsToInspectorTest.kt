package dev.sebastiano.ciacola.a11y

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.studio.StudioUnifiedInspectorPane
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.studio.StudioShell
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.studio.studioKeyTestHost
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Tab from the stage reaches the inspector's Design tab in a fixed number of presses (#510): the
 * timeline's header band and its track list are one Tab stop each, however long the deck is.
 */
@OptIn(ExperimentalTestApi::class)
class TimelineTabStopsToInspectorTest {

    private val stage = "fake-stage"
    // The Design | Animate tab strip is one Tab stop (#152).
    private val designTab = "ciacola-studio-tab-row"

    private fun ComposeUiTest.showStudio(document: DeckDocument) {
        val store = createLoadedTestDeckStore(document)
        val stageFocus = FocusRequester()
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(document), config = DocumentRenderConfig())
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val scope = rememberCoroutineScope()
            val specimens = AllDocumentDecks.foundation.specimens
            val timelineController = remember { DocumentTimelineController(store = store, specimens = specimens) }
            val workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    timelineController = timelineController,
                    elementController = DocumentElementInspectorController(store = store, specimens = specimens),
                    themeController = DocumentThemeInspectorController(store = store),
                    lintController = DocumentDeckLintController(store = store, specimens = specimens),
                    initialInspectorWidthDp = 388f,
                )
            }
            val timelineWindow = rememberDocumentTimelineWindow(
                controller = timelineController,
                // As in the app: the unified inspector (Design, Animate) sits right of the timeline.
                trailingPane = { StudioUnifiedInspectorPane(workspace = workspace, animatic = animatic, scope = scope) },
                initialDocked = true,
                initialExpanded = true,
            )
            workspace.timelineWindow = timelineWindow
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_400.dp, 900.dp).studioKeyTestHost(workspace)) {
                    StudioShell(workspace = workspace, appBar = {}, themeSheet = {}) {
                        timelineWindow.decorator.decorate {
                            Box(Modifier.fillMaxSize().focusRequester(stageFocus).focusable().testTag(stage))
                        }
                    }
                }
            }
        }
        waitForIdle()
        runOnIdle { stageFocus.requestFocus() }
        waitForIdle()
    }

    private fun ComposeUiTest.focused(): SemanticsNode? =
        onAllNodes(isFocused(), useUnmergedTree = true).fetchSemanticsNodes().firstOrNull()

    private fun SemanticsNode?.name(): String {
        if (this == null) return "(nothing)"
        val tag = config.getOrNull(SemanticsProperties.TestTag)
        val description = config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
        return listOfNotNull(tag, description).joinToString(" / ").ifEmpty { "(untagged)" }
    }

    /** The stops Tab (or Shift+Tab) visits from the focused node until [target], [target] included. */
    private fun ComposeUiTest.walk(target: String, backwards: Boolean = false, limit: Int = 120): List<String> {
        val stops = mutableListOf<String>()
        repeat(limit) {
            onRoot().performKeyInput {
                if (backwards) withKeyDown(Key.ShiftLeft) { pressKey(Key.Tab) } else pressKey(Key.Tab)
            }
            waitForIdle()
            val node = focused()
            stops += node.name()
            if (node?.config?.getOrNull(SemanticsProperties.TestTag) == target) return stops
        }
        error("Tab never reached $target in $limit presses:\n${stops.joinToString("\n")}")
    }

    /** The foundation deck, its slides repeated [times] times under new ids. */
    private fun longDeck(times: Int): DeckDocument {
        val base = loadFoundationTestDocument()
        return base.copy(slides = (0 until times).flatMap { copy -> base.slides.map { it.copy(id = "${it.id}-copy$copy") } })
    }

    @Test
    fun `Tab from the stage reaches the Design tab in the same number of presses for a short and a long deck`() {
        val short = loadFoundationTestDocument()
        val long = longDeck(times = 6)
        val shortWalk = runStudioWalk(short)
        val longWalk = runStudioWalk(long)
        println("TAB_WALK ${short.slides.size} slides: ${shortWalk.size} presses\n" + shortWalk.joinToString("\n") { "  $it" })
        println("TAB_WALK ${long.slides.size} slides: ${longWalk.size} presses")
        assertTrue(long.slides.size >= short.slides.size * 6)
        assertEquals(shortWalk.size, longWalk.size, "the walk must not grow with the deck:\n$shortWalk\n$longWalk")
        val bandStops = shortWalk.count { it.startsWith("ciacola-timeline-header-band") }
        val trackStops = shortWalk.count { it.startsWith("ciacola-doc-timeline-track-list") }
        assertEquals(1, bandStops, "the header band is one stop")
        assertEquals(1, trackStops, "the track list is one stop")
        val leaked = shortWalk.filter { it.startsWith("ciacola-header-") || it.startsWith("ciacola-doc-track-row-") }
        assertTrue(leaked.isEmpty(), "no header item or row is a stop of its own: $leaked")
        assertTrue(shortWalk.size <= 25, "a small, fixed number of presses: ${shortWalk.size}")
    }

    private fun runStudioWalk(document: DeckDocument): List<String> {
        var walk: List<String> = emptyList()
        runComposeUiTest {
            showStudio(document)
            check(focused()?.config?.getOrNull(SemanticsProperties.TestTag) == stage) { "the stage starts with focus" }
            walk = walk(designTab)
        }
        return walk
    }

    @Test
    fun `Shift+Tab from the Design tab crosses the track list and the header band once each`() = runComposeUiTest {
        showStudio(loadFoundationTestDocument())
        walk(designTab)
        val back = walk(stage, backwards = true)
        println("TAB_WALK_BACK ${back.size} presses\n" + back.joinToString("\n") { "  $it" })
        val bandIndex = back.indexOfFirst { it.startsWith("ciacola-timeline-header-band") }
        val tracksIndex = back.indexOfFirst { it.startsWith("ciacola-doc-timeline-track-list") }
        assertTrue(tracksIndex >= 0 && bandIndex > tracksIndex, "Shift+Tab meets the track list, then the header band: $back")
        assertEquals(1, back.count { it.startsWith("ciacola-timeline-header-band") })
        assertEquals(1, back.count { it.startsWith("ciacola-doc-timeline-track-list") })
    }
}
