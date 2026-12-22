@file:OptIn(org.jetbrains.jewel.foundation.ExperimentalJewelApi::class)

package dev.sebastiano.ciacola.qa

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.ApplicationScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.rememberWindowState
import dev.bnorm.storyboard.ContentDecorator
import dev.bnorm.storyboard.Storyboard
import dev.bnorm.storyboard.easel.Animatic
import dev.bnorm.storyboard.easel.Easel
import dev.bnorm.storyboard.easel.EaselWindow
import dev.bnorm.storyboard.easel.LocalOverviewOpen
import dev.bnorm.storyboard.easel.overlay.EaselOverlay
import dev.bnorm.storyboard.easel.overlay.OverlayNavigation
import dev.bnorm.storyboard.easel.overview.EaselOverview
import dev.bnorm.storyboard.easel.overview.LocalOverviewChromeStyle
import dev.bnorm.storyboard.easel.overview.OverviewVisibility
import dev.sebastiano.ciacola.document.DeckDocument
import dev.sebastiano.ciacola.presenter.PresenterWindow
import dev.sebastiano.ciacola.review.SlideReviewWindow
import dev.sebastiano.ciacola.studio.rememberOverviewSlideProviders
import dev.sebastiano.ciacola.studio.rememberStudioOverviewChromeStyle
import dev.sebastiano.ciacola.timeline.DocumentTimelineWindow
import dev.sebastiano.ciacola.ui.shortcut.StudioKeymap
import dev.sebastiano.ciacola.ui.shortcut.StudioShortcutRoot
import dev.sebastiano.ciacola.ui.shortcut.rememberStudioShortcutHost

/**
 * The windows of the QA Studio application: the Story window, and the detached Timeline, Review,
 * Presenter and side windows (Deck Theme and Issues) while they are visible. Each window but the side
 * windows records itself in [refs] for [QaStudio]. As in the app, each one has its own shortcut host.
 *
 * It is not restartable, so its state reads recompose its caller, as they did when this code was
 * written inline there.
 */
@Composable
@NonRestartableComposable
internal fun ApplicationScope.QaStudioWindows(
    options: QaStudioLaunchOptions,
    refs: QaStudioHostRefs,
    animatic: Animatic,
    committedOverviewDoc: () -> DeckDocument,
    fullDecorator: ContentDecorator,
    overviewStoryboard: Storyboard,
    overviewVisibility: OverviewVisibility,
    studioWindow: DocumentTimelineWindow,
    slideReviewWindow: SlideReviewWindow,
    presenterWindow: PresenterWindow,
    sideWindows: List<EaselWindow>,
    keymap: StudioKeymap,
) {
    with(options) {
        with(refs) {
            QaStoryWindow(
                nativePopups = nativePopups,
                onCloseRequest = ::exitApplication,
                title = "${animatic.storyboard.title} - Story",
                state = rememberWindowState(position = windowPosition, size = windowSize),
            ) {
                window.isAutoRequestFocus = false
                uiScopeRef.set(rememberCoroutineScope())
                if (storyWindowRef.compareAndSet(null, window)) {
                    readyLatch.countDown()
                }
                val committedOverviewSlides = remember(committedOverviewDoc()) {
                    committedOverviewDoc().slides.filterNot { it.skipped }
                }
                val overviewProviders = rememberOverviewSlideProviders(committedOverviewSlides, committedOverviewDoc().slides)
                CompositionLocalProvider(
                    LocalOverviewOpen provides overviewVisibility.isVisible,
                    LocalOverviewChromeStyle provides rememberStudioOverviewChromeStyle(),
                    *overviewProviders.localValues(),
                ) {
                    StudioShortcutRoot(rememberStudioShortcutHost(keymap)) {
                        fullDecorator.decorate {
                            EaselOverview(
                                animatic = animatic,
                                visibility = overviewVisibility,
                                slideTitle = overviewProviders.titleProvider,
                                previewStoryboard = overviewStoryboard,
                            ) {
                                if (includeOverlayNavigation) {
                                    EaselOverlay(overlay = { OverlayNavigation(animatic) }) {
                                        Easel(animatic)
                                    }
                                } else {
                                    Easel(animatic)
                                }
                            }
                        }
                        storyWindowOverlay?.invoke(window)
                    }
                }
            }

            if (studioWindow.visible) {
                Window(
                    onCloseRequest = { studioWindow.visible = false },
                    title = "Ciacola - Timeline",
                    state = rememberWindowState(
                        position = detachedWindowPosition,
                        size = detachedWindowSize,
                    ),
                ) {
                    window.isAutoRequestFocus = false
                    DisposableEffect(window) {
                        detachedTimelineWindowRef.set(window)
                        detachedReadyLatch.countDown()
                        onDispose { detachedTimelineWindowRef.compareAndSet(window, null) }
                    }
                    StudioShortcutRoot(rememberStudioShortcutHost(keymap)) { studioWindow.Content() }
                }
            }

            if (slideReviewWindow.visible) {
                Window(
                    onCloseRequest = { slideReviewWindow.visible = false },
                    title = "Ciacola - Review",
                    state = rememberWindowState(
                        position = WindowPosition(940.dp, 80.dp),
                        size = DpSize(460.dp, 680.dp),
                    ),
                ) {
                    window.isAutoRequestFocus = false
                    DisposableEffect(window) {
                        reviewPanelWindowRef.set(window)
                        onDispose { reviewPanelWindowRef.compareAndSet(window, null) }
                    }
                    StudioShortcutRoot(rememberStudioShortcutHost(keymap)) { slideReviewWindow.Content() }
                }
            }

            for (sideWindow in sideWindows) {
                key(sideWindow.name) {
                    if (sideWindow.visible) {
                        Window(
                            onCloseRequest = { sideWindow.visible = false },
                            title = "Ciacola - ${sideWindow.name}",
                            state = rememberWindowState(
                                position = WindowPosition(180.dp, 120.dp),
                                size = sideWindow.initialSize,
                            ),
                        ) {
                            window.isAutoRequestFocus = false
                            StudioShortcutRoot(rememberStudioShortcutHost(keymap)) { sideWindow.Content() }
                        }
                    }
                }
            }

            if (presenterWindow.visible) {
                Window(
                    onCloseRequest = { presenterWindow.visible = false },
                    title = "Ciacola - Presenter",
                    state = rememberWindowState(
                        position = presenterWindowPosition,
                        size = presenterWindowSize,
                    ),
                ) {
                    window.isAutoRequestFocus = false
                    DisposableEffect(window) {
                        presenterComposeWindowRef.set(window)
                        onDispose { presenterComposeWindowRef.compareAndSet(window, null) }
                    }
                    StudioShortcutRoot(rememberStudioShortcutHost(keymap)) {
                        presenterWindow.Content()
                        presenterWindowOverlay?.invoke(window)
                    }
                }
            }
        }
    }
}
