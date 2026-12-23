package dev.sebastiano.ciacola.studio.warmup

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.ScenePreview
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.render.DocumentAssetReloader
import dev.sebastiano.ciacola.document.render.DocumentImageReloads
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.document.render.buildDocumentStoryboard
import dev.sebastiano.ciacola.studio.StudioMode
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The warm-up draws again the slides that show an image whose file changed on disk, and only those. */
@OptIn(ExperimentalTestApi::class)
class PresentationWarmUpImageReloadTest {
    private val root: File = Files.createTempDirectory("warm-up-images").toFile()

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    private fun paint(name: String, color: String) = File(root, name).writeText(
        """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 16 9"><rect width="16" height="9" fill="$color"/></svg>""",
    )

    @Test
    fun `a reloaded image queues only the units that show it`() = runComposeUiTest {
        val names = listOf("a.svg", "b.svg", "c.svg")
        names.forEach { paint(it, "red") }
        val document = DeckDocument(
            id = "warm-up-images",
            title = "Images",
            slides = names.map { SlideSpec(id = it, title = it, background = Fill.Image(ImageFillSpec(it))) },
        )
        val storyboard = buildDocumentStoryboard(RenderSession.forStill(document), DocumentRenderConfig(assetsRootDir = root.path))
        lateinit var controller: PresentationWarmUpController
        setContent {
            // Loads every image, as the views of an open deck do.
            names.indices.forEach { Box(Modifier.size(160.dp, 90.dp)) { ScenePreview(storyboard, Storyboard.Index(it, 0)) } }
            controller = rememberPresentationWarmUp(
                animatic = rememberAnimatic(storyboard = { storyboard }),
                enabled = true,
                presenting = false,
                contentVersion = 0,
                sceneKey = remember {
                    presentationWarmUpSceneKey(document, themeName = null) { DocumentImageReloads.of(document.id, it, root.path) }
                },
                mode = { StudioMode.Edit },
                hasSelection = { false },
                gestureActive = { false },
                warmStoryboard = { storyboard },
            ).controller
        }
        mainClock.advanceTimeBy(5_000)
        waitForIdle()
        val all = controller.pending
        all.forEach { controller.completeUnit(it, 1L) }

        paint("a.svg", "blue")
        val reloader = DocumentAssetReloader({ document }, root.path) { true }
        repeat(2) { reloader.check() }
        waitForIdle()
        mainClock.advanceTimeBy(5_000)
        waitForIdle()

        val showA = all.filter { it.fromSceneIndex == 0 || it.toSceneIndex == 0 }
        assertEquals(showA.map { it.segment }, controller.pending.map { it.segment }, "of the segments ${all.map { it.segment }}")
    }
}
