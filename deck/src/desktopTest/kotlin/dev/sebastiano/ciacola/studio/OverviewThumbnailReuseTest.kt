package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewCardDecorator
import dev.bnorm.storyboard.easel.overview.LocalOverviewCardReorder
import dev.bnorm.storyboard.easel.overview.rememberOverviewVisibility
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSlideEdits
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.rememberDocumentStoryboard
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * An edit made with the Overview open draws again only the thumbnails of the slides that look
 * different after it. Each thumbnail drawn starts a session of its own, which these tests count.
 */
@OptIn(ExperimentalTestApi::class)
class OverviewThumbnailReuseTest {

    private val drawn = mutableListOf<String>()
    private val moves = mutableListOf<Pair<Int, Int>>()
    private lateinit var animatic: Animatic

    private fun slide(id: String, font: String? = null) = SlideSpec(
        id = id,
        title = "Title $id",
        beats = listOf(BeatSpec()),
        nodes = listOf(
            NodeSpec(
                id = "$id-text",
                frame = FrameSpec(100.0, 100.0, 1600.0, 300.0),
                text = TextPayload(value = RichTextValue.Plain("Text of $id"), font = font),
            ),
        ),
    )

    /** Enough slides for the Overview to open as a grid, all of them on screen. */
    private val slides = List(14) { slide("s$it") }

    private fun ComposeUiTest.settle() {
        mainClock.advanceTimeBy(1_000)
        waitForIdle()
    }

    private fun ComposeUiTest.showOverview(slides: List<SlideSpec>, base: DeckDocument = DeckDocument(id = "reuse", title = "Reuse")): DeckDocumentStore {
        val store = DeckDocumentStore(base.copy(slides = slides), initialLoad = DeckLoadState.Loaded)
        setContent {
            val config = remember { DocumentRenderConfig() }
            val document = store.document
            val overview = rememberOverviewStoryboard(document, config) { thumbnail ->
                drawn += thumbnail.slides.first().id
                RenderSession.forStill(documentSnapshot = thumbnail)
            }
            val story = rememberDocumentStoryboard(remember { RenderSession.forPresent(store = store) }, config)
            animatic = rememberAnimatic(storyboard = { story })
            val providers = rememberOverviewSlideProviders(document.slides.filterNot { it.skipped }, document.slides)
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(
                    *providers.localValues(),
                    LocalOverviewCardReorder provides { from, to -> moves += from to to },
                    // Stands in for the card's slide menu, which acts on the scene index it is given.
                    LocalOverviewCardDecorator provides { sceneIndex, card ->
                        Box {
                            card()
                            Box(
                                Modifier.size(12.dp).testTag("delete-$sceneIndex").clickable {
                                    val id = store.document.slides.filterNot { it.skipped }[sceneIndex].id
                                    store.edit("Delete") { DeckSlideEdits.deleteSlide(it, id).first }
                                },
                            )
                        }
                    },
                ) {
                    Box(Modifier.size(1280.dp, 800.dp)) {
                        EaselOverview(
                            animatic = animatic,
                            visibility = rememberOverviewVisibility(initiallyVisible = true),
                            previewStoryboard = overview,
                        ) { Easel(animatic) }
                    }
                }
            }
        }
        settle()
        return store
    }

    /** The slides whose thumbnail is drawn again for [change]. */
    private fun ComposeUiTest.drawnFor(store: DeckDocumentStore, change: (DeckDocument) -> DeckDocument): Set<String> {
        drawn.clear()
        runOnIdle { store.edit("Edit") { change(it) } }
        settle()
        return drawn.toSet()
    }

    private fun DeckDocument.withSlide(id: String, change: (SlideSpec) -> SlideSpec) =
        copy(slides = slides.map { if (it.id == id) change(it) else it })

    @Test
    fun `slide edits draw only the thumbnails of the slides that change`() = runComposeUiTest {
        val store = showOverview(slides)
        assertEquals(slides.map { it.id }.toSet(), drawn.toSet(), "every slide is on screen")
        val edits = listOf<Triple<String, Set<String>, (DeckDocument) -> DeckDocument>>(
            Triple("reorder", emptySet()) { DeckSlideEdits.moveSlideNextTo(it, "s1", "s6", after = true) },
            Triple("duplicate", setOf("s1-copy")) { DeckSlideEdits.duplicateSlide(it, "s1").first },
            Triple("skip", emptySet()) { d -> d.withSlide("s1") { it.copy(skipped = true) } },
            Triple("delete", emptySet()) { DeckSlideEdits.deleteSlide(it, "s1").first },
            Triple("notes", emptySet()) { d -> d.withSlide("s1") { it.copy(beats = listOf(BeatSpec(notes = "Say hello"))) } },
            Triple("edit", setOf("s1")) { d -> d.withSlide("s1") { it.copy(background = Fill.Solid("#184E68")) } },
        )
        val redrawn = edits.associate { (name, _, change) ->
            name to drawnFor(store, change).also {
                runOnIdle { store.undo() }
                settle()
            }
        }
        assertEquals(edits.associate { (name, expected, _) -> name to expected }, redrawn)
    }

    @Test
    fun `a theme edit draws every thumbnail again`() = runComposeUiTest {
        val base = DeckDocument(id = "reuse", title = "Reuse", defaultTheme = "dark", themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")))
        val store = showOverview(slides, base)
        val redrawn = drawnFor(store) { it.copy(themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("canvas" to "#184E68")))) }
        assertEquals(slides.map { it.id }.toSet(), redrawn)
    }

    @Test
    fun `a stage size edit draws every thumbnail again`() = runComposeUiTest {
        val store = showOverview(slides)
        val redrawn = drawnFor(store) { it.copy(stage = StageSize(width = 1600, height = 900)) }
        assertEquals(slides.map { it.id }.toSet(), redrawn)
    }

    @Test
    fun `a font edit draws the thumbnails of the slides that use the font again`() = runComposeUiTest {
        val font = DeckFontDeclaration(family = "Reuse Sans", system = true)
        val store = showOverview(slides.map { if (it.id == "s2") slide("s2", font = "Reuse Sans") else it }, DeckDocument(id = "reuse", title = "Reuse", fonts = listOf(font)))
        assertEquals(setOf("s2"), drawnFor(store) { it.copy(fonts = listOf(font.copy(weight = 700))) })
    }

    @Test
    fun `an edit to a zoom target draws the slide that zooms into it again`() = runComposeUiTest {
        val hub = SlideSpec(id = "s0", title = "Hub", nodes = listOf(NodeSpec(id = "zoom", frame = FrameSpec(480.0, 270.0, 960.0, 540.0), zoom = ZoomPayload(target = "s5"))))
        val store = showOverview(listOf(hub) + slides.drop(1))
        assertEquals(setOf("s0", "s5"), drawnFor(store) { d -> d.withSlide("s5") { it.copy(background = Fill.Solid("#184E68")) } })
    }

    @Test
    fun `the grid stays where it is when its first card moves away`() = runComposeUiTest {
        val store = showOverview(List(60) { slide("s$it") })
        val top = onNodeWithTag("easel-overview-grid-card-0", useUnmergedTree = true).getBoundsInRoot().top
        drawnFor(store) { DeckSlideEdits.moveSlideNextTo(it, "s0", "s5", after = true) }
        assertEquals(top, onNodeWithTag("easel-overview-grid-card-0", useUnmergedTree = true).getBoundsInRoot().top)
        onNodeWithTag("easel-overview-grid-caption-0", useUnmergedTree = true).assertTextContains("Title s1", substring = true)
    }

    @Test
    fun `the grid stays where it was scrolled to when a slide is added or removed`() = runComposeUiTest {
        val store = showOverview(List(60) { slide("s$it") })
        onNodeWithTag("easel-overview-grid", useUnmergedTree = true).performScrollToIndex(24)
        settle()
        fun cardTop() = onNodeWithTag("easel-overview-grid-card-24", useUnmergedTree = true).getBoundsInRoot().top
        val top = cardTop()

        drawnFor(store) { DeckSlideEdits.duplicateSlide(it, "s59").first }
        assertEquals(top, cardTop(), "adding a slide")

        drawnFor(store) { DeckSlideEdits.deleteSlide(it, "s59").first }
        assertEquals(top, cardTop(), "removing a slide")
    }

    @Test
    fun `a card that moved acts on its slide at its new place`() = runComposeUiTest {
        val store = showOverview(slides)
        drawnFor(store) { DeckSlideEdits.moveSlideNextTo(it, "s1", "s6", after = true) }

        onNodeWithTag("easel-overview-grid-card-6", useUnmergedTree = true).performClick()
        settle()
        assertEquals(6, animatic.targetIndex.sceneIndex, "the click selects the moved slide")

        onNodeWithTag("delete-6", useUnmergedTree = true).performClick()
        settle()
        assertEquals(slides.map { it.id } - "s1", store.document.slides.map { it.id })
    }

    @Test
    fun `dragging a card onto another one moves its slide there`() = runComposeUiTest {
        showOverview(slides)
        val from = onNodeWithTag("easel-overview-grid-card-1", useUnmergedTree = true).getBoundsInRoot()
        val to = onNodeWithTag("easel-overview-grid-card-3", useUnmergedTree = true).getBoundsInRoot()
        onNodeWithTag("easel-overview-grid-card-1", useUnmergedTree = true).performMouseInput {
            moveTo(center)
            press()
            repeat(10) { moveBy(Offset((to.left - from.left).toPx() / 10f, 0f)) }
            release()
        }
        settle()
        assertEquals(listOf(1 to 3), moves)
    }
}
