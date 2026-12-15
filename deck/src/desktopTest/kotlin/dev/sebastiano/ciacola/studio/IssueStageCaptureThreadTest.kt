package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.SideEffect
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.SpecimenPayload
import dev.sebastiano.ciacola.document.deckSpecimens
import java.awt.EventQueue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * The Issues panel's "Send to Review" capture renders an offscreen scene. Compose runs that
 * scene's delayed layout-rect callbacks on the AWT event thread, so the capture must compose and
 * lay out there too, even when it is called from another thread.
 */
class IssueStageCaptureThreadTest {

    @Test
    fun `an issue capture from another thread composes on the AWT event thread`() {
        assertFalse(EventQueue.isDispatchThread())
        val composedOnEventThread = mutableListOf<Boolean>()
        val specimens = deckSpecimens {
            specimen("test.probe") {
                content { SideEffect { synchronized(composedOnEventThread) { composedOnEventThread += EventQueue.isDispatchThread() } } }
            }
        }
        val document = DeckDocument(
            id = "issue-capture-thread",
            title = "Issue capture thread",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", colors = mapOf("background" to "#111827"))),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    title = "Probe",
                    background = Fill.Solid("#111827"),
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "s1:probe",
                            frame = FrameSpec(x = 100.0, y = 100.0, w = 200.0, h = 100.0),
                            specimen = SpecimenPayload(ref = "test.probe"),
                        ),
                    ),
                ),
            ),
        )

        val bitmap = renderIssueStageBitmapInProcess(
            document = document,
            themeName = "dark",
            specimens = specimens,
            assetsRootDir = null,
            fontsDir = null,
            sceneIndex = 0,
            beatIndex = 0,
            widthPx = 320,
            heightPx = 180,
        )

        assertNotNull(bitmap, "The capture must render")
        assertEquals(320, bitmap.width)
        val threads = synchronized(composedOnEventThread) { composedOnEventThread.toList() }
        assertTrue(threads.isNotEmpty() && threads.all { it }, "The capture must compose on the AWT event thread: $threads")
    }
}
