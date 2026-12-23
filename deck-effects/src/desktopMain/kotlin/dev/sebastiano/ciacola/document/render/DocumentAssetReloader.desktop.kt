package dev.sebastiano.ciacola.document.render

import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.imageSourcesIn
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Reloads the images of [document] whose files changed on disk, appeared or went away.
 *
 * A check compares only file sizes and times, and only for images that [document] uses and that were
 * loaded before. While [mayReload] is false (presenting, exporting) nothing is checked or swapped; a
 * later check takes what changed in the meantime.
 */
class DocumentAssetReloader(
    private val document: () -> DeckDocument,
    private val assetsRootDir: String?,
    private val mayReload: () -> Boolean,
) {
    private var sourcesOf: DeckDocument? = null
    private var sources: Set<String> = emptySet()

    /** Checks every [CHECK_INTERVAL_MS], away from the UI thread, until cancelled. */
    suspend fun run() {
        while (true) {
            delay(CHECK_INTERVAL_MS)
            withContext(Dispatchers.IO) { check() }
        }
    }

    /** A changed file is reloaded by the second check in a row that finds it the same, so not half written. */
    fun check() {
        if (!mayReload()) return
        val current = document()
        if (current !== sourcesOf) {
            sources = imageSourcesIn(Json.encodeToJsonElement(DeckDocument.serializer(), current))
            sourcesOf = current
        }
        for (src in sources) DocumentAssetLoader.reloadIfChanged(current.id, src, assetsRootDir, mayReload)
    }

    private companion object {
        const val CHECK_INTERVAL_MS = 1_000L
    }
}
