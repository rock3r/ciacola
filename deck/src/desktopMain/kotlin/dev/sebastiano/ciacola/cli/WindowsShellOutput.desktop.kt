package dev.sebastiano.ciacola.cli

import java.io.BufferedOutputStream
import java.io.FileDescriptor
import java.io.FileOutputStream
import java.io.IOException
import java.io.OutputStream
import java.io.PrintStream
import java.lang.foreign.Arena
import java.lang.foreign.FunctionDescriptor
import java.lang.foreign.Linker
import java.lang.foreign.MemorySegment
import java.lang.foreign.SymbolLookup
import java.lang.foreign.ValueLayout
import java.nio.charset.Charset

/** Where one of the two output streams of this process goes. */
internal enum class StreamTarget { Nowhere, Pipe, Other }

/** What [showOutputInWindowsShell] needs from Windows. Tests use their own. */
internal interface WindowsShell {
    val output: StreamTarget
    val errors: StreamTarget

    /** Whether PowerShell started this process. It reads a pipe in the character set of its console. */
    val isPowerShell: Boolean

    /** Joins the console of the program that started this process. Returns its character set, or null without one. */
    fun joinConsole(): Charset?

    /** Writes to the console that [joinConsole] joined, in place of a stream that had nowhere to go. */
    fun openConsole(descriptor: FileDescriptor): OutputStream
}

/** Calls [showOutputInWindowsShell] on Windows. The command still runs when Windows refuses a step. */
internal fun showOutputOnWindows() {
    if (System.getProperty("os.name").orEmpty().startsWith("Windows")) runCatching { showOutputInWindowsShell() }
}

/**
 * Makes the text of a command visible in the shell that started the packaged app on Windows.
 *
 * The program has no console of its own there. PowerShell gives it a pipe for the output in `ciacola lint | Out-Host`,
 * but nothing for the errors, so a command that failed said nothing at all. Text without a place to go is now written
 * to the console of the shell. When there is no console, the errors go to the output.
 *
 * PowerShell also reads the pipe in the character set of its console, which is often not UTF-8. The text for the pipe
 * is written in that character set, so that a path such as `C:\café` stays readable.
 */
internal fun showOutputInWindowsShell(shell: WindowsShell = SystemWindowsShell) {
    // Read both before joining the console: that can give this process new streams.
    val output = shell.output
    val errors = shell.errors
    val charset = shell.joinConsole()
    if (charset == null) {
        if (errors == StreamTarget.Nowhere && output != StreamTarget.Nowhere) System.setErr(System.out)
        return
    }

    fun streamFor(target: StreamTarget, descriptor: FileDescriptor): PrintStream? = when {
        target == StreamTarget.Nowhere -> PrintStream(shell.openConsole(descriptor), true, charset)
        target == StreamTarget.Pipe && shell.isPowerShell ->
            PrintStream(BufferedOutputStream(FileOutputStream(descriptor)), true, charset)
        else -> null
    }
    streamFor(output, FileDescriptor.out)?.let(System::setOut)
    streamFor(errors, FileDescriptor.err)?.let(System::setErr)
}

private const val UTF_8_CODE_PAGE = 65001

/**
 * The character set that Windows calls [codePage]. Java has the ones for Japanese, Chinese, Korean and Thai under the
 * names `ms932` to `ms874`. `cp949` and a few others are different ones from IBM, so the Windows name comes first.
 */
internal fun charsetOfCodePage(codePage: Int): Charset {
    if (codePage == UTF_8_CODE_PAGE) return Charsets.UTF_8
    // Plain English letters are the same in every one of these character sets, so UTF-8 is a fair last choice.
    return listOf("ms$codePage", "cp$codePage")
        .firstNotNullOfOrNull { name -> runCatching { Charset.forName(name) }.getOrNull() } ?: Charsets.UTF_8
}

private object SystemWindowsShell : WindowsShell {
    private const val OUTPUT_HANDLE = -11
    private const val ERROR_HANDLE = -12
    private const val FILE_TYPE_UNKNOWN = 0
    private const val FILE_TYPE_PIPE = 3
    private const val PARENT_PROCESS = -1

    private val int = ValueLayout.JAVA_INT
    private val WRITE_FILE =
        FunctionDescriptor.of(int, ValueLayout.ADDRESS, ValueLayout.ADDRESS, int, ValueLayout.ADDRESS, ValueLayout.ADDRESS)
    private val kernel32 by lazy { SymbolLookup.libraryLookup("kernel32", Arena.global()) }

    private fun call(name: String, descriptor: FunctionDescriptor, vararg arguments: Any): Any? =
        Linker.nativeLinker().downcallHandle(kernel32.find(name).orElseThrow(), descriptor)
            .invokeWithArguments(*arguments)

    private fun standardHandle(handle: Int): MemorySegment =
        call("GetStdHandle", FunctionDescriptor.of(ValueLayout.ADDRESS, int), handle) as MemorySegment

    private fun target(handle: Int): StreamTarget {
        val type = call("GetFileType", FunctionDescriptor.of(int, ValueLayout.ADDRESS), standardHandle(handle))
        return when (type) {
            FILE_TYPE_UNKNOWN -> StreamTarget.Nowhere
            FILE_TYPE_PIPE -> StreamTarget.Pipe
            else -> StreamTarget.Other
        }
    }

    override val output: StreamTarget get() = target(OUTPUT_HANDLE)
    override val errors: StreamTarget get() = target(ERROR_HANDLE)

    override val isPowerShell: Boolean
        get() {
            val parent = ProcessHandle.current().parent().flatMap { it.info().command() }.orElse("")
            return parent.substringAfterLast('\\').lowercase().removeSuffix(".exe") in setOf("powershell", "pwsh")
        }

    override fun joinConsole(): Charset? {
        if (call("AttachConsole", FunctionDescriptor.of(int, int), PARENT_PROCESS) == 0) return null
        return charsetOfCodePage(call("GetConsoleOutputCP", FunctionDescriptor.of(int)) as Int)
    }

    /**
     * Windows gives a stream without a place the console when the process joins it, but Java read its own streams
     * before that. The Java runtime of the app cannot open the console by its name `CONOUT$` either: the text got lost.
     */
    override fun openConsole(descriptor: FileDescriptor): OutputStream {
        val handle = standardHandle(if (descriptor === FileDescriptor.err) ERROR_HANDLE else OUTPUT_HANDLE)
        return BufferedOutputStream(ConsoleStream(handle))
    }

    private class ConsoleStream(private val handle: MemorySegment) : OutputStream() {
        override fun write(byte: Int) = write(byteArrayOf(byte.toByte()), 0, 1)

        override fun write(bytes: ByteArray, offset: Int, length: Int) {
            if (length == 0) return
            Arena.ofConfined().use { arena ->
                val text = arena.allocate(length.toLong())
                MemorySegment.copy(bytes, offset, text, ValueLayout.JAVA_BYTE, 0, length)
                val written = arena.allocate(int)
                var done = 0
                while (done < length) {
                    val rest = text.asSlice(done.toLong())
                    val isWritten = call("WriteFile", WRITE_FILE, handle, rest, length - done, written, MemorySegment.NULL)
                    if (isWritten == 0 || written.get(int, 0) <= 0) throw IOException("Windows did not take the text.")
                    done += written.get(int, 0)
                }
            }
        }
    }
}
