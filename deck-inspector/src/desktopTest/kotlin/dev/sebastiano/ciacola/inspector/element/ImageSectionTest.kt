package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals

/** The Image section: source, fit, tint and an animated clip's playback (#154). */
@OptIn(ExperimentalTestApi::class)
class ImageSectionTest {

    private fun setup(select: String = "photo", beats: Int = 1): Pair<DeckDocumentStore, DocumentElementInspectorController> {
        val doc = DeckDocument(
            id = "image-doc",
            title = "Images",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = List(beats) { BeatSpec() },
                    nodes = listOf(
                        NodeSpec(id = "photo", frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 300.0), image = ImagePayload(src = "chris.png", fit = "contain")),
                        NodeSpec(id = "logo", frame = FrameSpec(x = 500.0, y = 0.0, w = 200.0, h = 200.0), image = ImagePayload(src = "logo.svg")),
                        NodeSpec(id = "clip", frame = FrameSpec(x = 0.0, y = 400.0, w = 400.0, h = 300.0), image = ImagePayload(src = "demo.webp")),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        controller.selectNode(select)
        return store to controller
    }

    private fun DeckDocumentStore.image(id: String) = document.slides.single().nodes.first { it.id == id }.image!!

    private fun ComposeUiTest.show(c: DocumentElementInspectorController) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2400.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
    }

    @Test
    fun fitAppliesToEverySelectedImage() = runComposeUiTest {
        val (store, c) = setup()
        c.selectNodes(setOf("photo", "logo"), primaryId = "photo")
        show(c)
        onNodeWithTag("ciacola-doc-inspector-image-section").assertExists()
        onNodeWithTag("ciacola-doc-image-fit", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("Stretch").performClick()
        waitForIdle()
        assertEquals("fill", store.image("photo").fit)
        assertEquals("fill", store.image("logo").fit)
    }

    @Test
    fun theSourceSavesToItsOwnImageAndLocksWithSeveralSelected() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val source = onNodeWithTag("ciacola-doc-image-source", useUnmergedTree = true)
        source.assertTextEquals("chris.png")
        source.performClick()
        source.performTextReplacement("seb.png")
        source.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("seb.png", store.image("photo").src)
        assertEquals("logo.svg", store.image("logo").src)

        // Typed, then another image selected: the text goes to the image it was typed for.
        source.performClick()
        source.performTextReplacement("other.png")
        runOnIdle { c.selectNode("logo") }
        waitForIdle()
        assertEquals("other.png", store.image("photo").src)
        assertEquals("logo.svg", store.image("logo").src)

        runOnIdle { c.selectNodes(setOf("photo", "logo"), primaryId = "photo") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-image-single-notice", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-image-source", useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test
    fun anEmptySourceIsFlaggedAndNotWritten() = runComposeUiTest {
        val (store, c) = setup()
        show(c)
        val source = onNodeWithTag("ciacola-doc-image-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("  ")
        source.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("chris.png", store.image("photo").src)
    }

    @Test
    fun aGifOrWebpShowsItsPlaybackAndAStillDoesNot() = runComposeUiTest {
        val (store, c) = setup("clip")
        show(c)
        onNodeWithTag("ciacola-doc-image-unsupported-notice", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-image-loop", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(true, store.image("clip").loop)
        val rate = onNodeWithTag("ciacola-scrub-input-ciacola-doc-image-rate", useUnmergedTree = true)
        rate.performClick()
        rate.performTextReplacement("2")
        rate.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(2.0, store.image("clip").playbackRate)

        runOnIdle { c.selectNode("photo") }
        waitForIdle()
        onNodeWithTag("ciacola-doc-image-loop", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun aFileTypedOnOneBuildStaysOnThatBuildWhenTheBuildChanges() = runComposeUiTest {
        val (store, c) = setup(beats = 2)
        c.selectLocation("s1", 1)
        c.editAllBuilds = false
        show(c)
        val source = onNodeWithTag("ciacola-doc-image-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement("later.png")
        runOnIdle { c.selectLocation("s1", 0) }
        waitForIdle()
        val photo = store.document.slides.single().nodes.first { it.id == "photo" }
        assertEquals("later.png", JsonMergePatch.resolveNodeAtBeat(photo, 1).image?.src)
        assertEquals("chris.png", photo.image?.src, "the build shown after keeps its file")
    }
}
