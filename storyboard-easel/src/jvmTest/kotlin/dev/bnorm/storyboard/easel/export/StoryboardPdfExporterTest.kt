package dev.bnorm.storyboard.easel.export

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import dev.bnorm.storyboard.text.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.platform.Font
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.bnorm.storyboard.SceneFormat
import dev.bnorm.storyboard.Storyboard
import java.nio.file.Files
import java.nio.file.Path
import kotlin.coroutines.cancellation.CancellationException
import kotlin.io.path.createFile
import kotlin.io.path.deleteRecursively
import kotlin.io.path.exists
import kotlin.io.path.fileSize
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.apache.pdfbox.Loader
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.text.TextPosition

@OptIn(kotlin.io.path.ExperimentalPathApi::class)
class StoryboardPdfExporterTest {

    private val deck = Storyboard.build(title = "ExportDeck") {
        scene(frames = listOf(0, 1, 2)) { Text("Scene 0") }
        scene(frames = listOf(0, 1)) { Text("Scene 1") }
    }

    @Test
    fun writeFailureSurfacesAsFailedStatusInsteadOfThrowing() = runTest {
        val dir = Files.createTempDirectory("pdf-export-fail")
        try {
            // The parent of the target is a regular file, so writing the PDF must fail with an IOException.
            val notADirectory = dir.resolve("blocker").createFile()
            val exporter = StoryboardPdfExporter()
            exporter.exportAsPdf(deck, notADirectory.resolve("out.pdf"))
            val status = exporter.status
            assertIs<ExportStatus.Failed>(status, "A write error must be reported as a visible failure, got $status")
            assertTrue(status.message.isNotBlank())
            assertFalse(exporter.isExporting)
            exporter.dismissFailure()
            assertNull(exporter.status)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun secondExportWhileOneIsRunningIsIgnored() = runTest {
        val dir = Files.createTempDirectory("pdf-export-reentry")
        try {
            val first = dir.resolve("first.pdf")
            val second = dir.resolve("second.pdf")
            val exporter = StoryboardPdfExporter()
            val running = launch { exporter.exportAsPdf(deck, first) }
            yield() // let the first export start and suspend between pages
            assertTrue(exporter.isExporting, "First export is running")
            exporter.exportAsPdf(deck, second)
            running.join()
            assertTrue(first.exists() && first.fileSize() > 0, "First export wrote its PDF")
            assertFalse(second.exists(), "A second export started mid-export must be ignored")
            assertNull(exporter.status, "Status clears after a successful export")
            assertFalse(exporter.isExporting)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun exportedPdfContainsSearchableUnicodeTextInReadingOrderAndSkipsInvisibleNodes() = runTest {
        val richDeck = Storyboard.build(
            title = "RichTextDeck",
            format = SceneFormat(IntSize(960, 540), Density(1f)),
        ) {
            scene(frames = listOf(0)) {
                Column(Modifier.fillMaxSize().padding(32.dp)) {
                    Text(
                        text = "Headline — Architecture Overview",
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                    )
                    Spacer(Modifier.height(16.dp))
                    // Tokenized prose row (similar to MagicText word layout).
                    Row {
                        Text("Transitions", fontSize = 18.sp)
                        Text(" ", fontSize = 18.sp)
                        Text("flow", fontSize = 18.sp)
                        Text(" ", fontSize = 18.sp)
                        Text("from", fontSize = 18.sp)
                        Text(" ", fontSize = 18.sp)
                        Text("A → B…", fontSize = 18.sp)
                    }
                    Spacer(Modifier.height(16.dp))
                    // Syntax-highlighted Kotlin code tokens.
                    val highlightedCode = buildAnnotatedString {
                        withStyle(SpanStyle(color = Color.Magenta, fontWeight = FontWeight.SemiBold)) {
                            append("fun")
                        }
                        append(" ")
                        withStyle(SpanStyle(color = Color.Blue)) {
                            append("provisional")
                        }
                        append("(): String = ")
                        withStyle(SpanStyle(color = Color.Green)) {
                            append("\"hello\"")
                        }
                    }
                    Text(
                        text = highlightedCode,
                        fontSize = 16.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            scene(frames = listOf(0)) {
                Column(Modifier.fillMaxSize().padding(32.dp)) {
                    Text("Visible Slide Two", fontSize = 24.sp)
                    Box(Modifier.alpha(0f)) {
                        Text("Hidden Alpha Zero Text", fontSize = 18.sp)
                    }
                }
            }
        }

        val dir = Files.createTempDirectory("pdf-export-text-layer")
        try {
            val pdfPath = dir.resolve("rich.pdf")
            val exporter = StoryboardPdfExporter()
            exporter.exportAsPdf(richDeck, pdfPath)

            assertNull(exporter.status)
            assertTrue(pdfPath.exists() && pdfPath.fileSize() > 0)

            Loader.loadPDF(pdfPath.toFile()).use { doc ->
                assertEquals(2, doc.numberOfPages)

                val page1Stripper = RecordingTextStripper().apply {
                    startPage = 1
                    endPage = 1
                }
                val page1Text = page1Stripper.getText(doc)
                assertTrue(page1Text.contains("Headline — Architecture Overview"), "Missing headline in:\n$page1Text")
                assertTrue(page1Text.contains("Transitions flow from A → B…"), "Missing tokenized Unicode prose in:\n$page1Text")
                assertTrue(
                    page1Text.contains("""fun provisional(): String = "hello""""),
                    "Missing syntax-highlighted Kotlin code in:\n$page1Text",
                )

                val headlineIdx = page1Text.indexOf("Headline")
                val proseIdx = page1Text.indexOf("Transitions")
                val codeIdx = page1Text.indexOf("fun provisional")
                assertTrue(headlineIdx in 0 until proseIdx, "Headline should precede prose:\n$page1Text")
                assertTrue(proseIdx in 0 until codeIdx, "Prose should precede code:\n$page1Text")

                val headlineY = page1Stripper.firstYFor("Headline")
                val proseY = page1Stripper.firstYFor("Transitions")
                val codeY = page1Stripper.firstYFor("provisional")
                assertTrue(headlineY < proseY && proseY < codeY, "Expected top-down Y coords: $headlineY < $proseY < $codeY")

                val page2Text = PDFTextStripper().apply {
                    startPage = 2
                    endPage = 2
                }.getText(doc)
                assertTrue(page2Text.contains("Visible Slide Two"), "Missing slide 2 text in:\n$page2Text")
                assertFalse(page2Text.contains("Hidden Alpha Zero Text"), "Invisible alpha=0 text leaked into:\n$page2Text")
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun scaledTextKeepsEveryLineWhereThePageShowsIt() = runTest {
        // Two copies of one text: as laid out at the top, and at half size in the lower half.
        val scaledDeck = Storyboard.build(
            title = "ScaledTextDeck",
            format = SceneFormat(IntSize(960, 540), Density(1f)),
        ) {
            scene(frames = listOf(0)) {
                Box(Modifier.fillMaxSize()) {
                    Text("Alpha\nBravo\nCharlie\nDelta", fontSize = 40.sp)
                    Box(
                        Modifier.padding(top = 300.dp).graphicsLayer {
                            scaleX = 0.5f
                            scaleY = 0.5f
                            transformOrigin = TransformOrigin(0f, 0f)
                        },
                    ) {
                        Text("Echo\nFoxtrot\nGolf\nHotel", fontSize = 40.sp)
                    }
                }
            }
        }

        withExportedPage(scaledDeck) { text, stripper ->
            for (line in listOf("Echo", "Foxtrot", "Golf", "Hotel")) {
                assertTrue(text.contains(line), "Missing '$line' in:\n$text")
            }
            val fullStep = stripper.firstYFor("Bravo") - stripper.firstYFor("Alpha")
            val halfStep = stripper.firstYFor("Foxtrot") - stripper.firstYFor("Echo")
            assertEquals(fullStep / 2f, halfStep, 1f, "Lines at half size sit half as far apart")
        }
    }

    @Test
    fun textTurnedByAQuarterIsSelectable() = runTest {
        val turnedDeck = Storyboard.build(
            title = "TurnedTextDeck",
            format = SceneFormat(IntSize(960, 540), Density(1f)),
        ) {
            scene(frames = listOf(0)) {
                Box(Modifier.fillMaxSize()) {
                    Text("Upward\nlabel", fontSize = 24.sp, modifier = Modifier.padding(start = 200.dp, top = 200.dp).graphicsLayer { rotationZ = -90f })
                    Text("Downward\nlegend", fontSize = 24.sp, modifier = Modifier.padding(start = 600.dp, top = 200.dp).graphicsLayer { rotationZ = 90f })
                }
            }
        }

        withExportedPage(turnedDeck) { text, stripper ->
            for (word in listOf("Upward", "label", "Downward", "legend")) {
                assertTrue(text.contains(word), "Missing '$word' in:\n$text")
            }
            assertEquals(90f, stripper.directionOf("Upward"), "The label reads upwards")
            assertEquals(270f, stripper.directionOf("Downward"), "The legend reads downwards")
        }
    }

    @Test
    fun aLetterThatTheFirstFontDoesNotHaveIsSelectableToo() = runTest {
        val fonts = Path.of("../deck/src/desktopMain/resources/fonts")
        // JetBrains Mono has no Korean letters.
        val latin = fonts.resolve("JetBrainsMono-Regular.ttf")
        val exporter = StoryboardPdfExporter(textFonts = listOf(latin, fonts.resolve("NanumPenScript-Regular.ttf")))
        val family = FontFamily(Font(latin.toFile()))
        val mixedDeck = Storyboard.build(
            title = "MixedTextDeck",
            format = SceneFormat(IntSize(960, 540), Density(1f)),
        ) {
            scene(frames = listOf(0)) {
                // Texts that are closer to each other are exported as one.
                Row(horizontalArrangement = Arrangement.spacedBy(100.dp)) {
                    for (text in listOf("[", "Hello 한글 world", "]")) Text(text, fontSize = 40.sp, fontFamily = family)
                }
            }
        }

        withExportedPage(mixedDeck, exporter) { text, stripper ->
            assertTrue(text.contains("Hello 한글 world"), "Letters are missing in: $text")
            // The text takes the space between its neighbours, as it does on the slide.
            assertEquals(stripper.edgesOf("[").endInclusive + 100f, stripper.edgesOf("H").start, 1.5f, "start of the text")
            assertEquals(stripper.edgesOf("]").start - 100f, stripper.edgesOf("d").endInclusive, 1.5f, "end of the text")
        }
    }

    @Test
    fun aSeeThroughBackgroundIsOverBlackLikeInTheVideo() = runTest {
        val seeThroughDeck = Storyboard.build(
            title = "SeeThroughDeck",
            format = SceneFormat(IntSize(320, 180), Density(1f)),
        ) {
            scene(frames = listOf(0)) { Box(Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.2f))) }
        }
        val dir = Files.createTempDirectory("pdf-export-see-through")
        try {
            val pdfPath = dir.resolve("see-through.pdf")
            val exporter = StoryboardPdfExporter()
            exporter.exportAsPdf(seeThroughDeck, pdfPath)
            assertNull(exporter.status)
            // The page as a reader draws it, not only the image in it.
            val page = Loader.loadPDF(pdfPath.toFile()).use { PDFRenderer(it).renderImage(0) }
            val red = page.getRGB(160, 90) shr 16 and 0xFF
            assertEquals(51f, red.toFloat(), 2f, "White at 20% over black")
        } finally {
            dir.deleteRecursively()
        }
    }

    private suspend fun withExportedPage(
        storyboard: Storyboard,
        exporter: StoryboardPdfExporter = StoryboardPdfExporter(),
        check: (String, RecordingTextStripper) -> Unit,
    ) {
        val dir = Files.createTempDirectory("pdf-export-placement")
        try {
            val pdfPath = dir.resolve("placement.pdf")
            exporter.exportAsPdf(storyboard, pdfPath)
            assertNull(exporter.status)
            Loader.loadPDF(pdfPath.toFile()).use { doc ->
                // Without sorting, PDFBox splits turned text into letters. PDFKit reads it as words either way.
                val stripper = RecordingTextStripper().apply { sortByPosition = true }
                check(stripper.getText(doc), stripper)
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cancellingMidPdfExportResetsStateAndDoesNotWriteOutput() = runTest {
        val dir = Files.createTempDirectory("pdf-export-cancel")
        try {
            val out = dir.resolve("cancelled.pdf")
            val exporter = StoryboardPdfExporter()
            val job = launch {
                assertFailsWith<CancellationException> {
                    exporter.exportAsPdf(deck, out)
                }
            }
            yield()
            assertTrue(exporter.isExporting)
            exporter.cancel()
            job.join()

            assertNull(exporter.status)
            assertFalse(exporter.isExporting)
            assertFalse(out.exists(), "Cancelled PDF export must not leave a partial file")
        } finally {
            dir.deleteRecursively()
        }
    }

    private class RecordingTextStripper : PDFTextStripper() {
        private val positions = mutableListOf<Pair<String, Float>>()
        private val directions = mutableListOf<Pair<String, Float>>()
        private val letters = mutableListOf<TextPosition>()

        override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
            textPositions.firstOrNull()?.let { pos ->
                positions += text to pos.yDirAdj
                directions += text to pos.dir
            }
            letters += textPositions
            super.writeString(text, textPositions)
        }

        fun firstYFor(substring: String): Float =
            positions.first { (chunk, _) -> chunk.contains(substring) }.second

        /** The left and the right edge of the last [letter] on the page. */
        fun edgesOf(letter: String): ClosedFloatingPointRange<Float> =
            letters.last { it.unicode == letter }.let { it.xDirAdj..it.xDirAdj + it.widthDirAdj }

        /** The angle the text reads at, counterclockwise: 0, 90, 180 or 270. */
        fun directionOf(substring: String): Float =
            directions.first { (chunk, _) -> chunk.contains(substring) }.second
    }
}
