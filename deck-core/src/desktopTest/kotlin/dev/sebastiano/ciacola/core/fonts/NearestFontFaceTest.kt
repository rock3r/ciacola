package dev.sebastiano.ciacola.core.fonts

import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** A weight that a family has no file for resolves to the face Compose draws it with. */
class NearestFontFaceTest {
    private val hammer = 0x1F528

    private fun resolver(vararg weights: Int): DeckFontResolver {
        val files = weights.associate { "fonts/sans-$it.ttf" to SyntheticTtfBuilder.buildTtf(os2WeightClass = it) } +
            ("fonts/emoji.ttf" to SyntheticTtfBuilder.buildTtf(
                familyName = "SyntheticEmoji",
                fullUnicodeCodePoints = setOf(hammer),
            ))
        return DeckFontResolver(
            declarations = weights.map { DeckFontDeclaration(family = "Sans", src = "fonts/sans-$it.ttf", weight = it) } +
                DeckFontDeclaration(
                    family = "Emoji",
                    src = "fonts/emoji.ttf",
                    weight = 400,
                    role = DeckFontDeclaration.ROLE_EMOJI,
                ),
            resourceLoader = FontResourceLoader { files[it] },
            systemFontLookup = SystemFontLookup { null },
        )
    }

    private fun DeckFontResolver.weightFor(weight: Int): Int? = resolveFace("Sans", FontWeight(weight))?.weight

    @Test
    fun aWeightBetweenTwoFacesUsesTheFaceComposeDraws() {
        val regularAndBold = resolver(400, 700)
        assertEquals(400, regularAndBold.weightFor(500))
        assertEquals(700, regularAndBold.weightFor(600))
        assertNull(regularAndBold.resolveFace("Sans", FontWeight(600), FontStyle.Italic), "no italic file, no italic face")

        val lightAndBold = resolver(200, 700)
        assertEquals(200, lightAndBold.weightFor(300))
        assertEquals(200, lightAndBold.weightFor(450))
        assertEquals(500, resolver(300, 500).weightFor(400))
    }

    @Test
    fun emojiInAWeightBetweenTwoFacesUseTheDecksEmojiFont() {
        val resolver = resolver(400, 700)
        val emojiFamily = assertNotNull(resolver.emojiFamily)
        val text = "Hi " + String(Character.toChars(hammer))

        val styled = resolver.applyEmojiFallback(text, "Sans", baseWeight = FontWeight(600))

        assertEquals(listOf(emojiFamily.fontFamily), styled.spanStyles.map { it.item.fontFamily })
    }
}
