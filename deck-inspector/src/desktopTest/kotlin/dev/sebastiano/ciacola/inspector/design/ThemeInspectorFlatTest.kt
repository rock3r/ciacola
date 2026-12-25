package dev.sebastiano.ciacola.inspector.design

import dev.sebastiano.ciacola.inspector.element.setKeymapContent

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.WipeShape
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class ThemeInspectorFlatTest {

    private fun doc(themes: Map<String, DeckThemeSpec>) = DeckDocument(
        id = "theme-doc",
        title = "Theme",
        defaultTheme = themes.keys.first(),
        themes = themes,
        slides = listOf(SlideSpec(id = "s1")),
    )

    @Test
    fun readableTokenAndCurveNames() {
        assertEquals("Elevated Surface", humanizeTokenKey("elevatedSurface"))
        assertEquals("On Accent", humanizeTokenKey("onAccent"))
        assertEquals("Standard", curveDisplayName(Curve.Preset("fastOutSlowIn")))
        assertEquals("Standard", curveDisplayName(null))
        assertEquals("Ease in-out", curveDisplayName(Curve.Bezier(0.42, 0.0, 0.58, 1.0)))
        assertEquals("Linear", curveDisplayName(Curve.Linear))
        assertEquals("Spring", curveDisplayName(Curve.Spring(0.8, 380.0)))
        assertEquals("Custom", curveDisplayName(Curve.Bezier(0.11, 0.22, 0.33, 0.44)))
        assertEquals(listOf("Standard", "Ease in-out", "Ease out", "Linear", "Spring"), THEME_CURVE_CHOICES.map(::curveDisplayName))
        assertEquals("Dark", themePresetLabel("stageDark"))
        assertEquals("Light", themePresetLabel("keynoteLight"))
    }

    @Test
    fun flatThemeEditorHasNoDuplicateUndoAndHumanizedLabels() = runComposeUiTest {
        val store = DeckDocumentStore(
            doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark", motion = ThemeMotionDefaults(curve = Curve.Bezier(0.42, 0.0, 0.58, 1.0))))),
            initialLoad = DeckLoadState.Loaded,
        )
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-undo", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithText("Elevated Surface", useUnmergedTree = true).assertExists()
        onAllNodesWithText("elevatedSurface", useUnmergedTree = true).assertCountEquals(0)
        // Single theme: the base Dark/Light row is shown (no selector can switch it).
        onNodeWithTag("ciacola-doc-theme-preset-stageDark", useUnmergedTree = true).assertExists()

        onNodeWithTag("ciacola-doc-theme-tab-motion", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-motion-section", useUnmergedTree = true).assertExists()
        onNodeWithText("Ease in-out", useUnmergedTree = true).assertExists()
        onAllNodesWithText("Bezier", substring = true, useUnmergedTree = true).assertCountEquals(0)
    }

    @Test
    fun anotherDefaultTransitionDropsTheOptionsThatOnlyTheOldOnePlays() = runComposeUiTest {
        val bars = TransitionSpec(type = TransitionType.Wipe, direction = "up", durationMs = 700, shape = WipeShape.Bars, count = 12)
        val store = DeckDocumentStore(
            doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark", motion = ThemeMotionDefaults(transition = bars)))),
            initialLoad = DeckLoadState.Loaded,
        )
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentThemeInspectorUi(controller = DocumentThemeInspectorController(store)) }
            }
        }
        onNodeWithTag("ciacola-doc-theme-tab-motion", useUnmergedTree = true).performClick()
        waitForIdle()
        fun pick(name: String): TransitionSpec? {
            onNodeWithTag("ciacola-doc-theme-motion-transition", useUnmergedTree = true).performClick()
            waitForIdle()
            onNodeWithText(name, useUnmergedTree = true).performClick()
            waitForIdle()
            return store.document.themes.getValue("dark").motion?.transition
        }

        // A push moves in a direction too, so that stays; only a wipe has a shape and bars.
        assertEquals(TransitionSpec(type = TransitionType.Push, direction = "up", durationMs = 700), pick("Push"))
        assertEquals(TransitionSpec(type = TransitionType.Dissolve, durationMs = 700), pick("Dissolve"))
    }

    @Test
    fun darkLightRowHiddenWhenThemeSelectorOwnsItAndUndoOptional() = runComposeUiTest {
        val store = DeckDocumentStore(
            doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight"))),
            initialLoad = DeckLoadState.Loaded,
        )
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = false) {
                Box(Modifier.size(420.dp, 700.dp)) { DocumentThemeInspectorUi(controller = controller, showHeaderUndoRedo = true) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-preset-stageDark", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-theme-undo", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-theme-colors-section", useUnmergedTree = true).assertExists()
    }

    @Test
    fun hexFieldCommitsOnEnterNormalisesAndFlagsInvalidInput() = runComposeUiTest {
        val store = DeckDocumentStore(doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark"))), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-doc-theme-color-accent", useUnmergedTree = true)

        // Enter commits, and the stored value is normalised.
        field.performClick()
        field.performTextReplacement("00ff88")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("#00FF88", store.document.themes.getValue("dark").colors["accent"])
        field.assertTextContains("#00FF88")

        // Invalid input is flagged and never committed; Esc restores the last valid value.
        field.performTextReplacement("zzz")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertTrue(field.fetchSemanticsNode().config.contains(SemanticsProperties.Error))
        assertEquals("#00FF88", store.document.themes.getValue("dark").colors["accent"])
        field.performKeyInput { pressKey(Key.Escape) }
        waitForIdle()
        field.assertTextContains("#00FF88")
        assertEquals("#00FF88", store.document.themes.getValue("dark").colors["accent"])
    }

    @Test
    fun resettingACommittedColourWhileItsFieldIsFocusedSurvivesTheBlur() = runComposeUiTest {
        val store = DeckDocumentStore(doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark"))), initialLoad = DeckLoadState.Loaded)
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-doc-theme-color-accent", useUnmergedTree = true)
        fun fieldText() = field.fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text
        val defaultText = fieldText()
        val defaultAccent = store.document.themes.getValue("dark").colors["accent"]

        field.performClick()
        field.performTextReplacement("00ff88")
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("#00FF88", store.document.themes.getValue("dark").colors["accent"])
        field.assertIsFocused()

        // The row's modified-dot reset runs while the field keeps focus.
        runOnIdle { controller.resetThemeColor("accent") }
        waitForIdle()
        assertEquals(defaultAccent, store.document.themes.getValue("dark").colors["accent"])

        // Blurring the field afterwards must not write the old override back.
        onNodeWithTag("ciacola-doc-theme-color-secondary", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals(defaultAccent, store.document.themes.getValue("dark").colors["accent"], "The reset must survive the blur")
        assertEquals(defaultText, fieldText())
    }

    private fun ComposeUiTest.draftThenSwitchTheme(finish: ComposeUiTest.() -> Unit): DeckDocumentStore {
        val store = DeckDocumentStore(
            doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark"), "light" to DeckThemeSpec(preset = "keynoteLight"))),
            initialLoad = DeckLoadState.Loaded,
        )
        val controller = DocumentThemeInspectorController(store)
        runOnIdle { controller.selectTheme("dark") }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        val field = onNodeWithTag("ciacola-doc-theme-color-accent", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("00ff88")
        waitForIdle()
        // Switch theme (as the Theme menu does) while the draft is still in the focused field.
        runOnIdle { controller.selectTheme("light") }
        waitForIdle()
        finish()
        waitForIdle()
        return store
    }

    @Test
    fun aThemeColourDraftIsNotCommittedIntoANewlySelectedThemeOnEnter() = runComposeUiTest {
        val store = draftThenSwitchTheme {
            onNodeWithTag("ciacola-doc-theme-color-accent", useUnmergedTree = true).performKeyInput { pressKey(Key.Enter) }
        }
        assertEquals(null, store.document.themes.getValue("light").colors["accent"], "Draft leaked into the new theme")
        assertEquals(null, store.document.themes.getValue("dark").colors["accent"], "Draft must be discarded, not committed")
    }

    @Test
    fun aThemeColourDraftIsNotCommittedIntoANewlySelectedThemeOnBlur() = runComposeUiTest {
        val store = draftThenSwitchTheme {
            onNodeWithTag("ciacola-doc-theme-color-secondary", useUnmergedTree = true).performClick()
        }
        assertEquals(null, store.document.themes.getValue("light").colors["accent"], "Draft leaked into the new theme")
        assertEquals(null, store.document.themes.getValue("dark").colors["accent"], "Draft must be discarded, not committed")
    }

    @Test
    fun aPaletteSlotDraftIsNotCommittedIntoANewlySelectedPalette() = runComposeUiTest {
        val store = DeckDocumentStore(
            doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark"))).copy(
                palettes = mapOf("p1" to SlidePaletteSpec(accent = "#111111"), "p2" to SlidePaletteSpec(accent = "#222222")),
            ),
            initialLoad = DeckLoadState.Loaded,
        )
        val controller = DocumentThemeInspectorController(store)
        runOnIdle { controller.selectedPaletteName = "p1" }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(420.dp, 900.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithText("Palettes").performClick()
        waitForIdle()
        val field = onNodeWithTag("ciacola-doc-palette-accent", useUnmergedTree = true)
        field.performClick()
        field.performTextReplacement("00ff88")
        waitForIdle()
        runOnIdle { controller.selectedPaletteName = "p2" }
        waitForIdle()
        field.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("#222222", store.document.palettes.getValue("p2").accent, "Draft leaked into the new palette")
        assertEquals("#111111", store.document.palettes.getValue("p1").accent, "Draft must be discarded, not committed")
    }
}
