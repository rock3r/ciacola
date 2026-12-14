package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The Direction row draws an icon for each straight and diagonal direction, not a text arrow (#201). */
@OptIn(ExperimentalTestApi::class)
class DirectionIconsTest {

    private val directions = listOf(
        "left" to "Left", "up" to "Up", "right" to "Right", "down" to "Down",
        "upLeft" to "Up left", "upRight" to "Up right", "downLeft" to "Down left", "downRight" to "Down right",
    )

    private val glyphs = listOf("←", "↑", "→", "↓", "↖", "↗", "↙", "↘")

    private fun ComposeUiTest.showFadeMove(widthDp: Int, isDark: Boolean = true): DocumentTimelineController {
        val controller = TimelineFixtures.controller()
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        setContent {
            CiacolaJewelTheme(isDark = isDark) {
                Box(Modifier.size(widthDp.dp, 1200.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun DocumentTimelineController.direction(): String? =
        (store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single() as Build.Enter).direction

    private fun SemanticsNode.textUnder(): String? {
        val own = config.getOrNull(SemanticsProperties.Text)?.joinToString(" ") { it.text }
        return own ?: children.firstNotNullOfOrNull { it.textUnder() }
    }

    private fun ComposeUiTest.assertNoArrowGlyphs() {
        for (glyph in glyphs) {
            val found = onAllNodesWithText(glyph, substring = true, useUnmergedTree = true).fetchSemanticsNodes()
            assertTrue(found.isEmpty(), "no text draws $glyph")
        }
    }

    @Test
    fun `every straight and diagonal direction has an icon and a spoken name`() {
        for ((id, name) in directions) {
            assertNotNull(directionIcon(id), "$id has an icon")
            assertEquals(name, BuildEffectEdits.directionLabel(id))
        }
        for (id in listOf("in", "out", "clockwise", "startToEnd")) {
            assertNull(directionIcon(id), "$id keeps its name")
        }
        assertEquals("Clockwise", BuildEffectEdits.directionLabel("clockwise"))
    }

    @Test
    fun `each direction segment draws an icon with the direction's name, in both themes`() {
        for (isDark in listOf(true, false)) {
            runComposeUiTest {
                showFadeMove(widthDp = 480, isDark = isDark)
                onNodeWithTag("ciacola-track-direction-segments", useUnmergedTree = true).assertIsDisplayed()
                for ((id, name) in directions) {
                    val segment = onNodeWithTag("ciacola-track-direction-$id", useUnmergedTree = true).fetchSemanticsNode()
                    assertNull(segment.textUnder(), "the $id segment draws no text")
                    assertEquals(listOf(name), segment.config.getOrNull(SemanticsProperties.ContentDescription), "the $id segment's name")
                }
                assertNoArrowGlyphs()
            }
        }
    }

    @Test
    fun `the direction segments are one stop where Right and Left pick the next direction`() = runComposeUiTest {
        val controller = showFadeMove(widthDp = 480)
        onNodeWithTag("ciacola-track-direction-up", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("up", controller.direction(), "a click picks Up")
        val segments = onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.SelectableGroup) and hasAnyDescendant(hasTestTag("ciacola-track-direction-up")),
            useUnmergedTree = true,
        )
        segments.requestFocus()
        waitForIdle()
        segments.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("right", controller.direction(), "Right picks the next direction")
        onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.Selected) and hasAnyDescendant(hasTestTag("ciacola-track-direction-right")),
            useUnmergedTree = true,
        ).assertIsSelected()
        segments.performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertEquals("up", controller.direction(), "Left picks it back")
    }

    @Test
    fun `a narrow inspector shows the directions as a dropdown of names, with no arrow glyphs`() = runComposeUiTest {
        showFadeMove(widthDp = 240)
        onNodeWithTag("ciacola-track-direction-menu", useUnmergedTree = true).assertIsDisplayed()
        onNodeWithTag("ciacola-track-direction-segments", useUnmergedTree = true).assertDoesNotExist()
        assertNoArrowGlyphs()
    }
}
