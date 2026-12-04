package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.CodePayload
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SurfaceSpec
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Z-order and alpha composition of the Magic Move Root Transition Overlay. */
class MagicMoveOverlayLayeringTest {

    private data class Entry(val id: String, val role: OverlayLayerRole, val bounds: Rect?)

    private fun layer(vararg entries: Entry): List<String> =
        lowerExitsBelowOverlappingEntrances(entries.toList(), { it.role }, { it.bounds }).map { it.id }

    private fun rect(x: Float, y: Float, w: Float, h: Float) = Rect(x, y, x + w, y + h)

    @Test
    fun `an exiting node anchored above an overlapping incoming panel drops below it`() {
        // Like s63 -> s64: the exit is anchored after a matched label that the destination draws above its code panel.
        val order = layer(
            Entry("in:heading", OverlayLayerRole.Entering, rect(128f, 72f, 1664f, 86f)),
            Entry("in:code", OverlayLayerRole.Entering, rect(128f, 240f, 948f, 524f)),
            Entry("label", OverlayLayerRole.Matched, rect(128f, 590f, 520f, 44f)),
            Entry("out:clip", OverlayLayerRole.Exiting, rect(128f, 640f, 900f, 108f)),
            Entry("branch", OverlayLayerRole.Matched, rect(128f, 760f, 900f, 58f)),
        )
        assertEquals(listOf("in:heading", "out:clip", "in:code", "label", "branch"), order)
    }

    @Test
    fun `an exiting node that overlaps no incoming node keeps its anchor`() {
        val order = layer(
            Entry("in:code", OverlayLayerRole.Entering, rect(1000f, 200f, 800f, 400f)),
            Entry("moving", OverlayLayerRole.Matched, rect(0f, 0f, 100f, 100f)),
            Entry("out:note", OverlayLayerRole.Exiting, rect(0f, 700f, 300f, 100f)),
        )
        assertEquals(listOf("in:code", "moving", "out:note"), order)
    }

    @Test
    fun `an exiting node never drops below a matched node it overlaps at the source`() {
        val order = layer(
            Entry("in:panel", OverlayLayerRole.Entering, rect(0f, 0f, 1000f, 1000f)),
            Entry("card", OverlayLayerRole.Matched, rect(100f, 100f, 400f, 200f)),
            Entry("out:badge", OverlayLayerRole.Exiting, rect(120f, 120f, 80f, 40f)),
        )
        assertEquals(listOf("in:panel", "card", "out:badge"), order)
    }

    @Test
    fun `matched and entering nodes keep the destination order`() {
        // Like s13 -> s14: the moving headline that the destination draws last stays above the incoming list panel.
        val order = layer(
            Entry("in:pipeline", OverlayLayerRole.Entering, rect(128f, 196f, 1220f, 790f)),
            Entry("in:list", OverlayLayerRole.Entering, rect(1436f, 319f, 356f, 288f)),
            Entry("headline", OverlayLayerRole.Matched, rect(128f, 400f, 1664f, 220f)),
        )
        assertEquals(listOf("in:pipeline", "in:list", "headline"), order)
    }

    @Test
    fun `an exiting node with unknown bounds drops below the lowest incoming node`() {
        val order = layer(
            Entry("in:a", OverlayLayerRole.Entering, rect(0f, 0f, 10f, 10f)),
            Entry("in:b", OverlayLayerRole.Entering, rect(50f, 50f, 10f, 10f)),
            Entry("out:x", OverlayLayerRole.Exiting, null),
        )
        assertEquals(listOf("out:x", "in:a", "in:b"), order)
    }

    private fun codePanel(
        value: String = "val x = 1",
        frame: FrameSpec = FrameSpec(128.0, 200.0, 800.0, 480.0),
        builds: List<Build> = emptyList(),
    ) = NodeSpec(
        id = "panel",
        frame = frame,
        code = CodePayload(value = value, surface = SurfaceSpec(fill = Fill.Solid("codeBackground"), cornerRadius = 24.0)),
        builds = builds,
    )

    /** A stack card: containers paint their surface over their whole frame. [gap] stands in for changed content. */
    private fun card(
        gap: Double = 0.0,
        frame: FrameSpec = FrameSpec(128.0, 200.0, 800.0, 480.0),
        fill: String = "codeBackground",
        cornerRadius: Double? = 24.0,
    ) = NodeSpec(
        id = "card",
        frame = frame,
        stack = ContainerPayload(gap = gap, surface = SurfaceSpec(fill = Fill.Solid(fill), cornerRadius = cornerRadius)),
    )

    private val opaque: (Fill) -> Boolean = { it is Fill.Solid && it.color == "codeBackground" }

    @Test
    fun `overlapping exiting nodes keep their source stacking`() {
        // Only exitB overlaps the incoming node, but exitB also overlaps exitA, so it may not drop below it.
        val order = layer(
            Entry("in:panel", OverlayLayerRole.Entering, rect(0f, 0f, 100f, 100f)),
            Entry("anchor", OverlayLayerRole.Matched, rect(500f, 500f, 10f, 10f)),
            Entry("out:a", OverlayLayerRole.Exiting, rect(200f, 0f, 100f, 100f)),
            Entry("out:b", OverlayLayerRole.Exiting, rect(50f, 0f, 200f, 100f)),
        )
        assertEquals(listOf("in:panel", "anchor", "out:a", "out:b"), order)
    }

    @Test
    fun `identical specs crossfade when the slides resolve colours differently`() {
        assertEquals(CollidingCrossfade.HoldOutgoing, collidingCrossfadeMode(card(), card(), true, opaque, sameColorContext = false))
        assertEquals(CollidingCrossfade.Dissolve, collidingCrossfadeMode(codePanel(), codePanel(), true, opaque, sameColorContext = false))
    }

    @Test
    fun `identical specs crossfade when an overlapping entry sits between the two copies`() {
        // Source [matched, code], destination [code, matched]: the overlay is [enterCode, matched, exitCode].
        val panel = rect(128f, 200f, 800f, 480f)
        val entries = listOf(
            Entry("in:code", OverlayLayerRole.Entering, panel),
            Entry("chip", OverlayLayerRole.Matched, rect(200f, 300f, 300f, 60f)),
            Entry("out:code", OverlayLayerRole.Exiting, panel),
        )
        val flipped = overlappingEntryBetween(entries, 2, 0) { overlayBoundsOverlap(panel, it.bounds) }
        assertTrue(flipped)
        assertEquals(
            CollidingCrossfade.Dissolve,
            collidingCrossfadeMode(codePanel(), codePanel(), outgoingBelowIncoming = false, isOpaqueFill = opaque, sameStacking = !flipped),
        )
        val apart = listOf(entries[0], entries[1].copy(bounds = rect(1200f, 300f, 300f, 60f)), entries[2])
        assertFalse(overlappingEntryBetween(apart, 2, 0) { overlayBoundsOverlap(panel, it.bounds) })
    }

    @Test
    fun `a changed code panel dissolves because its painted card can be smaller than its frame`() {
        assertEquals(
            CollidingCrossfade.Dissolve,
            collidingCrossfadeMode(codePanel(), codePanel(value = "val y = 2"), outgoingBelowIncoming = true, isOpaqueFill = opaque),
        )
    }

    @Test
    fun `a larger incoming corner radius does not hold the outgoing copy`() {
        assertEquals(
            CollidingCrossfade.Dissolve,
            collidingCrossfadeMode(card(cornerRadius = 24.0), card(gap = 8.0, cornerRadius = 48.0), true, opaque),
        )
        assertEquals(
            CollidingCrossfade.HoldOutgoing,
            collidingCrossfadeMode(card(cornerRadius = 48.0), card(gap = 8.0, cornerRadius = 24.0), true, opaque),
            "a smaller incoming radius still covers the outgoing corners",
        )
        assertEquals(
            CollidingCrossfade.HoldOutgoing,
            collidingCrossfadeMode(
                card(cornerRadius = 24.0),
                card(gap = 8.0, cornerRadius = 48.0, frame = FrameSpec(80.0, 150.0, 900.0, 580.0)),
                true,
                opaque,
            ),
            "an incoming panel inset past the radius difference covers the outgoing corners",
        )
    }

    @Test
    fun `a symmetric crossfade of an opaque panel lets the background show through`() {
        val (out, inn) = collidingLayerAlphas(CollidingCrossfade.Dissolve, exitFade = 0.5f, enterFade = 0.5f)
        assertEquals(0.75f, sourceOverCoverage(out, inn), 1e-4f)
    }

    @Test
    fun `holding the outgoing copy keeps an opaque panel fully covered`() {
        for (step in 0..20) {
            val t = step / 20f
            val (out, inn) = collidingLayerAlphas(CollidingCrossfade.HoldOutgoing, exitFade = 1f - t, enterFade = t)
            assertEquals(1f, sourceOverCoverage(out, inn), 1e-4f, "coverage at t=$t")
            assertEquals(t, inn, 1e-4f)
        }
    }

    @Test
    fun `an unchanged panel does not crossfade`() {
        val exit = codePanel()
        val enter = codePanel(builds = listOf(Build.Change(beat = 1, set = JsonObject(emptyMap()))))
        val mode = collidingCrossfadeMode(exit, enter, outgoingBelowIncoming = true, isOpaqueFill = opaque)
        assertEquals(CollidingCrossfade.Unchanged, mode)
        assertEquals(0f to 1f, collidingLayerAlphas(mode, exitFade = 0.4f, enterFade = 0.6f))
    }

    @Test
    fun `a changed opaque card holds the outgoing copy`() {
        assertEquals(CollidingCrossfade.HoldOutgoing, collidingCrossfadeMode(card(), card(gap = 8.0), true, opaque))
    }

    @Test
    fun `a changed card dissolves when the incoming copy cannot cover the outgoing one`() {
        val changed = card(gap = 8.0)
        assertEquals(
            CollidingCrossfade.Dissolve,
            collidingCrossfadeMode(card(), changed, outgoingBelowIncoming = false, isOpaqueFill = opaque),
            "outgoing above incoming",
        )
        assertEquals(
            CollidingCrossfade.Dissolve,
            collidingCrossfadeMode(card(), changed.copy(frame = FrameSpec(128.0, 200.0, 400.0, 480.0)), true, opaque),
            "incoming smaller than outgoing",
        )
        assertEquals(
            CollidingCrossfade.Dissolve,
            collidingCrossfadeMode(card(), card(gap = 8.0, fill = "#00000000"), true, opaque),
            "incoming fill is not opaque",
        )
        assertTrue(overlayBoundsOverlap(overlayRootStageBounds(card()), overlayRootStageBounds(changed)))
    }
}
