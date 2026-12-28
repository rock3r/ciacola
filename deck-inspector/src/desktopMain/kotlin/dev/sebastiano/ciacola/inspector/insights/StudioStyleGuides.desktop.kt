package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import dev.sebastiano.ciacola.core.cli.CiacolaCommand
import java.nio.file.Path

/** A one-line message under Hector's style guide picker. */
@Immutable
data class StyleGuideNotice(val message: String, val isError: Boolean = false)

/**
 * Studio state for Hector's style guide picker: every preset and imported guide, which one the
 * visual critique uses, and the result of the last import or **Create style guide…** handoff.
 */
@Stable
class StudioStyleGuides(private val library: StyleGuideLibrary) {

    var guides: List<SpeakerStyleGuide> by mutableStateOf(emptyList())
        private set

    var selectedId: String by mutableStateOf(StyleGuideLibrary.DEFAULT_PRESET_ID)
        private set

    var notice: StyleGuideNotice? by mutableStateOf(null)
        private set

    init {
        refresh()
    }

    /** The guide the visual critique uses now. */
    val selected: SpeakerStyleGuide?
        get() = guides.firstOrNull { it.id == selectedId }

    /** Re-reads the library, picking up guides imported from the command line. */
    fun refresh() {
        guides = library.list()
        selectedId = library.selectedId()
    }

    fun select(id: String) {
        notice = runCatching { library.select(id) }
            .fold(onSuccess = { null }, onFailure = { StyleGuideNotice(it.message ?: "Could not pick that style guide.", isError = true) })
        refresh()
    }

    /** Imports the Markdown file at [file] and picks it. */
    fun import(file: Path) {
        notice = try {
            val guide = library.import(file)
            StyleGuideNotice("Imported ${guide.name}.")
        } catch (err: StyleGuideException) {
            StyleGuideNotice(err.message ?: "Could not import that style guide.", isError = true)
        } catch (err: java.io.IOException) {
            StyleGuideNotice("Could not import that style guide: ${err.message ?: "read failed"}.", isError = true)
        }
        refresh()
    }

    /** Called after **Create style guide…** tried to put [createPrompt] on the clipboard. */
    fun noteCreateHandoff(copied: Boolean = true) {
        notice = if (copied) {
            StyleGuideNotice(CREATE_HANDOFF_NOTICE)
        } else {
            StyleGuideNotice(CREATE_HANDOFF_FAILED_NOTICE, isError = true)
        }
    }

    companion object {
        /**
         * Prompt for the speaker's coding agent: building a guide means reading their past talks,
         * which is a job for an agent rather than for Studio. The `ciacola-distill-style` skill is in the
         * repository only, so the prompt of an app package says what the guide must have instead.
         */
        fun createPrompt(command: CiacolaCommand = CiacolaCommand.current()): String = buildString {
            append(if (command.isPackaged) "Distill" else "Use the ciacola-distill-style skill to distill")
            append(" my personal presentation style guide from my past talks. ")
            append("Ask me where the talks are (Keynote, PowerPoint, Google Slides, PDF, slide images or .deck.json files). ")
            if (command.isPackaged) {
                append("Write what the talks have in common under the headings \"Principles\", \"Anti-patterns\" and \"Exceptions\". ")
            }
            append("Save the guide as a Markdown file, then import it with ")
            append("`${command.line("style-guides ${command.placeholderOption("import", "<file.md>")}")}` so Hector's visual critique uses it.")
            command.shellNote?.let { append(" ").append(it) }
        }

        const val CREATE_HANDOFF_NOTICE: String =
            "Prompt copied. Paste it into your coding agent and continue there."

        const val CREATE_HANDOFF_FAILED_NOTICE: String =
            "Couldn't copy the prompt. Try again."
    }
}
