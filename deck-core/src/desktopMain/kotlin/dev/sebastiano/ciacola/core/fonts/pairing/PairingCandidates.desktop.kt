package dev.sebastiano.ciacola.core.fonts.pairing

import dev.sebastiano.ciacola.core.fonts.FontMetrics
import dev.sebastiano.ciacola.core.fonts.FontMetricsExtractor
import java.io.File

/** Builds [PairingCandidate]s from font files. */
object PairingCandidates {
    private val FONT_EXTENSIONS = setOf("ttf", "otf")

    /**
     * Groups the faces in [files] by family and returns one candidate per family. Files that are
     * not fonts, or that cannot be read, are skipped.
     */
    fun fromFiles(files: Collection<File>, source: CandidateSource = CandidateSource.Bundled): List<PairingCandidate> =
        fromFaces(
            files.filter { it.isFile && it.extension.lowercase() in FONT_EXTENSIONS }
                .sortedBy { it.name }
                .mapNotNull { file -> runCatching { file.readBytes() }.getOrNull()?.let(FontMetricsExtractor::extract) },
            source,
        )

    /** Returns one candidate per family for every font file directly inside [directory]. */
    fun fromDirectory(directory: File, source: CandidateSource = CandidateSource.Bundled): List<PairingCandidate> =
        fromFiles(directory.listFiles()?.toList().orEmpty(), source)

    /** Returns a candidate for a single local font file, for example one the author wants to lock. */
    fun local(file: File): PairingCandidate? = fromFiles(listOf(file), CandidateSource.Local).firstOrNull()

    /**
     * Groups [faces] by family name. The upright face closest to weight 400 supplies the metrics;
     * the weights, italics, and variation data of all faces are merged.
     */
    fun fromFaces(faces: List<FontMetrics>, source: CandidateSource): List<PairingCandidate> =
        faces.filter { !it.familyName.isNullOrBlank() }
            .groupBy { it.familyName!!.trim() }
            .map { (family, members) ->
                val representative = members.minWith(
                    compareBy<FontMetrics> { if (it.isItalic == true) 1 else 0 }
                        .thenBy { kotlin.math.abs((it.weightClass ?: 400) - 400) },
                )
                val staticWeights = members.filter { it.weightAxis == null }.mapNotNull { it.weightClass }.toSet()
                val ranges = members.mapNotNull { it.weightAxis }
                val weightRange = if (ranges.isEmpty()) {
                    null
                } else {
                    ranges.minOf { it.minValue }.toInt()..ranges.maxOf { it.maxValue }.toInt()
                }
                PairingCandidate(
                    family = family,
                    metrics = representative,
                    weights = staticWeights,
                    weightRange = weightRange,
                    hasItalic = members.any { it.isItalic == true || it.hasItalicAxis },
                    isVariable = members.any { it.isVariable },
                    latinCoverage = representative.hasLatinCoverage == true,
                    source = source,
                )
            }
            .sortedBy { it.key }
}
