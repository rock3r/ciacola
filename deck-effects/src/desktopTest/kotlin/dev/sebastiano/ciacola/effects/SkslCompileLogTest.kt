package dev.sebastiano.ciacola.effects

import dev.sebastiano.ciacola.core.logging.CiacolaLogging
import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SkslCompileLogTest {

    // The marker stands in for deck content: it must never reach the log.
    private val brokenSksl = """
        // secret-shader-marker
        uniform float level;

        half4 main(float2 fragCoord) {
            return half4(level, 0.0, 0.0, 1.0)
        }
    """.trimIndent()

    private val tmpDir: Path = Files.createTempDirectory("ciacola-sksl-compile-log-")
    private lateinit var logFile: Path

    @BeforeTest
    fun installFileLog() {
        val appPaths = CiacolaAppPaths.resolve(
            property = mapOf(CiacolaAppPaths.LOG_DIR_PROPERTY to tmpDir.resolve("logs").toString())::get,
            env = { null },
            hostOs = CiacolaAppPaths.HostOs.MacOs,
            userHome = tmpDir.resolve("user-home"),
        )
        logFile = checkNotNull(CiacolaLogging.install(appPaths, console = false))
        CompiledDeckSkslCache.clearForTesting()
        SkslCompileLog.resetForTesting()
    }

    @AfterTest
    fun restoreFallbackLog() {
        CompiledDeckSkslCache.clearForTesting()
        SkslCompileLog.resetForTesting()
        CiacolaLogging.resetToFallback()
        tmpDir.toFile().deleteRecursively()
    }

    private fun compileLines(): List<String> {
        CiacolaLogging.shutdown()
        return logFile.readText().lines().filter { "failed to compile" in it }
    }

    @Test
    fun `a broken shader writes one warning with its name and the Skia error`() {
        val result = compileOrGetSkslEffect(brokenSksl, name = "test:broken-shader")

        val error = result.exceptionOrNull()
        assertTrue(result.isFailure, "The broken shader should not compile")
        val lines = compileLines()
        assertEquals(1, lines.size, "Expected one compile warning, got:\n$lines")
        val line = lines.single()
        assertTrue("WARN" in line && "dev.sebastiano.ciacola.Effects" in line, line)
        assertTrue("SkSL shader 'test:broken-shader' failed to compile:" in line, line)
        assertTrue(shaderErrorSummary(error!!) in line, "The line should carry Skia's error: $line")
        val log = logFile.readText()
        assertFalse("secret-shader-marker" in log, "The shader source must not reach the log:\n$log")
        assertFalse("half4 main" in log, "The shader source must not reach the log:\n$log")
    }

    @Test
    fun `the same shader failing again does not log again`() {
        compileOrGetSkslEffect(brokenSksl, name = "test:broken-again")
        compileOrGetSkslEffect(brokenSksl, name = "test:broken-again")
        // Evicting the cached failure forces a real second compile, as an LRU eviction would.
        CompiledDeckSkslCache.clearForTesting()
        val again = compileOrGetSkslEffect(brokenSksl, name = "test:broken-again")

        assertTrue(again.isFailure)
        val lines = compileLines()
        assertEquals(1, lines.size, "A repeated failure must log only once, got:\n$lines")
    }

    @Test
    fun `two shader ids with the same broken source each log once`() {
        compileOrGetSkslEffect(brokenSksl, name = "test:first-id")
        compileOrGetSkslEffect(brokenSksl, name = "test:second-id")
        compileOrGetSkslEffect(brokenSksl, name = "test:first-id")
        compileOrGetSkslEffect(brokenSksl, name = "test:second-id")

        val lines = compileLines()
        assertEquals(2, lines.size, "Expected one warning per shader id, got:\n$lines")
        assertEquals(1, lines.count { "SkSL shader 'test:first-id'" in it }, lines.toString())
        assertEquals(1, lines.count { "SkSL shader 'test:second-id'" in it }, lines.toString())
    }

    @Test
    fun `validating first does not hide the later named warning`() {
        validateSkslShader(brokenSksl)
        compileOrGetSkslEffect(brokenSksl, name = "test:after-validate")
        compileOrGetSkslEffect(brokenSksl, name = "test:after-validate")

        val lines = compileLines()
        val tag = SkslCompileLog.sourceTag(brokenSksl)
        assertEquals(2, lines.size, "Expected the hash warning and the named warning, got:\n$lines")
        assertEquals(1, lines.count { "SkSL shader '$tag'" in it }, lines.toString())
        assertEquals(1, lines.count { "SkSL shader 'test:after-validate'" in it }, lines.toString())
    }

    @Test
    fun `a shader without a name is logged by a hash of its source`() {
        compileOrGetSkslEffect(brokenSksl)

        val line = compileLines().single()
        val tag = SkslCompileLog.sourceTag(brokenSksl)
        assertTrue(Regex("sksl#[0-9a-f]{12}").matches(tag), tag)
        assertTrue("SkSL shader '$tag' failed to compile:" in line, line)
    }

    @Test
    fun `a valid shader writes nothing`() {
        val ok = compileOrGetSkslEffect(
            "half4 main(float2 p) { return half4(0.0, 0.0, 0.0, 1.0); }",
            name = "test:valid",
        )

        assertTrue(ok.isSuccess)
        assertTrue(compileLines().isEmpty())
    }
}
