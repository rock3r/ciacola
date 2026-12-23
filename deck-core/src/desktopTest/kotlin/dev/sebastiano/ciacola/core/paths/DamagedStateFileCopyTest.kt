package dev.sebastiano.ciacola.core.paths

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.name
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** Each damaged version of a state file is kept once, and a later one never replaces it. */
class DamagedStateFileCopyTest {
    private val dir: Path = Files.createTempDirectory("ciacola-damaged-state-")
    private val file: Path = dir.resolve("session.json")

    @AfterTest
    fun cleanUp() {
        dir.toFile().deleteRecursively()
    }

    private fun damage(text: String): Path? {
        Files.writeString(file, text)
        return copyDamagedStateFile(file)
    }

    @Test
    fun `a second damaged file keeps the copy of the first one`() {
        assertEquals("session.corrupt.json", damage("{ first")?.name)
        assertEquals("session.corrupt-2.json", damage("{ second")?.name)

        assertEquals("{ first", Files.readString(dir.resolve("session.corrupt.json")))
        assertEquals("{ second", Files.readString(dir.resolve("session.corrupt-2.json")))
    }

    @Test
    fun `the same damaged file is copied only once`() {
        repeat(3) { damage("{ same") }

        val copies = Files.list(dir).use { files -> files.map { it.name }.filter { "corrupt" in it }.toList() }
        assertEquals(listOf("session.corrupt.json"), copies)
    }
}
