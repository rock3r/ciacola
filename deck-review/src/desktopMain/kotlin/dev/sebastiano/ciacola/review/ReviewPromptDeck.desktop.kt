package dev.sebastiano.ciacola.review

import dev.sebastiano.ciacola.document.documentOfWorkingFile
import dev.sebastiano.ciacola.document.isCiacolaDocument
import dev.sebastiano.ciacola.ui.shortcut.StudioActions
import java.nio.file.Files
import java.nio.file.Path

/**
 * A deck that a prompt for an agent is about. The agent may edit [file]. When that is `null`, nothing that the
 * agent writes can reach the deck, and [whyReadOnly] tells the agent and the user why, and what the user can do.
 */
internal class PromptDeck(val id: String, val file: String?, val whyReadOnly: String?)

/** The deck of [comment], or the open deck when [comment] is `null`. */
internal fun ReviewCommentStore.promptDeckOf(comment: SlideReviewComment? = null): PromptDeck {
    val openId = defaultDeckId.trimmedOrNull()
    val openFile = defaultDeckFilePath.trimmedOrNull()
    val commentId = comment?.deckId.trimmedOrNull()
    val commentFile = comment?.deckFilePath.trimmedOrNull()
    val id = commentId ?: openId ?: "<deckId>"
    val isOfOpenDeck = commentId == null || commentId == openId
    // The comments of the open deck belong to its file, also when the deck was moved after a comment was
    // made. The old path in the comment can then be another copy, so it is only the second choice.
    val file = if (isOfOpenDeck) {
        firstExistingDeckFile(openFile, commentFile)
    } else {
        firstExistingDeckFile(commentFile, openFile)
    }
    val viewed = viewedDocument?.takeIf { isOfOpenDeck || file == openFile }
    val missingFile = if (isOfOpenDeck) openFile else commentFile ?: openFile
    return when {
        viewed != null -> PromptDeck(id, null, viewedDocumentRule(id, viewed))
        file != null && isDocumentPath(file) -> PromptDeck(id, null, unopenedDocumentRule(id, file))
        file != null -> PromptDeck(id, file, null)
        missingFile != null -> PromptDeck(id, null, missingFileRule(id, missingFile))
        else -> exampleFileInCheckout(id)?.let { PromptDeck(id, it, null) } ?: PromptDeck(id, null, exampleRule(id))
    }
}

/** The file of the example deck [id] in the repository, or `null` when Studio does not run from a checkout with it. */
private fun ReviewCommentStore.exampleFileInCheckout(id: String): String? {
    if (command.isPackaged) return null
    val path = "deck/src/desktopMain/resources/decks/$id.deck.json"
    return path.takeIf { runCatching { Files.isRegularFile(workspaceRoot.resolve(it)) }.getOrDefault(false) }
}

private fun String?.trimmedOrNull(): String? = this?.trim()?.takeIf(String::isNotEmpty)

private fun isDocumentPath(file: String): Boolean = runCatching { isCiacolaDocument(Path.of(file)) }.getOrDefault(false)

private val newDeckCommand = "File ▸ ${StudioActions.NewDeck.title}"
private val openCommand = "File ▸ ${StudioActions.OpenDeck.title}"

private fun exampleRule(id: String): String =
    "The deck `$id` is read-only. It is an example that comes with Ciacola, and it has no file. " +
        "Do not edit or create a file for it. Describe the change that you would make. " +
        "Also tell me this: Studio cannot copy an example. To change slides, I must first make a deck of my own " +
        "with \"$newDeckCommand\" in Studio."

private fun viewedDocumentRule(id: String, document: Path): String =
    "The deck `$id` is read-only here. Studio only shows the document `$document`, because another Studio has it " +
        "open, or because Studio may not write it. Do not edit a file: your edits would be lost. " +
        "Do not run `pack` on the document. Describe the change that you would make. " +
        "Also tell me this: if another Studio has the document open, I can ask you from there. If not, I must first " +
        "copy the document in the file manager to a folder where I can write. Then I open the copy with " +
        "\"$openCommand\" and ask you from there."

private fun unopenedDocumentRule(id: String, document: String): String =
    "The deck `$id` has no file that you can edit, because Studio could not open the document `$document`. " +
        "Do not edit the document, and do not create a file. Tell me to look in Studio: it says why the document did not open."

private fun missingFileRule(id: String, file: String): String =
    "Studio cannot find the file of the deck `$id`: `$file`. Do not create a file. Describe the change that you " +
        "would make. Also tell me that the file is missing. If I moved it, I can open it from its new place with " +
        "\"$openCommand\" in Studio."

/**
 * What an agent must know when [deckFile] is the unpacked deck of a `.ciacola` document that Studio has
 * open, or null for a deck file of its own.
 */
internal fun documentRule(deckFile: String): String? {
    val document = runCatching { documentOfWorkingFile(Path.of(deckFile)) }.getOrNull() ?: return null
    return "This file belongs to the document `$document`, and Studio writes that document itself: " +
        "do not run `pack` on it while Studio has it open."
}
