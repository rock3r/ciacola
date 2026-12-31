package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.core.paths.reviewsDir
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.Json

/** The record of the old review folders that were copied, when Studio cannot read it. */
class OldReviewFoldersRecordTest {
    private val root: Path = Files.createTempDirectory("ciacola-copied-folders-").toRealPath()
    private val appPaths: CiacolaAppPaths = CiacolaAppPaths.resolve(
        property = mapOf(CiacolaAppPaths.HOME_DIR_PROPERTY to root.resolve("home").toString())::get,
        env = { null },
        hostOs = CiacolaAppPaths.HostOs.MacOs,
    )
    private val checkout: Path = Files.createDirectories(root.resolve("checkout")).also {
        Files.writeString(it.resolve("settings.gradle.kts"), "")
        Files.createDirectories(it.resolve(".git"))
    }
    private val record: Path = appPaths.reviewsDir.resolve(COPIED_FOLDERS_FILE_NAME)

    @AfterTest
    fun cleanUp() {
        root.toFile().deleteRecursively()
    }

    /** Opens the deck [id] and returns its review folder. */
    private fun open(id: String): Path {
        val file = checkout.resolve("talks/$id.deck.json")
        if (!Files.exists(file)) {
            Files.createDirectories(file.parent)
            Files.writeString(file, """{"format":1,"id":"$id","title":"Talk","slides":[{"id":"s1"}]}""")
        }
        return reviewDirForDeckFile(appPaths.reviewsDir, id, file, appPaths = appPaths, launchDir = checkout) { null }
    }

    private fun writeOld(id: String, vararg comments: String) = write(checkout.resolve(".storyboard/decks/$id"), id, *comments)

    private fun write(folder: Path, id: String, vararg comments: String) {
        val list = comments.map { comment ->
            SlideReviewComment(
                id = comment,
                sceneIndex = 0,
                frameIndex = 0,
                sceneCount = 1,
                frameCount = 1,
                stageX = 0f,
                stageY = 0f,
                target = ReviewTargetHit(kind = "Text", label = "Title"),
                note = "Note",
                createdAt = "2026-01-01T00:00:00Z",
                deckFilePath = checkout.resolve("talks/$id.deck.json").toString(),
            )
        }
        Files.createDirectories(folder)
        Files.writeString(folder.resolve(COMMENTS), Json.encodeToString(list))
    }

    private fun ids(folder: Path): List<String> =
        Json.decodeFromString<List<SlideReviewComment>>(Files.readString(folder.resolve(COMMENTS))).map { it.id }

    @Test
    fun `an unreadable record brings no deleted comment back and is not replaced`() {
        writeOld(FIRST, "rc-1", "rc-2")
        val first = open(FIRST)
        assertEquals(listOf("rc-1", "rc-2"), ids(first))
        write(first, FIRST, "rc-2")
        val readable = Files.readAllBytes(record)
        // Not text in UTF-8, so reading it fails for every user and on every system.
        val unreadable = byteArrayOf(0xFF.toByte(), 0xFE.toByte())
        Files.write(record, unreadable)

        writeOld(SECOND, "rc-3")
        assertEquals(first, open(FIRST), "the deck opens anyway")
        val second = open(SECOND)
        assertEquals(listOf("rc-2"), ids(first), "the author deleted rc-1")
        assertFalse(Files.exists(second.resolve(COMMENTS)), "a copy could not be recorded")
        assertContentEquals(unreadable, Files.readAllBytes(record))

        // Readable again: nothing was lost, and the other deck gets its comments.
        Files.write(record, readable)
        assertEquals(first, open(FIRST))
        assertEquals(listOf("rc-2"), ids(first))
        assertEquals(listOf("rc-3"), ids(open(SECOND)))
    }

    @Test
    fun `with a damaged record the comments still come over and the damaged file is kept`() {
        writeOld(FIRST, "rc-1")
        Files.createDirectories(record.parent)
        Files.writeString(record, "{\"cut off")

        val first = open(FIRST)

        assertEquals(listOf("rc-1"), ids(first))
        assertEquals("{\"cut off", Files.readString(record.resolveSibling("review-copied-folders.corrupt.json")))
        val folders = Json.decodeFromString<Map<String, String>>(Files.readString(record))
        assertEquals(listOf(first.toString()), folders.values.toList())
    }

    @Test
    fun `a good record keeps the entries of the other decks`() {
        writeOld(FIRST, "rc-1")
        writeOld(SECOND, "rc-2")
        val first = open(FIRST)
        val second = open(SECOND)

        val folders = Json.decodeFromString<Map<String, String>>(Files.readString(record))
        assertEquals(setOf(first.toString(), second.toString()), folders.values.toSet())
        assertTrue(Files.notExists(record.resolveSibling("review-copied-folders.corrupt.json")))
    }

    private companion object {
        const val FIRST = "record-first-talk"
        const val SECOND = "record-second-talk"
        const val COMMENTS = "review-comments.json"
    }
}
