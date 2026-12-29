package dev.sebastiano.ciacola.timeline

import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.assertIsNotFocused
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.runDesktopComposeUiTest
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.LocalPresentingFullscreen
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.Timing
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.decorateInTheme
import org.jetbrains.jewel.ui.component.Text
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TimelineUiTest {

    private val transportTags = listOf(
        "ciacola-timeline-dock-header-leading",
        "ciacola-timeline-prev-beat",
        "ciacola-timeline-play",
        "ciacola-timeline-next-beat",
        "ciacola-doc-timeline-playhead-readout",
        "ciacola-timeline-this-slide-only",
        "ciacola-timeline-preview-loops",
        "ciacola-doc-timeline-search",
        "ciacola-doc-timeline-search-toggle",
        "ciacola-timeline-filter-current",
        "ciacola-timeline-filter-all",
        "ciacola-doc-timeline-zoom-out",
        "ciacola-timeline-zoom-slider",
        "ciacola-doc-timeline-zoom-in",
        "ciacola-doc-timeline-fit-all",
        "ciacola-doc-timeline-zoom-menu",
        "ciacola-timeline-expand-toggle",
    )

    private fun ComposeUiTest.boundsOf(tag: String): List<Rect> =
        onAllNodesWithTag(tag, useUnmergedTree = true).fetchSemanticsNodes().map { it.boundsInRoot }

    private fun ComposeUiTest.assertTransportFits(width: Dp) {
        val bar = boundsOf("ciacola-doc-timeline-toolbar").single()
        val controls = transportTags.flatMap { tag -> boundsOf(tag).map { tag to it } }
        assertTrue(controls.size >= 8, "Expected the priority-1/2 controls to be present at $width, got ${controls.map { it.first }}")
        for ((tag, r) in controls) {
            assertTrue(r.width > 0f && r.left >= bar.left - 0.5f && r.right <= bar.right + 0.5f, "$tag clipped at $width: $r vs bar $bar")
        }
        // Readout text sits inside its bordered box; compare only sibling controls.
        val siblings = controls.filter { it.first != "ciacola-doc-timeline-playhead-readout" }
        for (i in siblings.indices) for (j in i + 1 until siblings.size) {
            val (ta, a) = siblings[i]
            val (tb, b) = siblings[j]
            val overlap = minOf(a.right, b.right) - maxOf(a.left, b.left)
            assertTrue(overlap <= 0.5f, "$ta overlaps $tb at $width ($a vs $b)")
        }
        for (tag in listOf("ciacola-timeline-prev-beat", "ciacola-timeline-play", "ciacola-timeline-next-beat", "ciacola-doc-timeline-playhead-readout")) {
            assertTrue(boundsOf(tag).isNotEmpty(), "Priority-1 control $tag must never hide at $width")
        }
        assertTrue(boundsOf("ciacola-doc-timeline-undo").isEmpty(), "Undo/Redo live in the App Bar, not the transport bar")
    }

    @Test
    fun transportBarNeverClipsAt1100720And480Widths() = runDesktopComposeUiTest(width = 1_400, height = 400) {
        val controller = TimelineFixtures.controller()
        var width by mutableStateOf(1_100.dp)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.width(width).height(64.dp)) {
                    // The expanded tracks' bar: the collapsed one has no filter or scope (#185).
                    DocumentTimelineTransportBar(
                        controller = controller,
                        canvasWidthPx = 0,
                        headerLeadingContent = { Text("Timeline  ·  Issues", modifier = Modifier.width(132.dp)) },
                        onToggleExpanded = {},
                    )
                }
            }
        }
        for (w in listOf(1_100.dp, 880.dp, 720.dp, 600.dp, 480.dp)) {
            width = w
            waitForIdle()
            assertTransportFits(w)
        }
        width = 1_100.dp
        waitForIdle()
        val present = transportTags.filter { boundsOf(it).isNotEmpty() }
        val bar = boundsOf("ciacola-doc-timeline-toolbar").single()
        assertTrue(boundsOf("ciacola-doc-timeline-search").isNotEmpty(), "Inline filter at 1100dp; bar=$bar present=$present lead=${boundsOf("ciacola-timeline-dock-header-leading")}")
        onNodeWithTag("ciacola-timeline-zoom-slider", useUnmergedTree = true).assertIsDisplayed()
        width = 720.dp
        waitForIdle()
        assertTrue(boundsOf("ciacola-doc-timeline-search").isEmpty(), "Filter collapses to an icon at 720dp")
        onNodeWithTag("ciacola-doc-timeline-search-toggle", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true).assertIsDisplayed()
        assertTransportFits(720.dp)
    }

    @Test
    fun windowDefaultsToCollapsedBarAndExpandsTo66PercentSplit() = runDesktopComposeUiTest(width = 1_100, height = 720) {
        val controller = TimelineFixtures.controller()
        val window = DocumentTimelineWindow(controller = controller, initialDocked = true)
        assertFalse(window.timelineExpanded, "Timeline must default to collapsed")
        assertEquals(0.66f, window.splitFraction)
        val splits = mutableListOf<Float>()
        window.onSplitFractionChanged = { splits += it }

        setKeymapContent {
            Box(Modifier.size(1_100.dp, 720.dp)) {
                window.decorator.decorateInTheme(isDark = true) { Box(Modifier.fillMaxSize().testTag("stage-content")) }
            }
        }
        waitForIdle()
        val bar = boundsOf("ciacola-timeline-collapsed-bar").single()
        val density = density.density
        val barDp = bar.height / density
        assertTrue(barDp in 54f..64f, "Collapsed bar must be ~58-64dp, was ${barDp}dp")
        assertTrue(boundsOf("ciacola-doc-timeline-panel").isEmpty())
        onNodeWithTag("ciacola-timeline-header-band", useUnmergedTree = true).assertIsDisplayed()
        val stageCollapsed = boundsOf("stage-content").single()
        assertTrue(stageCollapsed.height / density > 640f, "Stage gets the room when collapsed: ${stageCollapsed.height / density}dp")

        onNodeWithTag("ciacola-timeline-expand-toggle", useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(window.timelineExpanded)
        onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true).assertIsDisplayed()
        val stageExpanded = boundsOf("stage-content").single()
        val share = stageExpanded.height / (720f * density)
        assertTrue(share in 0.62f..0.68f, "Expanded stage share should be ~66%, was $share")

        window.splitFraction = 0.5f
        waitForIdle()
        onNodeWithTag("ciacola-studio-horizontal-splitter", useUnmergedTree = true).performMouseInput { doubleClick() }
        waitForIdle()
        assertEquals(0.66f, window.splitFraction)
        assertEquals(listOf(0.66f), splits)

        window.toggleTimelineExpanded()
        waitForIdle()
        assertTrue(boundsOf("ciacola-timeline-collapsed-bar").isNotEmpty())
    }

    @Test
    fun overviewFullscreenAndChromelessModesRenderContentFullWindow() = runDesktopComposeUiTest(width = 1_100, height = 720) {
        val controller = TimelineFixtures.controller()
        val window = DocumentTimelineWindow(
            controller = controller,
            initialDocked = true,
            initialExpanded = true,
            topBarContent = { Box(Modifier.fillMaxWidth().height(36.dp).testTag("app-bar")) },
            trailingPane = { Box(Modifier.width(320.dp).fillMaxHeight().testTag("inspector")) },
        )
        var overview by mutableStateOf(false)
        var fullscreen by mutableStateOf(false)
        setKeymapContent {
            CompositionLocalProvider(LocalOverviewOpen provides overview, LocalPresentingFullscreen provides fullscreen) {
                Box(Modifier.size(1_100.dp, 720.dp)) {
                    window.decorator.decorateInTheme(isDark = true) { Box(Modifier.fillMaxSize().testTag("stage-content")) }
                }
            }
        }
        waitForIdle()
        val root = onRoot().fetchSemanticsNode().boundsInRoot
        onNodeWithTag("app-bar", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("inspector", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(boundsOf("stage-content").single().width < root.width)

        fun assertFullWindow(mode: String) {
            waitForIdle()
            val stage = boundsOf("stage-content").single()
            assertEquals(root.width, stage.width, 0.5f, "$mode: stage must span the full window width")
            assertEquals(root.height, stage.height, 0.5f, "$mode: stage must span the full window height")
            assertTrue(boundsOf("app-bar").isEmpty(), "$mode: no App Bar")
            assertTrue(boundsOf("inspector").isEmpty(), "$mode: no inspector")
            assertTrue(boundsOf("ciacola-doc-timeline-panel").isEmpty() && boundsOf("ciacola-timeline-collapsed-bar").isEmpty(), "$mode: no timeline")
        }
        overview = true
        assertFullWindow("Overview")
        overview = false
        fullscreen = true
        assertFullWindow("Fullscreen present")
        fullscreen = false
        window.showStudioChrome = false
        assertFullWindow("Chrome-less")
        window.showStudioChrome = true
        waitForIdle()
        onNodeWithTag("app-bar", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun alternateBottomContentAndOverlaySlotsKeepStageAndInspectorVisible() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        val window = DocumentTimelineWindow(
            controller = controller,
            initialDocked = true,
            trailingPane = { Box(Modifier.width(300.dp).fillMaxHeight().testTag("inspector")) },
            bottomDockHeaderLeading = { Text("Timeline | Issues", modifier = Modifier.testTag("dock-tabs")) },
        )
        setKeymapContent {
            Box(Modifier.size(1_100.dp, 720.dp)) {
                window.decorator.decorateInTheme(isDark = true) { Box(Modifier.fillMaxSize().testTag("stage-content")) }
            }
        }
        waitForIdle()
        onNodeWithTag("dock-tabs", useUnmergedTree = true).assertIsDisplayed()
        window.alternateBottomContent = { Box(Modifier.fillMaxSize().testTag("issues-list")) }
        waitForIdle()
        onNodeWithTag("issues-list", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("dock-tabs", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("stage-content", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("inspector", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(boundsOf("ciacola-timeline-collapsed-bar").isEmpty())

        window.fullWindowOverlayContent = { Box(Modifier.fillMaxSize().testTag("theme-sheet")) }
        waitForIdle()
        val root = onRoot().fetchSemanticsNode().boundsInRoot
        assertEquals(root.width, boundsOf("theme-sheet").single().width, 0.5f)
    }

    @Test
    fun headerBandRendersSegmentsTicksAndAddBeatButton() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s002", sceneIndex = 1, beatIndex = 0)
        setKeymapContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(1_200.dp, 520.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                }
            }
        }
        waitForIdle()
        assertTrue(boundsOf("ciacola-doc-timeline-headers-strip").isEmpty(), "Old beat pill strip is gone")
        assertTrue(boundsOf("ciacola-doc-timeline-minimap").isEmpty(), "Old minimap stripe is gone")
        val band = boundsOf("ciacola-timeline-header-band").single()
        assertEquals(22f, band.height / density.density, 0.5f)
        val ruler = boundsOf("ciacola-doc-timeline-ruler").single()
        assertTrue(band.bottom <= ruler.top + 0.5f, "Header band sits directly above the ruler")

        onNodeWithTag("ciacola-header-beat-s002-1", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(DocumentTimelineSelection.BeatHeader("s002", 1), controller.selection)

        val beatsBefore = controller.store.document.slides[1].beats.size
        onNodeWithTag("ciacola-doc-timeline-insert-beat", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-timeline-add-build-step", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(beatsBefore + 1, controller.store.document.slides[1].beats.size)
        assertEquals(2, controller.store.document.slides[0].beats.size, "Only the active slide gains a beat")
    }

    @Test
    fun aPanelThatOpensWithAnOffScreenSelectionScrollsItsRowIntoView() = runComposeUiTest {
        // The selection is set before the panel exists, so the reveal runs before the track list's
        // first layout. It must wait for that layout instead of dropping the reveal (#214).
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck())
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        controller.selectTracksForNode("big-27", "big-27:b")
        val trackId = (controller.selection as DocumentTimelineSelection.Track).trackId
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 360.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-track-row-$trackId", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun selectingANodeOnStageScrollsItsRowAndTimeBarIntoView() = runComposeUiTest {
        val controller = TimelineFixtures.controller(TimelineFixtures.largeDeck())
        controller.setTrackFilter(TimelineTrackFilterMode.AllSlides)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1_000.dp, 360.dp)) {
                    DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                }
            }
        }
        waitForIdle()
        controller.viewport.setZoomDpPerMs(0.5f, anchorX = 0f, surface = TimelineSurface.Docked)
        controller.viewport.scrollHorizontallyTo(0f, TimelineSurface.Docked)
        waitForIdle()

        controller.selectTracksForNode("big-27", "big-27:b")
        waitForIdle()
        val trackId = (controller.selection as DocumentTimelineSelection.Track).trackId
        onNodeWithTag("ciacola-doc-track-row-$trackId", useUnmergedTree = true).assertIsDisplayed()
        val row = controller.snapshot.snapshot.tracks.first { it.trackId == trackId }
        val (start, end) = row.timeRange()!!
        val x0 = controller.viewport.xForTime(start.toFloat(), TimelineSurface.Docked)
        val x1 = controller.viewport.xForTime(end.toFloat(), TimelineSurface.Docked)
        val widthPx = controller.viewport.viewportWidthPx(TimelineSurface.Docked)
        assertTrue(x0 >= 0f && x1 <= widthPx, "Selected bar must be horizontally visible ($x0..$x1 within 0..$widthPx)")
    }

    @Test
    fun animateTabUsesScrubFieldsPresetNamesAndOverflowDelete() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(340.dp, 900.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-field-track-duration", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(boundsOf("ciacola-doc-track-delete-build").isEmpty(), "Delete build is not next to the curve fields")

        // Typed entry commits on Enter; arrow keys step.
        onNodeWithTag("ciacola-scrub-input-track-duration", useUnmergedTree = true).performTextReplacement("640")
        onNodeWithTag("ciacola-scrub-input-track-duration", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        fun duration() = (controller.selectedTrackRef() as DocumentTimelineTrackRef.SlideBuildTrack).trackPlan.durationMs
        assertEquals(640, duration())
        onNodeWithTag("ciacola-scrub-input-track-duration", useUnmergedTree = true).performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(650, duration())

        // Destructive action lives in the section overflow menu.
        onNodeWithTag("ciacola-animate-overflow-track", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-track-delete-build", useUnmergedTree = true).performClick()
        waitForIdle()
        val prose = controller.store.document.slides[0].nodes.first { it.id == "s1:prose" }
        assertTrue(prose.builds.isEmpty(), "Delete build from the overflow menu removes the build")
    }

    @Test
    fun phaseCurveDropdownsShowPresetNamesNotBezierTuples() = runComposeUiTest {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(340.dp, 400.dp)) {
                    InteractivePhaseBarsEditor(
                        resolvedPhases = ResolvedPhaseTimings(
                            exit = Timing(delayMs = 0, durationMs = 200, curve = Curve.Bezier(0.2, 0.0, 0.0, 1.0)),
                            move = Timing(delayMs = 0, durationMs = 400, curve = Curve.EaseInOut),
                            enter = Timing(delayMs = 100, durationMs = 300, curve = Curve.Bezier(0.13, 0.8, 0.3, 0.9)),
                        ),
                        tagPrefix = "test",
                        onBeginGesture = {},
                        onCommitGesture = {},
                        onCancelGesture = {},
                        onPhaseUpdated = { _, _, _, _, _ -> },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithText("Standard", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Ease in-out", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Custom", useUnmergedTree = true).assertIsDisplayed()
        assertTrue(
            onAllNodesWithTag("ciacola-test-phase-exit-curve", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty(),
        )
        onNodeWithText("Bezier(", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun compactTransportBarAt640PxKeepsFilterAndScopeReachableWithoutOverflow() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(640.dp, 360.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        showInlineInspector = false,
                        headerLeadingContent = { Text("Timeline · Issues", modifier = Modifier.testTag("dock-tabs")) },
                        onToggleExpanded = {},
                    )
                }
            }
        }
        waitForIdle()

        val root = onRoot().fetchSemanticsNode().boundsInRoot
        onNodeWithTag("ciacola-doc-timeline-search-toggle", useUnmergedTree = true).assertIsDisplayed()
        val slideChip = onNodeWithTag("ciacola-timeline-filter-current", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val allChip = onNodeWithTag("ciacola-timeline-filter-all", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val expandBtn = onNodeWithTag("ciacola-timeline-expand-toggle", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(slideChip.right <= root.right && allChip.right <= root.right && expandBtn.right <= root.right)

        // Opening track search at 640dp moves Slide | All into the View menu instead of hiding it or clipping.
        onNodeWithTag("ciacola-doc-timeline-search-toggle", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true).assertIsDisplayed()
        val zoomBtn = onNodeWithTag("ciacola-doc-timeline-zoom-menu", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val expandAfter = onNodeWithTag("ciacola-timeline-expand-toggle", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(zoomBtn.right <= root.right && expandAfter.right <= root.right)

        onNodeWithTag("ciacola-doc-timeline-zoom-menu", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-timeline-filter-all", useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals(TimelineTrackFilterMode.AllSlides, controller.trackFilterMode)
    }

    @Test
    fun narrowSearchAt640PxNoTabsAnd660PxWithTabsKeepsControlsInsideBounds() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        var widthDp by androidx.compose.runtime.mutableStateOf(640.dp)
        var withLeadingTabs by androidx.compose.runtime.mutableStateOf(false)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(widthDp, 360.dp)) {
                    DocumentTimelineStudioPanel(
                        controller = controller,
                        showInlineInspector = false,
                        headerLeadingContent = if (withLeadingTabs) {
                            { Text("Timeline · Issues") }
                        } else {
                            null
                        },
                        onToggleExpanded = {},
                    )
                }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-doc-timeline-search-toggle", useUnmergedTree = true).performClick()
        waitForIdle()
        val root640 = onRoot().fetchSemanticsNode().boundsInRoot
        onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true).assertIsDisplayed()
        val zoom640 = onNodeWithTag("ciacola-doc-timeline-zoom-menu", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val expand640 = onNodeWithTag("ciacola-timeline-expand-toggle", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(zoom640.right <= root640.right && expand640.right <= root640.right)

        withLeadingTabs = true
        widthDp = 660.dp
        waitForIdle()
        val root660 = onRoot().fetchSemanticsNode().boundsInRoot
        val zoom660 = onNodeWithTag("ciacola-doc-timeline-zoom-menu", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val expand660 = onNodeWithTag("ciacola-timeline-expand-toggle", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        assertTrue(zoom660.right <= root660.right && expand660.right <= root660.right)
    }

    @Test
    fun clickingInsideAFocusedTimelineTextFieldKeepsItFocusedAndItsText() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStudioA11yFocusState provides StudioA11yFocusState()) {
                    // Compact width: the search field is opened from its toggle and closes when it blurs.
                    Box(Modifier.size(640.dp, 360.dp)) {
                        DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                    }
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-timeline-search-toggle", useUnmergedTree = true).performClick()
        waitForIdle()
        val search = onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true)
        search.performClick()
        waitForIdle()
        search.assertIsFocused()
        search.performTextInput("amb")
        waitForIdle()

        // A second press inside the field (to move the caret) must not pull focus to the panel.
        search.performClick()
        waitForIdle()
        search.assertIsFocused()
        assertEquals("amb", search.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text)
    }

    @Test
    fun downDoesNotWalkMasterTracksWhileALoopSubCompositionIsOpen() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s002", sceneIndex = 0, beatIndex = 0)
        val loopId = controller.snapshot.trackRefsByTrackId.keys.first { it.startsWith("doc:loop:") }.removePrefix("doc:loop:")
        controller.enterLoopSubComp(loopId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStudioA11yFocusState provides StudioA11yFocusState()) {
                    Box(Modifier.size(1_200.dp, 360.dp)) {
                        DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                    }
                }
            }
        }
        waitForIdle()
        val before = controller.selection
        val panel = onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true)
        focusTimelinePanel()
        waitForIdle()
        panel.performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        assertEquals(before, controller.selection, "Down must not select master tracks hidden behind the loop sub-composition")
    }

    @Test
    fun upOnAFocusedBezierHandleNudgesItInsteadOfSelectingAnotherTrack() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStudioA11yFocusState provides StudioA11yFocusState()) {
                    Box(Modifier.size(1_400.dp, 900.dp)) {
                        DocumentTimelineStudioPanel(controller = controller, showInlineInspector = true)
                    }
                }
            }
        }
        waitForIdle()
        val selectionBefore = controller.selection
        val handle = onNodeWithTag("ciacola-bezier-handle-p1", useUnmergedTree = true)
        fun handleY() = handle.fetchSemanticsNode().config.getOrNull(SemanticsProperties.StateDescription)!!
            .substringAfter("Y ").toDouble()
        val yBefore = handleY()
        val handles = onNodeWithTag("ciacola-bezier-handles", useUnmergedTree = true)
        handles.requestFocus()
        waitForIdle()
        handles.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals(selectionBefore, controller.selection, "Up on a curve handle must not walk the track rows")
        assertTrue(handleY() > yBefore, "Up on a curve handle nudges it up (was $yBefore, now ${handleY()})")
    }

    private fun ComposeUiTest.setTimelinePanel(controller: DocumentTimelineController, width: Dp) =
        setResizableTimelinePanel(controller) { width }

    private fun ComposeUiTest.setResizableTimelinePanel(controller: DocumentTimelineController, width: () -> Dp) {
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalStudioA11yFocusState provides StudioA11yFocusState()) {
                    Box(Modifier.size(width(), 360.dp)) {
                        DocumentTimelineStudioPanel(controller = controller, showInlineInspector = false)
                    }
                }
            }
        }
        waitForIdle()
    }

    private fun ComposeUiTest.searchText(): String? =
        onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true).fetchSemanticsNode()
            .config.getOrNull(SemanticsProperties.EditableText)?.text

    @Test
    fun escInTheTrackFilterClearsItAndLeavesTheFieldWithoutTouchingTheSelection() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s002", sceneIndex = 0, beatIndex = 0)
        controller.selectTracksForNode("s002", "wave")
        setTimelinePanel(controller, 1_200.dp)
        val selection = controller.selection
        val search = onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true)
        search.performClick()
        waitForIdle()
        search.performTextInput("ti x")
        waitForIdle()
        assertEquals("ti x", controller.trackSearchQuery)

        search.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals("", controller.trackSearchQuery)
        assertEquals("", searchText())
        search.assertIsNotFocused()
        assertEquals(selection, controller.selection, "Esc in the filter must not reach the timeline's own Esc")
    }

    @Test
    fun ctrlFInTheTimelineOpensAndFocusesTheCollapsedTrackFilter() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        setTimelinePanel(controller, 640.dp)
        assertTrue(boundsOf("ciacola-doc-timeline-search").isEmpty(), "Filter starts collapsed to its icon at 640dp")
        // Any focused control inside the timeline panel.
        val play = onNodeWithTag("ciacola-timeline-transport-group", useUnmergedTree = true)
        play.requestFocus()
        waitForIdle()
        play.performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.F)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true).assertIsFocused()
    }

    @Test
    fun clearButtonEmptiesTheTrackFilter() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        setTimelinePanel(controller, 1_200.dp)
        val search = onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true)
        search.performClick()
        search.performTextInput("amb")
        waitForIdle()
        assertEquals("amb", controller.trackSearchQuery)
        onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("ciacola-doc-timeline-search")), useUnmergedTree = true)
            .fetchSemanticsNodes().also { assertTrue(it.isNotEmpty(), "The filter shows a clear button once it has text") }
        onAllNodes(hasClickAction() and hasAnyAncestor(hasTestTag("ciacola-doc-timeline-search")), useUnmergedTree = true)[0]
            .performClick()
        waitForIdle()
        assertEquals("", controller.trackSearchQuery)
        assertEquals("", searchText())
    }

    private fun ComposeUiTest.ctrlFFrom(tag: String) {
        val node = onNodeWithTag(tag, useUnmergedTree = true)
        node.requestFocus()
        waitForIdle()
        node.performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.F)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
    }

    private fun ComposeUiTest.ctrlFRefocusesAnOpenFilterWithAQuery(width: Dp) {
        val controller = TimelineFixtures.controller()
        setTimelinePanel(controller, width)
        val search = onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true)
        ctrlFFrom("ciacola-timeline-transport-group")
        search.assertIsFocused()
        search.performTextInput("amb")
        waitForIdle()

        // Move focus to another timeline control; the filter stays open because it has a query.
        onNodeWithTag("ciacola-timeline-transport-group", useUnmergedTree = true).requestFocus()
        waitForIdle()
        search.assertIsNotFocused()

        ctrlFFrom("ciacola-timeline-transport-group")
        search.assertIsFocused()
        assertEquals("amb", controller.trackSearchQuery)
    }

    @Test
    fun ctrlFRefocusesTheOpenNarrowTrackFilter() = runComposeUiTest { ctrlFRefocusesAnOpenFilterWithAQuery(640.dp) }

    @Test
    fun ctrlFRefocusesTheInlineTrackFilter() = runComposeUiTest { ctrlFRefocusesAnOpenFilterWithAQuery(1_200.dp) }

    @Test
    fun aNarrowerTimelineLeavesTheFilterClosedAfterItLostTheFocus() = runDesktopComposeUiTest(width = 1_400, height = 400) {
        val controller = TimelineFixtures.controller()
        var width by mutableStateOf(1_200.dp)
        setResizableTimelinePanel(controller) { width }
        ctrlFFrom("ciacola-timeline-transport-group")
        onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true).assertIsFocused()
        val transport = onNodeWithTag("ciacola-timeline-transport-group", useUnmergedTree = true)
        transport.requestFocus()
        waitForIdle()

        width = 640.dp
        waitForIdle()
        assertTrue(boundsOf("ciacola-doc-timeline-search").isEmpty(), "the empty filter stays closed and takes no focus")
        onNodeWithTag("ciacola-doc-timeline-search-toggle", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun aNarrowerTimelineKeepsTheFilterThatHasTheFocus() = runDesktopComposeUiTest(width = 1_400, height = 400) {
        val controller = TimelineFixtures.controller()
        var width by mutableStateOf(1_200.dp)
        setResizableTimelinePanel(controller) { width }
        val search = onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true)
        search.performClick()
        waitForIdle()
        search.performTextInput("amb")
        waitForIdle()

        width = 640.dp
        waitForIdle()
        search.assertIsFocused()
        search.performTextReplacement("")
        waitForIdle()
        search.assertIsFocused()
        search.performTextInput("wave")
        waitForIdle()
        assertEquals("wave", controller.trackSearchQuery)
    }

    @Test
    fun theClearButtonLeavesTheNarrowTrackFilterOpen() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        setTimelinePanel(controller, 640.dp)
        ctrlFFrom("ciacola-timeline-transport-group")
        val search = onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true)
        search.performTextInput("amb")
        waitForIdle()
        onNodeWithTag("Jewel.Search.Clear", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("", controller.trackSearchQuery)
        search.assertIsFocused()
    }

    private fun ComposeUiTest.focusPanelAndPress(key: Key) {
        val panel = onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true)
        focusTimelinePanel()
        waitForIdle()
        panel.performKeyInput { pressKey(key) }
        waitForIdle()
    }

    @Test
    fun transportKeysDriveTheDockedTimelineWithFocus() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        setTimelinePanel(controller, 1_200.dp)
        val total = controller.snapshot.snapshot.totalDurationMs

        focusPanelAndPress(Key.Spacebar)
        assertTrue(controller.isPlaying, "Space plays")
        focusPanelAndPress(Key.K)
        assertFalse(controller.isPlaying, "K pauses")

        focusPanelAndPress(Key.MoveEnd)
        assertEquals(total, controller.playheadMs, "End goes to the end")
        focusPanelAndPress(Key.MoveHome)
        assertEquals(0, controller.playheadMs, "Home goes to the start")
        focusPanelAndPress(Key.L)
        val afterNext = controller.playheadMs
        assertTrue(afterNext > 0, "L steps to the next build step")
        focusPanelAndPress(Key.J)
        assertTrue(controller.playheadMs < afterNext, "J steps back")

        val zoom = controller.viewport.dpPerMs
        focusPanelAndPress(Key.Equals)
        assertTrue(controller.viewport.dpPerMs > zoom, "= zooms in")
        val zoomedIn = controller.viewport.dpPerMs
        focusPanelAndPress(Key.Minus)
        assertTrue(controller.viewport.dpPerMs < zoomedIn, "- zooms out")
    }

    @Test
    fun aHeldDeleteRemovesOneBuildStep() = runComposeUiTest {
        val deck = TimelineFixtures.deck()
        val controller = TimelineFixtures.controller(
            deck.copy(slides = deck.slides.map { if (it.id == "s001") it.copy(beats = it.beats + List(4) { BeatSpec() }) else it }),
        )
        fun steps() = controller.store.document.slides.first { it.id == "s001" }.beats.size
        val before = steps()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selection = DocumentTimelineSelection.BeatHeader("s001", 1)
        setTimelinePanel(controller, 1_200.dp)
        focusTimelinePanel()
        waitForIdle()
        onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true).performKeyInput {
            keyDown(Key.Delete)
            advanceEventTime(1_500)
            keyUp(Key.Delete)
        }
        waitForIdle()
        assertEquals(before - 1, steps())
    }

    @Test
    fun deleteDoesNothingWhileALoopTimelineIsOpen() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val loop = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>().first()
        controller.enterLoopSubComp(loop.loopId)
        controller.selectTracksForNode("s001", "s1:prose")
        assertEquals(loop.loopId, controller.activeSubCompLoopId, "picking an element leaves the loop open")
        setTimelinePanel(controller, 1_200.dp)
        focusPanelAndPress(Key.Delete)
        assertFalse(controller.store.canUndo, "the loop's timeline does not show the selected animation")

        controller.exitLoopSubComp()
        waitForIdle()
        focusPanelAndPress(Key.Delete)
        assertTrue(controller.store.canUndo, "Delete works again in the slide timeline")
    }

    @Test
    fun deleteRemovesTheSelectedAnimationLikeItsContextMenu() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        val ref = controller.selectedTrackRef() as DocumentTimelineTrackRef.SlideBuildTrack
        val buildsBefore = controller.store.document.slides.first { it.id == ref.slideId }
            .nodes.first { it.id == ref.nodeId }.builds.size
        setTimelinePanel(controller, 1_200.dp)
        focusPanelAndPress(Key.Delete)
        val buildsAfter = controller.store.document.slides.first { it.id == ref.slideId }
            .nodes.first { it.id == ref.nodeId }.builds.size
        assertEquals(buildsBefore - 1, buildsAfter)
        assertEquals(ref.nodeId, controller.highlightedNodeId, "the element stays selected (#170)")
        assertTrue(controller.store.canUndo, "Delete is one undoable step")
    }

    @Test
    fun transportKeysWorkInsideALoopSubComposition() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s002", sceneIndex = 0, beatIndex = 0)
        val loopId = controller.snapshot.trackRefsByTrackId.keys.first { it.startsWith("doc:loop:") }.removePrefix("doc:loop:")
        controller.enterLoopSubComp(loopId)
        setTimelinePanel(controller, 1_200.dp)
        val period = controller.activeSubCompLoopRef()!!.effectivePeriodMs
        val playhead = controller.playheadMs

        focusPanelAndPress(Key.MoveEnd)
        assertEquals(period, controller.subCompositionScrubMillis)
        focusPanelAndPress(Key.MoveHome)
        assertEquals(0L, controller.subCompositionScrubMillis)
        focusPanelAndPress(Key.L)
        assertEquals(playhead, controller.playheadMs, "Build stepping is for the master timeline only")

        // A playing loop never goes idle, so toggle with the test clock stopped.
        mainClock.autoAdvance = false
        val panel = onNodeWithTag("ciacola-doc-timeline-panel", useUnmergedTree = true)
        panel.performKeyInput { pressKey(Key.Spacebar) }
        assertTrue(controller.isPlaying, "Space plays the loop")
        panel.performKeyInput { pressKey(Key.K) }
        assertFalse(controller.isPlaying, "K pauses it")
        mainClock.autoAdvance = true
    }

    @Test
    fun spaceTypedInTheTrackFilterIsTextNotPlayback() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        setTimelinePanel(controller, 1_200.dp)
        val search = onNodeWithTag("ciacola-doc-timeline-search", useUnmergedTree = true)
        search.performClick()
        waitForIdle()
        search.performTextInput("a b")
        // The Space key-down reaches the timeline's key handlers while the filter is focused.
        search.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertFalse(controller.isPlaying, "Space in the filter must not toggle playback")
        assertEquals("a b", controller.trackSearchQuery)
    }

    @Test
    fun spaceOnTheFocusedTrackListPlaysInsteadOfSelectingARow() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.selectTracksForNode("s001", "s1:prose")
        setTimelinePanel(controller, 1_200.dp)
        // The track list is one Tab stop (#510): its rows never take focus themselves.
        val list = onNodeWithTag("ciacola-doc-timeline-track-list", useUnmergedTree = true)
        list.requestFocus()
        waitForIdle()
        runOnIdle { controller.clearSelection() }
        list.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertTrue(controller.isPlaying, "Space on the focused track list plays")
        assertEquals(DocumentTimelineSelection.None, controller.selection, "Space must not click (select) the highlighted row")
        list.performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        assertFalse(controller.isPlaying)
    }

    @Test
    fun aFocusedTimelineRootRunsTransportKeysButNeverDeletes() = runComposeUiTest {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val root = FocusRequester()
        setKeymapContent {
            Box(
                Modifier.size(400.dp, 200.dp)
                    .timelineRootTransportBindings(controller, keysEnabled = true, surface = TimelineSurface.Docked)
                    .focusRequester(root)
                    .focusable()
                    .testTag("root"),
            )
        }
        runOnIdle { root.requestFocus() }
        waitForIdle()
        val node = onNodeWithTag("root")
        node.performKeyInput { pressKey(Key.MoveEnd) }
        assertEquals(controller.snapshot.snapshot.totalDurationMs, controller.playheadMs)
        node.performKeyInput { pressKey(Key.MoveHome) }
        assertEquals(0, controller.playheadMs)
        runOnIdle { controller.selectTracksForNode("s001", "s1:prose") }
        val revision = controller.store.revision
        node.performKeyInput { pressKey(Key.Backspace) }
        assertEquals(revision, controller.store.revision, "The root path never deletes")
        assertFalse(controller.store.canUndo)

        val loopId = controller.snapshot.trackRefsByTrackId.keys.first { it.startsWith("doc:loop:") }.removePrefix("doc:loop:")
        runOnIdle { controller.enterLoopSubComp(loopId) }
        node.performKeyInput { pressKey(Key.MoveEnd) }
        assertEquals(controller.activeSubCompLoopRef()!!.effectivePeriodMs, controller.subCompositionScrubMillis)
        mainClock.autoAdvance = false
        node.performKeyInput { pressKey(Key.K) }
        assertTrue(controller.isPlaying)
        node.performKeyInput { pressKey(Key.K) }
        assertFalse(controller.isPlaying)
        mainClock.autoAdvance = true
    }
}
