package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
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
import dev.sebastiano.ciacola.document.Build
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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** The Image section: source, fit, tint and an animated clip's playback (#154). */
@OptIn(ExperimentalTestApi::class)
class ImageSectionTest {

    private fun setup(
        select: String = "photo",
        beats: Int = 1,
        clip: ImagePayload = ImagePayload(src = "demo.webp"),
        clipBuilds: List<Build> = emptyList(),
    ): Pair<DeckDocumentStore, DocumentElementInspectorController> {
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
                        NodeSpec(id = "clip", frame = FrameSpec(x = 0.0, y = 400.0, w = 400.0, h = 300.0), image = clip, builds = clipBuilds),
                        NodeSpec(id = "spin", frame = FrameSpec(x = 500.0, y = 400.0, w = 200.0, h = 200.0), image = ImagePayload(src = "spin.gif", loop = true)),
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

    private val playedClip = ImagePayload(
        src = "demo.webp", fit = "cover", tint = "accent",
        loop = true, playbackRate = 2.0, startMs = 100, endMs = 900, posterMs = 300, maxPixels = 5_000_000,
    )

    private fun changeImage(beat: Int, vararg fields: Pair<String, JsonElement>) =
        Build.Change(beat = beat, set = JsonObject(mapOf("image" to JsonObject(mapOf(*fields)))))

    /** What the clip shows on each step. */
    private fun DeckDocumentStore.clipSteps(): List<ImagePayload?> {
        val slide = document.slides.single()
        return slide.beats.indices.map { beat -> JsonMergePatch.resolveNodeAtBeat(slide.nodes.first { it.id == "clip" }, beat).image }
    }

    private fun ComposeUiTest.typeFile(name: String) {
        val source = onNodeWithTag("ciacola-doc-image-source", useUnmergedTree = true)
        source.performClick()
        source.performTextReplacement(name)
        source.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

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
        c.setImageField("fit", JsonPrimitive("none"), "Edit image fit", nodeId = "logo")
        c.selectNodes(setOf("photo", "logo"), primaryId = "photo")
        show(c)
        onNodeWithTag("ciacola-doc-inspector-image-section").assertExists()
        assertPickerShows("ciacola-doc-image-fit", "Mixed")
        onNodeWithTag("ciacola-doc-image-fit", useUnmergedTree = true).performMouseInput { click() }
        waitForIdle()
        onNodeWithText("Stretch").performClick()
        waitForIdle()
        assertEquals("fill", store.image("photo").fit)
        assertEquals("fill", store.image("logo").fit)
    }

    @Test
    fun differentTintsShowMixedAndAPickReachesEveryImage() = runComposeUiTest {
        val (store, c) = setup()
        c.setImageField("tint", JsonPrimitive("accent"), "Edit image tint", nodeId = "logo")
        c.selectNodes(setOf("photo", "logo"), primaryId = "photo")
        show(c)
        onNodeWithTag("ciacola-doc-image-tint-value-name", useUnmergedTree = true).assertTextEquals("Mixed")
        press(onNodeWithTag("ciacola-doc-image-tint-token-dropdown", useUnmergedTree = true))
        press(onNodeWithTag("ciacola-doc-image-tint-token-foreground", useUnmergedTree = true))
        assertEquals(listOf("foreground", "foreground"), listOf("photo", "logo").map { store.image(it).tint })
        runOnIdle { store.undo() }
        assertEquals(listOf(null, "accent"), listOf("photo", "logo").map { store.image(it).tint }, "one undo step")
    }

    @Test
    fun playbackOfClipsNextToAStillShowsMixedAndEditsOnlyTheClips() = runComposeUiTest {
        val (store, c) = setup()
        c.selectNodes(setOf("photo", "clip", "spin"), primaryId = "photo")
        val still = store.image("photo")
        show(c)
        toggle("ciacola-doc-image-loop").assert(mixedState)
        press(toggle("ciacola-doc-image-loop"))
        assertEquals(listOf(true, true), listOf("clip", "spin").map { store.image(it).loop })
        val rate = onNodeWithTag("ciacola-scrub-input-ciacola-doc-image-rate", useUnmergedTree = true)
        rate.performClick()
        rate.performTextReplacement("2")
        rate.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals(listOf(2.0, 2.0), listOf("clip", "spin").map { store.image(it).playbackRate })
        assertEquals(still, store.image("photo"), "a still image has no playback")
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

    @Test
    fun aStillFileInPlaceOfAClipDropsThePlaybackSettings() = runComposeUiTest {
        val (store, c) = setup("clip", clip = playedClip)
        show(c)
        typeFile("other.gif")
        assertEquals(playedClip.copy(src = "other.gif"), store.image("clip"), "another clip keeps them")
        typeFile("still.png")
        assertEquals(ImagePayload(src = "still.png", fit = "cover", tint = "accent"), store.image("clip"))
        runOnIdle { store.undo() }
        assertEquals(playedClip.copy(src = "other.gif"), store.image("clip"), "one undo step")
    }

    @Test
    fun playbackSettingsStayWhileAnotherStepShowsTheClip() = runComposeUiTest {
        val (store, c) = setup("clip", beats = 3, clip = playedClip, clipBuilds = listOf(changeImage(2, "playbackRate" to JsonPrimitive(3.0))))
        c.selectLocation("s1", 1)
        c.editAllBuilds = false
        show(c)
        typeFile("still.png")
        assertEquals(playedClip, store.clipSteps()[0])

        // With the first step still too, no step shows a clip, so the rate of the last step goes as well.
        runOnIdle { c.selectLocation("s1", 0) }
        waitForIdle()
        typeFile("first.png")
        val still = ImagePayload(src = "still.png", fit = "cover", tint = "accent")
        assertEquals(listOf(still.copy(src = "first.png"), still, still), store.clipSteps())
    }

    @Test
    fun aStillFileOnAllBuildsDropsThePlaybackSettingsOfEveryStep() = runComposeUiTest {
        val later = changeImage(1, "src" to JsonPrimitive("later.gif"), "playbackRate" to JsonPrimitive(3.0))
        val (store, c) = setup("clip", beats = 2, clip = playedClip, clipBuilds = listOf(later))
        c.selectLocation("s1", 1)
        c.editAllBuilds = true
        show(c)
        typeFile("still.png")
        val still = ImagePayload(src = "still.png", fit = "cover", tint = "accent")
        assertEquals(listOf<ImagePayload?>(still, still), store.clipSteps())
    }
}
