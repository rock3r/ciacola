package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import dev.sebastiano.ciacola.core.fonts.pairing.FontRole
import dev.sebastiano.ciacola.core.fonts.validateFontDeclarations
import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.Build
import dev.sebastiano.ciacola.document.ContainerPayload
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import dev.sebastiano.ciacola.document.DeckFontReference
import dev.sebastiano.ciacola.document.DeckFontReferences
import dev.sebastiano.ciacola.document.DeckLoadState
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.MagicMoveNodeMotion
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.ParticleLook
import dev.sebastiano.ciacola.document.ParticleLookKinds
import dev.sebastiano.ciacola.document.ParticlesPayload
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import dev.sebastiano.ciacola.document.TextRun
import dev.sebastiano.ciacola.document.TextStyleOverride
import dev.sebastiano.ciacola.document.UnmatchedMotion
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Embedding a Google family replaces every declaration that spells the same family another way,
 * such as `JetBrainsMono` for `JetBrains Mono`. References match declarations by exact name, so the
 * same edit must rename every reference to the old spelling, and one undo must bring it back.
 */
class GoogleFontAliasRenameTest {
    private val oldName = "JetBrainsMono"
    private val newName = "JetBrains Mono"
    private val newFaces = listOf(
        DeckFontDeclaration(family = newName, src = "fonts/jetbrainsmono/JetBrainsMono[wght].ttf", variable = true),
    )

    private fun deck(
        typography: Map<String, TextStyleOverride> = emptyMap(),
        nodes: List<NodeSpec> = emptyList(),
        extraFonts: List<DeckFontDeclaration> = emptyList(),
    ) = DeckDocument(
        id = "talk",
        defaultTheme = "main",
        themes = mapOf("main" to DeckThemeSpec(typography = typography)),
        fonts = listOf(DeckFontDeclaration(family = oldName, src = "fonts/JetBrainsMono-Regular.ttf", weight = 400)) + extraFonts,
        slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = nodes)),
    )

    /**
     * Embeds [newName] into [doc] as one store edit, checks that every reference now uses the new
     * name, then undoes and checks that [doc] is back, then redoes.
     */
    private fun embedAndUndo(doc: DeckDocument, kind: DeckFontReference.Kind, roles: Map<FontRole, String> = emptyMap()): DeckDocument {
        val store = DeckDocumentStore(initialDocument = doc, initialLoad = DeckLoadState.Loaded)
        assertTrue(DeckFontReferences.of(doc).any { it.kind == kind && it.family == oldName }, "The deck must reference the old name as $kind")

        val committed = store.edit("Embed font") { GoogleFontDeckEdit.apply(it, mapOf(newName to newFaces), roles) }
        assertTrue(committed, "Edit refused: ${store.lastRejectedEditErrors}")
        val embedded = store.committedDocument
        val references = DeckFontReferences.of(embedded)
        assertTrue(references.none { it.family == oldName }, "Old spelling left in $references")
        assertTrue(references.any { it.kind == kind && it.family == newName }, "No $kind reference to the new name in $references")
        assertTrue(embedded.fonts.none { it.family == oldName })

        store.undo()
        assertEquals(doc, store.committedDocument)
        store.redo()
        assertEquals(embedded, store.committedDocument)
        return embedded
    }

    @Test
    fun `a system font falls back to the new name after its bundled fallback is replaced`() {
        val doc = deck(extraFonts = listOf(DeckFontDeclaration(family = "Oscine", system = true, fallback = oldName)))
        assertTrue(validateFontDeclarations(doc.fonts).none { it.code == "FONT_FALLBACK_NOT_BUNDLED" })

        val embedded = embedAndUndo(doc, DeckFontReference.Kind.SystemFallback)

        assertEquals(newName, embedded.fonts.single { it.family == "Oscine" }.fallback)
        assertTrue(validateFontDeclarations(embedded.fonts).none { it.code == "FONT_FALLBACK_NOT_BUNDLED" })
    }

    @Test
    fun `theme typography roles move to the new name`() {
        val doc = deck(typography = mapOf("code" to TextStyleOverride(font = oldName, size = 20.0), "body" to TextStyleOverride(size = 18.0)))

        val embedded = embedAndUndo(doc, DeckFontReference.Kind.ThemeRole)

        val typography = embedded.themes.getValue("main").typography
        assertEquals(TextStyleOverride(font = newName, size = 20.0), typography["code"])
        assertEquals(TextStyleOverride(size = 18.0), typography["body"])
    }

    @Test
    fun `renamed theme roles survive a role mapping in the same edit`() {
        val doc = deck(typography = mapOf("caption" to TextStyleOverride(font = oldName)))

        val embedded = embedAndUndo(doc, DeckFontReference.Kind.ThemeRole, roles = mapOf(FontRole.Display to newName))

        val typography = embedded.themes.getValue("main").typography
        assertEquals(newName, typography.getValue("caption").font)
        assertEquals(newName, typography.getValue("title").font)
    }

    @Test
    fun `a text node font moves to the new name`() {
        val doc = deck(nodes = listOf(NodeSpec(id = "t", text = TextPayload(value = RichTextValue.Plain("x"), font = oldName))))

        val embedded = embedAndUndo(doc, DeckFontReference.Kind.Text)

        assertEquals(newName, embedded.slides.single().nodes.single().text?.font)
    }

    @Test
    fun `inline runs in nested children move to the new name`() {
        val runs = RichTextValue.Runs(listOf(TextRun("a", font = oldName), TextRun("b", font = "Inter")))
        val child = NodeSpec(id = "t", text = TextPayload(value = runs))
        val doc = deck(
            nodes = listOf(NodeSpec(id = "group", stack = ContainerPayload(children = listOf(child)))),
            extraFonts = listOf(DeckFontDeclaration(family = "Inter", src = "fonts/Inter.ttf", weight = 400)),
        )

        val embedded = embedAndUndo(doc, DeckFontReference.Kind.TextRun)

        val value = embedded.slides.single().nodes.single().children.single().text?.value as RichTextValue.Runs
        assertEquals(listOf(newName, "Inter"), value.runs.map { it.font })
    }

    @Test
    fun `glyph particles move to the new name`() {
        val particles = ParticlesPayload(look = ParticleLook(kind = ParticleLookKinds.GLYPH, glyphs = "ab", font = oldName))
        val doc = deck(nodes = listOf(NodeSpec(id = "p", particles = particles)))

        val embedded = embedAndUndo(doc, DeckFontReference.Kind.ParticleGlyph)

        assertEquals(newName, embedded.slides.single().nodes.single().particles?.look?.font)
    }

    @Test
    fun `font cycle builds and magic move motions move to the new name`() {
        val cycle = mapOf("fonts" to JsonPrimitive("Inter, $oldName ,Inter"))
        val node = NodeSpec(
            id = "t",
            text = TextPayload(value = RichTextValue.Plain("x")),
            magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = "fontCycle", args = cycle)),
            builds = listOf(
                Build.Enter(beat = 0, effect = "fontCycle", args = cycle),
                Build.Exit(beat = 1, effect = "fontCycle", args = cycle),
                Build.Emphasis(beat = 1, effect = "fontCycle", args = cycle + ("cycles" to JsonPrimitive(2))),
            ),
        )
        val doc = deck(nodes = listOf(node), extraFonts = listOf(DeckFontDeclaration(family = "Inter", src = "fonts/Inter.ttf", weight = 400)))

        val embedded = embedAndUndo(doc, DeckFontReference.Kind.FontCycle)

        val renamed = embedded.slides.single().nodes.single()
        val expected = JsonPrimitive("Inter, $newName ,Inter")
        assertEquals(expected, renamed.magicMove?.enter?.args?.get("fonts"))
        assertEquals(expected, (renamed.builds[0] as Build.Enter).args["fonts"])
        assertEquals(expected, (renamed.builds[1] as Build.Exit).args["fonts"])
        val emphasis = renamed.builds[2] as Build.Emphasis
        assertEquals(expected, emphasis.args["fonts"])
        assertEquals(JsonPrimitive(2), emphasis.args["cycles"])
    }

    @Test
    fun `change builds that set a font move to the new name`() {
        val textSet = buildJsonObject {
            put("opacity", 0.5)
            putJsonObject("text") {
                put("font", oldName)
                put("value", buildJsonArray { add(buildJsonObject { put("text", "a"); put("font", oldName) }) })
            }
        }
        val particlesSet = buildJsonObject {
            putJsonObject("particles") { putJsonObject("look") { put("kind", "glyph"); put("font", oldName) } }
        }
        val doc = deck(
            nodes = listOf(
                NodeSpec(id = "t", text = TextPayload(value = RichTextValue.Plain("x")), builds = listOf(Build.Change(beat = 1, set = textSet))),
                NodeSpec(id = "p", particles = ParticlesPayload(), builds = listOf(Build.Change(beat = 1, set = particlesSet))),
            ),
        )

        val embedded = embedAndUndo(doc, DeckFontReference.Kind.BuildPatch)

        val (text, particles) = embedded.slides.single().nodes.map { (it.builds.single() as Build.Change).set }
        assertEquals(
            buildJsonObject {
                put("opacity", 0.5)
                putJsonObject("text") {
                    put("font", newName)
                    put("value", buildJsonArray { add(buildJsonObject { put("text", "a"); put("font", newName) }) })
                }
            },
            text,
        )
        assertEquals(
            buildJsonObject { putJsonObject("particles") { putJsonObject("look") { put("kind", "glyph"); put("font", newName) } } },
            particles,
        )
    }

    @Test
    fun `references to other families and the exact new name are left alone`() {
        val node = NodeSpec(id = "t", text = TextPayload(value = RichTextValue.Plain("x"), font = "Inter"))
        val doc = DeckDocument(
            id = "talk",
            defaultTheme = "main",
            themes = mapOf("main" to DeckThemeSpec(typography = mapOf("code" to TextStyleOverride(font = newName)))),
            fonts = listOf(
                DeckFontDeclaration(family = newName, system = true, fallback = "Inter"),
                DeckFontDeclaration(family = "Inter", src = "fonts/Inter.ttf", weight = 400),
            ),
            slides = listOf(SlideSpec(id = "s1", nodes = listOf(node))),
        )

        val embedded = GoogleFontDeckEdit.apply(doc, mapOf(newName to newFaces))

        assertEquals(doc.themes, embedded.themes)
        assertEquals(doc.slides, embedded.slides)
        assertEquals(listOf(doc.fonts[1]) + newFaces, embedded.fonts)
    }
}
