package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontDeclaration
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * Font references that only a later build step or a font cycle makes: removal keeps those families,
 * and validation reports a patched-in family the deck does not declare.
 */
class DeckFontReferencesTest {
    private val fonts = BundledFontCatalog.AllBundled.filter { it.family in setOf("Inter", "Fredoka", "Roboto") }

    private fun deck(node: NodeSpec) = DeckDocument(
        id = "refs",
        title = "Refs",
        defaultTheme = "dark",
        themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
        fonts = fonts,
        slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node))),
    )

    private fun textNode(vararg builds: Build) = NodeSpec(
        id = "t",
        text = TextPayload(value = RichTextValue.Plain("Hello"), font = "Inter"),
        builds = builds.toList(),
    )

    private fun setText(vararg entries: Pair<String, kotlinx.serialization.json.JsonElement>) =
        Build.Change(beat = 1, set = JsonObject(mapOf("text" to JsonObject(entries.toMap()))))

    private fun runsJson(vararg runs: TextRun) =
        JsonMergePatch.strictJson.encodeToJsonElement(RichTextValue.serializer(), RichTextValue.Runs(runs.toList()))

    @Test
    fun aFamilyUsedOnlyAtBuildStepOneCannotBeRemoved() {
        val wholeText = deck(textNode(setText("font" to JsonPrimitive("Fredoka"))))
        assertTrue(DeckFontRemoval.isInUse(wholeText, "Fredoka"), "the build step sets the whole text to Fredoka")
        assertFalse(DeckFontRemoval.isInUse(wholeText, "Roboto"))

        val inlineRun = deck(textNode(setText("value" to runsJson(TextRun("Hel"), TextRun("lo", font = "Roboto")))))
        assertTrue(DeckFontRemoval.isInUse(inlineRun, "Roboto"), "the build step adds an inline run in Roboto")
        assertFalse(DeckFontRemoval.isInUse(inlineRun, "Fredoka"))
    }

    @Test
    fun aFamilyNamedWithAnotherSpellingCannotBeRemoved() {
        val mono = BundledFontCatalog.AllBundled.filter { it.family == "JetBrains Mono" }
        assertTrue(mono.isNotEmpty())
        val doc = deck(NodeSpec(id = "t", text = TextPayload(value = RichTextValue.Plain("Hello"), font = "JetBrainsMono")))
            .let { it.copy(fonts = it.fonts + mono) }
        assertTrue(DeckFontRemoval.isInUse(doc, "JetBrains Mono"), "the text draws with it")

        // A face that has exactly the text's spelling is the one the text draws with.
        val exact = doc.copy(fonts = doc.fonts + DeckFontDeclaration(family = "JetBrainsMono", src = "fonts/Mono.ttf"))
        assertFalse(DeckFontRemoval.isInUse(exact, "JetBrains Mono"))
        assertTrue(DeckFontRemoval.isInUse(exact, "JetBrainsMono"))
    }

    @Test
    fun aFamilyUsedOnlyInAFontCycleCannotBeRemoved() {
        val cycle = Build.Enter(
            beat = 0,
            effect = MotionPresetDeclarations.FONT_CYCLE,
            args = mapOf("fonts" to JsonPrimitive("Fredoka, Roboto")),
        )
        val doc = deck(textNode(cycle))
        assertTrue(DeckFontRemoval.isInUse(doc, "Fredoka"))
        assertTrue(DeckFontRemoval.isInUse(doc, "Roboto"))
        assertEquals(
            setOf("Inter", "Fredoka", "Roboto"),
            DeckFontReferences.of(doc).map { it.family }.toSet(),
        )
    }

    @Test
    fun anUndeclaredFamilyInABuildPatchIsReported() {
        val patchFont = deck(textNode(setText("font" to JsonPrimitive("Comic Neue"))))
        val issues = DeckDocumentCodec.validate(patchFont).filter { it.code == "UNKNOWN_FONT" }
        assertEquals(1, issues.size, "one unknown font: $issues")
        assertTrue("Comic Neue" in issues.single().message)
        assertTrue(issues.single().address.startsWith("s1/t#"), issues.single().address)

        val patchRun = deck(textNode(setText("value" to runsJson(TextRun("Hi", font = "Papyrus")))))
        assertTrue(DeckDocumentCodec.validate(patchRun).any { it.code == "UNKNOWN_FONT" && "Papyrus" in it.message })

        val declared = deck(textNode(setText("font" to JsonPrimitive("Roboto"))))
        assertTrue(DeckDocumentCodec.validate(declared).none { it.code == "UNKNOWN_FONT" })
    }

    @Test
    fun anUndeclaredFamilyInAnOverrideOfAReturnSlideIsReported() {
        fun withReturn(font: String) = deck(textNode()).let { d ->
            val back = SlideSpec(
                id = "back",
                reprise = "s1",
                overrides = mapOf("t" to JsonObject(mapOf("text" to JsonObject(mapOf("font" to JsonPrimitive(font)))))),
            )
            d.copy(slides = d.slides + back)
        }
        fun unknown(document: DeckDocument) = DeckDocumentCodec.validate(document).filter { it.code == "UNKNOWN_FONT" }.map { it.address }
        assertEquals(listOf("back/overrides/t"), unknown(withReturn("Papyrus")))
        assertEquals(emptyList(), unknown(withReturn("Roboto")))
        assertEquals(emptyList(), unknown(withReturn("Papyrus").copy(fonts = emptyList())), "a deck without fonts is not checked")
    }

    @Test
    fun anEmojiFamilyIsInUseWheneverTheDeckDrawsText() {
        val emoji = BundledFontCatalog.NotoEmoji
        val withText = deck(textNode()).let { it.copy(fonts = it.fonts + emoji) }
        assertTrue(DeckFontRemoval.isInUse(withText, emoji.family), "text may fall back to the emoji face")
        val table = NodeSpec(id = "table", table = TablePayload(rows = listOf(listOf("Done"))))
        assertTrue(DeckFontRemoval.isInUse(withText.copy(slides = listOf(SlideSpec(id = "s1", nodes = listOf(table)))), emoji.family), "so may a table")

        val noText = withText.copy(slides = listOf(SlideSpec(id = "s1", nodes = listOf(NodeSpec(id = "box", image = ImagePayload(src = "a.png"))))))
        assertFalse(DeckFontRemoval.isInUse(noText, emoji.family), "nothing draws characters")
    }

    @Test
    fun aParticleGlyphFamilyIsInUseAndChecked() {
        val glyphs = NodeSpec(id = "p", particles = ParticlesPayload(look = ParticleLook(kind = ParticleLookKinds.GLYPH, glyphs = "*", font = "Fredoka")))
        assertTrue(DeckFontRemoval.isInUse(deck(glyphs), "Fredoka"))

        val patched = textNode().copy(
            id = "p",
            text = null,
            particles = ParticlesPayload(look = ParticleLook(kind = ParticleLookKinds.GLYPH, glyphs = "*")),
            builds = listOf(
                Build.Change(
                    beat = 1,
                    set = JsonObject(mapOf("particles" to JsonObject(mapOf("look" to JsonObject(mapOf("font" to JsonPrimitive("Roboto"))))))),
                ),
            ),
        )
        assertTrue(DeckFontRemoval.isInUse(deck(patched), "Roboto"), "a build step patches the glyph font in")

        val undeclared = deck(glyphs.copy(particles = glyphs.particles!!.copy(look = glyphs.particles!!.look.copy(font = "Papyrus"))))
        assertTrue(DeckDocumentCodec.validate(undeclared).any { it.code == "UNKNOWN_FONT" && "Papyrus" in it.message })
    }

    /** One deck that uses every font-bearing field the walk knows; each family must be found once per place. */
    @Test
    fun theWalkFindsEveryFontBearingField() {
        val families = listOf("Role", "Text", "Run", "Glyph", "PatchText", "PatchRun", "PatchGlyph", "Cycle", "MagicCycle", "Fallback", "Emoji")
        val node = NodeSpec(
            id = "t",
            text = TextPayload(value = RichTextValue.Runs(listOf(TextRun("a", font = "Run"))), font = "Text"),
            magicMove = MagicMoveNodeMotion(enter = UnmatchedMotion(effect = MotionPresetDeclarations.FONT_CYCLE, args = mapOf("fonts" to JsonPrimitive("MagicCycle")))),
            builds = listOf(
                Build.Enter(beat = 0, effect = MotionPresetDeclarations.FONT_CYCLE, args = mapOf("fonts" to JsonPrimitive("Cycle"))),
                setText("font" to JsonPrimitive("PatchText")),
                setText("value" to runsJson(TextRun("b", font = "PatchRun"))),
            ),
        )
        val particles = NodeSpec(
            id = "p",
            particles = ParticlesPayload(look = ParticleLook(kind = ParticleLookKinds.GLYPH, glyphs = "*", font = "Glyph")),
            builds = listOf(
                Build.Change(
                    beat = 1,
                    set = JsonObject(mapOf("particles" to JsonObject(mapOf("look" to JsonObject(mapOf("font" to JsonPrimitive("PatchGlyph"))))))),
                ),
            ),
        )
        val doc = DeckDocument(
            id = "all",
            title = "All",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark", typography = mapOf("code" to TextStyleOverride(font = "Role")))),
            fonts = families.filter { it != "Emoji" }.map { DeckFontDeclaration(family = it, src = "fonts/$it.ttf") } +
                DeckFontDeclaration(family = "Menlo", system = true, fallback = "Fallback") +
                DeckFontDeclaration(family = "Emoji", src = "fonts/Emoji.ttf", role = DeckFontDeclaration.ROLE_EMOJI),
            slides = listOf(SlideSpec(id = "s1", beats = listOf(BeatSpec(), BeatSpec()), nodes = listOf(node, particles))),
        )
        val found = DeckFontReferences.of(doc).map { it.family }
        assertEquals(families.toSet(), found.toSet() - "Menlo", "every field is walked: $found")
        families.forEach { assertTrue(DeckFontRemoval.isInUse(doc, it), "$it is in use") }
    }

    @Test
    fun aFamilyUsedOnlyByARepriseOverrideIsKeptAndRenamed() {
        val doc = deck(textNode()).let { d ->
            val override = JsonObject(mapOf("text" to JsonObject(mapOf("font" to JsonPrimitive("Fredoka")))))
            d.copy(slides = d.slides + SlideSpec(id = "again", reprise = "s1", overrides = mapOf("t" to override)))
        }
        fun repriseFont(d: DeckDocument) =
            ZoomNavigation.resolveReprises(d).slides.single { it.id == "again" }.nodes.single().text?.font
        assertEquals("Fredoka", repriseFont(doc))
        assertTrue(DeckFontRemoval.isInUse(doc, "Fredoka"), "the reprise draws with it")
        assertFalse(DeckFontRemoval.isInUse(doc, "Roboto"))

        val renamed = DeckFontRename.apply(doc) { if (it == "Fredoka") "Roboto" else it }
        assertEquals("Roboto", repriseFont(renamed))
    }
}
