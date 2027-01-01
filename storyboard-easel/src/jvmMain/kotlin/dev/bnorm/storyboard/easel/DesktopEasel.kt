package dev.bnorm.storyboard.easel

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.ComposeWindow
import androidx.compose.ui.input.key.KeyShortcut
import androidx.compose.ui.window.*
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.assist.rememberAssistantWindow
import dev.bnorm.storyboard.easel.export.ExportCoordinator
import dev.bnorm.storyboard.easel.export.ExportMenu
import dev.bnorm.storyboard.easel.export.ExportObserver
import dev.bnorm.storyboard.easel.export.ExportStatusPopup
import dev.bnorm.storyboard.easel.export.StoryboardImageExporter
import dev.bnorm.storyboard.easel.export.StoryboardPdfExporter
import dev.bnorm.storyboard.easel.export.StoryboardVideoExporter
import dev.bnorm.storyboard.easel.overlay.EaselOverlay
import dev.bnorm.storyboard.easel.overlay.EaselOverlayScope
import dev.bnorm.storyboard.easel.overlay.OverlayNavigation
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.OverviewVisibility
import dev.bnorm.storyboard.easel.overview.rememberOverviewVisibility
import dev.bnorm.storyboard.plus
import java.awt.Dimension
import kotlin.math.roundToInt
import kotlin.time.Duration
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

/** Host-callable actions wired to the same [ExportCoordinator] / exporters as the `Export` menu. */
class DesktopExportActions(
    val isExporting: () -> Boolean,
    val exportPdf: () -> Unit,
    val exportVideo: () -> Unit,
    /**
     * Asks for a file and writes one resting state (a scene at one frame) as a PNG or JPEG image,
     * drawn from the PDF export's storyboard. The second argument is the suggested file name.
     */
    val exportImage: (frame: Storyboard.Index, suggestedName: String) -> Unit = { _, _ -> },
    /** Stops the running export, if any. It leaves no unfinished file. */
    val cancelExport: () -> Unit = {},
)

/** Easel's own menu items, for an app that lays out the menu bar itself (`DesktopEasel(menuBar = …)`). */
class EaselMenuItems internal constructor(
    private val windowItems: @Composable MenuScope.(includeOverview: Boolean) -> Unit,
) {
    /** The `Easel` menu's items: Overview (unless [includeOverview] is `false`), Fullscreen and Scale. */
    @Composable
    fun MenuScope.WindowItems(includeOverview: Boolean = true) {
        windowItems(includeOverview)
    }
}

private val StoryWindowMinimumSize = Dimension(640, 420)

@Composable
fun ApplicationScope.DesktopEasel(
    animaticFileName: String? = "animatic",
    storyboard: () -> Storyboard,
) {
    val animatic = when (animaticFileName) {
        null -> rememberAnimatic(storyboard = storyboard)
        else -> rememberAnimatic(animaticFileName, storyboard = storyboard)
    }
    DesktopEasel(animatic)
}

@Composable
fun ApplicationScope.DesktopEasel(
    animatic: Animatic,
    overlay: @Composable EaselOverlayScope.() -> Unit = {
        OverlayNavigation(animatic)
    },
    windows: List<EaselWindow> = listOf(
        rememberAssistantWindow(animatic)
    ),
    onCloseRequest: () -> Unit = ::exitApplication,
    overviewStoryboard: Storyboard? = null,
    pdfExportStoryboardProvider: (() -> Storyboard)? = null,
    videoExportStoryboardProvider: (() -> Storyboard)? = null,
    holdDurationForState: ((Storyboard.Index) -> Duration)? = null,
    onRegisterExportActions: ((DesktopExportActions) -> Unit)? = null,
    /** Told when each PDF or MP4 export starts and ends, for example to write an app log. */
    exportObserver: ExportObserver? = null,
    /**
     * Whether an audience sees the story window now. The export progress stays hidden then, and the
     * keys keep driving the slides. A running export goes on, and its progress shows again afterwards.
     * The place of the story window is not saved then either: it is the audience's screen.
     */
    isShownToAudience: () -> Boolean = { false },
    /** Application menus placed ahead of the Easel menu (e.g. File, Edit, View). */
    leadingMenus: @Composable MenuBarScope.() -> Unit = {},
    /**
     * Replaces the whole default menu bar ([leadingMenus], Easel, Export and one menu per window)
     * when set, so an app can order its menus itself. It places Easel's own items with [EaselMenuItems]
     * and each window's items with `EaselWindow.Menu()`.
     */
    menuBar: (@Composable MenuBarScope.(EaselMenuItems) -> Unit)? = null,
    fullscreenShortcut: KeyShortcut? = defaultFullscreenShortcut(),
    /** Runs the Fullscreen item of [menuBar], so an app can treat it as one of its own commands. */
    runFullscreen: (toggle: () -> Unit) -> Unit = { toggle -> toggle() },
    /** Hoisted overview visibility, so an app can open the overview itself or redefine what Esc does. */
    overview: OverviewVisibility? = null,
    windowHost: @Composable (
        onCloseRequest: () -> Unit,
        state: WindowState,
        title: String,
        content: @Composable FrameWindowScope.() -> Unit,
    ) -> Unit = { onClose, state, title, content ->
        Window(onCloseRequest = onClose, state = state, title = title, content = content)
    },
) {
    // One coordinator/exporter pair for the app's lifetime: the storyboard is rebuilt on every
    // override or theme change, and a new coordinator would drop a running export's status and
    // re-enable the menu.
    val exportCoordinator = remember { ExportCoordinator() }
    SideEffect { exportCoordinator.observer = exportObserver }
    val pdfExporter = remember(exportCoordinator) { StoryboardPdfExporter(exportCoordinator) }
    val imageExporter = remember(exportCoordinator) { StoryboardImageExporter(exportCoordinator) }
    val latestHoldDuration by rememberUpdatedState(holdDurationForState)
    val videoExporter = remember(exportCoordinator, holdDurationForState != null) {
        StoryboardVideoExporter(
            coordinator = exportCoordinator,
            holdDurationForState = if (holdDurationForState != null) {
                { idx -> latestHoldDuration?.invoke(idx) ?: kotlin.time.Duration.ZERO }
            } else {
                null
            },
        )
    }
    val exportScope = rememberCoroutineScope()
    val latestStoryboard by rememberUpdatedState(animatic.storyboard)
    val latestPdfProvider by rememberUpdatedState(pdfExportStoryboardProvider)
    val latestVideoProvider by rememberUpdatedState(videoExportStoryboardProvider)
    val exportActions = remember(exportCoordinator, pdfExporter, videoExporter, imageExporter) {
        DesktopExportActions(
            isExporting = { exportCoordinator.isExporting },
            exportPdf = {
                if (!exportCoordinator.isExporting) {
                    exportScope.launch { pdfExporter.export(latestPdfProvider?.invoke() ?: latestStoryboard) }
                }
            },
            exportVideo = {
                if (!exportCoordinator.isExporting) {
                    exportScope.launch { videoExporter.export(latestVideoProvider?.invoke() ?: latestStoryboard) }
                }
            },
            exportImage = { frame, suggestedName ->
                if (!exportCoordinator.isExporting) {
                    exportScope.launch {
                        imageExporter.export(latestPdfProvider?.invoke() ?: latestStoryboard, frame, suggestedName)
                    }
                }
            },
            cancelExport = { exportCoordinator.cancel() },
        )
    }
    SideEffect { onRegisterExportActions?.invoke(exportActions) }

    val storyWindowState = rememberWindowState(
        path = rememberWindowStatePath("Story"),
        format = Json,
        defaultSize = DefaultStoryWindowSize,
        persist = true,
        placeIsTemporary = isShownToAudience,
    )
    var storyWindow by remember { mutableStateOf<ComposeWindow?>(null) }
    val latestRunFullscreen by rememberUpdatedState(runFullscreen)
    val overviewVisibility = overview ?: rememberOverviewVisibility()

    @Composable
    fun FrameWindowScope.Toolbar() {
        if (menuBar != null) {
            val storyboard = animatic.storyboard
            val items = remember(storyboard, storyWindowState, storyWindow, overviewVisibility, fullscreenShortcut) {
                EaselMenuItems { includeOverview ->
                    DesktopMenuItems(
                        storyboard,
                        storyWindowState,
                        storyWindow,
                        overviewVisibility.takeIf { includeOverview },
                        fullscreenShortcut,
                        runFullscreen = { toggle -> latestRunFullscreen(toggle) },
                    )
                }
            }
            MenuBar { menuBar(items) }
        } else MenuBar {
            leadingMenus()
            DesktopMenu(animatic.storyboard, storyWindowState, storyWindow, overviewVisibility, fullscreenShortcut)
            ExportMenu(
                coordinator = exportCoordinator,
                pdfExporter = pdfExporter,
                videoExporter = videoExporter,
                storyboard = animatic.storyboard,
                pdfStoryboardProvider = pdfExportStoryboardProvider,
                videoStoryboardProvider = videoExportStoryboardProvider,
            )
            for (window in windows) {
                key(window.name) {
                    Menu(window.name) {
                        with(window) { Menu() }
                    }
                }
            }
        }
    }

    if (storyWindowState == null) {
        // Need a window to keep the application from closing.
        // TODO splash screen?
        Window(onCloseRequest = ::exitApplication, visible = false) {}
        return
    }

    OpenInsideScreen(storyWindowState)
    windowHost(
        onCloseRequest,
        storyWindowState,
        "${animatic.storyboard.title} - Story",
    ) {
        SideEffect {
            // The menus read this window; keep it once the frame is applied, not while composing.
            storyWindow = window
            if (window.minimumSize != StoryWindowMinimumSize) {
                window.minimumSize = StoryWindowMinimumSize
            }
        }

        Toolbar()

        val decorator = remember(windows) {
            windows.fold(ContentDecorator.None) { acc, sidecar -> acc + sidecar.decorator }
        }

        CompositionLocalProvider(
            LocalPresentingFullscreen provides
                rememberSettledFullscreen(storyWindowState.placement == WindowPlacement.Fullscreen),
            LocalOverviewOpen provides overviewVisibility.isVisible,
        ) {
            Box(
                Modifier.fillMaxSize()
                    .hidePointerWhenIdle(enabled = storyWindowState.placement == WindowPlacement.Fullscreen),
                propagateMinConstraints = true,
            ) {
                decorator.decorate {
                    EaselOverview(
                        animatic = animatic,
                        visibility = overviewVisibility,
                        previewStoryboard = overviewStoryboard,
                    ) {
                        EaselOverlay(
                            overlay = {
                                // Only display overlay navigation when *not* fullscreen.
                                if (storyWindowState.placement != WindowPlacement.Fullscreen) {
                                    overlay()
                                }
                            }
                        ) {
                            Easel(animatic)
                        }
                    }
                }
            }
        }

        ExportStatusPopup(exportCoordinator, isShownToAudience)
    }

    for (easelWindow in windows) {
        key(easelWindow.name) {
            // Never-opened windows do not write `.storyboard/<name>.json`; they persist once shown.
            val state = rememberWindowState(
                fileName = easelWindow.name,
                defaultSize = easelWindow.initialSize,
                persist = easelWindow.visible,
            )
            if (state != null && easelWindow.visible) {
                if (easelWindow.opensBesideStory) {
                    OpenBesideStory(state, easelWindow.minimumSize) { storyWindow?.storyPlace() }
                }
                OpenInsideScreen(state)
                OpenOnConnectedScreens(state)
                windowHost(
                    { easelWindow.visible = false },
                    state,
                    "${animatic.storyboard.title} - ${easelWindow.name}",
                ) {
                    SideEffect {
                        easelWindow.minimumSize?.let { min ->
                            val dim = Dimension(min.width.value.roundToInt(), min.height.value.roundToInt())
                            if (window.minimumSize != dim) {
                                window.minimumSize = dim
                            }
                        }
                    }
                    Toolbar()
                    easelWindow.Content()
                }
            }
        }
    }
}

/** How long content keeps its full screen layout after a macOS full screen exit (its animation takes ~0.5-0.7 s). */
internal const val FULLSCREEN_EXIT_LAYOUT_DELAY_MS: Long = 800L

private val isMacOsHost: Boolean = System.getProperty("os.name").orEmpty().contains("mac", ignoreCase = true)

/**
 * [fullscreen], but on macOS it stays `true` for [FULLSCREEN_EXIT_LAYOUT_DELAY_MS] after a full screen
 * exit. macOS animates the exit by cross-fading a snapshot of the window, so content that switches
 * to its windowed layout (for example, authoring chrome) before the snapshot shows twice for a few
 * frames. The exit is detected in the same frame, so the windowed layout never flashes in first.
 */
@Composable
internal fun rememberSettledFullscreen(fullscreen: Boolean): Boolean {
    val last = remember { booleanArrayOf(fullscreen) }
    val leaving = remember(fullscreen) {
        val exiting = last[0] && !fullscreen && isMacOsHost
        last[0] = fullscreen
        exiting
    }
    var settled by remember(fullscreen) { mutableStateOf(false) }
    if (leaving) {
        LaunchedEffect(fullscreen) {
            kotlinx.coroutines.delay(FULLSCREEN_EXIT_LAYOUT_DELAY_MS)
            settled = true
        }
    }
    return fullscreen || (leaving && !settled)
}
