package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The effect picker of a Change checks axis effects against the element before the Change, because
 * the picked effect replaces the Change and drops its patch (#486). Effect builds keep the check they had.
 */
class ReplaceChangeAvailabilityTest {

    private val wght = VariationAxisRange(tag = "wght", minValue = 100f, defaultValue = 400f, maxValue = 900f)

    /** Only "Variable Sans" declares a weight axis; every other family is static. */
    private val catalog = FontAxisCatalog { family, _ -> if (family == VARIABLE) listOf(wght) else emptyList() }

    private fun textNode(font: String, vararg builds: Build) = NodeSpec(
        id = "t",
        frame = FrameSpec(x = 0.0, y = 0.0, w = 400.0, h = 100.0),
        text = TextPayload(RichTextValue.Plain("Hello"), font = font),
        builds = builds.toList(),
    )

    private fun fontChange(font: String) = Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("font", font) }) })

    private fun weightPulseBlocked(node: NodeSpec, buildIndex: Int): Boolean {
        val doc = TimelineFixtures.deck()
        val effects = TimelineFixtures.controller(doc).effects.all
        val reasons = EffectAvailability.reasons(
            doc = doc,
            themeName = null,
            node = EffectAvailability.nodeForPicker(node, buildIndex),
            effects = effects,
            catalog = catalog,
        )
        return WEIGHT_PULSE in reasons
    }

    @Test
    fun replacingAChangeToAVariableFontDoesNotOfferAnAxisEffectTheStaticFontBeforeItCannotPlay() {
        val node = textNode(STATIC, fontChange(VARIABLE))
        assertTrue(weightPulseBlocked(node, 0), "the effect would play on the static font, so Weight pulse stays off")
    }

    @Test
    fun replacingAChangeToAStaticFontOffersTheAxisEffectsTheVariableFontBeforeItCanPlay() {
        val node = textNode(VARIABLE, fontChange(STATIC))
        assertFalse(weightPulseBlocked(node, 0), "the effect would play on the variable font, so Weight pulse is on")
    }

    @Test
    fun anEffectBuildIsStillCheckedAsTheElementStandsAtThatBuild() {
        // An earlier Change switches to the variable font; the later emphasis plays on it.
        val node = textNode(STATIC, fontChange(VARIABLE), Build.Emphasis(beat = 2, effect = "pulse"))
        assertFalse(weightPulseBlocked(node, 1))
        val reverse = textNode(VARIABLE, fontChange(STATIC), Build.Emphasis(beat = 2, effect = "pulse"))
        assertTrue(weightPulseBlocked(reverse, 1))
    }

    private companion object {
        const val VARIABLE = "Variable Sans"
        const val STATIC = "Static Serif"
        const val WEIGHT_PULSE = "weightPulse"
    }
}
