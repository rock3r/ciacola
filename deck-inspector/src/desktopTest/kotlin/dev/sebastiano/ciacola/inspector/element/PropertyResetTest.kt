package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.rightClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.JsonMergePatch
import dev.sebastiano.ciacola.document.MotionPath
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Reset on a later build, with the dot or a right-click. X, Y, W and H have no default, so their Reset
 * only removes what the changes set. It acts on the elements the field is for, and on nothing else.
 */
@OptIn(ExperimentalTestApi::class)
class PropertyResetTest {

    private val home = FrameSpec(x = 100.0, y = 50.0, w = 200.0, h = 80.0)

    private fun shape(id: String, vararg builds: Build, frame: FrameSpec? = home) =
        NodeSpec(id = id, frame = frame, shape = ShapePayload(geometry = ShapeGeometry.Rect), builds = builds.toList())

    private fun frameChange(beat: Int, vararg fields: Pair<String, Double>) =
        Build.Change(beat = beat, set = JsonObject(mapOf("frame" to JsonObject(fields.toMap().mapValues { JsonPrimitive(it.value) }))))

    private fun change(beat: Int, key: String, value: Double) = Build.Change(beat = beat, set = JsonObject(mapOf(key to JsonPrimitive(value))))

    /** Shows [nodes], all selected, on build 1 of a slide with three steps. */
    private fun ComposeUiTest.show(vararg nodes: NodeSpec, allBuilds: Boolean, sync: SyncState = SyncState.Saved): DeckDocumentStore {
        val slide = SlideSpec(id = "s1", beats = List(3) { BeatSpec() }, nodes = nodes.toList())
        val store = DeckDocumentStore(DeckDocument(id = "resets", slides = listOf(slide)), initialLoad = DeckLoadState.Loaded, initialSync = sync)
        val c = DocumentElementInspectorController(store)
        c.selectLocation("s1", 1)
        c.selectNodes(nodes.map { it.id }.toSet(), primaryId = nodes.first().id)
        c.editAllBuilds = allBuilds
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 2400.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        return store
    }

    private fun DeckDocumentStore.node(id: String) = document.slides.single().nodes.first { it.id == id }

    /** The frame of [id] on each of the three steps. */
    private fun DeckDocumentStore.frames(id: String): List<FrameSpec?> = (0..2).map { JsonMergePatch.resolveNodeAtBeat(node(id), it).frame }

    private fun ComposeUiTest.dot(tag: String) = onNodeWithTag("$tag-modified-dot", useUnmergedTree = true)

    private fun ComposeUiTest.rightClickField(tag: String) {
        onNodeWithTag("ciacola-scrub-box-$tag", useUnmergedTree = true).performScrollTo().performMouseInput { rightClick() }
        waitForIdle()
    }

    private fun ComposeUiTest.assertOneUndoStepBackTo(before: DeckDocument, store: DeckDocumentStore) {
        assertEquals(1, store.undoHistoryLabels().size, "one undo step: ${store.undoHistoryLabels()}")
        runOnIdle { store.undo() }
        assertEquals(before, store.document)
    }

    @Test
    fun resettingXOnAllBuildsKeepsThePlaceOfTheElement() = runComposeUiTest {
        val store = show(shape("a", frameChange(1, "x" to 300.0), frameChange(2, "x" to 500.0, "y" to 70.0)), allBuilds = true)
        val before = store.document
        press(dot(X))
        assertEquals(listOf<FrameSpec?>(home, home, home.copy(y = 70.0)), store.frames("a"))
        assertEquals(listOf<Build>(frameChange(2, "y" to 70.0)), store.node("a").builds, "the empty change is gone")
        dot(X).assertDoesNotExist()
        assertEquals(listOf("Reset X"), store.undoHistoryLabels())
        assertOneUndoStepBackTo(before, store)
    }

    @Test
    fun resettingXOnThisBuildLeavesTheOtherBuilds() = runComposeUiTest {
        val later = frameChange(2, "x" to 500.0)
        val store = show(shape("a", frameChange(1, "x" to 300.0), later), allBuilds = false)
        val before = store.document
        press(dot(X))
        assertEquals(listOf<Build>(later), store.node("a").builds)
        assertEquals(listOf<FrameSpec?>(home, home, home.copy(x = 500.0)), store.frames("a"))
        assertOneUndoStepBackTo(before, store)
    }

    @Test
    fun aRightClickOnAValueThatNoChangeSetsDoesNothing() {
        for (allBuilds in listOf(true, false)) for (tag in listOf(X, Y, W, H)) runComposeUiTest {
            val store = show(shape("a", change(1, "opacity", 0.5)), allBuilds = allBuilds)
            val before = store.document
            rightClickField(tag)
            assertEquals(before, store.document, "$tag, all builds $allBuilds")
            assertEquals(emptyList(), store.undoHistoryLabels())
        }
    }

    @Test
    fun thisBuildDoesNotResetWhatOnlyAnotherBuildSets() = runComposeUiTest {
        val store = show(shape("a", frameChange(2, "x" to 500.0)), allBuilds = false)
        val before = store.document
        rightClickField(X)
        assertEquals(before, store.document)
        assertEquals(emptyList(), store.undoHistoryLabels())
    }

    @Test
    fun allBuildsResetsWhatOnlyAnotherBuildSets() = runComposeUiTest {
        val store = show(shape("a", frameChange(2, "x" to 500.0)), allBuilds = true)
        rightClickField(X)
        assertEquals(shape("a"), store.node("a"))
    }

    /** A change on the first step never plays: it is where the element starts. */
    @Test
    fun allBuildsKeepsAChangeOnTheFirstStep() = runComposeUiTest {
        val start = frameChange(0, "x" to 150.0)
        val store = show(shape("a", start, frameChange(1, "x" to 300.0)), allBuilds = true)
        press(dot(X))
        assertEquals(listOf<Build>(start), store.node("a").builds)
        val before = store.document
        rightClickField(X)
        assertEquals(before, store.document)
    }

    @Test
    fun everyChangeOnTheStepLosesTheValue() = runComposeUiTest {
        val store = show(shape("a", frameChange(1, "x" to 200.0), frameChange(1, "x" to 300.0, "y" to 60.0)), allBuilds = false)
        val before = store.document
        press(dot(X))
        assertEquals(listOf<FrameSpec?>(home, home.copy(y = 60.0), home.copy(y = 60.0)), store.frames("a"))
        dot(X).assertDoesNotExist()
        assertOneUndoStepBackTo(before, store)
    }

    @Test
    fun aMixedSelectionChangesOnlyTheElementsWithAChange() = runComposeUiTest {
        val still = shape("still", change(1, "opacity", 0.5), frame = home.copy(x = 700.0))
        val store = show(still, shape("a", frameChange(1, "x" to 300.0)), shape("b", frameChange(1, "x" to 400.0)), allBuilds = true)
        val before = store.document
        press(dot(X))
        assertEquals(listOf(still, shape("a"), shape("b")), store.document.slides.single().nodes)
        assertOneUndoStepBackTo(before, store)
    }

    @Test
    fun resettingWAndHKeepsTheSizeOfTheElement() = runComposeUiTest {
        val store = show(shape("a", frameChange(1, "w" to 400.0, "h" to 160.0)), allBuilds = true)
        press(dot(W))
        assertEquals(home.copy(h = 160.0), store.frames("a")[1])
        press(dot(H))
        assertEquals(shape("a"), store.node("a"))
        assertEquals(listOf("Reset W", "Reset H"), store.undoHistoryLabels())
    }

    @Test
    fun aChangeWithAnIdStaysWhenItIsEmpty() = runComposeUiTest {
        val store = show(shape("a", frameChange(1, "x" to 300.0).copy(id = "move")), allBuilds = true)
        press(dot(X))
        assertEquals(listOf<Build>(Build.Change(beat = 1, id = "move", set = JsonObject(emptyMap()))), store.node("a").builds)
    }

    @Test
    fun aMotionPathStillEndsWhereItsMoveEnds() = runComposeUiTest {
        val move = frameChange(1, "x" to 300.0, "y" to 150.0).copy(path = "M 0 0 L 200 100")
        val store = show(shape("a", move), allBuilds = false)
        press(dot(X))
        val path = assertNotNull(MotionPath.parse(assertNotNull((store.node("a").builds.single() as Build.Change).path)))
        assertEquals(0.0 to 100.0, path.end.x to path.end.y)
    }

    /** The build that moves an element its container aligns sets X and Y: either one alone would put the other at 0. */
    @Test
    fun resettingOneAxisOfAnAlignedElementAlignsItAgain() {
        for (allBuilds in listOf(true, false)) for (tag in listOf(X, Y)) runComposeUiTest {
            val aligned = home.copy(x = null, y = null)
            val store = show(shape("a", frameChange(1, "x" to 300.0, "y" to 150.0), frame = aligned), allBuilds = allBuilds)
            press(dot(tag))
            assertEquals(shape("a", frame = aligned), store.node("a"), "$tag, all builds $allBuilds")
        }
    }

    @Test
    fun aLaterBuildOfAnAlignedElementKeepsItsPlace() = runComposeUiTest {
        val aligned = home.copy(x = null, y = null)
        val store = show(shape("a", frameChange(1, "x" to 300.0, "y" to 150.0), frameChange(2, "x" to 500.0), frame = aligned), allBuilds = false)
        press(dot(X))
        assertEquals(listOf<FrameSpec?>(aligned, aligned, home.copy(x = 500.0, y = 150.0)), store.frames("a"))
    }

    @Test
    fun twoMovesOnALaterBuildOfAnAlignedElementBothKeepTheirPlace() = runComposeUiTest {
        val aligned = home.copy(x = null, y = null)
        val moves = arrayOf(frameChange(1, "x" to 300.0, "y" to 150.0), frameChange(2, "x" to 500.0), frameChange(2, "y" to 250.0))
        val store = show(shape("a", *moves, frame = aligned), allBuilds = false)
        press(dot(X))
        val node = store.node("a")
        assertEquals(
            listOf<FrameSpec?>(home.copy(x = 500.0, y = 150.0), home.copy(x = 500.0, y = 250.0)),
            node.builds.indices.map { JsonMergePatch.resolveNodeAfterBuild(node, it).frame },
            "first to the side, then down",
        )
    }

    @Test
    fun resetReplacesATypedEntryThatIsNotSavedYet() = runComposeUiTest {
        val store = show(shape("a", frameChange(1, "x" to 300.0)), allBuilds = false)
        val input = onNodeWithTag("ciacola-scrub-input-$X", useUnmergedTree = true)
        input.performClick()
        input.performTextReplacement("250")
        dot(X).performMouseInput { click() }
        waitForIdle()
        assertEquals(shape("a"), store.node("a"))
    }

    @Test
    fun aReadOnlyDeckHasNoReset() = runComposeUiTest {
        val store = show(shape("a", frameChange(1, "x" to 300.0)), allBuilds = true, sync = SyncState.ReadOnly("Read-only fixture"))
        val before = store.document
        dot(X).assertDoesNotExist()
        rightClickField(X)
        assertEquals(before, store.document)
    }

    @Test
    fun resettingAValueAtItsDefaultAddsNoChange() = runComposeUiTest {
        val store = show(shape("a"), allBuilds = false)
        val before = store.document
        for (tag in listOf(ROTATION, "ciacola-doc-scale")) rightClickField(tag)
        assertEquals(before, store.document)
        assertEquals(emptyList(), store.undoHistoryLabels())
    }

    @Test
    fun resettingAValueInEveryChangeOfTheStepClearsTheDot() = runComposeUiTest {
        val store = show(shape("a", change(1, "rotation", 30.0), change(1, "opacity", 0.5)), allBuilds = false)
        press(dot(ROTATION))
        assertEquals(0.0, JsonMergePatch.resolveNodeAtBeat(store.node("a"), 1).rotation)
        dot(ROTATION).assertDoesNotExist()
    }

    @Test
    fun resettingAValueWithADefaultGoesToTheDefaultAsBefore() {
        for (allBuilds in listOf(true, false)) runComposeUiTest {
            val store = show(shape("a", change(1, "rotation", 30.0)).copy(rotation = 15.0), allBuilds = allBuilds)
            press(dot(ROTATION))
            val rotations = (0..1).map { JsonMergePatch.resolveNodeAtBeat(store.node("a"), it).rotation }
            assertEquals(listOf(if (allBuilds) 0.0 else 15.0, 0.0), rotations, "all builds $allBuilds")
            val builds = if (allBuilds) emptyList() else listOf(Build.Change(beat = 1, set = JsonObject(mapOf("rotation" to JsonNull))))
            assertEquals<List<Build>>(builds, store.node("a").builds)
            assertEquals(listOf("Reset Rotation"), store.undoHistoryLabels())
        }
    }

    @Test
    fun resettingAClipLeavesTheStillNextToIt() = runComposeUiTest {
        // The still has a rate it does not use, so a reset that reached it would show.
        val still = NodeSpec(id = "photo", frame = home, image = ImagePayload(src = "photo.png", playbackRate = 3.0))
        val clip = NodeSpec(id = "clip", frame = home, image = ImagePayload(src = "clip.webp", playbackRate = 2.0))
        val store = show(still, clip, allBuilds = false)
        val before = store.document
        rightClickField("ciacola-doc-image-rate")
        assertEquals(still, store.node("photo"))
        assertEquals(1.0, JsonMergePatch.resolveNodeAtBeat(store.node("clip"), 1).image?.playbackRate)
        assertOneUndoStepBackTo(before, store)
    }

    private companion object {
        const val X = "ciacola-doc-frame-x"
        const val Y = "ciacola-doc-frame-y"
        const val W = "ciacola-doc-frame-w"
        const val H = "ciacola-doc-frame-h"
        const val ROTATION = "ciacola-doc-rotation"
    }
}
