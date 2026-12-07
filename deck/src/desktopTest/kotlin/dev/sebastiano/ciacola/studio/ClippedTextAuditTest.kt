package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextLayouts
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextVerticalAligns
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineMotionInspector
import dev.sebastiano.ciacola.timeline.DocumentTimelineStudioPanel
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

/**
 * No Studio label is ever drawn cut off. Each test shows a part of the Studio chrome in the states a
 * user meets most (Design inspector selections, the Animate pane with a build, its effect browser
 * popup and a loop, the app bar and the timeline header at several widths, in both themes) and runs [clippedTextViolations]
 * over every text node on screen. Feature tests find controls by tag and pass even when a label is
 * visibly cut, so this catches what they cannot.
 */
@OptIn(ExperimentalTestApi::class)
class ClippedTextAuditTest {

    private fun fixture(): DeckDocument = DeckDocument(
        id = "clipped-text-fixture",
        title = "Clipped Text Fixture",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Every kind",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "box",
                        frame = FrameSpec(x = 100.0, y = 80.0, w = 800.0),
                        text = TextPayload(value = RichTextValue.Plain("A text box"), size = 48.0, layout = TextLayouts.BOX),
                    ),
                    NodeSpec(
                        id = "area",
                        frame = FrameSpec(x = 100.0, y = 240.0, w = 800.0, h = 300.0),
                        text = TextPayload(
                            value = RichTextValue.Plain("A text area"),
                            size = 48.0,
                            layout = TextLayouts.AREA,
                            verticalAlign = TextVerticalAligns.MIDDLE,
                        ),
                        builds = listOf(Build.Enter(beat = 1, effect = "dissolve", durationMs = 400)),
                    ),
                    NodeSpec(
                        id = "shape",
                        frame = FrameSpec(x = 1000.0, y = 80.0, w = 300.0, h = 200.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("#4B5563")),
                    ),
                    NodeSpec(
                        id = "image",
                        frame = FrameSpec(x = 1400.0, y = 80.0, w = 300.0, h = 200.0),
                        image = ImagePayload(src = "missing.png"),
                    ),
                    NodeSpec(
                        id = "code",
                        frame = FrameSpec(x = 1000.0, y = 400.0, w = 700.0, h = 300.0),
                        code = CodePayload(value = "fun main() = println(\"hi\")", language = "kotlin"),
                    ),
                    NodeSpec(
                        id = "group",
                        frame = FrameSpec(x = 100.0, y = 700.0, w = 800.0, h = 300.0),
                        stack = ContainerPayload(
                            children = listOf(
                                NodeSpec(id = "child", text = TextPayload(value = RichTextValue.Plain("In a group"))),
                            ),
                        ),
                    ),
                    NodeSpec(
                        id = "pulse",
                        frame = FrameSpec(x = 1000.0, y = 750.0, w = 300.0, h = 200.0),
                        specimen = SpecimenPayload(ref = "demo.pulse"),
                    ),
                ),
            ),
        ),
    )

    private val specimens = deckSpecimens {
        specimen("demo.pulse", "Pulse field") {
            loop(name = "ambient", label = "Ambient pulse", periodMs = 4_000L)
            content {}
        }
    }

    private fun store() = DeckDocumentStore(fixture(), initialLoad = DeckLoadState.Loaded)

    private fun assertNothingClipped(found: List<String>) {
        assertTrue(found.isEmpty(), "Text drawn cut off:\n" + found.distinct().joinToString("\n"))
    }

    /** Audits the screen after [change], under [state] (theme, width, selection), into [found]. */
    private fun ComposeUiTest.audit(found: MutableList<String>, state: String, change: () -> Unit) {
        runOnIdle(change)
        waitForIdle()
        found += clippedTextOnScreen().map { "[$state] $it" }
    }

    @Test
    fun designInspectorDrawsEveryLabelWhole() = runDesktopComposeUiTest(width = 400, height = PANEL_HEIGHT) {
        // Build 1, where every node of the fixture is on the slide.
        val controller = DocumentElementInspectorController(store()).apply { selectLocation("s1", 1) }
        var dark by mutableStateOf(true)
        var widthDp by mutableStateOf(388)
        setContent {
            CiacolaJewelTheme(isDark = dark) {
                Box(Modifier.size(widthDp.dp, PANEL_HEIGHT.dp).then(rememberStudioShortcutHost().resolverRootModifier)) {
                    DocumentElementInspectorUi(controller = controller, onCopyText = { true })
                }
            }
        }
        val found = mutableListOf<String>()
        for (theme in listOf(true, false)) {
            for (width in listOf(388, 320)) {
                val where = "${if (theme) "dark" else "light"} ${width}dp"
                audit(found, "$where, nothing selected") {
                    dark = theme
                    widthDp = width
                    controller.selectNode(null)
                }
                for (id in listOf("box", "area", "shape", "image", "code", "group")) {
                    audit(found, "$where, $id selected") { controller.selectNode(id) }
                }
            }
        }
        assertNothingClipped(found)
    }

    @Test
    fun animatePaneDrawsEveryLabelWhole() = runDesktopComposeUiTest(width = 400, height = PANEL_HEIGHT) {
        val controller = DocumentTimelineController(store(), specimens = specimens)
        var dark by mutableStateOf(true)
        var widthDp by mutableStateOf(388)
        setContent {
            CiacolaJewelTheme(isDark = dark) {
                Box(Modifier.size(widthDp.dp, PANEL_HEIGHT.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        val refs = controller.snapshot.trackRefsByTrackId
        val build = refs.entries.first { (it.value as? DocumentTimelineTrackRef.SlideBuildTrack)?.nodeId == "area" }.key
        val loop = refs.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first().loopId
        val found = mutableListOf<String>()
        for (theme in listOf(true, false)) {
            for (width in listOf(388, 320)) {
                val where = "${if (theme) "dark" else "light"} ${width}dp"
                audit(found, "$where, build selected") {
                    dark = theme
                    widthDp = width
                    controller.selectTrack(build)
                }
                // The effect browser popup, opened from the build's Effect row.
                onNodeWithTag("ciacola-track-effect-browse", useUnmergedTree = true).performClick()
                waitForIdle()
                onNodeWithTag("ciacola-effect-browser", useUnmergedTree = true).assertExists()
                audit(found, "$where, effect browser open") {}
                onNodeWithTag("ciacola-effect-browser", useUnmergedTree = true).performKeyInput { pressKey(Key.Escape) }
                waitForIdle()
                audit(found, "$where, loop selected") { controller.selectLoop(loop) }
                audit(found, "$where, nothing selected") { controller.clearSelection() }
            }
        }
        assertNothingClipped(found)
    }

    @Test
    fun appBarAndTimelineHeaderDrawEveryLabelWhole() = runDesktopComposeUiTest(width = 1_440, height = 400) {
        val controller = DocumentTimelineController(store(), specimens = specimens)
        var dark by mutableStateOf(true)
        var widthDp by mutableStateOf(1_440)
        val model = StudioAppBarModel(
            breadcrumb = formatStudioBreadcrumb(0, 12, "Every kind", 0, 2),
            mode = StudioMode.Edit,
            canUndo = true,
            canRedo = false,
            saveState = StudioSaveState.Saved,
            themeOpen = false,
            issuesOpen = false,
            timelineOpen = true,
            presenterOpen = false,
            errorCount = 3,
            warningCount = 12,
        )
        val actions = StudioAppBarActions(
            onSelectMode = {},
            onUndo = {},
            onRedo = {},
            onToggleTheme = {},
            onToggleIssues = {},
            onToggleTimeline = {},
            onTogglePresenter = {},
        )
        setContent {
            CiacolaJewelTheme(isDark = dark) {
                androidx.compose.foundation.layout.Column(Modifier.size(widthDp.dp, 400.dp)) {
                    StudioAppBar(model = model, actions = actions, deckSwitcher = { Text("Clipped Text Fixture") })
                    DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                }
            }
        }
        val found = mutableListOf<String>()
        for (theme in listOf(true, false)) {
            for (width in listOf(1_440, 1_000, 820)) {
                audit(found, "${if (theme) "dark" else "light"} ${width}dp") {
                    dark = theme
                    widthDp = width
                }
            }
        }
        assertNothingClipped(found)
    }
}

/** Tall enough that no inspector section scrolls out of view, so every label is audited at once. */
private const val PANEL_HEIGHT = 2_400
