package dev.sebastiano.ciacola.qa

import dev.sebastiano.ciacola.review.ReviewAgentHeartbeat
import dev.sebastiano.ciacola.review.ReviewTargetHit
import dev.sebastiano.ciacola.review.SlideReviewComment
import dev.sebastiano.ciacola.review.agentHeartbeatFile
import dev.sebastiano.ciacola.ui.shortcut.TooltipDetailMaxWidth
import dev.sebastiano.spectre.core.AutomatorNode
import dev.sebastiano.spectre.testing.runSpectreTest
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.time.Duration
import java.time.Instant
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import org.jetbrains.skiko.toBufferedImage
import org.junit.Rule

/**
 * The App Bar's agent status in a real Studio window: its tooltip wraps instead of running across
 * the window, and a request pushed to the agent's conversation turns "seen 8 min ago" into
 * "working", with no restart.
 */
class AgentStatusPushSpectreTest {

    @get:Rule
    val qa = QaStudioRule()

    @Test
    fun aPushedRequestShowsTheAgentWorkingAndTheTooltipWraps(): Unit = runSpectreTest(timeout = 120.seconds) {
        // A stand-in for the agent command: it accepts every message, like a connected agent.
        val fakeAgent = Files.createTempFile("fake-agent", ".sh")
        Files.writeString(fakeAgent, "#!/bin/sh\nexit 0\n")
        fakeAgent.toFile().setExecutable(true)
        System.setProperty("ciacola.agentapi.bin", fakeAgent.toString())
        System.setProperty("ciacola.conversationId", "qa-conversation")
        try {
            val studio = qa.launchStudio(worker = "agent-status")
            with(studio) {
                // The reported state: the last wait ended 8 minutes ago.
                ReviewAgentHeartbeat.write(
                    reviewStore.agentHeartbeatFile,
                    Instant.now().minus(Duration.ofMinutes(8)),
                    listening = false,
                )
                awaitAgentLabel("Agent seen 8 min ago")

                val detail = hoverForTooltipDetail()
                val scale = window.graphicsConfiguration.defaultTransform.scaleX
                val maxPx = TooltipDetailMaxWidth.value * scale + 1
                val width = detail.boundsOnScreen.width * 1.0
                assertTrue(width <= maxPx, "tooltip detail is $width px wide, max $maxPx")
                // Two sentences in at most 320 dp: wrapped onto several lines.
                assertTrue(detail.boundsOnScreen.height > detail.boundsOnScreen.width / 10, "detail did not wrap")
                captureTooltip("agent-status-away-tooltip.png")
                automator.moveTo(window.x + window.width / 2, window.y + window.height / 2)

                reviewStore.submitComment(request("rc-qa-1"), dispatchImmediate = true)
                reviewStore.submitComment(request("rc-qa-2"), dispatchImmediate = true)

                awaitAgentLabel("Agent working on 2 requests")
                hoverForTooltipDetail()
                captureTooltip("agent-status-working-tooltip.png")
            }
        } finally {
            System.clearProperty("ciacola.agentapi.bin")
            System.clearProperty("ciacola.conversationId")
            Files.deleteIfExists(fakeAgent)
        }
    }

    private fun request(id: String) = SlideReviewComment(
        id = id,
        sceneIndex = 0,
        frameIndex = 0,
        sceneCount = 1,
        frameCount = 1,
        sceneTitle = "",
        stageX = 0f,
        stageY = 0f,
        target = ReviewTargetHit(kind = "Text", label = "x"),
        note = "n",
        createdAt = Instant.now().toString(),
    )

    /** The status refreshes every 5 s from disk, so this waits for the poll, never for a restart. */
    private suspend fun QaStudio.awaitAgentLabel(label: String) {
        var seen: String? = null
        runCatching {
            automator.waitUntil(description = "agent status '$label'", timeout = 15.seconds) {
                seen = automator.findOneByTestTag("ciacola-app-bar-agent")?.contentDescriptions?.joinToString(" | ")
                seen?.contains("Agent status: $label") == true
            }
        }.onFailure { throw AssertionError("expected '$label', App Bar said: $seen", it) }
    }

    private suspend fun QaStudio.hoverForTooltipDetail(): AutomatorNode {
        val dot = assertNotNull(automator.findOneByTestTag("ciacola-app-bar-agent"))
        automator.moveTo(dot)
        return automator.waitForNode(tag = "ciacola-tooltip-detail", timeout = 5.seconds)
    }

    /**
     * Captures the tooltip's own popup window by its Skia layer, never the desktop. When the popup
     * is drawn inside the Studio window instead, the window capture shows it.
     */
    private suspend fun QaStudio.captureTooltip(name: String) {
        settle()
        val image = runOnEdt {
            val bitmap = java.awt.Window.getWindows()
                .filter { it !== window && it.isShowing }
                .firstNotNullOfOrNull { findSkiaLayer(it)?.screenshot() }
                ?: return@runOnEdt null
            try {
                val raw = bitmap.toBufferedImage()
                BufferedImage(raw.width, raw.height, BufferedImage.TYPE_INT_ARGB).also { argb ->
                    argb.createGraphics().apply { drawImage(raw, 0, 0, null) }.dispose()
                }
            } finally {
                bitmap.close()
            }
        } ?: return saveScreenshot(name).let {}
        evidenceDir.mkdirs()
        ImageIO.write(image, "png", File(evidenceDir, name))
    }
}
