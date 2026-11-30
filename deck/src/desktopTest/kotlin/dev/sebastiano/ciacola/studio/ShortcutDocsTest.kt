package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutReference
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The user guide's shortcut table is generated from [StudioShortcutReference]. To regenerate it after
 * changing a binding or the reference list, run:
 *
 * ```
 * ./gradlew :deck:desktopTest --tests '*ShortcutDocsTest*' -Dciacola.updateShortcutDocs=true
 * ```
 */
class ShortcutDocsTest {
    @Test
    fun userGuideShortcutTableMatchesTheRegistry() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").isFile }
        val guide = File(root, "docs/USER-GUIDE.md")
        val text = guide.readText()
        val begin = text.indexOf(BEGIN)
        val end = text.indexOf(END)
        assertTrue(begin >= 0 && end > begin, "docs/USER-GUIDE.md must contain $BEGIN … $END")
        val expected = "\n" + StudioShortcutReference.markdownTable()
        val actual = text.substring(begin + BEGIN.length, end)
        if (System.getProperty("ciacola.updateShortcutDocs") == "true") {
            guide.writeText(text.substring(0, begin + BEGIN.length) + expected + text.substring(end))
            return
        }
        assertEquals(
            expected,
            actual,
            "docs/USER-GUIDE.md shortcut table is out of date. Regenerate it with:\n" +
                "./gradlew :deck:desktopTest --tests '*ShortcutDocsTest*' -Dciacola.updateShortcutDocs=true",
        )
    }

    private companion object {
        const val BEGIN = "<!-- shortcuts:begin (generated from StudioShortcutReference; see ShortcutDocsTest) -->"
        const val END = "<!-- shortcuts:end -->"
    }
}
