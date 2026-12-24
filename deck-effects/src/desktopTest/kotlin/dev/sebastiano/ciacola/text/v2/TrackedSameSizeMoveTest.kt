package dev.sebastiano.ciacola.text.v2

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.text.magic.MorphBy as MagicMorphBy
import dev.sebastiano.ciacola.effects.v2.CurveV2
import dev.sebastiano.ciacola.text.v2.MagicTextV2Drawing.drawMorphFrame
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A move that keeps the text size and changes only its letter spacing must move each letter in a
 * straight line from its old place to its new one. The text used to keep its old spacing for the
 * whole move and jump at the end.
 */
@OptIn(ExperimentalTestApi::class)
class TrackedSameSizeMoveTest {

    /** The left and right edge of one letter, in canvas pixels. */
    private class Letter(val left: Double, val right: Double) {
        val center: Double get() = (left + right) / 2
    }

    private class Fixture(
        from: StyledTextV2,
        to: StyledTextV2,
        by: MagicMorphBy = MagicMorphBy.Word,
        slots: List<PieceSlotV2> = emptyList(),
        scale: Float = DENSITY,
    ) {
        val density = Density(scale)
        val config = MagicTextV2Config(fontResolver = MagicTextV2TestSupport.createBundledFontResolver())
        val morph = TextContentV2.Morph(
            from,
            to,
            by,
            schedule = PieceScheduleV2(totalDurationMs = DURATION_MS, slots = slots.associateBy { it.address }),
            elapsedMs = 0f,
            moveCurve = CurveV2.Linear,
        )
        val plan = MagicTextV2Renderer().planMorph(morph, MagicTextV2TestSupport.createMeasurer(density), density, config = config)
        val fromLayout: TextLayoutResult = plan.fromPartition.wholeLayout
        val toLayout: TextLayoutResult = plan.toPartition.wholeLayout
        val w = maxOf(fromLayout.size.width, toLayout.size.width) + PAD * 2
        val h = maxOf(fromLayout.size.height, toLayout.size.height) + PAD * 2

        /** The pieces that move letter by letter, by text, with the parts that move on their own. */
        val split: Map<String, List<String>> = plan.groups.mapNotNull { group ->
            group.letterSpacingMove?.let { move -> group.text to move.letters.map { it.text } }
        }.toMap()

        /** Where the plan puts each letter at both ends, for failure messages. */
        val planned: String
            get() = plan.groups.joinToString { group ->
                group.letterSpacingMove?.letters.orEmpty().joinToString(" ", "${group.text}: ") {
                    "%.2f>%.2f".format(PAD + it.sourcePieces[0].originX, PAD + it.targetPieces[0].originX)
                }
            }

        private val DrawableGroup.text: String get() = sourcePieces.single().layout.layoutInput.text.text

        private fun render(block: DrawScope.() -> Unit): ByteArray =
            MagicTextV2TestSupport.renderCanvasToRgba(w, h, density) {
                drawContext.transform.translate(PAD.toFloat(), PAD.toFloat())
                block()
            }

        fun rest(atEnd: Boolean): ByteArray = render { drawText(if (atEnd) toLayout else fromLayout) }

        fun frame(progress: Float): ByteArray =
            render { drawMorphFrame(plan, morph.copy(elapsedMs = progress * DURATION_MS), config) }

        /** All the ink of a frame: the sum of its alpha. */
        fun ink(rgba: ByteArray): Double = (3 until rgba.size step 4).sumOf { rgba[it].toInt() and 0xFF } / 255.0

        /** Ink and centre row of the pixel column [x]. */
        fun column(rgba: ByteArray, x: Int): Pair<Double, Double> {
            val alphas = (0 until h).map { y -> (rgba[(y * w + x) * 4 + 3].toInt() and 0xFF) / 255.0 }
            return alphas.sum() to alphas.withIndex().sumOf { it.index * it.value } / alphas.sum()
        }

        /** The pixel rows of [line], or all rows when [line] is null. */
        fun rowsOf(line: Int?, layout: TextLayoutResult = fromLayout): IntRange =
            if (line == null) 0 until h else (PAD + layout.getLineTop(line).toInt()) until (PAD + layout.getLineBottom(line).toInt())

        /** The letters in [rows]: runs of columns with at least half coverage. */
        fun letters(rgba: ByteArray, rows: IntRange = 0 until h): List<Letter> {
            val columns = DoubleArray(w) { x -> rows.maxOf { y -> rgba[(y * w + x) * 4 + 3].toInt() and 0xFF } / 255.0 }
            val out = ArrayList<Letter>()
            var left = 0.0
            for (x in 1 until w) {
                val a = columns[x - 1]
                val b = columns[x]
                if (a < 0.5 && b >= 0.5) left = x - 1 + (0.5 - a) / (b - a)
                if (a >= 0.5 && b < 0.5) out += Letter(left, x - 1 + (a - 0.5) / (a - b))
            }
            return out
        }
    }

    private fun label(
        tracking: TextUnit,
        text: AnnotatedString = AnnotatedString(WORD),
        color: Color = Color.White,
        family: String = "Inter",
        align: TextAlign = TextAlign.Start,
        shadow: Shadow? = null,
        minWidthPx: Int = 0,
        maxWidthPx: Int = 4000,
        sizeSp: Int = 32,
    ): StyledTextV2 {
        val style = TextStyle(color = color, fontSize = sizeSp.sp, letterSpacing = tracking, textAlign = align, shadow = shadow)
        val resolved = MagicTextV2TestSupport.createBundledFontResolver().resolveTextStyle(family, style)
        return StyledTextV2(text, resolved, maxWidthPx = maxWidthPx, minWidthPx = minWidthPx)
    }

    private fun places(letters: List<Letter>): String = letters.joinToString(" ") { "%.2f-%.2f".format(it.left, it.right) }

    private fun assertLetters(expected: List<Letter>, actual: List<Letter>, tolerancePx: Double, where: String) {
        assertEquals(expected.size, actual.size, "$where: wrong number of letters")
        for (i in expected.indices) {
            val off = maxOf(abs(expected[i].left - actual[i].left), abs(expected[i].right - actual[i].right))
            assertTrue(off <= tolerancePx, "$where: letter $i is %.2f px off. Expected ${places(expected)}, was ${places(actual)}".format(off))
        }
    }

    private fun largestShift(a: List<Letter>, b: List<Letter>): Double = a.indices.maxOf { abs(a[it].center - b[it].center) }

    /**
     * Checks both end frames against the text at rest, straight paths in between, and that the middle
     * frame differs from both ends. [lineLetters] gives the number of letters on each line.
     */
    private fun checkMove(
        from: StyledTextV2,
        to: StyledTextV2,
        lineLetters: List<Int> = listOf(WORD.length),
        by: MagicMorphBy = MagicMorphBy.Word,
        endTolerancePx: Double = EDGE_TOLERANCE_PX,
        pathTolerancePx: Double = 1.0,
        check: (Fixture) -> Unit = { assertSplit(it) },
    ) {
        val fixture = Fixture(from, to, by)
        check(fixture)
        assertTrue(fixture.plan.groups.none { it.sizeChanged }, "the fixture must keep its size")
        assertEquals(lineLetters.size, fixture.fromLayout.lineCount, "lines at the start")
        assertEquals(lineLetters.size, fixture.toLayout.lineCount, "lines at the end")
        for ((line, count) in lineLetters.withIndex()) {
            val rows = fixture.rowsOf(line.takeIf { lineLetters.size > 1 })
            val first = fixture.letters(fixture.rest(atEnd = false), rows)
            val last = fixture.letters(fixture.rest(atEnd = true), rows)
            assertEquals(count, first.size, "line $line: the first text at rest must show each letter apart")
            assertEquals(count, last.size, "line $line: the last text at rest must show each letter apart")
            assertLetters(first, fixture.letters(fixture.frame(0f), rows), endTolerancePx, "line $line, first frame")
            assertLetters(last, fixture.letters(fixture.frame(1f), rows), endTolerancePx, "line $line, last frame")
            for (progress in listOf(0.02f, 0.25f, 0.5f, 0.75f, 0.98f)) {
                val letters = fixture.letters(fixture.frame(progress), rows)
                val all = "At rest ${places(first)}, then ${places(last)}. Now ${places(letters)}. Planned ${fixture.planned}"
                assertEquals(count, letters.size, "line $line, progress $progress: wrong number of letters. $all")
                for (i in letters.indices) {
                    val expected = first[i].center + (last[i].center - first[i].center) * progress
                    val off = abs(expected - letters[i].center)
                    assertTrue(off <= pathTolerancePx, "line $line, progress $progress: letter $i is %.2f px off its path. ".format(off) + all)
                }
                if (progress == 0.5f) {
                    assertTrue(largestShift(first, letters) > 5.0, "line $line: the middle frame looks like the start")
                    assertTrue(largestShift(last, letters) > 5.0, "line $line: the middle frame looks like the end")
                }
            }
        }
    }

    /** The plan keeps one group for each piece. Only the drawing of a group is split. */
    private fun assertSplit(fixture: Fixture) {
        val refused = "refused: ${fixture.plan.fromPartition.refusalReason}, ${fixture.plan.toPartition.refusalReason}"
        assertTrue(fixture.split.isNotEmpty(), "the move must change the letter spacing ($refused)")
        assertTrue(fixture.split.values.all { letters -> letters.all { it.length == 1 } }, "each letter must move on its own: ${fixture.split}")
        assertTrue(fixture.plan.groups.all { it.sizeMorphAsset == null }, "text that keeps its size must not draw outlines")
        for (group in fixture.plan.groups) {
            for (letter in group.letterSpacingMove?.letters.orEmpty()) {
                assertEquals(group.startMs to group.endMs, letter.startMs to letter.endMs)
                assertTrue(!letter.styleChanged, "a letter must not open its own layer")
            }
        }
    }

    @Test
    fun trackingAppears() = runComposeUiTest { checkMove(label(0.sp), label(8.sp)) }

    @Test
    fun trackingAppearsOnTextThatNeverSetIt() = runComposeUiTest { checkMove(label(TextUnit.Unspecified), label(8.sp)) }

    @Test
    fun trackingGoesAway() = runComposeUiTest { checkMove(label(8.sp), label(0.sp)) }

    @Test
    fun trackingChangesBetweenTwoValues() = runComposeUiTest { checkMove(label(10.sp), label(3.sp)) }

    /** A colour change cross-fades two texts. Both must use the same spacing, or letters double. */
    @Test
    fun colourChangesAtTheSameTime() = runComposeUiTest {
        checkMove(label(0.sp), label(8.sp, color = Color.Red)) {
            assertSplit(it)
            assertTrue(it.plan.groups.single().styleChanged, "the word must fade as a whole")
        }
    }

    /**
     * The letters must be as thick on the way as at rest. Outlines made them thinner. Without the fix
     * the ink is right too, and only [assertSplit] fails: the text then moves as one plain piece.
     */
    @Test
    fun theLettersKeepTheirThicknessOnTheWay() = runComposeUiTest {
        for (color in listOf(Color.White, Color.Red)) {
            val fixture = Fixture(label(0.sp), label(8.sp, color = color))
            assertSplit(fixture)
            val rest = (fixture.ink(fixture.rest(atEnd = false)) + fixture.ink(fixture.rest(atEnd = true))) / 2
            for (progress in listOf(0.25f, 0.5f, 0.75f)) {
                val share = fixture.ink(fixture.frame(progress)) / rest
                assertTrue(share in 0.97..1.03, "$color, progress $progress: the frame has %.3f of the ink at rest".format(share))
            }
        }
    }

    /** One delay for a word moves all its letters together, and the other word is not touched by it. */
    @Test
    fun aDelayMovesAllLettersOfAWordTogether() = runComposeUiTest {
        val text = AnnotatedString("MINI MILL")
        val slots = listOf(
            PieceSlotV2("MINI#0", startMs = 0, endMs = 500, curve = CurveV2.Linear),
            PieceSlotV2("MILL#0", startMs = 500, endMs = 1000, curve = CurveV2.Linear),
        )
        // A small spacing, so that the first word does not grow into the second one while that waits.
        val fixture = Fixture(label(0.sp, text), label(2.sp, text), slots = slots)
        assertSplit(fixture)
        assertEquals(2, fixture.plan.groups.size, "each word must stay one piece")
        val first = fixture.letters(fixture.rest(atEnd = false))
        val last = fixture.letters(fixture.rest(atEnd = true))
        for ((progress, shares) in listOf(0.25f to (0.5 to 0.0), 0.5f to (1.0 to 0.0), 0.75f to (1.0 to 0.5))) {
            val letters = fixture.letters(fixture.frame(progress))
            assertEquals(8, letters.size, "progress $progress: wrong number of letters: ${places(letters)}")
            for (i in letters.indices) {
                val share = if (i < 4) shares.first else shares.second
                val off = abs(first[i].center + (last[i].center - first[i].center) * share - letters[i].center)
                assertTrue(off <= 1.0, "progress $progress: letter $i is %.2f px off: ${places(letters)}".format(off))
            }
        }
    }

    @Test
    fun centredText() = runComposeUiTest {
        fun centred(tracking: TextUnit) = label(tracking, align = TextAlign.Center, minWidthPx = BOX_PX, maxWidthPx = BOX_PX)
        checkMove(centred(0.sp), centred(8.sp))
    }

    @Test
    fun endAlignedText() = runComposeUiTest {
        fun atEnd(tracking: TextUnit) = label(tracking, align = TextAlign.End, minWidthPx = BOX_PX, maxWidthPx = BOX_PX)
        checkMove(atEnd(0.sp), atEnd(8.sp))
    }

    /** The word goes from the start of the box to its end while its letters move apart. */
    @Test
    fun theTextMovesAtTheSameTime() = runComposeUiTest {
        checkMove(
            label(0.sp, minWidthPx = BOX_PX, maxWidthPx = BOX_PX),
            label(8.sp, align = TextAlign.End, minWidthPx = BOX_PX, maxWidthPx = BOX_PX),
        )
    }

    /** The tracking sits on a run that covers only a part of the word. */
    @Test
    fun trackedRunInsideAWord() = runComposeUiTest {
        fun partly(tracking: TextUnit) = buildAnnotatedString {
            append(WORD.take(3))
            withStyle(SpanStyle(letterSpacing = tracking)) { append(WORD.drop(3)) }
        }
        checkMove(label(2.sp, partly(2.sp)), label(2.sp, partly(10.sp))) {
            // No space changes inside "MINI", so it stays one part.
            assertEquals(mapOf(WORD to listOf("MINI", "M", "U", "M")), it.split)
            assertTrue(!it.plan.groups.single().styleChanged, "only the spacing changes, so nothing may fade")
        }
    }

    /** Two styles in one text: only the word whose tracking changes leaves the plain drawing path. */
    @Test
    fun onlyTheWordThatChangesIsSpacedAgain() = runComposeUiTest {
        fun words(tracking: TextUnit) = buildAnnotatedString {
            append("MINI ")
            withStyle(SpanStyle(color = Color.Red, letterSpacing = tracking)) { append("MILL") }
        }
        checkMove(label(0.sp, words(0.sp)), label(0.sp, words(10.sp)), lineLetters = listOf(8)) {
            assertSplit(it)
            assertEquals(setOf("MILL"), it.split.keys)
        }
    }

    @Test
    fun severalLines() = runComposeUiTest {
        val text = AnnotatedString("MINI\nMILL")
        checkMove(label(0.sp, text), label(8.sp, text), lineLetters = listOf(4, 4))
    }

    /** The box is a little too narrow for both words, so the text wraps at both ends. */
    @Test
    fun wrappedLines() = runComposeUiTest {
        val text = AnnotatedString("MINI MILL")
        val narrow = oneLineWidth(text, 2.sp) - 12
        checkMove(label(2.sp, text, maxWidthPx = narrow), label(6.sp, text, maxWidthPx = narrow), lineLetters = listOf(4, 4))
    }

    /** The wider spacing pushes the second word to a new line. It must arrive with its new spacing. */
    @Test
    fun aWordThatWrapsBecauseOfTheSpacing() = runComposeUiTest {
        val text = AnnotatedString("MINI MILL")
        val wide = oneLineWidth(text, 0.sp) + 2
        val fixture = Fixture(label(0.sp, text, maxWidthPx = wide), label(8.sp, text, maxWidthPx = wide))
        assertEquals(1, fixture.fromLayout.lineCount)
        assertEquals(2, fixture.toLayout.lineCount)
        assertEquals(setOf("MINI", "MILL"), fixture.split.keys)
        assertLetters(fixture.letters(fixture.rest(atEnd = false)), fixture.letters(fixture.frame(0f)), EDGE_TOLERANCE_PX, "first frame")
        for (line in 0..1) {
            val rows = fixture.rowsOf(line, fixture.toLayout)
            val rest = fixture.letters(fixture.rest(atEnd = true), rows)
            assertEquals(4, rest.size, "line $line at rest")
            assertLetters(rest, fixture.letters(fixture.frame(1f), rows), EDGE_TOLERANCE_PX, "line $line, last frame")
        }
    }

    private fun oneLineWidth(text: AnnotatedString, tracking: TextUnit): Int {
        val styled = label(tracking, text)
        return TwoConditionPartitioner.measureWholeParagraph(styled, MagicTextV2TestSupport.createMeasurer(Density(DENSITY))).size.width
    }

    /** A paragraph with letter spacing draws no "ffi" ligature, so those letters move apart too. */
    @Test
    fun trackedTextHasNoLigatures() = runComposeUiTest {
        val text = AnnotatedString("office")
        checkMove(label(6.sp, text, family = "HankenGrotesk"), label(12.sp, text, family = "HankenGrotesk"), lineLetters = listOf(6))
    }

    /** The same for a move that changes the size: its outlines must not have the ligature. */
    @Test
    fun aTrackedSizeMoveHasNoLigatures() = runComposeUiTest {
        val text = AnnotatedString("office")
        val fixture = Fixture(
            label(6.sp, text, family = "HankenGrotesk", sizeSp = 24),
            label(12.sp, text, family = "HankenGrotesk", sizeSp = 48),
        )
        assertNotNull(assertNotNull(fixture.plan.groups.single().sizeMorphAsset).fromVectorRuns, "the move must draw outlines")
        assertEquals(6, fixture.letters(fixture.rest(atEnd = false)).size, "the text at rest must show each letter apart")
        assertLetters(fixture.letters(fixture.rest(atEnd = false)), fixture.letters(fixture.frame(0f)), EDGE_TOLERANCE_PX, "first frame")
        assertLetters(fixture.letters(fixture.rest(atEnd = true)), fixture.letters(fixture.frame(1f)), EDGE_TOLERANCE_PX, "last frame")
        assertEquals(6, fixture.letters(fixture.frame(0.5f)).size, "the middle frame must show each letter apart")
    }

    /**
     * Only the first text has an "ffi" ligature. Its letters start inside the width of the ligature and
     * move to their places in straight lines. Nothing fades.
     */
    @Test
    fun aLigatureOpensIntoLetters() = runComposeUiTest {
        val text = AnnotatedString("office")
        val fixture = Fixture(label(0.sp, text, family = "HankenGrotesk"), label(8.sp, text, family = "HankenGrotesk"))
        assertEquals(mapOf("office" to listOf("o", "f", "f", "i", "c", "e")), fixture.split)
        assertSplit(fixture)
        val parts = fixture.plan.groups.single().letterSpacingMove!!.letters
        val starts = parts.map { it.sourcePieces.single().originX.toDouble() }
        val ends = parts.map { it.targetPieces.single().originX.toDouble() }
        val ligature = fixture.fromLayout.getBoundingBox(1).left..fixture.fromLayout.getBoundingBox(3).right
        assertTrue(starts.subList(1, 4).all { it > ligature.start - 0.01 && it < ligature.endInclusive }, "f, f and i must start inside $ligature: $starts")
        assertTrue(starts.zipWithNext().all { (a, b) -> a < b }, "the letters must start in order: $starts")
        // An "i" is narrow, so it starts well after two equal thirds of the ligature.
        val third = (ligature.endInclusive - ligature.start) / 3
        assertTrue(starts[3] > ligature.start + 2 * third + 1, "the i must start at its own place: $starts, $ligature")

        val first = fixture.letters(fixture.rest(atEnd = false))
        val last = fixture.letters(fixture.rest(atEnd = true))
        assertEquals(6, last.size, "the last text at rest must show each letter apart: ${places(last)}")
        assertLetters(first, fixture.letters(fixture.frame(0f)), EDGE_TOLERANCE_PX, "first frame")
        assertLetters(last, fixture.letters(fixture.frame(1f)), EDGE_TOLERANCE_PX, "last frame")
        // Just after the start the letters still touch. Together they must fill the ligature.
        val opened = fixture.letters(fixture.frame(0.02f))
        for ((name, off) in listOf(
            "left edge of the ligature" to first[1].left - opened[1].left,
            "right edge of the ligature" to first[first.size - 3].right - opened[opened.size - 3].right,
        )) {
            assertTrue(abs(off) <= 2.0, "$name is %.2f px off: ${places(first)}, then ${places(opened)}".format(off))
        }
        // From here on every letter stands apart.
        for (progress in listOf(0.5f, 0.75f, 0.98f)) {
            val letters = fixture.letters(fixture.frame(progress))
            assertEquals(6, letters.size, "progress $progress: wrong number of letters: ${places(letters)}")
            for (i in letters.indices) {
                val expected = last[i].center - (ends[i] - starts[i]) * (1 - progress)
                val off = abs(expected - letters[i].center)
                assertTrue(off <= 1.0, "progress $progress: letter $i is %.2f px off: ${places(letters)}. Planned ${fixture.planned}".format(off))
            }
        }
    }

    /** A code font draws "=>" as one arrow at every spacing. An "=" and a ">" look different, so it stays one part. */
    @Test
    fun anArrowOfACodeFontStaysOnePart() = runComposeUiTest {
        val text = AnnotatedString("a=>b")
        val fixture = Fixture(label(0.sp, text, family = "JetBrainsMono"), label(8.sp, text, family = "JetBrainsMono"))
        assertEquals(mapOf("a=>b" to listOf("a", "=>", "b")), fixture.split)
        // The arrow is one shape at the start and two letters at the end, so only it must fade.
        val letters = assertNotNull(fixture.plan.groups.single().letterSpacingMove).letters
        assertEquals(listOf(false, true, false), letters.map { it.styleChanged })
    }

    /** Each letter brings its own shadow. */
    @Test
    fun textWithAShadow() = runComposeUiTest {
        // Faint enough to stay below half coverage, so only the letters count.
        val shadow = Shadow(Color.Black.copy(alpha = 0.2f), Offset(2f, 2f), 3f)
        checkMove(
            label(0.sp, shadow = shadow),
            label(8.sp, shadow = shadow),
            endTolerancePx = RASTER_TOLERANCE_PX,
            pathTolerancePx = RASTER_TOLERANCE_PX,
        )
    }

    /** Any font will do here, even one without these letters. */
    @Test
    fun rightToLeftLettersMoveToo() = runComposeUiTest {
        val text = AnnotatedString("\u05E9\u05DC\u05D5\u05DD")
        val fixture = Fixture(label(0.sp, text), label(8.sp, text))
        assertSplit(fixture)
        assertEquals(4, fixture.split.values.single().size)
        fun edges(rgba: ByteArray) = assertNotNull(MagicTextV2TestSupport.measureSubpixelEdges(rgba, fixture.w, fixture.h))
        val first = edges(fixture.rest(atEnd = false))
        val last = edges(fixture.rest(atEnd = true))
        for (progress in listOf(0f, 0.02f, 0.5f, 0.98f, 1f)) {
            val frame = edges(fixture.frame(progress))
            val left = first.left + (last.left - first.left) * progress
            val right = first.right + (last.right - first.right) * progress
            assertTrue(abs(left - frame.left) <= RASTER_TOLERANCE_PX, "progress $progress: the text starts in the wrong place")
            assertTrue(abs(right - frame.right) <= RASTER_TOLERANCE_PX, "progress $progress: the text ends in the wrong place")
        }
    }

    /** Arabic letters join, and the paragraph gives them no spacing. They must not be cut apart. */
    @Test
    fun joinedLettersStayTogether() = runComposeUiTest {
        val text = AnnotatedString("\u0633\u0644\u0627\u0645")
        assertTrue(Fixture(label(0.sp, text), label(8.sp, text)).split.values.all { it.size == 1 })
    }

    @Test
    fun underlineGrowsWithTheSpacing() = runComposeUiTest { checkBar(SpanStyle(textDecoration = TextDecoration.Underline)) }

    @Test
    fun strikethroughGrowsWithTheSpacing() = runComposeUiTest { checkBar(SpanStyle(textDecoration = TextDecoration.LineThrough)) }

    @Test
    fun backgroundGrowsWithTheSpacing() = runComposeUiTest { checkBar(SpanStyle(background = Color.Blue)) }

    /** A size in em is relative to the text around it. The bars must have the size of the letters. */
    @Test
    fun barsOfTextWithARelativeSize() = runComposeUiTest {
        for (line in listOf(TextDecoration.Underline, TextDecoration.LineThrough)) {
            checkBar(SpanStyle(fontSize = 2.em, textDecoration = line))
        }
    }

    /** "LLLL" is a whole number of pixels wide. Such a word was refused as a piece, so two copies faded. */
    @Test
    fun anUnderlinedWordOfWholeWidth() = runComposeUiTest {
        checkBar(SpanStyle(textDecoration = TextDecoration.Underline), word = "LLLL", minWidthPx = BOX_PX)
    }

    /** The bar must be one unbroken shape that keeps its height and its row. */
    private fun checkBar(bar: SpanStyle, word: String = WORD, minWidthPx: Int = 0) {
        val text = buildAnnotatedString { withStyle(bar) { append(word) } }
        fun end(spacing: TextUnit) = label(spacing, text, minWidthPx = minWidthPx)
        val fixture = Fixture(end(0.sp), end(8.sp))
        assertSplit(fixture)
        // Over all rows the bar joins the letters into one long run of columns.
        val first = fixture.letters(fixture.rest(atEnd = false)).single()
        val last = fixture.letters(fixture.rest(atEnd = true)).single()
        // The last letter's own spacing holds only the bar.
        val (restHeight, restRow) = fixture.column(fixture.rest(atEnd = true), last.right.toInt() - 5)
        for (progress in listOf(0f, 0.5f, 0.98f, 1f)) {
            val frame = fixture.frame(progress)
            val line = fixture.letters(frame).single()
            val right = first.right + (last.right - first.right) * progress
            assertTrue(abs(first.left - line.left) <= EDGE_TOLERANCE_PX, "progress $progress: the bar starts in the wrong place")
            assertTrue(abs(right - line.right) <= EDGE_TOLERANCE_PX, "progress $progress: the bar ends in the wrong place")
            if (progress < 0.5f) continue
            val (height, row) = fixture.column(frame, line.right.toInt() - 5)
            assertTrue(abs(restHeight - height) <= 0.5, "progress $progress: the bar is %.2f px high, not %.2f".format(height, restHeight))
            assertTrue(abs(restRow - row) <= 0.75, "progress $progress: the bar is on row %.2f, not %.2f".format(row, restRow))
        }
    }

    /** A frame depends only on its time: playing backwards or jumping to the middle gives the same pixels. */
    @Test
    fun framesDoNotDependOnTheOrder() = runComposeUiTest {
        val shadow = Shadow(Color.Black.copy(alpha = 0.2f), Offset(2f, 2f), 3f)
        for (style in listOf(null, shadow)) {
            val times = listOf(0f, 0.25f, 0.5f, 0.75f, 1f)
            val forward = Fixture(label(0.sp, shadow = style), label(8.sp, shadow = style))
            val frames = times.associateWith { forward.frame(it) }
            val scrubbed = Fixture(label(0.sp, shadow = style), label(8.sp, shadow = style))
            for (t in listOf(0.5f) + times.reversed()) {
                assertEquals(0, MagicTextV2TestSupport.compareRgba(frames.getValue(t), scrubbed.frame(t), tolerance = 0).maxDelta, "time $t")
            }
        }
    }

    /** By character each letter is its own piece, and moving the pieces already changes the spacing. */
    @Test
    fun singleLettersKeepThePlainPath() = runComposeUiTest {
        checkMove(label(0.sp), label(8.sp), by = MagicMorphBy.Character) {
            assertEquals(WORD.length, it.plan.groups.size, "the word must move letter by letter")
            assertTrue(it.split.isEmpty(), "a single letter has no spacing to change")
        }
    }

    /** Text that keeps its spacing takes none of the new path, tracked or not. */
    @Test
    fun equalSpacingKeepsThePlainPath() = runComposeUiTest {
        val moved = { tracking: TextUnit -> label(tracking, align = TextAlign.End, minWidthPx = BOX_PX, maxWidthPx = BOX_PX) }
        for ((a, b) in listOf(8.sp to 8.sp, TextUnit.Unspecified to 0.sp, 0.sp to 0.sp)) {
            val fixture = Fixture(label(a, minWidthPx = BOX_PX, maxWidthPx = BOX_PX), moved(b))
            assertNull(fixture.plan.groups.single().letterSpacingMove, "$a to $b must move as one plain piece")
        }
    }

    private companion object {
        const val WORD = "MINIMUM"
        const val DENSITY = 2f
        const val DURATION_MS = 1000
        const val PAD = 32

        /** Wide enough for the word at every spacing used here. */
        const val BOX_PX = 900

        /** Two drawings of a small letter can round its edges differently, by up to about 1 px. */
        const val EDGE_TOLERANCE_PX = 1.25

        /** Text drawn from a layout sits on quarter pixels, as in the size-change tests. */
        const val RASTER_TOLERANCE_PX = 1.5
    }
}
