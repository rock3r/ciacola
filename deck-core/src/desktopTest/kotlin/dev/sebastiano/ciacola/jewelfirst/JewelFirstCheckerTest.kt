package dev.sebastiano.ciacola.jewelfirst

import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class JewelFirstCheckerTest {
    private val checker = JewelFirstChecker()
    private val studioFile = "deck-timeline/src/desktopMain/kotlin/dev/sebastiano/ciacola/timeline/Panel.desktop.kt"

    private fun check(source: String, baseline: String = "", path: String = studioFile) =
        checker.check(mapOf(path to source.trimIndent()), baseline)

    @Test
    fun `a banned import fails and names the Jewel replacement`() {
        val report = check(
            """
            package dev.sebastiano.ciacola.timeline

            import androidx.compose.ui.window.Popup
            """,
        )
        assertFalse(report.passed)
        val violation = report.violations.single()
        assertEquals(3, violation.line)
        assertEquals("androidx.compose.ui.window.Popup", violation.api.fqName)
        val message = JewelFirstChecker.format(report)
        assertContains(message, "$studioFile:3: androidx.compose.ui.window.Popup")
        assertContains(message, "org.jetbrains.jewel.ui.component.PopupContainer")
        assertContains(message, "// jewel-exception:")
    }

    @Test
    fun `an aliased import fails`() {
        val report = check("import androidx.compose.foundation.text.BasicTextField as RawField")
        assertEquals("androidx.compose.foundation.text.BasicTextField", report.violations.single().api.fqName)
    }

    @Test
    fun `a wildcard import fails only when the banned name is used`() {
        val used = check(
            """
            import androidx.compose.ui.window.*

            fun show() = Popup(onDismissRequest = {}) {}
            """,
        )
        assertEquals("androidx.compose.ui.window.Popup", used.violations.single().api.fqName)

        val unused = check(
            """
            import androidx.compose.ui.window.*

            val props = PopupProperties(focusable = true)
            """,
        )
        assertTrue(unused.passed, JewelFirstChecker.format(unused))
    }

    @Test
    fun `a fully qualified use fails`() {
        val report = check("fun show() = androidx.compose.ui.window.Popup(onDismissRequest = {}) {}")
        assertEquals(1, report.violations.single().line)
    }

    @Test
    fun `a hex colour literal fails in Studio chrome`() {
        val report = check(
            """
            val panel = Color(0xFF2B2D30)
            val qualified = androidx.compose.ui.graphics.Color(0x33F5A623)
            val named = Color.White
            val custom = SomeColor(0xFF000000)
            val text = "Color(0xFF000000)"
            // A comment may say Color(0xFF000000).
            """,
        )
        assertEquals(listOf(1, 2), report.violations.map { it.line })
        assertEquals(JewelFirstRules.hexColorLiteral, report.violations.first().api)
        assertContains(JewelFirstChecker.format(report), "StudioColors")
    }

    @Test
    fun `a hex colour literal passes in a palette file or with a reason`() {
        val palette = check("val playhead = Color(0xFFFF6B57)", path = JewelFirstRules.colorPaletteFiles.last())
        assertTrue(palette.passed, JewelFirstChecker.format(palette))

        val marked = check(
            """
            // jewel-exception: drawn over slide content, not over the Studio panel
            val scrim = Color(0x99000000)
            """,
        )
        assertTrue(marked.passed, JewelFirstChecker.format(marked))
    }

    @Test
    fun `any Material import fails`() {
        val report = check(
            """
            import androidx.compose.material.Button
            import androidx.compose.material3.Text
            import androidx.compose.material.icons.Icons
            """,
        )
        assertEquals(listOf(1, 2, 3), report.violations.map { it.line })
    }

    @Test
    fun `similar names that Jewel APIs take are not banned`() {
        val report = check(
            """
            import androidx.compose.ui.window.PopupProperties
            import androidx.compose.ui.window.PopupPositionProvider
            import androidx.compose.foundation.text.input.rememberTextFieldState
            import org.jetbrains.jewel.ui.component.Popup
            import org.jetbrains.jewel.ui.component.Text
            """,
        )
        assertTrue(report.passed, JewelFirstChecker.format(report))
    }

    @Test
    fun `comments and strings are not uses`() {
        val report = check(
            """
            // Unlike androidx.compose.ui.window.Popup, PopupContainer draws rounded corners.
            /* androidx.compose.material.Button */
            val label = "androidx.compose.ui.window.Popup"
            """,
        )
        assertTrue(report.passed, JewelFirstChecker.format(report))
    }

    @Test
    fun `a raw string spanning lines is not code and does not open a comment`() {
        val q = "\"\"\""
        val source = listOf(
            "val doc = $q",
            "    androidx.compose.ui.window.Popup is the raw API /* not a comment",
            "    androidx.compose.material.Button",
            "$q",
            "fun show() = androidx.compose.ui.window.Popup(onDismissRequest = {}) {}",
        ).joinToString("\n")
        val report = checker.check(mapOf(studioFile to source), "")
        assertEquals(listOf(5), report.violations.map { it.line }, JewelFirstChecker.format(report))
    }

    private fun violationLines(vararg lines: String): List<Int> {
        val report = checker.check(mapOf(studioFile to lines.joinToString("\n")), "")
        assertTrue(report.badMarkers.isEmpty() && report.unusedMarkers.isEmpty(), JewelFirstChecker.format(report))
        return report.violations.map { it.line }
    }

    private val popupUse = "fun show() = androidx.compose.ui.window.Popup(onDismissRequest = {}) {}"

    @Test
    fun `nested block comments stay comments until the outer end`() {
        assertEquals(
            listOf(5),
            violationLines(
                "/* outer /* inner */ androidx.compose.ui.window.Popup */",
                "/* a /* b */ still comment androidx.compose.material.Button",
                popupUse,
                "*/",
                popupUse,
            ),
        )
        assertEquals(
            listOf(3),
            violationLines(
                "/* outer /* inner */ androidx.compose.ui.window.Popup */",
                "/* a /* b */ c */",
                popupUse,
            ),
        )
        assertEquals(
            emptyList<Int>(),
            violationLines(
                "/* a /* b */",
                popupUse,
                "*/",
            ),
        )
    }

    @Test
    fun `char literals open no string`() {
        assertEquals(
            listOf(1, 2, 3),
            violationLines(
                "val q = '\"'; $popupUse",
                "val a = '\\''; $popupUse",
                "val u = '\\u0022'; $popupUse",
            ),
        )
    }

    @Test
    fun `escaped quotes stay inside the string`() {
        assertEquals(
            listOf(2),
            violationLines(
                "val s = \"say \\\"androidx.compose.ui.window.Popup\\\" here\"",
                "val t = \"a\\\\\"; $popupUse",
            ),
        )
    }

    @Test
    fun `string templates are code with their own strings`() {
        assertEquals(
            listOf(2, 3, 4),
            violationLines(
                "val s = \"\${foo(\"androidx.compose.ui.window.Popup\")} text\"",
                "val t = \"\${foo(\"a\")}\"; $popupUse",
                "val r = \"\"\"\${\"x\"}\"\"\"; $popupUse",
                "val u = \"\${androidx.compose.ui.window.Popup::class} { }\"",
                "val m = \"\${mapOf(1 to \"}\").size} androidx.compose.ui.window.Popup\"",
            ),
        )
    }

    @Test
    fun `a template spanning lines inside an ordinary string keeps the string open`() {
        assertEquals(
            listOf(3),
            violationLines(
                "val s = \"\${",
                "42",
                "} androidx.compose.ui.window.Popup\"; $popupUse",
                "val after = 1",
            ),
        )
    }

    @Test
    fun `comment markers inside strings and quotes inside comments`() {
        assertEquals(
            listOf(2, 4),
            violationLines(
                "val url = \"https://example.com/androidx.compose.ui.window.Popup\"",
                "val u = \"http://x\"; $popupUse",
                "// a \"quoted\" word and an open \" quote",
                popupUse,
            ),
        )
    }

    @Test
    fun `a string that spells the marker is not a marker`() {
        val report = check(
            """
            val hint = "jewel-exception: this text only documents the marker format"
            import androidx.compose.ui.window.Popup
            """,
        )
        assertTrue(report.unusedMarkers.isEmpty(), JewelFirstChecker.format(report))
        assertTrue(report.badMarkers.isEmpty(), JewelFirstChecker.format(report))
        assertEquals(2, report.violations.single().line)
    }

    @Test
    fun `a marker with a reason passes on the same line or the line above`() {
        val report = check(
            """
            import androidx.compose.ui.window.Window // jewel-exception: slide-only capture window with no Studio chrome
            // jewel-exception: the presenter GPU context must be warmed inside this window
            import androidx.compose.ui.window.Popup
            """,
        )
        assertTrue(report.passed, JewelFirstChecker.format(report))
    }

    @Test
    fun `a marker with an empty or short reason fails`() {
        for (marker in listOf("// jewel-exception:", "// jewel-exception", "// jewel-exception: needed")) {
            val report = check(
                """
                $marker
                import androidx.compose.ui.window.Popup
                """,
            )
            assertFalse(report.passed, marker)
            assertEquals(1, report.violations.size, marker)
            assertContains(report.badMarkers.single(), "$studioFile:1:")
        }
    }

    @Test
    fun `a marker that covers nothing fails`() {
        val report = check(
            """
            // jewel-exception: this used to wrap a raw popup for the colour picker
            import org.jetbrains.jewel.ui.component.PopupContainer
            """,
        )
        assertContains(report.unusedMarkers.single(), "$studioFile:1:")
    }

    @Test
    fun `excluded paths are ignored`() {
        val source = "import androidx.compose.foundation.text.BasicText"
        val outOfScope = listOf(
            "deck/src/desktopMain/kotlin/dev/sebastiano/ciacola/replications/jewel/Specimen.kt",
            "deck/src/desktopMain/kotlin/dev/sebastiano/ciacola/decks/TypographySpecimens.desktop.kt",
            "deck-effects/src/commonMain/kotlin/dev/sebastiano/ciacola/effects/KeynoteComponents.kt",
            "deck-core/src/desktopMain/kotlin/dev/sebastiano/ciacola/document/Render.desktop.kt",
            "deck-timeline/src/desktopTest/kotlin/dev/sebastiano/ciacola/timeline/PanelTest.kt",
            "storyboard/src/commonMain/kotlin/dev/bnorm/storyboard/Text.kt",
            "examples/basic/src/commonMain/kotlin/Main.kt",
        )
        for (path in outOfScope) {
            assertFalse(checker.isInScope(path), path)
            assertTrue(check(source, path = path).passed, path)
        }
        val inScope = listOf(
            studioFile,
            "deck/src/desktopMain/kotlin/dev/sebastiano/ciacola/studio/warmup/PresentationWarmUpUi.kt",
            "deck-core/src/desktopMain/kotlin/dev/sebastiano/ciacola/ui/InspectorNumberField.desktop.kt",
            "deck-inspector/src/commonMain/kotlin/dev/sebastiano/ciacola/inspector/lint/Lint.kt",
            "deck-presenter/src/desktopMain/kotlin/dev/sebastiano/ciacola/presenter/PresenterTopBar.desktop.kt",
        )
        for (path in inScope) assertTrue(checker.isInScope(path), path)
    }

    @Test
    fun `a baseline entry allows the violation`() {
        val report = check(
            "import androidx.compose.ui.window.Popup",
            baseline = "# Moving to PopupContainer\n$studioFile:androidx.compose.ui.window.Popup\n",
        )
        assertTrue(report.passed, JewelFirstChecker.format(report))
    }

    @Test
    fun `a stale baseline entry fails`() {
        val report = check(
            "import org.jetbrains.jewel.ui.component.PopupContainer",
            baseline = "$studioFile:androidx.compose.ui.window.Popup\n",
        )
        assertFalse(report.passed)
        assertEquals(1, report.staleBaseline.single().line)
        assertContains(JewelFirstChecker.format(report), "Stale baseline entries")
    }

    @Test
    fun `a malformed baseline line fails`() {
        val report = check(
            "import org.jetbrains.jewel.ui.component.Text",
            baseline = "$studioFile:androidx.compose.foundation.layout.Box\nnot an entry\n",
        )
        assertEquals(2, report.badBaseline.size)
    }
}
