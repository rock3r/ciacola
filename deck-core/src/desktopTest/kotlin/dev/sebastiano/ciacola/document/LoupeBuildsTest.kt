package dev.sebastiano.ciacola.document

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The builds of a loupe move its lens as a whole, in the mode that the loupe has while they play. */
class LoupeBuildsTest {

    private fun loupe(mode: String?, vararg builds: Build) = NodeSpec(
        id = "lens",
        frame = FrameSpec(0.0, 0.0, 800.0, 400.0),
        loupe = LoupePayload(
            target = "a",
            mode = mode,
            children = listOf("a", "b").map {
                NodeSpec(id = it, frame = FrameSpec(0.0, 0.0, 40.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))
            },
        ),
        builds = builds.toList(),
    )

    private fun deck(node: NodeSpec) =
        DeckDocument(id = "loupe-builds", slides = listOf(SlideSpec(id = "s", beats = List(4) { BeatSpec() }, nodes = listOf(node))))

    private fun issues(node: NodeSpec, code: String) = DeckDocumentCodec.validate(deck(node)).filter { it.code == code }

    private fun changeMode(beat: Int, mode: String) =
        Build.Change(beat = beat, set = buildJsonObject { putJsonObject("loupe") { put("mode", mode) } })

    @Test
    fun `by child plays on the whole loupe with the duration of the build`() {
        val node = loupe(null, Build.Enter(beat = 1, effect = "dissolve", by = DeliveryBy.Child, stagger = Stagger(ms = 200), durationMs = 300))
        val track = SegmentPlanner.planSegment(deck(node), "s", beat = 1).tracks.single()
        assertNull(track.pieces)
        assertEquals(300, track.durationMs)
        assertEquals(listOf(IssueSeverity.LintWarning), issues(node, "BUILD_BY_UNSUPPORTED").map { it.severity })
    }

    @Test
    fun `a change of the mode counts from the next beat`() {
        val node = loupe(null, changeMode(2, LoupeModes.GLASS))
        assertEquals(listOf(false, false, false, true), (0..3).map { LoupeBuilds.isGlassDuring(node, it) })
        assertTrue(LoupeBuilds.isGlassDuring(loupe(null, changeMode(0, LoupeModes.GLASS)), 0), "beat 0 is the resting state")
    }

    @Test
    fun `emerge is an issue only on a step where the loupe is not glass`() {
        val code = "LOUPE_GLASS_ONLY_BUILD"
        val emerge = Build.Enter(beat = 2, effect = LoupeGlass.EMERGE)
        assertEquals(emptyList(), issues(loupe(null, changeMode(1, LoupeModes.GLASS), emerge), code))
        assertEquals(listOf(IssueSeverity.LintError), issues(loupe(null, emerge), code).map { it.severity })
        // This deck had no issue before, so it may not get an error now.
        assertEquals(listOf(IssueSeverity.LintWarning), issues(loupe(LoupeModes.GLASS, changeMode(1, LoupeModes.CALLOUT), emerge), code).map { it.severity })
    }

    @Test
    fun `a lens plays a fade, and as glass also emerge and melt`() {
        for (glass in listOf(true, false)) {
            assertTrue(LoupeBuilds.plays("dissolve", glass))
            assertFalse(LoupeBuilds.plays("wipe", glass))
            for (effect in LoupeGlass.GLASS_EFFECTS) assertEquals(glass, LoupeBuilds.plays(effect, glass), effect)
        }
    }
}
