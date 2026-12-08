package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineMotionInspector
import dev.sebastiano.ciacola.timeline.EffectPreviewRequest
import dev.sebastiano.ciacola.timeline.EffectPreviewSubject
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The effect browser's previews come from the real document renderer. Saves light and dark shots
 * of the browser when `CIACOLA_SHOTS_DIR` is set.
 */
@OptIn(ExperimentalTestApi::class)
class EffectBrowserPreviewTest {
    private val fontsDir = File("src/desktopMain/resources/fonts").takeIf { it.isDirectory }?.absolutePath
    private val shotsDir = System.getenv("CIACOLA_SHOTS_DIR")?.let(::File)

    private fun deck() = DeckDocument(
        id = "effect-browser",
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(160.0, 400.0, 1600.0, 240.0),
                        text = TextPayload(value = RichTextValue.Plain("Hello"), size = 160.0),
                    ),
                ),
            ),
        ),
    )

    private fun ComposeUiTest.showBrowser(dark: Boolean): DocumentTimelineController {
        val store = DeckDocumentStore(deck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.effectPreviewRenderer = StudioEffectPreviewRenderer().also { it.config = EffectPreviewDocuments.config(fontsDir) }
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
        controller.selectTracksForNode("s1", "title")
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = dark) {
                Box(Modifier.size(420.dp, 760.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun save(image: ImageBitmap, name: String) {
        val dir = shotsDir ?: return
        dir.mkdirs()
        ImageIO.write(image.toAwtImage(), "png", File(dir, "$name.png"))
    }

    @Test
    fun `previews are drawn by the document renderer, not the placeholder`() = runComposeUiTest {
        showBrowser(dark = true)
        assertTrue(onAllNodesWithText("Aa", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        save(windowImage(), "effect-browser-dark")
    }

    @Test
    fun `a hovered preview moves, and a preview at rest does not`() = runComposeUiTest {
        showBrowser(dark = false)
        save(windowImage(), "effect-browser-light")
        val row = onNodeWithTag("ciacola-add-anim-enter-dissolve", useUnmergedTree = true)
        mainClock.autoAdvance = false
        val rest1 = row.captureToImage().toAwtImage()
        mainClock.advanceTimeBy(400)
        val rest2 = row.captureToImage().toAwtImage()
        assertEquals(pixels(rest1), pixels(rest2), "a preview at rest stays still")

        row.performMouseInput { moveTo(center) }
        val frames = (0 until 6).map { frame ->
            mainClock.advanceTimeBy(250)
            if (frame == 2) save(windowImage(), "effect-browser-playing-light")
            pixels(row.captureToImage().toAwtImage())
        }
        assertTrue(frames.toSet().size > 1, "a hovered preview plays")
        mainClock.autoAdvance = true
    }

    @Test
    fun `save the motion presets group`() = runComposeUiTest {
        if (shotsDir == null) return@runComposeUiTest
        showBrowser(dark = true)
        onNodeWithTag("ciacola-add-anim-search", useUnmergedTree = true).performTextInput("motion")
        waitForIdle()
        save(windowImage(), "effect-browser-search-dark")
    }

    @Test
    fun `the sample deck follows Studio's theme and puts the build on step 1`() {
        val request = EffectPreviewRequest(
            build = Build.Enter(beat = 1, effect = "dissolve"),
            subject = EffectPreviewSubject.Text("Hi"),
            sweepMs = 600,
            stillFraction = 0.5f,
        )
        val dark = EffectPreviewDocuments.build(request, dark = true)
        assertEquals("stageDark", dark.themes.getValue(dark.defaultTheme!!).preset)
        val light = EffectPreviewDocuments.build(request, dark = false)
        assertEquals("keynoteLight", light.themes.getValue(light.defaultTheme!!).preset)
        val slide = dark.slides.single()
        assertEquals(2, slide.beats.size)
        val node = slide.nodes.single()
        assertEquals("Hi", node.text?.value?.plainText)
        assertEquals(listOf<Build>(request.build), node.builds)
        assertNotEquals(null, EffectPreviewDocuments.build(request.copy(subject = EffectPreviewSubject.Shape), dark = true).slides.single().nodes.single().shape)
    }

    /** The window with its popups: the last root draws the whole scene. */
    private fun ComposeUiTest.windowImage(): ImageBitmap {
        val roots = onAllNodes(isRoot())
        return roots[roots.fetchSemanticsNodes().size - 1].captureToImage()
    }

    @Test
    fun `axis effect samples use a bundled variable font, so they move on every platform`() {
        val axis = EffectPreviewRequest(Build.Emphasis(beat = 1, effect = "axisWave"), EffectPreviewSubject.Text("Ciacola"), 900, 0.3f)
        val doc = EffectPreviewDocuments.build(axis, dark = true)
        val font = doc.fonts.single()
        assertTrue(font.variable)
        assertEquals(font.family, doc.slides.single().nodes.single().text?.font)
        assertTrue(ClasspathFontResourceLoader().load(assertNotNull(font.src)) != null, "${font.src} is not on the classpath")

        val other = EffectPreviewDocuments.build(axis.copy(build = Build.Emphasis(beat = 1, effect = "pulse")), dark = true)
        assertTrue(other.fonts.isEmpty())
        assertEquals(null, other.slides.single().nodes.single().text?.font)
    }

    private fun pixels(image: java.awt.image.BufferedImage): List<Int> =
        image.getRGB(0, 0, image.width, image.height, null, 0, image.width).toList()
}
