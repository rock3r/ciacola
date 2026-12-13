package dev.sebastiano.ciacola.jewelfirst

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Finds shortcut hints written by hand inside string literals, such as `"Toggle Timeline (F5)"`,
 * `"Close (Esc)"`, `"Blackout (B)"` or `"(⌘K)"`. A hand-written hint goes stale when the keymap changes. Studio reads
 * hints from the keymap instead: `StudioKeymap.shortcutText` for tooltips (with `ShortcutTooltip`)
 * and `StudioKeymap.labelWithShortcut` for native menu items and inline labels.
 *
 * Three shapes count:
 * - a bracketed hint that is nothing but keys: `"(F5)"`, `"(B)"`, `"(→ / Space)"`;
 * - "press" followed by keys: `"press Esc / B / W"`;
 * - a modifier or key glyph anywhere in the string: `"⌘-click"`, `"⇧⌘E"`.
 *
 * Prose such as `"(Esc returns to Edit)"` and interpolated hints such as `"($shortcut)"` pass. The
 * keymap files in `ui/shortcut/` are the one place that may spell keys out, so they are not scanned.
 */
object HardcodedShortcutHints {
    private val StringLiteral = Regex("\"(?:[^\"\\\\]|\\\\.)*\"")

    /** One key as people write it by hand: `F5`, `Esc`, `PgDn`, `Space`, `B`, `→`, `⌘K`, `Ctrl+Shift+V`… */
    private const val KEY =
        """(?:(?:[⌘⌥⇧⌃]+|(?:Ctrl|Cmd|Alt|Option|Shift|Meta)\+)+[^\s)/]+|F\d{1,2}|Esc|Escape|PgUp|PgDn|Page Up|Page Down|""" +
            """Space|Enter|Return|Backspace|Delete|Tab|Home|End|[A-Z]|[←→↑↓⏎↩⌫⌦⎋⇞⇟␣])"""

    /** `(F5)`, `(Esc)`, `(B)`, `(⌘K)`, `(⇧⌘E)`, `(Ctrl+K)`, `(→ / Space)`, `(← / ↑ / PgUp / Backspace)`… */
    val Hint = Regex("""\(\s*$KEY(?:\s*/\s*$KEY)*\s*\)""")

    /** `press Esc`, `Press C / ⌘M`, `press Esc / B / W`… */
    val PressHint = Regex("""\b[Pp]ress\s+$KEY(?:\s*/\s*$KEY)*(?![\w$])""")

    /** A modifier or key glyph, which only the keymap formatter may produce. Arrows are left out: prose uses them. */
    val KeyGlyph = Regex("""[⌘⌥⇧⌃⏎⌫⌦⎋⇞⇟]+[^\s"]*""")

    /** The keymap and its formatters, which spell keys out on purpose. */
    private const val SHORTCUT_PACKAGE = "/ciacola/ui/shortcut/"

    /** One `path:line: text` entry per hand-written hint in [text]; comment lines are skipped. */
    fun scan(path: String, text: String): List<String> {
        if (SHORTCUT_PACKAGE in path) return emptyList()
        return text.lineSequence().withIndex().flatMap { (index, line) ->
            val trimmed = line.trimStart()
            if (trimmed.startsWith("//") || trimmed.startsWith("*") || trimmed.startsWith("/*")) return@flatMap emptySequence()
            StringLiteral.findAll(line).flatMap { literal -> hintsIn(literal.value) }
                .map { "$path:${index + 1}: $it" }
        }.toList()
    }

    /** The hints in one string literal, in order; a glyph inside a hint already found is not reported again. */
    private fun hintsIn(literal: String): Sequence<String> {
        val hints = (Hint.findAll(literal) + PressHint.findAll(literal)).toList()
        val glyphs = KeyGlyph.findAll(literal).filter { glyph -> hints.none { glyph.range.first in it.range } }
        return (hints + glyphs).sortedBy { it.range.first }.map { it.value }.asSequence()
    }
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
            val g = "Blackout (B)" + "Next (→ / ↓ / PgDn / Space / Enter)"
            val h = "Click or press Esc / B / W to resume"
            val i = "Shift-click or ⌘-click to select"
            val j = "Add transition (Slide 1 → 2)" + "Press ${'$'}key to ask" + "Slide (of 12)"
            // A comment may say "Timeline (F9)".
             * KDoc may say "Timeline (F9)" too.
        """.trimIndent()
        val found = HardcodedShortcutHints.scan("Example.kt", source).map { it.substringAfter(": ") }
        assertEquals(
            listOf(
                "(F5)", "(Esc)", "(⌘K)", "(Ctrl+Z)", "(⇧⌘E)", "(B)", "(→ / ↓ / PgDn / Space / Enter)",
                "press Esc / B / W", "⌘-click",
            ),
            found,
        )
    }

    @Test
    fun `the keymap package may spell keys out`() {
        val source = """val text = if (isMac) "⌘-click" else "Ctrl-click""""
        assertEquals(emptyList(), HardcodedShortcutHints.scan("deck-core/src/desktopMain/kotlin/dev/sebastiano/ciacola/ui/shortcut/X.kt", source))
        assertEquals(1, HardcodedShortcutHints.scan("deck/src/desktopMain/kotlin/dev/sebastiano/ciacola/studio/X.kt", source).size)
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
