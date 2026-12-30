package dev.sebastiano.ciacola.presenter

import dev.sebastiano.ciacola.studio.PrimaryModifierKey
import dev.sebastiano.ciacola.studio.shortcutTestHost
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performKeyPress
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.rememberOverviewVisibility
import dev.bnorm.storyboard.easel.rememberAnimatic
import dev.sebastiano.ciacola.buildFoundationTestStoryboard
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.decorateInTheme
import java.awt.Rectangle
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class PresenterWindowAndStageAidsTest {

    private fun androidx.compose.ui.test.ComposeUiTest.awaitTransition(
        animatic: Animatic,
        from: Storyboard.Index? = null,
    ) {
        waitUntil(timeoutMillis = 5_000) {
            mainClock.advanceTimeByFrame()
            val settled = animatic.currentIndex == animatic.targetIndex &&
                animatic.activeFromStateIndex == animatic.activeToStateIndex
            settled && (from == null || animatic.currentIndex != from)
        }
        waitForIdle()
    }

    @Test
    fun presenterWindowSurvivesThemeAndStoryboardRebuildsAndNeverStealsStoryHooks() = runComposeUiTest {
        var preset by mutableStateOf(DeckThemePreset.StageDark)
        var showPresenter by mutableStateOf(true)
        lateinit var presenterWindow: PresenterWindow
        lateinit var animatic: Animatic

        setContent {
            val deck = remember(preset) {
                buildFoundationTestStoryboard(
                    themeName = if (preset == DeckThemePreset.KeynoteLight) "light" else "dark",
                )
            }
            animatic = rememberAnimatic(storyboard = { deck })
            presenterWindow = rememberPresenterWindow(
                animatic = animatic,
                currentPresetProvider = { preset },
            )
            Box(Modifier.size(1200.dp, 720.dp).shortcutTestHost()) {
                // Mount Story Easel alongside PresenterDashboard (using SceneMode.Preview).
                Easel(animatic)
                if (showPresenter && presenterWindow.visible) {
                    presenterWindow.Content()
                }
            }
        }

        fun readAnimaticField(name: String): Any? =
            Animatic::class.java.getDeclaredField(name).apply { isAccessible = true }.get(animatic)

        waitForIdle()
        val initialWindow = presenterWindow
        val storyClock = readAnimaticField("renderFrameClock")
        val storyCapture = readAnimaticField("freezeCapture")
        assertNotNull(storyClock, "Story Easel must register renderFrameClock")
        assertNotNull(storyCapture, "Story Easel must register freezeCapture")

        runOnIdle {
            initialWindow.visible = true
            initialWindow.controller.increaseNotesFontSize()
        }
        waitForIdle()

        assertSame(storyClock, readAnimaticField("renderFrameClock"), "Presenter preview must not steal Story renderFrameClock")
        assertSame(storyCapture, readAnimaticField("freezeCapture"), "Presenter preview must not steal Story freezeCapture")

        // Switch theme preset (rebuilds Storyboard + Animatic).
        runOnIdle { preset = DeckThemePreset.KeynoteLight }
        waitForIdle()

        assertSame(initialWindow, presenterWindow, "PresenterWindow instance must survive Storyboard rebuild")
        assertTrue(presenterWindow.visible, "PresenterWindow must remain open across Storyboard rebuild")
        assertEquals(22f, presenterWindow.controller.notesFontSizeSp, "Presenter font size must survive rebuild")

        // Hide PresenterDashboard and ensure Story hooks were never cleared on dispose!
        runOnIdle { showPresenter = false }
        waitForIdle()
        assertNotNull(readAnimaticField("renderFrameClock"), "Disposing Presenter preview must not clear Story renderFrameClock")
        assertNotNull(readAnimaticField("freezeCapture"), "Disposing Presenter preview must not clear Story freezeCapture")
    }

    @Test
    fun presenterDashboardRendersMinimumSizeReadinessBannerDisplayRoutingAndNavigation() = runComposeUiTest {
        var studioOpen by mutableStateOf(true)
        var inspectOpen by mutableStateOf(true)
        val fakeScreens = listOf(
            DisplayScreenInfo("d1", "Display 1 (1920×1080 · Primary)", Rectangle(0, 0, 1920, 1080), true),
            DisplayScreenInfo("d2", "Display 2 (2560×1440)", Rectangle(1920, 0, 2560, 1440), false),
        )
        var presentedScreenId: String? = null
        var swapped = false
        val router = object : DisplayRoutingAdapter {
            override fun screens(): List<DisplayScreenInfo> = fakeScreens
            override fun presentStoryOn(screen: DisplayScreenInfo): Boolean {
                presentedScreenId = screen.id
                return true
            }

            override fun swapAudienceAndPresenter(): Boolean {
                swapped = true
                return true
            }
        }

        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        lateinit var controller: PresenterController

        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            controller = remember(animatic) {
                PresenterController(
                    initialAnimatic = animatic,
                    isStudioOpenProvider = { studioOpen },
                    isInspectOpenProvider = { inspectOpen },
                    onEnterCleanShowModeAction = {
                        studioOpen = false
                        inspectOpen = false
                    },
                    displayRouter = router,
                    wallClockProvider = { "14:30" },
                )
            }
            // Exercise responsive layout right at minimumSize (760x500).
            Box(Modifier.size(760.dp, 500.dp)) {
                CiacolaJewelTheme(isDark = false) {
                    PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                }
            }
        }

        waitForIdle()
        onNodeWithTag("ciacola-presenter-slide-beat").assertTextContains("Slide 1 of 5 · Build Step 1 of 3")
        onNodeWithTag("ciacola-presenter-scene-title").assertTextContains("Beats", substring = true)
        onNodeWithTag("ciacola-presenter-stage-status").assertTextContains("Ready")
        // The visible label is the only name a screen reader gets; a description too would read "Ready" twice.
        onNodeWithTag("ciacola-presenter-stage-status")
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription))
        onNodeWithTag("ciacola-presenter-wall-clock").assertTextContains("14:30")
        onNodeWithTag("ciacola-presenter-target-duration").assertTextContains("35:00")
        onNodeWithTag("ciacola-presenter-pace-pill").assertTextContains("On pace", substring = true)
        onNodeWithTag("ciacola-presenter-current-preview").assertIsDisplayed()
        onNodeWithTag("ciacola-presenter-next-preview").assertIsDisplayed()
        // Keys live in the tooltips, which read them from the keymap; the button names carry none.
        onNodeWithTag("ciacola-presenter-jump-button")
            .assertContentDescriptionEquals("Jump to slide by number or title")
        onNodeWithTag("ciacola-presenter-blackout-button")
            .assertContentDescriptionEquals("Blackout audience stage")
        onNodeWithTag("ciacola-presenter-whiteout-button")
            .assertContentDescriptionEquals("Whiteout audience stage")
        // One caption per preview: no separate "NEXT BUILD" badge beside "Next Build Step (2 of 3)".
        onNodeWithTag("ciacola-presenter-next-header", useUnmergedTree = true).assertTextEquals("Next Build Step (2 of 3)")
        onNodeWithText("NEXT BUILD", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-presenter-notes-content").assertIsDisplayed()

        // The stage draws no curtain while tools are open, so these cannot be set then.
        for (tag in listOf("ciacola-presenter-blackout-button", "ciacola-presenter-whiteout-button")) {
            onNodeWithTag(tag).assertIsNotEnabled().performClick()
            waitForIdle()
            assertEquals(StageCurtain.None, controller.curtain, "$tag does nothing while tools are open")
        }

        // The readiness banner is a stock Jewel warning banner with a Close Tools link (#214). The link
        // closes Studio and Inspect, and the banner goes away.
        onNodeWithTag("ciacola-presenter-readiness-banner").assertIsDisplayed()
        onNodeWithText("Close Tools", useUnmergedTree = true).assertIsDisplayed().performClick()
        waitForIdle()
        assertFalse(studioOpen, "Enter Clean Show Mode must close Studio")
        assertFalse(inspectOpen, "Enter Clean Show Mode must disable Inspect")
        onNodeWithTag("ciacola-presenter-readiness-banner").assertDoesNotExist()
        for (expected in listOf(StageCurtain.Blackout, StageCurtain.None)) {
            onNodeWithTag("ciacola-presenter-blackout-button").performClick()
            waitForIdle()
            assertEquals(expected, controller.curtain, "Blackout works again on the clean stage")
        }

        // Font size shortcuts & buttons.
        onNodeWithTag("ciacola-presenter-notes-font-inc").performClick()
        waitForIdle()
        assertEquals(22f, controller.notesFontSizeSp)
        onNodeWithTag("ciacola-presenter-notes-font-dec").performClick()
        waitForIdle()
        assertEquals(20f, controller.notesFontSizeSp)

        // Keyboard shortcuts inside Presenter Dashboard: T (timer), R (reset), Cmd+= / Cmd+- (font size).
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput { pressKey(Key.T) }
        waitForIdle()
        assertEquals(TimerRunState.Running, controller.timer.runState)
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput { pressKey(Key.R) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput { pressKey(Key.T) }
        waitForIdle()
        assertEquals(TimerRunState.Paused, controller.timer.runState)
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput { pressKey(Key.R) }
        waitForIdle()
        assertEquals(TimerRunState.Stopped, controller.timer.runState)

        // Clip controls from the speaker window: P pauses/resumes, Shift+R restarts (R stays the timer reset).
        val pauseEpoch = dev.sebastiano.ciacola.document.DeckClipControls.pauseEpoch
        val restartEpoch = dev.sebastiano.ciacola.document.DeckClipControls.restartEpoch
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput { pressKey(Key.P) }
        waitForIdle()
        assertEquals(pauseEpoch + 1, dev.sebastiano.ciacola.document.DeckClipControls.pauseEpoch)
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput {
            keyDown(Key.ShiftLeft)
            pressKey(Key.R)
            keyUp(Key.ShiftLeft)
        }
        waitForIdle()
        assertEquals(restartEpoch + 1, dev.sebastiano.ciacola.document.DeckClipControls.restartEpoch)
        assertEquals(TimerRunState.Stopped, controller.timer.runState)
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.Equals)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        assertEquals(22f, controller.notesFontSizeSp)
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.Minus)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        assertEquals(20f, controller.notesFontSizeSp)

        // Display routing popup actions.
        onNodeWithTag("ciacola-presenter-displays-button").performClick()
        waitForIdle()
        onNodeWithText("Display 2 (2560×1440)").performClick()
        waitForIdle()
        assertEquals("d2", presentedScreenId)

        onNodeWithTag("ciacola-presenter-displays-button").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-presenter-swap-displays", useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(swapped)

        // Advance smoothly via Next Beat button.
        val beforeNextBeat = animatic.targetIndex
        onNodeWithTag("ciacola-presenter-next-beat").performClick()
        awaitTransition(animatic, from = beforeNextBeat)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)
        onNodeWithTag("ciacola-presenter-slide-beat").assertTextContains("Slide 1 of 5 · Build Step 2 of 3")
    }

    @Test
    fun stageStatusStaysOneLineAtA640dpBarAndCollapsesToTheDot() = runComposeUiTest {
        val storyboard = Storyboard.build(title = "Narrow") {
            scene(frameCount = 1) {}
        }
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val controller = remember(animatic) {
                PresenterController(
                    initialAnimatic = animatic,
                    speakerNotesProvider = { DeckSpeakerNotes.Empty },
                )
            }
            Box(Modifier.size(640.dp, 480.dp)) {
                CiacolaJewelTheme(isDark = true) {
                    PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                }
            }
        }
        waitForIdle()
        val status = onNodeWithTag("ciacola-presenter-stage-status")
        status.assertContentDescriptionEquals("Ready")
        val height = status.getBoundsInRoot().let { it.bottom - it.top }
        assertTrue(height < 20.dp, "The status must stay one line high at 640dp, was $height")
        assertEquals(0, onAllNodesWithText("Ready").fetchSemanticsNodes().size, "Only the dot shows below 720dp")
    }

    @Test
    fun longDeckTitleEllipsizesBeforeTheStageStatusAt1120dp() = runComposeUiTest {
        val storyboard = Storyboard.build(title = "Project Sparkles: How Compose Is Changing Android Studio") {
            scene(frameCount = 1) {}
        }
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val controller = remember(animatic) {
                PresenterController(
                    initialAnimatic = animatic,
                    speakerNotesProvider = { DeckSpeakerNotes.Empty },
                )
            }
            Box(Modifier.size(1_120.dp, 680.dp)) {
                CiacolaJewelTheme(isDark = true) {
                    PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                }
            }
        }
        waitForIdle()
        val statusText = onNodeWithText("Ready", useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        statusText.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        assertFalse(layouts.single().didOverflowWidth, "The stage status must show in full; the deck title shortens first")
    }

    @Test
    fun deckTitleChipKeepsAReadableWidthOrHidesAt640And720dp() {
        for (width in listOf(640.dp, 720.dp)) {
            runComposeUiTest {
                val storyboard = Storyboard.build(title = "Project Sparkles: How Compose Is Changing Android Studio") {
                    scene(frameCount = 1) {}
                }
                setContent {
                    val animatic = rememberAnimatic(storyboard = { storyboard })
                    val controller = remember(animatic) {
                        PresenterController(
                            initialAnimatic = animatic,
                            speakerNotesProvider = { DeckSpeakerNotes.Empty },
                        )
                    }
                    Box(Modifier.size(width, 480.dp)) {
                        CiacolaJewelTheme(isDark = true) {
                            PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                        }
                    }
                }
                waitForIdle()
                val chips = onAllNodesWithTag("ciacola-presenter-deck-title", useUnmergedTree = true).fetchSemanticsNodes()
                if (chips.isNotEmpty()) {
                    val chipWidth = with(density) { chips.single().boundsInRoot.width.toDp() }
                    assertTrue(chipWidth >= 60.dp, "A shown deck title must stay readable at $width, was $chipWidth")
                }
                val label = onNodeWithTag("ciacola-presenter-slide-beat", useUnmergedTree = true).fetchSemanticsNode()
                val layouts = mutableListOf<TextLayoutResult>()
                label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                assertFalse(layouts.single().didOverflowWidth, "The slide label must show in full at $width")
                onNodeWithTag("ciacola-presenter-stage-status").assertIsDisplayed()
            }
        }
    }

    @Test
    fun deckTitleUsesTheAppBarTitleWhenGiven() = runComposeUiTest {
        val storyboard = Storyboard.build(title = "Ciacola") { scene(frameCount = 1) {} }
        var appBarTitle by mutableStateOf<String?>("Ciacola Foundation")
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val controller = remember(animatic) {
                PresenterController(
                    initialAnimatic = animatic,
                    speakerNotesProvider = { DeckSpeakerNotes.Empty },
                    deckTitleProvider = { appBarTitle },
                )
            }
            Box(Modifier.size(1_200.dp, 480.dp)) {
                CiacolaJewelTheme(isDark = true) {
                    PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-deck-title", useUnmergedTree = true).assertTextEquals("Ciacola Foundation")
        // Without an App Bar title, the storyboard's title shows.
        appBarTitle = null
        waitForIdle()
        onNodeWithTag("ciacola-presenter-deck-title", useUnmergedTree = true).assertTextEquals("Ciacola")
    }

    @Test
    fun timerRowStaysOnOneLineFrom640dpAndWrapsOnlyWhenEvenTheIconCannotFit() {
        // Window width to (compact icon toggle expected, Target group expected on the timer's line). The
        // toggle compacts with the stage status, below a 720dp bar (a 720dp window has a 696dp bar).
        for ((width, expectCompact, expectOneLine) in listOf(
            Triple(640.dp, true, true),
            Triple(720.dp, true, true),
            Triple(760.dp, false, true),
            Triple(480.dp, true, false),
        )) {
            runComposeUiTest {
                val storyboard = Storyboard.build(title = "Narrow timer") {
                    scene(frameCount = 1) {}
                }
                setContent {
                    val animatic = rememberAnimatic(storyboard = { storyboard })
                    val controller = remember(animatic) {
                        PresenterController(
                            initialAnimatic = animatic,
                            speakerNotesProvider = { DeckSpeakerNotes.Empty },
                        )
                    }
                    Box(Modifier.size(width, 480.dp)) {
                        CiacolaJewelTheme(isDark = true) {
                            PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                        }
                    }
                }
                waitForIdle()
                val toggle = onNodeWithTag("ciacola-presenter-timer-play-pause")
                if (expectCompact) {
                    toggle.assertContentDescriptionEquals("Start timer")
                    onNodeWithText("Start", useUnmergedTree = true).assertDoesNotExist()
                } else {
                    onNodeWithText("Start", useUnmergedTree = true).assertIsDisplayed()
                }
                val reset = onNodeWithTag("ciacola-presenter-timer-reset").getBoundsInRoot()
                val target = onNodeWithTag("ciacola-presenter-target-label", useUnmergedTree = true).getBoundsInRoot()
                if (expectOneLine) {
                    assertTrue(reset.bottom > target.top, "Timer and Target must share one line at $width: $reset / $target")
                    assertTrue(reset.right + 12.dp <= target.left, "Reset ($reset) must stay clear of Target ($target) at $width")
                } else {
                    assertTrue(reset.bottom <= target.top, "Target must take its own line at $width: $reset / $target")
                }
                val pace = onNodeWithTag("ciacola-presenter-pace-pill").assertIsDisplayed().getBoundsInRoot()
                assertTrue(pace.bottom - pace.top < 26.dp, "The pace pill must stay one line at $width, was $pace")
            }
        }
    }

    @Test
    fun emptySpeakerNotesStateIsShownWhenSlideHasNoNotes() = runComposeUiTest {
        val storyboard = Storyboard.build(title = "No Notes") {
            scene(frameCount = 1) {}
        }
        setContent {
            val animatic = rememberAnimatic(storyboard = { storyboard })
            val controller = remember(animatic) {
                PresenterController(
                    initialAnimatic = animatic,
                    speakerNotesProvider = { DeckSpeakerNotes.Empty },
                )
            }
            Box(Modifier.size(900.dp, 600.dp)) {
                CiacolaJewelTheme(isDark = true) {
                    PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-notes-empty").assertIsDisplayed()
        onNodeWithTag("ciacola-presenter-end-of-deck").assertIsDisplayed()
    }

    @Test
    fun blackoutWhiteoutEscClearingWithoutOpeningOverviewAndQuickSlideJump() = runComposeUiTest {
        var studioOpen by mutableStateOf(false)
        var inspectOpen by mutableStateOf(false)
        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        lateinit var presenterWindow: PresenterWindow
        lateinit var overviewVisibility: dev.bnorm.storyboard.easel.overview.OverviewVisibility

        setContent {
            CompositionLocalProvider(LocalQuickSlideJumpDrawsInline provides true) {
                animatic = rememberAnimatic(storyboard = { deck })
                overviewVisibility = rememberOverviewVisibility(initiallyVisible = false)
                presenterWindow = rememberPresenterWindow(
                    animatic = animatic,
                    isStudioOpenProvider = { studioOpen },
                    isInspectOpenProvider = { inspectOpen },
                )
                Box(Modifier.size(960.dp, 540.dp).shortcutTestHost().then(presenterWindow.stageShortcutBindings)) {
                    CompositionLocalProvider(LocalOverviewOpen provides overviewVisibility.isVisible) {
                        presenterWindow.decorator.decorateInTheme(isDark = true) {
                            EaselOverview(animatic, visibility = overviewVisibility) {
                                Easel(animatic)
                            }
                        }
                    }
                }
            }
        }

        waitForIdle()
        // Focus the stage (EaselOverview inner box) and verify B toggles Blackout.
        onNodeWithTag("ciacola-stage-curtain").assertDoesNotExist()
        onRoot().performKeyInput { pressKey(Key.B) }
        waitForIdle()
        assertEquals(StageCurtain.Blackout, presenterWindow.controller.curtain)
        onNodeWithTag("ciacola-stage-curtain").assertIsDisplayed()

        // Pressing Esc clears Blackout AND must NOT open Overview!
        onRoot().performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        assertEquals(StageCurtain.None, presenterWindow.controller.curtain)
        onNodeWithTag("ciacola-stage-curtain").assertDoesNotExist()
        assertFalse(overviewVisibility.isVisible, "Esc clearing blackout must NOT open Overview")

        // Pressing W toggles Whiteout; advancing clears it cleanly.
        onRoot().performKeyInput { pressKey(Key.W) }
        waitForIdle()
        assertEquals(StageCurtain.Whiteout, presenterWindow.controller.curtain)
        onNodeWithTag("ciacola-stage-curtain").assertIsDisplayed()

        val beforeRight1 = animatic.targetIndex
        onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        awaitTransition(animatic, from = beforeRight1)
        assertEquals(StageCurtain.None, presenterWindow.controller.curtain)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)

        // Pressing B when Studio or Inspect is open must do nothing.
        runOnIdle { studioOpen = true }
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.B) }
        waitForIdle()
        assertEquals(StageCurtain.None, presenterWindow.controller.curtain)

        runOnIdle {
            studioOpen = false
            inspectOpen = true
        }
        waitForIdle()
        onRoot().performKeyInput { pressKey(Key.W) }
        waitForIdle()
        assertEquals(StageCurtain.None, presenterWindow.controller.curtain)
        runOnIdle { inspectOpen = false }
        waitForIdle()

        // Cmd+G opens Quick Slide Jump dialog; invalid number shows inline error; valid number jumps.
        onRoot().performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.G)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertIsDisplayed()

        // Esc cancels jump dialog WITHOUT opening Overview, and restores stage keyboard navigation!
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertDoesNotExist()
        assertFalse(overviewVisibility.isVisible, "Esc closing jump dialog must NOT open Overview")
        val beforeRight2 = animatic.targetIndex
        onRoot().performKeyInput { pressKey(Key.DirectionRight) }
        awaitTransition(animatic, from = beforeRight2)
        assertEquals(Storyboard.Index(0, 2), animatic.currentIndex, "Stage navigation must still work after Esc closes jump dialog")

        // Re-open with Cmd+G, try invalid slide 99, then valid slide 4 + Enter.
        onRoot().performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.G)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("99")
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-error").assertIsDisplayed()

        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("4")
        val beforeJump4 = animatic.targetIndex
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Enter) }
        awaitTransition(animatic, from = beforeJump4)
        onNodeWithTag("ciacola-presenter-jump-dialog").assertDoesNotExist()
        assertEquals(Storyboard.Index(3, 0), animatic.currentIndex)

        // Cmd+K is Jump to Slide's second key: it opens the same field as Cmd+G. (In the Overview,
        // the Overview's own field takes it.)
        onRoot().performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.K)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertIsDisplayed()
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertDoesNotExist()

        // Re-open with Cmd+G and jump by title search ("Beats").
        onRoot().performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.G)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertIsDisplayed()
        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("Beats")
        waitForIdle()
        val beforeJumpBeats = animatic.targetIndex
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Enter) }
        awaitTransition(animatic, from = beforeJumpBeats)
        onNodeWithTag("ciacola-presenter-jump-dialog").assertDoesNotExist()
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex, "Cmd+G title jump must land on matching slide")

        // Empty-query arrow navigation on existing deck: currently at Slide 1; jump to Slide 4 first via Cmd+G, then Cmd+G + Down + Enter -> Slide 5!
        onRoot().performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.G)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("4")
        val beforeJump4Again = animatic.targetIndex
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Enter) }
        awaitTransition(animatic, from = beforeJump4Again)
        assertEquals(Storyboard.Index(3, 0), animatic.currentIndex)

        onRoot().performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.G)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        val beforeJump5 = animatic.targetIndex
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.Enter)
        }
        awaitTransition(animatic, from = beforeJump5)
        assertEquals(Storyboard.Index(4, 0), animatic.currentIndex, "Arrow navigation with empty query must start at the current slide (#4)")

        // Clicking an active curtain resumes the stage without leaking clicks underneath.
        onRoot().performKeyInput { pressKey(Key.B) }
        waitForIdle()
        assertEquals(StageCurtain.Blackout, presenterWindow.controller.curtain)
        onNodeWithTag("ciacola-stage-curtain").performClick()
        waitForIdle()
        assertEquals(StageCurtain.None, presenterWindow.controller.curtain)
    }

    @Test
    fun spaceOnFocusedPresenterControlActivatesControlWithoutAdvancingDeck() = runComposeUiTest {
        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        lateinit var controller: PresenterController

        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            controller = remember(animatic) {
                PresenterController(initialAnimatic = animatic, wallClockProvider = { "14:30" })
            }
            Box(Modifier.size(900.dp, 600.dp)) {
                CiacolaJewelTheme(isDark = true) {
                    PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                }
            }
        }

        waitForIdle()
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex)
        assertEquals(TimerRunState.Stopped, controller.timer.runState)

        // Focus the timer play/pause button and press Space: timer starts, slide stays at (0, 0).
        onNodeWithTag("ciacola-presenter-timer-play-pause").requestFocus()
        waitForIdle()
        onNodeWithTag("ciacola-presenter-timer-play-pause").performKeyInput { pressKey(Key.Spacebar) }
        waitForIdle()
        repeat(5) { mainClock.advanceTimeByFrame() }
        waitForIdle()
        assertEquals(TimerRunState.Running, controller.timer.runState, "Space on focused timer button must start timer")
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex, "Space on focused button must not advance deck")
    }

    @Test
    fun keyboardRemainsLiveWhenFocusedPresenterButtonDisablesAndDisplayListRefreshesLive() = runComposeUiTest {
        var connectedScreens = listOf(
            DisplayScreenInfo("d1", "Display 1 (1920×1080 · Primary)", Rectangle(0, 0, 1920, 1080), true),
        )
        var swapped = false
        var presentedScreenId: String? = null
        val router = object : DisplayRoutingAdapter {
            override fun screens(): List<DisplayScreenInfo> = connectedScreens
            override fun presentStoryOn(screen: DisplayScreenInfo): Boolean {
                presentedScreenId = screen.id
                return true
            }
            override fun swapAudienceAndPresenter(): Boolean {
                swapped = true
                return true
            }
        }

        val twoBeatDeck = Storyboard.build(title = "BoundaryFocus") {
            scene(frameCount = 2) {}
        }
        lateinit var animatic: Animatic
        lateinit var controller: PresenterController

        setContent {
            animatic = rememberAnimatic(storyboard = { twoBeatDeck })
            controller = remember(animatic) {
                PresenterController(
                    initialAnimatic = animatic,
                    displayRouter = router,
                    wallClockProvider = { "14:30" },
                )
            }
            Box(Modifier.size(900.dp, 600.dp)) {
                CiacolaJewelTheme(isDark = true) {
                    PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                }
            }
        }
        waitForIdle()

        // Focus "Next beat" button on beat 0/1, then activate it so we reach the final beat and "Next beat" disables!
        val nextBtn = onNodeWithTag("ciacola-presenter-next-beat")
        nextBtn.requestFocus()
        waitForIdle()
        val beforeForward = animatic.targetIndex
        nextBtn.performKeyInput { pressKey(Key.Spacebar) }
        awaitTransition(animatic, from = beforeForward)
        assertEquals(Storyboard.Index(0, 1), animatic.currentIndex)
        nextBtn.assertIsNotEnabled()

        // Without clicking anything, keyboard shortcuts (T for timer, ← for previous beat) must still work!
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput { pressKey(Key.T) }
        waitForIdle()
        assertEquals(TimerRunState.Running, controller.timer.runState, "Keyboard shortcut T must work after focused button disables")

        val beforeBack = animatic.targetIndex
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput { pressKey(Key.DirectionLeft) }
        awaitTransition(animatic, from = beforeBack)
        assertEquals(Storyboard.Index(0, 0), animatic.currentIndex, "Arrow navigation must work after focused button disables")

        // Hot-plug a second projector AFTER launch without rebuilding Storyboard or Animatic!
        connectedScreens = listOf(
            DisplayScreenInfo("d1", "Display 1 (1920×1080 · Primary)", Rectangle(0, 0, 1920, 1080), true),
            DisplayScreenInfo("d2", "Projector (1920×1080)", Rectangle(1920, 0, 1920, 1080), false),
        )
        onNodeWithTag("ciacola-presenter-displays-button").performClick()
        waitForIdle()
        onNodeWithText("Projector (1920×1080)").assertIsDisplayed().performClick()
        waitForIdle()
        assertEquals("d2", presentedScreenId, "Opening 'Present on…' must re-enumerate newly connected displays")

        onNodeWithTag("ciacola-presenter-displays-button").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-presenter-swap-displays", useUnmergedTree = true).performClick()
        waitForIdle()
        assertTrue(swapped, "Swap Displays must enable as soon as a second display is detected")
    }

    @Test
    fun quickJumpScrollsHighlightedItemBeyondEightMatchesIntoView() = runComposeUiTest {
        val twelveSlideDeck = Storyboard.build(title = "TwelveSlides") {
            repeat(12) { scene(frameCount = 1) {} }
        }
        lateinit var animatic: Animatic
        lateinit var controller: PresenterController

        setContent {
            CompositionLocalProvider(LocalQuickSlideJumpDrawsInline provides true) {
                animatic = rememberAnimatic(storyboard = { twelveSlideDeck })
                controller = remember(animatic) {
                    PresenterController(initialAnimatic = animatic, wallClockProvider = { "14:30" })
                }
                Box(Modifier.size(900.dp, 600.dp)) {
                    CiacolaJewelTheme(isDark = true) {
                        PresenterDashboard(controller = controller, modifier = Modifier.shortcutTestHost())
                    }
                }
            }
        }
        waitForIdle()

        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.G)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-dialog").assertIsDisplayed()

        // Navigate down 9 times to reach item #10 (beyond the initial 8-item viewport).
        repeat(9) {
            onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.DirectionDown) }
            waitForIdle()
        }
        onNodeWithTag("ciacola-presenter-jump-option-10").assertIsDisplayed()
        val beforeJump10 = animatic.targetIndex
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput { pressKey(Key.Enter) }
        awaitTransition(animatic, from = beforeJump10)
        assertEquals(Storyboard.Index(9, 0), animatic.currentIndex, "Quick jump must scroll and submit slide #10 beyond 8 results")

        // Numeric prefix query ("1" -> matches #1, #10, #11, #12) + Down + Enter must submit #10 rather than literal 1.
        onNodeWithTag("ciacola-presenter-dashboard").performKeyInput {
            keyDown(PrimaryModifierKey)
            pressKey(Key.G)
            keyUp(PrimaryModifierKey)
        }
        waitForIdle()
        onNodeWithTag("ciacola-presenter-jump-input").performTextReplacement("1")
        waitForIdle()
        val beforeJump11 = animatic.targetIndex
        onNodeWithTag("ciacola-presenter-jump-input").performKeyInput {
            pressKey(Key.DirectionDown)
            pressKey(Key.DirectionDown)
            pressKey(Key.Enter)
        }
        awaitTransition(animatic, from = beforeJump11)
        assertEquals(Storyboard.Index(10, 0), animatic.currentIndex, "Arrow selection on numeric query '1' must jump to highlighted slide #11")
    }

    @Test
    fun rKeyRestartsClipsWithoutChangingBeat() = runComposeUiTest {
        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        lateinit var presenterWindow: PresenterWindow
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            val overviewVisibility = rememberOverviewVisibility(initiallyVisible = false)
            presenterWindow = rememberPresenterWindow(animatic = animatic)
            Box(Modifier.size(960.dp, 540.dp).shortcutTestHost().then(presenterWindow.stageShortcutBindings)) {
                CompositionLocalProvider(LocalOverviewOpen provides overviewVisibility.isVisible) {
                    presenterWindow.decorator.decorateInTheme(isDark = true) {
                        EaselOverview(animatic, visibility = overviewVisibility) {
                            Easel(animatic)
                        }
                    }
                }
            }
        }
        waitForIdle()
        val before = animatic.currentIndex
        val epoch = dev.sebastiano.ciacola.document.DeckClipControls.restartEpoch
        onRoot().performKeyInput { pressKey(Key.R) }
        waitForIdle()
        assertEquals(epoch + 1, dev.sebastiano.ciacola.document.DeckClipControls.restartEpoch)
        assertEquals(before, animatic.currentIndex)
        assertEquals(StageCurtain.None, presenterWindow.controller.curtain)
    }

    @Test
    fun pKeyPausesClipsWithoutChangingBeat() = runComposeUiTest {
        val deck = buildFoundationTestStoryboard()
        lateinit var animatic: Animatic
        lateinit var presenterWindow: PresenterWindow
        setContent {
            animatic = rememberAnimatic(storyboard = { deck })
            val overviewVisibility = rememberOverviewVisibility(initiallyVisible = false)
            presenterWindow = rememberPresenterWindow(animatic = animatic)
            Box(Modifier.size(960.dp, 540.dp).shortcutTestHost().then(presenterWindow.stageShortcutBindings)) {
                CompositionLocalProvider(LocalOverviewOpen provides overviewVisibility.isVisible) {
                    presenterWindow.decorator.decorateInTheme(isDark = true) {
                        EaselOverview(animatic, visibility = overviewVisibility) {
                            Easel(animatic)
                        }
                    }
                }
            }
        }
        waitForIdle()
        val before = animatic.currentIndex
        val epoch = dev.sebastiano.ciacola.document.DeckClipControls.pauseEpoch
        onRoot().performKeyInput { pressKey(Key.P) }
        waitForIdle()
        assertEquals(epoch + 1, dev.sebastiano.ciacola.document.DeckClipControls.pauseEpoch)
        assertEquals(before, animatic.currentIndex)
        assertEquals(StageCurtain.None, presenterWindow.controller.curtain)
    }

    @Test
    @OptIn(androidx.compose.ui.InternalComposeUiApi::class)
    fun clipKeysIgnoreKeyRepeatAndCapturedSpecimens() = runComposeUiTest {
        val deck = buildFoundationTestStoryboard()
        lateinit var presenterWindow: PresenterWindow
        // State-backed like the production providers, so the keymap bindings see the change.
        var capturing by mutableStateOf(false)
        setContent {
            val animatic = rememberAnimatic(storyboard = { deck })
            val overviewVisibility = rememberOverviewVisibility(initiallyVisible = false)
            presenterWindow = rememberPresenterWindow(animatic = animatic, isExternalTextInputActiveProvider = { capturing })
            Box(Modifier.size(960.dp, 540.dp).shortcutTestHost().then(presenterWindow.stageShortcutBindings)) {
                CompositionLocalProvider(LocalOverviewOpen provides overviewVisibility.isVisible) {
                    presenterWindow.decorator.decorateInTheme(isDark = true) {
                        EaselOverview(animatic, visibility = overviewVisibility) {
                            Easel(animatic)
                        }
                    }
                }
            }
        }
        waitForIdle()
        val controls = dev.sebastiano.ciacola.document.DeckClipControls
        val epoch = controls.pauseEpoch
        onRoot().performKeyPress(KeyEvent(Key.P, KeyEventType.KeyDown))
        onRoot().performKeyPress(KeyEvent(Key.P, KeyEventType.KeyDown))
        onRoot().performKeyPress(KeyEvent(Key.P, KeyEventType.KeyDown))
        onRoot().performKeyPress(KeyEvent(Key.P, KeyEventType.KeyUp))
        waitForIdle()
        assertEquals(epoch + 1, controls.pauseEpoch, "holding P toggles once")
        onRoot().performKeyPress(KeyEvent(Key.P, KeyEventType.KeyDown))
        onRoot().performKeyPress(KeyEvent(Key.P, KeyEventType.KeyUp))
        waitForIdle()
        assertEquals(epoch + 2, controls.pauseEpoch, "the next press toggles again")

        capturing = true
        val restart = controls.restartEpoch
        onRoot().performKeyInput { pressKey(Key.P); pressKey(Key.R) }
        waitForIdle()
        assertEquals(epoch + 2, controls.pauseEpoch, "typing into a captured specimen keeps P")
        assertEquals(restart, controls.restartEpoch, "typing into a captured specimen keeps R")
    }
}
