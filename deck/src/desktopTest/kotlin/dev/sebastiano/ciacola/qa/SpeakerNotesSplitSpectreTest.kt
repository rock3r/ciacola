package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.studio.DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION
import dev.sebastiano.ciacola.studio.SpeakerNotesPanelTags
import dev.sebastiano.ciacola.studio.StudioInspectorPaneTags
import dev.sebastiano.ciacola.studio.StudioInspectorTab
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.Point
import java.awt.Rectangle
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import org.junit.Rule

/**
 * The divider above Speaker Notes in a real Studio window: dragging it up makes the notes taller
 * and saves the position, collapsing the notes leaves only their header, and expanding them puts
 * the divider back. Screenshots go to the QA evidence directory; each path is printed as
 * `NOTES_SPLIT_EVIDENCE`.
 */
class SpeakerNotesSplitSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    private fun QaStudio.boundsOf(tag: String): Rectangle =
        checkNotNull(automator.findOneByTestTag(tag)?.boundsOnScreen) { "$tag is on screen" }

    private suspend fun QaStudio.shot(name: String) {
        val file = saveScreenshot(name)
        println("NOTES_SPLIT_EVIDENCE ${file.absolutePath}")
    }

    @Test
    fun draggingTheDividerUpGrowsTheNotesAndCollapsingLeavesOnlyTheHeader(): Unit = runSpectreTest(timeout = 120.seconds) {
        with(qa.launchStudio(worker = "notes-split")) {
            restOnBeat(sceneIndex = 0, frameIndex = 0)
            val saved = mutableListOf<Float>()
            onUi {
                studioWorkspace.activeTab = StudioInspectorTab.Design
                studioWorkspace.onSpeakerNotesSplitPersisted = { saved += it }
            }
            settle()
            automator.waitForNode(tag = StudioInspectorPaneTags.NOTES_SPLIT, timeout = 5.seconds)
            settle()
            val before = boundsOf(StudioInspectorPaneTags.NOTES_PANE)
            val field = boundsOf(SpeakerNotesPanelTags.FIELD)
            assertTrue(field.y + field.height >= before.y + before.height - 14, "the field fills its pane: $field in $before")
            println("NOTES_SPLIT default notesPane=$before field=$field")
            shot("notes-split-1-default.png")

            // Grab the divider just above its line and drag it up by 200 px.
            val grab = Point(before.x + before.width / 2, before.y - 3)
            awtDrag(grab, Point(grab.x, grab.y - 200), steps = 20)
            settle()
            delay(800)
            settle()
            val taller = boundsOf(StudioInspectorPaneTags.NOTES_PANE)
            val tallerField = boundsOf(SpeakerNotesPanelTags.FIELD)
            println("NOTES_SPLIT dragged notesPane=$taller field=$tallerField saved=$saved")
            assertTrue(taller.height >= before.height + 150, "the notes grew: $before -> $taller")
            assertTrue(tallerField.height >= field.height + 150, "the field grew with its pane: $field -> $tallerField")
            assertEquals(1, saved.size, "the position is saved once the divider rests")
            assertTrue(saved.single() < DEFAULT_SPEAKER_NOTES_SPLIT_FRACTION)
            shot("notes-split-2-dragged-taller.png")

            // Collapse: only the header stays, at the bottom, and the divider goes away.
            automator.click(automator.waitForNode(tag = "${SpeakerNotesPanelTags.SECTION}-header", timeout = 5.seconds))
            settle()
            automator.waitUntil(description = "collapsing removes the split", timeout = 5.seconds) {
                automator.findOneByTestTag(StudioInspectorPaneTags.NOTES_SPLIT) == null
            }
            assertNull(automator.findOneByTestTag(SpeakerNotesPanelTags.FIELD), "the field is hidden")
            val header = boundsOf("${SpeakerNotesPanelTags.SECTION}-header")
            val inspector = boundsOf("ciacola-studio-unified-inspector")
            assertTrue(abs((header.y + header.height) - (inspector.y + inspector.height)) <= 2, "the header sits at the bottom: $header in $inspector")
            shot("notes-split-3-collapsed.png")

            // Expand: the divider comes back where the author left it.
            automator.click(automator.waitForNode(tag = "${SpeakerNotesPanelTags.SECTION}-header", timeout = 5.seconds))
            settle()
            automator.waitForNode(tag = StudioInspectorPaneTags.NOTES_SPLIT, timeout = 5.seconds)
            settle()
            val restored = boundsOf(StudioInspectorPaneTags.NOTES_PANE)
            println("NOTES_SPLIT restored notesPane=$restored")
            assertTrue(abs(restored.y - taller.y) <= 2, "expanding restores the divider: $taller -> $restored")
        }
    }
}
