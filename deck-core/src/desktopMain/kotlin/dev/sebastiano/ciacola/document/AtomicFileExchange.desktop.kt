package dev.sebastiano.ciacola.document

import java.io.IOException
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemoryLayout
import java.lang.foreign.ValueLayout
import java.lang.invoke.MethodHandle
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption

/**
 * Outcome of a file exchange (`renamex_np(..., RENAME_SWAP)` on macOS, `renameat2(..., RENAME_EXCHANGE)` on Linux,
 * and the steps of [WindowsAtomicFileOps] on Windows).
 */
sealed interface AtomicExchangeResult {
    data object Success : AtomicExchangeResult
    data class Unsupported(val reason: String) : AtomicExchangeResult
    data class Failed(val errno: Int, val message: String) : AtomicExchangeResult
}

/**
 * Low-level filesystem primitives required by [DeckFileSync]. Abstracted as an interface so
 * tests can inject exchange-unavailable conditions and I/O failures at exact step boundaries while
 * production code uses [NativeAtomicFileOps].
 */
interface AtomicFileOps {
    fun probeExchangeSupport(syncDir: Path): AtomicExchangeResult

    /** Swaps two files on one disk. What comes out at [pathA] is really the file that was at [pathB] in that moment. */
    fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult

    /**
     * The files that an [exchange] with [pathB] left in [folder], the folder of `pathA`, because it did not end. Each
     * one is a version that was at [pathB]. Always empty where the exchange is one step.
     */
    fun interruptedExchanges(folder: Path, pathB: Path): List<Path> = emptyList()

    /**
     * Finishes or undoes every one of the [interruptedExchanges], so that [pathB] is there again. It never replaces a
     * file. A version that has no place any more gets the name from [keepAs], which is asked again when that name is
     * taken. Call it only while nothing else can save [pathB]. Throws when a file cannot be moved: it stays, and a
     * later call can finish.
     */
    fun finishInterruptedExchanges(folder: Path, pathB: Path, keepAs: (attempt: Int) -> Path) = Unit

    /** Runs [block], and again for a short time while another program has the file open, on a system where that stops it. */
    fun <T> retryWhileBusy(block: () -> T): T = block()
    fun writeFileAndFsync(path: Path, bytes: ByteArray)
    fun fsyncDirectory(dir: Path)
    fun atomicMove(from: Path, to: Path)

    /** Moves [from] to [to] in one step. Throws [FileAlreadyExistsException], and changes nothing, when [to] exists. */
    fun moveToNewFile(from: Path, to: Path)
    fun deleteIfExists(path: Path)
}

/**
 * Writes the entries of [dir] to the disk, on a system called [osName]. Windows has no such step: it refuses
 * to open a folder as a file, with [java.nio.file.AccessDeniedException], so there this does nothing.
 */
internal fun fsyncDirectoryOn(osName: String, dir: Path, openAndForce: (Path) -> Unit = ::openAndForceDirectory) {
    if (osName.startsWith("Windows", ignoreCase = true) || !Files.isDirectory(dir)) return
    openAndForce(dir)
}

private fun openAndForceDirectory(dir: Path) {
    FileChannel.open(dir, StandardOpenOption.READ).use { channel -> channel.force(true) }
}

/** Writes [bytes] to [path] and returns when they are on the disk. */
internal fun writeAndForceFile(path: Path, bytes: ByteArray) {
    FileChannel.open(
        path,
        StandardOpenOption.CREATE,
        StandardOpenOption.TRUNCATE_EXISTING,
        StandardOpenOption.WRITE,
    ).use { channel ->
        val buf = ByteBuffer.wrap(bytes)
        while (buf.hasRemaining()) {
            channel.write(buf)
        }
        channel.force(true)
    }
}

/**
 * JBR 25 Foreign Function & Memory (FFM) implementation of [AtomicFileOps].
 *
 * Uses `Linker.nativeLinker()` directly with zero JNI/JNA dependencies:
 * - macOS: `renamex_np(from, to, RENAME_SWAP = 0x2)`
 * - Linux: `renameat2(AT_FDCWD = -100, oldpath, AT_FDCWD = -100, newpath, RENAME_EXCHANGE = 2)`
 * - [moveToNewFile]: the same calls with `RENAME_EXCL = 0x4` (macOS) or `RENAME_NOREPLACE = 1` (Linux)
 * - Windows: [WindowsAtomicFileOps], with `ReplaceFileW` and `MoveFileExW`
 * - Other platforms: returns [AtomicExchangeResult.Unsupported] so the deck opens read-only and
 *   never overwrites.
 */
object NativeAtomicFileOps : AtomicFileOps {

    private const val MAC_RENAME_SWAP = 0x00000002
    private const val MAC_RENAME_EXCL = 0x00000004
    private const val MAC_ENOTSUP = 45
    private const val MAC_EOPNOTSUPP = 102
    private const val MAC_ENOSYS = 78
    private const val MAC_EXDEV = 18

    private const val LINUX_AT_FDCWD = -100
    private const val LINUX_RENAME_NOREPLACE = 1
    private const val LINUX_RENAME_EXCHANGE = 2
    private const val LINUX_ENOSYS = 38
    private const val LINUX_EINVAL = 22
    private const val LINUX_EOPNOTSUPP = 95
    private const val LINUX_EXDEV = 18
    private const val EEXIST = 17

    private val osNameLower: String = System.getProperty("os.name", "").lowercase()
    private val isMac: Boolean = "mac" in osNameLower || "darwin" in osNameLower
    private val isLinux: Boolean = "linux" in osNameLower

    /** Does the work on Windows, and is `null` on any other system. */
    private val windows: WindowsAtomicFileOps? by lazy {
        if (osNameLower.startsWith("windows")) Kernel32FileCalls.createOrNull()?.let { WindowsAtomicFileOps(it) } else null
    }

    private val errnoCapture = Linker.Option.captureCallState("errno")
    private val errnoLayout = Linker.Option.captureStateLayout()
    private val errnoOffset = errnoLayout.byteOffset(MemoryLayout.PathElement.groupElement("errno"))

    private val renamexNpHandle: MethodHandle? by lazy {
        if (!isMac) return@lazy null
        runCatching {
            val linker = Linker.nativeLinker()
            val symbol = linker.defaultLookup().find("renamex_np").orElse(null) ?: return@runCatching null
            linker.downcallHandle(
                symbol,
                FunctionDescriptor.of(
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS,
                    ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT,
                ),
                errnoCapture,
            )
        }.getOrNull()
    }

    private val renameat2Handle: MethodHandle? by lazy {
        if (!isLinux) return@lazy null
        runCatching {
            val linker = Linker.nativeLinker()
            val symbol = linker.defaultLookup().find("renameat2").orElse(null) ?: return@runCatching null
            linker.downcallHandle(
                symbol,
                FunctionDescriptor.of(
                    ValueLayout.JAVA_INT,
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT,
                    ValueLayout.ADDRESS,
                    ValueLayout.JAVA_INT,
                ),
                errnoCapture,
            )
        }.getOrNull()
    }

    override fun probeExchangeSupport(syncDir: Path): AtomicExchangeResult {
        windows?.let { return it.probeExchangeSupport(syncDir) }
        if (!isMac && !isLinux) {
            return AtomicExchangeResult.Unsupported(
                "Atomic file exchange is not supported on OS '${System.getProperty("os.name")}'",
            )
        }
        if (isMac && renamexNpHandle == null) {
            return AtomicExchangeResult.Unsupported("macOS renamex_np symbol unavailable")
        }
        if (isLinux && renameat2Handle == null) {
            return AtomicExchangeResult.Unsupported("Linux renameat2 symbol unavailable")
        }

        val probeA = syncDir.resolve(".exchange-probe-a-${System.nanoTime()}")
        val probeB = syncDir.resolve(".exchange-probe-b-${System.nanoTime()}")
        return try {
            Files.write(probeA, byteArrayOf(1))
            Files.write(probeB, byteArrayOf(2))
            exchange(probeA, probeB)
        } catch (e: IOException) {
            AtomicExchangeResult.Unsupported("Atomic exchange probe failed: ${e.message}")
        } finally {
            runCatching { Files.deleteIfExists(probeA) }
            runCatching { Files.deleteIfExists(probeB) }
        }
    }

    override fun interruptedExchanges(folder: Path, pathB: Path): List<Path> =
        windows?.interruptedExchanges(folder, pathB).orEmpty()

    override fun finishInterruptedExchanges(folder: Path, pathB: Path, keepAs: (attempt: Int) -> Path) {
        windows?.finishInterruptedExchanges(folder, pathB, keepAs)
    }

    override fun <T> retryWhileBusy(block: () -> T): T {
        val ops = windows ?: return block()
        return ops.retryWhileBusy(block)
    }

    override fun exchange(pathA: Path, pathB: Path): AtomicExchangeResult {
        windows?.let { return it.exchange(pathA, pathB) }
        val absA = pathA.toAbsolutePath().normalize().toString()
        val absB = pathB.toAbsolutePath().normalize().toString()

        if (isMac) {
            val handle = renamexNpHandle
                ?: return AtomicExchangeResult.Unsupported("macOS renamex_np symbol unavailable")
            return try {
                Arena.ofConfined().use { arena ->
                    val callState = arena.allocate(errnoLayout)
                    val cA = arena.allocateFrom(absA)
                    val cB = arena.allocateFrom(absB)
                    val rc = handle.invokeExact(callState, cA, cB, MAC_RENAME_SWAP) as Int
                    if (rc == 0) {
                        AtomicExchangeResult.Success
                    } else {
                        val errno = callState.get(ValueLayout.JAVA_INT, errnoOffset)
                        when (errno) {
                            MAC_ENOTSUP, MAC_EOPNOTSUPP, MAC_ENOSYS, MAC_EXDEV ->
                                AtomicExchangeResult.Unsupported("renamex_np(RENAME_SWAP) unsupported on filesystem (errno=$errno)")
                            else ->
                                AtomicExchangeResult.Failed(errno, "renamex_np(RENAME_SWAP) failed with errno=$errno")
                        }
                    }
                }
            } catch (e: Exception) {
                AtomicExchangeResult.Failed(-1, "renamex_np(RENAME_SWAP) invocation failed: ${e.message}")
            }
        }

        if (isLinux) {
            val handle = renameat2Handle
                ?: return AtomicExchangeResult.Unsupported("Linux renameat2 symbol unavailable")
            return try {
                Arena.ofConfined().use { arena ->
                    val callState = arena.allocate(errnoLayout)
                    val cA = arena.allocateFrom(absA)
                    val cB = arena.allocateFrom(absB)
                    val rc = handle.invokeExact(callState, LINUX_AT_FDCWD, cA, LINUX_AT_FDCWD, cB, LINUX_RENAME_EXCHANGE) as Int
                    if (rc == 0) {
                        AtomicExchangeResult.Success
                    } else {
                        val errno = callState.get(ValueLayout.JAVA_INT, errnoOffset)
                        when (errno) {
                            LINUX_ENOSYS, LINUX_EINVAL, LINUX_EOPNOTSUPP, LINUX_EXDEV ->
                                AtomicExchangeResult.Unsupported("renameat2(RENAME_EXCHANGE) unsupported on filesystem (errno=$errno)")
                            else ->
                                AtomicExchangeResult.Failed(errno, "renameat2(RENAME_EXCHANGE) failed with errno=$errno")
                        }
                    }
                }
            } catch (e: Exception) {
                AtomicExchangeResult.Failed(-1, "renameat2(RENAME_EXCHANGE) invocation failed: ${e.message}")
            }
        }

        return AtomicExchangeResult.Unsupported(
            "Atomic file exchange is not supported on OS '${System.getProperty("os.name")}'",
        )
    }

    override fun writeFileAndFsync(path: Path, bytes: ByteArray) = writeAndForceFile(path, bytes)

    override fun fsyncDirectory(dir: Path) = fsyncDirectoryOn(System.getProperty("os.name", ""), dir)

    override fun atomicMove(from: Path, to: Path) {
        windows?.let { return it.atomicMove(from, to) }
        Files.move(from, to, StandardCopyOption.ATOMIC_MOVE)
    }

    override fun moveToNewFile(from: Path, to: Path) {
        windows?.let { return it.moveToNewFile(from, to) }
        val absFrom = from.toAbsolutePath().normalize().toString()
        val absTo = to.toAbsolutePath().normalize().toString()
        val errno = try {
            Arena.ofConfined().use { arena ->
                val callState = arena.allocate(errnoLayout)
                val cFrom = arena.allocateFrom(absFrom)
                val cTo = arena.allocateFrom(absTo)
                val macHandle = renamexNpHandle
                val linuxHandle = renameat2Handle
                val rc = when {
                    macHandle != null -> macHandle.invokeExact(callState, cFrom, cTo, MAC_RENAME_EXCL) as Int
                    linuxHandle != null ->
                        linuxHandle.invokeExact(callState, LINUX_AT_FDCWD, cFrom, LINUX_AT_FDCWD, cTo, LINUX_RENAME_NOREPLACE) as Int
                    else -> throw IOException("Moving to a new file is not supported on this system")
                }
                if (rc == 0) 0 else callState.get(ValueLayout.JAVA_INT, errnoOffset)
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("Moving to a new file failed: ${e.message}", e)
        }
        if (errno == EEXIST) throw FileAlreadyExistsException(absTo)
        if (errno != 0) throw IOException("Moving to a new file failed with errno=$errno")
    }

    override fun deleteIfExists(path: Path) {
        windows?.let { return it.deleteIfExists(path) }
        Files.deleteIfExists(path)
    }
}
