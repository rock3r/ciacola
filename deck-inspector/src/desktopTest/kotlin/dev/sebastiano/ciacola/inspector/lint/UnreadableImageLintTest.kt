package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.ImageFillSpec
import dev.sebastiano.ciacola.document.ImagePayload
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.PlaybackAction
import dev.sebastiano.ciacola.document.SlideSpec
import java.awt.image.BufferedImage
import java.nio.file.Files
import java.nio.file.Path
import javax.imageio.ImageIO
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** A file that is there but is not an image leaves a hole on the slide, so the check reports it. */
class UnreadableImageLintTest {
    private val assets: Path = Files.createTempDirectory("unreadable-image")

    @AfterTest
    fun cleanUp() {
        assets.toFile().deleteRecursively()
    }

    private fun node(id: String, src: String, builds: List<Build> = emptyList()) =
        NodeSpec(id = id, frame = FrameSpec(0.0, 0.0, 100.0, 100.0), image = ImagePayload(src), builds = builds)

    private fun deck(vararg nodes: NodeSpec, background: Fill? = null): DeckDocument {
        val slide = SlideSpec(id = "s", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes.toList())
        return DeckDocument(id = "d", slides = listOf(if (background == null) slide else slide.copy(background = background)))
    }

    private fun writePhoto(name: String) =
        ImageIO.write(BufferedImage(4, 4, BufferedImage.TYPE_INT_RGB), "png", assets.resolve(name).toFile())

    private fun writeText(name: String, text: String) = Files.writeString(assets.resolve(name), text)

    private fun List<DocumentLintIssue>.unreadable() = filter { it.code == "UNREADABLE_IMAGE" }

    @Test
    fun `files that are not images are reported wherever the slide shows them`() {
        writePhoto("good.png")
        writeText("good.svg", """<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 10 10"><rect width="10" height="10"/></svg>""")
        writeText("page.jpg", "<html>Not found</html>")
        writeText("empty.png", "")
        writeText("broken.svg", "not an svg")
        writeText("clip.webp", "not a clip")
        val swap = Build.Change(beat = 1, set = buildJsonObject { putJsonObject("image") { put("src", "page.jpg") } })
        val play = Build.Playback(beat = 1, action = PlaybackAction.Play)
        val doc = deck(
            node("ok", "good.png"),
            node("ok-svg", "good.svg"),
            node("missing", "gone.png"),
            node("page", "page.jpg"),
            node("empty", "empty.png"),
            node("svg", "broken.svg"),
            node("swapped", "good.png", listOf(swap)),
            node("clip", "clip.webp", listOf(play)),
            background = Fill.Image(ImageFillSpec("page.jpg")),
        )
        DocumentDeckLintEngine().use { engine ->
            val slideCheck = runBlocking { engine.lintSingleSlide(document = doc, slideIndex = 0, assetsDir = assets) }.issues
            val deckCheck = runBlocking { engine.lintFullDeck(document = doc, assetsDir = assets) }.issues
            for (issues in listOf(slideCheck, deckCheck)) {
                assertEquals(setOf(null, "page", "empty", "svg", "swapped", "clip"), issues.unreadable().map { it.nodeId }.toSet())
                assertEquals(6, issues.unreadable().size)
                assertEquals(emptyList(), issues.filter { it.code.startsWith("CLIP_") }, "one finding for one bad file")
            }
        }
    }

    @Test
    fun `the finding goes away when the file is replaced`() {
        writeText("photo.png", "still being copied")
        val doc = deck(node("photo", "photo.png"))
        DocumentDeckLintEngine().use { engine ->
            fun check() = runBlocking { engine.lintSingleSlide(document = doc, slideIndex = 0, assetsDir = assets) }.issues.unreadable()
            assertEquals(listOf("photo"), check().map { it.nodeId })
            writePhoto("photo.png")
            assertEquals(emptyList(), check())
        }
    }
}
