package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideBadgeProvider
import dev.bnorm.storyboard.easel.overview.LocalOverviewSlideTitleProvider
import dev.bnorm.storyboard.easel.overview.rememberOverviewVisibility
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.DeckTextRendererProvider
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.render.DefaultMagicTextV2Renderer
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** Reprise slides (zoom navigation) carry a "Return to <hub>" badge on their Overview card. */
@OptIn(ExperimentalTestApi::class)
class OverviewRepriseBadgeTest {

    private val doc = DeckDocument(
        id = "reprise-badge",
        title = "Reprise badge",
        slides = listOf(
            SlideSpec(
                id = "hub",
                title = "Agenda",
                nodes = listOf(NodeSpec(id = "toA", frame = FrameSpec(160.0, 380.0, 480.0, 270.0), zoom = ZoomPayload(target = "a"))),
                transition = TransitionSpec(type = TransitionType.Zoom, via = "toA"),
            ),
            SlideSpec(id = "a", title = "Section A", transition = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "toA")),
            SlideSpec(id = "hub-return", reprise = "hub"),
            SlideSpec(id = "skipped", skipped = true),
        ),
    )

    @Test
    fun `only reprise cards are badged, with the hub's title`() {
        val nonSkipped = doc.slides.filterNot { it.skipped }
        assertEquals(listOf(null, null, "Return to Agenda"), buildOverviewSlideBadges(nonSkipped))
    }

    @Test
    fun `the badge names an untitled hub by its place`() {
        val untitled = doc.slides.map { if (it.id == "hub") it.copy(title = " ") else it }
        assertEquals(listOf(null, null, "Return to Slide 1"), buildOverviewSlideBadges(untitled.filterNot { it.skipped }, untitled))
    }

    private fun ComposeUiTest.showOverview(d: DeckDocument) {
        val nonSkipped = d.slides.filterNot { it.skipped }
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(documentSnapshot = d), config = DocumentRenderConfig())
        setContent {
            val animatic = rememberAnimatic(initialIndex = Storyboard.Index(0, 0), storyboard = { storyboard })
            val providers = rememberOverviewSlideProviders(nonSkipped)
            DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
                CiacolaJewelTheme(isDark = true) {
                    CompositionLocalProvider(
                        LocalOverviewSlideTitleProvider provides providers.titleProvider,
                        LocalOverviewSlideBadgeProvider provides providers.badgeProvider,
                    ) {
                        Box(Modifier.size(1280.dp, 800.dp)) {
                            EaselOverview(animatic = animatic, visibility = rememberOverviewVisibility(initiallyVisible = true)) {
                                Easel(animatic)
                            }
                        }
                    }
                }
            }
        }
        mainClock.advanceTimeBy(600)
        waitForIdle()
    }

    @Test
    fun `strip cards append the badge to the slide number`() = runComposeUiTest {
        showOverview(doc)
        onNodeWithText("#03 · Return to Agenda", useUnmergedTree = true).assertExists()
        onNodeWithText("#01", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `grid cards show the badge under the caption`() = runComposeUiTest {
        // Grid mode is the default for large decks.
        showOverview(doc.copy(slides = doc.slides + List(14) { SlideSpec(id = "filler-$it") }))
        onNodeWithTag("easel-overview-grid-badge-2", useUnmergedTree = true).assertTextEquals("Return to Agenda")
        onNodeWithTag("easel-overview-grid-badge-0", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("easel-overview-grid-badge-1", useUnmergedTree = true).assertDoesNotExist()
    }
}
