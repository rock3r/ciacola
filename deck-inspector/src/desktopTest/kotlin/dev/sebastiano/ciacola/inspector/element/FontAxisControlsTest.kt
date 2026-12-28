package dev.sebastiano.ciacola.inspector.element

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.FontAxisCatalog
import dev.sebastiano.ciacola.core.fonts.VariationAxisRange
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorController
import dev.sebastiano.ciacola.inspector.design.DocumentThemeInspectorUi
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class FontAxisControlsTest {

    /** Google Sans' `fvar` axes as the font declares them (name IDs 265-267: Size, Weight, Grade). */
    private val googleSansAxes = listOf(
        VariationAxisRange("opsz", 17f, 18f, 18f, nameId = 265, name = "Size"),
        VariationAxisRange("wght", 400f, 400f, 700f, nameId = 266, name = "Weight"),
        VariationAxisRange("GRAD", -50f, 0f, 200f, nameId = 267, name = "Grade"),
    )

    private val catalog = FontAxisCatalog { family, _ -> if (family == "Google Sans") googleSansAxes else emptyList() }

    @Test
    fun `slider models use human labels, font ranges and defaults and skip hidden axes`() {
        val axes = googleSansAxes + VariationAxisRange("XTRA", 300f, 400f, 500f, flags = VariationAxisRange.HIDDEN_AXIS_FLAG)
        val models = fontAxisSliderModels(axes, values = mapOf("GRAD" to 120.0, "wght" to 900.0), modifiedTags = setOf("GRAD"))

        assertEquals(listOf("Optical size", "Weight", "Grade"), models.map { it.label })
        assertEquals(listOf(18.0, 700.0, 120.0), models.map { it.value }, "Missing axes show the default; values clamp to the range")
        assertEquals(listOf(false, false, true), models.map { it.modified })
        assertEquals(listOf(2, 0, 0), models.map { it.decimals })
        assertEquals(17f..18f, models[0].range)
        assertEquals(17.5, models[0].snap(17.4999f))
        assertEquals(-50.0, models[2].snap(-80f))
        assertTrue(models.none { "GRAD" in it.tooltip || "wght" in it.tooltip || "opsz" in it.tooltip }, "No OpenType tag in a tooltip (#180)")
        assertTrue(models[2].tooltip.contains("200"), "The tooltip still gives the range: ${models[2].tooltip}")
    }

    @Test
    fun `theme Type section shows the role face's axes and commits one undo step per drag`() = runComposeUiTest {
        val store = DeckDocumentStore(
            themeDoc(TextStyleOverride(font = "Google Sans", size = 60.0)),
            initialLoad = DeckLoadState.Loaded,
        )
        val controller = DocumentThemeInspectorController(store).apply {
            fontAxisCatalog = catalog
            selectedTypographyRole = "title"
        }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1400.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithText("Optical size", useUnmergedTree = true).assertExists()
        onNodeWithText("Grade", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-theme-typo-weight", useUnmergedTree = true).assertDoesNotExist()

        onNodeWithTag("ciacola-doc-theme-typo-axis-GRAD-slider", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.SetProgress) { it(150f) }
        waitForIdle()
        runOnIdle { if (controller.hasActiveTransaction) controller.commitGesture() }

        val grad = store.document.themes.getValue("dark").typography.getValue("title").axes["GRAD"]
        assertNotNull(grad)
        assertTrue(grad in 140.0..160.0, "Expected GRAD near 150, got $grad")
        runOnIdle { store.undo() }
        assertTrue(store.document.themes.getValue("dark").typography.getValue("title").axes.isEmpty())
        assertFalse(store.canUndo, "One drag must be one undo step")
    }

    @Test
    fun `a theme axis dragged away and back in one drag stays unset`() {
        val store = DeckDocumentStore(
            themeDoc(TextStyleOverride(font = "Google Sans", weight = 500)),
            initialLoad = DeckLoadState.Loaded,
        )
        val controller = DocumentThemeInspectorController(store).apply { fontAxisCatalog = catalog }
        fun drag(tag: String, vararg values: Double) {
            controller.beginGesture("Adjust")
            for (value in values) controller.updateTypographyRole("title", useActiveGesture = true) { it.copy(axes = it.axes + (tag to value)) }
            controller.commitGesture()
        }
        fun axes() = store.document.themes.getValue("dark").typography.getValue("title").axes

        drag("GRAD", 120.0, 0.0) // The font's default.
        drag("wght", 640.0, 500.0) // The weight of the role.
        assertEquals(emptyMap(), axes())
        assertFalse(store.canUndo, "nothing changed, so there is nothing to undo")

        drag("GRAD", 120.0)
        assertEquals(mapOf("GRAD" to 120.0), axes())
    }

    @Test
    fun `theme Type section shows no axis controls for a static font`() = runComposeUiTest {
        val store = DeckDocumentStore(
            themeDoc(TextStyleOverride(font = "Static Sans")),
            initialLoad = DeckLoadState.Loaded,
        )
        val controller = DocumentThemeInspectorController(store).apply {
            fontAxisCatalog = catalog
            selectedTypographyRole = "title"
        }
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 1400.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-typography-section", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-theme-typo-axes", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-theme-typo-weight", useUnmergedTree = true).assertExists()
    }

    @Test
    fun `design Text section edits node axes and resets them`() = runComposeUiTest {
        val doc = arrangeTestDocument().let { d ->
            d.copy(
                slides = d.slides.map { slide ->
                    slide.copy(nodes = slide.nodes.map { n -> if (n.id == "a") n.copy(text = n.text?.copy(font = "Google Sans")) else n })
                },
            )
        }
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply { fontAxisCatalog = catalog }
        c.selectLocation("s1", 0)
        c.selectNode("a")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-text-axes", useUnmergedTree = true).assertExists()
        // The Weight axis slider replaces the weight picker, so the two never disagree.
        onNodeWithTag("ciacola-doc-text-weight-dropdown", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-text-axis-wght-slider", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.SetProgress) { it(650f) }
        waitForIdle()
        runOnIdle { if (c.hasActiveTransaction) c.commitGesture() }

        fun nodeAxes() = store.document.slides.first().nodes.first { it.id == "a" }.text?.axes.orEmpty()
        val wght = nodeAxes()["wght"]
        assertNotNull(wght)
        assertTrue(wght in 640.0..660.0, "Expected wght near 650, got $wght")

        // The Text section sits below the test window's visible area, so trigger the dot's click through semantics.
        onNodeWithTag("ciacola-doc-text-axis-wght-modified-dot", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertFalse("wght" in nodeAxes(), "Reset removes the node's own coordinate")
    }

    @Test
    fun `an axis with different values shows Mixed, and a drag reaches only the texts whose font has it`() = runComposeUiTest {
        fun text(id: String, font: String, vararg axes: Pair<String, Double>) = NodeSpec(
            id = id,
            frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
            text = TextPayload(value = RichTextValue.Plain(id), font = font, axes = mapOf(*axes)),
        )
        val doc = DeckDocument(
            id = "mixed-axes",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    nodes = listOf(text("light", "Google Sans", "GRAD" to 10.0), text("heavy", "Google Sans", "GRAD" to 90.0), text("static", "Static Sans")),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply { fontAxisCatalog = catalog }
        c.selectLocation("s1", 0)
        c.selectNodes(setOf("light", "heavy", "static"), primaryId = "light")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-text-axis-GRAD-value").assertTextEquals("Mixed")

        onNodeWithTag("ciacola-doc-text-axis-GRAD-slider", useUnmergedTree = true)
            .performSemanticsAction(SemanticsActions.SetProgress) { it(150f) }
        waitForIdle()
        runOnIdle { if (c.hasActiveTransaction) c.commitGesture() }
        fun grades() = store.document.slides.single().nodes.map { it.text?.axes?.get("GRAD") }
        val (light, heavy, static) = grades()
        assertNotNull(light)
        assertTrue(light in 140.0..160.0, "Expected GRAD near 150, got $light")
        assertEquals(light, heavy, "the drag reaches every text whose font has the axis")
        assertEquals(null, static, "a font without the axis gets no value")
        runOnIdle { store.undo() }
        assertEquals(listOf(10.0, 90.0, null), grades(), "one drag is one undo step")
    }

    @Test
    fun `a text axis dragged away and back in one drag stays unset`() = runComposeUiTest {
        val text = NodeSpec(
            id = "text",
            frame = FrameSpec(x = 100.0, y = 100.0, w = 800.0, h = 200.0),
            text = TextPayload(value = RichTextValue.Plain("Text"), font = "Google Sans", weight = 400),
        )
        val doc = themeDoc(TextStyleOverride()).let { d -> d.copy(slides = listOf(SlideSpec(id = "s1", nodes = listOf(text)))) }
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val c = DocumentElementInspectorController(store).apply { fontAxisCatalog = catalog }
        c.selectLocation("s1", 0)
        c.selectNode("text")
        setContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(380.dp, 3000.dp)) { DocumentElementInspectorUi(controller = c, onCopyText = { true }) }
            }
        }
        waitForIdle()
        fun axes() = store.document.slides.single().nodes.single().text?.axes
        val slider = onNodeWithTag("ciacola-doc-text-axis-wght-slider", useUnmergedTree = true).performScrollTo()
        // The text's weight is the left end of the slider.
        slider.performTouchInput {
            down(centerLeft)
            repeat(4) { moveBy(Offset(width * 0.15f, 0f), delayMillis = 16L) }
        }
        waitForIdle()
        assertTrue(axes()?.get("wght") ?: 0.0 > 500.0, "the drag moves the axis: ${axes()}")
        slider.performTouchInput {
            repeat(5) { moveBy(Offset(-width * 0.15f, 0f), delayMillis = 16L) }
            up()
        }
        waitForIdle()
        assertFalse(store.hasOpenTransaction, "the drag ended")
        assertEquals(emptyMap(), axes())
        assertFalse(store.canUndo, "nothing changed, so there is no undo step")
    }

    private fun themeDoc(title: TextStyleOverride) = DeckDocument(
        id = "axes-doc",
        title = "Axes",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("title" to title))),
        slides = listOf(SlideSpec(id = "s1")),
    )

    @Test
    fun `the Weight slider of bold text shows its weight and not the role's axis`() {
        val role = TextStyleOverride(font = "Google Sans", axes = mapOf("wght" to 450.0, "GRAD" to 50.0))
        val text = TextPayload(value = RichTextValue.Plain("Title"), style = "title")
        assertEquals(mapOf("wght" to 450.0, "GRAD" to 50.0), textAxisValues(text, role))
        assertEquals(mapOf("wght" to 700.0, "GRAD" to 50.0), textAxisValues(text.copy(weight = 700), role))
        assertEquals(
            mapOf("wght" to 500.0, "GRAD" to 50.0),
            textAxisValues(text.copy(weight = 700, axes = mapOf("wght" to 500.0)), role),
        )
    }
}
