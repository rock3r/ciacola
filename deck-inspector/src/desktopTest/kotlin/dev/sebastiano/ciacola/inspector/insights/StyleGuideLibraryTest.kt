package dev.sebastiano.ciacola.inspector.insights

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalPathApi::class)
class StyleGuideLibraryTest {

    private fun withTempDir(block: (Path) -> Unit) {
        val root = Files.createTempDirectory("style-guide-library-test")
        try {
            block(root)
        } finally {
            root.deleteRecursively()
        }
    }

    private fun repoFile(relative: String): Path {
        var dir: Path? = Path.of("").toAbsolutePath()
        while (dir != null) {
            val candidate = dir.resolve(relative)
            if (Files.isRegularFile(candidate)) return candidate
            dir = dir.parent
        }
        error("$relative not found above the working directory")
    }

    @Test
    fun `the default preset is Seb's style guide, kept in sync with the docs copy`() {
        val preset = StyleGuideLibrary.bundledPresets().single { it.id == StyleGuideLibrary.DEFAULT_PRESET_ID }
        assertEquals(StyleGuideKind.Preset, preset.kind)
        assertEquals("Sebastiano's Presentation Style Guide", preset.name)
        assertEquals(Files.readString(repoFile("docs/SEB-STYLE-GUIDE.md")), preset.markdown, "Run: cp docs/SEB-STYLE-GUIDE.md to the preset resource")

        val excerpt = preset.criticExcerpt
        assertTrue(excerpt.length <= StyleGuideExcerpt.MAX_CHARS)
        assertTrue("Anti-Patterns" in excerpt && "Core Ethos" in excerpt, excerpt)
        assertFalse("Quantitative Benchmarks" in excerpt, "Corpus metrics are not critic rules")
        assertTrue("bottom-only" in excerpt, "The chrome rule's earned exception travels with it")
    }

    @Test
    fun `excerpt keeps critic sections, ignores fenced headings, falls back to the whole guide and caps`() {
        val guide = """
            # Guide
            ## Corpus
            Ten talks.
            - *Earned exception:* footers on sponsor slides.
            ```
            ## Never in a fence
            ```
            ## What this speaker never does
            - No bullet walls.
            ### Earned exceptions
            - Parody slides.
            ## Quantitative anchors
            Six words.
        """.trimIndent()
        assertEquals(
            "## What this speaker never does\n- No bullet walls.\n### Earned exceptions\n- Parody slides.\n\n" +
                "## Earned exceptions elsewhere in the guide\n- *Earned exception:* footers on sponsor slides.",
            StyleGuideExcerpt.forCritic(guide),
        )
        val plain = "# Guide\n\nUse big type.\n\n\n\nOne idea per slide."
        assertEquals("# Guide\n\nUse big type.\n\nOne idea per slide.", StyleGuideExcerpt.forCritic(plain))
        val long = (1..200).joinToString("\n") { "Line $it of a long guide" }
        val capped = StyleGuideExcerpt.forCritic(long, maxChars = 100)
        assertTrue(capped.length <= 100 && capped.endsWith("guide"), capped)
    }

    @Test
    fun `imports pick the guide, replace same-named imports and survive as the selection`() = withTempDir { root ->
        val library = StyleGuideLibrary(root.resolve("style-guides"))
        assertEquals(StyleGuideLibrary.DEFAULT_PRESET_ID, library.selectedId())
        assertEquals(listOf(StyleGuideLibrary.DEFAULT_PRESET_ID), library.list().map { it.id })

        val source = root.resolve("My Talks.md")
        Files.writeString(source, "# Dana's style\n\n## Anti-patterns\n- Never use clip art.\n")
        val imported = library.import(source)
        assertEquals("my-talks", imported.id)
        assertEquals("Dana's style", imported.name)
        assertEquals(StyleGuideKind.Imported, imported.kind)
        assertEquals("my-talks", library.selectedId())
        assertEquals("my-talks", StyleGuideLibrary(root.resolve("style-guides")).selected().id, "Selection persists")

        Files.writeString(source, "# Dana's style, revised\n")
        library.import(source)
        assertEquals(listOf("seb", "my-talks"), library.list().map { it.id })
        assertEquals("Dana's style, revised", library.selected().name)

        val clash = root.resolve("seb.markdown")
        Files.writeString(clash, "No heading here.")
        val renamed = library.import(clash)
        assertEquals("seb-imported", renamed.id)
        assertEquals("seb-imported", renamed.name, "Falls back to the ID without a heading")

        library.select(StyleGuideLibrary.DEFAULT_PRESET_ID)
        assertEquals("seb", library.selectedId())
        assertFailsWith<StyleGuideException> { library.select("missing") }

        library.select("my-talks")
        Files.delete(root.resolve("style-guides/my-talks.md"))
        assertEquals(StyleGuideLibrary.DEFAULT_PRESET_ID, library.selectedId(), "A deleted guide falls back to the default")
        Files.writeString(root.resolve("style-guides/selected"), "../outside")
        assertEquals(StyleGuideLibrary.DEFAULT_PRESET_ID, library.selectedId())
    }

    @Test
    fun `imports reject files that are not usable Markdown guides`() = withTempDir { root ->
        val library = StyleGuideLibrary(root.resolve("style-guides"))
        val text = root.resolve("guide.txt").also { Files.writeString(it, "# Guide") }
        val blank = root.resolve("blank.md").also { Files.writeString(it, " \n ") }
        val binary = root.resolve("binary.md").also { Files.write(it, byteArrayOf(0xC3.toByte(), 0x28)) }
        for (file in listOf(text, blank, binary, root.resolve("missing.md"))) {
            assertFailsWith<StyleGuideException>(file.toString()) { library.import(file) }
        }
        assertEquals(StyleGuideLibrary.DEFAULT_PRESET_ID, library.selectedId())
    }

    @Test
    fun `resolve takes a library ID or reads a Markdown file in place`() = withTempDir { root ->
        val library = StyleGuideLibrary(root.resolve("style-guides"))
        assertEquals(StyleGuideKind.Preset, library.resolve("seb").kind)
        val file = root.resolve("guide.md").also { Files.writeString(it, "# Path guide\n- Never.") }
        val resolved = library.resolve(file.toString())
        assertEquals(StyleGuideKind.File, resolved.kind)
        assertEquals("Path guide", resolved.name)
        assertEquals(listOf("seb"), library.list().map { it.id }, "Reading in place does not import")
        val err = assertFailsWith<StyleGuideException> { library.resolve("nope") }
        assertTrue("seb" in assertNotNull(err.message))
    }

    @Test
    fun `studio state imports, picks and reports problems in plain English`() = withTempDir { root ->
        val state = StudioStyleGuides(StyleGuideLibrary(root.resolve("style-guides")))
        assertEquals("seb", state.selected?.id)
        val source = root.resolve("talks.md").also { Files.writeString(it, "# Talks style") }
        state.import(source)
        assertEquals("talks", state.selectedId)
        assertEquals(StyleGuideNotice("Imported Talks style."), state.notice)
        state.import(root.resolve("nope.txt"))
        assertTrue(state.notice!!.isError)
        assertEquals("talks", state.selectedId)
        state.select("seb")
        assertEquals("seb", state.selectedId)
        assertEquals(null, state.notice)
        state.noteCreateHandoff()
        assertEquals(StudioStyleGuides.CREATE_HANDOFF_NOTICE, state.notice?.message)
        assertTrue("ciacola-distill-style" in StudioStyleGuides.CREATE_PROMPT)
    }
}
