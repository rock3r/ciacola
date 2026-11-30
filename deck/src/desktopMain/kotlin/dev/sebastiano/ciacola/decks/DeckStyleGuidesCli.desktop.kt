package dev.sebastiano.ciacola.decks

import dev.sebastiano.ciacola.core.paths.CiacolaAppPaths
import dev.sebastiano.ciacola.inspector.insights.SpeakerStyleGuide
import dev.sebastiano.ciacola.inspector.insights.StyleGuideException
import dev.sebastiano.ciacola.inspector.insights.StyleGuideLibrary
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.serialization.Serializable

@Serializable
internal data class StyleGuideCliEntry(
    val id: String,
    val name: String,
    /** `preset` or `imported`. */
    val kind: String,
    /** `true` for the guide the visual critique uses. */
    val selected: Boolean,
)

@Serializable
internal data class StyleGuidesCliReport(
    val ok: Boolean = true,
    val selected: String,
    val guides: List<StyleGuideCliEntry>,
    /** ID of the guide this run imported, if any. */
    val imported: String? = null,
    val error: String? = null,
)

/**
 * `:deck:styleGuides`: lists the speaker style guides Hector's visual critique can check against
 * (the same library as Studio's picker), imports a Markdown guide (`--import=<file>`, which also
 * picks it) or picks one (`--select=<id>`).
 */
internal object DeckStyleGuidesCli {

    private val defaultLibraryFactory: () -> StyleGuideLibrary = { StyleGuideLibrary(CiacolaAppPaths.current()) }

    /** Overridable in tests so they never touch the real config directory. */
    internal var libraryFactory: () -> StyleGuideLibrary = defaultLibraryFactory

    fun resetForTests() {
        libraryFactory = defaultLibraryFactory
    }

    fun run(importArg: String?, selectArg: String?, jsonOutput: Boolean): Int {
        val library = libraryFactory()
        if (importArg != null && selectArg != null) {
            return emitError(library, jsonOutput, "Use either --import or --select, not both.")
        }
        val imported = try {
            selectArg?.let(library::select)
            importArg?.let { library.import(Path.of(it)) }
        } catch (err: StyleGuideException) {
            return emitError(library, jsonOutput, err.message ?: "Style guide error.")
        } catch (err: InvalidPathException) {
            return emitError(library, jsonOutput, "Invalid path: ${err.message}")
        } catch (err: IOException) {
            return emitError(library, jsonOutput, "Could not write the style guide library: ${err.message}")
        }
        val report = report(library, imported)
        if (jsonOutput) {
            println(DeckAgentCli.prettyJson.encodeToString(StyleGuidesCliReport.serializer(), report))
        } else {
            imported?.let { println("Imported '${it.name}' as ${it.id} and picked it.") }
            if (selectArg != null) println("Picked ${report.selected}.")
            println("Style guides (* = used by --visual-critique and Studio's visual critique):")
            for (guide in report.guides) {
                val marker = if (guide.selected) "*" else " "
                println("  $marker ${guide.id} — ${guide.name} (${guide.kind})")
            }
        }
        return 0
    }

    private fun report(library: StyleGuideLibrary, imported: SpeakerStyleGuide? = null, error: String? = null): StyleGuidesCliReport {
        val selected = library.selectedId()
        return StyleGuidesCliReport(
            ok = error == null,
            selected = selected,
            guides = library.list().map {
                StyleGuideCliEntry(id = it.id, name = it.name, kind = it.kind.name.lowercase(), selected = it.id == selected)
            },
            imported = imported?.id,
            error = error,
        )
    }

    private fun emitError(library: StyleGuideLibrary, jsonOutput: Boolean, message: String): Int {
        if (jsonOutput) {
            println(DeckAgentCli.prettyJson.encodeToString(StyleGuidesCliReport.serializer(), report(library, error = message)))
        } else {
            System.err.println("Error: $message")
        }
        return 1
    }
}
