package dev.sebastiano.ciacola.core.fonts.google

import dev.sebastiano.ciacola.core.fonts.BundledFontCatalog
import dev.sebastiano.ciacola.core.fonts.DeckFontFamilyChoices
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontFamily
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalog
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsCatalogResource
import dev.sebastiano.ciacola.core.fonts.catalog.GoogleFontsQuery
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckDocumentStore
import java.net.NetworkInterface
import java.nio.file.Path

/**
 * A Google Fonts family that is in the deck's assets folder but not yet in its document. A Studio
 * font picker gets one from [GoogleFontsPickerSource.prepare] off the UI thread, then calls
 * [commit] or [discard] on the UI thread.
 */
interface PreparedGoogleFontFamily {
    /** The family name the deck declares after [commit], such as `Bitter`. */
    val family: String

    /**
     * Declares the family in [store] and applies [then] to the result, in one edit named [label],
     * so one undo removes both. Returns `false` when the document did not change. Throws
     * [GoogleFontsException] when the deck refuses the edit; the copied files are removed then.
     */
    fun commit(store: DeckDocumentStore, label: String, then: (DeckDocument) -> DeckDocument): Boolean

    /** Removes the files that [GoogleFontsPickerSource.prepare] copied into the deck. */
    fun discard()
}

/**
 * What a Studio font picker needs to offer Google Fonts families: a search over the offline
 * catalog, and a way to put a family in the open deck. Tests use a fake, so they never reach the
 * network.
 */
interface GoogleFontsPickerSource {
    /**
     * The catalog families that match [text], popular first, at most [limit]. Families that the
     * deck already declares ([declaredFamilies]) or that Ciacola bundles are left out: the picker
     * lists those in its own groups. Reads no network.
     */
    fun search(text: String, declaredFamilies: List<String>, limit: Int): List<GoogleFontFamily>

    /** Whether [family] is already downloaded, so it can be added with no network. Reads a small file: call it off the UI thread. */
    fun isDownloaded(family: GoogleFontFamily): Boolean

    /**
     * Whether this computer has no network connection at all. It looks at the network interfaces
     * and sends nothing. A `false` answer does not promise that the download hosts answer.
     */
    fun isOffline(): Boolean

    /**
     * Gets [family] (downloading it when it is not in the cache) and copies it into the deck.
     * Blocks: call it off the UI thread. Throws [GoogleFontsException] with a message for the
     * author when it fails; nothing is left in the deck folder then.
     */
    fun prepare(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamily

    /**
     * The previews that show each result's name in its own font, or `null` to show plain names.
     * The default is `null`, so a fake source never reaches the network for previews.
     */
    val previews: GoogleFontPreviews?
        get() = null
}

/**
 * The real [GoogleFontsPickerSource] for the deck at [location]: the bundled offline catalog,
 * and [GoogleFontEmbedder] with the font cache in [cacheDir] (the app's cache when `null`).
 * [location] is `null` for a deck that is not a file on disk; [prepare] fails for it.
 */
class DeckGoogleFontsPickerSource(
    private val location: () -> GoogleFontsDeckLocation?,
    catalog: () -> GoogleFontsCatalog = { GoogleFontsCatalogResource.catalog },
    transport: GoogleFontsTransport = HttpGoogleFontsTransport(),
    cacheDir: Path? = null,
) : GoogleFontsPickerSource {
    private val catalog by lazy(catalog)
    private val cache by lazy {
        val source = GoogleFontsSource(transport, GoogleFontEmbedder.revisionOf(this.catalog))
        if (cacheDir == null) GoogleFontsCache(source) else GoogleFontsCache(source, cacheDir)
    }
    private val embedder by lazy { GoogleFontEmbedder(cache) }

    override val previews: GoogleFontPreviews by lazy {
        if (cacheDir == null) GoogleFontPreviews.shared else GoogleFontPreviews(GoogleFontPreviewSubsetSource(transport), cacheDir)
    }

    override fun search(text: String, declaredFamilies: List<String>, limit: Int): List<GoogleFontFamily> =
        searchCatalog(catalog, text, declaredFamilies, limit)

    override fun isDownloaded(family: GoogleFontFamily): Boolean = cache.hasCopy(family)

    override fun isOffline(): Boolean = !hasNetworkInterface()

    override fun prepare(family: GoogleFontFamily, onProgress: (GoogleFontsProgress) -> Unit): PreparedGoogleFontFamily {
        val target = location() ?: throw GoogleFontsException(
            GoogleFontsException.Reason.Rejected,
            "Save the deck as a file before you add Google Fonts: the fonts go in its assets folder.",
        )
        val prepared = embedder.prepare(target, listOf(family), onProgress)
        return object : PreparedGoogleFontFamily {
            override val family: String = family.family

            override fun commit(store: DeckDocumentStore, label: String, then: (DeckDocument) -> DeckDocument): Boolean =
                prepared.commit(store, label = label, then = then).committed

            override fun discard() = prepared.discard()
        }
    }

    companion object {
        /**
         * The search behind [GoogleFontsPickerSource.search]: [catalog] families that match [text],
         * popular first, without the families in [declaredFamilies] and the bundled ones.
         */
        fun searchCatalog(catalog: GoogleFontsCatalog, text: String, declaredFamilies: List<String>, limit: Int): List<GoogleFontFamily> {
            val bundled = BundledFontCatalog.AllBundled.map { it.family }.distinct()
            return catalog.search(GoogleFontsQuery(text = text.takeIf { it.isNotBlank() }))
                .asSequence()
                .filter { !DeckFontFamilyChoices.isDeclared(it.family, declaredFamilies) && !DeckFontFamilyChoices.isDeclared(it.family, bundled) }
                .take(limit.coerceAtLeast(0))
                .toList()
        }

        /**
         * Whether an interface that is up has an address that can reach another computer: not a
         * loopback address and not a link-local one (macOS keeps link-local interfaces such as
         * `awdl0` up with Wi-Fi off). When the interfaces cannot be read, the answer is `true`, so
         * Studio never blocks a download it cannot judge.
         */
        fun hasNetworkInterface(): Boolean = runCatching {
            NetworkInterface.networkInterfaces().anyMatch { nic ->
                nic.isUp && !nic.isLoopback &&
                    nic.inetAddresses().anyMatch { !it.isLoopbackAddress && !it.isLinkLocalAddress && !it.isAnyLocalAddress }
            }
        }.getOrDefault(true)
    }
}
