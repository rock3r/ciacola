package dev.sebastiano.ciacola.document

import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path

/**
 * The few Windows calls that [WindowsAtomicFileOps] needs. Each one returns 0 when it worked, and else the error
 * number of Windows, see [WindowsError]. Tests use a fake one, so that every error and every crash runs on any system.
 */
internal interface WindowsFileCalls {
    /**
     * `ReplaceFileW`: [replaced] gets the name [backup], and then [replacement] gets the name of [replaced]. These are
     * two steps for the disk. A file that is already at [backup] can be lost.
     */
    fun replaceFile(replaced: Path, replacement: Path, backup: Path): Int

    /** `MoveFileExW` on one disk. It returns when the move is on the disk. */
    fun moveFile(from: Path, to: Path, replaceExisting: Boolean): Int

    /** Whether [file] has the read-only attribute. Windows never replaces such a file. */
    fun isReadOnly(file: Path): Boolean
}

/** The error numbers of Windows that mean something special here. */
internal object WindowsError {
    const val NONE = 0
    const val INVALID_FUNCTION = 1
    const val FILE_NOT_FOUND = 2
    const val PATH_NOT_FOUND = 3
    const val ACCESS_DENIED = 5
    const val NOT_SAME_DEVICE = 17
    const val SHARING_VIOLATION = 32
    const val LOCK_VIOLATION = 33
    const val HANDLE_DISK_FULL = 39
    const val NOT_SUPPORTED = 50
    const val FILE_EXISTS = 80
    const val DISK_FULL = 112
    const val CALL_NOT_IMPLEMENTED = 120
    const val ALREADY_EXISTS = 183
    const val DELETE_PENDING = 303

    /** Both files keep their names. */
    const val UNABLE_TO_REMOVE_REPLACED = 1175

    /** Both files keep their names, when there is a name for the backup. */
    const val UNABLE_TO_MOVE_REPLACEMENT = 1176

    /** The replaced file has the name of the backup already, and nothing has its old name. */
    const val UNABLE_TO_MOVE_REPLACEMENT_2 = 1177
}

/**
 * [path], a full Windows path, in the form that can be longer than 260 characters: `\\?\C:\decks\talk.ciacola`, or
 * `\\?\UNC\server\share\talk.ciacola`. Windows does not change such a path, so it must have no `/` and no `..`.
 */
internal fun extendedWindowsPath(path: String): String {
    val plain = path.replace('/', '\\')
    return when {
        plain.startsWith("\\\\?\\") || plain.startsWith("\\\\.\\") -> plain
        plain.startsWith("\\\\") -> "\\\\?\\UNC\\" + plain.removePrefix("\\\\")
        else -> "\\\\?\\$plain"
    }
}

/** The real calls, in `kernel32.dll`. */
internal class Kernel32FileCalls private constructor(
    private val replaceFileW: MethodHandle,
    private val moveFileExW: MethodHandle,
) : WindowsFileCalls {
    private val stateLayout = Linker.Option.captureStateLayout()
    private val lastErrorOffset = stateLayout.byteOffset(MemoryLayout.PathElement.groupElement(LAST_ERROR))

    override fun replaceFile(replaced: Path, replacement: Path, backup: Path): Int = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val cReplaced = arena.wideString(replaced)
        val cReplacement = arena.wideString(replacement)
        val cBackup = arena.wideString(backup)
        val none: MemorySegment = MemorySegment.NULL
        val worked = replaceFileW.invokeExact(state, cReplaced, cReplacement, cBackup, REPLACE_FLAGS, none, none) as Int
        errorOf(worked, state)
    }

    override fun moveFile(from: Path, to: Path, replaceExisting: Boolean): Int = Arena.ofConfined().use { arena ->
        val state = arena.allocate(stateLayout)
        val cFrom = arena.wideString(from)
        val cTo = arena.wideString(to)
        val flags: Int = if (replaceExisting) MOVE_WRITE_THROUGH or MOVE_REPLACE_EXISTING else MOVE_WRITE_THROUGH
        val worked = moveFileExW.invokeExact(state, cFrom, cTo, flags) as Int
        errorOf(worked, state)
    }

    override fun isReadOnly(file: Path): Boolean =
        runCatching { Files.getAttribute(file, "dos:readonly") == true }.getOrDefault(false)

    private fun Arena.wideString(path: Path): MemorySegment =
        allocateFrom(extendedWindowsPath(path.toAbsolutePath().normalize().toString()), StandardCharsets.UTF_16LE)

    private fun errorOf(worked: Int, state: MemorySegment): Int {
        if (worked != 0) return WindowsError.NONE
        val error = state.get(ValueLayout.JAVA_INT, lastErrorOffset)
        // A failure never counts as success, also when Windows does not say why.
        return if (error == WindowsError.NONE) UNKNOWN_ERROR else error
    }

    companion object {
        private const val LAST_ERROR = "GetLastError"
        private const val UNKNOWN_ERROR = -1

        /**
         * `REPLACEFILE_IGNORE_MERGE_ERRORS` and `REPLACEFILE_IGNORE_ACL_ERRORS`. Windows copies the access rights to
         * the new file. Some network disks refuse that, and the edits must still reach the file.
         */
        private const val REPLACE_FLAGS = 0x2 or 0x4
        private const val MOVE_REPLACE_EXISTING = 0x1
        private const val MOVE_WRITE_THROUGH = 0x8

        /** The calls, or `null` when they cannot be loaded, as on any other system. */
        fun createOrNull(): Kernel32FileCalls? = runCatching {
            val address = ValueLayout.ADDRESS
            val int = ValueLayout.JAVA_INT
            val linker = Linker.nativeLinker()
            val kernel32 = SymbolLookup.libraryLookup("kernel32", Arena.global())
            val lastError = Linker.Option.captureCallState(LAST_ERROR)
            Kernel32FileCalls(
                replaceFileW = linker.downcallHandle(
                    kernel32.find("ReplaceFileW").orElseThrow(),
                    FunctionDescriptor.of(int, address, address, address, int, address, address),
                    lastError,
                ),
                moveFileExW = linker.downcallHandle(
                    kernel32.find("MoveFileExW").orElseThrow(),
                    FunctionDescriptor.of(int, address, address, int),
                    lastError,
                ),
            )
        }.getOrNull()
    }
}

/** What tells a file on Windows apart from any other one, also from a newer one with the same path. */
internal data class WindowsFileId(val volume: Int, val indexHigh: Int, val indexLow: Int)

/** Java gives no `fileKey` on Windows, so this asks `kernel32.dll` for the same thing. */
internal object WindowsFileIds {
    private const val NO_ACCESS = 0
    private const val SHARE_ALL = 0x1 or 0x2 or 0x4
    private const val OPEN_EXISTING = 3
    private const val BACKUP_SEMANTICS = 0x02000000
    private const val INVALID_HANDLE = -1L
    private const val NO_TEMPLATE = 0L

    // BY_HANDLE_FILE_INFORMATION
    private const val INFORMATION_SIZE = 52L
    private const val VOLUME_OFFSET = 28L
    private const val INDEX_HIGH_OFFSET = 44L
    private const val INDEX_LOW_OFFSET = 48L

    private class Calls(val createFileW: MethodHandle, val getFileInformation: MethodHandle, val closeHandle: MethodHandle)

    private val calls: Calls? by lazy {
        if (!System.getProperty("os.name").orEmpty().startsWith("Windows", ignoreCase = true)) return@lazy null
        runCatching {
            val address = ValueLayout.ADDRESS
            val int = ValueLayout.JAVA_INT
            // A HANDLE is as large as a pointer. Studio only runs on 64-bit systems.
            val handle = ValueLayout.JAVA_LONG
            val linker = Linker.nativeLinker()
            val kernel32 = SymbolLookup.libraryLookup("kernel32", Arena.global())
            Calls(
                createFileW = linker.downcallHandle(
                    kernel32.find("CreateFileW").orElseThrow(),
                    FunctionDescriptor.of(handle, address, int, int, address, int, int, handle),
                ),
                getFileInformation = linker.downcallHandle(
                    kernel32.find("GetFileInformationByHandle").orElseThrow(),
                    FunctionDescriptor.of(int, handle, address),
                ),
                closeHandle = linker.downcallHandle(
                    kernel32.find("CloseHandle").orElseThrow(),
                    FunctionDescriptor.of(int, handle),
                ),
            )
        }.getOrNull()
    }

    /** The id of [file], or `null` on another system, or when Windows does not tell. It follows links. */
    fun of(file: Path): WindowsFileId? {
        val calls = calls ?: return null
        return Arena.ofConfined().use { arena ->
            val path = arena.allocateFrom(
                extendedWindowsPath(file.toAbsolutePath().normalize().toString()), StandardCharsets.UTF_16LE,
            )
            val none: MemorySegment = MemorySegment.NULL
            // Without any access it only asks about the file, so it never disturbs another program.
            val handle = calls.createFileW.invokeExact(
                path, NO_ACCESS, SHARE_ALL, none, OPEN_EXISTING, BACKUP_SEMANTICS, NO_TEMPLATE,
            ) as Long
            if (handle == INVALID_HANDLE) return@use null
            val information = arena.allocate(INFORMATION_SIZE, Int.SIZE_BYTES.toLong())
            val worked = calls.getFileInformation.invokeExact(handle, information) as Int
            val closed = calls.closeHandle.invokeExact(handle) as Int
            if (worked == 0 || closed == 0) return@use null
            WindowsFileId(
                volume = information.get(ValueLayout.JAVA_INT, VOLUME_OFFSET),
                indexHigh = information.get(ValueLayout.JAVA_INT, INDEX_HIGH_OFFSET),
                indexLow = information.get(ValueLayout.JAVA_INT, INDEX_LOW_OFFSET),
            )
        }
    }
}
