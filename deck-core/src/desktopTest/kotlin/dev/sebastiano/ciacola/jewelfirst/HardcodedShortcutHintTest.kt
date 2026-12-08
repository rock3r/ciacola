package dev.sebastiano.ciacola.jewelfirst

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Finds shortcut hints written by hand inside string literals, such as `"Toggle Timeline (F5)"`,
 * `"Close (Esc)"` or `"(⌘K)"`. A hand-written hint goes stale when the keymap changes. Studio reads
 * hints from the keymap instead: `StudioKeymap.shortcutText` for tooltips (with `ShortcutTooltip`)
 * and `StudioKeymap.labelWithShortcut` for native menu items and inline labels.
 *
 * Only a bracketed hint that is nothing but a shortcut counts, so prose such as
 * `"(Esc returns to Edit)"` and interpolated hints such as `"($shortcut)"` pass.
 */
object HardcodedShortcutHints {
    private val StringLiteral = Regex("\"(?:[^\"\\\\]|\\\\.)*\"")

    /** `(F5)`, `(Esc)`, `(⌘K)`, `(⇧⌘E)`, `(Ctrl+K)`, `(Shift+F5)`, `(Cmd+Shift+V)`… */
    val Hint = Regex(
        """\(\s*(?:F\d{1,2}|Esc|Escape|(?:[⌘⌥⇧⌃]+|(?:Ctrl|Cmd|Alt|Option|Shift|Meta)\+)+[^\s)]+)\s*\)""",
    )

    /** One `path:line: text` entry per hand-written hint in [text]; comment lines are skipped. */
    fun scan(path: String, text: String): List<String> = text.lineSequence().withIndex().flatMap { (index, line) ->
        val trimmed = line.trimStart()
        if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) return@flatMap emptySequence()
        StringLiteral.findAll(line).flatMap { literal -> Hint.findAll(literal.value) }
            .map { "$path:${index + 1}: ${it.value}" }
    }.toList()
}

/**
 * Fails when Studio UI code writes a shortcut hint by hand instead of reading it from the keymap.
 * It covers the same files as the Jewel-first check and runs with `:deck-core:jewelFirstCheck`.
 */
class HardcodedShortcutHintTest {
    @Test
    fun `scanner finds hand-written hints and ignores prose and lookups`() {
        val source = """
            val a = Text("Toggle Timeline (F5)")
            val b = Tooltip(tooltip = { Text("Close (Esc)") })
            val c = "Quick jump (⌘K)" + "Undo (Ctrl+Z)" + "(⇧⌘E)"
            val d = "Present (Esc returns to Edit)"
            val e = "Timeline (${'$'}shortcut)"
            val f = keymap.labelWithShortcut("Show Deck Linter", StudioActions.Issues)
            // A comment may say "Timeline (F9)".
             * KDoc may say "Timeline (F9)" too.
        """.trimIndent()
        val found = HardcodedShortcutHints.scan("Example.kt", source).map { it.substringAfter(": ") }
        assertEquals(listOf("(F5)", "(Esc)", "(⌘K)", "(Ctrl+Z)", "(⇧⌘E)"), found)
    }

    @Test
    fun `Studio UI reads shortcut hints from the keymap`() {
        val root = repositoryRoot()
        val checker = JewelFirstChecker()
        assertTrue(JewelFirstRules.scanRoots.all { File(root, it).isDirectory }, "Missing Studio module folder under $root")
        val hits = JewelFirstRules.scanRoots.asSequence()
            .map { File(root, it) }
            .flatMap { dir -> dir.walkTopDown().onEnter { it.name != "build" && !it.name.startsWith(".") } }
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).invariantSeparatorsPath to it }
            .filter { (path, _) -> checker.isInScope(path) }
            .flatMap { (path, file) -> HardcodedShortcutHints.scan(path, file.readText()) }
            .sorted()
            .toList()
        if (hits.isNotEmpty()) {
            fail(
                "Shortcut hints written by hand in Studio UI strings. Read them from the keymap instead " +
                    "(StudioKeymap.shortcutText with ShortcutTooltip, or StudioKeymap.labelWithShortcut):\n" +
                    hits.joinToString("\n"),
            )
        }
    }

    private fun repositoryRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "deck-core").isDirectory) return dir
            dir = dir.parentFile
        }
        fail("Cannot find the repository root above ${System.getProperty("user.dir")}")
    }
}
