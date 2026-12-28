package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.TextGlyphPresetDeclarations
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.jetbrains.jewel.foundation.ExperimentalJewelApi
import org.jetbrains.jewel.foundation.shortcut.ShortcutRepeatPolicy
import org.jetbrains.jewel.foundation.shortcut.shortcut

/**
 * The colour fields of the Tint and Colors sections keep what the author typed with the build it was
 * typed for: a new selection saves it there once, and never on another build.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalJewelApi::class)
class ColorFieldEditTest {

    private lateinit var focusManager: FocusManager

    /** How often Esc went on to the pane around the inspector. */
    private var paneCancels = 0

    private fun pulse(durationMs: Int = 800) =
        Build.Emphasis(beat = 1, effect = MotionPresetDeclarations.COLOR_PULSE, durationMs = durationMs)

    private fun aurora() = Build.Emphasis(
        beat = 1,
        effect = TextGlyphPresetDeclarations.AURORA_FILL,
        by = DeliveryBy.Word,
        durationMs = 2000,
        args = mapOf("colors" to JsonPrimitive("accent, #112233")),
    )

    private fun DocumentTimelineController.arg(nodeId: String, name: String, build: Int = 0): String? =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == nodeId }.builds[build]
            .let { BuildEffectEdits.argsOf(it)[name]?.jsonPrimitive?.content }

    private fun DocumentTimelineController.select(nodeId: String) = selectTrack(
        snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .first { it.slideId == "s001" && it.nodeId == nodeId && it.buildIndex == 0 }
            .trackId,
    )

    /** Shows the inspector for the first build of `s1:prose`; `s1:aside` has a build of the same kind. */
    private fun ComposeUiTest.show(prose: List<Build>, aside: List<Build>): DocumentTimelineController {
        val doc = TimelineFixtures.deck()
        val controller = TimelineFixtures.controller(
            doc.copy(
                slides = doc.slides.map { slide ->
                    slide.copy(
                        nodes = slide.nodes.map {
                            when (it.id) {
                                "s1:prose" -> it.copy(builds = prose)
                                "s1:aside" -> it.copy(builds = aside)
                                else -> it
                            }
                        },
                    )
                },
            ),
        )
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        controller.select("s1:prose")
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                focusManager = LocalFocusManager.current
                val pane = Modifier.shortcut(StudioActions.Cancel, repeatPolicy = ShortcutRepeatPolicy.OnceUntilRelease) { paneCancels++ }
                Box(pane.size(420.dp, 900.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.type(tag: String, text: String) {
        val field = onNodeWithTag(tag, useUnmergedTree = true)
        field.performScrollTo()
        field.performClick()
        field.performTextReplacement(text)
        waitForIdle()
    }

    @Test
    fun `a tint typed for one animation is saved there when another one is selected`() = runComposeUiTest {
        val controller = show(listOf(pulse()), listOf(pulse()))
        type(TINT, "#ff0000")
        runOnIdle { controller.select("s1:aside") }
        waitForIdle()
        runOnIdle { focusManager.clearFocus() }
        waitForIdle()

        assertEquals("#FF0000", controller.arg("s1:prose", "color"))
        assertNull(controller.arg("s1:aside", "color"), "the other animation keeps its own color")
        runOnIdle { controller.store.undo() }
        assertNull(controller.arg("s1:prose", "color"))
        assertFalse(controller.store.canUndo, "the typed color was one undo step")
    }

    @Test
    fun `a tint typed but not committed is saved once when the selection is cleared`() = runComposeUiTest {
        val controller = show(listOf(pulse()), listOf(pulse()))
        type(TINT, "#ff0000")
        runOnIdle { controller.selection = DocumentTimelineSelection.None }
        waitForIdle()

        assertEquals("#FF0000", controller.arg("s1:prose", "color"))
        runOnIdle { controller.store.undo() }
        assertFalse(controller.store.canUndo, "the typed color was one undo step")
    }

    @Test
    fun `a tint typed for a removed animation is not saved on the one that takes its place`() = runComposeUiTest {
        val controller = show(listOf(pulse(), pulse(durationMs = 1500)), listOf(pulse()))
        type(TINT, "#ff0000")
        runOnIdle {
            controller.applyDocumentMutation("Remove first", useActiveGesture = false) { doc ->
                DocumentTimelineMutationSupport.updateNodeOnSlide(doc, "s001", "s1:prose") { it.copy(builds = it.builds.drop(1)) }
            }
            controller.selection = DocumentTimelineSelection.None
        }
        waitForIdle()

        assertNull(controller.arg("s1:prose", "color"))
        assertEquals("Remove first", controller.store.undoLabel)
    }

    private fun ComposeUiTest.assertEscReverts(tag: String, name: String, build: Build) {
        val controller = show(listOf(build), listOf(build))
        val before = controller.arg("s1:prose", name)
        type(tag, "#ff0000")
        onNodeWithTag(tag, useUnmergedTree = true).performKeyInput {
            keyDown(Key.Escape)
            advanceEventTime(1_000)
            keyUp(Key.Escape)
        }
        waitForIdle()
        assertEquals(0, paneCancels, "a held Esc stays in the field")
        runOnIdle { focusManager.clearFocus() }
        waitForIdle()
        assertEquals(before, controller.arg("s1:prose", name))
        assertFalse(controller.store.canUndo, "nothing was saved")
    }

    @Test
    fun `Esc drops a typed tint`() = runComposeUiTest { assertEscReverts(TINT, "color", pulse()) }

    @Test
    fun `Esc drops a typed custom colour of an aurora`() = runComposeUiTest { assertEscReverts(AURORA, "colors", aurora()) }

    @Test
    fun `an undone tint is not written back when the field loses focus`() = runComposeUiTest {
        val controller = show(listOf(pulse()), listOf(pulse()))
        type(TINT, "#ff0000")
        onNodeWithTag(TINT, useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("#FF0000", controller.arg("s1:prose", "color"))

        runOnIdle { controller.store.undo() }
        waitForIdle()
        runOnIdle { focusManager.clearFocus() }
        waitForIdle()

        assertNull(controller.arg("s1:prose", "color"))
        assertTrue(controller.store.canRedo, "Redo is still there")
    }

    @Test
    fun `a custom colour typed for one aurora is saved there when another one is selected`() = runComposeUiTest {
        val controller = show(listOf(aurora()), listOf(aurora()))
        type(AURORA, "#ff9f0a")
        runOnIdle { controller.select("s1:aside") }
        waitForIdle()
        runOnIdle { focusManager.clearFocus() }
        waitForIdle()

        assertEquals("accent, #FF9F0A", controller.arg("s1:prose", "colors"))
        assertEquals("accent, #112233", controller.arg("s1:aside", "colors"), "the other animation keeps its own colors")
        runOnIdle { controller.store.undo() }
        assertFalse(controller.store.canUndo, "the typed color was one undo step")
    }

    /** Types [text] one character at a time, which saves nothing, and confirms it with Enter. */
    private fun ComposeUiTest.typeOneByOneAndConfirm(tag: String, text: String, saved: () -> String?) {
        val before = saved()
        type(tag, "")
        val field = onNodeWithTag(tag, useUnmergedTree = true)
        for (character in text) {
            field.performTextInput(character.toString())
            waitForIdle()
            assertEquals(before, saved(), "typing $text saves nothing yet")
        }
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
    }

    @Test
    fun `a short hex is saved in the long form that effects read`() = runComposeUiTest {
        val controller = show(listOf(pulse()), listOf(aurora()))
        val tint = { controller.arg("s1:prose", "color") }
        typeOneByOneAndConfirm(TINT, "#f80", tint)
        assertEquals("#FF8800", tint())
        typeOneByOneAndConfirm(TINT, "#8abc", tint)
        assertEquals("#88AABBCC", tint())

        runOnIdle { controller.select("s1:aside") }
        waitForIdle()
        val colors = { controller.arg("s1:aside", "colors") }
        typeOneByOneAndConfirm(AURORA, "#f80", colors)
        assertEquals("accent, #FF8800", colors())
        typeOneByOneAndConfirm(AURORA, "#8abc", colors)
        assertEquals("accent, #88AABBCC", colors())
    }

    @Test
    fun `a tint with a name that no colour has is not saved`() = runComposeUiTest {
        val controller = show(listOf(pulse()), listOf(aurora()))
        val tint = { controller.arg("s1:prose", "color") }
        typeOneByOneAndConfirm(TINT, "secondary", tint)
        assertEquals("secondary", tint())
        typeOneByOneAndConfirm(TINT, "secondry", tint)
        assertEquals("secondary", tint())
        onNodeWithTag(TINT, useUnmergedTree = true).assertTextEquals("secondary")
    }

    private fun aurora(colors: String) = aurora().copy(args = mapOf("colors" to JsonPrimitive(colors)))

    /** Types [text] in the field [tag] of [build], and leaves the field after a reload that leaves [reloaded]. */
    private fun ComposeUiTest.typeThenReload(tag: String, text: String, build: Build, reloaded: List<Build>): DocumentTimelineController {
        val controller = show(listOf(build), listOf(pulse()))
        type(tag, text)
        runOnIdle {
            controller.store.applyExternalChange(
                DocumentTimelineMutationSupport.updateNodeOnSlide(controller.store.document, "s001", "s1:prose") { it.copy(builds = reloaded) },
            )
            controller.refreshSnapshot()
        }
        waitForIdle()
        runOnIdle { focusManager.clearFocus() }
        waitForIdle()
        return controller
    }

    /** Types a colour in the second row of [colors] while a reload leaves [reloaded], and returns the saved list. */
    private fun ComposeUiTest.typeThenReload(colors: String, reloaded: String): String? =
        typeThenReload(AURORA, "#ff9f0a", aurora(colors), listOf(aurora(reloaded))).arg("s1:prose", "colors")

    private val fade = Build.Enter(beat = 1, effect = "fadeMove", durationMs = 300)

    @Test
    fun `a typed tint stays with its animation when a reload adds one before it`() = runComposeUiTest {
        val controller = typeThenReload(TINT, "#ff0000", pulse(), listOf(fade, pulse()))
        assertEquals("#FF0000", controller.arg("s1:prose", "color", build = 1))
        assertNull(controller.arg("s1:prose", "color", build = 0))
    }

    @Test
    fun `a typed tint is dropped when a reload gives its animation an effect without one`() = runComposeUiTest {
        val controller = typeThenReload(TINT, "#ff0000", pulse(), listOf(Build.Emphasis(beat = 1, effect = "shake", durationMs = 800)))
        assertNull(controller.arg("s1:prose", "color"))
    }

    @Test
    fun `a typed colour stays with its animation when a reload adds one before it`() = runComposeUiTest {
        val controller = typeThenReload(AURORA, "#ff9f0a", aurora(), listOf(fade, aurora()))
        assertEquals("accent, #FF9F0A", controller.arg("s1:prose", "colors", build = 1))
        assertNull(controller.arg("s1:prose", "colors", build = 0))
    }

    @Test
    fun `a typed colour stays with its row when a reload adds one before it`() = runComposeUiTest {
        assertEquals("#000001, accent, #FF9F0A", typeThenReload("accent, #112233", "#000001, accent, #112233"))
    }

    @Test
    fun `a typed colour is dropped when a reload removes its row`() = runComposeUiTest {
        assertEquals("accent, #445566", typeThenReload("accent, #112233, #445566", "accent, #445566"))
    }

    private companion object {
        const val TINT = "ciacola-track-tint-color-field"
        const val AURORA = "ciacola-track-colors-1-hex"
    }
}
