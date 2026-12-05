package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Deleting a hub whose reprise keeps clip, simulation and specimen state from later hub beats. */
class DeckSlideDeleteRepriseTest {

    private val specimens = DeckSpecimenRegistry(
        listOf(
            SpecimenDeclaration(
                id = "grower",
                label = "Grower",
                params = emptyList(),
                tracks = listOf(TrackHandle(name = "grow", beat = 2, durationMs = 300), TrackHandle(name = "fade", beat = 0, durationMs = 300)),
                loops = emptyList(),
                content = {},
            ),
        ),
    )

    private val clipBuilds = listOf(
        Build.Playback(beat = 1, action = PlaybackAction.Play),
        Build.Playback(beat = 2, action = PlaybackAction.Pause, atMs = 3000),
    )

    private fun deck() = DeckDocument(
        id = "reprise-delete",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        defaultTheme = "dark",
        slides = listOf(
            SlideSpec(
                id = "a",
                nodes = listOf(NodeSpec(id = "t", frame = FrameSpec(0.0, 0.0, 100.0, 40.0), text = TextPayload(RichTextValue.Plain("A")))),
            ),
            SlideSpec(
                id = "hub",
                beats = listOf(BeatSpec(), BeatSpec(), BeatSpec()),
                nodes = listOf(
                    NodeSpec(id = "clip", frame = FrameSpec(0.0, 0.0, 320.0, 180.0), image = ImagePayload(src = "clip.webp"), builds = clipBuilds),
                    NodeSpec(
                        id = "fx",
                        frame = FrameSpec(400.0, 0.0, 100.0, 100.0),
                        particles = ParticlesPayload(emitters = listOf(ParticleEmitterSpec(id = "e", rate = 10.0))),
                        builds = listOf(Build.Sim(beat = 2, action = SimAction.Stop, target = "e")),
                    ),
                    NodeSpec(
                        id = "spec",
                        frame = FrameSpec(0.0, 300.0, 200.0, 200.0),
                        specimen = SpecimenPayload(ref = "grower", tracks = mapOf("fade" to SpecimenTrackOverride(beat = 1, durationMs = 500))),
                    ),
                ),
            ),
            SlideSpec(id = "back", reprise = "hub"),
        ),
    )

    @Test
    fun deletingAHubWithLateClipSimAndSpecimenStateKeepsTheRepriseSettledAndValid() {
        val doc = deck()
        val store = DeckDocumentStore(specimens = specimens).apply { loadInitial(doc) }
        assertTrue(
            store.edit("Delete slide") { DeckSlideEdits.deleteSlide(it, "hub", specimens).first },
            "the delete was rejected: ${store.lastRejectedEditErrors}",
        )

        val after = store.document
        val loadErrors = DeckDocumentCodec.validate(after, specimens).filter { it.severity == IssueSeverity.LoadError }
        assertTrue(loadErrors.isEmpty(), "$loadErrors")
        val back = after.slides.single { it.id == "back" }
        assertNull(back.reprise)
        assertEquals(1, back.beats.size)

        // The clip rests where the reprise showed it: paused at 3 s, as on the hub's last beat.
        val clip = back.nodes.single { it.id == "clip" }
        assertEquals(clipBuilds.map { it.withBeat(0) }, clip.builds)
        val image = ImagePayload(src = "clip.webp")
        assertEquals(ClipPlayback.stateAtBeat(image, clipBuilds, 2), ClipPlayback.stateAtBeat(image, clip.builds, 0))

        // The simulation build still runs, now on the slide's only beat.
        assertEquals(listOf(Build.Sim(beat = 0, action = SimAction.Stop, target = "e")), back.nodes.single { it.id == "fx" }.builds)

        // Every specimen track, declared or overridden, has run by the slide's resting beat.
        val tracks = back.nodes.single { it.id == "spec" }.specimen!!.tracks
        assertEquals(setOf("grow", "fade"), tracks.keys)
        assertTrue(tracks.values.all { it.beat == 0 }, "$tracks")
        assertEquals(500, tracks.getValue("fade").durationMs)

        // The saved document round-trips and loads with no errors.
        val reloaded = assertIs<DeckDecodeResult.Success>(DeckDocumentCodec.decode(CanonicalJson.print(after), specimens = specimens))
        assertEquals(after, reloaded.document)

        store.undo()
        assertEquals(doc, store.document)
    }
}
