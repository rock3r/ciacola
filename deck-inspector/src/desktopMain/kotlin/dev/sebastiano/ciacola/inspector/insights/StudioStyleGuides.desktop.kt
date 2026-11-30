package dev.sebastiano.ciacola.inspector.insights

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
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

    /** Called after **Create style guide…** tried to put [CREATE_PROMPT] on the clipboard. */
    fun noteCreateHandoff(copied: Boolean = true) {
        notice = if (copied) {
            StyleGuideNotice(CREATE_HANDOFF_NOTICE)
        } else {
            StyleGuideNotice(CREATE_HANDOFF_FAILED_NOTICE, isError = true)
        }
    }

    fun clearNotice() {
        notice = null
    }

    companion object {
        /**
         * Prompt for the speaker's coding agent: building a guide means reading their past talks,
         * which is the `ciacola-distill-style` skill's job rather than Studio's.
         */
        const val CREATE_PROMPT: String =
            "Use the ciacola-distill-style skill to distill my personal presentation style guide from my past talks. " +
                "Ask me where the talks are (Keynote, PowerPoint, Google Slides, PDF, slide images or .deck.json files). " +
                "Save the guide as a Markdown file, then import it with " +
                "`./gradlew :deck:styleGuides -Pciacola.import=<file>` so Hector's visual critique uses it."

        const val CREATE_HANDOFF_NOTICE: String =
            "Prompt copied. Paste it into your coding agent and continue there."

        const val CREATE_HANDOFF_FAILED_NOTICE: String =
            "Couldn't copy the prompt. Ask your coding agent to use the ciacola-distill-style skill."
    }
}
