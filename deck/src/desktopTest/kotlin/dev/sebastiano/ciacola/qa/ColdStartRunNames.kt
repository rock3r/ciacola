package dev.sebastiano.ciacola.qa

/**
 * The kinds of child JVM that [ColdStartSpectreTest] starts. Each kind writes its own per-run files,
 * so that a run of one kind never overwrites the files of another.
 */
internal enum class ColdStartRunMode(val suffix: String) {
    /** A plain cold start, without `-Pciacola.coldStart.aot`. */
    PLAIN(""),

    /** The run that trains the AOT cache. */
    AOT_TRAINING("-aot-training"),

    /** A comparison run without the AOT cache. */
    NO_AOT("-noaot"),

    /** A comparison run with the AOT cache. */
    AOT("-aot"),
}

internal object ColdStartRunNames {
    /** The Java Flight Recording file name of run [run] of kind [mode]. */
    fun jfrFileName(run: Int, mode: ColdStartRunMode): String = "cold-start-$run${mode.suffix}.jfr"
}
