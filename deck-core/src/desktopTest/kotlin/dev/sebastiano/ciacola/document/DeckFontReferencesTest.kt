package dev.sebastiano.ciacola.document

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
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
}
