package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PaddingSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.JsonPrimitive

/**
 * Code without a surface draws the default card, and code with an empty surface draws no card. So a Reset
 * of the last surface value of code removes the surface too.
 */
@OptIn(ExperimentalTestApi::class)
class CodeSurfaceResetTest {

    private fun code(surface: SurfaceSpec?, vararg builds: Build) = NodeSpec(
        id = "code",
        frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
        code = CodePayload(value = "val x = 1", surface = surface),
        builds = builds.toList(),
    )

    private fun radiusChange(beat: Int) =
        Build.Change(beat = beat, set = JsonMergePatch.nestedPatch(listOf("code", "surface", "cornerRadius"), JsonPrimitive(24.0)))

    /** Shows [node] on build [beat], resets its Radius with a right-click, and returns the deck. */
    private fun ComposeUiTest.resetRadius(node: NodeSpec, beat: Int, allBuilds: Boolean = false): DeckDocumentStore {
        val slide = SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))
        val store = DeckDocumentStore(DeckDocument(id = "code-reset", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", beat)
        c.selectNodes(setOf("code"), primaryId = "code")
        c.editAllBuilds = allBuilds
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-scrub-input-ciacola-doc-surface-radius", useUnmergedTree = true).performMouseInput { rightClick() }
        waitForIdle()
        return store
    }

    private fun DeckDocumentStore.node() = document.slides.single().nodes.single()

    private fun DeckDocumentStore.surface(beat: Int) = JsonMergePatch.resolveNodeAtBeat(node(), beat).code?.surface

    @Test
    fun `reset of the last value brings the default card back in one undo step`() = runComposeUiTest {
        val before = code(SurfaceSpec(cornerRadius = 24.0))
        val store = resetRadius(before, beat = 0)
        assertEquals(code(null), store.node())
        runOnIdle { store.undo() }
        assertEquals(before, store.node())
    }

    @Test
    fun `reset on All builds brings the default card back`() = runComposeUiTest {
        val store = resetRadius(code(SurfaceSpec(cornerRadius = 8.0), radiusChange(1)), beat = 1, allBuilds = true)
        assertEquals(code(null), store.node())
    }

    @Test
    fun `reset on a later build removes a change that only that build has`() = runComposeUiTest {
        val store = resetRadius(code(null, radiusChange(1)), beat = 1)
        assertEquals(code(null), store.node())
    }

    @Test
    fun `reset on a later build leaves the first build`() = runComposeUiTest {
        val first = SurfaceSpec(cornerRadius = 8.0)
        val store = resetRadius(code(first, radiusChange(1)), beat = 1)
        assertEquals(first, store.surface(beat = 0))
        assertEquals(null, store.surface(beat = 1), "the later build shows the default card")
    }

    @Test
    fun `reset keeps the other values`() = runComposeUiTest {
        val fill = SurfaceSpec(fill = Fill.Solid("accent"))
        assertEquals(code(fill), resetRadius(code(fill.copy(cornerRadius = 24.0)), beat = 0).node())
    }

    @Test
    fun `reset of a value that is not set changes nothing`() {
        for (surface in listOf(null, SurfaceSpec(), SurfaceSpec(padding = PaddingSpec(0.0)))) runComposeUiTest {
            val store = resetRadius(code(surface), beat = 0)
            assertEquals(code(surface), store.node())
            assertEquals(emptyList(), store.undoHistoryLabels(), "surface $surface")
        }
    }
}
