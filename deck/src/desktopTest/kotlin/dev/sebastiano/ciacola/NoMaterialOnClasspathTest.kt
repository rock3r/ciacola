package dev.sebastiano.ciacola

import kotlin.test.Test
import kotlin.test.fail

/**
 * Studio uses stock Jewel only, and the slide stage takes its defaults from `DeckHostTheme` (#217).
 *
 * `:deck-core:jewelFirstCheck` fails on a Material import in Studio code, but it cannot see a
 * Material library that a new dependency brings in. This test fails when any Compose Material
 * library is on the runtime classpath of the deck application, so a `MaterialTheme` wrapper or a
 * Material shadowed surface cannot come back through a transitive dependency.
 */
class NoMaterialOnClasspathTest {

    @Test
    fun noComposeMaterialLibraryIsOnTheRuntimeClasspath() {
        val loader = javaClass.classLoader
        val found = MATERIAL_MARKER_CLASSES.filter { name ->
            runCatching { Class.forName(name, false, loader) }.isSuccess
        }
        if (found.isNotEmpty()) {
            fail(
                "Compose Material is on the deck runtime classpath: ${found.joinToString()}. " +
                    "Exclude group 'org.jetbrains.compose.material' from the dependency that brings it in, " +
                    "and use Jewel for Studio chrome and DeckHostTheme for the stage.",
            )
        }
    }

    private companion object {
        /** One class from each Compose Material library: material, material-ripple, material-icons and material3. */
        val MATERIAL_MARKER_CLASSES = listOf(
            "androidx.compose.material.MaterialTheme",
            "androidx.compose.material.ripple.RippleKt",
            "androidx.compose.material.icons.Icons",
            "androidx.compose.material3.MaterialTheme",
        )
    }
}
