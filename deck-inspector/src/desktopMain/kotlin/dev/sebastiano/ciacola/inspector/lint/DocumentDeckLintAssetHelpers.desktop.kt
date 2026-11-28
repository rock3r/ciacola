package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.geometry.Rect
import dev.sebastiano.ciacola.document.Fill
import dev.sebastiano.ciacola.document.SlideSpec
import java.nio.file.Files
import java.nio.file.Path

internal object DocumentDeckLintAssets {

    fun findMissingBackdropAssetReason(
        entry: LaidOutNode,
        allNodes: List<LaidOutNode>,
        slide: SlideSpec,
        deckId: String,
        deckDir: Path?,
        assetsDir: Path?,
    ): String? {
        fun assetMissing(src: String): Boolean =
            resolveAssetPathOnDisk(deckId, src, deckDir, assetsDir) == null &&
                !hasClasspathAsset(deckId, src)

        val ownSurfaceImg = entry.node.text?.surface?.fill as? Fill.Image
        if (ownSurfaceImg != null && assetMissing(ownSurfaceImg.image.src)) {
            return "Missing surface image asset '${ownSurfaceImg.image.src}'"
        }
        if (entry.surfaceOpaqueFill != null) return null

        val slideBgImg = slide.background as? Fill.Image
        if (slideBgImg != null && assetMissing(slideBgImg.image.src)) {
            return "Missing slide background image asset '${slideBgImg.image.src}'"
        }

        for (other in allNodes) {
            if (other.paintOrder >= entry.paintOrder) break
            val imgSrc = other.node.image?.src
                ?: (other.node.shape?.fill as? Fill.Image)?.image?.src
                ?: (other.node.stack?.surface?.fill as? Fill.Image)?.image?.src
                ?: (other.node.row?.surface?.fill as? Fill.Image)?.image?.src
                ?: (other.node.column?.surface?.fill as? Fill.Image)?.image?.src
            if (imgSrc != null && rectsIntersectStrictly(other.bounds, entry.bounds) && assetMissing(imgSrc)) {
                return "Missing overlapping image asset '$imgSrc' on '${other.node.id}'"
            }
        }
        return null
    }

    fun buildAssetExistsFn(
        deckId: String,
        deckDir: Path?,
        assetsDir: Path?,
    ): ((String) -> Boolean)? {
        if (deckDir == null && assetsDir == null) return null
        return { rel ->
            resolveAssetPathOnDisk(deckId, rel, deckDir, assetsDir) != null ||
                hasClasspathAsset(deckId, rel)
        }
    }

    fun resolveAssetPathOnDisk(
        deckId: String,
        src: String,
        deckDir: Path?,
        assetsDir: Path?,
    ): Path? {
        val clean = src.trim().removePrefix("/")
        if (clean.isEmpty()) return null
        val candidates = buildList {
            if (assetsDir != null) {
                add(assetsDir.resolve(clean).normalize())
            }
            if (deckDir != null) {
                add(deckDir.resolve("$deckId.assets").resolve(clean).normalize())
                add(deckDir.resolve(clean).normalize())
            }
        }
        return candidates.firstOrNull { Files.isRegularFile(it) }
    }

    fun hasClasspathAsset(deckId: String, src: String): Boolean {
        val clean = src.trim().removePrefix("/")
        if (clean.isEmpty()) return false
        val cpCandidates = listOf(
            "decks/$deckId.assets/$clean",
            "$deckId.assets/$clean",
            clean,
        )
        val loaders = listOfNotNull(
            Thread.currentThread().contextClassLoader,
            DocumentDeckLintEngine::class.java.classLoader,
        ).distinct()
        for (cp in cpCandidates) {
            for (loader in loaders) {
                if (loader.getResource(cp) != null) return true
            }
        }
        return false
    }

    fun rectsIntersectStrictly(a: Rect, b: Rect): Boolean =
        a.left < b.right - 0.5f &&
            a.right > b.left + 0.5f &&
            a.top < b.bottom - 0.5f &&
            a.bottom > b.top + 0.5f
}
