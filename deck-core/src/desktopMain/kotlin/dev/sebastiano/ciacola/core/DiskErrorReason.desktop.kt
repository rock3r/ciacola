package dev.sebastiano.ciacola.core

import java.io.IOException
import java.nio.file.AccessDeniedException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.FileSystemException
import java.nio.file.NoSuchFileException
import java.nio.file.NotDirectoryException

/**
 * Why [error] stopped work on a file, as a sentence for the author. It names no file: the message of a
 * [FileSystemException] starts with a path, which can be in the folder where Studio unpacks a document.
 */
fun diskErrorReason(error: IOException): String = when {
    isDiskFull(error) -> "The disk is full. Free some space and try again."
    error is AccessDeniedException -> "Ciacola has no permission to use the file or its folder."
    error is NoSuchFileException -> "The file or its folder is not there."
    error is FileAlreadyExistsException || error is NotDirectoryException -> "A file is in the place of a folder."
    error is FileSystemException && error.reason != null -> "The disk reported an error: ${error.reason}."
    else -> "The disk reported an error."
}

/** Whether [error] says that no space is left on the disk. */
internal fun isDiskFull(error: IOException): Boolean {
    val text = generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }.joinToString(" ").lowercase()
    return "no space left" in text || "not enough space" in text || "disk full" in text
}
