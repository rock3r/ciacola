package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCompositionContext
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.setContent
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.DesktopExportActions
import dev.bnorm.storyboard.easel.export.ExportCoordinator
import dev.bnorm.storyboard.easel.export.StoryboardImageExporter
import dev.sebastiano.ciacola.buildPdfExportStoryboard
import dev.sebastiano.ciacola.document.render.DocumentRenderConfig
import dev.sebastiano.ciacola.studio.StudioMenuActions
import dev.sebastiano.ciacola.studio.StudioMenuSections
import dev.sebastiano.ciacola.studio.StudioMenus
import dev.sebastiano.ciacola.studio.requestCurrentSlideImageExport
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.testing.runSpectreTest
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import javax.swing.JMenu
import javax.swing.JMenuBar
import javax.swing.JMenuItem
import kotlin.io.path.exists
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.launch
import org.junit.Rule

/**
 * File > Export > Current Slide as Image… in a real Studio window: the Studio rests on a build step,
 * the test clicks the menu item of Studio's own menus, and a stubbed save dialog returns a file. The
 * test checks the file the export writes: a PNG of the slide on stage, at the stage's size.
 *
 * The menus go into a detached [JMenuBar] (the screen menu bar is out of reach of synthetic input).
 * The export actions use a [StoryboardImageExporter] with a stubbed file chooser and the same still
 * storyboard as the PDF export, as the app's `DesktopEasel` wires them.
 */
class ExportSlideImageSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun exportCurrentSlideAsImageWritesTheSlideOnStage(): Unit = runSpectreTest(timeout = 120.seconds) {
        val menuHost = mutableStateOf<(@Composable () -> Unit)?>(null)
        val studio = qa.launchStudio(
            preset = DeckThemePreset.StageDark,
            windowSize = DpSize(1280.dp, 840.dp),
            storyWindowOverlay = { menuHost.value?.invoke() },
        )
        val dir = Files.createTempDirectory("export-slide-image")
        val target = dir.resolve("Foundation slide.png")
        var suggestedName: String? = null
        val coordinator = ExportCoordinator()
        val exporter = StoryboardImageExporter(coordinator) { name ->
            suggestedName = name
            target
        }
        val bar = JMenuBar()
        try {
            with(studio) {
                restOnBeat(sceneIndex = 0, frameIndex = 1)
                onUi {
                    menuHost.value = {
                        StudioMenusInto(bar, studio, coordinator, exporter)
                    }
                }
                settle()

                val item = onUi { bar.exportItem("Current Slide as Image…") }
                assertTrue(item.isEnabled, "The menu item is enabled while no export runs")
                onUi { item.doClick() }
                automator.waitUntil(description = "slide image written", timeout = 20.seconds) {
                    target.exists() && !coordinator.isExporting
                }
                assertNull(coordinator.status, "The export ends without a failure")

                val image = assertNotNull(ImageIO.read(target.toFile()), "The written file is a PNG")
                val stage = animatic.storyboard.format.size
                assertEquals(stage.width, image.width, "Image width is the stage width")
                assertEquals(stage.height, image.height, "Image height is the stage height")
                val colours = (0 until image.height step 8).flatMap { y ->
                    (0 until image.width step 8).map { x -> image.getRGB(x, y) }
                }.toSet()
                assertTrue(colours.size > 10, "The image shows the slide, not a blank stage (${colours.size} colours)")
                assertTrue(
                    suggestedName.orEmpty().endsWith(" - Slide 1 - Build 2"),
                    "The suggested name names slide 1 at build step 2, was '$suggestedName'",
                )

                saveScreenshot("export-slide-image-studio-s1b2.png")
                target.toFile().copyTo(File(evidenceDir, "export-slide-image-output-s1b2.png"), overwrite = true)
            }
        } finally {
            dir.toFile().deleteRecursively()
        }
    }

    private fun JMenuBar.exportItem(text: String): JMenuItem {
        val file = (0 until menuCount).map { getMenu(it) }.single { it.text == "File" }
        val export = (0 until file.itemCount).mapNotNull { file.getItem(it) }
            .filterIsInstance<JMenu>().single { it.text == "Export" }
        return (0 until export.itemCount).map { export.getItem(it) }.single { it.text == text }
    }
}

/** Composes Studio's menus into [bar], with the image export wired to [exporter]. */
@Composable
private fun StudioMenusInto(
    bar: JMenuBar,
    studio: QaStudio,
    coordinator: ExportCoordinator,
    exporter: StoryboardImageExporter,
) {
    val scope = rememberCoroutineScope()
    val exportActions = DesktopExportActions(
        isExporting = { coordinator.isExporting },
        exportPdf = {},
        exportVideo = {},
        exportImage = { frame: Storyboard.Index, name: String ->
            scope.launch { exporter.export(stillStoryboard(studio), frame, name) }
        },
    )
    val actions = StudioMenuActions(
        onOpenDeck = {},
        onExportPdf = {},
        onExportVideo = {},
        onExportSlideImage = {
            requestCurrentSlideImageExport(
                exportActions,
                studio.animatic,
                studio.store.document,
                studio.store.document.title.ifBlank { studio.activeDeck.title },
            )
        },
        isExporting = coordinator.isExporting,
        reducedMotion = false,
        onToggleReducedMotion = {},
        ambientLoopsPaused = false,
        onToggleAmbientLoopsPaused = {},
    )
    val sections = StudioMenuSections({}, {}, {}, {}, {}, {}, {}, {}, {})
    val parent = rememberCompositionContext()
    DisposableEffect(bar) {
        val composition = bar.setContent(parent) { StudioMenus(studio.studioWorkspace, actions, sections) }
        onDispose { composition.dispose() }
    }
}

/** The still storyboard the PDF export draws, built the way the app builds it. */
private fun stillStoryboard(studio: QaStudio): Storyboard = buildPdfExportStoryboard(
    studio.store.document,
    DocumentRenderConfig(
        themeName = studio.themeController.activeThemeName,
        specimens = studio.activeDeck.specimens,
        assetsRootDir = studio.activeDeck.assetsResourceDir,
        isEditMode = false,
        keyboardController = null,
        stageDecorator = ContentDecorator.None,
    ),
)
