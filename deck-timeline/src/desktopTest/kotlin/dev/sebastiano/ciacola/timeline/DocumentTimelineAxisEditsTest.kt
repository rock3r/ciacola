package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class DocumentTimelineAxisEditsTest {

    private fun doc(builds: List<Build>) = DeckDocument(
        id = "axes",
        title = "Axes",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                typography = mapOf("title" to TextStyleOverride(font = "Roboto", weight = 700, axes = mapOf("GRAD" to -10.0))),
            ),
        ),
        slides = listOf(
            SlideSpec(
                id = "s1",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "t",
                        text = TextPayload(value = RichTextValue.Plain("Axes"), style = "title", axes = mapOf("wdth" to 100.0)),
                        builds = builds,
                    ),
                ),
            ),
        ),
    )

    private fun node(d: DeckDocument) = d.slides.single().nodes.single()

    /** The coordinates the Axis targets section shows for change [buildIndex] of [node]. */
    private fun axesAt(d: DeckDocument, node: NodeSpec, buildIndex: Int): Map<String, Double> =
        DocumentTimelineAxisEdits.drawnAxes(d, "dark", DocumentTimelineAxisEdits.nodeAtBuild(node, buildIndex))

    @Test
    fun `change targets are set, read back and removed without leaving empty objects`() {
        val start = doc(listOf(Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) })))
        val withTarget = DocumentTimelineAxisEdits.setChangeAxisTarget(start, "s1", "t", 0, "wdth", 75.0)
        val change = node(withTarget).builds.single() as Build.Change
        assertEquals(buildJsonObject { put("axes", buildJsonObject { put("wdth", 75.0) }) }, change.set["text"])
        assertTrue(DocumentTimelineAxisEdits.setsAxis(change, "wdth"))
        assertFalse(DocumentTimelineAxisEdits.setsAxis(change, "wght"))
        assertEquals(JsonPrimitive(0.5), change.set["opacity"], "Other patch keys survive")

        val cleared = DocumentTimelineAxisEdits.setChangeAxisTarget(withTarget, "s1", "t", 0, "wdth", null)
        val clearedSet = (node(cleared).builds.single() as Build.Change).set
        assertEquals(setOf("opacity"), clearedSet.keys, "Removing the last target drops text.axes and text")
    }

    @Test
    fun `coordinates at a change merge weight, role axes, node axes and the patches up to it`() {
        val first = Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("axes", buildJsonObject { put("wdth", 80.0) }) }) })
        val second = Build.Change(beat = 2, set = buildJsonObject { put("text", buildJsonObject { put("axes", buildJsonObject { put("wght", 300.0) }) }) })
        val d = doc(listOf(first, second))
        assertEquals("Roboto" to false, DocumentTimelineAxisEdits.textFace(d, null, node(d)))
        assertEquals(
            mapOf("wght" to 700.0, "GRAD" to -10.0, "wdth" to 80.0),
            axesAt(d, node(d), buildIndex = 0),
        )
        assertEquals(
            mapOf("wght" to 300.0, "GRAD" to -10.0, "wdth" to 80.0),
            axesAt(d, node(d), buildIndex = 1),
        )
    }

    @Test
    fun `a role without an explicit weight contributes its default weight`() {
        val change = Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) })
        val d = doc(listOf(change)).let { base ->
            base.copy(themes = mapOf("dark" to DeckThemeSpec(typography = mapOf("title" to TextStyleOverride(font = "Roboto")))))
        }
        // The default `title` role is bold; untitled text takes the `body` role's regular weight.
        assertEquals(mapOf("wght" to 700.0, "wdth" to 100.0), axesAt(d, node(d), buildIndex = 0))
        val body = node(d).let { it.copy(text = it.text!!.copy(style = null)) }
        assertEquals(mapOf("wght" to 400.0, "wdth" to 100.0), axesAt(d, body, buildIndex = 0))
    }

    @Test
    fun `the face comes from the node as it stands at the selected build`() {
        val switchFont = Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("font", "Fredoka") }) })
        val wave = Build.Emphasis(beat = 2, effect = "axisWave")
        val d = doc(listOf(switchFont, wave))
        assertEquals("Roboto" to false, DocumentTimelineAxisEdits.textFace(d, "dark", node(d)))
        // A change build's targets apply to the face its own patch sets; later builds see it too.
        assertEquals("Fredoka" to false, DocumentTimelineAxisEdits.textFace(d, "dark", DocumentTimelineAxisEdits.nodeAtBuild(node(d), 0)))
        assertEquals("Fredoka" to false, DocumentTimelineAxisEdits.textFace(d, "dark", DocumentTimelineAxisEdits.nodeAtBuild(node(d), 1)))
    }

    @Test
    fun `axis preset arguments read declared defaults and write per build`() {
        val wave = Build.Emphasis(beat = 1, effect = "axisWave")
        val d = doc(listOf(wave))
        assertTrue(DocumentTimelineAxisEdits.isAxisPreset("axisWave"))
        assertTrue(DocumentTimelineAxisEdits.isAxisPreset("axisRise"))
        assertEquals(listOf("amplitude", "offset"), DocumentTimelineAxisEdits.axisUnitArgs("axisWave"))
        assertEquals(listOf("axisFrom"), DocumentTimelineAxisEdits.axisUnitArgs("axisRise"))
        assertEquals(listOf("Swing", "Bias"), DocumentTimelineAxisEdits.axisUnitArgs("axisWave").map(DocumentTimelineAxisEdits::axisUnitArgLabel))
        assertEquals("wght", DocumentTimelineAxisEdits.presetAxis(wave))
        assertEquals(200.0, DocumentTimelineAxisEdits.numericArg(wave, "amplitude"))

        val edited = DocumentTimelineAxisEdits.setEffectArg(d, "s1", "t", 0, "axis", JsonPrimitive("wdth"))
            .let { DocumentTimelineAxisEdits.setEffectArg(it, "s1", "t", 0, "amplitude", JsonPrimitive(25.0)) }
        val build = node(edited).builds.single()
        assertEquals("wdth", DocumentTimelineAxisEdits.presetAxis(build))
        assertEquals(25.0, DocumentTimelineAxisEdits.numericArg(build, "amplitude"))

        val reset = DocumentTimelineAxisEdits.setEffectArg(edited, "s1", "t", 0, "amplitude", null)
        assertEquals(200.0, DocumentTimelineAxisEdits.numericArg(node(reset).builds.single(), "amplitude"))

        val wdth = VariationAxisRange("wdth", 75f, 100f, 100f)
        assertEquals(-25f..25f, DocumentTimelineAxisEdits.axisUnitRange(wdth))
    }

    @Test
    fun `colour preset arguments accept hex or theme tokens and write per build`() {
        val pulse = Build.Emphasis(beat = 1, effect = "colorPulse")
        assertEquals(listOf("color"), DocumentTimelineTintEdits.colorArgs(pulse).map { it.name })
        assertEquals(emptyList(), DocumentTimelineTintEdits.colorArgs(Build.Emphasis(beat = 1, effect = "wave")))
        assertEquals("#FF9F0A", DocumentTimelineTintEdits.normalize(" #ff9f0a "))
        assertEquals("accent", DocumentTimelineTintEdits.normalize("accent"))
        assertEquals(null, DocumentTimelineTintEdits.normalize("#12"))
        assertEquals(null, DocumentTimelineTintEdits.normalize("not a colour"))
        // Tokens are bare names, as everywhere else in the deck; an "@" prefix would not resolve.
        assertEquals(null, DocumentTimelineTintEdits.normalize("@secondary"))

        val edited = DocumentTimelineAxisEdits.setEffectArg(doc(listOf(pulse)), "s1", "t", 0, "color", JsonPrimitive("#22C55E"))
        assertEquals(JsonPrimitive("#22C55E"), (node(edited).builds.single() as Build.Emphasis).args["color"])
    }

    @Test
    fun `axis slider tooltips describe the range without the OpenType tag`() {
        // The row label already names the axis; the raw tag (`wght`) is not author vocabulary (#180).
        assertEquals("From 100 to 900, default 400", axisSliderTooltip(null, "100", "900", "400"))
        assertEquals("How bold the letters are. From 100 to 900, default 400", axisSliderTooltip("How bold the letters are", "100", "900", "400"))
    }

    @Test
    fun `a node with its own weight starts from it and not from the role's weight axis`() {
        val d = doc(listOf(Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) }))).let { base ->
            val role = TextStyleOverride(font = "Roboto", axes = mapOf("wght" to 300.0))
            base.copy(themes = mapOf("dark" to DeckThemeSpec(typography = mapOf("title" to role))))
        }
        assertEquals(mapOf("wght" to 300.0, "wdth" to 100.0), axesAt(d, node(d), buildIndex = 0))
        val bold = node(d).let { it.copy(text = it.text!!.copy(weight = 700)) }
        assertEquals(mapOf("wght" to 700.0, "wdth" to 100.0), axesAt(d, bold, buildIndex = 0))
    }

    @Test
    fun `a weight set by the change is the drawn weight, and reset removes it with the axis`() {
        // Bold on a step of an element with a weight axis of its own: the null takes that axis away.
        val text = buildJsonObject {
            put("weight", 300)
            put("italic", true)
            put("axes", buildJsonObject { put("wght", JsonNull) })
        }
        val start = doc(listOf(Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5); put("text", text) })))
        val d = start.copy(
            slides = start.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { it.copy(text = it.text!!.copy(axes = mapOf("wght" to 650.0))) })
            },
        )
        assertEquals(300.0, axesAt(d, node(d), buildIndex = 0)["wght"])
        assertTrue(DocumentTimelineAxisEdits.setsAxis(node(d).builds.single() as Build.Change, "wght"))
        assertFalse(DocumentTimelineAxisEdits.setsAxis(node(d).builds.single() as Build.Change, "wdth"))

        val reset = DocumentTimelineAxisEdits.setChangeAxisTarget(d, "s1", "t", 0, "wght", null)
        val set = (node(reset).builds.single() as Build.Change).set
        assertEquals(buildJsonObject { put("italic", true) }, set["text"], "the other text changes stay")
        assertEquals(JsonPrimitive(0.5), set["opacity"])
        assertEquals(650.0, axesAt(reset, node(reset), buildIndex = 0)["wght"], "the element's own weight is back")
    }

    @Test
    fun `a weight axis replaces the change's weight, and another axis leaves it`() {
        val bold = doc(listOf(Build.Change(beat = 1, set = buildJsonObject { put("text", buildJsonObject { put("weight", 300) }) })))

        val weight = DocumentTimelineAxisEdits.setChangeAxisTarget(bold, "s1", "t", 0, "wght", 550.0)
        assertEquals(
            buildJsonObject { put("axes", buildJsonObject { put("wght", 550.0) }) },
            (node(weight).builds.single() as Build.Change).set["text"],
        )

        val width = DocumentTimelineAxisEdits.setChangeAxisTarget(bold, "s1", "t", 0, "wdth", 80.0)
        assertEquals(JsonPrimitive(300), ((node(width).builds.single() as Build.Change).set["text"] as JsonObject)["weight"])
    }
}
