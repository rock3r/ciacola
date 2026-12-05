package dev.sebastiano.ciacola.review

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.LocalAwtWindow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.CiacolaJewelWindow
import java.awt.GraphicsEnvironment
import java.awt.Window
import java.nio.file.Files
import javax.swing.JFrame
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.JewelFlags

/**
 * The review popups must open next to their target in Studio's real popup renderer.
 *
 * Studio renders Jewel popups in native dialogs (`JewelFlags.useCustomPopupRenderer`). That renderer
 * anchors a popup to `boundsInRoot()` of the layout that holds it, and Compose returns `Rect.Zero`
 * for a layout with no width or height. These tests open each popup in a real window and check
 * where its native dialog lands on screen. They need a display: they return early on headless
 * machines such as CI.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalJewelApi::class, ExperimentalComposeUiApi::class)
class ReviewPopupScreenPositionTest {

    @Test
    fun selectedPinPopupOpensNextToItsPin() = runPopupTest(
        // The pin box reaches 12 dp around the pin. The popup goes 12 dp below the box, at its left edge.
        expectedTopLeftPx = { pin, density -> Offset(pin.x - 12f * density, pin.y + 24f * density) },
    ) { overlayBounds ->
        AnchoredSelectedPinPopup(
            comment = pinComment,
            outerBoundsInRoot = overlayBounds,
            stageBoundsInRoot = overlayBounds,
            stageFormatSize = StageFormat,
            onClose = {},
            onDelete = {},
            onRetry = {},
        )
    }

    @Test
    fun commentComposerOpensNextToItsTarget() {
        val root = Files.createTempDirectory("review-popup-position")
        ReviewCommentStore(storyboardDir = root.resolve(".storyboard"), workspaceRoot = root).use { store ->
            runPopupTest(
                // With no target bounds, the target reaches 16 px around the click. The popup goes
                // 12 dp below it, at its left edge.
                expectedTopLeftPx = { click, density -> Offset(click.x - 16f, click.y + 16f + 12f * density) },
            ) { overlayBounds ->
                AnchoredCommentComposerPopup(
                    pending = composerSelection,
                    store = store,
                    themePresetName = "StageDark",
                    outerBoundsInRoot = overlayBounds,
                    stageBoundsInRoot = overlayBounds,
                    onDismiss = {},
                    onSubmit = { _, _, _ -> },
                )
            }
        }
    }

    /**
     * Opens [popup] in an overlay that fills a window, with a stage that fills the overlay, and checks
     * where the popup's native window lands. The target is the stage point (720, 270) of a 1920 x 1080
     * stage. [expectedTopLeftPx] gives the popup's top-left corner in overlay pixels, from the target
     * point in overlay pixels and the window density.
     */
    private fun runPopupTest(
        expectedTopLeftPx: (targetPx: Offset, density: Float) -> Offset,
        popup: @Composable (Rect) -> Unit,
    ) = runComposeUiTest {
        if (GraphicsEnvironment.isHeadless()) return@runComposeUiTest
        val previousFlag = JewelFlags.useCustomPopupRenderer
        // As main() does at startup: Jewel popups render in their own native dialogs.
        JewelFlags.useCustomPopupRenderer = true
        try {
            var ownerWindow: Window? = null
            var overlayBounds by mutableStateOf<Rect?>(null)
            var density = 0f

            setContent {
                CiacolaJewelTheme(isDark = true) {
                    CiacolaJewelWindow(
                        onCloseRequest = {},
                        state = rememberWindowState(
                            position = WindowPosition(120.dp, 120.dp),
                            size = DpSize(900.dp, 600.dp),
                        ),
                        title = "Review popup position test",
                    ) {
                        ownerWindow = LocalAwtWindow.current
                        density = LocalDensity.current.density
                        Box(Modifier.fillMaxSize().onGloballyPositioned { overlayBounds = it.boundsInRoot() }) {
                            overlayBounds?.let { popup(it) }
                        }
                    }
                }
            }
            waitUntil(timeoutMillis = 5_000) { popupWindowOf(ownerWindow) != null }
            // Let the popup measure itself and settle where it stays.
            waitForIdle()
            Thread.sleep(300)
            waitForIdle()

            val owner = assertNotNull(ownerWindow) as JFrame
            val popupWindow = assertNotNull(popupWindowOf(owner))
            val overlay = assertNotNull(overlayBounds)
            val targetPx = Offset(overlay.width * 720f / 1920f, overlay.height * 270f / 1080f)
            val expectedPx = expectedTopLeftPx(targetPx, density)
            // AWT works in points: overlay pixels divided by the window density.
            val expectedX = expectedPx.x / density
            val expectedY = expectedPx.y / density

            val contentOrigin = owner.contentPane.locationOnScreen
            val popupOrigin = popupWindow.locationOnScreen
            val actualX = popupOrigin.x - contentOrigin.x
            val actualY = popupOrigin.y - contentOrigin.y
            assertTrue(
                abs(actualX - expectedX) <= 4f && abs(actualY - expectedY) <= 4f,
                "Expected the popup at about (${expectedX.toInt()}, ${expectedY.toInt()}) points from the window " +
                    "content's top-left corner, but it opened at ($actualX, $actualY). Density $density.",
            )
        } finally {
            JewelFlags.useCustomPopupRenderer = previousFlag
        }
    }
}

private val StageFormat = IntSize(1920, 1080)

private fun popupWindowOf(owner: Window?): Window? = owner?.ownedWindows?.firstOrNull { it.isShowing }

private val pinComment = SlideReviewComment(
    id = "rc-position",
    sceneIndex = 0,
    frameIndex = 0,
    sceneCount = 1,
    frameCount = 1,
    sceneHeader = "POSITION TEST",
    stageX = 720f,
    stageY = 270f,
    target = ReviewTargetHit(kind = "Stage", label = "Stage"),
    note = "Where am I?",
    status = ReviewCommentStatus.Queued,
    createdAt = "2026-12-05T08:00:00Z",
)

private val composerSelection = PendingReviewSelection(
    stageX = 720f,
    stageY = 270f,
    selectionBounds = null,
    target = ReviewTargetHit(kind = "Stage", label = "Stage"),
    sceneHeader = "POSITION TEST",
    stageFormatSize = StageFormat,
    capturedBitmap = null,
)
