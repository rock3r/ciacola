package dev.sebastiano.ciacola.document.render

import androidx.compose.runtime.IntState

/**
 * The image that a draw or layout scope shows, loaded again only when its `src` changes or its file
 * was reloaded. [resolve] reads the image's version, so a reload draws the calling scope again.
 */
internal class DocumentImageHolder<T : Any>(
    private val deckId: String,
    private val assetsRootDir: String?,
    private val load: (deckId: String, src: String, assetsRootDir: String?) -> T?,
) {
    private var src: String? = null
    private var version: IntState? = null
    private var loadedVersion = 0
    private var image: T? = null

    fun resolve(targetSrc: String): T? {
        if (targetSrc != src) {
            src = targetSrc
            version = documentImageVersion(deckId, targetSrc, assetsRootDir)
        } else if (version?.intValue == loadedVersion) {
            return image
        }
        loadedVersion = version?.intValue ?: 0
        image = load(deckId, targetSrc, assetsRootDir)
        return image
    }
}
