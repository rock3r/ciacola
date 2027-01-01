package dev.sebastiano.ciacola.studio

import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import java.io.IOException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.nio.file.Path

/**
 * Asks the desktop on the session bus, and the X server. Each Linux desktop listens to other requests, so
 * this sends all of them and keeps the ones that work. Every request belongs to a connection, and ends when
 * that closes: on `close()`, or when the app stops for any reason.
 */
internal class LinuxDisplayAwakeLauncher(
    private val environment: Map<String, String>,
    private val x11: DisplayAwakeLauncher = X11DisplayAwakeLauncher,
) : DisplayAwakeLauncher {
    override fun start(): AutoCloseable {
        val desktop = attempt("the desktop") { askTheDesktop() }
        // Under Wayland only the desktop decides. The X server there is a helper for old apps.
        val server = if (environment["WAYLAND_DISPLAY"].isNullOrEmpty()) attempt("the X server") { x11.start() } else null
        val held = listOfNotNull(desktop, server)
        if (held.isEmpty()) throw IOException("neither the desktop nor the X server accepted the request")
        return AutoCloseable { held.forEach { request -> runCatching { request.close() } } }
    }

    private fun askTheDesktop(): AutoCloseable {
        val socket = sessionBusSocket(environment) ?: throw IOException("no session bus")
        val bus = SessionBus.connect(socket)
        val accepted = runCatching { bus.callAll(desktopRequests) }.getOrElse { failure ->
            bus.close()
            throw failure
        }
        if (accepted.isEmpty()) {
            bus.close()
            throw IOException("no service on the session bus accepted the request")
        }
        CiacolaLoggers.Present.debug("The display stays awake through {}", accepted.joinToString { it.destination })
        return bus
    }

    private fun attempt(whom: String, ask: () -> AutoCloseable?): AutoCloseable? = runCatching(ask)
        .onFailure { CiacolaLoggers.Present.debug("Could not ask {} to keep the display awake: {}", whom, it.toString()) }
        .getOrNull()
}

private const val APP_NAME = "Ciacola"

/** Flags of the GNOME session manager: do not suspend (4), and do not count the session as idle (8). */
private const val GNOME_SUSPEND_AND_IDLE = 4 or 8

private val desktopRequests = listOf(
    // GNOME, Cinnamon and MATE.
    BusCall(
        destination = "org.gnome.SessionManager",
        path = "/org/gnome/SessionManager",
        member = "Inhibit",
        arguments = listOf(APP_NAME, 0, AWAKE_REASON, GNOME_SUSPEND_AND_IDLE),
    ),
    // KDE, and most other desktops and screen savers.
    BusCall(
        destination = "org.freedesktop.ScreenSaver",
        path = "/org/freedesktop/ScreenSaver",
        member = "Inhibit",
        arguments = listOf(APP_NAME, AWAKE_REASON),
    ),
    // Xfce, whose power manager turns the display off.
    BusCall(
        destination = "org.freedesktop.PowerManagement",
        path = "/org/freedesktop/PowerManagement/Inhibit",
        interfaceName = "org.freedesktop.PowerManagement.Inhibit",
        member = "Inhibit",
        arguments = listOf(APP_NAME, AWAKE_REASON),
    ),
)

/**
 * The socket of the session bus, or null when [environment] names none that Java can open. Java cannot open
 * an abstract socket, which has no file. Current systems do not use those.
 */
internal fun sessionBusSocket(environment: Map<String, String>): Path? {
    val address = environment["DBUS_SESSION_BUS_ADDRESS"].orEmpty()
    if (address.isEmpty()) return environment["XDG_RUNTIME_DIR"]?.takeIf { it.isNotEmpty() }?.let { Path.of(it, "bus") }
    return address.split(';')
        .filter { it.startsWith("unix:") }
        .flatMap { it.removePrefix("unix:").split(',') }
        .firstOrNull { it.startsWith("path=") }
        ?.let { Path.of(unescapeBusAddress(it.removePrefix("path="))) }
}

private fun unescapeBusAddress(value: String): String =
    Regex("(%[0-9a-fA-F]{2})+").replace(value) { match ->
        String(match.value.split('%').drop(1).map { it.toInt(16).toByte() }.toByteArray(), Charsets.UTF_8)
    }

/**
 * Stops the screen saver of the X server and its timer that turns the display off. The X server starts
 * both again when the connection closes.
 */
internal object X11DisplayAwakeLauncher : DisplayAwakeLauncher {
    private const val TRUE = 1

    override fun start(): AutoCloseable {
        val linker = Linker.nativeLinker()
        val address = ValueLayout.ADDRESS
        val int = ValueLayout.JAVA_INT
        val x11 = SymbolLookup.libraryLookup("libX11.so.6", Arena.global())
        val screenSaver = SymbolLookup.libraryLookup("libXss.so.1", Arena.global())
        val open = linker.downcallHandle(x11.find("XOpenDisplay").orElseThrow(), FunctionDescriptor.of(address, address))
        val sync = linker.downcallHandle(x11.find("XSync").orElseThrow(), FunctionDescriptor.of(int, address, int))
        val close = linker.downcallHandle(x11.find("XCloseDisplay").orElseThrow(), FunctionDescriptor.of(int, address))
        val hasExtension = linker.downcallHandle(
            screenSaver.find("XScreenSaverQueryExtension").orElseThrow(),
            FunctionDescriptor.of(int, address, address, address),
        )
        val suspend = linker.downcallHandle(
            screenSaver.find("XScreenSaverSuspend").orElseThrow(),
            FunctionDescriptor.ofVoid(address, int),
        )

        // A null name means the display in the `DISPLAY` environment variable.
        val display = open.invoke(MemorySegment.NULL) as MemorySegment
        if (display.address() == 0L) throw IOException("no X server")
        val supported = Arena.ofConfined().use { arena ->
            hasExtension.invoke(display, arena.allocate(int), arena.allocate(int)) as Int
        }
        if (supported == 0) {
            close.invoke(display)
            throw IOException("the X server has no screen saver extension")
        }
        suspend.invoke(display, TRUE)
        sync.invoke(display, 0)
        return AutoCloseable { close.invoke(display) }
    }
}
