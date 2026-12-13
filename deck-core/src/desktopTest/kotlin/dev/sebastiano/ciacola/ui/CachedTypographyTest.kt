package dev.sebastiano.ciacola.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.sp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.ui.LocalTypography
import org.jetbrains.jewel.ui.Typography
import org.jetbrains.jewel.ui.typography

/** [CachedTypography] builds each text style once per theme, not once per call site (#514). */
@OptIn(ExperimentalTestApi::class)
class CachedTypographyTest {

    /** A typography that counts how often each style is built, like Jewel's per-call-site build. */
    private class CountingTypography(val size: Float) : Typography {
        val builds = mutableMapOf<String, Int>()

        private fun build(name: String, sp: Float): TextStyle {
            builds[name] = (builds[name] ?: 0) + 1
            return TextStyle(fontSize = sp.sp)
        }

        override val labelTextStyle: TextStyle @Composable get() = build("label", size)
        override val labelTextSize: TextUnit @Composable get() = size.sp
        override val h0TextStyle: TextStyle @Composable get() = build("h0", size + 12)
        override val h1TextStyle: TextStyle @Composable get() = build("h1", size + 9)
        override val h2TextStyle: TextStyle @Composable get() = build("h2", size + 5)
        override val h3TextStyle: TextStyle @Composable get() = build("h3", size + 3)
        override val h4TextStyle: TextStyle @Composable get() = build("h4", size + 1)
        override val regular: TextStyle @Composable get() = build("regular", size)
        override val medium: TextStyle @Composable get() = build("medium", size - 1)
        override val small: TextStyle @Composable get() = build("small", size - 2)
        override val editorTextStyle: TextStyle @Composable get() = build("editor", size)
        override val consoleTextStyle: TextStyle @Composable get() = build("console", size)
    }

    @Test
    fun manyCallSitesBuildEachStyleOnce() = runComposeUiTest {
        val base = CountingTypography(13f)
        val seen = mutableListOf<TextStyle>()
        var callSites by mutableIntStateOf(5)
        setContent {
            CompositionLocalProvider(LocalTypography provides rememberCachedTypography(base)) {
                repeat(callSites) { i ->
                    key(i) {
                        seen += JewelTheme.typography.regular
                        seen += JewelTheme.typography.small
                    }
                }
            }
        }
        waitForIdle()
        // New call sites appear, as when a panel opens.
        callSites = 40
        waitForIdle()

        assertEquals(1, base.builds["regular"], "regular is built once: ${base.builds}")
        assertEquals(1, base.builds["small"], "small is built once: ${base.builds}")
        assertEquals(TextStyle(fontSize = 13.sp), seen.first(), "the cached style is the base's style")
        seen.filterIndexed { i, _ -> i % 2 == 0 }.forEach { assertSame(seen.first(), it) }
    }

    @Test
    fun anotherThemeTypographyDropsTheCache() = runComposeUiTest {
        val light = CountingTypography(13f)
        val dark = CountingTypography(15f)
        var base: Typography by mutableStateOf(light)
        var latest: TextStyle? = null
        setContent {
            CompositionLocalProvider(LocalTypography provides rememberCachedTypography(base)) {
                latest = JewelTheme.typography.regular
            }
        }
        waitForIdle()
        assertEquals(13.sp, latest?.fontSize)

        base = dark
        waitForIdle()
        assertEquals(15.sp, latest?.fontSize, "the new theme's style shows, not the cached one")
        assertEquals(1, dark.builds["regular"])

        base = light
        waitForIdle()
        assertEquals(13.sp, latest?.fontSize, "switching back reads the first theme again")
    }

    @Test
    fun ciacolaThemeKeepsJewelsStylesWhileCaching() {
        for (dark in listOf(true, false)) runComposeUiTest {
            var cached: TextStyle? = null
            var stock: TextStyle? = null
            setContent {
                CiacolaJewelTheme(isDark = dark) {
                    cached = JewelTheme.typography.regular
                    // The typography Jewel itself provides, read directly with the font measured again.
                    stock = org.jetbrains.jewel.intui.standalone.IntUiTypography.regular
                }
            }
            waitForIdle()
            assertEquals(stock, cached, "the same text style as stock Jewel (dark=$dark)")
        }
    }
}
