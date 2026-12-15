package dev.bnorm.storyboard.easel

import org.slf4j.Logger
import org.slf4j.LoggerFactory

/**
 * The logger for easel diagnostics: window and animatic state files, and PDF export.
 *
 * Easel cannot use the app's named loggers, because the module that defines them depends on easel.
 * It logs through SLF4J instead, so the lines reach the same app log and pass the same redaction.
 * Log paths and exception summaries only. Never log slide text, speaker notes, or file contents.
 */
internal val EaselLog: Logger = LoggerFactory.getLogger("dev.bnorm.storyboard.easel.Easel")
