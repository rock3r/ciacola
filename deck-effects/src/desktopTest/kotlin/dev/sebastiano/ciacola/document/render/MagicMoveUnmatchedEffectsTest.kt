package dev.sebastiano.ciacola.document.render

import androidx.compose.ui.geometry.Size
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.CURRENT_DECK_FORMAT_VERSION
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SegmentPlanner
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.UnmatchedMotion
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Magic Move's unmatched objects playing build effects instead of a fade. */
class MagicMoveUnmatchedEffectsTest {

    private fun box(id: String, x: Double) =
        NodeSpec(id = id, frame = FrameSpec(x, 100.0, 200.0, 100.0), shape = ShapePayload(geometry = ShapeGeometry.Rect))

    private fun deck(t: TransitionSpec, old: NodeSpec = box("old", 600.0), new: NodeSpec = box("new", 1200.0)) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "object-mm",
        slides = listOf(
            SlideSpec(id = "a", beats = listOf(BeatSpec()), transition = t, nodes = listOf(box("shared", 100.0), old)),
            SlideSpec(id = "b", beats = listOf(BeatSpec()), nodes = listOf(box("shared", 900.0), new)),
        ),
    )

    private val magic = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000, unmatchedExit = "zoom", unmatchedEnter = "moveIn", direction = "left")

    private fun effects(
        t: TransitionSpec,
        tMs: Float,
        reducedMotion: Boolean = false,
        old: NodeSpec = box("old", 600.0),
        new: NodeSpec = box("new", 1200.0),
    ): MagicMoveUnmatchedEffects {
        val d = deck(t, old, new)
        val plan = SegmentPlanner.planTransition(d, "a", "b")
        val nodes = d.slides.flatMap { it.nodes }.associateBy { it.id }
        return MagicMoveUnmatchedEffects.evaluate(
            transition = t,
            plan = plan,
            tMs = tMs,
            nodesById = nodes::get,
            stageSize = Size(1920f, 1080f),
            density = 1f,
            reducedMotion = reducedMotion,
            colorResolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(d, null)),
        )
    }

    @Test
    fun `unmatched objects play the named exit and enter effects`() {
        val mid = effects(magic, 500f)
        val exit = mid.exits.getValue("old")
        val enter = mid.enters.getValue("new")
        assertTrue(exit.scaleX != 1f || exit.alpha < 1f, "zoom exit at the midpoint: $exit")
        assertTrue(enter.translationX != 0f || enter.translationY != 0f, "move-in enter at the midpoint: $enter")
        assertEquals(setOf("old"), mid.exits.keys)
        assertEquals(setOf("new"), mid.enters.keys)
        // The exit has finished and the enter has landed by the end.
        assertEquals(0f, effects(magic, 1000f).exits.getValue("old").alpha)
        assertTrue(effects(magic, 1000f).enters.getValue("new").isIdentity)
    }

    @Test
    fun `unmatched effects are pure in time`() {
        val times = listOf(0f, 120f, 333f, 500f, 777f, 1000f)
        val forward = times.map { effects(magic, it).let { e -> e.exits to e.enters } }
        val backward = times.reversed().map { effects(magic, it).let { e -> e.exits to e.enters } }.reversed()
        assertEquals(forward, backward)
    }

    @Test
    fun `fading, cutting, reduced motion and unplayable effects fall back to the fade`() {
        assertTrue(effects(magic.copy(unmatchedExit = null, unmatchedEnter = null), 500f).exits.isEmpty())
        assertTrue(effects(magic.copy(fadeUnmatched = false), 500f).exits.isEmpty())
        assertTrue(effects(magic, 500f, reducedMotion = true).enters.isEmpty())
        val content = effects(magic.copy(unmatchedExit = "sparkle"), 500f)
        assertTrue(content.exits.isEmpty() && content.enters.isNotEmpty())
    }

    @Test
    fun `emphasis-only effects keep the fade instead of leaving objects fully visible`() {
        // jiggle (and every emphasis-only effect) is the identity on enter and exit builds, so
        // playing it would show incoming objects from the start and keep outgoing ones to the end.
        val jiggle = magic.copy(unmatchedExit = "jiggle", unmatchedEnter = "pulse")
        val mid = effects(jiggle, 500f)
        assertTrue(mid.exits.isEmpty() && mid.enters.isEmpty(), "falls back to the fade: exits=${mid.exits} enters=${mid.enters}")
        // A supported effect on one side still plays while the other side fades.
        val mixed = effects(magic.copy(unmatchedEnter = "jiggle"), 500f)
        assertEquals(setOf("old"), mixed.exits.keys)
        assertTrue(mixed.enters.isEmpty())
    }

    @Test
    fun `the shared rule matches the kinds each layer effect actually supports`() {
        for ((id, decl) in dev.sebastiano.ciacola.effects.v2.BuildEffects.declarations) {
            if (decl.tier != dev.sebastiano.ciacola.effects.v2.EffectTier.Layer || id == "keyboard") continue
            // Renderer-only effects (e.g. the importer's zoomBig) are not authorable; lint calls them unknown.
            if (dev.sebastiano.ciacola.document.BuildEffectRegistry.Standard.find(id) == null) continue
            val playsInAndOut = decl.supportedKinds.containsAll(
                listOf(dev.sebastiano.ciacola.effects.v2.EffectBuildKind.Enter, dev.sebastiano.ciacola.effects.v2.EffectBuildKind.Exit),
            )
            assertEquals(playsInAndOut, MagicMoveUnmatchedEffects.isPlayable(id), "$id supports ${decl.supportedKinds}")
        }
    }

    @Test
    fun `auto-sized objects use their measured size, else the stage, for size-dependent effects`() {
        // An auto-sized label (no w/h) that only exists on the outgoing slide, flipping out.
        val label = NodeSpec(
            id = "label",
            frame = FrameSpec(x = 200.0, y = 400.0),
            text = dev.sebastiano.ciacola.document.TextPayload(dev.sebastiano.ciacola.document.RichTextValue.Plain("An auto-sized label")),
        )
        val t = magic.copy(unmatchedExit = "flip", unmatchedEnter = null)
        val d = DeckDocument(
            format = CURRENT_DECK_FORMAT_VERSION,
            id = "auto-sized",
            slides = listOf(
                SlideSpec(id = "a", beats = listOf(BeatSpec()), transition = t, nodes = listOf(box("shared", 100.0), label)),
                SlideSpec(id = "b", beats = listOf(BeatSpec()), nodes = listOf(box("shared", 900.0))),
            ),
        )
        val plan = SegmentPlanner.planTransition(d, "a", "b")
        fun distance(measured: androidx.compose.ui.geometry.Size?): Float {
            val e = MagicMoveUnmatchedEffects.evaluate(
                transition = t,
                plan = plan,
                tMs = 500f,
                nodesById = d.slides.flatMap { it.nodes }.associateBy { it.id }::get,
                stageSize = Size(1920f, 1080f),
                density = 1f,
                reducedMotion = false,
                colorResolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(d, null)),
                measuredSizeOf = { id, exiting -> measured.takeIf { id == "label" && exiting } },
            )
            return assertNotNull(e.exits.getValue("label").perspective, "flip turns in 3D").distance
        }
        // The camera stays clear of the layer: 1.5x its largest side, measured or (unmeasured) the stage's.
        assertTrue(distance(androidx.compose.ui.geometry.Size(800f, 120f)) >= 1200f, "measured 800 px wide")
        assertTrue(distance(null) >= 1920f * 1.5f, "falls back to the stage size")
    }

    @Test
    fun `exactly one of two unmatched roots sharing an id owns the stage hooks`() {
        // Different kinds never pair, so "dup" leaves as a shape and arrives as a text.
        val textDup = NodeSpec(
            id = "dup",
            frame = FrameSpec(600.0, 100.0, 200.0, 100.0),
            text = dev.sebastiano.ciacola.document.TextPayload(dev.sebastiano.ciacola.document.RichTextValue.Plain("dup")),
        )
        for ((exit, enter) in listOf("appear" to null, null to "appear")) {
            val t = magic.copy(unmatchedExit = exit, unmatchedEnter = enter)
            val d = DeckDocument(
                format = CURRENT_DECK_FORMAT_VERSION,
                id = "dup-ids",
                slides = listOf(
                    SlideSpec(id = "a", beats = listOf(BeatSpec()), transition = t, nodes = listOf(box("shared", 100.0), box("dup", 600.0))),
                    SlideSpec(id = "b", beats = listOf(BeatSpec()), nodes = listOf(box("shared", 900.0), textDup)),
                ),
            )
            val plan = SegmentPlanner.planTransition(d, "a", "b")
            val exitTrack = plan.tracks.single { it.nodeId == "dup" && it.kind == dev.sebastiano.ciacola.document.TrackKind.TransitionExit }
            val enterTrack = plan.tracks.single { it.nodeId == "dup" && it.kind == dev.sebastiano.ciacola.document.TrackKind.TransitionEnter }
            for (step in 0..20) {
                val tMs = step * 50f
                val effects = MagicMoveUnmatchedEffects.evaluate(
                    transition = t,
                    plan = plan,
                    tMs = tMs,
                    nodesById = { id -> d.slides[0].nodes.firstOrNull { it.id == id } ?: d.slides[1].nodes.firstOrNull { it.id == id } },
                    stageSize = Size(1920f, 1080f),
                    density = 1f,
                    reducedMotion = false,
                    colorResolver = DocumentColorResolver(themeSpec = null, baseTheme = resolveDeckTheme(d, null)),
                )
                // The fade alphas the overlay derives from the plan.
                val (exitOwns, enterOwns) = effects.collidingHookOwners(
                    id = "dup",
                    exitFadeAlpha = 1f - exitTrack.progressAt(tMs).coerceIn(0f, 1f),
                    enterFadeAlpha = enterTrack.progressAt(tMs).coerceIn(0f, 1f),
                    exitOpacity = 1f,
                    enterOpacity = 1f,
                )
                assertTrue(exitOwns != enterOwns, "exit=$exit enter=$enter t=$tMs: exitOwns=$exitOwns enterOwns=$enterOwns")
            }
        }
    }

    @Test
    fun `a node's own magicMove motion directs it even when the transition only fades`() {
        val fade = TransitionSpec(type = TransitionType.MagicMove, durationMs = 1000)
        val rising = box("new", 1200.0).copy(
            magicMove = MagicMoveNodeMotion(
                enter = UnmatchedMotion(effect = "fadeMove", direction = "up", args = mapOf("distance" to JsonPrimitive(200))),
            ),
        )
        val leftward = box("old", 600.0).copy(magicMove = MagicMoveNodeMotion(exit = UnmatchedMotion(effect = "moveIn", direction = "left")))
        val start = effects(fade, 1f, old = leftward, new = rising)
        val enter = start.enters.getValue("new")
        // Rises from below: it starts lower, by the node's own distance, not the default 48.
        assertTrue(enter.translationY > 100f, "fadeMove up starts below its frame: $enter")
        assertEquals(0f, enter.translationX + 0f, 1e-3f)
        val exitMid = effects(fade, 500f, old = leftward, new = rising).exits.getValue("old")
        assertTrue(exitMid.translationX < 0f, "moveIn left leaves towards the left: $exitMid")
        assertTrue(effects(fade, 1000f, old = leftward, new = rising).enters.getValue("new").isIdentity)
    }

    @Test
    fun `a node's own motion overrides the transition's effect and direction for that node only`() {
        val own = box("new", 1200.0).copy(magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "fadeMove", direction = "down")))
        val mid = effects(magic, 1f, new = own)
        assertTrue(mid.enters.getValue("new").translationY < 0f, "fadeMove down starts above: ${mid.enters}")
        // The other side keeps the transition's zoom.
        assertNotNull(mid.exits["old"])
        // Unplayable or wrong-side motion falls back to the transition.
        val bogus = box("new", 1200.0).copy(magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "jiggle"), exit = UnmatchedMotion(effect = "zoom")))
        val fb = effects(magic, 500f, new = bogus).enters.getValue("new")
        assertTrue(fb.translationX != 0f, "falls back to the transition's moveIn: $fb")
        // Reduced motion still fades.
        assertTrue(effects(magic, 500f, reducedMotion = true, new = own).enters.isEmpty())
    }
}
