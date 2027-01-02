package dev.sebastiano.ciacola.cli

import java.io.ByteArrayOutputStream
import java.io.FileDescriptor
import java.io.PrintStream
import java.nio.charset.Charset
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame
import kotlin.test.assertSame

/** Where the text of a command goes when a shell on Windows runs the packaged app. */
class WindowsShellOutputTest {
    private val originalOut = System.out
    private val originalErr = System.err
    private val console = ByteArrayOutputStream()
    private val dosCharset = Charset.forName("IBM437")

    @AfterTest
    fun restoreStreams() {
        System.setOut(originalOut)
        System.setErr(originalErr)
    }

    private inner class FakeShell(
        override val output: StreamTarget,
        override val errors: StreamTarget,
        override val isPowerShell: Boolean = true,
        private val charset: Charset? = dosCharset,
    ) : WindowsShell {
        override fun joinConsole() = charset
        override fun openConsole(descriptor: FileDescriptor) = console
    }

    @Test
    fun errorsWithoutAPlaceGoToTheConsole() {
        showOutputInWindowsShell(FakeShell(StreamTarget.Pipe, StreamTarget.Nowhere))

        System.err.print("No deck in C:\\café")

        assertEquals("No deck in C:\\café", console.toString(dosCharset))
    }

    @Test
    fun outputWithoutAPipeGoesToTheConsole() {
        showOutputInWindowsShell(FakeShell(StreamTarget.Nowhere, StreamTarget.Nowhere))

        System.out.print("0 errors")

        assertEquals("0 errors", console.toString(dosCharset))
    }

    @Test
    fun errorsGoToTheOutputWhenThereIsNoConsole() {
        val output = ByteArrayOutputStream()
        System.setOut(PrintStream(output, true))

        showOutputInWindowsShell(FakeShell(StreamTarget.Pipe, StreamTarget.Nowhere, charset = null))
        System.err.print("No deck")

        assertEquals("No deck", output.toString())
    }

    @Test
    fun powerShellGetsThePipeInTheCharacterSetOfItsConsole() {
        showOutputInWindowsShell(FakeShell(StreamTarget.Pipe, StreamTarget.Pipe))

        assertEquals(dosCharset, System.out.charset())
        assertEquals(dosCharset, System.err.charset())
        assertNotSame(originalOut, System.out)
    }

    @Test
    fun eachConsoleGetsTheCharacterSetOfWindows() {
        val names = mapOf(
            437 to "IBM437", 850 to "IBM850", 1252 to "windows-1252", 65001 to "UTF-8",
            // Thai, Japanese, Chinese, Korean and Traditional Chinese. IBM has others with the same numbers.
            874 to "x-windows-874", 932 to "windows-31j", 936 to "x-mswin-936", 949 to "x-windows-949",
            950 to "x-windows-950",
        )

        assertEquals(names, names.mapValues { (codePage, _) -> charsetOfCodePage(codePage).name() })
        // Java does not have the character set of the Arabic console.
        assertEquals("UTF-8", charsetOfCodePage(720).name())
    }

    @Test
    fun anotherProgramAndAFileKeepTheirStreams() {
        showOutputInWindowsShell(FakeShell(StreamTarget.Pipe, StreamTarget.Pipe, isPowerShell = false))
        showOutputInWindowsShell(FakeShell(StreamTarget.Other, StreamTarget.Other))

        assertSame(originalOut, System.out)
        assertSame(originalErr, System.err)
        assertEquals(0, console.size())
    }
}
