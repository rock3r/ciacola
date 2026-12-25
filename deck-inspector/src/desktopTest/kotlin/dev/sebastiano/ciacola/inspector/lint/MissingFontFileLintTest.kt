package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.IssueSeverity
import dev.sebastiano.ciacola.document.SlideSpec
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeBytes
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking

/** Lint warns about a declared font whose file the renderer cannot find (#34). */
class MissingFontFileLintTest {
    private val deckDir: Path = Files.createTempDirectory("ciacola-missing-font")

    @AfterTest
    fun cleanUp() {
        deckDir.toFile().deleteRecursively()
    }

    private val present = DeckFontDeclaration(family = "Present", src = "fonts/Present.ttf")
    private val missing = DeckFontDeclaration(family = "Missing", src = "fonts/Missing-Regular.ttf")

    private fun deck() = DeckDocument(
        id = "talk",
        title = "Talk",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        fonts = listOf(present, missing, DeckFontDeclaration(family = "Menlo", system = true, fallback = "Inter")),
        slides = listOf(SlideSpec(id = "s1")),
    )

    @Test
    fun lintReportsADeclaredFontWhoseFileIsMissing() {
        deckDir.resolve("talk.assets/fonts").createDirectories().resolve("Present.ttf").writeBytes(byteArrayOf(0, 1, 0, 0))

        val issues = missingFontFileIssues(deck(), deckDir)
        assertEquals(1, issues.size, "only the missing file is reported, not the embedded or system one: $issues")
        val issue = issues.single()
        assertEquals("FONT_FILE_NOT_FOUND", issue.code)
        assertEquals(IssueSeverity.LintWarning, issue.severity)
        assertEquals("<root>/fonts/Missing", issue.address)
        assertTrue("fonts/Missing-Regular.ttf" in issue.message, issue.message)
        assertTrue(deckDir.toAbsolutePath().normalize().toString() in issue.message, "names the deck folder: ${issue.message}")

        val report = runBlocking { DocumentDeckLintEngine().use { it.lintFullDeck(deck(), deckDir = deckDir) } }
        assertTrue(report.issues.any { it.code == "FONT_FILE_NOT_FOUND" }, "the full-deck lint shows it: ${report.issues}")
    }

    @Test
    fun lintFindsTheFontsOfARenamedDeckInItsOwnFolder() {
        val renamed = deckDir.resolve("talk-2026.assets")
        renamed.resolve("fonts").createDirectories().resolve("Present.ttf").writeBytes(byteArrayOf(0, 1, 0, 0))

        val report = runBlocking {
            DocumentDeckLintEngine().use { it.lintFullDeck(deck(), deckDir = deckDir, assetsDir = renamed) }
        }
        val issue = report.issues.filter { it.code == "FONT_FILE_NOT_FOUND" }.distinctBy { it.detail }.single()
        assertTrue("fonts/Missing-Regular.ttf" in issue.detail, issue.detail)
        assertTrue(renamed.toString() in issue.detail, "names the folder that was searched: ${issue.detail}")
    }

    @Test
    fun aDeckThatIsNotAFileIsNotChecked() {
        assertTrue(missingFontFileIssues(deck(), deckDir = null).isEmpty())
    }
}
