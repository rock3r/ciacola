package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.withKeyDown
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class TimelineAnimateAuthoringTest {

    private fun magicMoveAndStaticDeck(): DeckDocument = DeckDocument(
        id = "magic-move-static",
        title = "Magic Move & Static",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Intro",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "static-hero",
                        frame = FrameSpec(100.0, 120.0, 500.0, 90.0),
                        text = TextPayload(value = RichTextValue.Plain("Static Hero"), style = "title"),
                        builds = emptyList(),
                    ),
                    NodeSpec(
                        id = "shared-box",
                        frame = FrameSpec(100.0, 260.0, 200.0, 120.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(Build.Enter(beat = 0, effect = "dissolve", durationMs = 300)),
                    ),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600),
            ),
            SlideSpec(
                id = "s2",
                title = "Target",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "shared-box",
                        frame = FrameSpec(600.0, 260.0, 260.0, 140.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun staticElementOnMagicMoveSlideShowsOwnEmptyStateAndTransitionLinkRow() = runComposeUiTest {
        val store = DeckDocumentStore(magicMoveAndStaticDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)

        // #143: trackIdsForNode must NEVER match TransitionTrackBar for a 0-build static node.
        val resolvedIds = DocumentTimelineSelectionSupport.trackIdsForNode(
            snapshot = controller.snapshot,
            slideId = "s1",
            nodeId = "static-hero",
            preferredBeat = 0,
        )
        assertTrue(resolvedIds.isEmpty(), "Expected no own tracks for static-hero, got $resolvedIds")

        // TransitionTrackBar still exists on the snapshot for Magic Move!
        assertTrue(
            controller.snapshot.trackRefsByTrackId.values.any {
                it is DocumentTimelineTrackRef.TransitionTrackBar && it.nodeId == "static-hero"
            },
        )

        // Switching from a Loop or Track selection to static-hero clears stale Track/Loop selection.
        val sharedTrack = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "shared-box" }
        controller.selectTrack(sharedTrack.trackId)
        assertIs<DocumentTimelineSelection.Track>(controller.selection)

        controller.selectTracksForNode("s1", "static-hero")
        assertEquals(DocumentTimelineSelection.None, controller.selection)
        assertEquals("static-hero", controller.highlightedNodeId)

        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 720.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()

        // Must show the element's own Animations header + empty state + Add Animation… CTA + transition link.
        onNodeWithTag("ciacola-animate-animations-header", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-node-no-builds", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-add-empty-button", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-transition-link", useUnmergedTree = false)
            .assertIsDisplayed()
            .assertTextContains("Also moves in Slide 1 → 2 · Magic Move")

        // Must NOT show the shared transition's Timing editor as the element's own build.
        assertEquals(0, onAllNodesWithTag("ciacola-scrub-field-track-duration", useUnmergedTree = true).fetchSemanticsNodes().size)

        // Clicking the transition link switches selection to the TransitionHeader.
        onNodeWithTag("ciacola-animate-transition-link", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(
            DocumentTimelineSelection.TransitionHeader("s1", "s2"),
            controller.selection,
        )
        onNodeWithTag("ciacola-animate-transition-header", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun addAnimationEmptyStateAndGroupedMenuCreatesBuildSelectsTrackAndSupportsReorderDuplicateDelete() = runComposeUiTest {
        val store = DeckDocumentStore(magicMoveAndStaticDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
        controller.selectTracksForNode("s1", "static-hero")

        setContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(360.dp, 840.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()

        // 0-build element must disable "Copy Animations" and omit trailing period on empty state.
        onNodeWithTag("ciacola-animate-node-no-builds", useUnmergedTree = true)
            .assertTextContains("This element has no animations yet")
        onNodeWithText("Copy Animations", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Paste Animations", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-builds-copy", useUnmergedTree = true).assertIsNotEnabled()

        // 1. Click DefaultButton("Add Animation…") -> opens the effect browser, grouped by build kind.
        onNodeWithTag("ciacola-animate-add-empty-button", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-animate-add-menu", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Enter", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Emphasis", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithText("Exit", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-add-anim-change", useUnmergedTree = true).assertIsDisplayed()

        // Pick Dissolve from the Enter effects.
        onNodeWithTag("ciacola-add-anim-group-enter", useUnmergedTree = true).performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-enter-dissolve", useUnmergedTree = true).performClick()
        waitForIdle()

        val heroAfterEnter = store.document.slides[0].nodes.first { it.id == "static-hero" }
        assertEquals(1, heroAfterEnter.builds.size)
        val enterBuild = assertIs<Build.Enter>(heroAfterEnter.builds[0])
        assertEquals("dissolve", enterBuild.effect)
        assertEquals(0, enterBuild.beat)
        assertIs<DocumentTimelineSelection.Track>(controller.selection)
        onNodeWithTag("ciacola-animate-build-row-0", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-scrub-field-track-duration", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-builds-copy", useUnmergedTree = true).assertIsEnabled()

        // 2. Add a second animation (Emphasis -> Jiggle) on Beat 1 from the header '+' IconActionButton.
        onNodeWithTag("ciacola-animate-add-button", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-group-emphasis", useUnmergedTree = true).performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-emphasis-jiggle", useUnmergedTree = true).performClick()
        waitForIdle()

        val heroAfterEmphasis = store.document.slides[0].nodes.first { it.id == "static-hero" }
        assertEquals(2, heroAfterEmphasis.builds.size)
        val empBuild = assertIs<Build.Emphasis>(heroAfterEmphasis.builds[1])
        assertEquals("jiggle", empBuild.effect)
        assertEquals(1, empBuild.beat)
        onNodeWithTag("ciacola-animate-build-row-1", useUnmergedTree = true).assertIsDisplayed()

        // Row action menu button meets WCAG >= 24.dp and disables Move Up/Move Down across beat boundaries.
        onNodeWithTag("ciacola-animate-build-row-1", useUnmergedTree = true)
            .requestFocus()
            .assertIsFocused()
        val menuBounds = onNodeWithTag("ciacola-animate-build-row-menu-1", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(menuBounds.right - menuBounds.left >= 24.dp)
        assertTrue(menuBounds.bottom - menuBounds.top >= 24.dp)
        onNodeWithTag("ciacola-animate-build-row-menu-1", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithText("Move Up", useUnmergedTree = false).assertIsNotEnabled()
        onNodeWithText("Move Down", useUnmergedTree = false).assertIsNotEnabled()
        // Duplicate creates a second beat-1 build, where Move Up within beat 1 is enabled and reorders cleanly.
        onNodeWithText("Duplicate", useUnmergedTree = false).performClick()
        waitForIdle()
        assertEquals(3, store.document.slides[0].nodes.first { it.id == "static-hero" }.builds.size)

        runOnIdle {
            assertTrue(
                controller.addBuild(
                    "s1",
                    "static-hero",
                    Build.Emphasis(beat = 1, effect = "pulse", durationMs = 450),
                ),
            )
        }
        waitForIdle()
        onNodeWithTag("ciacola-animate-build-row-menu-3", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithText("Move Up", useUnmergedTree = false).assertIsEnabled().performClick()
        waitForIdle()
        val reorderedBuilds = store.document.slides[0].nodes.first { it.id == "static-hero" }.builds
        assertEquals(
            listOf("dissolve", "jiggle", "pulse", "jiggle"),
            reorderedBuilds.map {
                when (it) {
                    is Build.Enter -> it.effect
                    is Build.Emphasis -> it.effect
                    is Build.Exit -> it.effect
                    is Build.Change -> "change"
                    else -> it.toString()
                }
            },
        )

        runOnIdle {
            controller.performUndo()
            controller.performUndo()
            controller.performUndo()
        }
        waitForIdle()
        assertEquals(2, store.document.slides[0].nodes.first { it.id == "static-hero" }.builds.size)
    }

    @Test
    fun nodeOwnedLoopInspectorSurfacesAnimationsHeaderAndOsAwareClipboardShortcut() = runComposeUiTest {
        val doc = DeckDocument(
            id = "loop-node-doc",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            defaultTheme = "dark",
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "wave",
                            frame = FrameSpec(100.0, 100.0, 200.0, 120.0),
                            specimen = SpecimenPayload(ref = "wave"),
                            builds = listOf(Build.Enter(beat = 0, effect = "dissolve", durationMs = 300)),
                        ),
                    ),
                ),
            ),
        )
        val registry = deckSpecimens {
            specimen("wave", "Wave") {
                loop(name = "wave-loop", label = "Wave", periodMs = 2000L)
                content {}
            }
        }
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store, specimens = registry)
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
        val loopTrack = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.LoopTrackBar>()
            .first { it.nodeId == "wave" }
        controller.selectTrack(loopTrack.trackId)

        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(
                    Modifier
                        .size(360.dp, 720.dp)
                        .then(rememberStudioShortcutHost(StudioKeymap(isMac = false)).resolverRootModifier)
                        .timelineRootCommandBindings(
                            controller = controller,
                            keysEnabled = true,
                            rootIsFocused = true,
                            surface = TimelineSurface.Docked,
                        )
                        .focusable()
                        .testTag("timeline-root"),
                ) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-animate-animations-header", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-add-button", useUnmergedTree = true).assertIsDisplayed()

        // Off macOS, copying builds is Ctrl+Shift+C; the same keys with Meta do nothing.
        val root = onNodeWithTag("timeline-root")
        root.requestFocus()
        waitForIdle()
        root.performKeyInput { withKeyDown(Key.MetaLeft) { withKeyDown(Key.ShiftLeft) { pressKey(Key.C) } } }
        waitForIdle()
        assertNull(controller.copiedBuilds)
        root.performKeyInput { withKeyDown(Key.CtrlLeft) { withKeyDown(Key.ShiftLeft) { pressKey(Key.C) } } }
        waitForIdle()
        assertEquals("wave", controller.copiedBuilds?.sourceNodeId)
    }

    private fun multiBeatMagicMoveDeck(): DeckDocument = DeckDocument(
        id = "multi-beat-mm",
        title = "Magic Move & Static",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Intro",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "static-hero",
                        frame = FrameSpec(100.0, 120.0, 500.0, 90.0),
                        text = TextPayload(value = RichTextValue.Plain("Static Hero"), style = "title"),
                    ),
                    NodeSpec(
                        id = "shared-box",
                        frame = FrameSpec(100.0, 260.0, 200.0, 120.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(Build.Enter(beat = 0, effect = "dissolve", durationMs = 300)),
                    ),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600),
            ),
            SlideSpec(
                id = "s2",
                title = "Target",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "shared-box",
                        frame = FrameSpec(600.0, 260.0, 260.0, 140.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                    ),
                    NodeSpec(
                        id = "s2-box",
                        frame = FrameSpec(600.0, 460.0, 260.0, 140.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect),
                        builds = listOf(Build.Enter(beat = 0, effect = "dissolve", durationMs = 300)),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun selectingStaticElementAfterTransitionOrBeatHeaderShowsElementEmptyStateAndOpensAddMenu() {
        for (mode in listOf("transition-header", "beat-header", "none")) {
            runComposeUiTest {
                val store = DeckDocumentStore(multiBeatMagicMoveDeck(), initialLoad = DeckLoadState.Loaded)
                val controller = DocumentTimelineController(store)
                controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
                when (mode) {
                    "transition-header" -> controller.selectTransitionHeader("s1", "s2")
                    "beat-header" -> controller.selectBeatHeader("s1", 1)
                }
                controller.selectTracksForNode("s1", "static-hero")
                assertEquals(DocumentTimelineSelection.None, controller.selection)
                controller.requestOpenAddAnimationMenu()
                setContent {
                    CiacolaJewelTheme(isDark = true) {
                        Box(Modifier.size(360.dp, 720.dp)) {
                            DocumentTimelineMotionInspector(controller = controller)
                        }
                    }
                }
                waitForIdle()
                onNodeWithTag("ciacola-animate-animations-header", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithTag("ciacola-animate-node-no-builds", useUnmergedTree = true).assertIsDisplayed()
                onNodeWithTag("ciacola-animate-add-menu", useUnmergedTree = true).assertIsDisplayed()
                assertFalse(controller.pendingAddAnimationMenuRequest)

                // Selecting another node later does not re-open a consumed menu.
                runOnIdle { controller.selectTracksForNode("s1", "shared-box") }
                waitForIdle()
                assertTrue(
                    onAllNodesWithTag("ciacola-animate-add-menu", useUnmergedTree = true)
                        .fetchSemanticsNodes()
                        .isEmpty(),
                )
            }
        }
    }

    private fun opacity(beat: Int, value: Double) = Build.Change(beat = beat, set = buildJsonObject { put("opacity", value) })

    /** Adds a Change from the menu, on [presentedBeat], to an element with [builds] on a slide with [beats] build steps. */
    private fun addChange(beats: Int, presentedBeat: Int, builds: List<Build>, check: (before: NodeSpec, after: NodeSpec, steps: Int) -> Unit) =
        runComposeUiTest {
            val node = NodeSpec(
                id = "box",
                frame = FrameSpec(100.0, 100.0, 200.0, 120.0),
                shape = ShapePayload(geometry = ShapeGeometry.Rect),
                opacity = 0.9,
                builds = builds,
            )
            val slide = SlideSpec(id = "s1", beats = List(beats) { BeatSpec() }, nodes = listOf(node))
            val store = DeckDocumentStore(DeckDocument(id = "add-change", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
            val controller = DocumentTimelineController(store)
            controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = presentedBeat)
            controller.selectTracksForNode("s1", "box")
            controller.requestOpenAddAnimationMenu()
            setContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(420.dp, 1000.dp)) { DocumentTimelineMotionInspector(controller = controller) }
                }
            }
            waitForIdle()
            onNodeWithTag("ciacola-add-anim-change", useUnmergedTree = true).performClick()
            waitForIdle()
            val edited = store.document.slides.single()
            assertEquals(builds.size + 1, edited.nodes.single().builds.size)
            check(node, edited.nodes.single(), edited.beats.size)
        }

    private fun assertSameOpacityOnEachStep(before: NodeSpec, after: NodeSpec, steps: Int) {
        fun shown(node: NodeSpec) = (0 until steps).map { JsonMergePatch.resolveNodeAtBeat(node, it).opacity }
        assertEquals(shown(before), shown(after))
    }

    @Test
    fun aNewChangeStartsWithTheOpacityOfItsBuildStep() {
        addChange(beats = 3, presentedBeat = 2, builds = listOf(opacity(1, 0.3)), check = ::assertSameOpacityOnEachStep)
    }

    @Test
    fun aNewChangeGoesAfterTheOtherChangesOfItsBuildStep() {
        addChange(beats = 3, presentedBeat = 1, builds = listOf(opacity(1, 0.3), opacity(1, 0.6), opacity(2, 0.2))) { before, after, steps ->
            assertSameOpacityOnEachStep(before, after, steps)
            assertEquals(before.builds, after.builds.filterIndexed { index, _ -> index != 2 }, "the new one is the last on its step")
            assertEquals(1, after.builds[2].beat)
        }
    }

    @Test
    fun aNewChangeOnABuildStepThatDoesNotExistYetStartsWithTheOpacityBeforeIt() {
        addChange(beats = 1, presentedBeat = 0, builds = listOf(opacity(0, 0.3))) { before, after, steps ->
            assertEquals(2, steps, "the menu adds the build step")
            assertSameOpacityOnEachStep(before, after, steps)
        }
    }

    @Test
    fun aNewChangeOnAHiddenElementKeepsItsOpacity() {
        val builds = listOf(opacity(1, 0.3), Build.Exit(beat = 1, effect = "dissolve", durationMs = 200))
        addChange(beats = 3, presentedBeat = 2, builds = builds, check = ::assertSameOpacityOnEachStep)
    }

    @Test
    fun aNewChangeOnAnElementWithoutChangesKeepsItsOwnOpacity() {
        addChange(beats = 2, presentedBeat = 1, builds = emptyList(), check = ::assertSameOpacityOnEachStep)
    }

    @Test
    fun unconsumedAddAnimationRequestIsDroppedWhenNoElementSectionIsActive() = runComposeUiTest {
        val store = DeckDocumentStore(multiBeatMagicMoveDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
        controller.selectBeatHeader("s1", 1)
        controller.requestOpenAddAnimationMenu()
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 720.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()
        assertFalse(controller.pendingAddAnimationMenuRequest)

        runOnIdle { controller.selectTracksForNode("s1", "shared-box") }
        waitForIdle()
        assertTrue(
            onAllNodesWithTag("ciacola-animate-add-menu", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isEmpty(),
        )
    }

    @Test
    fun addAnimationOnNonPresentedSlideDoesNotInheritOtherSlidePlayheadBeat() = runComposeUiTest {
        val store = DeckDocumentStore(multiBeatMagicMoveDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 3)
        val s2Track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.slideId == "s2" && it.nodeId == "s2-box" }
        controller.selectTrack(s2Track.trackId)

        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 840.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-animate-add-button", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-group-emphasis", useUnmergedTree = true).performClick()
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("ciacola-add-anim-emphasis-jiggle", useUnmergedTree = true).performClick()
        waitForIdle()

        val s2 = store.document.slides[1]
        assertEquals(2, s2.beats.size)
        val addedEmphasis = s2.nodes.first { it.id == "s2-box" }.builds.filterIsInstance<Build.Emphasis>().single()
        assertEquals(1, addedEmphasis.beat)
    }
}
