package dev.sebastiano.ciacola.document

import java.nio.file.Path

// The step edits for the tests of this package whose decks have no specimen tracks. Only tests can leave the
// specimens out: in the app a forgotten registry would leave the tracks behind.

internal fun DeckStructureEdits.insertBeat(document: DeckDocument, slideId: String, atBeat: Int): DeckDocument =
    insertBeat(document, slideId, atBeat, DeckSpecimenRegistry.Empty)

internal fun DeckStructureEdits.deleteBeat(document: DeckDocument, slideId: String, beatIndex: Int): DeckDocument =
    deleteBeat(document, slideId, beatIndex, DeckSpecimenRegistry.Empty)

internal fun BuildStartEdits.setStart(
    document: DeckDocument,
    slideId: String,
    nodeId: String,
    buildIndex: Int,
    start: BuildStart,
): DeckDocument = setStart(document, slideId, nodeId, buildIndex, start, DeckSpecimenRegistry.Empty)

internal fun BuildStartEdits.setStartLocating(
    document: DeckDocument,
    slideId: String,
    nodeId: String,
    buildIndex: Int,
    start: BuildStart,
): Pair<DeckDocument, Int> = setStartLocating(document, slideId, nodeId, buildIndex, start, DeckSpecimenRegistry.Empty)

internal fun LegacyOverridesImporter.importFromFiles(
    document: DeckDocument,
    elementOverridesFile: Path? = null,
    timelineOverridesFile: Path? = null,
    designSystemOverridesByTheme: Map<String, Path> = emptyMap(),
    archiveDir: Path? = null,
): LegacyImportReport = importFromFiles(
    document = document,
    specimens = DeckSpecimenRegistry.Empty,
    elementOverridesFile = elementOverridesFile,
    timelineOverridesFile = timelineOverridesFile,
    designSystemOverridesByTheme = designSystemOverridesByTheme,
    archiveDir = archiveDir,
)
