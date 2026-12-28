package dev.sebastiano.ciacola.core.cli

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths.HostOs
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeTrue

class CiacolaCommandTest {
    private fun command(executable: String?, hostOs: HostOs, workingDir: String = "/work") =
        CiacolaCommand.of(executable, workingDir, hostOs)

    @Test
    fun `a macOS package runs the program inside the app`() {
        val command = command("/Applications/Ciacola.app/Contents/MacOS/ciacola", HostOs.MacOs)
        assertTrue(command.isPackaged)
        assertNull(command.shellNote)
        assertEquals(
            "/Applications/Ciacola.app/Contents/MacOS/ciacola lint --deck=/talks/a.deck.json",
            command.line("lint ${command.option("deck", "/talks/a.deck.json")}"),
        )
        assertEquals("--import=\"<file.md>\"", command.placeholderOption("import", "<file.md>"))
    }

    @Test
    fun `a Linux package runs its program and quotes spaces and quote marks`() {
        val command = command("/home/ada/My Apps/ada's/ciacola", HostOs.Linux)
        assertEquals(
            """'/home/ada/My Apps/ada'"'"'s/ciacola' lint --deck='/home/ada/my talk.deck.json'""",
            command.line("lint ${command.option("deck", "/home/ada/my talk.deck.json")}"),
        )
    }

    @Test
    fun `a Windows package uses PowerShell and ends in a pipe, because the program has no console`() {
        val command = command("""C:\Program Files\Ada's\Ciacola.EXE""", HostOs.Windows)
        assertTrue(command.isPackaged)
        assertEquals("The commands are for PowerShell.", command.shellNote)
        assertEquals(
            """& 'C:\Program Files\Ada''s\Ciacola.EXE' lint --deck=C:\talks\a.deck.json | Out-Host""",
            command.line("lint ${command.option("deck", """C:\talks\a.deck.json""")}"),
        )
        assertEquals("""'--deck=C:\my talks\a.deck.json'""", command.option("deck", """C:\my talks\a.deck.json"""))
        assertEquals("\"--import=<file.md>\"", command.placeholderOption("import", "<file.md>"))
    }

    @Test
    fun `a checkout runs the script on every system`() {
        val programs = mapOf(
            HostOs.MacOs to "/Library/Java/jbr-25/Contents/Home/bin/java",
            HostOs.Linux to "/usr/lib/jvm/jbr-25/bin/java",
            HostOs.Windows to """C:\jbr\bin\java.exe""",
        )
        for ((hostOs, java) in programs) {
            val command = command(java, hostOs)
            assertFalse(command.isPackaged, "$hostOs")
            assertNull(command.shellNote, "$hostOs")
            assertEquals("scripts/ciacola-cli lint --deck='my talk'", command.line("lint ${command.option("deck", "my talk")}"))
        }
    }

    @Test
    fun `a folder called ciacola does not make java a package`() {
        assertFalse(command("/src/ciacola/jbr/bin/java", HostOs.Linux).isPackaged)
        assertFalse(command(null, HostOs.Linux).isPackaged)
    }

    @Test
    fun `a relative path is resolved against the folder the program started in`() {
        val workingDir = Path.of("downloads").toAbsolutePath()
        val expected = workingDir.resolve("Ciacola.app/Contents/MacOS/ciacola").toString()
        val command = command("./Ciacola.app/Contents/MacOS/ciacola", HostOs.MacOs, "$workingDir")
        assertEquals(command.quote(expected), command.prefix)
    }

    @Test
    fun `these tests run on java, so the running app is a checkout`() {
        assertEquals("scripts/ciacola-cli", CiacolaCommand.current().prefix)
    }

    /** Runs the quoted text in a real shell, so a mistake in the quoting rules cannot agree with itself. */
    @OptIn(ExperimentalPathApi::class)
    @Test
    fun `a shell reads the program and the option back unchanged`() {
        assumeTrue("Needs /bin/sh", Files.isExecutable(Path.of("/bin/sh")))
        val root = Files.createTempDirectory("ciacola command")
        try {
            val folder = Files.createDirectories(root.resolve("it's \$HOME `x` \"q\""))
            val program = folder.resolve("ciacola")
            Files.writeString(program, "#!/bin/sh\nprintf '%s\\n' \"\$#\" \"\$@\"\n")
            assertTrue(program.toFile().setExecutable(true))
            val deck = "/talks/it's \$(id) & `me`; \"x\".deck.json"
            val command = command("$program", HostOs.Linux)

            val process = ProcessBuilder("/bin/sh", "-c", command.line("lint ${command.option("deck", deck)}"))
                .redirectErrorStream(true)
                .start()
            val output = process.inputStream.bufferedReader().readText()
            assertTrue(process.waitFor(10, TimeUnit.SECONDS))

            assertEquals("2\nlint\n--deck=$deck\n", output)
        } finally {
            root.deleteRecursively()
        }
    }
}
