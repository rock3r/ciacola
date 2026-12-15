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
import java.awt.Point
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
            var ownerShowing by mutableStateOf(false)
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
                            if (ownerShowing) overlayBounds?.let { popup(it) }
                        }
                    }
                }
            }
            // Jewel 0.42 shows the popup dialog at once, at 1 x 1 in the screen corner. It moves the
            // dialog next to its anchor only after it reads the anchor bounds, and it reads them only
            // when the anchor is placed while the owner window is showing. In this test the first layout
            // runs before the window is on screen, so a popup composed with it could stay in the corner.
            // Studio opens review popups only in a window that is already on screen, so the test does too.
            waitUntil(conditionDescription = "the owner window is showing", timeoutMillis = 5_000) {
                ownerWindow?.isShowing == true
            }
            ownerShowing = true

            val owner = assertNotNull(ownerWindow) as JFrame

            // The window can still move or change size after it is showing. Under load, the system
            // window manager has moved it to x = 0 and narrowed it from 900 to 720 points after the
            // popup opened. The popup follows the new layout, so each check computes the expected place
            // from the layout of that moment, and only once the overlay has caught up with the window.
            fun expectedOffset(): Offset? {
                val overlay = overlayBounds ?: return null
                val content = owner.contentPane.size
                val overlaySettled = abs(overlay.width / density - content.width) <= 1f &&
                    abs(overlay.height / density - content.height) <= 1f
                if (!overlaySettled) return null
                val targetPx = Offset(overlay.width * 720f / 1920f, overlay.height * 270f / 1080f)
                // AWT works in points: overlay pixels divided by the window density.
                return expectedTopLeftPx(targetPx, density) / density
            }

            // AWT can report the dialog in the screen corner for a few milliseconds after Jewel moves it:
            // a move event from when the dialog was first shown arrives late. Wait for the dialog to
            // reach the expected place, and keep each check that missed for the failure message.
            val misses = mutableListOf<String>()
            fun popupIsNextToTarget(): Boolean {
                val popupWindow = popupWindowOf(owner)?.takeIf { it.width > 1 && it.height > 1 } ?: return false
                val expected = expectedOffset() ?: return false
                val contentOrigin = owner.contentPane.locationOnScreen
                val popupOrigin = popupWindow.locationOnScreen
                val actual = Point(popupOrigin.x - contentOrigin.x, popupOrigin.y - contentOrigin.y)
                val near = abs(actual.x - expected.x) <= 4f && abs(actual.y - expected.y) <= 4f
                if (!near) {
                    val miss = "at (${actual.x}, ${actual.y}), expected about (${expected.x.toInt()}, " +
                        "${expected.y.toInt()}), window ${owner.x},${owner.y} ${owner.width} x ${owner.height}"
                    if (misses.lastOrNull() != miss) misses += miss
                }
                return near
            }
            val placed = runCatching {
                waitUntil(conditionDescription = "the popup is next to its target", timeoutMillis = 5_000) {
                    popupIsNextToTarget()
                }
            }.isSuccess
            assertTrue(
                placed,
                "Within 5 seconds the popup never reached its target. Places in points from the window " +
                    "content's top-left corner: ${misses.joinToString("; ").ifEmpty { "no measured place" }}. " +
                    "Density $density.",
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
