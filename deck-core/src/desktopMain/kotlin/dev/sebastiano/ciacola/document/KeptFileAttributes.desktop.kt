package dev.sebastiano.ciacola.document

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.nio.file.Files
import java.nio.file.Path

/**
 * Gives the file [to] the extended attributes of [from], the file that it replaces: on macOS these hold the
 * Finder tags, the comment and the custom icon. Other systems have nothing to copy here.
 *
 * It never throws, and an attribute that cannot be copied is left out: the edits must reach the file without it.
 * Call it before [keepPermissions], because a read-only file refuses new attributes.
 */
internal fun keepExtendedAttributes(from: Path, to: Path) {
    runCatching {
        if (Files.exists(from) && Files.exists(to)) MacExtendedAttributes.create()?.copyAll(from, to)
    }
}

/**
 * The macOS calls for extended attributes. Java's own `UserDefinedFileAttributeView` cannot replace them: it sees
 * only names that start with `user.`, and no Finder tag has such a name.
 */
private class MacExtendedAttributes(
    private val list: MethodHandle,
    private val get: MethodHandle,
    private val set: MethodHandle,
    private val preserveForIntent: MethodHandle,
) {
    fun copyAll(from: Path, to: Path) {
        Arena.ofConfined().use { arena ->
            val source = arena.allocateFrom(from.toAbsolutePath().toString())
            val target = arena.allocateFrom(to.toAbsolutePath().toString())
            for (name in names(source)) runCatching { copy(name, source, target) }
        }
    }

    private fun names(source: MemorySegment): List<String> = Arena.ofConfined().use { arena ->
        val none: MemorySegment = MemorySegment.NULL
        val size = list.invokeExact(source, none, 0L, 0) as Long
        if (size !in 1L..MAX_BYTES) return@use emptyList()
        val buffer = arena.allocate(size)
        val read = list.invokeExact(source, buffer, size, 0) as Long
        if (read <= 0L) return@use emptyList()
        // The names follow each other, and each one ends with a zero byte.
        buffer.asSlice(0L, read).toArray(ValueLayout.JAVA_BYTE).decodeToString().split('\u0000').filter(String::isNotEmpty)
    }

    private fun copy(name: String, source: MemorySegment, target: MemorySegment) {
        Arena.ofConfined().use { arena ->
            val cName = arena.allocateFrom(name)
            // macOS leaves out the attributes that describe the old content, such as its text encoding.
            val kept = preserveForIntent.invokeExact(cName, INTENT_SAVE) as Int
            if (kept == 0) return
            val none: MemorySegment = MemorySegment.NULL
            val size = get.invokeExact(source, cName, none, 0L, 0, 0) as Long
            if (size !in 0L..MAX_BYTES) return
            val value = arena.allocate(size.coerceAtLeast(1L))
            val read = get.invokeExact(source, cName, value, size, 0, 0) as Long
            // Another program can change the attribute between the two calls.
            if (read != size) return
            // An attribute that macOS protects is refused, and stays out.
            @Suppress("UNUSED_VARIABLE")
            val result = set.invokeExact(target, cName, value, size, 0, 0) as Int
        }
    }

    companion object {
        /** `XATTR_OPERATION_INTENT_SAVE`: a file is saved by a replacement. */
        private const val INTENT_SAVE = 2

        /** Tags, comments and icons are far smaller. */
        private const val MAX_BYTES = 16L * 1024 * 1024

        /** The calls, or null on any other system. */
        fun create(): MacExtendedAttributes? = calls

        private val calls: MacExtendedAttributes? by lazy {
            val os = System.getProperty("os.name", "").lowercase()
            if ("mac" !in os && "darwin" !in os) return@lazy null
            runCatching {
                val address = ValueLayout.ADDRESS
                val int = ValueLayout.JAVA_INT
                val long = ValueLayout.JAVA_LONG
                MacExtendedAttributes(
                    list = call("listxattr", long, address, address, long, int),
                    get = call("getxattr", long, address, address, address, long, int, int),
                    set = call("setxattr", int, address, address, address, long, int, int),
                    preserveForIntent = call("xattr_preserve_for_intent", int, address, int),
                )
            }.getOrNull()
        }

        private fun call(name: String, result: MemoryLayout, vararg arguments: MemoryLayout): MethodHandle {
            val linker = Linker.nativeLinker()
            return linker.downcallHandle(linker.defaultLookup().find(name).orElseThrow(), FunctionDescriptor.of(result, *arguments))
        }
    }
}
