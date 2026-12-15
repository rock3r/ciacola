package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.InstalledFontFamilies
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeliveryBy
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.MotionPresetDeclarations
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.ciacola.timeline.DocumentTimelineTrackRef
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.event.KeyEvent
import java.io.File
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Rule

/**
 * The Font cycle section of a Font cycle build in a real Studio window, in the dark and the light
 * chrome. The list starts with a family the deck does not declare: it shows with a marker and can
 * be removed. Add font family is the shared font picker: it adds a deck font, and an installed
 * family that it declares in the deck in the same undo step. Esc closes its popup and gives the
 * keyboard back to the picker. The rows are one Tab stop: the arrow keys move between the pickers
 * and buttons inside it, skipping disabled buttons, and Enter acts. Every change is one undo step.
 *
 * A crop of the Animate pane goes to the QA evidence directory; each path is printed as
 * `FONT_CYCLE_EVIDENCE`.
 */
class FontCycleListSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun fixture(): DeckDocument = DeckDocument(
        id = "font-cycle-fixture",
        title = "Font cycle fixture",
        fonts = listOf(
            DeckFontDeclaration(family = "Inter", src = "fonts/Inter-Regular.ttf", weight = 400),
            DeckFontDeclaration(family = "JetBrains Mono", src = "fonts/JetBrainsMono-Regular.ttf", weight = 400),
            DeckFontDeclaration(family = "Fredoka", src = "fonts/Fredoka-VariableFont_wdth_wght.ttf", variable = true),
        ),
        slides = listOf(
            SlideSpec(
                id = "s",
                title = "Font cycle",
                background = Fill.Solid("#0B0D12"),
                beats = listOf(BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(
                        id = "title",
                        frame = FrameSpec(x = 160.0, y = 300.0, w = 1600.0, h = 360.0),
                        text = TextPayload(value = RichTextValue.Plain("Cycling fonts"), size = 180.0, weight = 700),
                        builds = listOf(
                            Build.Enter(
                                beat = 1,
                                effect = MotionPresetDeclarations.FONT_CYCLE,
                                by = DeliveryBy.Character,
                                durationMs = 1200,
                                args = mapOf("fonts" to JsonPrimitive("Comic Sans, Inter")),
                            ),
                        ),
                    ),
                ),
            ),
        ),
    )

    private fun QaStudio.fonts(): String? =
        store.document.slides.first().nodes.first { it.id == "title" }.builds.single().let { build ->
            (build as Build.Enter).args["fonts"]?.jsonPrimitive?.content
        }

    /** Saves the Animate pane, cut from the window at its bounds at this moment (the system may move the window). */
    private suspend fun QaStudio.paneCrop(name: String) {
        val image = screenshot()
        val pane = checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-panel-root")?.boundsOnScreen) { "Missing Animate pane" }
        val origin = window.locationOnScreen
        val scale = image.width.toDouble() / window.width.coerceAtLeast(1)
        val x = ((pane.x - origin.x) * scale).toInt().coerceIn(0, image.width - 1)
        val y = ((pane.y - origin.y) * scale).toInt().coerceIn(0, image.height - 1)
        val w = (pane.width * scale).toInt().coerceIn(1, image.width - x)
        val h = (pane.height * scale).toInt().coerceIn(1, image.height - y)
        evidenceDir.mkdirs()
        val file = File(evidenceDir, "$name.png")
        check(ImageIO.write(image.getSubimage(x, y, w, h), "png", file)) { "Failed to write $file" }
        println("FONT_CYCLE_EVIDENCE ${file.absolutePath}")
    }

    /** Scrolls the Animate pane until [tag] sits inside the pane, clear of its sticky header and bottom fade. */
    private suspend fun QaStudio.scrollIntoView(tag: String): AutomatorNode {
        automator.waitForNode(tag = tag, timeout = 10.seconds)
        val wheel = inputFor(window)
        repeat(40) {
            val pane = checkNotNull(automator.findOneByTestTag("ciacola-doc-animate-panel-root")?.boundsOnScreen)
            val box = automator.findOneByTestTag(tag)?.boundsOnScreen
            if (box != null && box.height > 4 && box.y > pane.y + 90 && box.y + box.height < pane.y + pane.height - 40) {
                return checkNotNull(automator.findOneByTestTag(tag))
            }
            val down = box == null || box.height <= 4 || box.y > pane.y + pane.height / 2
            wheel.mouseMove(pane.x + pane.width / 2, pane.y + 160)
            wheel.mouseWheel(if (down) 1 else -1)
            delay(60)
            settle()
        }
        return checkNotNull(automator.findOneByTestTag(tag)) { "$tag is on screen" }
    }

    /** Opens the picker tagged [tag] and picks [label]; a click while a popup closes can open nothing, so it retries. */
    private suspend fun QaStudio.pick(tag: String, label: String) {
        var item: AutomatorNode? = null
        for (attempt in 1..3) {
            automator.click(scrollIntoView(tag))
            settle()
            item = runCatching { automator.waitForNode(text = label, timeout = 2.seconds) }.getOrNull()
            if (item != null) break
            delay(300)
        }
        automator.click(assertNotNull(item, "$tag offers $label"))
        settle()
    }

    /**
     * Opens Add font family and picks the installed [family]. The installed group can be long, so
     * the wheel scrolls the popup until the item sits inside it.
     */
    private suspend fun QaStudio.pickInstalled(family: String) {
        // A click while a popup closes can open nothing, so the click retries.
        for (attempt in 1..3) {
            automator.click(scrollIntoView("ciacola-track-font-cycle-add"))
            settle()
            if (runCatching { automator.waitForNode(text = "Installed", timeout = 2.seconds) }.isSuccess) break
            delay(300)
        }
        val wheel = inputFor(window)
        repeat(300) {
            val popup = checkNotNull(automator.findOneByTestTag("Jewel.ComboBox.Popup")?.boundsOnScreen) { "Add popup is open" }
            val item = automator.findByText(family, exact = true).firstOrNull()
            val box = item?.boundsOnScreen
            if (item != null && box != null && box.y >= popup.y && box.y + box.height <= popup.y + popup.height) {
                automator.click(item)
                settle()
                return
            }
            wheel.mouseMove(popup.x + popup.width / 2, popup.y + popup.height / 2)
            wheel.mouseWheel(if (box == null || box.y > popup.y) 3 else -3)
            delay(40)
            settle()
        }
        error("$family never scrolled into the Add popup")
    }

    private suspend fun QaStudio.key(code: Int, vararg modifiers: Int) {
        val keys = inputFor(window)
        modifiers.forEach { keys.keyPress(it); delay(30) }
        keys.keyPress(code)
        delay(50)
        keys.keyRelease(code)
        modifiers.reversed().forEach { delay(20); keys.keyRelease(it) }
        delay(60)
        settle()
    }

    private suspend fun QaStudio.waitFocused(tag: String, what: String) {
        automator.waitUntil(description = what, timeout = 3.seconds) { automator.findOneByTestTag(tag)?.isFocused == true }
    }

    private fun runScenario(preset: DeckThemePreset, theme: String) = runSpectreTest(timeout = 180.seconds) {
        val studio = qa.launchStudio(preset = preset, worker = "font-cycle-$theme", documentFactory = { fixture() to deckSpecimens { } })
        with(studio) {
            restOnBeat(sceneIndex = 0, frameIndex = 1)
            onUi {
                studioWorkspace.inspectorWidthDp = 420f
                val track = controller.snapshot.trackRefsByTrackId.values
                    .filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
                    .single { it.nodeId == "title" }
                controller.selectTrack(track.trackId)
                studioWorkspace.activeTab = StudioInspectorTab.Animate
            }
            settle()
            automator.waitForNode(tag = "ciacola-animate-section-track-font-cycle", timeout = 5.seconds)
            assertEquals(null, automator.findOneByTestTag("ciacola-effect-arg-fonts"), "no comma-separated text field")
            scrollIntoView("ciacola-track-font-cycle-add")
            // The combo box merges its label, so the marker is read as text.
            automator.waitUntil(description = "the undeclared family shows its marker", timeout = 5.seconds) {
                automator.findByText("Not declared", exact = true).size == 1
            }
            paneCrop("font-cycle-$theme-1-undeclared")

            // Add offers only declared fonts that are not in the list yet.
            pick("ciacola-track-font-cycle-add", "Fredoka")
            assertEquals("Comic Sans, Inter, Fredoka", fonts())
            assertEquals("Add font family “Fredoka”", store.undoLabel)

            // An installed family is added and declared as a system font, in one undo step.
            val declaredBefore = store.document.fonts
            val installed = DeckFontFamilyChoices.installedFamilies(
                InstalledFontFamilies.System.families(),
                DeckFontFamilyChoices.declaredFamilies(declaredBefore),
            ).first()
            pickInstalled(installed)
            assertEquals("Comic Sans, Inter, Fredoka, $installed", fonts())
            assertEquals("Add font family “$installed”", store.undoLabel)
            assertEquals(DeckFontDeclaration(family = installed, system = true, fallback = "Inter"), store.document.fonts.last())
            scrollIntoView("ciacola-track-font-cycle-add")
            paneCrop("font-cycle-$theme-2-installed")
            onUi { store.undo() }
            settle()
            assertEquals("Comic Sans, Inter, Fredoka", fonts(), "one undo takes the installed family out of the list")
            assertEquals(declaredBefore, store.document.fonts, "the same undo takes back its declaration")

            // Esc closes the Add popup and gives the keyboard back to the picker.
            automator.click(scrollIntoView("ciacola-track-font-cycle-add"))
            settle()
            automator.waitForNode(text = "JetBrains Mono", timeout = 3.seconds)
            key(KeyEvent.VK_ESCAPE)
            automator.waitUntil(description = "the Add popup closes", timeout = 3.seconds) {
                automator.findByText("JetBrains Mono", exact = true).isEmpty()
            }
            waitFocused("ciacola-track-font-cycle-add", "the Add picker keeps the keyboard after Esc")

            // The rows are one Tab stop: Shift+Tab from Add lands on the list, not on a button inside it.
            key(KeyEvent.VK_TAB, KeyEvent.VK_SHIFT)
            waitFocused("ciacola-track-font-cycle-list", "Shift+Tab from Add reaches the font list")
            // End goes to the last row's Remove; Left skips its disabled Move down and reaches Move up.
            key(KeyEvent.VK_END)
            key(KeyEvent.VK_LEFT)
            key(KeyEvent.VK_ENTER)
            assertEquals("Comic Sans, Fredoka, Inter", fonts(), "Enter on Move up moves Fredoka up")
            assertEquals("Move font family “Fredoka” up", store.undoLabel)

            // One Tab leaves the whole list for Add font family.
            key(KeyEvent.VK_TAB)
            waitFocused("ciacola-track-font-cycle-add", "one Tab leaves the font list for Add")

            // Back in the list, the undeclared family is removed with the keyboard and the list keeps the keyboard.
            key(KeyEvent.VK_TAB, KeyEvent.VK_SHIFT)
            waitFocused("ciacola-track-font-cycle-list", "Shift+Tab returns to the font list")
            key(KeyEvent.VK_HOME)
            key(KeyEvent.VK_RIGHT)
            key(KeyEvent.VK_RIGHT)
            key(KeyEvent.VK_ENTER)
            assertEquals("Fredoka, Inter", fonts())
            assertEquals("Remove font family “Comic Sans”", store.undoLabel)
            assertTrue(automator.findByText("Not declared", exact = true).isEmpty(), "no undeclared family is left")
            waitFocused("ciacola-track-font-cycle-list", "the font list keeps the keyboard after Remove")
            scrollIntoView("ciacola-track-font-cycle-add")
            paneCrop("font-cycle-$theme-3-edited")

            onUi { store.undo() }
            settle()
            assertEquals("Comic Sans, Fredoka, Inter", fonts(), "one undo restores the removed family")
        }
    }

    @Test
    fun fontCycleListInTheDarkChrome() = runScenario(DeckThemePreset.StageDark, "dark")

    @Test
    fun fontCycleListInTheLightChrome() = runScenario(DeckThemePreset.KeynoteLight, "light")
}
