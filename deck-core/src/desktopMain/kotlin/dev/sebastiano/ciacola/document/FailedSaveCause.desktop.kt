package dev.sebastiano.ciacola.document

import java.io.IOException
import java.nio.file.FileSystemException

/**
 * Why [error] stopped a save, for the log: the class of the error and what the operating system said. The message
 * itself is left out, because it can have names and text from the deck.
 */
internal fun technicalCauseOf(error: Throwable): String =
    generateSequence(error) { it.cause }.take(MAX_CAUSES).joinToString(", caused by ") { one ->
        val reason = when (one) {
            is CiacolaDocumentException -> one.reason.name
            is FileSystemException -> one.reason
            else -> one.message?.let { SYSTEM_REASON.find(it)?.value }
        }
        val name = one::class.java.simpleName
        if (reason == null) name else "$name: $reason"
    }

/** A failure of [step] before the deck file changed. */
internal fun failedBeforeExchange(step: String, error: IOException) =
    WriteFailure.BeforeExchange("$step: ${error.message}", technicalCause = technicalCauseOf(error))

private const val MAX_CAUSES = 3

/** The error numbers and the messages of the operating system that a failed save usually has. */
private val SYSTEM_REASON = Regex(
    "errno=\\d+|No space left on device|There is not enough space on the disk|Disc quota exceeded|Disk quota exceeded|" +
        "Permission denied|Operation not permitted|Read-only file system|Input/output error|Too many open files|" +
        "File name too long|No such file or directory|Stale (NFS )?file handle|Device not configured|Resource busy|" +
        "Operation timed out|Connection timed out|Host is down",
    RegexOption.IGNORE_CASE,
)
