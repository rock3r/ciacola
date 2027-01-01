package dev.sebastiano.ciacola.studio

import java.io.IOException
import java.net.StandardProtocolFamily
import java.net.UnixDomainSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.Channels
import java.nio.channels.ServerSocketChannel
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Assume.assumeFalse

/** The requests to a Linux desktop. They talk to a bus in this test, never to the real one. */
class LinuxDisplayAwakeTest {
    // A socket path can have about 100 characters. The temporary folder of a Gradle test is longer.
    private val folder: Path by lazy { Files.createTempDirectory(Path.of("/tmp"), "ciacola-bus") }
    private val buses = mutableListOf<FakeBus>()

    @AfterTest
    fun closeTheBuses() {
        if (buses.isEmpty()) return
        buses.forEach { it.close() }
        Files.deleteIfExists(folder.resolve("bus"))
        Files.delete(folder)
    }

    private fun bus(answer: (destination: String) -> Int?): FakeBus {
        assumeFalse(System.getProperty("os.name").startsWith("Windows"))
        return FakeBus(folder.resolve("bus"), answer).also { buses += it }
    }

    private val FakeBus.environment get() = mapOf("DBUS_SESSION_BUS_ADDRESS" to "unix:path=$socket,guid=0")

    private val noX11 = DisplayAwakeLauncher { throw IOException("no X server") }

    @Test
    fun itAsksEveryDesktopAndHoldsTheConnection() {
        val bus = bus { RETURN }
        val request = LinuxDisplayAwakeLauncher(bus.environment, noX11).start()
        assertEquals(
            listOf(
                "org.freedesktop.DBus", "org.gnome.SessionManager", "org.freedesktop.ScreenSaver",
                "org.freedesktop.PowerManagement",
            ),
            bus.calls.toList(),
        )
        assertFalse(bus.closed.isDone, "the desktop forgets the request when the connection closes")
        request.close()
        bus.closed.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun oneDesktopThatAcceptsIsEnough() {
        val bus = bus { if (it == "org.freedesktop.ScreenSaver" || it == "org.freedesktop.DBus") RETURN else ERROR }
        LinuxDisplayAwakeLauncher(bus.environment, noX11).start().use { assertFalse(bus.closed.isDone) }
        bus.closed.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun itFailsWhenNothingAccepts() {
        val bus = bus { if (it == "org.freedesktop.DBus") RETURN else ERROR }
        assertFailsWith<IOException> { LinuxDisplayAwakeLauncher(bus.environment, noX11).start() }
        bus.closed.get(5, TimeUnit.SECONDS)
        assertFailsWith<IOException> { LinuxDisplayAwakeLauncher(emptyMap(), noX11).start() }
    }

    @Test
    fun aBusThatDoesNotAnswerCannotHoldTheThread() {
        val bus = bus { null }
        val failure = assertFailsWith<IOException> { SessionBus.connect(bus.socket, timeoutMillis = 200) }
        assertTrue("in time" in failure.message.orEmpty(), failure.message)
        bus.closed.get(5, TimeUnit.SECONDS)
    }

    @Test
    fun theXServerIsAskedTooButNotUnderWayland() {
        val started = AtomicInteger()
        val stopped = AtomicInteger()
        val x11 = DisplayAwakeLauncher {
            started.incrementAndGet()
            AutoCloseable { stopped.incrementAndGet() }
        }
        LinuxDisplayAwakeLauncher(emptyMap(), x11).start().close()
        assertEquals(1 to 1, started.get() to stopped.get())
        assertFailsWith<IOException> { LinuxDisplayAwakeLauncher(mapOf("WAYLAND_DISPLAY" to "wayland-0"), x11).start() }
        assertEquals(1, started.get())
    }

    @Test
    fun itFindsTheSocketOfTheSessionBus() {
        fun socket(address: String) = sessionBusSocket(mapOf("DBUS_SESSION_BUS_ADDRESS" to address, "XDG_RUNTIME_DIR" to "/run/user/1"))
        assertEquals(Path.of("/run/user/1/bus"), socket(""))
        assertEquals(Path.of("/tmp/a"), socket("unix:path=/tmp/a,guid=12"))
        assertEquals(Path.of("/tmp/a b\u00e9"), socket("unix:guid=12,path=/tmp/a%20b%c3%a9"))
        assertEquals(Path.of("/tmp/b"), socket("tcp:host=localhost,port=1;unix:abstract=/tmp/a;unix:path=/tmp/b"))
        assertNull(socket("unix:abstract=/tmp/a"))
        assertNull(sessionBusSocket(emptyMap()))
    }

    private companion object {
        const val RETURN = 2
        const val ERROR = 3
    }
}

/** A message bus for one client. [answer] gives the type of the answer to a call, or null for no answer. */
private class FakeBus(val socket: Path, private val answer: (destination: String) -> Int?) : AutoCloseable {
    private val server = ServerSocketChannel.open(StandardProtocolFamily.UNIX).bind(UnixDomainSocketAddress.of(socket))
    val calls = CopyOnWriteArrayList<String>()

    /** Done when the client has closed its connection. */
    val closed = CompletableFuture<Unit>()

    private val worker = thread(isDaemon = true, name = "fake bus") {
        runCatching { serve() }.onFailure { closed.completeExceptionally(it) }
    }

    override fun close() {
        server.close()
        worker.join(5_000)
    }

    private fun serve() = server.accept().use { client ->
        val input = Channels.newInputStream(client)
        fun line(): String = buildString { while (!endsWith("\r\n")) append(input.read().also { check(it >= 0) }.toChar()) }.trimEnd()
        val uid = Files.getAttribute(socket, "unix:uid").toString().toByteArray().joinToString("") { "%02x".format(it) }
        assertEquals("\u0000AUTH EXTERNAL $uid", line())
        client.write(ByteBuffer.wrap("OK 1234\r\n".toByteArray()))
        assertEquals("BEGIN", line())
        // A real bus also sends signals, which answer no call.
        client.write(message(type = 4, replyTo = null))
        while (true) {
            val first = input.readNBytes(16)
            if (first.isEmpty()) break
            val header = ByteBuffer.wrap(first).order(ByteOrder.LITTLE_ENDIAN)
            val fieldsSize = header.getInt(12)
            val fields = String(input.readNBytes((fieldsSize + 7) / 8 * 8), Charsets.ISO_8859_1)
            input.readNBytes(header.getInt(4))
            val destination = fields.substringAfter("\u0006\u0001s\u0000").drop(4).substringBefore('\u0000')
            calls += destination
            answer(destination)?.let { client.write(message(it, replyTo = header.getInt(8))) }
        }
        closed.complete(Unit)
    }

    /** A message as a real bus sends it: the sender, the type of the body, the answered call, and one number. */
    private fun message(type: Int, replyTo: Int?): ByteBuffer {
        val buffer = ByteBuffer.allocate(64).order(ByteOrder.LITTLE_ENDIAN)
        buffer.put('l'.code.toByte()).put(type.toByte()).put(1).put(1).putInt(4).putInt(7).putInt(0)
        buffer.put(7).put(1).put('s'.code.toByte()).put(0).putInt(4).put(":1.2".toByteArray()).put(0)
        buffer.position(32)
        buffer.put(8).put(1).put('g'.code.toByte()).put(0).put(1).put('u'.code.toByte()).put(0)
        if (replyTo != null) {
            buffer.position(40)
            buffer.put(5).put(1).put('u'.code.toByte()).put(0).putInt(replyTo)
        }
        buffer.putInt(12, buffer.position() - 16)
        buffer.position((buffer.position() + 7) / 8 * 8)
        buffer.putInt(99)
        return buffer.flip()
    }
}
