package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.CanonicalJson
import dev.sebastiano.ciacola.document.DeckDecodeResult
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentCodec
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_THEME_COLOR_KEYS
import dev.sebastiano.ciacola.inspector.document.DOCUMENT_TYPOGRAPHY_ROLES
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The Deck Theme dialog's content (#194): modified dots only on values that differ from the base
 * preset, ringed 20dp swatches, the Type role list with a family control, and the Light/Dark switch.
 */
@OptIn(ExperimentalTestApi::class)
class ThemeDialogContentTest {

    /** Every Stage Dark colour written out, as the Foundation deck does. */
    private val stageDarkColors = mapOf(
        "background" to "#0B0D12",
        "surface" to "#171B24",
        "elevatedSurface" to "#202634",
        "foreground" to "#F4F1EA",
        "muted" to "#A9B0C0",
        "subtle" to "#6E7687",
        "accent" to "#FF6B5E",
        "secondary" to "#71D7C5",
        "positive" to "#66D19E",
        "warning" to "#FFC857",
        "danger" to "#FF6B6B",
        "border" to "#2B3345",
        "chipBackground" to "#232A3A",
        "onAccent" to "#0B0D12",
    )

    private fun doc(
        themes: Map<String, DeckThemeSpec>,
        fonts: List<DeckFontDeclaration> = emptyList(),
    ) = DeckDocument(
        id = "theme-doc",
        title = "Theme",
        defaultTheme = themes.keys.first(),
        themes = themes,
        fonts = fonts,
        slides = listOf(SlideSpec(id = "s1")),
    )

    private fun store(document: DeckDocument) = DeckDocumentStore(document, initialLoad = DeckLoadState.Loaded)

    @Test
    fun colorsEqualToThePresetAreNotModified() {
        assertEquals(DOCUMENT_THEME_COLOR_KEYS.toSet(), stageDarkColors.keys, "the fixture writes out every theme colour")
        assertTrue(modifiedThemeColorKeys(DeckThemeSpec(preset = "stageDark", colors = stageDarkColors)).isEmpty())
        // Case and an alpha byte do not make a colour differ.
        val spelled = stageDarkColors + ("accent" to "#ffff6b5e")
        assertTrue(modifiedThemeColorKeys(DeckThemeSpec(preset = "stageDark", colors = spelled)).isEmpty())
        val changed = stageDarkColors + ("accent" to "#00FF00")
        assertEquals(setOf("accent"), modifiedThemeColorKeys(DeckThemeSpec(preset = "stageDark", colors = changed)))
        // The same colours on a light base differ almost everywhere.
        assertTrue(modifiedThemeColorKeys(DeckThemeSpec(preset = "keynoteLight", colors = stageDarkColors)).size > 10)
    }

    @Test
    fun typographyRolesEqualToThePresetAreNotModified() {
        val base = DeckThemeSpec(preset = "stageDark")
        val same = base.copy(typography = mapOf("body" to TextStyleOverride(size = 60.0, weight = 400)))
        assertTrue(modifiedTypographyRoles(same).isEmpty(), "a role written out with its preset values is not modified")
        val bigger = base.copy(typography = mapOf("body" to TextStyleOverride(size = 80.0)))
        assertEquals(setOf("body"), modifiedTypographyRoles(bigger))
    }

    @Test
    fun axisOnlyRoleChangeShowsTheDotAndResetRoleClearsIt() = runComposeUiTest {
        // The family is the preset's own, so only the `wght` axis differs from the preset.
        val axisOnly = TextStyleOverride(font = "Inter", axes = mapOf("wght" to 650.0))
        val themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("body" to axisOnly)))
        assertEquals(setOf("body"), modifiedTypographyRoles(themes.getValue("dark")))
        val fonts = listOf(DeckFontDeclaration(family = "Inter", src = "fonts/Inter.ttf"))
        val store = store(doc(themes, fonts))
        val controller = DocumentThemeInspectorController(store).apply { selectedTypographyRole = "body" }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 1600.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-type-role-reset-body-modified-dot", useUnmergedTree = true).assertExists()

        onNodeWithTag("ciacola-doc-theme-typo-reset", useUnmergedTree = true).performClick()
        waitForIdle()
        assertNull(store.document.themes.getValue("dark").typography["body"], "Reset role clears the axis override")
        onNodeWithTag("ciacola-doc-theme-type-role-reset-body-modified-dot", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-theme-typo-reset", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun modifiedDotsAppearOnlyOnChangedColorsAndClearOnReset() = runComposeUiTest {
        val themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = stageDarkColors + ("accent" to "#00FF00")))
        val store = store(doc(themes))
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 1200.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()

        for (token in DOCUMENT_THEME_COLOR_KEYS - "accent") {
            onNodeWithTag("ciacola-doc-theme-color-reset-$token-modified-dot", useUnmergedTree = true).assertDoesNotExist()
        }
        val accentDot = onNodeWithTag("ciacola-doc-theme-color-reset-accent-modified-dot", useUnmergedTree = true)
        accentDot.assertExists()

        accentDot.performClick()
        waitForIdle()
        assertFalse("accent" in store.document.themes.getValue("dark").colors, "the dot resets the colour")
        onNodeWithTag("ciacola-doc-theme-color-reset-accent-modified-dot", useUnmergedTree = true).assertDoesNotExist()

        // A new change brings the dot back.
        controller.setThemeColor("background", "#123456")
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-color-reset-background-modified-dot", useUnmergedTree = true).assertExists()
    }

    @Test
    fun colorSwatchesAreTwentyDpWithARing() = runComposeUiTest {
        val store = store(doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark"))))
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 1200.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        for (token in listOf("background", "surface", "border")) {
            onNodeWithTag("ciacola-doc-theme-color-swatch-fill-$token", useUnmergedTree = true)
                .assertWidthIsEqualTo(ThemeColorSwatchSize)
                .assertHeightIsEqualTo(ThemeColorSwatchSize)
        }
    }

    @Test
    fun typeRoleListShowsEveryRoleAndItsFamilySizeAndWeight() = runComposeUiTest {
        val themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("body" to TextStyleOverride(size = 80.0))))
        val store = store(doc(themes))
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 1600.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()

        for (role in DOCUMENT_TYPOGRAPHY_ROLES) {
            onNodeWithTag("ciacola-doc-theme-type-role-$role", useUnmergedTree = true).assertExists()
        }
        onNodeWithTag("ciacola-doc-theme-type-role-summary-body", useUnmergedTree = true).assertTextContains("Inter · 80 · 400")
        onNodeWithTag("ciacola-doc-theme-type-role-summary-code", useUnmergedTree = true).assertTextContains("JetBrains Mono · 54 · 400", substring = true)
        onNodeWithTag("ciacola-doc-theme-type-role-reset-body-modified-dot", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-doc-theme-type-role-reset-title-modified-dot", useUnmergedTree = true).assertDoesNotExist()

        // Clicking a role selects it for the editor below.
        onNodeWithTag("ciacola-doc-theme-type-role-title", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("title", controller.selectedTypographyRole)
        onNodeWithTag("ciacola-doc-theme-typo-family", useUnmergedTree = true).assertExists()

        // The role's dot resets it.
        onNodeWithTag("ciacola-doc-theme-type-role-reset-body-modified-dot", useUnmergedTree = true).performClick()
        waitForIdle()
        assertFalse("body" in store.document.themes.getValue("dark").typography)
        onNodeWithTag("ciacola-doc-theme-type-role-reset-body-modified-dot", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun enterOnATypeRoleResetDotResetsTheRoleInsteadOfSelectingIt() = runComposeUiTest {
        val themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("body" to TextStyleOverride(size = 80.0))))
        val store = store(doc(themes))
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 1600.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
        val selectedBefore = controller.selectedTypographyRole

        // The dot inside a row of the roles list has focus: Enter belongs to the dot, not to the list.
        val dot = onNodeWithTag("ciacola-doc-theme-type-role-reset-body-modified-dot", useUnmergedTree = true)
        dot.requestFocus()
        waitForIdle()
        dot.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertFalse("body" in store.document.themes.getValue("dark").typography)
        assertEquals(selectedBefore, controller.selectedTypographyRole)
    }

    @Test
    fun typeFamilyChangeRoundTripsIntoTheDeck() = runComposeUiTest {
        val fonts = listOf(DeckFontDeclaration(family = "Inter", src = "fonts/Inter.ttf"), DeckFontDeclaration(family = "Fraunces", src = "fonts/Fraunces.ttf"))
        val store = store(doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark")), fonts))
        val controller = DocumentThemeInspectorController(store).apply { selectedTypographyRole = "heading" }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 1600.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-typo-family-label", useUnmergedTree = true).assertTextContains("Inter")

        assertTrue(controller.setTypographyFamily("heading", "Fraunces"))
        waitForIdle()
        assertEquals("Fraunces", store.document.themes.getValue("dark").typography.getValue("heading").font)
        onNodeWithTag("ciacola-doc-theme-typo-family-label", useUnmergedTree = true).assertTextContains("Fraunces")
        onNodeWithTag("ciacola-doc-theme-type-role-summary-heading", useUnmergedTree = true).assertTextContains("Fraunces", substring = true)
        onNodeWithTag("ciacola-doc-theme-typo-family-reset-modified-dot", useUnmergedTree = true).assertExists()

        // The family is saved with the deck and read back.
        val decoded = DeckDocumentCodec.decode(CanonicalJson.print(store.document))
        assertIs<DeckDecodeResult.Success>(decoded)
        assertEquals("Fraunces", decoded.document.themes.getValue("dark").typography.getValue("heading").font)

        // One undo step, and the reset dot clears the family.
        store.undo()
        waitForIdle()
        assertNull(store.document.themes.getValue("dark").typography["heading"]?.font)
        store.redo()
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-typo-family-reset-modified-dot", useUnmergedTree = true).performClick()
        waitForIdle()
        assertNull(store.document.themes.getValue("dark").typography["heading"]?.font)
        onNodeWithTag("ciacola-doc-theme-typo-family-label", useUnmergedTree = true).assertTextContains("Inter")
    }

    @Test
    fun familyPickerOffersOnlyDeclaredFontsAsExplicitChoices() {
        // Only Fraunces declared, and the body role keeps its implicit Inter: Inter is not an explicit
        // choice, because writing it out would name a font the deck does not declare.
        assertEquals(listOf("Fraunces"), DeckFontFamilyChoices.choices(listOf("Fraunces"), emptyList()))
        assertEquals(listOf("Fraunces"), DeckFontFamilyChoices.choices(listOf("Fraunces", "Fraunces"), listOf("Fraunces")))
        // A role that already names an undeclared family keeps it listed, so the picker shows the value.
        assertEquals(listOf("Fraunces", "Inter"), DeckFontFamilyChoices.choices(listOf("Fraunces"), listOf("Inter")))
        assertEquals(emptyList(), DeckFontFamilyChoices.choices(emptyList(), emptyList()))
    }

    @Test
    fun upAndDownMoveTheSelectedRoleAndLeftAndRightDoNot() = runComposeUiTest {
        val store = store(doc(mapOf("dark" to DeckThemeSpec(preset = "stageDark"))))
        val controller = DocumentThemeInspectorController(store).apply { selectedTypographyRole = "body" }
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 1600.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        onNodeWithTag("ciacola-doc-theme-tab-typography", useUnmergedTree = true).performClick()
        waitForIdle()
        val list = onNodeWithTag("ciacola-doc-theme-type-roles", useUnmergedTree = true)
        list.requestFocus()
        waitForIdle()
        val body = DOCUMENT_TYPOGRAPHY_ROLES.indexOf("body")

        list.performKeyInput { pressKey(Key.DirectionDown) }
        waitForIdle()
        assertEquals(DOCUMENT_TYPOGRAPHY_ROLES[body + 1], controller.selectedTypographyRole, "Down selects the next row")
        list.performKeyInput { pressKey(Key.DirectionUp) }
        waitForIdle()
        assertEquals("body", controller.selectedTypographyRole, "Up selects the row above")

        list.performKeyInput { pressKey(Key.DirectionRight) }
        waitForIdle()
        assertEquals("body", controller.selectedTypographyRole, "Right does not move in a one-column list")
        list.performKeyInput { pressKey(Key.DirectionLeft) }
        waitForIdle()
        assertEquals("body", controller.selectedTypographyRole, "Left does not move in a one-column list")
    }

    @Test
    fun previewPairNeedsOneDarkAndOneLightTheme() {
        val dark = DeckThemeSpec(preset = "stageDark")
        val light = DeckThemeSpec(preset = "keynoteLight")
        assertEquals(ThemePreviewPair(dark = "night", light = "day"), themePreviewPair(mapOf("night" to dark, "day" to light)))
        assertNull(themePreviewPair(mapOf("a" to dark, "b" to dark)))
        assertNull(themePreviewPair(mapOf("dark" to dark)))
        assertNull(themePreviewPair(mapOf("dark" to dark, "light" to light, "other" to light)))
        val visibility = themeHeaderVisibility(listOf("dark", "light"), "dark", hasPreviewPair = true)
        assertTrue(visibility.showPreviewSwitch)
        assertFalse(visibility.showSelector, "the switch replaces the two-option dropdown")
        assertFalse(visibility.showBasePreset)
    }

    @Test
    fun previewSwitchFlipsTheActiveTheme() = runComposeUiTest {
        val themes = mapOf(
            "dark" to DeckThemeSpec(preset = "stageDark"),
            "light" to DeckThemeSpec(preset = "keynoteLight", colors = mapOf("accent" to "#00FF00")),
        )
        val store = store(doc(themes))
        val controller = DocumentThemeInspectorController(store)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                Box(Modifier.size(440.dp, 1200.dp)) { DocumentThemeInspectorUi(controller = controller) }
            }
        }
        waitForIdle()
        assertEquals("dark", controller.activeThemeName)
        onNodeWithTag("ciacola-doc-theme-selector", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-doc-theme-color-reset-accent-modified-dot", useUnmergedTree = true).assertDoesNotExist()

        onNodeWithTag("ciacola-doc-theme-preview-light", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("light", controller.activeThemeName, "Light shows and edits the light theme")
        // The editor follows: the light theme's own change has a dot.
        onNodeWithTag("ciacola-doc-theme-color-reset-accent-modified-dot", useUnmergedTree = true).assertExists()

        onNodeWithTag("ciacola-doc-theme-preview-dark", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("dark", controller.activeThemeName)
        // Switching is not an edit.
        assertFalse(store.canUndo)
    }
}
