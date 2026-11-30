package dev.sebastiano.ciacola.inspector.visual.critique

import dev.sebastiano.ciacola.inspector.insights.DEFAULT_ABSTAIN_HIGH
import dev.sebastiano.ciacola.inspector.insights.DEFAULT_ABSTAIN_LOW
import dev.sebastiano.ciacola.inspector.insights.InsightsHashing
import dev.sebastiano.ciacola.inspector.insights.SystemOneQuestion
import dev.sebastiano.ciacola.inspector.insights.Verdict
import java.nio.charset.StandardCharsets
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Current supported `visual-critique.json` schema format version. */
const val CURRENT_VISUAL_CRITIQUE_FORMAT_VERSION: Int = 1

/** Canonical check IDs bundled in `visual-critique.json`. */
object VisualCritiqueCheckIds {
    const val FOCAL_POINT: String = "visual_focal_point"
    const val HIERARCHY: String = "visual_hierarchy"
    const val BACK_ROW_READABILITY: String = "visual_back_row_readability"
    const val PACING: String = "visual_pacing"
    const val TALK_SPECIFICITY: String = "visual_talk_specificity"
    const val STYLE_FIT: String = "visual_style_fit"
}

/** What a visual check looks at. */
@Serializable
enum class VisualCheckInputKind(val stillCount: Int) {
    /** One slide still. */
    @SerialName("single_still")
    SingleStill(1),

    /** The previous, current and next slide stills, in deck order. */
    @SerialName("still_sequence")
    StillSequence(3),

    /** One slide still plus the deck brief as state. Skipped when the deck has no brief. */
    @SerialName("still_with_brief")
    StillWithBrief(1),

    /**
     * One slide still plus the speaker's style guide, with the deck brief and the slide's speaker
     * notes when present, as state. Skipped when no style guide is in use.
     */
    @SerialName("still_with_style_guide")
    StillWithStyleGuide(1),
}

/** A calibrated yes/no visual question asked over slide stills. */
@Serializable
data class VisualCheckDefinition(
    val id: String,
    val title: String,
    val inputKind: VisualCheckInputKind,
    val instructions: String,
    val trueCriteria: String? = null,
    val falseCriteria: String? = null,
    val problemWhenTrue: Boolean = true,
    val message: String,
    /**
     * Tier 1/2 Insight and lint codes that already describe the same problem. A visual finding is
     * dropped when one of these is reported on the same slide, so the mechanical hit wins.
     */
    val overlapsLintCodes: List<String> = emptyList(),
) {
    fun toSystemOneQuestion(): SystemOneQuestion.Noul = SystemOneQuestion.Noul(
        instructions = instructions,
        trueCriteria = trueCriteria,
        falseCriteria = falseCriteria,
    )

    /**
     * The `/v1/systemone` `state` sent alongside the stills. Deck-specific context (the brief and
     * speaker notes) travels next to the style guide so the question can let it override the guide.
     */
    fun stateJson(deckBrief: String?, styleGuide: String? = null, speakerNotes: String? = null): JsonElement =
        when (inputKind) {
            VisualCheckInputKind.SingleStill -> JsonPrimitive(SINGLE_STILL_STATE)
            VisualCheckInputKind.StillSequence -> JsonPrimitive(SEQUENCE_STATE)
            VisualCheckInputKind.StillWithBrief -> {
                val brief = deckBrief?.trim().orEmpty()
                require(brief.isNotEmpty()) { "Check '$id' needs a deck brief." }
                buildJsonObject { put("deck_brief", brief) }
            }
            VisualCheckInputKind.StillWithStyleGuide -> {
                val guide = styleGuide?.trim().orEmpty()
                require(guide.isNotEmpty()) { "Check '$id' needs a style guide." }
                buildJsonObject {
                    put("style_guide", guide)
                    deckBrief?.trim()?.takeIf { it.isNotEmpty() }?.let { put("deck_brief", it) }
                    speakerNotes?.trim()?.takeIf { it.isNotEmpty() }?.let { put("speaker_notes", it) }
                }
            }
        }

    companion object {
        const val SINGLE_STILL_STATE: String = "A presentation slide, shown in the image."
        const val SEQUENCE_STATE: String = "Three consecutive presentation slides, shown in the images in order."
    }
}

/** One two-sided calibration example over slides of the bundled fixture deck. */
@Serializable
data class VisualCalibrationItem(
    val id: String,
    val checkId: String,
    val expected: Verdict,
    val category: String,
    /** Fixture slide IDs whose stills are sent, in order. */
    val slideIds: List<String>,
    val deckBrief: String? = null,
    /** Speaker notes of the slide, for style guide checks. */
    val speakerNotes: String? = null,
    val description: String = "",
)

/** Bundled visual critique checks plus their calibration battery (`visual-critique.json`). */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class VisualCritiqueBattery(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    val format: Int = CURRENT_VISUAL_CRITIQUE_FORMAT_VERSION,
    /** Classpath resource of the `.deck.json` whose slides the calibration items reference. */
    val fixtureDeck: String,
    /** Theme the fixture deck is rendered in. */
    val fixtureTheme: String,
    val checks: List<VisualCheckDefinition> = emptyList(),
    val items: List<VisualCalibrationItem> = emptyList(),
    /**
     * Small Markdown style guide used by the style guide calibration items, so calibration does not
     * depend on which guide the speaker picked.
     */
    val calibrationStyleGuide: String? = null,
) {
    fun checkById(checkId: String): VisualCheckDefinition? = checks.firstOrNull { it.id == checkId }

    /** Every fixture slide ID the calibration items reference. */
    val referencedSlideIds: Set<String>
        get() = items.flatMapTo(LinkedHashSet()) { it.slideIds }
}

/** Loader, validator and calibration-hash calculator for `insights/visual-critique.json`. */
object VisualCritiqueBatteryLoader {

    const val BUNDLED_RESOURCE_PATH: String = "insights/visual-critique.json"

    @OptIn(ExperimentalSerializationApi::class)
    private val json: Json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        encodeDefaults = true
        explicitNulls = false
    }

    fun loadBundled(
        classLoader: ClassLoader = VisualCritiqueBatteryLoader::class.java.classLoader,
    ): VisualCritiqueBattery = decodeAndValidate(readResource(classLoader, BUNDLED_RESOURCE_PATH))

    /** Reads the fixture deck JSON referenced by [battery]. */
    fun loadFixtureDeckJson(
        battery: VisualCritiqueBattery,
        classLoader: ClassLoader = VisualCritiqueBatteryLoader::class.java.classLoader,
    ): String = readResource(classLoader, battery.fixtureDeck)

    fun decodeAndValidate(rawJson: String): VisualCritiqueBattery {
        val battery = json.decodeFromString(VisualCritiqueBattery.serializer(), rawJson)
        validate(battery)
        return battery
    }

    fun validate(battery: VisualCritiqueBattery) {
        require(battery.format == CURRENT_VISUAL_CRITIQUE_FORMAT_VERSION) {
            "Unsupported visual critique format v${battery.format} (expected v$CURRENT_VISUAL_CRITIQUE_FORMAT_VERSION)."
        }
        require(battery.fixtureDeck.isNotBlank()) { "Visual critique battery must name a fixture deck." }
        require(battery.fixtureTheme.isNotBlank()) { "Visual critique battery must name a fixture theme." }
        require(battery.checks.isNotEmpty()) { "Visual critique battery must declare at least one check." }
        val checksById = LinkedHashMap<String, VisualCheckDefinition>()
        for (check in battery.checks) {
            require(check.id.isNotBlank()) { "Visual check ID must be non-blank." }
            require(check.id !in checksById) { "Duplicate visual check ID '${check.id}'." }
            require(check.instructions.isNotBlank()) { "Visual check '${check.id}' requires instructions." }
            require((check.trueCriteria == null) == (check.falseCriteria == null)) {
                "Visual check '${check.id}' must declare both true/false criteria or neither."
            }
            checksById[check.id] = check
        }
        val itemIds = HashSet<String>()
        val passCounts = HashMap<String, Int>()
        val failCounts = HashMap<String, Int>()
        for (item in battery.items) {
            require(item.id.isNotBlank()) { "Visual calibration item ID must be non-blank." }
            require(itemIds.add(item.id)) { "Duplicate visual calibration item ID '${item.id}'." }
            val check = checksById[item.checkId]
                ?: error("Visual calibration item '${item.id}' references unknown check '${item.checkId}'.")
            require(item.expected == Verdict.Pass || item.expected == Verdict.Fail) {
                "Visual calibration item '${item.id}' expected verdict must be 'pass' or 'fail'."
            }
            require(item.slideIds.size == check.inputKind.stillCount && item.slideIds.none { it.isBlank() }) {
                "Visual calibration item '${item.id}' needs ${check.inputKind.stillCount} slide ID(s), " +
                    "found ${item.slideIds.size}."
            }
            // Validates that brief-based items carry a brief and style guide items have a guide.
            check.stateJson(item.deckBrief, battery.calibrationStyleGuide, item.speakerNotes)
            when (item.expected) {
                Verdict.Pass -> passCounts[check.id] = (passCounts[check.id] ?: 0) + 1
                Verdict.Fail -> failCounts[check.id] = (failCounts[check.id] ?: 0) + 1
                Verdict.Abstain -> Unit
            }
        }
        for (check in battery.checks) {
            val passes = passCounts[check.id] ?: 0
            val fails = failCounts[check.id] ?: 0
            require(passes >= 2 && fails >= 2) {
                "Visual check '${check.id}' must have balanced two-sided calibration items " +
                    "(>= 2 pass, >= 2 fail), found pass=$passes, fail=$fails."
            }
        }
    }

    /**
     * Deterministic hash over the checks, items, fixture deck, renderer and abstain band, so any
     * change invalidates cached visual verdicts and session calibrations.
     */
    fun calibrationHash(
        battery: VisualCritiqueBattery,
        fixtureDeckJson: String,
        rendererTag: String,
        abstainLow: Double = DEFAULT_ABSTAIN_LOW,
        abstainHigh: Double = DEFAULT_ABSTAIN_HIGH,
    ): String = InsightsHashing.sha256Hex(
        listOf(
            "visual-v${battery.format}",
            json.encodeToString(VisualCritiqueBattery.serializer(), battery),
            fixtureDeckJson,
            rendererTag,
            "abstainLow=$abstainLow",
            "abstainHigh=$abstainHigh",
        ),
    )

    private fun readResource(classLoader: ClassLoader, path: String): String {
        val stream = classLoader.getResourceAsStream(path)
            ?: error("Bundled visual critique resource not found: '$path'")
        return stream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
    }
}
