package dev.sebastiano.ciacola.timeline

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import dev.sebastiano.ciacola.document.DeckDisplayNames
import dev.sebastiano.ciacola.document.NodeSpec
import dev.sebastiano.ciacola.document.SlideSpec
import dev.sebastiano.ciacola.document.TransitionType
import dev.sebastiano.ciacola.document.ZoomNavigation
import dev.sebastiano.ciacola.ui.InspectorInset
import dev.sebastiano.ciacola.ui.InspectorSection
import dev.sebastiano.ciacola.ui.InspectorEmptyState
import org.jetbrains.jewel.ui.component.DefaultButton
import org.jetbrains.jewel.ui.component.InfoText
import org.jetbrains.jewel.ui.component.Link
import org.jetbrains.jewel.ui.component.Text

/**
 * The Animate tab with nothing selected: a labelled view of the presented slide (its build steps
 * and a summary of its outgoing transition), instead of silently opening the transition editor (#175).
 */
@Composable
internal fun SlideAnimateOverview(controller: DocumentTimelineController) {
    val slideId = controller.currentPresentedSlideId
    val slide = ZoomNavigation.playedSlides(controller.store.document).firstOrNull { it.id == slideId }
    val hint = "Select an element on stage, or a Build Step, transition or track in the timeline, to edit its motion."
    if (slide == null) {
        InspectorInset { InspectorEmptyState(message = hint, testTag = "ciacola-animate-empty") }
        return
    }
    val sceneIndex = controller.currentPresentedSceneIndex
    val editable = !controller.store.isReadOnly
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        AnimateInspectorHeader(
            title = "Slide ${sceneIndex + 1}",
            caption = DeckDisplayNames.slideName(slide, controller.specimens),
            tag = "ciacola-animate-slide-header",
        )
        InspectorInset { InspectorEmptyState(message = hint, testTag = "ciacola-animate-empty") }

        InspectorSection(title = "Build Steps", testTag = "ciacola-animate-section-slide-build-steps") {
            if (slide.beats.size <= 1) {
                InspectorEmptyState(
                    message = "This slide has no Build Steps yet",
                    testTag = "ciacola-animate-slide-no-steps",
                    action = if (editable) {
                        {
                            DefaultButton(
                                onClick = { controller.insertBeat(slide.id, 1) },
                                enabled = controller.canAddBuildStep(slide.id),
                                modifier = Modifier.testTag("ciacola-animate-slide-add-step"),
                            ) { Text("Add Build Step") }
                        }
                    } else {
                        null
                    },
                )
            } else {
                val counts = buildsPerBeat(slide)
                Column(modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    for (beat in slide.beats.indices) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Link(
                                text = TimelineDisplayNames.beatLabel(beat),
                                onClick = { controller.selectBeatHeader(slide.id, beat) },
                                modifier = Modifier.testTag("ciacola-animate-slide-step-$beat"),
                            )
                            InfoText(animationCountLabel(counts[beat] ?: 0))
                        }
                    }
                }
            }
        }

        InspectorSection(title = "Transition", testTag = "ciacola-animate-section-slide-transition") {
            val outgoing = controller.snapshot.transitionHeaders.firstOrNull { it.fromSceneIndex == sceneIndex }
            if (outgoing == null) {
                InspectorEmptyState(message = "This is the last slide: it has no outgoing transition", testTag = "ciacola-animate-slide-no-transition")
            } else {
                val toSlide = controller.store.document.slides.firstOrNull { it.id == outgoing.toSlideId }
                val spec = outgoing.transitionSpec
                val summary = buildString {
                    append("→ ").append(TimelineDisplayNames.slideTitle(toSlide, outgoing.toSceneIndex, controller.specimens))
                    append(" · ").append(TimelineDisplayNames.transitionTypeName(spec.type))
                    if (spec.type != TransitionType.None) append(" · ").append(outgoing.segmentMs).append(" ms")
                }
                Link(
                    text = summary,
                    onClick = { controller.selectTransitionHeader(outgoing.fromSlideId, outgoing.toSlideId) },
                    modifier = Modifier.padding(vertical = 4.dp).testTag("ciacola-animate-slide-transition"),
                )
            }
        }
    }
}

/** How many builds each beat of [slide] starts, nested elements included. */
internal fun buildsPerBeat(slide: SlideSpec): Map<Int, Int> {
    val counts = HashMap<Int, Int>()
    fun visit(nodes: List<NodeSpec>) {
        for (node in nodes) {
            for (build in node.builds) counts[build.beat] = (counts[build.beat] ?: 0) + 1
            visit(node.children)
        }
    }
    visit(slide.nodes)
    return counts
}

private fun animationCountLabel(count: Int): String = when (count) {
    0 -> "No animations"
    1 -> "1 animation"
    else -> "$count animations"
}
