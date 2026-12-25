package dev.sebastiano.ciacola.inspector.design

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.Curve
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.SlidePaletteSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SyncState
import dev.sebastiano.ciacola.document.ThemeMotionDefaults
import dev.sebastiano.ciacola.document.TransitionSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.inspector.element.assertPickerShows
import dev.sebastiano.ciacola.inspector.element.setKeymapContent
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import kotlin.test.Test

/** On a read-only deck the theme inspector shows its values but offers no edit. */
@OptIn(ExperimentalTestApi::class)
class ReadOnlyThemeInspectorTest {

    private val deck = DeckDocument(
        id = "theme-doc",
        defaultTheme = "dark",
        themes = mapOf(
            "dark" to DeckThemeSpec(
                preset = "stageDark",
                motion = ThemeMotionDefaults(curve = Curve.Linear, durationMs = 700, transition = TransitionSpec(type = TransitionType.Push)),
            ),
        ),
        palettes = mapOf("night" to SlidePaletteSpec(canvas = "#112233")),
        slides = listOf(SlideSpec(id = "s1")),
    )

    /** Shows [tab] of the theme: [tag] can be edited in a normal deck, and is disabled in a read-only one. */
    private fun assertDisabledOnlyWhenReadOnly(tab: String, tag: String, alsoCheck: ComposeUiTest.() -> Unit = {}) =
        assertDisabledOnlyWhenReadOnly(tab, hasTestTag(tag), alsoCheck)

    private fun assertDisabledOnlyWhenReadOnly(tab: String, control: SemanticsMatcher, alsoCheck: ComposeUiTest.() -> Unit) {
        for (readOnly in listOf(false, true)) runComposeUiTest {
            val sync = if (readOnly) SyncState.ReadOnly("Read-only fixture") else SyncState.Saved
            val controller = DocumentThemeInspectorController(DeckDocumentStore(deck, initialLoad = DeckLoadState.Loaded, initialSync = sync))
            setKeymapContent {
                CiacolaJewelTheme(isDark = true) {
                    Box(Modifier.size(420.dp, 760.dp)) { DocumentThemeInspectorUi(controller = controller) }
                }
            }
            onNodeWithTag("ciacola-doc-theme-tab-$tab", useUnmergedTree = true).performClick()
            waitForIdle()
            onNode(control, useUnmergedTree = true).run { if (readOnly) assertIsNotEnabled() else assertIsEnabled() }
            alsoCheck()
        }
    }

    @Test
    fun `the base of the theme`() {
        fun base(preset: String) = isSelectable() and hasAnyDescendant(hasTestTag("ciacola-doc-theme-preset-$preset"))
        assertDisabledOnlyWhenReadOnly("motion", base("keynoteLight")) {
            onNode(base("stageDark"), useUnmergedTree = true).assertIsSelected()
        }
    }

    @Test
    fun `the default curve`() = assertDisabledOnlyWhenReadOnly("motion", "ciacola-doc-theme-motion-curve") {
        assertPickerShows("ciacola-doc-theme-motion-curve", "Linear")
    }

    @Test
    fun `the default transition`() = assertDisabledOnlyWhenReadOnly("motion", "ciacola-doc-theme-motion-transition") {
        assertPickerShows("ciacola-doc-theme-motion-transition", "Push")
    }

    @Test
    fun `the default duration`() = assertDisabledOnlyWhenReadOnly("motion", "ciacola-doc-theme-motion-duration-slider")

    @Test
    fun `removing a palette, while another one can still be looked at`() =
        assertDisabledOnlyWhenReadOnly("palettes", "ciacola-doc-palette-remove") {
            onNodeWithTag("ciacola-doc-palette-selector", useUnmergedTree = true).assertIsEnabled()
        }

    @Test
    fun `the colours of a palette`() = assertDisabledOnlyWhenReadOnly("palettes", "ciacola-doc-palette-canvas") {
        onNodeWithTag("ciacola-doc-palette-canvas", useUnmergedTree = true).assertTextContains("#112233")
    }
}
