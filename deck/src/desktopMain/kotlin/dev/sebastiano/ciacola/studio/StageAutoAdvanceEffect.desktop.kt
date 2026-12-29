package dev.sebastiano.ciacola.studio

import androidx.compose.runtime.Composable
import dev.bnorm.storyboard.easel.Animatic
import dev.sebastiano.ciacola.document.RenderSession
import dev.sebastiano.ciacola.document.render.AutoAdvanceEffect
import dev.sebastiano.ciacola.presenter.PresenterController
import dev.sebastiano.ciacola.presenter.StageCurtain

/**
 * Runs the deck's timed steps (`autoAdvanceMs`) on the stage. While a curtain blanks the screen the
 * timer waits: a step would move the deck unseen, and moving the deck also lifts the curtain. It also
 * waits while the speaker writes a note: a step would close the editor, and the next letters would then
 * be shortcuts that control the show. And it waits while the Overview covers the stage: nobody would see
 * the step, and the Overview's selection would move by itself while the speaker looks for a slide.
 *
 * They do not run while Studio's timeline drives the stage ([StudioWorkspaceController.isStudioOnStage]).
 */
@Composable
internal fun StageAutoAdvanceEffect(
    animatic: Animatic,
    session: RenderSession,
    presenter: () -> PresenterController?,
    workspace: StudioWorkspaceController,
    isScrubbing: Boolean,
) {
    val controller = presenter()
    val curtain = controller?.curtain ?: StageCurtain.None
    AutoAdvanceEffect(
        animatic = animatic,
        session = session,
        enabled = !workspace.isStudioOnStage,
        isScrubbing = isScrubbing,
        isHeld = curtain != StageCurtain.None || controller?.isEditingNotes == true || workspace.isStageCoveredByOverview,
    )
}
