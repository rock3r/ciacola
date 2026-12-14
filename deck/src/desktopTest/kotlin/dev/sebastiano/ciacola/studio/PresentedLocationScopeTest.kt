package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Studio's app root reads the slide and build step on stage only through [PresentedLocationScope]
 * (#228). A move on the stage recomposes that scope with the new location and leaves the composable
 * that calls it alone.
 */
@OptIn(ExperimentalTestApi::class)
class PresentedLocationScopeTest {

    private val doc = DeckDocument(
        id = "presented-location",
        title = "Presented location",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "One",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(NodeSpec(id = "n1", text = TextPayload(value = RichTextValue.Plain("Slide 1")))),
            ),
            SlideSpec(
                id = "s2",
                title = "Two",
                beats = listOf(BeatSpec()),
                nodes = listOf(NodeSpec(id = "n2", text = TextPayload(value = RichTextValue.Plain("Slide 2")))),
            ),
        ),
    )

    @Test
    fun aMoveOnStageRecomposesTheScopeButNotItsCaller() = runComposeUiTest {
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(doc), config = DocumentRenderConfig())
        var callerCompositions = 0
        val seen = mutableListOf<Pair<Int, Int>>()
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            callerCompositions++
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
            PresentedLocationScope(animatic) { sceneIndex, beatIndex ->
                seen += sceneIndex to beatIndex
            }
        }
        waitForIdle()
        assertEquals(0 to 0, seen.last())
        val callerBefore = callerCompositions

        for (target in listOf(Storyboard.Index(0, 1), Storyboard.Index(0, 2), Storyboard.Index(1, 0))) {
            runOnIdle { scope.launch { animatic.jumpTo(target) } }
            waitForIdle()
            assertEquals(target.sceneIndex to target.frameIndex, seen.last(), "the scope shows the location on stage")
        }

        assertEquals(callerBefore, callerCompositions, "a move on stage must not recompose the caller")
    }

    @Test
    fun thePresentedSlideIsFoundInTheDocumentByItsId() = runComposeUiTest {
        val withSkipped = doc.copy(slides = listOf(doc.slides[0].copy(id = "hidden", skipped = true)) + doc.slides)
        val active = withSkipped.slides.filterNot { it.skipped }
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(withSkipped), config = DocumentRenderConfig())
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope
        setContent {
            scope = rememberCoroutineScope()
            animatic = rememberAnimatic(storyboard = { storyboard })
        }
        waitForIdle()
        runOnIdle { assertEquals(1, animatic.presentedDocumentSlideIndex(withSkipped, active)) }
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 0)) } }
        waitForIdle()
        runOnIdle { assertEquals(2, animatic.presentedDocumentSlideIndex(withSkipped, active)) }
        runOnIdle { assertEquals(null, animatic.presentedDocumentSlideIndex(doc.copy(slides = emptyList()), active)) }
    }
}
