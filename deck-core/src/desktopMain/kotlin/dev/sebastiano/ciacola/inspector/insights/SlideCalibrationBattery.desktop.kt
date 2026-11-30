package dev.sebastiano.ciacola.inspector.insights

import java.nio.charset.StandardCharsets
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json

/**
 * Loader, validator, and calibration-hash calculator for the bundled
 * `insights/slide-insights-calibration.json` battery.
 */
object SlideCalibrationBatteryLoader {

    const val BUNDLED_RESOURCE_PATH: String = "insights/slide-insights-calibration.json"

    @OptIn(ExperimentalSerializationApi::class)
    private val json: Json = Json {
        ignoreUnknownKeys = false
        isLenient = false
        encodeDefaults = true
        explicitNulls = false
    }

    fun loadBundled(
        classLoader: ClassLoader = SlideCalibrationBatteryLoader::class.java.classLoader,
    ): SlideCalibrationBattery {
        val stream = classLoader.getResourceAsStream(BUNDLED_RESOURCE_PATH)
            ?: error("Bundled calibration battery resource not found: '$BUNDLED_RESOURCE_PATH'")
        val raw = stream.use { it.readBytes().toString(StandardCharsets.UTF_8) }
        return decodeAndValidate(raw)
    }

    fun decodeAndValidate(rawJson: String): SlideCalibrationBattery {
        val battery = json.decodeFromString(SlideCalibrationBattery.serializer(), rawJson)
        validate(battery)
        return battery
    }

    fun validate(battery: SlideCalibrationBattery) {
        require(battery.format == CURRENT_SLIDE_CALIBRATION_FORMAT_VERSION) {
            "Unsupported calibration battery format v${battery.format} (expected v$CURRENT_SLIDE_CALIBRATION_FORMAT_VERSION)."
        }
        require(battery.checks.isNotEmpty()) {
            "Calibration battery must declare at least one check."
        }
        val checksById = LinkedHashMap<String, SlideCheckDefinition>(battery.checks.size)
        for (check in battery.checks) {
            require(check.id.isNotBlank()) { "Calibration check ID must be non-blank." }
            require(check.id !in checksById) { "Duplicate check ID '${check.id}' in calibration battery." }
            require(check.instructions.isNotBlank()) { "Check '${check.id}' requires non-blank instructions." }
            require((check.trueCriteria == null) == (check.falseCriteria == null)) {
                "Check '${check.id}' must declare both true/false criteria or neither."
            }
            require(check.trueCriteria?.isBlank() != true && check.falseCriteria?.isBlank() != true) {
                "Check '${check.id}' criteria must be non-blank when present."
            }
            checksById[check.id] = check
        }

        val itemIds = HashSet<String>(battery.items.size)
        val passCounts = LinkedHashMap<String, Int>()
        val failCounts = LinkedHashMap<String, Int>()

        for (item in battery.items) {
            require(item.id.isNotBlank()) { "Calibration item ID must be non-blank." }
            require(itemIds.add(item.id)) { "Duplicate calibration item ID '${item.id}'." }
            val check = checksById[item.checkId]
                ?: error("Calibration item '${item.id}' references unknown check '${item.checkId}'.")
            require(item.expected == Verdict.Pass || item.expected == Verdict.Fail) {
                "Calibration item '${item.id}' expected verdict must be 'pass' or 'fail', got ${item.expected}."
            }
            // Validate payload completeness for the declared inputKind.
            item.toInput().toStateJson(check.inputKind)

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
                "Check '${check.id}' must have balanced two-sided calibration items (>= 2 pass, >= 2 fail), " +
                    "found pass=$passes, fail=$fails."
            }
        }
    }

    /**
     * Computes a deterministic SHA-256 hash covering all check prompts/criteria, calibration
     * fixtures, and abstain band thresholds so any change invalidates cached verdicts cleanly.
     */
    fun calibrationHash(
        battery: SlideCalibrationBattery,
        abstainLow: Double = DEFAULT_ABSTAIN_LOW,
        abstainHigh: Double = DEFAULT_ABSTAIN_HIGH,
    ): String {
        val canonicalJson = json.encodeToString(SlideCalibrationBattery.serializer(), battery)
        return InsightsHashing.sha256Hex(
            "v${battery.format}",
            canonicalJson,
            "abstainLow=$abstainLow",
            "abstainHigh=$abstainHigh",
        )
    }
}
