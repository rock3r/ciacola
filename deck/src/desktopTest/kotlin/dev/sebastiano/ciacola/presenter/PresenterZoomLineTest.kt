package dev.sebastiano.ciacola.presenter

import dev.sebastiano.ciacola.studio.shortcutTestHost
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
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

/** The Presenter notes header says where a zoom transition goes next. */
@OptIn(ExperimentalTestApi::class)
class PresenterZoomLineTest {

    private val doc = DeckDocument(
        id = "presenter-zoom",
        title = "Presenter zoom",
        slides = listOf(
            SlideSpec(
                id = "hub",
                title = "Agenda",
                nodes = listOf(NodeSpec(id = "toA", frame = FrameSpec(160.0, 380.0, 480.0, 270.0), zoom = ZoomPayload(target = "a"))),
                transition = TransitionSpec(type = TransitionType.Zoom, via = "toA"),
            ),
            SlideSpec(id = "a", title = "Section A", transition = TransitionSpec(type = TransitionType.Zoom, direction = "out", via = "toA")),
            SlideSpec(id = "hub-return", reprise = "hub"),
        ),
    )

    @Test
    fun `the notes header names the zoom target and the hub it returns to`() = runComposeUiTest {
        val storyboard = buildDocumentStoryboard(session = RenderSession.forStill(documentSnapshot = doc), config = DocumentRenderConfig())
        var scene by mutableIntStateOf(0)
        setContent {
            key(scene) {
                val animatic = rememberAnimatic(initialIndex = Storyboard.Index(scene, 0), storyboard = { storyboard })
                val controller = remember(animatic) {
                    PresenterController(
                        initialAnimatic = animatic,
                        documentProvider = { doc },
                        onSaveSpeakerNote = { _, _, _ -> true },
                        initialNotesFontSizeSp = 24f,
                        onNotesFontSizeChanged = { },
                        wallClockProvider = { "14:30" },
                    )
                }
                DeckTextRendererProvider(DefaultMagicTextV2Renderer) {
                    CiacolaJewelTheme(isDark = true) {
                        Box(Modifier.size(1200.dp, 700.dp)) { PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost()) }
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-zoom", useUnmergedTree = true).assertTextEquals("Zooms into Section A")
        scene = 1
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-zoom", useUnmergedTree = true).assertTextEquals("Returns to Agenda")
        scene = 2
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-zoom", useUnmergedTree = true).assertDoesNotExist()
    }
}
