package dev.sebastiano.ciacola.replications.jewel

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertSame
import org.jetbrains.jewel.foundation.theme.JewelTheme
import org.jetbrains.jewel.intui.standalone.theme.darkThemeDefinition
import org.jetbrains.jewel.intui.standalone.theme.lightThemeDefinition

/**
 * Jewel specimen surfaces share one theme definition per theme instead of building a new one (and
 * reading the Inter font file again) on every composition. The shared definitions must be the same
 * themes that Jewel builds with its defaults.
 */
class JewelSpecimenThemesTest {

    @Test
    fun `shared definitions equal the definitions Jewel builds with its defaults`() {
        assertEquals(JewelTheme.darkThemeDefinition(), JewelSpecimenThemes.definition(isDark = true))
        assertEquals(JewelTheme.lightThemeDefinition(), JewelSpecimenThemes.definition(isDark = false))
    }

    @Test
    fun `each theme is built once and reused`() {
        assertSame(JewelSpecimenThemes.definition(isDark = true), JewelSpecimenThemes.definition(isDark = true))
        assertSame(JewelSpecimenThemes.definition(isDark = false), JewelSpecimenThemes.definition(isDark = false))
        assertNotEquals(JewelSpecimenThemes.definition(isDark = true), JewelSpecimenThemes.definition(isDark = false))
    }

    @Test
    fun `dark and light share the text styles, which Jewel builds the same way for both`() {
        val dark = JewelSpecimenThemes.definition(isDark = true)
        val light = JewelSpecimenThemes.definition(isDark = false)
        assertSame(dark.defaultTextStyle, light.defaultTextStyle)
        assertSame(dark.editorTextStyle, light.editorTextStyle)
        assertEquals(JewelTheme.lightThemeDefinition().defaultTextStyle, dark.defaultTextStyle)
        assertEquals(JewelTheme.darkThemeDefinition().editorTextStyle, light.editorTextStyle)
    }
}
