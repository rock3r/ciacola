package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.requestFocus
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.FontFamilySource
import dev.sebastiano.ciacola.core.fonts.FontValidationSeverity
import dev.sebastiano.ciacola.core.fonts.InstalledFontFamilies
import dev.sebastiano.ciacola.core.fonts.validateFontDeclarations
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.ui.CiacolaJewelTheme
import dev.sebastiano.ciacola.ui.LocalInstalledFontFamilies
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive

/**
 * The Font cycle section edits the effect's families as an ordered list picked from the shared
 * font picker, never as typed text. A built-in or installed family joins the deck's fonts in the
 * same undo step.
 */
@OptIn(ExperimentalTestApi::class)
class FontCycleInspectorTest {

    private val declared = listOf("Fraunces", "Inter", "JetBrains Mono")

    private fun fontCycle(args: Map<String, JsonElement> = emptyMap()) = Build.Enter(
        beat = 1,
        effect = MotionPresetDeclarations.FONT_CYCLE,
        by = DeliveryBy.Word,
        durationMs = 1200,
        args = args,
    )

    private fun deckWith(build: Build): DeckDocument {
        val doc = TimelineFixtures.deck()
        return doc.copy(
            fonts = declared.map { DeckFontDeclaration(family = it, src = "fonts/$it.ttf") },
            slides = doc.slides.map { slide ->
                slide.copy(nodes = slide.nodes.map { if (it.id == "s1:prose") it.copy(builds = listOf(build)) else it })
            },
        )
    }

    private fun DocumentTimelineController.build() =
        store.document.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single()

    private fun DocumentTimelineController.fonts(): String? =
        BuildEffectEdits.argsOf(build())[FontCycleEdits.ARG]?.jsonPrimitive?.content

    private val installed = InstalledFontFamilies { listOf("Avenir Next", ".SF NS", "Inter", "Fraunces") }

    private fun ComposeUiTest.show(build: Build): DocumentTimelineController {
        val controller = TimelineFixtures.controller(deckWith(build))
        controller.updatePresentedLocation("s001", sceneIndex = 0, beatIndex = 1)
        val track = controller.snapshot.trackRefsByTrackId.values
            .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
            .single { it.slideId == "s001" && it.nodeId == "s1:prose" }
        controller.selectTrack(track.trackId)
        setKeymapContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalInstalledFontFamilies provides installed) {
                    Box(Modifier.size(420.dp, 900.dp)) { DocumentTimelineMotionInspector(controller = controller) }
                }
            }
        }
        waitForIdle()
        return controller
    }

    private fun ComposeUiTest.node(tag: String) = onNodeWithTag(tag, useUnmergedTree = true).also { it.performScrollTo() }

    @Test
    fun `add puts a family at the end and skips a repeated one`() {
        assertEquals(listOf("Inter"), FontCycleEdits.add(emptyList(), "Inter"))
        assertEquals(listOf("Inter", "Fraunces"), FontCycleEdits.add(listOf("Inter"), "Fraunces"))
        assertEquals(listOf("Inter", "Fraunces", "Avenir Next"), FontCycleEdits.add(listOf("Inter", "Fraunces"), "Avenir Next"))
        // The resolver treats `JetBrainsMono` as `JetBrains Mono`, so that is a repeat.
        assertEquals(listOf("JetBrainsMono"), FontCycleEdits.add(listOf("JetBrainsMono"), "JetBrains Mono"))
        assertEquals(listOf("Inter"), FontCycleEdits.add(listOf("Inter"), " "))
    }

    @Test
    fun `remove, move and replace keep the cycle order`() {
        val list = listOf("Fraunces", "Inter", "JetBrains Mono")
        assertEquals(listOf("Fraunces", "JetBrains Mono"), FontCycleEdits.remove(list, 1))
        assertEquals(list, FontCycleEdits.remove(list, 7))
        assertEquals(listOf("Inter", "Fraunces", "JetBrains Mono"), FontCycleEdits.move(list, 1, -1))
        assertEquals(list, FontCycleEdits.move(list, 0, -1))
        assertEquals(list, FontCycleEdits.move(list, 2, 1))
        assertEquals(listOf("Fraunces", "Inter"), FontCycleEdits.replace(listOf("Fraunces", "Comic Sans"), 1, "Inter"))
        // Replace never writes a family another entry holds.
        assertEquals(list, FontCycleEdits.replace(list, 0, "Inter"))
        assertEquals(listOf("Inter", "JetBrains Mono"), FontCycleEdits.others(list, 0))
    }

    @Test
    fun `the pickers share the deck, built-in and installed families of the Theme picker`() {
        assertEquals(listOf("Fraunces", "Inter"), DeckFontFamilyChoices.choices(listOf("Fraunces", "Fraunces"), listOf("Inter")))
        assertTrue(DeckFontFamilyChoices.isDeclared("jetbrainsmono", declared))
        assertFalse(DeckFontFamilyChoices.isDeclared("Comic Sans", declared))
        // Installed families leave out the deck's own, the bundled ones and hidden faces, sorted by name.
        assertEquals(
            listOf("Avenir Next", "Zapfino"),
            DeckFontFamilyChoices.installedFamilies(listOf("Zapfino", ".SF NS", "Inter", "Fraunces", "Avenir Next", "avenir next", "Montserrat"), declared),
        )
    }

    @Test
    fun `applying a picked family declares it with the list edit, in one document change`() {
        val doc = deckWith(fontCycle())
        val build = { d: DeckDocument -> d.slides.first { it.id == "s001" }.nodes.first { it.id == "s1:prose" }.builds.single() }

        // A family the deck declares adds nothing to the fonts.
        val fromDeck = FontCycleEdits.applyTo(doc, "s001", "s1:prose", 0, listOf("Inter"), "Inter", FontFamilySource.Deck)
        assertEquals(doc.fonts, fromDeck.fonts)
        assertEquals(listOf("Inter"), FontCycleEdits.familiesOf(build(fromDeck)))

        // An installed family becomes a system font that falls back to the deck's first bundled family.
        val installed = FontCycleEdits.applyTo(doc, "s001", "s1:prose", 0, listOf("Inter", "Avenir Next"), "Avenir Next", FontFamilySource.Installed)
        assertEquals(DeckFontDeclaration(family = "Avenir Next", system = true, fallback = "Fraunces"), installed.fonts.last())
        assertEquals(doc.fonts.size + 1, installed.fonts.size)
        assertEquals(listOf("Inter", "Avenir Next"), FontCycleEdits.familiesOf(build(installed)))
        assertTrue(validateFontDeclarations(installed.fonts).none { it.severity == FontValidationSeverity.Error })

        // With no bundled family in the deck, the fallback is Inter, and its faces are declared too.
        val bare = doc.copy(fonts = emptyList())
        val bareInstalled = FontCycleEdits.applyTo(bare, "s001", "s1:prose", 0, listOf("Avenir Next"), "Avenir Next", FontFamilySource.Installed)
        assertEquals(DeckFontFamilyChoices.DEFAULT_SYSTEM_FALLBACK, bareInstalled.fonts.first().fallback)
        assertTrue(bareInstalled.fonts.any { it.family == "Inter" && it.isBundled })
        assertTrue(validateFontDeclarations(bareInstalled.fonts).none { it.severity == FontValidationSeverity.Error })

        // A built-in family adds its bundled faces.
        val builtIn = FontCycleEdits.applyTo(doc, "s001", "s1:prose", 0, listOf("Montserrat"), "Montserrat", FontFamilySource.BuiltIn)
        assertEquals(DeckFontFamilyChoices.builtInDeclarations("Montserrat"), builtIn.fonts.drop(doc.fonts.size))
    }

    @Test
    fun `the stored text round-trips and an empty list removes the argument`() {
        assertEquals(listOf("Fraunces", "Inter"), FontCycleEdits.parse(" Fraunces ,, Inter ,"))
        assertEquals("Fraunces, Inter", FontCycleEdits.serialize(listOf("Fraunces", "Inter")))
        val set = FontCycleEdits.withFamilies(fontCycle(), listOf("Inter", "Fraunces"))
        assertEquals("Inter, Fraunces", BuildEffectEdits.argsOf(set)[FontCycleEdits.ARG]?.jsonPrimitive?.content)
        assertTrue(FontCycleEdits.ARG !in BuildEffectEdits.argsOf(FontCycleEdits.withFamilies(set, emptyList())))
    }

    @Test
    fun `the section shows one row per family and never the comma-separated text field`() = runComposeUiTest {
        show(fontCycle(mapOf("fonts" to JsonPrimitive("Fraunces, Inter"))))
        node("ciacola-animate-section-track-font-cycle").assertIsDisplayed()
        node("ciacola-track-font-cycle-0-label").assertTextEquals("Fraunces")
        node("ciacola-track-font-cycle-1-label").assertTextEquals("Inter")
        node("ciacola-track-font-cycle-0-up").assertIsNotEnabled()
        node("ciacola-track-font-cycle-1-down").assertIsNotEnabled()
        onNodeWithTag("ciacola-effect-arg-fonts", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-track-font-cycle-0-undeclared", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun `move and remove each edit the list in one undo step with a plain label`() = runComposeUiTest {
        val controller = show(fontCycle(mapOf("fonts" to JsonPrimitive("Fraunces, Inter, JetBrains Mono"))))

        node("ciacola-track-font-cycle-2-up").performClick()
        waitForIdle()
        assertEquals("Fraunces, JetBrains Mono, Inter", controller.fonts())
        assertEquals("Move font family “JetBrains Mono” up", controller.store.undoLabel)

        node("ciacola-track-font-cycle-0-down").performClick()
        waitForIdle()
        assertEquals("JetBrains Mono, Fraunces, Inter", controller.fonts())
        assertEquals("Move font family “Fraunces” down", controller.store.undoLabel)

        node("ciacola-track-font-cycle-1-remove").performClick()
        waitForIdle()
        assertEquals("JetBrains Mono, Inter", controller.fonts())
        assertEquals("Remove font family “Fraunces”", controller.store.undoLabel)

        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals("JetBrains Mono, Fraunces, Inter", controller.fonts())

        // Removing the last family leaves no argument behind.
        repeat(3) {
            node("ciacola-track-font-cycle-0-remove").performClick()
            waitForIdle()
        }
        assertNull(controller.fonts())
    }

    @Test
    fun `the add picker groups the deck's families and disables the ones in the list`() = runComposeUiTest {
        val controller = show(fontCycle(mapOf("fonts" to JsonPrimitive("Inter"))))
        node("ciacola-track-font-cycle-add").assertIsEnabled().performClick()
        waitForIdle()
        onNodeWithTag("ciacola-track-font-cycle-add-default", useUnmergedTree = true).assertDoesNotExist()
        // A family the list holds is shown, but cannot be added twice.
        onNodeWithTag("ciacola-track-font-cycle-add-deck-Inter", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-track-font-cycle-add-deck-Fraunces", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("Inter, Fraunces", controller.fonts())
        assertEquals("Add font family “Fraunces”", controller.store.undoLabel)
        assertEquals(declared, controller.store.document.fonts.map { it.family })
    }

    @Test
    fun `adding an installed family registers it with the deck in one undo step`() = runComposeUiTest {
        val controller = show(fontCycle(mapOf("fonts" to JsonPrimitive("Inter"))))
        val before = controller.store.document.fonts
        node("ciacola-track-font-cycle-add").performClick()
        waitUntil(timeoutMillis = 5_000) {
            onAllNodesWithTag("ciacola-track-font-cycle-add-installed-Avenir Next", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        // Hidden faces and families the deck declares are not offered as installed.
        onNodeWithTag("ciacola-track-font-cycle-add-installed-.SF NS", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-track-font-cycle-add-installed-Fraunces", useUnmergedTree = true).assertDoesNotExist()
        onNodeWithTag("ciacola-track-font-cycle-add-installed-Avenir Next", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("Inter, Avenir Next", controller.fonts())
        assertEquals("Add font family “Avenir Next”", controller.store.undoLabel)
        assertEquals(DeckFontDeclaration(family = "Avenir Next", system = true, fallback = "Fraunces"), controller.store.document.fonts.last())

        // One undo takes back both the list entry and the declaration.
        runOnIdle { controller.store.undo() }
        waitForIdle()
        assertEquals("Inter", controller.fonts())
        assertEquals(before, controller.store.document.fonts)
    }

    @Test
    fun `adding a built-in family declares its faces`() = runComposeUiTest {
        val controller = show(fontCycle(mapOf("fonts" to JsonPrimitive("Inter"))))
        node("ciacola-track-font-cycle-add").performClick()
        waitForIdle()
        onNodeWithTag("ciacola-track-font-cycle-add-builtin-Montserrat", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("Inter, Montserrat", controller.fonts())
        assertTrue(controller.store.document.fonts.any { it.family == "Montserrat" && it.isBundled })
    }

    @Test
    fun `an undeclared family stays shown and removable, and the picker never writes a new one`() = runComposeUiTest {
        val controller = show(fontCycle(mapOf("fonts" to JsonPrimitive("Comic Sans, Inter"))))
        node("ciacola-track-font-cycle-0-label").assertTextEquals("Comic Sans")
        node("ciacola-track-font-cycle-0-undeclared").assertIsDisplayed()

        // Picking a declared family replaces the undeclared one.
        node("ciacola-track-font-cycle-0-family").performClick()
        waitForIdle()
        // The entry's own family stays listed; the other entry's family is listed but cannot be picked.
        onNodeWithTag("ciacola-track-font-cycle-0-choice-deck-Comic Sans", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-track-font-cycle-0-choice-deck-Inter", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-track-font-cycle-0-choice-deck-Fraunces", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("Fraunces, Inter", controller.fonts())
        assertEquals("Change font family to “Fraunces”", controller.store.undoLabel)

        runOnIdle { controller.store.undo() }
        waitForIdle()
        node("ciacola-track-font-cycle-0-remove").performClick()
        waitForIdle()
        assertEquals("Inter", controller.fonts())
    }

    @Test
    fun `the grid skips disabled buttons and lands next to a removed or moved family`() {
        // Three rows: the first Move up and the last Move down are disabled.
        assertFalse(FontCycleGrid.isCellEnabled(FontCycleGrid.cell(0, FontCycleGrid.UP), 3))
        assertTrue(FontCycleGrid.isCellEnabled(FontCycleGrid.cell(0, FontCycleGrid.DOWN), 3))
        assertFalse(FontCycleGrid.isCellEnabled(FontCycleGrid.cell(2, FontCycleGrid.DOWN), 3))
        assertFalse(FontCycleGrid.isCellEnabled(FontCycleGrid.cell(3, FontCycleGrid.PICKER), 3))
        // After Remove: the picker of the row that took its place, the new last row, or nothing.
        assertEquals(FontCycleGrid.cell(1, FontCycleGrid.PICKER), FontCycleGrid.afterRemove(1, 2))
        assertEquals(FontCycleGrid.cell(1, FontCycleGrid.PICKER), FontCycleGrid.afterRemove(2, 2))
        assertNull(FontCycleGrid.afterRemove(0, 0))
        // After a move: the same button on the new row, or its picker once that button is disabled.
        assertEquals(FontCycleGrid.cell(1, FontCycleGrid.DOWN), FontCycleGrid.afterMove(0, FontCycleGrid.DOWN, 1, 3))
        assertEquals(FontCycleGrid.cell(2, FontCycleGrid.PICKER), FontCycleGrid.afterMove(1, FontCycleGrid.DOWN, 1, 3))
        assertEquals("Move Inter up", fontCycleCellLabel(listOf("Fraunces", "Inter"), FontCycleGrid.cell(1, FontCycleGrid.UP)))
    }

    @Test
    fun `the list is one Tab stop where arrows move inside, Enter acts, and Tab leaves to Add font family`() = runComposeUiTest {
        val controller = show(fontCycle(mapOf("fonts" to JsonPrimitive("Fraunces, Inter, JetBrains Mono"))))
        val list = node("ciacola-track-font-cycle-list")
        list.requestFocus()
        waitForIdle()
        list.assertIsFocused()

        // Right from the first picker skips the disabled Move up and lands on Move down.
        list.performKeyInput { pressKey(Key.DirectionRight) }
        list.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Inter, Fraunces, JetBrains Mono", controller.fonts())
        // The highlight follows the family: Enter moves it down again.
        list.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Inter, JetBrains Mono, Fraunces", controller.fonts())
        assertEquals("Move font family “Fraunces” down", controller.store.undoLabel)

        // Move down of the last row is disabled, so the highlight is on its picker; Right reaches Move up.
        list.performKeyInput { pressKey(Key.DirectionRight) }
        list.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Inter, Fraunces, JetBrains Mono", controller.fonts())

        // Right twice reaches Remove of the same row; the keyboard stays in the list after it.
        list.performKeyInput { pressKey(Key.DirectionRight) }
        list.performKeyInput { pressKey(Key.DirectionRight) }
        list.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertEquals("Inter, JetBrains Mono", controller.fonts())
        assertEquals("Remove font family “Fraunces”", controller.store.undoLabel)
        node("ciacola-track-font-cycle-list").assertIsFocused()

        // Enter on a picker opens its menu.
        list.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        onNodeWithTag("ciacola-track-font-cycle-1-popup", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-track-font-cycle-1-choice-deck-Fraunces", useUnmergedTree = true).performClick()
        waitForIdle()
        assertEquals("Inter, Fraunces", controller.fonts())

        // Tab leaves the list for Add font family.
        node("ciacola-track-font-cycle-list").requestFocus()
        waitForIdle()
        node("ciacola-track-font-cycle-list").performKeyInput { pressKey(Key.Tab) }
        waitForIdle()
        node("ciacola-track-font-cycle-add").assertIsFocused()
    }

    @Test
    fun `removing the last family gives the keyboard to Add font family`() = runComposeUiTest {
        val controller = show(fontCycle(mapOf("fonts" to JsonPrimitive("Inter"))))
        val list = node("ciacola-track-font-cycle-list")
        list.requestFocus()
        waitForIdle()
        // One row: Move up and Move down are disabled, so Right goes straight to Remove.
        list.performKeyInput { pressKey(Key.DirectionRight) }
        list.performKeyInput { pressKey(Key.Enter) }
        waitForIdle()
        assertNull(controller.fonts())
        onNodeWithTag("ciacola-track-font-cycle-list", useUnmergedTree = true).assertDoesNotExist()
        node("ciacola-track-font-cycle-add").assertIsFocused()
    }

    @Test
    fun `an open picker stays with its family when a reload adds one before it`() = runComposeUiTest {
        fun cycle(fonts: String) = fontCycle(mapOf(FontCycleEdits.ARG to JsonPrimitive(fonts)))
        val controller = show(cycle("Fraunces, Inter"))
        node("ciacola-track-font-cycle-1-family").performClick()
        waitForIdle()
        runOnIdle {
            controller.store.applyExternalChange(deckWith(cycle("Lora, Fraunces, Inter")))
            controller.refreshSnapshot()
        }
        waitForIdle()

        onNodeWithTag("ciacola-track-font-cycle-2-popup", useUnmergedTree = true).assertExists()
        onNodeWithTag("ciacola-track-font-cycle-1-popup", useUnmergedTree = true).assertDoesNotExist()
    }
}
