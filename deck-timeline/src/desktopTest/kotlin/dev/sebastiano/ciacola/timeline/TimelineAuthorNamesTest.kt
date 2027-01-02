package dev.sebastiano.ciacola.timeline

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ChartPayload
import dev.sebastiano.ciacola.document.ChartType
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.HistoryActionNames
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.ShapeGeometry
import dev.sebastiano.ciacola.document.ShapePayload
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TablePayload
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.ZoomPayload
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The timeline names elements and font axes the way the author does, never by id or tag (#180). */
class TimelineAuthorNamesTest {

    @Test
    fun `an element's own name wins over its id`() {
        val named = NodeSpec(id = "s1-shape-3", name = "Logo", shape = ShapePayload(geometry = ShapeGeometry.Rect))
        assertEquals("Logo", TimelineDisplayNames.nodeName(named, named.id))
        val text = NodeSpec(id = "t-9", name = "Headline", text = TextPayload(value = RichTextValue.Plain("A long sentence")))
        assertEquals("Headline", TimelineDisplayNames.nodeName(text, text.id))
    }

    @Test
    fun `a table, a chart and a zoom have the name that the Design tab shows`() {
        val table = NodeSpec(id = "t", table = TablePayload(rows = listOf(listOf("Tool", "Time"), listOf("Make", "50 s"))))
        val chart = NodeSpec(id = "c", chart = ChartPayload(type = ChartType.Line))
        val zoom = NodeSpec(id = "z", zoom = ZoomPayload(target = "s2"))
        assertEquals(
            listOf("Table · 2 × 2", "Chart · Line", "Zoom"),
            listOf(table, chart, zoom).map { TimelineDisplayNames.nodeName(it, it.id) },
        )
    }

    @Test
    fun `axis and effect argument undo names use words, not OpenType tags or keys`() {
        val doc = DeckDocument(
            id = "axes",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "t",
                            frame = FrameSpec(100.0, 100.0, 400.0, 100.0),
                            text = TextPayload(value = RichTextValue.Plain("Axes")),
                            builds = listOf(
                                Build.Change(beat = 1, set = buildJsonObject { put("opacity", 0.5) }),
                                Build.Emphasis(beat = 1, effect = "axisWave"),
                            ),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        val refs = controller.snapshot.trackRefsByTrackId.values.filterIsInstance<DocumentTimelineTrackRef.SlideBuildTrack>()
        val change = refs.first { it.nodeId == "t" && it.buildIndex == 0 }
        val wave = refs.first { it.nodeId == "t" && it.buildIndex == 1 }

        controller.setChangeAxisTarget(change, "wdth", "Width", 80.0)
        assertEquals("Undo Set width target", HistoryActionNames.undoTitle(store.undoLabel))
        controller.setChangeAxisTarget(change, "wdth", "Width", null)
        assertEquals("Undo Reset width target", HistoryActionNames.undoTitle(store.undoLabel))

        controller.setAxisPresetArg(wave, "amplitude", JsonPrimitive(20.0), label = DocumentTimelineAxisEdits.axisUnitArgLabel("amplitude"))
        assertEquals("Undo Set swing", HistoryActionNames.undoTitle(store.undoLabel))
        controller.setAxisPresetArg(wave, "axisFrom", null)
        val shown = HistoryActionNames.undoTitle(store.undoLabel)
        assertFalse("axisFrom" in shown || "wdth" in shown, shown)
    }

    @Test
    fun `undo names say build step and animation, as the menus do`() {
        val doc = DeckDocument(
            id = "steps",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = listOf(
                SlideSpec(
                    id = "s1",
                    beats = listOf(BeatSpec(), BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "t",
                            frame = FrameSpec(100.0, 100.0, 400.0, 100.0),
                            text = TextPayload(value = RichTextValue.Plain("Steps")),
                            builds = listOf(Build.Enter(beat = 1, effect = "dissolve"), Build.Emphasis(beat = 1, effect = "pulse")),
                        ),
                    ),
                ),
            ),
        )
        val store = DeckDocumentStore(doc, initialLoad = DeckLoadState.Loaded)
        val controller = DocumentTimelineController(store = store)
        fun undoName() = HistoryActionNames.undoTitle(store.undoLabel)

        assertTrue(controller.insertBeat("s1", 2))
        assertEquals("Undo Add Build Step", undoName())
        assertTrue(controller.deleteBeat("s1", 2))
        assertEquals("Undo Delete Build Step", undoName())
        assertTrue(controller.deleteBuild("s1", "t", 1))
        assertEquals("Undo Delete animation", undoName())
    }
}
