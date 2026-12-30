package dev.sebastiano.ciacola.inspector.lint

import androidx.compose.ui.InternalComposeUiApi
import androidx.compose.ui.platform.registerSkikoComposeImplementation
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.document.render.MotionFaultKind
import dev.sebastiano.ciacola.document.render.MotionFaultPlace
import dev.sebastiano.ciacola.document.render.MotionFinding
import dev.sebastiano.ciacola.document.render.auditSlideSteps
import dev.sebastiano.ciacola.document.render.auditSlideTransition
import java.util.Locale
import kotlin.math.roundToInt
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * `MOTION_BREAK`: an element that jumps, shows or goes away all at once, or shakes while the deck plays.
 * The steps of a slide and the transition between two slides are played without drawing them.
 *
 * An issue is listed where the user can select the element: on its step, on the last step of the slide
 * that a transition leaves, or on the first step of the slide that it goes to. A return slide stores no
 * elements, so their issues are on its hub. An issue about a whole slide is on the slide that has the
 * transition.
 *
 * The motion of a deck can depend on the theme, because a theme sets default times and curves. Themes with
 * the same defaults are checked once.
 */
internal class DocumentMotionLint(
    private val document: DeckDocument,
    themeNames: List<String>,
    private val cache: MotionLintCache,
) {
    private val themes = themeNames.distinctBy { document.themes[it]?.motion }
    private val resolved by lazy { ZoomNavigation.resolveReprises(document) }
    private val crossSlide = DocumentCrossSlideLint(document)
    private val pairsByFrom = crossSlide.pairs.associateBy { it.from }

    /** Adds the issues of the steps of the slide at [slideIndex], and of the transition from it to the next slide. */
    suspend fun collectFrom(slideIndex: Int, out: MutableMap<String, DocumentLintIssue>) {
        collectSteps(slideIndex, out)
        pairsByFrom[slideIndex]?.let { collectTransition(it, out) }
    }

    /** Adds the issues that an edit of the slide at [slideIndex] can change, on whichever slide they are listed. */
    suspend fun collectAround(slideIndex: Int, out: MutableMap<String, DocumentLintIssue>) {
        collectSteps(slideIndex, out)
        for (pair in crossSlide.pairsAround(slideIndex)) collectTransition(pair, out)
    }

    private suspend fun collectSteps(slideIndex: Int, out: MutableMap<String, DocumentLintIssue>) {
        val slide = resolved.slides[slideIndex]
        if (slide.skipped) return
        for (theme in themes) {
            for (finding in cache.stepFindings(resolved, theme, slide)) {
                if (!out.hasPathError(finding, slideIndex)) add(stepIssue(finding, slideIndex), out)
            }
        }
    }

    /** Whether the static checks, which run first, already say that the motion path behind [finding] ends in the wrong place. */
    private fun Map<String, DocumentLintIssue>.hasPathError(finding: MotionFinding, slideIndex: Int): Boolean =
        finding.kind == MotionFaultKind.Jump && values.any {
            it.code == "MOTION_PATH_ENDPOINT_MISMATCH" && it.slideIndex == slideIndex && it.nodeId == finding.elementId && it.beatIndex == finding.step
        }

    private suspend fun collectTransition(pair: DocumentCrossSlideLint.SlidePair, out: MutableMap<String, DocumentLintIssue>) {
        for (theme in themes) {
            val findings = cache.transitionFindings(resolved, theme, resolved.slides[pair.from], resolved.slides[pair.to])
            for (finding in findings) add(transitionIssue(finding, pair), out)
        }
    }

    private fun add(issue: DocumentLintIssue, out: MutableMap<String, DocumentLintIssue>) {
        out.putIfAbsent(issue.id, issue)
    }

    private fun stepIssue(finding: MotionFinding, slideIndex: Int): DocumentLintIssue {
        val step = finding.step ?: 0
        // The same name as in the timeline and the inspector, which count from 1.
        val name = DeckDisplayNames.beatDisplayName(step)
        val time = when (finding.place) {
            MotionFaultPlace.FirstFrame -> "on the first frame of $name"
            MotionFaultPlace.During -> "${seconds(finding.timeMs)} into $name"
            MotionFaultPlace.LastFrame -> "on the last frame of $name"
        }
        return issue(
            finding = finding,
            id = "$STEP_ID_PREFIX${finding.slideId}@$step/${idEnd(finding)}",
            slideIndex = slideIndex,
            beatIndex = step,
            detail = "${what(finding).replaceFirstChar { it.uppercaseChar() }} $time.",
        )
    }

    private fun transitionIssue(finding: MotionFinding, pair: DocumentCrossSlideLint.SlidePair): DocumentLintIssue {
        val isLeaving = finding.elementSlideId == finding.slideId
        val shownOn = if (isLeaving) pair.from else pair.to
        val hub = document.slides[shownOn].reprise?.let { id -> document.slides.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
        val isWholeSlide = finding.elementId == null
        val transition = when {
            isWholeSlide || (isLeaving && hub == null) -> "the transition to the next slide"
            isLeaving -> "the transition to the next slide, after the deck returns to this slide"
            hub != null -> "the transition back to this slide"
            else -> "the transition to this slide"
        }
        val time = when (finding.place) {
            MotionFaultPlace.FirstFrame -> "on the first frame of $transition"
            MotionFaultPlace.During -> "${seconds(finding.timeMs)} into $transition"
            MotionFaultPlace.LastFrame -> "on the last frame of $transition"
        }
        val subject = if (!isWholeSlide) "" else if (isLeaving) "This slide " else "The next slide "
        val owner = if (isWholeSlide) pair.from else hub ?: shownOn
        // A return slide shows its hub as it is on the last step.
        val showsLastStep = isWholeSlide || isLeaving || hub != null
        return issue(
            finding = finding,
            id = "$PAIR_ID_PREFIX${finding.slideId}->${finding.toSlideId}/${idEnd(finding)}",
            slideIndex = owner,
            beatIndex = if (showsLastStep) document.slides[owner].beats.lastIndex.coerceAtLeast(0) else 0,
            detail = "$subject${what(finding)} $time.".replaceFirstChar { it.uppercaseChar() },
        )
    }

    private fun issue(finding: MotionFinding, id: String, slideIndex: Int, beatIndex: Int, detail: String) = DocumentLintIssue(
        id = id,
        code = CODE,
        severity = LintSeverity.Warning,
        source = DocumentLintSource.Motion,
        slideIndex = slideIndex,
        slideId = document.slides[slideIndex].id,
        beatIndex = beatIndex,
        nodeId = finding.elementId,
        title = when (finding.kind) {
            MotionFaultKind.Jump -> "Sudden jump"
            MotionFaultKind.PopIn -> "Appears all at once"
            MotionFaultKind.PopOut -> "Disappears all at once"
            MotionFaultKind.DoubleReversal -> "Shakes while it moves"
            MotionFaultKind.NotANumber -> "Cannot be drawn"
        },
        detail = detail,
    )

    /** The end of an issue id. [MotionFinding.elementSlideId] tells the two slides of a transition apart. */
    private fun idEnd(finding: MotionFinding): String =
        "${finding.elementId ?: "slide"}:${finding.elementSlideId}:${finding.kind}:${finding.timeMs.roundToInt()}"

    private fun what(finding: MotionFinding): String = when (finding.kind) {
        MotionFaultKind.Jump -> "jumps ${pixels(finding.size)}"
        MotionFaultKind.PopIn -> "appears all at once"
        MotionFaultKind.PopOut -> "disappears all at once"
        MotionFaultKind.DoubleReversal -> "shakes back and forth by ${pixels(finding.size)}"
        MotionFaultKind.NotANumber -> "cannot be drawn"
    }

    private fun pixels(size: Double): String = "${Math.round(size)} px"

    private fun seconds(timeMs: Float): String = String.format(Locale.ROOT, "%.2f s", timeMs / 1000f)

    companion object {
        const val CODE: String = "MOTION_BREAK"
        private const val STEP_ID_PREFIX = "motion:step:"
        internal const val PAIR_ID_PREFIX = "motion:pair:"

        /** The detail of [issue] as one sentence about the element [name]. */
        fun sentence(issue: DocumentLintIssue, name: String): String =
            if (issue.nodeId == null) issue.detail else "$name ${issue.detail.replaceFirstChar { it.lowercaseChar() }}"
    }
}

/** Whether this issue is about two slides that follow each other, and not about one slide. */
internal fun DocumentLintIssue.isAboutPair(): Boolean =
    source == DocumentLintSource.CrossSlide ||
        (source == DocumentLintSource.Motion && id.startsWith(DocumentMotionLint.PAIR_ID_PREFIX))

/** Whether this issue is about one of the pairs of slides whose addresses start with [prefixes] (`from->to/`). */
internal fun DocumentLintIssue.isAboutPairIn(prefixes: Collection<String>): Boolean {
    if (!isAboutPair()) return false
    val address = if (source == DocumentLintSource.Motion) id.removePrefix(DocumentMotionLint.PAIR_ID_PREFIX) else detail
    return prefixes.any(address::startsWith)
}

/**
 * What the motion audit found for each slide and each transition that it has played, so a check plays only
 * what an edit changed.
 *
 * The key is the deck that the audit gets, with only the one or two slides that it plays: the audit cannot
 * read anything that is not in the key. Return slides are filled in before, so an edit of their hub
 * changes the key. Titles and speaker notes are left out, because nothing moves with them. The specimens
 * are not in the key: the engine that has this cache keeps the same ones for its whole life.
 *
 * Not safe to share between threads, like the other caches of [DocumentDeckLintEngine].
 */
internal class MotionLintCache(private val specimens: DeckSpecimenRegistry, private val maxEntries: Int) {
    private val findings = object : LinkedHashMap<DeckDocument, List<MotionFinding>>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DeckDocument, List<MotionFinding>>?): Boolean = size > maxEntries
    }

    /** How many times a slide or a transition was played, for tests. */
    var auditCount: Int = 0
        private set

    fun clear() = findings.clear()

    /** The findings in the steps of [slide], which is one of the slides of [document]. */
    suspend fun stepFindings(document: DeckDocument, themeName: String, slide: SlideSpec): List<MotionFinding> =
        findingsFor(playedPart(document, themeName, slide)) { deck, checkActive ->
            auditSlideSteps(deck, slide.id, specimens, checkActive)
        }

    /** The findings in the transition between two slides of [document]. */
    suspend fun transitionFindings(document: DeckDocument, themeName: String, from: SlideSpec, to: SlideSpec): List<MotionFinding> =
        findingsFor(playedPart(document, themeName, from, to)) { deck, checkActive ->
            auditSlideTransition(deck, from.id, to.id, specimens, checkActive)
        }

    @OptIn(InternalComposeUiApi::class)
    private suspend fun findingsFor(
        deck: DeckDocument,
        audit: (deck: DeckDocument, checkActive: () -> Unit) -> List<MotionFinding>,
    ): List<MotionFinding> {
        val context = currentCoroutineContext()
        context.ensureActive()
        findings[deck]?.let { return it }
        // A headless check (the agent CLI) may run before any window starts Compose, and without it every
        // motion path is empty. A cancelled audit throws, so only complete ones are kept.
        registerSkikoComposeImplementation()
        auditCount++
        return audit(deck) { context.ensureActive() }.also { findings[deck] = it }
    }

    private fun playedPart(document: DeckDocument, themeName: String, vararg slides: SlideSpec): DeckDocument = document.copy(
        title = "",
        defaultTheme = themeName,
        slides = slides.map { slide -> slide.copy(title = null, beats = slide.beats.map { it.copy(notes = null) }) },
    )
}
