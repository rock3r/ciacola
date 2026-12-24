package dev.sebastiano.ciacola.document

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** The slides that zoom thumbnails draw, and the check and still key of the slide the thumbnails are on. */
class ZoomedSlidesTest {

    private fun card(target: String, builds: List<Build> = emptyList()) =
        NodeSpec(id = "card", frame = FrameSpec(400.0, 200.0, 960.0, 540.0), zoom = ZoomPayload(target = target), builds = builds)

    private fun deck(cardOnFirst: NodeSpec, detail: SlideSpec = SlideSpec(id = "detail")) = DeckDocument(
        id = "zoomed-slides",
        slides = listOf(
            SlideSpec(id = "first", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(cardOnFirst)),
            // Keeps `detail` from being a neighbour of `first`, whose nodes the key has anyway.
            SlideSpec(id = "between"),
            detail,
            SlideSpec(id = "other"),
            SlideSpec(id = "back", reprise = "detail"),
        ),
    )

    private fun keyOfFirst(document: DeckDocument, images: Map<String, String> = emptyMap()) =
        SegmentPlanner.slideLintCacheKey(document, 0, assetFingerprints = images)

    @Test
    fun `the targets of every beat are listed and a return slide is filled in`() {
        val retarget = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("zoom") { put("target", "back") } })
        val detail = SlideSpec(id = "detail", nodes = listOf(NodeSpec(id = "label", text = TextPayload(RichTextValue.Plain("Hi")))))
        val document = deck(card("other", listOf(retarget)), detail)

        val zoomed = document.zoomedSlides(document.slides.first())

        assertEquals(listOf("other", "back"), zoomed.map { it.id })
        assertEquals(listOf("label"), zoomed.last().nodes.map { it.id })
        assertEquals(emptyList(), document.zoomedSlides(document.slides[1]))
    }

    @Test
    fun `an edit of the slide in the thumbnail changes the key`() {
        val white = SlideSpec(id = "detail", background = Fill.Solid("#FFFFFF"))
        for (target in listOf("detail", "back")) {
            val before = keyOfFirst(deck(card(target), white))
            assertNotEquals(before, keyOfFirst(deck(card(target), white.copy(background = Fill.Solid("#000000")))), "target $target")
            assertEquals(before, keyOfFirst(deck(card(target), white.copy(title = "New", beats = listOf(BeatSpec(notes = "Say it"))))), "notes, $target")
        }
        assertEquals(
            keyOfFirst(deck(card("other"), white)),
            keyOfFirst(deck(card("other"), white.copy(background = Fill.Solid("#000000")))),
            "a slide that no thumbnail shows",
        )
    }

    @Test
    fun `a changed image or palette of the slide in the thumbnail changes the key`() {
        val photo = SlideSpec(id = "detail", palette = "p", nodes = listOf(NodeSpec(id = "photo", image = ImagePayload(src = "photo.png"))))
        val document = deck(card("detail"), photo)
        assertNotEquals(keyOfFirst(document, mapOf("photo.png" to "h1")), keyOfFirst(document, mapOf("photo.png" to "h2")))
        fun withPalette(color: String) = document.copy(palettes = mapOf("p" to SlidePaletteSpec(canvas = color)))
        assertNotEquals(keyOfFirst(withPalette("#FFFFFF")), keyOfFirst(withPalette("#000000")))
    }
}
