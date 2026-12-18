package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.window.setContent
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.createLoadedTestDeckStore
import dev.sebastiano.ciacola.decks.AllDocumentDecks
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorWindow
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintWindow
import dev.sebastiano.ciacola.loadFoundationTestDocument
import dev.sebastiano.ciacola.presenter.DisplayRoutingAdapter
import dev.sebastiano.ciacola.presenter.DisplayScreenInfo
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.review.ReviewCommentStore
import dev.sebastiano.ciacola.review.rememberReviewStageCoordinator
import dev.sebastiano.ciacola.review.rememberSlideReviewWindow
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import java.awt.Rectangle
import java.nio.file.Files
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * The side windows put their own items into Studio's menu bar (Show, Window, and Deck ▸ Theme, Linter
 * and Review Comments). While the deck has nothing to show, those items follow the same rule as
 * Studio's own items ([StudioNoUsableDeck.allows]), read from a real [JMenuBar].
 */
@OptIn(ExperimentalTestApi::class)
class StudioSideWindowMenusTest {

    private val actions = StudioMenuActions(
        onOpenDeck = {},
        onExportPdf = {},
        onExportVideo = {},
        onExportSlideImage = {},
        isExporting = false,
        reducedMotion = false,
        onToggleReducedMotion = {},
        ambientLoopsPaused = false,
        onToggleAmbientLoopsPaused = {},
    )

    /** One screen, so Show ▸ Present on Display has an item. */
    private class OneScreen : DisplayRoutingAdapter {
        override fun screens(): List<DisplayScreenInfo> =
            listOf(DisplayScreenInfo("laptop", "Display 1", Rectangle(0, 0, 1512, 982), isPrimary = true, isBuiltIn = true))

        override fun presentStoryOn(screen: DisplayScreenInfo): Boolean = false

        override fun swapAudienceAndPresenter(): Boolean = false
    }

    @Test
    fun sideWindowItemsFollowTheDeck() = runComposeUiTest {
        val good = createLoadedTestDeckStore()
        val ws = workspace(good)
        val dir = Files.createTempDirectory("ciacola-side-window-menus-")
        val reviewStore = ReviewCommentStore(
            storyboardDir = Files.createDirectories(dir.resolve(".storyboard")),
            workspaceRoot = dir,
            defaultDeckId = "test-deck",
            envProvider = { null },
            systemPropertyProvider = { null },
        )
        val lintWindow = DocumentDeckLintWindow(controller = ws.lintController)
        val themeWindow = DocumentThemeInspectorWindow(controller = ws.themeController)
        val bar = JMenuBar()
        try {
            setContent {
                val timeline = rememberDocumentTimelineWindow(controller = ws.timelineController, initialDocked = true)
                ws.timelineWindow = timeline
                val deck = remember { buildFoundationTestStoryboard() }
                val animatic = rememberAnimatic(storyboard = { deck })
                val presenter = remember(animatic) {
                    PresenterWindow(
                        controller = PresenterController(initialAnimatic = animatic, displayRouter = OneScreen()),
                        commandBindings = Modifier,
                    )
                }
                val review = rememberSlideReviewWindow(
                    animatic = animatic,
                    store = reviewStore,
                    stageCoordinator = rememberReviewStageCoordinator(),
                )
                val sections = StudioMenuSections(
                    stageWindowItems = {},
                    deckItems = {},
                    showItems = { with(presenter) { Menu() } },
                    timelineItems = { with(timeline) { Menu() } },
                    reviewItems = { with(review) { Menu() } },
                    themeItems = { with(themeWindow) { Menu() } },
                    linterItems = { with(lintWindow) { Menu() } },
                    insightsSettingsItem = {},
                    inspectorTabItems = {},
                )
                val parent = rememberCompositionContext()
                DisposableEffect(Unit) {
                    val composition = bar.setContent(parent) { StudioMenus(ws, actions, sections) }
                    onDispose { composition.dispose() }
                }
            }
            waitForIdle()
            val sideItems = listOf(
                "Show ▸ Jump to Slide…",
                "Show ▸ Present on Display ▸ Display 1",
                "Window ▸ Zoom Timeline to Fit",
                "Deck ▸ Linter ▸ Lint Current Slide",
                "Deck ▸ Linter ▸ Audit Full Deck",
                "Deck ▸ Review Comments ▸ Show Stage Pins & Toolbar",
            )
            val usable = enabled(bar)
            for (item in sideItems) assertEquals(true, usable[item], "$item works on a usable deck ($usable)")
            assertTrue(usable.filterKeys { it.startsWith("Deck ▸ Theme ▸ ") && "Motion" !in it }.values.all { it })

            // A broken deck: every side-window item is off, except Studio's own motion setting.
            ws.store = brokenStore()
            waitForIdle()
            val off = enabled(bar)
            val sideWindowMenus = listOf("Show ▸ ", "Window ▸ Zoom", "Deck ▸ Linter ▸ ", "Deck ▸ Review Comments ▸ ", "Deck ▸ Theme ▸ ")
            val stillOn = off.filter { (path, on) ->
                on && sideWindowMenus.any { path.startsWith(it) } && !path.startsWith("Deck ▸ Theme ▸ Motion ▸ ")
            }
            assertEquals(emptyMap(), stillOn, "no side-window item runs on a broken deck")
            assertTrue(off.filterKeys { it.startsWith("Deck ▸ Theme ▸ Motion ▸ ") }.values.all { it }, "Motion stays on")

            // An empty deck keeps the deck theme, as the App Bar does.
            ws.store = createLoadedTestDeckStore(loadFoundationTestDocument().copy(slides = emptyList()))
            waitForIdle()
            val empty = enabled(bar)
            val themes = empty.filterKeys { it.startsWith("Deck ▸ Theme ▸ ") && "Motion" !in it }
            assertTrue(themes.isNotEmpty() && themes.values.all { it }, "an empty deck can change its theme: $themes")
            assertEquals(false, empty["Deck ▸ Linter ▸ Lint Current Slide"], "there is no slide to lint")
            assertEquals(false, empty["Window ▸ Zoom Timeline to Fit"])

            ws.store = good
            waitForIdle()
            val back = enabled(bar)
            for (item in sideItems) assertEquals(true, back[item], "$item works again on a usable deck")
        } finally {
            reviewStore.close()
            dir.toFile().deleteRecursively()
        }
    }

    /** Whether each item of the menu bar is enabled, by its path (`Show ▸ Jump to Slide…`). */
    private fun enabled(bar: JMenuBar): Map<String, Boolean> =
        (0 until bar.menuCount).flatMap { items(bar.getMenu(it)) }.associate { (path, item) -> path to item.isEnabled }

    private fun items(menu: JMenu, path: String = menu.text): List<Pair<String, JMenuItem>> =
        (0 until menu.itemCount).mapNotNull { menu.getItem(it) }.flatMap { item ->
            if (item is JMenu) items(item, "$path ▸ ${item.text}") else listOf("$path ▸ ${item.text}" to item)
        }

    private fun workspace(store: DeckDocumentStore): StudioWorkspaceController {
        val specimens = AllDocumentDecks.foundation.specimens
        return StudioWorkspaceController(
            store = store,
            timelineController = DocumentTimelineController(store = store, specimens = specimens),
            elementController = DocumentElementInspectorController(store = store, specimens = specimens),
            themeController = DocumentThemeInspectorController(store = store),
            lintController = DocumentDeckLintController(store = store, specimens = specimens),
        )
    }

    private fun brokenStore(): DeckDocumentStore = DeckDocumentStore().apply {
        markLoadInvalid(assertIs<DeckDecodeResult.Failure>(DeckDocumentCodec.decode("""{ "format": 1, "slides": [""")).errors)
    }
}
