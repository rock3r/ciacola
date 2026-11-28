package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals

class AppDataRecoveryRootTest {
    private val appPaths = CiacolaAppPaths(
        configDir = abs("/app/config"),
        cacheDir = abs("/app/cache"),
        logDir = abs("/app/logs"),
        dataDir = abs("/app/data"),
        legacyRecoveryDirs = listOf(abs("/legacy/ciacola/recovery")),
    )

    @Test
    fun `recovery dir system property keeps its name`() {
        assertEquals("ciacola.recovery.dir", RECOVERY_DIR_SYSTEM_PROPERTY)
    }

    @Test
    fun `explicit recovery override wins over app paths`() {
        val root = resolveAppDataRecoveryRoot(
            overrideProperty = " ${HOST_ROOT.resolve("custom/./recovery")} ",
            appPaths = appPaths,
            isDirectory = { true },
        )

        assertEquals(abs("/custom/recovery"), root)
    }

    @Test
    fun `without override the root delegates to the app data recovery dir`() {
        val root = resolveAppDataRecoveryRoot(
            overrideProperty = "  ",
            appPaths = appPaths,
            isDirectory = { false },
        )

        assertEquals(abs("/app/data/recovery"), root)
    }

    @Test
    fun `existing legacy recovery root is kept until the new location exists`() {
        val legacy = abs("/legacy/ciacola/recovery")

        assertEquals(
            legacy,
            resolveAppDataRecoveryRoot(overrideProperty = null, appPaths = appPaths, isDirectory = { it == legacy }),
        )
        assertEquals(
            abs("/app/data/recovery"),
            resolveAppDataRecoveryRoot(overrideProperty = null, appPaths = appPaths, isDirectory = { true }),
        )
    }

    @Test
    fun `home override yields a deterministic recovery root`() {
        val properties = mapOf(
            CiacolaAppPaths.HOME_DIR_PROPERTY to abs("/tmp/ciacola-home").toString(),
            "os.name" to "Windows 11",
        )
        val root = resolveAppDataRecoveryRoot(
            overrideProperty = null,
            appPaths = CiacolaAppPaths.resolve(property = properties::get, env = { null }),
            isDirectory = { false },
        )

        assertEquals(abs("/tmp/ciacola-home/data/recovery"), root)
    }
}

/** Host-absolute fixture path, so expectations hold on Windows drive-letter filesystems too. */
private fun abs(path: String): Path = HOST_ROOT.resolve(path.removePrefix("/")).normalize()

private val HOST_ROOT: Path = Path.of("").toAbsolutePath().root
