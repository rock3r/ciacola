package dev.sebastiano.ciacola.effects

import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.theme.DeckThemeProvider
import dev.sebastiano.ciacola.theme.DeckThemes
import java.nio.file.Files
import kotlin.io.path.readText
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

@OptIn(ExperimentalTestApi::class)
class DeckSkslShaderLogTest {

    // The marker stands in for deck content: it must never reach the log.
    private val shaderWithSecret = """
        // secret-shader-marker
        uniform float redLevel;

        half4 main(float2 fragCoord) {
            return half4(clamp(redLevel, 0.0, 1.0), 0.1, 0.1, 1.0);
        }
    """.trimIndent()

    @Test
    fun `an unknown uniform writes one warning with the shader id and no shader source`() {
        val tmpDir = Files.createTempDirectory("ciacola-shader-log-")
        try {
            val appPaths = CiacolaAppPaths.resolve(
                property = mapOf(CiacolaAppPaths.LOG_DIR_PROPERTY to tmpDir.resolve("logs").toString())::get,
                env = { null },
                hostOs = CiacolaAppPaths.HostOs.MacOs,
                userHome = tmpDir.resolve("user-home"),
            )
            val logFile = assertNotNull(CiacolaLogging.install(appPaths, console = false))

            runComposeUiTest {
                setContent {
                    DeckThemeProvider(DeckThemes.stageDark()) {
                        DeckSkslShader(
                            id = "test:log-unknown-uniform",
                            sksl = shaderWithSecret,
                            modifier = Modifier.size(120.dp, 80.dp),
                        ) {
                            float("misspelledLogUniform", 0.5f)
                        }
                    }
                }
                waitForIdle()
            }
            CiacolaLogging.shutdown()
            val log = logFile.readText()

            val lines = log.lines().filter { "misspelledLogUniform" in it }
            assertEquals(1, lines.size, "Expected one warning for the unknown uniform, got:\n$log")
            val line = lines.single()
            assertTrue("WARN" in line && "dev.sebastiano.ciacola.Effects" in line, line)
            assertTrue("shader 'test:log-unknown-uniform'" in line, line)
            assertFalse("secret-shader-marker" in log, "The shader source must not reach the log:\n$log")
            assertFalse("half4 main" in log, "The shader source must not reach the log:\n$log")
        } finally {
            CiacolaLogging.resetToFallback()
            tmpDir.toFile().deleteRecursively()
        }
    }
}
