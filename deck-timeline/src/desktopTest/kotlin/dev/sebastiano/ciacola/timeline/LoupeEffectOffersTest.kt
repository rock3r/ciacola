package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.BuildEffectRegistry
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.LoupeGlass
import dev.sebastiano.ciacola.document.LoupeModes
import dev.sebastiano.ciacola.document.LoupePayload
import dev.sebastiano.ciacola.document.NodeKind
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.timeline.BuildEffectEdits.Kind
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Studio offers a loupe only the effects that its lens plays, in the mode that it has on that step. */
class LoupeEffectOffersTest {

    private val registry = BuildEffectRegistry.Standard

    private fun loupe(id: String, mode: String, vararg builds: Build) = NodeSpec(
        id = id,
        frame = FrameSpec(0.0, 0.0, 800.0, 400.0),
        loupe = LoupePayload(
            target = "$id-target",
            mode = mode,
            children = listOf(NodeSpec(id = "$id-target", frame = FrameSpec(0.0, 0.0, 40.0, 40.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))),
        ),
        builds = builds.toList(),
    )

    private fun offered(kind: Kind, glass: Boolean, current: String? = null) =
        EffectCatalog.groups(registry, kind, NodeKind.Loupe, "", glass, current).flatMap { group -> group.entries.map { it.declaration.id } }.toSet()

    @Test
    fun `glass gets emerge and melt, a callout only the fade`() {
        assertEquals(setOf("dissolve", LoupeGlass.EMERGE), offered(Kind.Enter, glass = true))
        assertEquals(setOf("dissolve", LoupeGlass.MELT), offered(Kind.Exit, glass = true))
        assertEquals(setOf("dissolve"), offered(Kind.Enter, glass = false))
        assertEquals(setOf("dissolve"), offered(Kind.Exit, glass = false))
        for (glass in listOf(true, false)) assertEquals(setOf("blurFocus"), offered(Kind.Emphasis, glass))
    }

    @Test
    fun `the effect that a build already has stays in the list`() {
        assertEquals(setOf("dissolve", "wipe"), offered(Kind.Enter, glass = false, current = "wipe"))
        assertEquals(setOf("dissolve", LoupeGlass.EMERGE), offered(Kind.Enter, glass = false, current = LoupeGlass.EMERGE))
        assertEquals(setOf("blurFocus", "sheen"), offered(Kind.Emphasis, glass = false, current = "sheen"))
        // Another kind of element is not affected.
        assertTrue("keyboard" !in BuildEffectEdits.effectsFor(registry, Kind.Enter, NodeKind.Shape, current = "keyboard").map { it.id })
    }

    @Test
    fun `the mode that a build changes decides from the next step`() {
        val toGlass = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("loupe") { put("mode", LoupeModes.GLASS) } })
        val node = loupe("l", LoupeModes.CALLOUT, toGlass, Build.Enter(beat = 1, effect = "dissolve"), Build.Exit(beat = 2, effect = "dissolve"))
        assertEquals(listOf(false, false, true), node.builds.indices.map { EffectAvailability.playsOnGlassLoupe(node, it) })
        // An effect picked for the Change on step 0 replaces it, so the loupe stays a callout.
        val atStart = loupe("l", LoupeModes.CALLOUT, toGlass.copy(beat = 0), Build.Enter(beat = 0, effect = "dissolve"))
        assertEquals(listOf(false, true), atStart.builds.indices.map { EffectAvailability.playsOnGlassLoupe(atStart, it) })
    }

    @Test
    fun `deliver by offers a loupe no children, and another effect drops them`() {
        val node = loupe("l", LoupeModes.GLASS)
        for (id in listOf("dissolve", LoupeGlass.EMERGE, "blurFocus")) {
            val decl = assertNotNull(registry.find(id))
            assertEquals(listOf(DeliveryBy.Whole), BuildEffectEdits.deliveryUnits(decl, node, isEmphasis = decl.isEmphasis), id)
        }
        val byChild = Build.Enter(beat = 1, effect = "wipe", by = DeliveryBy.Child)
        val next = BuildEffectEdits.withEffect(byChild, Kind.Enter, assertNotNull(registry.find("dissolve")), node)
        assertEquals(DeliveryBy.Whole, BuildEffectEdits.byOf(next))
    }

    @Test
    fun `pasting onto a loupe leaves out what its lens does not play`() {
        val source = loupe(
            "source",
            LoupeModes.GLASS,
            Build.Enter(beat = 1, effect = LoupeGlass.EMERGE),
            Build.Emphasis(beat = 1, effect = "pulse"),
            Build.Exit(beat = 2, effect = "dissolve", by = DeliveryBy.Child),
        )
        val doc = DeckDocument(
            id = "paste",
            slides = listOf(
                SlideSpec(
                    id = "s",
                    beats = List(3) { BeatSpec() },
                    nodes = listOf(source, loupe("glass", LoupeModes.GLASS), loupe("callout", LoupeModes.CALLOUT)),
                ),
            ),
        )
        val copied = assertNotNull(DocumentTimelineBuildClipboard.copy("s", source))
        fun pasted(id: String): Pair<List<Build>, List<String>> {
            val (next, result) = DocumentTimelineBuildClipboard.paste(doc, "s", id, copied)
            return next.slides.single().nodes.single { it.id == id }.builds to result.skipped
        }
        val (onGlass, skippedOnGlass) = pasted("glass")
        assertEquals(listOf<String?>(LoupeGlass.EMERGE, "dissolve"), onGlass.map { DocumentTimelineAxisEdits.effectOf(it) })
        assertEquals(DeliveryBy.Whole, BuildEffectEdits.byOf(onGlass.last()))
        assertEquals(listOf("'pulse' does not play on loupe nodes"), skippedOnGlass)
        val (onCallout, skippedOnCallout) = pasted("callout")
        assertEquals(listOf<String?>("dissolve"), onCallout.map { DocumentTimelineAxisEdits.effectOf(it) })
        assertEquals(listOf("'emerge' plays only on glass loupes", "'pulse' does not play on loupe nodes"), skippedOnCallout)
    }
}
