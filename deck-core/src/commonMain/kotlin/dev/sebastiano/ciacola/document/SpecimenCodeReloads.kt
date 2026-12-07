package dev.sebastiano.ciacola.document

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.concurrent.Volatile

/**
 * Tracks which build of the specimen code each [SpecimenDeclaration] comes from.
 *
 * A code reload (Compose Hot Reload) can remove the synthetic method that an existing specimen
 * `content {}` lambda calls. Calling such a lambda throws `NoSuchMethodError`. Every declaration
 * therefore records the reload generation it was built in ([SpecimenDeclaration.codeGeneration]).
 * Renderers read [generation] during composition. When a declaration is older than [generation],
 * they ask [freshDeclaration] for the rebuilt one and never call the old lambda.
 *
 * Normal runs never call [beginReload], so every declaration has generation 0 and nothing changes.
 */
object SpecimenCodeReloads {
    @Volatile
    private var latestStamp: Int = 0

    private val publishedGeneration = mutableIntStateOf(0)

    @Volatile
    private var freshLookup: ((String) -> SpecimenDeclaration?)? = null

    /** `true` only in a hot-reload run. Turns on specimen failure capture and the error card. */
    @Volatile
    var isHotReloadSession: Boolean = false

    /** Generation that a declaration built right now gets. Reading it does not observe state. */
    val currentStamp: Int get() = latestStamp

    /** Generation that renderers compare against. Reading it in composition observes reloads. */
    val generation: Int get() = publishedGeneration.intValue

    /** Installs the lookup that returns the declaration rebuilt from the current code. */
    fun installFreshLookup(lookup: ((String) -> SpecimenDeclaration?)?) {
        freshLookup = lookup
    }

    /**
     * Starts a new code generation. Call it right after classes are redefined and before the
     * registries are rebuilt, so the rebuilt declarations carry the new generation.
     */
    fun beginReload(): Int {
        latestStamp += 1
        return latestStamp
    }

    /** Publishes the latest generation to composition, so stale declarations stop being used. */
    fun publish() {
        Snapshot.withMutableSnapshot {
            publishedGeneration.intValue = latestStamp
        }
    }

    /** `true` when [declaration] was built before the [generation] that composition observes. */
    fun isStale(declaration: SpecimenDeclaration, generation: Int): Boolean =
        declaration.codeGeneration < generation

    /** Rebuilt declaration for [id] that is not older than [generation], or `null`. */
    fun freshDeclaration(id: String, generation: Int): SpecimenDeclaration? =
        freshLookup?.invoke(id)?.takeUnless { isStale(it, generation) }

    /**
     * Resolves [id] in [registry] for rendering at [generation]. Returns [SpecimenResolution.Stale]
     * instead of an outdated declaration, so callers never invoke a lambda from older code.
     */
    fun resolve(registry: DeckSpecimenRegistry, id: String, generation: Int): SpecimenResolution {
        val listed = registry.find(id) ?: return SpecimenResolution.Missing
        if (!isStale(listed, generation)) return SpecimenResolution.Ready(listed)
        val fresh = freshDeclaration(id, generation) ?: return SpecimenResolution.Stale(id)
        return SpecimenResolution.Ready(fresh)
    }

    /** Test hook: returns every field to its start value. */
    fun resetForTesting() {
        latestStamp = 0
        freshLookup = null
        isHotReloadSession = false
        Snapshot.withMutableSnapshot { publishedGeneration.intValue = 0 }
        SpecimenFailures.resetForTesting()
        SpecimenFailures.onFailureReported = null
    }
}

/** Result of [SpecimenCodeReloads.resolve]. */
sealed interface SpecimenResolution {
    /** The declaration to render. */
    data class Ready(val declaration: SpecimenDeclaration) : SpecimenResolution

    /** The registry has no specimen with this id. */
    data object Missing : SpecimenResolution

    /** The registry only has a declaration from older code, and no rebuilt one exists yet. */
    data class Stale(val id: String) : SpecimenResolution
}

/** One specimen whose `content {}` threw while it was composed in a hot-reload run. */
@Immutable
class SpecimenFailure(
    val specimenId: String,
    val codeGeneration: Int,
    val error: Throwable,
) {
    /** Simple class name of the error, for example `NoSuchMethodError`. */
    val exceptionType: String get() = error::class.simpleName ?: "Throwable"

    /** `true` when the error comes from code that no longer matches the loaded classes. */
    val isLinkageError: Boolean get() = error.isLinkageErrorLike()
}

/**
 * Failed specimens of a hot-reload run. Renderers show an error card in place of a failed
 * specimen until the next reload or an explicit retry.
 *
 * [report] runs during composition, so it only notifies [onFailureReported]. The listener must
 * call [markFailed] later, outside composition.
 */
object SpecimenFailures {
    private val failures = mutableStateMapOf<String, SpecimenFailure>()

    @Volatile
    private var lastReported: Throwable? = null

    /** Called (possibly during composition) when a specimen throws. Must not write state directly. */
    @Volatile
    var onFailureReported: ((SpecimenFailure) -> Unit)? = null

    private val mountedCounts = HashMap<SpecimenDeclaration, Int>()

    /** Failures currently shown, in no particular order. */
    val all: List<SpecimenFailure> get() = failures.values.toList()

    /** Declarations whose content is on screen now. Tracked in hot-reload runs only. */
    val mounted: List<SpecimenDeclaration>
        get() = mountedCounts.keys.toList()

    /** Records that a view started to show [declaration]. Pair every call with [onUnmounted]. */
    fun onMounted(declaration: SpecimenDeclaration) {
        mountedCounts[declaration] = (mountedCounts[declaration] ?: 0) + 1
    }

    /** Records that a view stopped showing [declaration]. */
    fun onUnmounted(declaration: SpecimenDeclaration) {
        val next = (mountedCounts[declaration] ?: 0) - 1
        if (next > 0) mountedCounts[declaration] = next else mountedCounts.remove(declaration)
    }

    /** The failure recorded for [declaration], if it was recorded for the same code generation. */
    fun failureFor(declaration: SpecimenDeclaration): SpecimenFailure? =
        failures[declaration.id]?.takeIf { it.codeGeneration == declaration.codeGeneration }

    /** Reports that [declaration] threw [error]. Safe to call while composition unwinds. */
    fun report(declaration: SpecimenDeclaration, error: Throwable) {
        // Nested specimen views see the same throwable while it unwinds: keep the innermost one.
        if (lastReported === error) return
        lastReported = error
        onFailureReported?.invoke(SpecimenFailure(declaration.id, declaration.codeGeneration, error))
    }

    /** Records [failure] so renderers show the error card. Call outside composition. */
    fun markFailed(failure: SpecimenFailure) {
        Snapshot.withMutableSnapshot { failures[failure.specimenId] = failure }
    }

    /**
     * Forgets every failure so the specimens are composed again. What is mounted stays tracked: the
     * views that show it are still on screen, and only their own dispose may forget them.
     */
    fun clear() {
        lastReported = null
        Snapshot.withMutableSnapshot { failures.clear() }
    }

    /** Forgets failures and mounts. Tests only: a real run tracks mounts through their views. */
    fun resetForTesting() {
        clear()
        mountedCounts.clear()
    }
}

/** `true` for `LinkageError` and its subclasses (`NoSuchMethodError`, `NoSuchFieldError`, ...). */
expect fun Throwable.isLinkageErrorLike(): Boolean

/**
 * Source location of the code that called `SpecimenBuilder.content`.
 *
 * @param className The class that runs the call, for example `MySpecimensKt`.
 * @param methodName The method that runs the call, synthetic lambda suffix included, for example
 *   `buildMySpecimens$lambda$3`. The suffix tells apart specimens declared by the same function.
 * @param fileName The source file, when the class records it.
 * @param lineNumber The source line of the `content {}` call.
 */
@Immutable
data class SpecimenContentSite(val className: String, val methodName: String, val fileName: String?, val lineNumber: Int)

/** The [SpecimenContentSite] of the code that calls `SpecimenBuilder.content` right now. */
internal expect fun captureSpecimenContentSite(): SpecimenContentSite?
