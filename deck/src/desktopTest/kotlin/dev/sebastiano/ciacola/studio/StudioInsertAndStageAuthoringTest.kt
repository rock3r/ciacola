package dev.sebastiano.ciacola.studio

import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toAwtImage
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.MouseButton
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.test.v2.runDesktopComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.qa.defaultSpectreCaptureDir
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.InsertElementKind
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.StageSize
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementArrangeOps
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorController
import dev.sebastiano.ciacola.inspector.element.DocumentElementInspectorUi
import dev.sebastiano.ciacola.inspector.element.DocumentStageDirectEditOverlay
import dev.sebastiano.ciacola.inspector.element.StageHostCallbacks
import dev.sebastiano.ciacola.inspector.lint.DocumentDeckLintController
import dev.sebastiano.ciacola.timeline.DocumentTimelineController
import dev.sebastiano.ciacola.timeline.DocumentTimelineMotionInspector
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.ciacola.timeline.rememberDocumentTimelineWindow
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.math.roundToInt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.ui.component.Text

@OptIn(ExperimentalTestApi::class, ExperimentalComposeUiApi::class, InternalComposeUiApi::class)
class StudioInsertAndStageAuthoringTest {

    private fun appBarModel(
        mode: StudioMode = StudioMode.Edit,
        saveState: StudioSaveState = StudioSaveState.Saved,
    ) = StudioAppBarModel(
        breadcrumb = formatStudioBreadcrumb(0, 2, "Hero", 0, 1),
        mode = mode,
        canUndo = true,
        canRedo = false,
        saveState = saveState,
        themeOpen = false,
        issuesOpen = false,
        timelineOpen = true,
        presenterOpen = false,
        errorCount = 0,
        warningCount = 0,
    )

    private fun sampleDeck(): DeckDocument = DeckDocument(
        id = "studio-authoring",
        title = "Studio Authoring",
        stage = StageSize(960, 540),
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Opening",
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "static-title",
                        frame = FrameSpec(100.0, 90.0, 420.0, 72.0),
                        text = TextPayload(value = RichTextValue.Plain("Static Title"), style = "title"),
                    ),
                    NodeSpec(
                        id = "moving-badge",
                        frame = FrameSpec(100.0, 220.0, 180.0, 110.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
                        builds = listOf(Build.Enter(beat = 0, effect = "dissolve", durationMs = 300)),
                    ),
                ),
                transition = TransitionSpec(type = TransitionType.MagicMove, durationMs = 600),
            ),
            SlideSpec(
                id = "s2",
                title = "Next",
                beats = listOf(BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "moving-badge",
                        frame = FrameSpec(560.0, 220.0, 220.0, 120.0),
                        shape = ShapePayload(geometry = ShapeGeometry.Rect, fill = Fill.Solid("accent")),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun appBarInsertMenuDispatchesAllActionsAndRespectsModeAndNarrowOverflow() = runDesktopComposeUiTest(width = 1280, height = 260) {
        val inserted = mutableListOf<InsertElementKind>()
        var insertedSlides = 0
        var mode by mutableStateOf(StudioMode.Edit)
        var saveState by mutableStateOf(StudioSaveState.Saved)

        setContent {
            val actions = remember {
                StudioAppBarActions(
                    onSelectMode = { mode = it },
                    onUndo = {},
                    onRedo = {},
                    onToggleTheme = {},
                    onToggleIssues = {},
                    onToggleTimeline = {},
                    onTogglePresenter = {},
                    onInsertElement = { inserted += it },
                    onInsertSlide = { insertedSlides++ },
                )
            }
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(1280.dp, 260.dp)) {
                    StudioAppBar(
                        model = appBarModel(mode = mode, saveState = saveState),
                        actions = actions,
                        deckSwitcher = { Text("Authoring Deck") },
                    )
                }
            }
        }
        waitForIdle()

        // Edit mode -> Insert enabled and opens Text / Shape / Image / Slide popup menu.
        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).assertIsDisplayed().assertIsEnabled()

        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-app-bar-insert-menu", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-insert-menu-text", useUnmergedTree = true).performClick()
        waitForIdle()

        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-insert-menu-shape", useUnmergedTree = true).performClick()
        waitForIdle()

        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithText("Image…", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-insert-menu-image", useUnmergedTree = true).performClick()
        waitForIdle()

        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).performClick()
        waitForIdle()
        // Slide shows its keymap binding in the menu's shortcut column.
        val slideKey = checkNotNull(StudioKeymap.Default.shortcutText(StudioActions.InsertSlide))
        onNodeWithText(slideKey, useUnmergedTree = true).assertIsDisplayed()
        defaultSpectreCaptureDir()?.let { dir ->
            val menu = onNodeWithTag("ciacola-app-bar-insert-menu", useUnmergedTree = true).captureToImage().toAwtImage()
            javax.imageio.ImageIO.write(menu, "png", java.io.File(dir, "insert-menu.png"))
        }
        onNodeWithTag("ciacola-insert-menu-slide", useUnmergedTree = true).performClick()
        waitForIdle()

        assertEquals(
            listOf(InsertElementKind.Text, InsertElementKind.Shape, InsertElementKind.Image),
            inserted,
        )
        assertEquals(1, insertedSlides)

        // Review / Present / ReadOnly -> Insert disabled.
        runOnIdle { mode = StudioMode.Review }
        waitForIdle()
        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).assertIsNotEnabled()

        runOnIdle { mode = StudioMode.Present }
        waitForIdle()
        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).assertIsNotEnabled()

        runOnIdle {
            mode = StudioMode.Edit
            saveState = StudioSaveState.ReadOnly
        }
        waitForIdle()
        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).assertIsNotEnabled()
    }

    @Test
    fun appBarOmitsInsertAndPreservesSaveStateWhenInsertCallbacksAreNull() = runDesktopComposeUiTest(width = 1100, height = 120) {
        var widthDp by mutableStateOf(1024)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(widthDp.dp, 60.dp)) {
                    StudioAppBar(
                        model = appBarModel(mode = StudioMode.Edit, saveState = StudioSaveState.ReadOnly),
                        actions = StudioAppBarActions(
                            onSelectMode = {},
                            onUndo = {},
                            onRedo = {},
                            onToggleTheme = {},
                            onToggleIssues = {},
                            onToggleTimeline = {},
                            onTogglePresenter = {},
                        ),
                        deckSwitcher = { Text("Authoring Deck") },
                    )
                }
            }
        }
        waitForIdle()

        assertEquals(0, onAllNodesWithTag("ciacola-app-bar-insert", useUnmergedTree = true).fetchSemanticsNodes().size)
        // Text label or icon, depending on room (#205): both describe the state.
        onNodeWithTag("ciacola-app-bar-save-state", useUnmergedTree = true).assertContentDescriptionEquals("Save state: Read-only")
        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("ciacola-overflow-insert", useUnmergedTree = true).fetchSemanticsNodes().size)
        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()

        runOnIdle { widthDp = 1100 }
        waitForIdle()
        assertEquals(0, onAllNodesWithTag("ciacola-app-bar-insert", useUnmergedTree = true).fetchSemanticsNodes().size)
        onNodeWithTag("ciacola-app-bar-save-state", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun narrow880And640AppBarKeepsPresenterAndOverflowUnclippedAndFoldsInsertIntoOverflow() = runComposeUiTest {
        var barWidth by mutableStateOf(880.dp)
        val inserted = mutableListOf<InsertElementKind>()
        var slides = 0

        setContent {
            val actions = remember {
                StudioAppBarActions(
                    onSelectMode = {},
                    onUndo = {},
                    onRedo = {},
                    onToggleTheme = {},
                    onToggleIssues = {},
                    onToggleTimeline = {},
                    onTogglePresenter = {},
                    onInsertElement = { inserted += it },
                    onInsertSlide = { slides++ },
                )
            }
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(barWidth, 260.dp)) {
                    StudioAppBar(
                        model = appBarModel(mode = StudioMode.Edit),
                        actions = actions,
                        deckSwitcher = { Text("Authoring Deck") },
                    )
                }
            }
        }
        waitForIdle()

        // At 880dp: Insert (at least icon-only) + Presenter + Overflow must not clip or overlap.
        val bar880 = onNodeWithTag("ciacola-studio-app-bar").getBoundsInRoot()
        val mode880 = onNodeWithTag("ciacola-app-bar-mode").getBoundsInRoot()
        val insert880 = onNodeWithTag("ciacola-app-bar-insert").getBoundsInRoot()
        val presenter880 = onNodeWithTag("ciacola-app-bar-presenter").getBoundsInRoot()
        val overflow880 = onNodeWithTag("ciacola-app-bar-overflow").getBoundsInRoot()
        assertTrue(insert880.left >= mode880.right, "Insert must not overlap mode at 880dp ($insert880 vs $mode880)")
        assertTrue(presenter880.left >= insert880.right)
        assertTrue(overflow880.left >= presenter880.right)
        assertTrue(overflow880.right <= bar880.right, "Overflow must stay inside 880dp bar ($overflow880 vs $bar880)")

        // At 480dp: Insert + overflowed items fold out of the bar with ZERO unplaced semantic/focus ghosts.
        // (The Issues entry drops its label before any action leaves, so Insert stays on the bar longer.)
        runOnIdle { barWidth = 480.dp }
        waitForIdle()
        val bar580 = onNodeWithTag("ciacola-studio-app-bar").getBoundsInRoot()
        val overflow580 = onNodeWithTag("ciacola-app-bar-overflow").getBoundsInRoot()
        val presenter580 = onNodeWithTag("ciacola-app-bar-presenter").getBoundsInRoot()
        assertTrue(overflow580.right <= bar580.right, "Overflow must not clip at 480dp ($overflow580 vs $bar580)")
        assertTrue(overflow580.left >= presenter580.right)
        assertEquals(0, onAllNodesWithTag("ciacola-app-bar-insert", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("ciacola-app-bar-theme", useUnmergedTree = true).fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("ciacola-app-bar-undo").fetchSemanticsNodes().size)
        assertEquals(0, onAllNodesWithTag("ciacola-app-bar-redo").fetchSemanticsNodes().size)
        onNodeWithTag("ciacola-app-bar-undo", useUnmergedTree = true).assertIsNotDisplayed()
        onNodeWithTag("ciacola-app-bar-redo", useUnmergedTree = true).assertIsNotDisplayed()
        // The save state never leaves the bar. It has a label and an icon form; only the icon keeps a tagged node.
        val saveState480 = onNodeWithTag("ciacola-app-bar-save-state", useUnmergedTree = true).getBoundsInRoot()
        assertTrue(saveState480.left >= bar580.left && saveState480.right <= overflow580.left, "the save state fits at 480dp: $saveState480")
        assertEquals(1, onAllNodesWithTag("ciacola-app-bar-overflow", useUnmergedTree = true).fetchSemanticsNodes().size)

        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-overflow-insert", useUnmergedTree = true).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("ciacola-overflow-insert-shape", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(listOf(InsertElementKind.Shape), inserted)

        onNodeWithTag("ciacola-app-bar-overflow").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-overflow-insert", useUnmergedTree = true).performMouseInput { moveTo(center) }
        mainClock.advanceTimeBy(400)
        waitForIdle()
        onNodeWithTag("ciacola-overflow-insert-slide", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(1, slides)
    }

    @Test
    fun workspaceInsertElementSlideUndoRedoAndAddAnimationShortcutWorkEndToEnd() = runComposeUiTest {
        val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
        lateinit var workspace: StudioWorkspaceController
        lateinit var elementController: DocumentElementInspectorController
        lateinit var timelineController: DocumentTimelineController
        val stageFocus = FocusRequester()

        setContent {
            timelineController = remember { DocumentTimelineController(store = store) }
            val timelineWindow = rememberDocumentTimelineWindow(controller = timelineController, initialDocked = true)
            elementController = remember { DocumentElementInspectorController(store = store) }
            val themeController = remember { DocumentThemeInspectorController(store = store) }
            val lintController = remember { DocumentDeckLintController(store = store) }
            workspace = remember {
                StudioWorkspaceController(
                    store = store,
                    elementController = elementController,
                    themeController = themeController,
                    timelineController = timelineController,
                    lintController = lintController,
                ).apply {
                    this.timelineWindow = timelineWindow
                    isStageFocusedProvider = { true }
                }
            }
            StudioWorkspaceSyncEffects(
                workspace = workspace,
                activeSlideId = "s1",
                activeBeatIndex = 0,
            )
            CiacolaJewelTheme(isDark = true) {
                Row(
                    Modifier
                        .size(960.dp, 680.dp)
                        .studioKeyTestHost(workspace, allowStageAuthoringShortcuts = true),
                ) {
                    Box(Modifier.weight(1f).fillMaxHeight().focusRequester(stageFocus).focusable().testTag("stage-host"))
                    // Mount Animate inspector conditionally on activeTab == Animate, matching StudioInspectorColumn.
                    Box(Modifier.width(340.dp).fillMaxHeight()) {
                        if (workspace.activeTab == StudioInspectorTab.Animate) {
                            DocumentTimelineMotionInspector(controller = timelineController)
                        }
                    }
                }
            }
        }
        waitForIdle()

        // Ensure Edit mode and insert Text + Slide with undo/redo.
        runOnIdle {
            workspace.switchMode(StudioMode.Edit)
            assertNotNull(workspace.insertElement(InsertElementKind.Text))
        }
        waitForIdle()
        assertEquals(3, store.document.slides[0].nodes.size)
        val newNodeId = store.document.slides[0].nodes.last().id
        assertEquals(newNodeId, elementController.selectedNodeId)

        runOnIdle { assertNotNull(workspace.insertSlide()) }
        waitForIdle()
        assertEquals(3, store.document.slides.size)

        runOnIdle {
            workspace.undo()
            workspace.undo()
        }
        waitForIdle()
        assertEquals(2, store.document.slides.size)
        assertEquals(2, store.document.slides[0].nodes.size)

        // Cancelled image picker inserts 0 nodes; real image import validates with zero MISSING_ASSET errors.
        runOnIdle {
            workspace.imageAssetPicker = { null }
            assertNull(workspace.insertElement(InsertElementKind.Image))
        }
        waitForIdle()
        assertEquals(2, store.document.slides[0].nodes.size)

        // With timeline drawer collapsed, context-menu/Arrange duplicate still syncs timelineController snapshot.
        runOnIdle {
            workspace.timelineWindow?.dockedInStoryWindow = false
            elementController.selectNode("moving-badge")
            assertTrue(DocumentElementArrangeOps.duplicateSelectedNodes(elementController))
        }
        waitForIdle()
        val dupId = store.document.slides[0].nodes.last { it.id != "moving-badge" }.id
        assertTrue(
            timelineController.snapshot.trackRefsByTrackId.values.any {
                (it as? DocumentTimelineTrackRef.SlideBuildTrack)?.nodeId == dupId
            },
            "Timeline snapshot must refresh on store revision even when drawer is collapsed",
        )
        runOnIdle { workspace.undo() }
        waitForIdle()

        // Ctrl/Cmd+Shift+A from Design tab switches to Animate tab AND opens Add Animation menu.
        runOnIdle {
            workspace.selectTabInStudio(StudioInspectorTab.Design)
            elementController.selectNode("static-title")
            timelineController.selectTracksForNode("s1", "static-title")
        }
        waitForIdle()
        onNodeWithTag("stage-host").requestFocus()
        waitForIdle()

        val isMac = System.getProperty("os.name").orEmpty().lowercase().contains("mac")
        onRoot().performKeyPress(
            KeyEvent(
                key = Key.A,
                type = KeyEventType.KeyDown,
                isCtrlPressed = !isMac,
                isMetaPressed = isMac,
                isShiftPressed = true,
            ),
        )
        waitForIdle()
        assertEquals(StudioInspectorTab.Animate, workspace.activeTab)
        onNodeWithTag("ciacola-animate-add-menu", useUnmergedTree = true).assertIsDisplayed()

        // Dismiss menu, return to Design tab, and verify context-menu path openAddAnimationForNode also opens it.
        onNodeWithTag("ciacola-animate-add-menu", useUnmergedTree = true)
            .performKeyPress(KeyEvent(key = Key.Escape, type = KeyEventType.KeyDown))
        waitForIdle()
        runOnIdle {
            workspace.selectTabInStudio(StudioInspectorTab.Design)
            workspace.openAddAnimationForNode("static-title")
        }
        waitForIdle()
        assertEquals(StudioInspectorTab.Animate, workspace.activeTab)
        onNodeWithTag("ciacola-animate-add-menu", useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun imageAssetImportCopiesExternalImageAndPassesValidationWithRealAssetExists() {
        val tempRoot = Files.createTempDirectory("ciacola-img-import-test")
        try {
            val externalDir = Files.createDirectories(tempRoot.resolve("external"))
            val sourcePng = externalDir.resolve("sample-hero.png")
            val img = BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB)
            ImageIO.write(img, "png", sourcePng.toFile())

            val deckDir = Files.createDirectories(tempRoot.resolve("deck"))
            val assetsDir = deckDir.resolve("test-deck.assets")
            val relSrc = importImageAssetForDeck(
                sourceFile = sourcePng,
                deckId = "test-deck",
                deckDir = deckDir,
                assetsDir = assetsDir,
            )
            assertEquals("sample-hero.png", relSrc)
            assertTrue(Files.isRegularFile(assetsDir.resolve("sample-hero.png")))

            val (updatedDoc, _) = dev.sebastiano.ciacola.document.DeckStructureEdits.insertNode(
                document = sampleDeck().copy(id = "test-deck"),
                slideId = "s1",
                kind = InsertElementKind.Image,
                imageSrc = relSrc,
            )
            val assetExists: (String) -> Boolean = { src ->
                val clean = src.trim().removePrefix("/")
                Files.isRegularFile(assetsDir.resolve(clean).normalize()) ||
                    Files.isRegularFile(deckDir.resolve("test-deck.assets").resolve(clean).normalize())
            }
            assertTrue(assetExists(relSrc!!))
            val errors = DeckDocumentCodec.validate(updatedDoc, assetExists = assetExists)
                .filter { it.severity == IssueSeverity.LintError || it.severity == IssueSeverity.LoadError }
            assertTrue(errors.isEmpty(), "Imported image must validate cleanly: $errors")

            // Non-image files are rejected without copying.
            val txtFile = externalDir.resolve("notes.txt")
            Files.writeString(txtFile, "not an image")
            var errMsg: String? = null
            assertNull(
                importImageAssetForDeck(
                    sourceFile = txtFile,
                    deckId = "test-deck",
                    deckDir = deckDir,
                    assetsDir = assetsDir,
                    onError = { errMsg = it },
                ),
            )
            assertNotNull(errMsg)
            assertFalse(Files.exists(assetsDir.resolve("notes.txt")))

            // Sibling deck's `<other>.assets/` file is copied into THIS deck's assets root (never referenced via `other.assets/...`).
            val otherAssets = Files.createDirectories(deckDir.resolve("other.assets"))
            val siblingPng = otherAssets.resolve("sibling.png")
            ImageIO.write(img, "png", siblingPng.toFile())
            val siblingRel = importImageAssetForDeck(
                sourceFile = siblingPng,
                deckId = "test-deck",
                deckDir = deckDir,
                assetsDir = assetsDir,
            )
            assertEquals("sibling.png", siblingRel)
            assertTrue(Files.isRegularFile(assetsDir.resolve("sibling.png")))

            // Read-only assets dir failure catches IOException cleanly and invokes onError without throwing.
            val newPng = externalDir.resolve("blocked.png")
            ImageIO.write(img, "png", newPng.toFile())
            var ioErrorMsg: String? = null
            assertTrue(assetsDir.toFile().setWritable(false))
            try {
                val blockedRes = importImageAssetForDeck(
                    sourceFile = newPng,
                    deckId = "test-deck",
                    deckDir = deckDir,
                    assetsDir = assetsDir,
                    onError = { ioErrorMsg = it },
                )
                assertNull(blockedRes)
                assertNotNull(ioErrorMsg)
            } finally {
                assetsDir.toFile().setWritable(true)
            }
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun asyncImageImportSurfacesValidationErrorsInStudioBannerWithoutThrowing() = runComposeUiTest {
        val tempRoot = Files.createTempDirectory("ciacola-studio-img-io")
        var assetsDir: java.nio.file.Path? = null
        try {
            val externalDir = Files.createDirectories(tempRoot.resolve("external"))
            val txtFile = externalDir.resolve("notes.txt").also { Files.writeString(it, "bad") }
            val validPng = externalDir.resolve("hero.png")
            ImageIO.write(BufferedImage(8, 8, BufferedImage.TYPE_INT_ARGB), "png", validPng.toFile())

            val deckDir = Files.createDirectories(tempRoot.resolve("deck"))
            assetsDir = Files.createDirectories(deckDir.resolve("authoring-deck.assets"))

            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val timelineController = DocumentTimelineController(store)
            val elementController = DocumentElementInspectorController(store)
            val themeController = DocumentThemeInspectorController(store)
            val lintController = DocumentDeckLintController(store, deckDir = deckDir, assetsDir = assetsDir)
            val workspace = StudioWorkspaceController(
                store = store,
                timelineController = timelineController,
                elementController = elementController,
                themeController = themeController,
                lintController = lintController,
            )
            var nextPath: java.nio.file.Path? = txtFile
            workspace.imageFileChooser = { nextPath }

            setContent {
                CiacolaJewelTheme(isDark = true) {
                    StudioWorkspaceSyncEffects(
                        workspace = workspace,
                        activeSlideId = "s1",
                        activeBeatIndex = 0,
                        activeSceneIndex = 0,
                    )
                    StudioShellBoxForImportTest(workspace = workspace)
                }
            }
            waitForIdle()

            // 1. Invalid extension surfaces error cleanly in banner and inserts 0 nodes.
            runOnIdle { workspace.insertElement(InsertElementKind.Image) }
            waitUntil(timeoutMillis = 3_000) { workspace.imageImportError != null }
            onNodeWithTag("ciacola-image-import-error-banner", useUnmergedTree = true).assertIsDisplayed()
            assertEquals(2, store.document.slides[0].nodes.size)
            onNodeWithTag("ciacola-image-import-error-dismiss", useUnmergedTree = true).performClick()
            waitForIdle()
            assertNull(workspace.imageImportError)

            // 2. Valid PNG runs off UI thread on Dispatchers.IO and inserts image cleanly.
            nextPath = validPng
            runOnIdle { workspace.insertElement(InsertElementKind.Image) }
            waitUntil(timeoutMillis = 3_000) { store.document.slides[0].nodes.size == 3 }
            assertEquals("hero.png", store.document.slides[0].nodes.last().image?.src)
            assertTrue(Files.isRegularFile(assetsDir!!.resolve("hero.png")))
        } finally {
            assetsDir?.toFile()?.setWritable(true)
            tempRoot.toFile().deleteRecursively()
        }
    }

    @androidx.compose.runtime.Composable
    private fun StudioShellBoxForImportTest(workspace: StudioWorkspaceController) {
        StudioShellDecoratorForTest(workspace = workspace)
    }

    @androidx.compose.runtime.Composable
    private fun StudioShellDecoratorForTest(workspace: StudioWorkspaceController) {
        Box(Modifier.size(800.dp, 240.dp)) {
            StudioShell(
                workspace = workspace,
                appBar = {},
                themeSheet = {},
                content = {},
            )
        }
    }

    @Test
    fun captureVisualEvidenceScreenshotsWhenPropertyConfigured() {
        val outDirPath = System.getenv("CIACOLA_ANIMATE_STAGE_SCREENSHOTS_DIR")?.trim()?.takeIf { it.isNotEmpty() }
            ?: System.getProperty("ciacola.animateStageScreenshotsDir")?.trim().orEmpty()
        if (outDirPath.isEmpty()) return
        val outDir = File(outDirPath).apply { mkdirs() }

        for (isDark in listOf(true, false)) {
            val themeLabel = if (isDark) "dark" else "light"
            captureAnimateEmptyAndMenu(outDir, isDark, themeLabel)
            captureMagicMoveStaticElement(outDir, isDark, themeLabel)
            capturePopulatedBuildsListStates(outDir, isDark, themeLabel)
            captureAppBarInsertMenu(outDir, widthDp = 1280, isDark = isDark, fileName = "appbar-insert-menu-1280-$themeLabel.png")
            captureAppBarInsertMenu(outDir, widthDp = 880, isDark = isDark, fileName = "appbar-insert-menu-880-$themeLabel.png")
            captureStageContextMenu(outDir, isDark, themeLabel)
            captureLayersContextMenu(outDir, isDark, themeLabel)
            captureImageImportErrorBar(outDir, isDark, themeLabel)
        }
    }

    private fun populatedBuildsDeck(): DeckDocument = DeckDocument(
        id = "populated-builds-list",
        title = "Populated Builds",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "s1",
                title = "Builds",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "hero-title",
                        frame = FrameSpec(100.0, 120.0, 520.0, 90.0),
                        text = TextPayload(value = RichTextValue.Plain("Animated Title"), style = "title"),
                        builds = listOf(
                            Build.Enter(beat = 0, effect = "dissolve", durationMs = 350),
                            Build.Emphasis(beat = 1, effect = "jiggle", durationMs = 450),
                            Build.Exit(beat = 2, effect = "dissolve", durationMs = 300),
                        ),
                    ),
                ),
            ),
        ),
    )

    @Test
    fun populatedBuildsListShowsPerceptibleHoverAndPressedStatesInLightAndDark() {
        for (isDark in listOf(true, false)) {
            verifyPopulatedBuildsListHoverAndPressedPixels(isDark = isDark)
        }
    }

    private fun verifyPopulatedBuildsListHoverAndPressedPixels(isDark: Boolean) = runComposeUiTest {
        val store = DeckDocumentStore(populatedBuildsDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
        val firstTrack = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "hero-title" && it.buildIndex == 0 }
        controller.selectTrack(firstTrack.trackId)

        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(380.dp, 640.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()

        val rowNode = onNodeWithTag("ciacola-animate-build-row-2", useUnmergedTree = true)
        val rowBounds = rowNode.getBoundsInRoot()
        val rowSampleX = ((rowBounds.right.value - 44f) * density.density).roundToInt()
        val rowSampleY = ((rowBounds.top.value + rowBounds.bottom.value) * 0.5f * density.density).roundToInt()

        fun samplePixelRgb(img: BufferedImage, x: Int, y: Int): Triple<Int, Int, Int> {
            val clampedX = x.coerceIn(0, img.width - 1)
            val clampedY = y.coerceIn(0, img.height - 1)
            val argb = img.getRGB(clampedX, clampedY)
            return Triple((argb shr 16) and 0xFF, (argb shr 8) and 0xFF, argb and 0xFF)
        }

        fun maxChannelDelta(a: Triple<Int, Int, Int>, b: Triple<Int, Int, Int>): Int =
            maxOf(kotlin.math.abs(a.first - b.first), kotlin.math.abs(a.second - b.second), kotlin.math.abs(a.third - b.third))

        val defaultImg = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        val restRgb = samplePixelRgb(defaultImg, rowSampleX, rowSampleY)

        // Hover on unselected row 2 must differ perceptibly from rest/panel background in both StageDark and KeynoteLight.
        rowNode.performMouseInput { moveTo(center) }
        waitForIdle()
        val hoverImg = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        val hoverRgb = samplePixelRgb(hoverImg, rowSampleX, rowSampleY)
        assertTrue(
            maxChannelDelta(hoverRgb, restRgb) >= 10,
            "Expected perceptible hover fill (isDark=$isDark): hover=$hoverRgb vs rest=$restRgb",
        )

        // Pressing unselected row 2 must step further than hover.
        rowNode.performMouseInput { press() }
        waitForIdle()
        val pressImg = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        val pressRgb = samplePixelRgb(pressImg, rowSampleX, rowSampleY)
        assertTrue(
            maxChannelDelta(pressRgb, hoverRgb) >= 6,
            "Expected perceptible pressed fill beyond hover (isDark=$isDark): press=$pressRgb vs hover=$hoverRgb",
        )
        val selBounds = onNodeWithTag("ciacola-animate-build-row-0", useUnmergedTree = true).getBoundsInRoot()
        val selSampleX = ((selBounds.right.value - 44f) * density.density).roundToInt()
        val selSampleY = ((selBounds.top.value + selBounds.bottom.value) * 0.5f * density.density).roundToInt()
        val selectedRgb = samplePixelRgb(defaultImg, selSampleX, selSampleY)
        println(
            "BUILD_ROW_RGB isDark=$isDark rest=$restRgb hover=$hoverRgb press=$pressRgb selected=$selectedRgb " +
                "hoverDelta=${maxChannelDelta(hoverRgb, restRgb)} pressDelta=${maxChannelDelta(pressRgb, hoverRgb)}",
        )
        rowNode.performMouseInput { release() }
        waitForIdle()
    }

    private fun capturePopulatedBuildsListStates(outDir: File, isDark: Boolean, themeLabel: String) = runDesktopComposeUiTest(width = 380, height = 640) {
        val store = DeckDocumentStore(populatedBuildsDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
        val firstTrack = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.nodeId == "hero-title" && it.buildIndex == 0 }
        controller.selectTrack(firstTrack.trackId)

        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(380.dp, 640.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-animate-build-row-0", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-animate-build-row-1", useUnmergedTree = true).assertIsDisplayed()
        val defaultFile = File(outDir, "animate-builds-list-default-selected-$themeLabel.png")
        captureWithPopupsToPng(defaultFile)

        val row2 = onNodeWithTag("ciacola-animate-build-row-2", useUnmergedTree = true)
        val rowBounds = row2.getBoundsInRoot()
        row2.performMouseInput { moveTo(center) }
        waitForIdle()
        val hoverFile = File(outDir, "animate-builds-list-hover-$themeLabel.png")
        captureWithPopupsToPng(hoverFile)
        val restImg = ImageIO.read(defaultFile)
        val hoverImg = ImageIO.read(hoverFile)
        val sx = ((rowBounds.right.value - 44f) * density.density).roundToInt().coerceIn(0, hoverImg.width - 1)
        val rowY = ((rowBounds.top.value + rowBounds.bottom.value) * 0.5f * density.density).roundToInt().coerceIn(0, hoverImg.height - 1)
        val rowPx = hoverImg.getRGB(sx, rowY)
        val restPx = restImg.getRGB(sx, rowY)
        val delta = maxOf(
            kotlin.math.abs(((rowPx shr 16) and 0xFF) - ((restPx shr 16) and 0xFF)),
            kotlin.math.abs(((rowPx shr 8) and 0xFF) - ((restPx shr 8) and 0xFF)),
            kotlin.math.abs((rowPx and 0xFF) - (restPx and 0xFF)),
        )
        assertTrue(delta >= 10, "Hovered row in $themeLabel screenshot must visibly differ from rest background (delta=$delta)")

        row2.performMouseInput { press() }
        waitForIdle()
        captureWithPopupsToPng(File(outDir, "animate-builds-list-pressed-$themeLabel.png"))
        row2.performMouseInput {
            release()
            moveTo(Offset(-10f, -10f))
        }
        waitForIdle()

        onNodeWithTag("ciacola-animate-build-row-1", useUnmergedTree = true)
            .requestFocus()
            .assertIsFocused()
        waitForIdle()
        captureWithPopupsToPng(File(outDir, "animate-builds-list-focused-$themeLabel.png"))

        // Re-select row 0 (clicking row 2 during press/release moved selection to row 2) so row 0 is both focused and selected.
        runOnIdle { controller.selectTrack(firstTrack.trackId) }
        waitForIdle()
        onNodeWithTag("ciacola-animate-build-row-0", useUnmergedTree = true)
            .requestFocus()
            .assertIsFocused()
        waitForIdle()
        captureWithPopupsToPng(File(outDir, "animate-builds-list-focused-selected-$themeLabel.png"))

        onNodeWithTag("ciacola-animate-build-row-menu-1", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-animate-build-row-popup-1", useUnmergedTree = true).assertIsDisplayed()
        captureWithPopupsToPng(File(outDir, "animate-builds-row-menu-$themeLabel.png"))
    }

    private fun captureAnimateEmptyAndMenu(outDir: File, isDark: Boolean, themeLabel: String) = runDesktopComposeUiTest(width = 380, height = 640) {
        val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
        controller.selectTracksForNode("s1", "static-title")

        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(380.dp, 640.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-animate-add-empty-button", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-animate-add-menu", useUnmergedTree = true).assertIsDisplayed()
        captureWithPopupsToPng(File(outDir, "animate-empty-and-add-menu-$themeLabel.png"))
    }

    private fun captureMagicMoveStaticElement(outDir: File, isDark: Boolean, themeLabel: String) = runDesktopComposeUiTest(width = 380, height = 560) {
        val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store)
        controller.updatePresentedLocation("s1", sceneIndex = 0, beatIndex = 0)
        controller.selectTracksForNode("s1", "static-title")

        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(380.dp, 560.dp)) {
                    DocumentTimelineMotionInspector(controller = controller)
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-animate-transition-link", useUnmergedTree = true).assertIsDisplayed()
        captureWithPopupsToPng(File(outDir, "animate-magic-move-static-$themeLabel.png"))
    }

    private fun captureAppBarInsertMenu(
        outDir: File,
        widthDp: Int,
        isDark: Boolean,
        fileName: String,
    ) = runDesktopComposeUiTest(width = widthDp, height = 260) {
        setContent {
            val actions = remember {
                StudioAppBarActions(
                    onSelectMode = {},
                    onUndo = {},
                    onRedo = {},
                    onToggleTheme = {},
                    onToggleIssues = {},
                    onToggleTimeline = {},
                    onTogglePresenter = {},
                    onInsertElement = {},
                    onInsertSlide = {},
                )
            }
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(widthDp.dp, 260.dp).background(if (isDark) Color(0xFF1E1F22) else Color(0xFFF7F8FA))) {
                    StudioAppBar(
                        model = appBarModel(mode = StudioMode.Edit),
                        actions = actions,
                        deckSwitcher = { Text("Authoring Deck") },
                    )
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-app-bar-insert", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-app-bar-insert-menu", useUnmergedTree = true).assertIsDisplayed()
        captureWithPopupsToPng(File(outDir, fileName))
    }

    private fun captureStageContextMenu(outDir: File, isDark: Boolean, themeLabel: String) = runDesktopComposeUiTest(width = 720, height = 460) {
        val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        DocumentElementArrangeOps.registerHostCallbacks(
            controller,
            StageHostCallbacks(
                isStageFocused = { true },
                onAddAnimation = {},
                onInsertSlide = {},
            ),
        )
        try {
            setContent {
                CiacolaJewelTheme(isDark = isDark) {
                    Box(Modifier.size(720.dp, 460.dp).background(if (isDark) Color(0xFF1E1F22) else Color(0xFFF7F8FA))) {
                        DocumentStageDirectEditOverlay(
                            controller = controller,
                            stageScale = density.density,
                        ) {
                            Box(Modifier.fillMaxSize().padding(16.dp)) {
                                Text("Slide 1 · Opening Stage")
                            }
                        }
                    }
                }
            }
            waitForIdle()
            val px = density.density
            onNodeWithTag("ciacola-doc-stage-direct-edit").performMouseInput {
                moveTo(Offset(180f * px, 120f * px))
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            onNodeWithText("Add Animation…", useUnmergedTree = true).assertIsDisplayed()
            captureWithPopupsToPng(File(outDir, "stage-context-menu-$themeLabel.png"))
        } finally {
            DocumentElementArrangeOps.unregisterHostCallbacks(controller)
        }
    }

    private fun captureLayersContextMenu(outDir: File, isDark: Boolean, themeLabel: String) = runDesktopComposeUiTest(width = 360, height = 540) {
        val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentElementInspectorController(store)
        controller.selectLocation("s1", 0)
        DocumentElementArrangeOps.registerHostCallbacks(
            controller,
            StageHostCallbacks(
                onAddAnimation = {},
                onInsertSlide = {},
            ),
        )
        try {
            setContent {
                CiacolaJewelTheme(isDark = isDark) {
                    Box(Modifier.size(360.dp, 540.dp)) {
                        DocumentElementInspectorUi(controller = controller, onCopyText = { true })
                    }
                }
            }
            waitForIdle()
            onNodeWithTag("ciacola-doc-node-item-static-title", useUnmergedTree = true).performMouseInput {
                moveTo(center)
                press(MouseButton.Secondary)
                release(MouseButton.Secondary)
            }
            waitForIdle()
            onNodeWithText("Add Animation…", useUnmergedTree = true).assertIsDisplayed()
            captureWithPopupsToPng(File(outDir, "layers-context-menu-$themeLabel.png"))
        } finally {
            DocumentElementArrangeOps.unregisterHostCallbacks(controller)
        }
    }

    private fun captureImageImportErrorBar(outDir: File, isDark: Boolean, themeLabel: String) = runDesktopComposeUiTest(width = 880, height = 220) {
        val tempRoot = Files.createTempDirectory("ciacola-img-banner-shot")
        try {
            val externalDir = Files.createDirectories(tempRoot.resolve("external"))
            val txtFile = externalDir.resolve("slides-notes.txt").also { Files.writeString(it, "not an image") }
            val deckDir = Files.createDirectories(tempRoot.resolve("deck"))
            val assetsDir = Files.createDirectories(deckDir.resolve("studio-authoring.assets"))

            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val timelineController = DocumentTimelineController(store)
            val elementController = DocumentElementInspectorController(store)
            val themeController = DocumentThemeInspectorController(store)
            val lintController = DocumentDeckLintController(store, deckDir = deckDir, assetsDir = assetsDir)
            val workspace = StudioWorkspaceController(
                store = store,
                timelineController = timelineController,
                elementController = elementController,
                themeController = themeController,
                lintController = lintController,
            )
            workspace.imageFileChooser = { txtFile }

            setContent {
                CiacolaJewelTheme(isDark = isDark) {
                    StudioWorkspaceSyncEffects(
                        workspace = workspace,
                        activeSlideId = "s1",
                        activeBeatIndex = 0,
                        activeSceneIndex = 0,
                    )
                    Box(Modifier.size(880.dp, 220.dp)) {
                        StudioShell(
                            workspace = workspace,
                            appBar = {
                                StudioAppBar(
                                    model = appBarModel(mode = StudioMode.Edit),
                                    actions = StudioAppBarActions(
                                        onSelectMode = {},
                                        onUndo = {},
                                        onRedo = {},
                                        onToggleTheme = {},
                                        onToggleIssues = {},
                                        onToggleTimeline = {},
                                        onTogglePresenter = {},
                                        onInsertElement = {},
                                        onInsertSlide = {},
                                    ),
                                    deckSwitcher = { Text("Authoring Deck") },
                                )
                            },
                            themeSheet = {},
                            content = {
                                Box(Modifier.fillMaxSize().padding(16.dp)) {
                                    Text("Slide 1 · Opening Stage")
                                }
                            },
                        )
                    }
                }
            }
            waitForIdle()
            runOnIdle { workspace.insertElement(InsertElementKind.Image) }
            waitUntil(timeoutMillis = 3_000) { workspace.imageImportError != null }
            onNodeWithTag("ciacola-image-import-error-banner", useUnmergedTree = true).assertIsDisplayed()
            onNodeWithTag("ciacola-image-import-error-dismiss", useUnmergedTree = true).assertIsDisplayed()
            captureWithPopupsToPng(File(outDir, "image-import-error-bar-$themeLabel.png"))
        } finally {
            tempRoot.toFile().deleteRecursively()
        }
    }

    @Test
    fun asyncImageImportInsertsIntoOriginatingSlideWhenActiveSlideChangesMidImport() {
        val tempRoot = Files.createTempDirectory("ciacola-img-slide-pin-")
        val testDispatcher = kotlinx.coroutines.test.StandardTestDispatcher()
        val ioJob = kotlinx.coroutines.SupervisorJob()
        val ioScope = kotlinx.coroutines.CoroutineScope(ioJob + testDispatcher)
        try {
            val externalDir = Files.createDirectories(tempRoot.resolve("external"))
            val pngFile = externalDir.resolve("diagram.png")
            val img = BufferedImage(16, 16, BufferedImage.TYPE_INT_ARGB)
            ImageIO.write(img, "png", pngFile.toFile())
            val deckDir = Files.createDirectories(tempRoot.resolve("deck"))
            val assetsDir = Files.createDirectories(deckDir.resolve("studio-authoring.assets"))

            val store = DeckDocumentStore(sampleDeck(), initialLoad = DeckLoadState.Loaded)
            val timelineController = DocumentTimelineController(store)
            val elementController = DocumentElementInspectorController(store)
            val themeController = DocumentThemeInspectorController(store)
            val lintController = DocumentDeckLintController(store, deckDir = deckDir, assetsDir = assetsDir)
            elementController.selectLocation("s1", 0)
            val workspace = StudioWorkspaceController(
                store = store,
                timelineController = timelineController,
                elementController = elementController,
                themeController = themeController,
                lintController = lintController,
            )
            workspace.ioScope = ioScope
            workspace.imageFileChooser = { pngFile }

            val initialS1Count = store.document.slides[0].nodes.size
            val initialS2Count = store.document.slides[1].nodes.size

            // Trigger async image import while on s1 (coroutine queued on paused testDispatcher).
            assertNull(workspace.insertElement(InsertElementKind.Image))

            // User switches to s2 before the background copy resumes.
            elementController.selectLocation("s2", 0)
            assertEquals("s2", elementController.activeSlide()?.id)
            assertNull(elementController.selectedNodeId)

            // Let the queued coroutine dispatch onto Dispatchers.IO and resume back onto testDispatcher.
            val deadlineNanos = System.nanoTime() + 5_000_000_000L
            while (store.document.slides[0].nodes.size == initialS1Count && System.nanoTime() < deadlineNanos) {
                testDispatcher.scheduler.runCurrent()
                Thread.sleep(10)
            }

            assertEquals(
                initialS1Count + 1,
                store.document.slides[0].nodes.size,
                "Async image import must insert onto the originating slide s1",
            )
            assertEquals(
                initialS2Count,
                store.document.slides[1].nodes.size,
                "Active slide s2 must not receive an image requested from s1",
            )
            assertNotNull(store.document.slides[0].nodes.last().image)
            assertNull(
                elementController.selectedNodeId,
                "Inserting onto non-active slide s1 must not select s1's node while viewing s2",
            )
        } finally {
            ioJob.cancel()
            tempRoot.toFile().deleteRecursively()
        }
    }

    private fun ComposeUiTest.captureWithPopupsToPng(target: File) {
        val roots = onAllNodes(isRoot()).fetchSemanticsNodes()
        val base = onAllNodes(isRoot())[0].captureToImage().toAwtImage()
        val combined = BufferedImage(base.width, base.height, BufferedImage.TYPE_INT_ARGB)
        val g = combined.createGraphics()
        try {
            g.drawImage(base, 0, 0, null)
            for (index in 1 until roots.size) {
                val popupRoot = onAllNodes(isRoot())[index]
                val popupImg = runCatching { popupRoot.captureToImage().toAwtImage() }.getOrNull() ?: continue
                g.drawImage(popupImg, 0, 0, null)
            }
        } finally {
            g.dispose()
        }
        assertNotNull(target.parentFile).mkdirs()
        ImageIO.write(combined, "png", target)
    }
}
