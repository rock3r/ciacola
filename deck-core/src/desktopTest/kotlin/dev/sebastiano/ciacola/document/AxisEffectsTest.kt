package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.ClasspathFontResourceLoader
import dev.sebastiano.ciacola.core.fonts.DeckFontResolver
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.SystemFontLookup
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import java.io.File
import kotlinx.serialization.json.JsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Axis effects (`axisWave`, `axisRise`, `weightPulse`) are only offered on text whose every face has
 * the axis they drive, and builds that use them on static fonts get a lint warning.
 */
class AxisEffectsTest {

    private val wght = VariationAxisRange(tag = "wght", minValue = 100f, defaultValue = 400f, maxValue = 900f)
    private val wdth = VariationAxisRange(tag = "wdth", minValue = 75f, defaultValue = 100f, maxValue = 125f)

    /** "Var" has `wght` and `wdth`, "Narrow" only `wdth`, every other family is static. */
    private val catalog = FontAxisCatalog { family, _ ->
        when (family) {
            "Var" -> listOf(wght, wdth)
            "Narrow" -> listOf(wdth)
            else -> emptyList()
        }
    }

    private fun textNode(font: String?, runs: List<TextRun>? = null, builds: List<Build> = emptyList()) = NodeSpec(
        id = "title",
        frame = FrameSpec(x = 100.0, y = 100.0, w = 1200.0, h = 200.0),
        text = TextPayload(value = runs?.let { RichTextValue.Runs(it) } ?: RichTextValue.Plain("Hello"), font = font),
        builds = builds,
    )

    @Test
    fun `axis effects need an axis and other effects need none`() {
        assertEquals("wght", AxisEffects.requiredAxis(MotionPresetDeclarations.AXIS_WAVE))
        assertEquals("wght", AxisEffects.requiredAxis(MotionPresetDeclarations.AXIS_RISE))
        assertEquals("wght", AxisEffects.requiredAxis(EmphasisPresetDeclarations.WEIGHT_PULSE))
        assertEquals("wdth", AxisEffects.requiredAxis(EmphasisPresetDeclarations.WEIGHT_PULSE, mapOf("axis" to JsonPrimitive("wdth"))))
        // A malformed axis argument falls back to the default, as the renderer does.
        assertEquals("wght", AxisEffects.requiredAxis(MotionPresetDeclarations.AXIS_WAVE, mapOf("axis" to JsonPrimitive("bad tag"))))
        assertNull(AxisEffects.requiredAxis(EmphasisPresetDeclarations.BOUNCE))
        assertNull(AxisEffects.requiredAxis("fade"))
        assertNull(AxisEffects.requiredAxis(null))
    }

    @Test
    fun `an axis effect is available only when the face has the axis`() {
        for (id in AxisEffects.IDS) {
            assertNull(AxisEffects.unavailableReason(id, listOf("Var" to false), catalog), id)
            assertEquals(AxisEffects.UNAVAILABLE_REASON, AxisEffects.unavailableReason(id, listOf("Static" to false), catalog), id)
            assertEquals(AxisEffects.UNAVAILABLE_REASON, AxisEffects.unavailableReason(id, listOf("Narrow" to false), catalog), id)
            assertEquals(AxisEffects.UNAVAILABLE_REASON, AxisEffects.unavailableReason(id, emptyList(), catalog), id)
        }
        // The rule follows the axis the effect drives.
        val wdthArgs = mapOf("axis" to JsonPrimitive("wdth"))
        assertNull(AxisEffects.unavailableReason(EmphasisPresetDeclarations.WEIGHT_PULSE, listOf("Narrow" to false), catalog, wdthArgs))
        // Effects without an axis are always available, even on static fonts.
        assertNull(AxisEffects.unavailableReason(EmphasisPresetDeclarations.BOUNCE, listOf("Static" to false), catalog))
        assertEquals("only for variable fonts", AxisEffects.UNAVAILABLE_REASON)
    }

    @Test
    fun `a lenient answer needs one face that can have the axis`() {
        val partial = object : FontAxisCatalog {
            override fun axesFor(familyName: String?, italic: Boolean) = knownAxesFor(familyName, italic).orEmpty()
            override fun knownAxesFor(familyName: String?, italic: Boolean) = emptyList<VariationAxisRange>().takeIf { familyName == "Static" }
        }
        val pulse = EmphasisPresetDeclarations.WEIGHT_PULSE
        val unknown = listOf<Pair<String?, Boolean>>("Unknown" to false)
        val static = listOf<Pair<String?, Boolean>>("Static" to false)
        assertEquals(AxisEffects.UNAVAILABLE_REASON, AxisEffects.unavailableReason(pulse, unknown, partial))
        assertNull(AxisEffects.unavailableReason(pulse, unknown, partial, lenient = true))
        assertEquals(AxisEffects.UNAVAILABLE_REASON, AxisEffects.unavailableReason(pulse, static, partial, lenient = true))
        assertNull(AxisEffects.unavailableReason(pulse, unknown + static, partial, lenient = true))
    }

    @Test
    fun `mixed text is available only when every face has the axis`() {
        val mixed = textNode(font = "Var", runs = listOf(TextRun(text = "Var "), TextRun(text = "static", font = "Static")))
        val faces = AxisEffects.textFaces(mixed, theme = null)
        assertEquals(listOf("Var" to false, "Static" to false), faces)
        assertEquals(AxisEffects.UNAVAILABLE_REASON, AxisEffects.unavailableReason(MotionPresetDeclarations.AXIS_WAVE, faces, catalog))

        val allVariable = textNode(font = "Static", runs = listOf(TextRun(text = "a", font = "Var"), TextRun(text = "b", font = "Var")))
        assertNull(AxisEffects.unavailableReason(MotionPresetDeclarations.AXIS_WAVE, AxisEffects.textFaces(allVariable, null), catalog))
    }

    @Test
    fun `text faces follow the theme role when the node sets no font`() {
        val theme = DeckThemeSpec(preset = "stageDark", typography = mapOf("title" to TextStyleOverride(font = "Var", italic = true)))
        val node = NodeSpec(
            id = "t",
            frame = FrameSpec(x = 0.0, y = 0.0, w = 100.0, h = 100.0),
            text = TextPayload(value = RichTextValue.Plain("Hi"), style = "title"),
        )
        assertEquals(listOf("Var" to true), AxisEffects.textFaces(node, theme))
        assertEquals(emptyList(), AxisEffects.textFaces(node.copy(text = null), theme))
    }

    private fun resolverFor(document: DeckDocument): DeckFontResolver {
        val fontsDir = listOf(File("deck/src/desktopMain/resources/fonts"), File("../deck/src/desktopMain/resources/fonts"))
            .first { it.isDirectory }
        return DeckFontResolver(
            declarations = document.fonts,
            resourceLoader = ClasspathFontResourceLoader(fallbackDirectories = listOf(fontsDir)),
            systemFontLookup = SystemFontLookup { null },
        )
    }

    private fun deckWith(vararg nodes: NodeSpec) = DeckDocument(
        format = CURRENT_DECK_FORMAT_VERSION,
        id = "axis-effects",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        fonts = listOf(BundledFontCatalog.Fredoka) + BundledFontCatalog.Inter,
        slides = listOf(SlideSpec(id = "s0", nodes = nodes.toList())),
    )

    private fun emphasis(effect: String) = Build.Emphasis(beat = 1, effect = effect)

    @Test
    fun `lint warns about axis effects on static fonts and keeps quiet on variable ones`() {
        val variable = textNode(font = "Fredoka", builds = listOf(emphasis(MotionPresetDeclarations.AXIS_WAVE))).copy(id = "variable")
        val static = textNode(font = "Inter", builds = listOf(emphasis(EmphasisPresetDeclarations.WEIGHT_PULSE))).copy(id = "static")
        val mixed = textNode(
            font = "Fredoka",
            runs = listOf(TextRun(text = "Fredoka "), TextRun(text = "Inter", font = "Inter")),
            builds = listOf(emphasis(MotionPresetDeclarations.AXIS_WAVE)),
        ).copy(id = "mixed")
        val unrelated = textNode(font = "Inter", builds = listOf(emphasis(EmphasisPresetDeclarations.BOUNCE))).copy(id = "unrelated")
        val doc = deckWith(variable, static, mixed, unrelated)

        assertTrue(DeckFontAxisLint.usesAxisEffects(doc))
        val issues = DeckFontAxisLint.validateAxisEffects(doc, resolverFor(doc))
        assertEquals(listOf("s0/static", "s0/mixed"), issues.map { it.address })
        assertTrue(issues.all { it.code == DeckFontAxisLint.CODE_AXIS_EFFECT_STATIC_FONT && it.severity == IssueSeverity.LintWarning })
    }

    @Test
    fun `the lint says that the text does not move only when nothing but the axis would move it`() {
        val rotation = mapOf(MotionChannelNames.ROTATION to MotionChannelSpec(from = -10.0, to = 0.0))
        val axes = listOf("wght", "wdth").associate { MotionChannelNames.axis(it) to MotionChannelSpec(from = -10.0, to = 0.0) }
        fun messageOf(build: Build): String {
            val doc = deckWith(textNode(font = "Inter", builds = listOf(build)))
            return DeckFontAxisLint.validateAxisEffects(doc, resolverFor(doc)).single().message
        }
        val moving = listOf(
            Build.Enter(beat = 1, effect = MotionPresetDeclarations.AXIS_RISE),
            Build.Exit(beat = 1, effect = MotionPresetDeclarations.AXIS_RISE),
            emphasis(EmphasisPresetDeclarations.WEIGHT_PULSE).copy(channels = rotation),
        )
        for (build in moving) {
            val message = messageOf(build)
            assertFalse("does not move" in message, message)
            assertTrue("only the rest of the animation plays" in message, message)
        }
        val still = listOf(
            emphasis(MotionPresetDeclarations.AXIS_WAVE),
            emphasis(EmphasisPresetDeclarations.WEIGHT_PULSE),
            emphasis(EmphasisPresetDeclarations.WEIGHT_PULSE).copy(channels = axes),
        )
        for (build in still) assertTrue("so the text does not move" in messageOf(build), messageOf(build))
    }

    @Test
    fun `lint warns about axis effects when the deck declares no fonts`() {
        val doc = deckWith(textNode(font = null, builds = listOf(emphasis(MotionPresetDeclarations.AXIS_RISE)))).copy(fonts = emptyList())
        val issues = DeckFontAxisLint.validateAxisEffects(doc, resolver = null)
        assertEquals(1, issues.size)
    }

    @Test
    fun `decks without axis effects are not checked`() {
        val doc = deckWith(textNode(font = "Inter", builds = listOf(emphasis(EmphasisPresetDeclarations.SWING))))
        assertFalse(DeckFontAxisLint.usesAxisEffects(doc))
        assertEquals(emptyList(), DeckFontAxisLint.validateAxisEffects(doc, resolverFor(doc)))
    }
}
