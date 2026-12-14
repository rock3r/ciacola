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

/** Builds a focus-safe Spectre [ComposeAutomatorRule] backed by [RobotDriver.synthetic]. */
fun qaAutomatorRule(): ComposeAutomatorRule = ComposeAutomatorRule(
    factory = { ComposeAutomator.inProcess(robotDriver = RobotDriver.synthetic()) },
)

/**
 * JUnit 4 rule that manages both Spectre's synthetic [ComposeAutomator] and automatic teardown
 * of every [QaStudio] launched during the test.
 */
class QaStudioRule : TestRule {
    private val automatorRule = qaAutomatorRule()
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
            override fun evaluate() {
                try {
                    // The real cursor must not end or bend the test's synthetic gestures.
                    OsMouseEventFilter.isolate { base.evaluate() }
                } finally {
                    val toClose = launchedStudios.toList()
                    launchedStudios.clear()
                    toClose.forEach { runCatching { it.close() } }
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
