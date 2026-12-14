package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.WindowPosition
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.document.DeckSpecimenRegistry
import dev.sebastiano.ciacola.studio.StudioMode
import dev.sebastiano.ciacola.studio.StudioWorkspaceController
import dev.sebastiano.ciacola.theme.DeckThemePreset
import dev.sebastiano.spectre.core.ComposeAutomator
import dev.sebastiano.spectre.core.RobotDriver
import dev.sebastiano.spectre.testing.ComposeAutomatorRule
import java.io.File
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

typealias QaDocumentFactory = () -> Pair<DeckDocument, DeckSpecimenRegistry>

/**
 * Builds a focus-safe Spectre [ComposeAutomatorRule] backed by [RobotDriver.synthetic]. Its
 * automator sees only the windows that the test creates, not windows left over by earlier tests in
 * the same JVM.
 */
fun qaAutomatorRule(): ComposeAutomatorRule = ComposeAutomatorRule(
    factory = { qaComposeAutomator(QaTestWindowScope.begin(), RobotDriver.synthetic()) },
)

/**
 * JUnit 4 rule that manages both Spectre's synthetic [ComposeAutomator] and automatic teardown
 * of every [QaStudio] launched during the test.
 *
 * The automator sees only the windows that the test creates. At teardown the rule closes every
 * studio, disposes every window the test created, and waits until none of them is displayable.
 */
class QaStudioRule : TestRule {
    @Volatile
    private var windowScope: QaTestWindowScope? = null
    private val automatorRule = ComposeAutomatorRule(
        factory = {
            val scope = QaTestWindowScope.begin()
            windowScope = scope
            qaComposeAutomator(scope, RobotDriver.synthetic())
        },
    )
    private val launchedStudios = CopyOnWriteArrayList<QaStudio>()

    val automator: ComposeAutomator
        get() = automatorRule.automator

    fun launchStudio(
        preset: DeckThemePreset = DeckThemePreset.StageDark,
        windowSize: DpSize = DpSize(1360.dp, 900.dp),
        windowPosition: WindowPosition = WindowPosition(80.dp, 60.dp),
        timelineDocked: Boolean = true,
        timelineDetached: Boolean = false,
        timelineExpanded: Boolean = false,
        initialMode: StudioMode? = null,
        detachedWindowSize: DpSize = DpSize(1180.dp, 460.dp),
        detachedWindowPosition: WindowPosition = WindowPosition(120.dp, 520.dp),
        presenterWindowSize: DpSize = DpSize(1120.dp, 680.dp),
        presenterWindowPosition: WindowPosition = WindowPosition(140.dp, 90.dp),
        includeOverlayNavigation: Boolean = false,
        deckId: String? = null,
        documentFactory: QaDocumentFactory? = null,
        decksDir: Path? = null,
        useDeckDefaultTheme: Boolean = false,
        storyWindowOverlay: (@Composable (ComposeWindow) -> Unit)? = null,
        presenterWindowOverlay: (@Composable (ComposeWindow) -> Unit)? = null,
        worker: String? = null,
        qaRoot: File = QaPaths.qaRoot(),
        evidenceDir: File? = null,
        findingsFile: File? = null,
        captureDir: File? = defaultSpectreCaptureDir(),
        presentationWarmUp: Boolean = false,
        mountSyncGate: Boolean = false,
        nativePopups: Boolean = false,
        reducedMotion: Boolean = false,
        insightsSheet: (@Composable (StudioWorkspaceController) -> Unit)? = null,
    ): QaStudio = launchStudio(
        automator = automator,
        preset = preset,
        windowSize = windowSize,
        windowPosition = windowPosition,
        timelineDocked = timelineDocked,
        timelineDetached = timelineDetached,
        timelineExpanded = timelineExpanded,
        initialMode = initialMode,
        detachedWindowSize = detachedWindowSize,
        detachedWindowPosition = detachedWindowPosition,
        presenterWindowSize = presenterWindowSize,
        presenterWindowPosition = presenterWindowPosition,
        includeOverlayNavigation = includeOverlayNavigation,
        deckId = deckId,
        documentFactory = documentFactory,
        decksDir = decksDir,
        useDeckDefaultTheme = useDeckDefaultTheme,
        storyWindowOverlay = storyWindowOverlay,
        presenterWindowOverlay = presenterWindowOverlay,
        worker = worker,
        qaRoot = qaRoot,
        evidenceDir = evidenceDir,
        findingsFile = findingsFile,
        captureDir = captureDir,
        presentationWarmUp = presentationWarmUp,
        mountSyncGate = mountSyncGate,
        nativePopups = nativePopups,
        reducedMotion = reducedMotion,
        insightsSheet = insightsSheet,
    ).also { launchedStudios += it }

    override fun apply(base: Statement, description: Description): Statement {
        val inner = object : Statement() {
            // The real cursor must not end or bend the test's synthetic gestures. The filter stays
            // installed through the teardown. Swapping the event queue while the studio still
            // disposes lets two threads dispatch events at once, and that deadlocked Compose.
            override fun evaluate(): Unit = OsMouseEventFilter.isolate<Unit> {
                val testFailure = runCatching { base.evaluate() }.exceptionOrNull()
                val toClose = launchedStudios.toList()
                launchedStudios.clear()
                val teardownFailures = toClose.mapNotNull { runCatching { it.close() }.exceptionOrNull() }.toMutableList()
                windowScope?.let { scope ->
                    windowScope = null
                    runCatching { scope.disposeCreatedWindows() }.exceptionOrNull()?.let(teardownFailures::add)
                }
                // A teardown failure must not hide the test's own failure.
                if (testFailure != null) {
                    teardownFailures.forEach(testFailure::addSuppressed)
                    throw testFailure
                }
                teardownFailures.firstOrNull()?.let { first ->
                    teardownFailures.drop(1).forEach(first::addSuppressed)
                    throw first
                }
            }
        }
        return automatorRule.apply(inner, description)
    }
}

internal fun defaultSpectreCaptureDir(): File? =
    System.getenv("CIACOLA_SPECTRE_CAPTURE_DIR")
        ?.takeIf { it.isNotBlank() }
        ?.let(::File)
        ?.apply { mkdirs() }
