package dev.sebastiano.ciacola.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.fonts.google.FakeTransport
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreviewSubsetSource
import dev.sebastiano.ciacola.core.fonts.google.GoogleFontPreviews
import dev.sebastiano.ciacola.core.fonts.google.bundledFont
import dev.sebastiano.ciacola.core.fonts.google.catalogFamily
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.math.abs
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertTrue
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.foundation.theme.LocalContentColor

@OptIn(ExperimentalTestApi::class, ExperimentalPathApi::class)
class GoogleFontPreviewRowTest {
    private val temp: Path = Files.createTempDirectory("google-font-preview-row")
    private val transport = FakeTransport()
    private val family = catalogFamily("Inter Test", "ofl/intertest")
    private val previews = GoogleFontPreviews(GoogleFontPreviewSubsetSource(transport), cacheDir = temp)

    @AfterTest
    fun cleanUp() {
        temp.deleteRecursively()
    }

    @Test
    fun offlineAnUncachedFamilyShowsItsNameAsPlainText() = runComposeUiTest {
        transport.failing += GoogleFontPreviewSubsetSource(transport).cssUrl(family, GoogleFontPreviews.previewText(family))
        setContent {
            CiacolaJewelTheme(isDark = true) {
                CompositionLocalProvider(LocalGoogleFontPreviews provides previews) { GoogleFontPreviewRow(family) }
            }
        }
        waitUntil(timeoutMillis = 5_000) { transport.requests.isNotEmpty() }
        waitForIdle()
        assertTrue(onAllNodesWithText("Inter Test").fetchSemanticsNodes().size == 1)
        assertTrue(onAllNodesWithContentDescription("Inter Test").fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun withNoPreviewStoreTheRowShowsPlainTextAndFetchesNothing() = runComposeUiTest {
        serveInter()
        setContent { CiacolaJewelTheme(isDark = true) { GoogleFontPreviewRow(family) } }
        waitForIdle()
        assertTrue(onAllNodesWithText("Inter Test").fetchSemanticsNodes().size == 1)
        assertTrue(transport.requests.isEmpty(), "A row with no preview store made requests: ${transport.requests}")
    }

    @Test
    fun aCachedPreviewIsTintedWithTheContentColourInBothThemes() {
        serveInter()
        for (dark in listOf(true, false)) {
            runComposeUiTest {
                var content = Color.Unspecified
                var background = Color.Unspecified
                setContent {
                    CiacolaJewelTheme(isDark = dark) {
                        background = JewelTheme.globalColors.panelBackground
                        content = LocalContentColor.current
                        CompositionLocalProvider(LocalGoogleFontPreviews provides previews) {
                            Box(Modifier.background(background).padding(4.dp).testTag("row")) { GoogleFontPreviewRow(family) }
                        }
                    }
                }
                waitUntil(timeoutMillis = 5_000) { onAllNodesWithContentDescription("Inter Test").fetchSemanticsNodes().isNotEmpty() }
                waitForIdle()
                val pixels = onNodeWithTag("row").captureToImage().toPixelMap()
                var closest = Float.MAX_VALUE
                for (y in 0 until pixels.height) for (x in 0 until pixels.width) closest = minOf(closest, distance(pixels[x, y], content))
                assertTrue(closest < 0.04f, "No pixel has the content colour $content (dark = $dark, nearest distance $closest).")
                assertTrue(distance(background, content) > 0.3f)
            }
        }
    }

    private fun serveInter() {
        val fontUrl = "https://fonts.gstatic.com/l/font?kit=intertest"
        transport.files[GoogleFontPreviewSubsetSource(transport).cssUrl(family, GoogleFontPreviews.previewText(family))] =
            "@font-face { src: url($fontUrl) format('truetype'); }".toByteArray()
        transport.files[fontUrl] = bundledFont("Inter-Regular.ttf")
    }

    private fun distance(a: Color, b: Color): Float = abs(a.red - b.red) + abs(a.green - b.green) + abs(a.blue - b.blue)
}
