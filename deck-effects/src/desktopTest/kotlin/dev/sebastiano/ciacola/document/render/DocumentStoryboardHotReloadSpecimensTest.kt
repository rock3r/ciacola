package dev.sebastiano.ciacola.document.render

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.material.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

@OptIn(ExperimentalTestApi::class)
class DocumentStoryboardHotReloadSpecimensTest {

    @Test
    fun updatingConfigSpecimensInPlaceReplacesMissingPlaceholderWithoutResettingAnimatic() = runComposeUiTest {
        val doc = DeckDocument(
            id = "storyboard-hotreload",
            defaultTheme = "dark",
            themes = mapOf(
                "dark" to DeckThemeSpec(
                    preset = "stageDark",
                    colors = mapOf("canvas" to "#111827", "ink" to "#F8FAFC"),
                ),
            ),
            slides = listOf(
                SlideSpec(id = "s1", title = "Slide 1", background = Fill.Solid("#111827")),
                SlideSpec(
                    id = "s2",
                    title = "Slide 2",
                    background = Fill.Solid("#111827"),
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "sp1",
                            frame = FrameSpec(x = 120.0, y = 120.0, w = 600.0, h = 300.0),
                            specimen = SpecimenPayload(ref = "demo.hotWidget"),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(initialDocument = doc, initialLoad = DeckLoadState.Loaded)
        var specimensState by mutableStateOf(DeckSpecimenRegistry.Empty)
        lateinit var builtStoryboard: Storyboard
        lateinit var animatic: Animatic
        lateinit var scope: CoroutineScope

        setContent {
            val session = remember { RenderSession.forPresent(store, freeClockMillis = { 0L }) }
            val storyboard = rememberDocumentStoryboard(
                session = session,
                config = DocumentRenderConfig(
                    themeName = "dark",
                    specimens = specimensState,
                ),
            )
            builtStoryboard = storyboard
            scope = rememberCoroutineScope()
            Box(Modifier.size(960.dp, 540.dp)) {
                animatic = rememberAnimatic(storyboard = { storyboard })
                Easel(animatic)
            }
        }

        waitForIdle()
        val initialStoryboard = builtStoryboard

        // Navigate to Slide 2, Beat 1 before hot reload.
        runOnIdle { scope.launch { animatic.jumpTo(Storyboard.Index(1, 1)) } }
        waitForIdle()
        assertEquals(Storyboard.Index(1, 1), animatic.currentIndex)
        onNodeWithText("Missing specimen: demo.hotWidget").assertIsDisplayed()

        // Hot-reload specimen registry in place -> stage renders live specimen without rebuilding Storyboard or resetting Animatic.
        runOnIdle {
            specimensState = deckSpecimens {
                specimen("demo.hotWidget", label = "Hot Widget") {
                    content {
                        Box(Modifier.fillMaxSize()) {
                            Text("Live Hot Widget Rendered")
                        }
                    }
                }
            }
        }
        waitForIdle()

        assertSame(initialStoryboard, builtStoryboard)
        assertEquals(Storyboard.Index(1, 1), animatic.currentIndex)
        onNodeWithText("Missing specimen: demo.hotWidget").assertDoesNotExist()
        onNodeWithText("Live Hot Widget Rendered").assertIsDisplayed()
    }
}
