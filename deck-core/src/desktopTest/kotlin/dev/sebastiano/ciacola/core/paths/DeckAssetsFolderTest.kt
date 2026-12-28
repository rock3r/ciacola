package dev.sebastiano.ciacola.core.paths

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class DeckAssetsFolderTest {
    private val dir: Path = Files.createTempDirectory("ciacola-deck-assets-folder").toAbsolutePath().normalize()
    private val renamed: Path = dir.resolve("talk-2026.deck.json")

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    @Test
    fun theFolderNamedAfterTheFileComesFirst() {
        dir.resolve("talk.assets").createDirectories()
        val own = dir.resolve("talk-2026.assets").createDirectories()

        assertEquals(own, existingDeckAssetsFolder(renamed, "talk"))
    }

    @Test
    fun capitalLettersInTheEndingAreNotPartOfTheName() {
        dir.resolve("talk.assets").createDirectories()
        val own = dir.resolve("talk-2026.assets").createDirectories()

        assertEquals(own, existingDeckAssetsFolder(dir.resolve("talk-2026.DECK.JSON"), "talk"))
    }

    @Test
    fun theFolderNamedAfterTheIdIsTheFallback() {
        val byId = dir.resolve("talk.assets").createDirectories()

        assertEquals(byId, existingDeckAssetsFolder(renamed, "talk"))
    }

    @Test
    fun anotherDecksFolderIsNotUsed() {
        dir.resolve("other.assets").createDirectories()

        assertNull(existingDeckAssetsFolder(renamed, "talk"))
    }
}
