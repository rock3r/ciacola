package dev.sebastiano.ciacola.studio

import java.io.IOException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.nio.charset.StandardCharsets

/**
 * Asks Windows for a power request. Windows ends it with the process. `powercfg /requests` lists it
 * together with [AWAKE_REASON].
 */
internal object WindowsDisplayAwakeLauncher : DisplayAwakeLauncher {
    private const val INVALID_HANDLE = -1L

    // POWER_REQUEST_TYPE
    private const val DISPLAY_REQUIRED = 0
    private const val SYSTEM_REQUIRED = 1

    // REASON_CONTEXT: a version, flags, and a union of a text pointer and a larger structure.
    private const val REASON_SIZE = 32L
    private const val FLAGS_OFFSET = 4L
    private const val TEXT_OFFSET = 8L
    private const val SIMPLE_STRING = 1

    private class Calls(val create: MethodHandle, val set: MethodHandle, val close: MethodHandle)

    private val calls: Calls by lazy {
        val linker = Linker.nativeLinker()
        val kernel32 = SymbolLookup.libraryLookup("kernel32", Arena.global())
        // A HANDLE is as large as a pointer. Studio only runs on 64-bit systems.
        val handle = ValueLayout.JAVA_LONG
        val int = ValueLayout.JAVA_INT
        fun call(name: String, descriptor: FunctionDescriptor): MethodHandle =
            linker.downcallHandle(kernel32.find(name).orElseThrow(), descriptor)
        Calls(
            create = call("PowerCreateRequest", FunctionDescriptor.of(handle, ValueLayout.ADDRESS)),
            set = call("PowerSetRequest", FunctionDescriptor.of(int, handle, int)),
            close = call("CloseHandle", FunctionDescriptor.of(int, handle)),
        )
    }

    override fun start(): AutoCloseable {
        val calls = calls
        val request = Arena.ofConfined().use { arena ->
            val reason = arena.allocate(REASON_SIZE, Long.SIZE_BYTES.toLong())
            reason.set(ValueLayout.JAVA_INT, FLAGS_OFFSET, SIMPLE_STRING)
            reason.set(ValueLayout.ADDRESS, TEXT_OFFSET, arena.allocateFrom(AWAKE_REASON, StandardCharsets.UTF_16LE))
            calls.create.invokeExact(reason) as Long
        }
        if (request == INVALID_HANDLE) throw IOException("Windows refused to create a power request")
        // The display is what the show needs. Windows accepts both on every computer with a display.
        val display = calls.set.invokeExact(request, DISPLAY_REQUIRED) as Int
        val system = calls.set.invokeExact(request, SYSTEM_REQUIRED) as Int
        val held = AutoCloseable {
            val closed = calls.close.invokeExact(request) as Int
            if (closed == 0) throw IOException("Windows did not end the power request")
        }
        if (display == 0 || system == 0) {
            held.close()
            throw IOException("Windows refused the power request (display $display, system $system)")
        }
        return held
    }
}
