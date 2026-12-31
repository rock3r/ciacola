package dev.sebastiano.ciacola.cli

import java.awt.EventQueue
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class RunningAppWindowTest {
    // A short path: macOS limits Unix socket paths to 104 bytes.
    private val root: Path = Files.createTempDirectory(Path.of("/tmp"), "cw")
    private val registry: Path = root.resolve("r")
    private val document: Path = Files.writeString(root.resolve("My talk.ciacola"), "")
    private val servers = mutableListOf<AutoCloseable>()
    private var calls = 0
    private var wasOnUiThread = false

    @AfterTest
    fun tearDown() {
        servers.forEach { it.close() }
        root.toFile().deleteRecursively()
    }

    private fun runningApp(openFile: Path?, bringToFront: () -> Boolean = { true }): AppCommandServer {
        val server = AppCommandServer(
            registry, ProcessHandle.current().pid(), "another build",
            bringToFront = {
                calls++
                wasOnUiThread = EventQueue.isDispatchThread()
                bringToFront()
            },
        ).start()
        servers += server
        server.state = AppCommandAppState(
            deckPath = root.resolve("unpacked/talk.deck.json").toString(),
            openFile = openFile?.let { canonicalDeckPath(it.toString()) },
        )
        return server
    }

    private fun open(file: Path, osName: String = "Linux", timeouts: AppTimeouts = AppTimeouts.DEFAULT): Boolean =
        showInRunningApp(file, registry, osName, isAlive = { true }, timeouts)

    @Test
    fun `opening the open document again brings its window to the front`() {
        runningApp(document)
        assertTrue(open(document))
        assertEquals(1, calls)
        assertTrue(wasOnUiThread)
    }

    @Test
    fun `another path to the same document finds it too`() {
        runningApp(document)
        val link = Files.createSymbolicLink(root.resolve("link.ciacola"), document)
        assertTrue(open(link))
    }

    @Test
    fun `a presentation comes to the front too`() {
        val app = runningApp(document)
        app.state = app.state.copy(presenting = true)
        assertTrue(open(document))
    }

    @Test
    fun `another document opens in this process`() {
        val other = Files.writeString(root.resolve("Other.ciacola"), "")
        assertFalse(open(document), "no Ciacola is open")
        runningApp(other)
        assertFalse(open(document))
        assertEquals(0, calls)
    }

    @Test
    fun `an app that opened another deck since is not used`() {
        val app = runningApp(document)
        val entry = AppCommandRegistry.readAll(registry).single().second
        app.state = AppCommandAppState()
        // The entry of a moment ago.
        AppCommandRegistry.write(registry, entry)
        assertFalse(open(document))
        assertEquals(0, calls)
    }

    @Test
    fun `an app without a window does not keep the document from opening`() {
        runningApp(document) { false }
        assertFalse(open(document))
        runningApp(document) { error("closed") }
        assertFalse(open(document))
    }

    @Test
    fun `an app that does not answer does not keep the document from opening`() {
        AppCommandRegistry.ensurePrivateDirectory(registry)
        val socket = AppCommandRegistry.socketFile(registry, 1L)
        servers += ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(socket))
        AppCommandRegistry.write(registry, AppCommandRegistryEntry(1L, socket.toString(), "", null, canonicalDeckPath(document.toString())))
        assertFalse(open(document, timeouts = AppTimeouts.DEFAULT.copy(connect = 200.milliseconds)))
    }

    @Test
    fun `macOS gives the file to the running app itself`() {
        runningApp(document)
        assertFalse(open(document, osName = "Mac OS X"))
        assertEquals(0, calls)
    }
}
