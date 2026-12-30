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

    /**
     * Names the file that the image [src] still draws from when that file has changed and the new one is
     * not loaded yet. `null` when the image draws its current file, or was not loaded before.
     */
    fun oldImage(deckId: String, src: String, assetsRootDir: String?): String? =
        DocumentAssetLoader.oldImage(deckId, src, assetsRootDir)
}
