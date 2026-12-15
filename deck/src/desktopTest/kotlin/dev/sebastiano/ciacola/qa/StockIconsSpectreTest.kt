package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.DeckCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckMigrations
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.TimelineSurface
import dev.sebastiano.ciacola.timeline.TimelineTrackFilterMode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Rectangle
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Rule

/**
 * Stock icons in place of hand-drawn ones and text glyphs (#201), in a real Studio window on a
 * writable copy of the foundation sample deck, in the dark and the light theme:
 * - The Add Transition squircle on an empty seam of the header band, hovered and selected.
 * - The Axis targets row of a `change` build and the Tint row of a `colorPulse` build, each with a
 *   value set, so the row shows its modified marker.
 *
 * Crops of the app window go to the capture directory (`CIACOLA_SPECTRE_CAPTURE_DIR`, else the QA
 * evidence directory), each path printed as `STOCK_ICONS_EVIDENCE`. The checks run after the crops,
 * so a failing run still shows what Studio drew.
 */
@OptIn(ExperimentalPathApi::class)
class StockIconsSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun stockIconsInTheDarkTheme(): Unit = runSpectreTest(timeout = 240.seconds) { drive(DeckThemePreset.StageDark, "dark") }

    @Test
    fun stockIconsInTheLightTheme(): Unit = runSpectreTest(timeout = 240.seconds) { drive(DeckThemePreset.KeynoteLight, "light") }

    private suspend fun drive(preset: DeckThemePreset, theme: String) {
        val decks = createWritableDecksTempCopy("ciacola-stock-icons-")
        try {
            val deckFile = decks.resolve("foundation.deck.json")
            val decoded = DeckDocumentCodec.decode(
                rawText = Files.readString(deckFile),
                specimens = DeckCatalog.byId("foundation").specimens,
                migrations = DeckMigrations.Default,
            )
            val base = checkNotNull((decoded as? DeckDecodeResult.Success)?.document) { "The sample deck does not decode" }
            Files.writeString(deckFile, CanonicalJson.print(fixture(base)))

            val studio = qa.launchStudio(
                preset = preset,
                deckId = "foundation",
                decksDir = decks,
                timelineDocked = true,
                timelineExpanded = true,
                worker = "stock-icons-$theme",
            )
            try {
                with(studio) {
                    openTimeline()
                    onUi {
                        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
                        controller.fitCurrentScope(TimelineSurface.Docked)
                    }
                    settle()
                    waitForWindowVisualIdle()

                    // The Add Transition squircle: hovered, then selected.
                    val seamTag = "ciacola-header-transition-$FROM_SLIDE-$TO_SLIDE"
                    val seam = checkNotNull(automator.waitForNode(tag = seamTag, timeout = 5.seconds).boundsOnScreen)
                    val band = checkNotNull(automator.findOneByTestTag("ciacola-timeline-header-band")?.boundsOnScreen)
                    val seamX = seam.x + seam.width / 2
                    val seamArea = Rectangle(seamX - 40, band.y, 80, seam.height)
                    inputFor(window).mouseMove(seamX, seam.y + seam.height / 2)
                    delay(350)
                    saveCrop("$theme-seam-hovered.png", seamArea, restPointer = false)
                    onUi { controller.selectTransitionHeader(FROM_SLIDE, TO_SLIDE) }
                    settle()
                    saveCrop("$theme-seam-selected.png", seamArea)

                    // The Axis targets row.
                    selectBuild(AXIS_NODE, AXIS_BUILD)
                    val axisRow = assertNotNull(rowBounds("ciacola-track-axis-wght"), "the Weight axis row")
                    saveCrop("$theme-axis-row.png", axisRow)

                    // The Tint row.
                    selectBuild(TINT_NODE, TINT_BUILD)
                    val tintRow = assertNotNull(rowBounds("ciacola-track-tint-color"), "the Tint color row")
                    saveCrop("$theme-tint-row.png", tintRow)

                    // The checks, after every crop.
                    assertNotNull(automator.findOneByTestTag("ciacola-track-tint-color-modified-dot"), "the set Tint color shows the modified dot")
                    selectBuild(AXIS_NODE, AXIS_BUILD)
                    assertNotNull(rowBounds("ciacola-track-axis-wght"), "the Weight axis row")
                    assertNotNull(automator.findOneByTestTag("ciacola-track-axis-wght-modified-dot"), "the set Weight target shows the modified dot")

                    // The seam keeps its accessible name.
                    val seamNode = checkNotNull(automator.findOneByTestTag(seamTag))
                    assertEquals("Add transition (Slide 2 → 3)", seamNode.contentDescription)
                }
            } finally {
                studio.close()
            }
        } finally {
            decks.deleteRecursively()
        }
    }

    /**
     * The sample deck with an empty seam after slide 2, a Weight target on a `change` build of a
     * variable-font eyebrow, and a set colour on a `colorPulse` build.
     */
    private fun fixture(base: DeckDocument): DeckDocument {
        fun NodeSpec.withBuild(build: Build, font: String? = null): NodeSpec =
            copy(text = if (font != null) text?.copy(font = font) else text, builds = builds + build)
        return base.copy(
            fonts = base.fonts + DeckFontDeclaration(family = "Fredoka", src = "fonts/Fredoka-VariableFont_wdth_wght.ttf", variable = true),
            slides = base.slides.map { slide ->
                when (slide.id) {
                    FROM_SLIDE -> slide.copy(
                        transition = TransitionSpec(type = TransitionType.None),
                        nodes = slide.nodes.map {
                            if (it.id != AXIS_NODE) it else it.withBuild(
                                Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("axes", buildJsonObject { put("wght", 650) }) }) }),
                                font = "Fredoka",
                            )
                        },
                    )
                    TINT_SLIDE -> slide.copy(
                        nodes = slide.nodes.map {
                            if (it.id != TINT_NODE) it else it.withBuild(
                                Build.Emphasis(beat = 1, effect = MotionPresetDeclarations.COLOR_PULSE, args = mapOf("color" to JsonPrimitive("#FF6B6B"))),
                            )
                        },
                    )
                    else -> slide
                }
            },
        )
    }

    private suspend fun QaStudio.selectBuild(nodeId: String, buildIndex: Int) {
        onUi {
            val track = controller.snapshot.trackRefsByTrackId.values
                .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                .single { it.nodeId == nodeId && it.buildIndex == buildIndex }
            controller.selectTrack(track.trackId)
            studioWorkspace.activeTab = StudioInspectorTab.Animate
        }
        settle()
        automator.waitForNode(tag = "ciacola-animate-section-track-effect", timeout = 5.seconds)
        settle()
    }

    /** Screen bounds of the row tagged [tag], scrolled into the Animate pane. */
    private suspend fun QaStudio.rowBounds(tag: String): Rectangle? {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        val wheel = inputFor(window)
        repeat(40) {
            val pane = checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-panel-root")?.boundsOnScreen)
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (box != null && box.height > 4 && box.y > pane.y + 90 && box.y + box.height < pane.y + pane.height - 40) return box
            val down = box == null || box.height <= 4 || box.y > pane.y + pane.height / 2
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 160)
            wheel.mouseWheel(if (down) 1 else -1)
            delay(60)
            settle()
        }
        return automator.findOneByTestTag(tag)?.boundsOnScreen
    }

    /** Crops [area] (screen coordinates) from the app window's own surface. */
    private suspend fun QaStudio.saveCrop(name: String, area: Rectangle, padding: Int = 6, restPointer: Boolean = true) {
        if (restPointer) {
            // Rest the pointer on the stage, so no hover tooltip covers the crop.
            val stage = automator.findOneByTestTag("ciacola-preview-viewport")?.boundsOnScreen
            if (stage != null) inputFor(window).mouseMove(stage.x + 4, stage.y + stage.height - 4)
            delay(400)
        }
        settle()
        val image = screenshot()
        val origin = window.contentPane.locationOnScreen
        val scale = image.width.toDouble() / window.contentPane.width
        fun px(v: Int) = (v * scale).roundToInt()
        val left = px(area.x - origin.x - padding).coerceIn(0, image.width - 1)
        val top = px(area.y - origin.y - padding).coerceIn(0, image.height - 1)
        val right = px(area.x + area.width - origin.x + padding).coerceIn(left + 1, image.width)
        val bottom = px(area.y + area.height - origin.y + padding).coerceIn(top + 1, image.height)
        val file = File(captureDir ?: evidenceDir, name).also { it.parentFile.mkdirs() }
        ImageIO.write(image.getSubimage(left, top, right - left, bottom - top), "png", file)
        println("STOCK_ICONS_EVIDENCE ${file.absolutePath}")
    }

    private companion object {
        /** Slide 2 of the foundation deck, whose seam to slide 3 the fixture empties. */
        const val FROM_SLIDE = "shared-move"
        const val TO_SLIDE = "ambient-loop"
        const val AXIS_NODE = "s2:eyebrow"
        const val AXIS_BUILD = 0
        const val TINT_SLIDE = "beats"
        const val TINT_NODE = "s1:eyebrow"
        const val TINT_BUILD = 0
    }
}
