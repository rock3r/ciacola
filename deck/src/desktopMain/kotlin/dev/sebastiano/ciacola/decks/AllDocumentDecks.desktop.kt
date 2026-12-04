package dev.sebastiano.ciacola.decks

import androidx.compose.runtime.Immutable
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.replications.jewel.JewelSpecimenDescriptor
import dev.sebastiano.ciacola.replications.jewel.buildAllJewelAndNjptSpecimens
import java.util.concurrent.atomic.AtomicLong

/**
 * Pairing of a tracked `<deckId>.deck.json` classpath resource with its [DeckSpecimenRegistry].
 */
@Immutable
data class DocumentDeckRegistration(
    val id: String,
    val title: String,
    val resourcePath: String,
    val specimens: DeckSpecimenRegistry,
) {
    /** Classpath directory holding image/SVG assets referenced by this deck. */
    val assetsResourceDir: String get() = "decks/$id.assets"
}

internal data class DocumentDeckSpecimenBuilders(
    val foundation: () -> DeckSpecimenRegistry = ::buildFoundationSpecimens,
    val shadersQuickie2025: () -> DeckSpecimenRegistry = ::buildShadersQuickieSpecimens,
    val jewelTalk2024: () -> DeckSpecimenRegistry = ::buildJewelTalkSpecimens,
    val notJustPlainText2024: () -> DeckSpecimenRegistry = ::buildNotJustPlainTextSpecimens,
    val smoothEntrance: () -> DeckSpecimenRegistry = ::buildSmoothEntranceSpecimens,
    val typography: () -> DeckSpecimenRegistry = ::buildTypographySpecimens,
    val jewelAndNjpt: () -> List<JewelSpecimenDescriptor> = ::buildAllJewelAndNjptSpecimens,
)

/**
 * Complete catalog of all five document-driven decks shipped in Ciacola, ready for `DeckCatalog`
 * and `Main.kt` integration.
 *
 * Specimen registries are cached per generation so calls between hot reloads remain O(1) and
 * reference-stable (`===`) for Compose `remember(..., specimens)` keys. Calling [refreshSpecimens]
 * rebuilds every registry from current builder functions (picked up across Compose Hot Reload).
 */
object AllDocumentDecks {
    private data class Snapshot(
        val epoch: Long,
        val foundation: DocumentDeckRegistration,
        val shadersQuickie2025: DocumentDeckRegistration,
        val jewelTalk2024: DocumentDeckRegistration,
        val notJustPlainText2024: DocumentDeckRegistration,
        val smoothEntrance: DocumentDeckRegistration,
        val typographySpecimens: DeckSpecimenRegistry,
        val allJewelAndNjptSpecimens: List<JewelSpecimenDescriptor>,
        val entries: List<DocumentDeckRegistration>,
        val byId: Map<String, DocumentDeckRegistration>,
        val allSpecimens: DeckSpecimenRegistry,
    )

    private val lock = Any()
    private val epochCounter = AtomicLong(0L)

    @Volatile
    private var builders = DocumentDeckSpecimenBuilders()

    @Volatile
    private var cachedSnapshot: Snapshot = buildSnapshot(epoch = 0L, currentBuilders = builders)

    private fun buildSnapshot(epoch: Long, currentBuilders: DocumentDeckSpecimenBuilders): Snapshot {
        val foundationReg = currentBuilders.foundation()
        val shadersReg = currentBuilders.shadersQuickie2025()
        val jewelReg = currentBuilders.jewelTalk2024()
        val njptReg = currentBuilders.notJustPlainText2024()
        val smoothReg = currentBuilders.smoothEntrance()
        val typographyReg = currentBuilders.typography()
        val jewelAndNjptList = currentBuilders.jewelAndNjpt()

        val foundation = DocumentDeckRegistration(
            id = "foundation",
            title = "Ciacola Foundation",
            resourcePath = "decks/foundation.deck.json",
            specimens = foundationReg,
        )
        val shadersQuickie2025 = DocumentDeckRegistration(
            id = "shaders-quickie-2025",
            title = "Shaders Quickie 2025",
            resourcePath = "decks/shaders-quickie-2025.deck.json",
            specimens = shadersReg,
        )
        val jewelTalk2024 = DocumentDeckRegistration(
            id = "jewel-talk-2024",
            title = "Jewel Talk 2024",
            resourcePath = "decks/jewel-talk-2024.deck.json",
            specimens = jewelReg,
        )
        val notJustPlainText2024 = DocumentDeckRegistration(
            id = "not-just-plain-text-2024",
            title = "Not Just Plain Text 2024",
            resourcePath = "decks/not-just-plain-text-2024.deck.json",
            specimens = njptReg,
        )
        val smoothEntrance = DocumentDeckRegistration(
            id = "smooth-entrance",
            title = "Smooth Entrance: A New Text Rabbit Hole",
            resourcePath = "decks/smooth-entrance.deck.json",
            specimens = smoothReg,
        )
        val entries = listOf(foundation, shadersQuickie2025, jewelTalk2024, notJustPlainText2024, smoothEntrance)
        val allSpecimens = foundationReg + shadersReg + jewelReg + njptReg + smoothReg + typographyReg
        return Snapshot(
            epoch = epoch,
            foundation = foundation,
            shadersQuickie2025 = shadersQuickie2025,
            jewelTalk2024 = jewelTalk2024,
            notJustPlainText2024 = notJustPlainText2024,
            smoothEntrance = smoothEntrance,
            typographySpecimens = typographyReg,
            allJewelAndNjptSpecimens = jewelAndNjptList,
            entries = entries,
            byId = entries.associateBy { it.id },
            allSpecimens = allSpecimens,
        )
    }

    /** Current specimen refresh generation (monotonically increases on [refreshSpecimens]). */
    val specimensEpoch: Long
        get() = cachedSnapshot.epoch

    val foundation: DocumentDeckRegistration
        get() = cachedSnapshot.foundation

    val shadersQuickie2025: DocumentDeckRegistration
        get() = cachedSnapshot.shadersQuickie2025

    val jewelTalk2024: DocumentDeckRegistration
        get() = cachedSnapshot.jewelTalk2024

    val notJustPlainText2024: DocumentDeckRegistration
        get() = cachedSnapshot.notJustPlainText2024

    val smoothEntrance: DocumentDeckRegistration
        get() = cachedSnapshot.smoothEntrance

    val entries: List<DocumentDeckRegistration>
        get() = cachedSnapshot.entries

    val default: DocumentDeckRegistration
        get() = cachedSnapshot.foundation

    fun byId(id: String): DocumentDeckRegistration? = cachedSnapshot.byId[id]

    /** Combined registry of every specimen across all five decks, plus the typography specimens. */
    val allSpecimens: DeckSpecimenRegistry
        get() = cachedSnapshot.allSpecimens

    internal val typographySpecimensRegistry: DeckSpecimenRegistry
        get() = cachedSnapshot.typographySpecimens

    internal val allJewelAndNjptSpecimens: List<JewelSpecimenDescriptor>
        get() = cachedSnapshot.allJewelAndNjptSpecimens

    /** Returns the curated specimen registry for a built-in deck, or [allSpecimens] for custom/external decks. */
    fun resolveSpecimensForDeck(deckId: String?): DeckSpecimenRegistry {
        val snap = cachedSnapshot
        return deckId?.let(snap.byId::get)?.specimens ?: snap.allSpecimens
    }

    /**
     * Rebuilds all specimen registries from current builder definitions and advances
     * [specimensEpoch] so Compose callers pick up reloaded specimens cleanly.
     */
    fun refreshSpecimens(): Long = synchronized(lock) {
        val nextEpoch = epochCounter.incrementAndGet()
        cachedSnapshot = buildSnapshot(epoch = nextEpoch, currentBuilders = builders)
        nextEpoch
    }

    internal fun <T> withSpecimenBuildersForTesting(
        override: DocumentDeckSpecimenBuilders,
        block: () -> T,
    ): T {
        val previous = synchronized(lock) {
            val nextEpoch = epochCounter.get() + 1L
            val nextSnapshot = buildSnapshot(epoch = nextEpoch, currentBuilders = override)
            builders.also {
                epochCounter.set(nextEpoch)
                builders = override
                cachedSnapshot = nextSnapshot
            }
        }
        return try {
            block()
        } finally {
            synchronized(lock) {
                val restoreEpoch = epochCounter.incrementAndGet()
                builders = previous
                cachedSnapshot = buildSnapshot(epoch = restoreEpoch, currentBuilders = previous)
            }
        }
    }
}
