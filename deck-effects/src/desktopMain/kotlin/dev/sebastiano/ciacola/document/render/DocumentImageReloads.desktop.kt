package dev.sebastiano.ciacola.document.render

/**
 * What [DocumentAssetReloader] reloaded, for work that keeps results drawn from images. Views of an
 * image follow its file by themselves.
 */
object DocumentImageReloads {
    /** How many reloads there were, of any image. Snapshot state, so a reader runs again after one. */
    val count: Int get() = DocumentAssetLoader.reloadCount.intValue

    /** How often the image [src] was reloaded: part of the key of a result that was drawn with it. */
    fun of(deckId: String, src: String, assetsRootDir: String?): Int =
        DocumentAssetLoader.version(deckId, src, assetsRootDir).intValue
}
