package dev.sebastiano.ciacola.text.v2

import kotlin.test.fail

/**
 * Shared policy for the frame-time budgets in the frame-budget benchmarks.
 *
 * A p95 frame time measures the machine as much as the code: the same build passes on one laptop
 * and fails on a slower or busier one. The benchmarks therefore always run, print their report,
 * and check their deterministic invariants (no recomposition on frame updates, no leaked surfaces),
 * but they fail on a budget only when budgets are enforced:
 *
 * - on CI (`CI` or `GITHUB_ACTIONS` set to `true`), where they have always been enforced;
 * - locally with `-Pciacola.enforceFrameBudgets=true`, for example
 *   `./gradlew :deck-effects:desktopTest --tests '*FrameBudget*' -Pciacola.enforceFrameBudgets=true`.
 *
 * `-Pciacola.enforceFrameBudgets=false` turns enforcement off, CI included.
 */
internal object FrameBudgets {
    const val PROPERTY = "ciacola.enforceFrameBudgets"

    /** 60 fps on the hardware GPU backend the app draws with. */
    const val GPU_BUDGET_MS = 16.67

    val isCi: Boolean = System.getenv("CI").equals("true", ignoreCase = true) ||
        System.getenv("GITHUB_ACTIONS").equals("true", ignoreCase = true)

    val enforced: Boolean = System.getProperty(PROPERTY)?.toBooleanStrictOrNull() ?: isCi

    /**
     * Software reference budget for the CPU raster backend: 30 fps on a local machine, and 100 ms
     * on shared virtualized CI runners, which run about 8x slower than Apple Silicon.
     */
    val cpuBudgetMs: Double = if (isCi) 100.0 else 33.33

    /** Budget for [gpu] runs, or the CPU reference budget when [gpu] is null. */
    fun budgetMs(gpu: GpuBackend?): Double = if (gpu != null) GPU_BUDGET_MS else cpuBudgetMs

    /**
     * Fails with [failures] and [report] when budgets are enforced. Otherwise prints the overruns,
     * so they stay visible in the test output without failing the build.
     */
    fun check(failures: List<String>, report: CharSequence) {
        if (failures.isEmpty()) return
        val message = failures.joinToString("\n") + report
        if (enforced) {
            fail(message)
        } else {
            println("Frame budget overruns (not enforced; pass -P$PROPERTY=true to enforce):\n$message")
        }
    }
}
