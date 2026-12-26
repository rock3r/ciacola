package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.ui.CiacolaContextMenuEntry
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** A step shows one code, so a copy of a code change on its step does nothing. The menus do not offer it. */
@OptIn(ExperimentalTestApi::class)
class CodeChangeDuplicateTest {

    private fun code(field: Pair<String, JsonElement>) = JsonObject(mapOf("code" to JsonObject(mapOf(field))))

    private val newCode = code("value" to JsonPrimitive("val b = 2"))
    private val newLines = code("highlightLines" to JsonArray(listOf(JsonPrimitive(0))))
    private val fade = JsonObject(mapOf("opacity" to JsonPrimitive(0.5)))

    private fun controllerWith(set: JsonObject): DocumentTimelineController {
        val card = NodeSpec(
            id = "card",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 600.0, h = 300.0),
            code = CodePayload(value = "val a = 1", language = "kotlin"),
            builds = listOf(Build.Change(beat = 1, set = set, durationMs = 400)),
        )
        val slide = SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(card))
        val store = DeckDocumentStore(DeckDocument(id = "deck", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        return DocumentTimelineController(store).apply {
            updatePresentedLocation("s", sceneIndex = 0, beatIndex = 1)
            selectTracksForNode("s", "card")
        }
    }

    @Test
    fun `the menu of a timeline row has no Duplicate for a code change`() {
        fun labels(set: JsonObject): List<String> {
            val controller = controllerWith(set)
            return trackRowMenuEntries(controller, controller.selectedTrackRef())
                .filterIsInstance<CiacolaContextMenuEntry.Action>().map { it.label }
        }
        assertEquals(listOf("Delete"), labels(newCode))
        assertEquals(listOf("Delete"), labels(newLines))
        assertEquals(listOf("Duplicate", "Delete"), labels(fade))
    }

    private fun checkInspectorMenu(set: JsonObject, hasDuplicate: Boolean) = runComposeUiTest {
        val controller = controllerWith(set)
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(360.dp, 840.dp)) { DocumentTimelineMotionInspector(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-animate-build-row-menu-0", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithText("Move Up").assertIsDisplayed()
        if (hasDuplicate) onNodeWithText("Duplicate").assertIsDisplayed() else onNodeWithText("Duplicate").assertDoesNotExist()
    }

    @Test
    fun `the menu of an animation in the inspector has no Duplicate for a code change`() = checkInspectorMenu(newCode, hasDuplicate = false)

    @Test
    fun `the menu of an animation in the inspector has Duplicate for another change`() = checkInspectorMenu(fade, hasDuplicate = true)
}
