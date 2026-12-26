package dev.sebastiano.ciacola.inspector.lint

import dev.sebastiano.ciacola.document.BeatSpec
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckThemeSpec
import dev.sebastiano.ciacola.document.FrameSpec
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.RichTextValue
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TextPayload
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.coroutines.runBlocking

/** "Emoji used as an icon" is about characters that show as emoji, and not about symbols that show as text. */
class LeadingEmojiInsightTest {

    private fun String.codePointNames(): String = codePoints().toArray().joinToString(" ") { "U+%04X".format(it) }

    /** Which of [texts] the check reports, each on a slide of its own. */
    private fun flagged(texts: List<String>): List<String> = runBlocking {
        val deck = DeckDocument(
            id = "leading-emoji",
            defaultTheme = "dark",
            themes = mapOf("dark" to DeckThemeSpec(preset = "stageDark")),
            slides = texts.mapIndexed { index, text ->
                SlideSpec(
                    id = "s$index",
                    beats = listOf(BeatSpec()),
                    nodes = listOf(
                        NodeSpec(
                            id = "title",
                            frame = FrameSpec(x = 120.0, y = 120.0 + index, w = 1200.0, h = 100.0),
                            text = TextPayload(value = RichTextValue.Plain(text), style = "title", size = 64.0),
                        ),
                    ),
                )
            },
        )
        val issues = DocumentDeckLintEngine().use { it.lintFullDeck(deck).issues }
        val slides = issues.filter { it.code == StructuralInsightRules.EMOJI_AS_ICON }.mapTo(HashSet()) { it.slideIndex }
        texts.filterIndexed { index, _ -> index in slides }
    }

    private fun assertFlagged(texts: List<String>) = assertEquals(texts.map { it.codePointNames() }, flagged(texts).map { it.codePointNames() })

    private fun assertSpared(texts: List<String>) = assertEquals(emptyList(), flagged(texts).map { it.codePointNames() })

    @Test
    fun `symbols that show as text are not emoji`() = assertSpared(
        listOf(
            "\u2713 Tested on every device", // check mark
            "\u2717 Not supported",
            "\u2764 Compose",
            "\u2192 Next steps",
            "\u27A1 Next steps",
            "\u2600 Light theme",
            "\u2776 First step", // a digit in a circle
            "\u23F8 Paused",
            "\uD83C\uDF21 Temperature", // thermometer
            "\u2726 A bullet",
        ),
    )

    @Test
    fun `a character that asks for its text form is not an emoji`() = assertSpared(listOf("\u2705\uFE0E Done", "\u2600\uFE0E Light theme"))

    @Test
    fun `digits and signs are not emoji`() = assertSpared(listOf("3 steps to a release", "#1 in the list", "* Terms apply", "\u00A9 2026"))

    @Test
    fun `emoji before text are reported`() = assertFlagged(
        listOf(
            "\uD83D\uDE80 Fast builds",
            "\u2705 Done",
            "\u2B50 Favorites",
            "\u2764\uFE0F Compose",
            "\u27A1\uFE0F Next steps",
            "\uD83C\uDDEE\uD83C\uDDF9 Italy", // a flag
            "1\uFE0F\u20E3 First step", // a keycap
            "\u270B\uD83C\uDFFD Stop", // a hand with a skin tone
            "\u261D\uD83C\uDFFD One thing", // the same, for a hand that shows as text without one
            "\uD83D\uDC69\u200D\uD83D\uDCBB Developers", // two joined emoji
        ),
    )

    @Test
    fun `an emoji on its own is a reaction and not an icon`() = assertSpared(
        listOf(
            "\uD83E\uDD73",
            "\u2764\uFE0F",
            "\uD83C\uDDEE\uD83C\uDDF9",
            "1\uFE0F\u20E3",
            "\u270B\uD83C\uDFFD",
            "\uD83D\uDC68\u200D\uD83C\uDF73",
            "\uD83E\uDDD1\uD83C\uDFFD\u200D\uD83D\uDCBB",
            "\uD83E\uDDD4\u200D\u2642\uFE0F",
            "\uD83C\uDFF4\uDB40\uDC67\uDB40\uDC62\uDB40\uDC73\uDB40\uDC63\uDB40\uDC74\uDB40\uDC7F", // the flag of Scotland
            "\uD83C\uDF89\uD83C\uDF89",
        ),
    )
}
