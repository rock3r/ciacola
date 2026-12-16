package dev.sebastiano.ciacola.jewelfirst

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/**
 * Finds Studio calls of stock Jewel controls that grey themselves out with `disabledAppearance` and
 * have no `clipDisabledFilter()` in their arguments.
 *
 * Without that clip, a disabled control runs its SkSL filter over the whole window on every frame.
 * See `dev.sebastiano.ciacola.ui.clipDisabledFilter` for the reason. A call counts only when its name
 * is imported from Jewel (`org.jetbrains.jewel.ui.component`), explicitly or with a wildcard.
 * Comments and string contents are ignored.
 */
object DisabledFilterClipCheck {
    /** The Jewel 0.42 controls that apply `disabledAppearance` to themselves when disabled. */
    val controls: List<String> = listOf(
        "IconButton",
        "SelectableIconButton",
        "ToggleableIconButton",
        "IconActionButton",
        "SelectableIconActionButton",
        "ToggleableIconActionButton",
        "ActionButton",
        "DefaultSplitButton",
        "OutlinedSplitButton",
        "Dropdown",
    )

    const val CLIP = "clipDisabledFilter"
    private const val JEWEL_COMPONENTS = "org.jetbrains.jewel.ui.component"

    private val ImportRegex = Regex("""\s*import\s+([\w.]+?)(\.\*)?(?:\s+as\s+(\w+))?\s*;?\s*""")
    private val CallRegex = Regex("""(?<![\w.])(${controls.joinToString("|")})\s*\(""")

    /** One `path:line: Name` entry per call of a Jewel control in [text] that has no clip. */
    fun scan(path: String, text: String): List<String> {
        val lines = JewelFirstChecker.strip(text).code
        val jewelNames = jewelControlNames(lines)
        if (jewelNames.isEmpty()) return emptyList()
        val code = lines.joinToString("\n")
        return CallRegex.findAll(code)
            .filter { it.groupValues[1] in jewelNames }
            .filterNot { code.substring(0, it.range.first).trimEnd().endsWith("fun") }
            .filterNot { CLIP in arguments(code, it.range.last + 1) }
            .map { "$path:${code.substring(0, it.range.first).count { c -> c == '\n' } + 1}: ${it.groupValues[1]}" }
            .toList()
    }

    /** The [controls] that [lines] import from Jewel, and that no explicit import from elsewhere shadows. */
    private fun jewelControlNames(lines: List<String>): Set<String> {
        val explicit = mutableMapOf<String, String>()
        var wildcard = false
        for (line in lines) {
            val match = ImportRegex.matchEntire(line) ?: continue
            val fqName = match.groupValues[1]
            if (match.groupValues[2].isNotEmpty()) {
                if (fqName == JEWEL_COMPONENTS) wildcard = true
            } else {
                explicit[match.groupValues[3].ifEmpty { fqName.substringAfterLast('.') }] = fqName
            }
        }
        return controls.filterTo(mutableSetOf()) { name ->
            val imported = explicit[name]
            imported == "$JEWEL_COMPONENTS.$name" || (imported == null && wildcard)
        }
    }

    /** The text between the `(` that ends at [open] and its matching `)`. */
    private fun arguments(code: String, open: Int): String {
        var depth = 1
        var index = open
        while (index < code.length && depth > 0) {
            when (code[index]) {
                '(' -> depth++
                ')' -> depth--
            }
            index++
        }
        return code.substring(open, index - 1)
    }
}

/**
 * Fails when a Studio call of a Jewel control that can draw disabled has no `clipDisabledFilter()`.
 * It covers the same files as the Jewel-first check and runs with `:deck-core:jewelFirstCheck`.
 */
class DisabledFilterClipCheckTest {
    @Test
    fun `scanner finds Jewel controls without the clip`() {
        val source = """
            import org.jetbrains.jewel.ui.component.IconActionButton
            import org.jetbrains.jewel.ui.component.ActionButton
            import org.jetbrains.jewel.ui.component.Text

            fun A() {
                IconActionButton(key = k, contentDescription = null, onClick = {}, enabled = false)
                IconActionButton(
                    key = k,
                    onClick = {},
                    // A comment that says clipDisabledFilter() does not count.
                    modifier = Modifier.testTag("clipDisabledFilter"),
                )
                ActionButton(onClick = {}, modifier = Modifier.size(24.dp).clipDisabledFilter()) { Text("ok") }
                IconActionButton(
                    key = k,
                    onClick = { call(Modifier.padding(2.dp)) },
                    modifier = Modifier
                        .testTag("x")
                        .clipDisabledFilter(),
                )
                ToggleableIconButton(value = true, onValueChange = {}) {}
            }
        """.trimIndent()
        assertEquals(
            listOf("A.kt:6: IconActionButton", "A.kt:7: IconActionButton"),
            DisabledFilterClipCheck.scan("A.kt", source),
        )
    }

    @Test
    fun `wildcard imports count and other controls with the same name do not`() {
        val wildcard = """
            import org.jetbrains.jewel.ui.component.*
            fun B() { IconButton(onClick = {}) {} }
        """.trimIndent()
        assertEquals(listOf("B.kt:2: IconButton"), DisabledFilterClipCheck.scan("B.kt", wildcard))

        val local = """
            import org.jetbrains.jewel.ui.component.*
            import dev.example.IconButton
            fun C() { IconButton(onClick = {}) {} }
            @Composable fun Dropdown(modifier: Modifier) {}
        """.trimIndent()
        assertEquals(emptyList(), DisabledFilterClipCheck.scan("C.kt", local))
    }

    @Test
    fun `every Studio call of a Jewel control that can draw disabled clips its filter`() {
        val root = repositoryRoot()
        val checker = JewelFirstChecker()
        assertTrue(JewelFirstRules.scanRoots.all { File(root, it).isDirectory }, "Missing Studio module folder under $root")
        val hits = JewelFirstRules.scanRoots.asSequence()
            .map { File(root, it) }
            .flatMap { dir -> dir.walkTopDown().onEnter { it.name != "build" && !it.name.startsWith(".") } }
            .filter { it.isFile && it.extension == "kt" }
            .map { it.relativeTo(root).invariantSeparatorsPath to it }
            .filter { (path, _) -> checker.isInScope(path) }
            .flatMap { (path, file) -> DisabledFilterClipCheck.scan(path, file.readText()) }
            .sorted()
            .toList()
        if (hits.isNotEmpty()) {
            fail(
                "These Jewel controls grey themselves out with an SkSL filter when disabled. Without a clip, " +
                    "Skia runs that filter over the whole window on every frame, which is slow with software " +
                    "rendering. Add `.clipDisabledFilter()` (dev.sebastiano.ciacola.ui) to the call's modifier:\n" +
                    hits.joinToString("\n"),
            )
        }
    }

    private fun repositoryRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            if (File(dir, "settings.gradle.kts").isFile && File(dir, "deck-core").isDirectory) return dir
            dir = dir.parentFile
        }
        fail("Cannot find the repository root above ${System.getProperty("user.dir")}")
    }
}
