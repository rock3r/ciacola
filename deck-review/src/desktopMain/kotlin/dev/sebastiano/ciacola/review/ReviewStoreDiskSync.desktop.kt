package dev.sebastiano.ciacola.review

import androidx.compose.runtime.snapshots.Snapshot
import dev.sebastiano.ciacola.core.logging.CiacolaLoggers
import dev.sebastiano.ciacola.core.paths.copyDamagedStateFile
import dev.sebastiano.ciacola.core.paths.migrateLegacyStateFile
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.FileTime
import kotlin.io.path.readText

internal data class PendingDiskConfig(
    val config: ReviewConfig,
    val readAtSeq: Long,
)

internal data class TargetFileStat(
    val modified: FileTime,
    val size: Long,
    val fileKey: Any?,
) {
    companion object {
        fun readOrNull(file: Path): TargetFileStat? = try {
            if (!Files.isRegularFile(file)) return null
            val attrs = Files.readAttributes(file, BasicFileAttributes::class.java)
            TargetFileStat(attrs.lastModifiedTime(), attrs.size(), attrs.fileKey())
        } catch (_: IOException) {
            null
        }
    }
}

internal fun ReviewCommentStore.readApplicableDiskConfig(force: Boolean = false): PendingDiskConfig? {
    val startConfigSeq = synchronized(configLock) {
        if (configWriteSeq != appliedConfigWriteSeq) return null
        configWriteSeq
    }
    val diskConfig = readConfigUpdateIfChangedInternal(force = force) ?: return null
    return synchronized(configLock) {
        if (configWriteSeq == startConfigSeq && configWriteSeq == appliedConfigWriteSeq) {
            PendingDiskConfig(diskConfig, startConfigSeq)
        } else {
            null
        }
    }
}

internal fun ReviewCommentStore.isPendingDiskConfigStillValid(pending: PendingDiskConfig): Boolean =
    synchronized(configLock) {
        configWriteSeq == pending.readAtSeq && configWriteSeq == appliedConfigWriteSeq
    }

internal fun ReviewCommentStore.initializeOnIo() {
    if (closed.get()) return
    synchronized(this) {
        val pendingConfig = readApplicableDiskConfig(force = true)
        val effectiveBin = if (pendingConfig != null) {
            resolveAgentApiBinForConfig(pendingConfig.config)
        } else {
            effectiveAgentApiBin()
        }
        val binAvailable = resolvePushAvailability(effectiveBin)
        val parsedComments = readCommentsUpdateIfChangedInternal()
        val parsedClaims = readClaimsUpdateIfChangedInternal()
        warmAgentMessagePathCacheInternal(parsedComments ?: comments.toList())

        synchronized(configSnapshotLock) {
            synchronized(pushStateLock) {
                val applyConfig = pendingConfig != null && isPendingDiskConfigStillValid(pendingConfig)
                Snapshot.withMutableSnapshot {
                    if (applyConfig) {
                        applyConfigSnapshot(pendingConfig.config)
                    }
                    if (applyConfig || pendingConfig == null) {
                        pushBinAvailable = binAvailable
                    }
                    if (parsedComments != null) {
                        comments.clear()
                        comments.addAll(parsedComments)
                    }
                    if (parsedClaims != null) {
                        claimedIds.clear()
                        claimedIds.addAll(parsedClaims)
                    }
                }
            }
        }
    }
}

/** Copies settings that cannot be read before they are replaced. Throws when there is no copy. */
private fun ReviewCommentStore.keepDamagedConfigInternal() {
    val raw = ReviewQueueFile.readTextOrNull(configFile)?.takeIf { it.isNotBlank() } ?: return
    if (runCatching { json.decodeFromString<ReviewConfig>(raw) }.isSuccess) return
    copyDamagedStateFile(configFile) ?: throw IOException("Could not keep a copy of the damaged review settings")
}

internal fun ReviewCommentStore.writeConfigInternal(newConfig: ReviewConfig, expectedSeq: Long) {
    synchronized(this) {
        val isLatest = synchronized(configLock) { configWriteSeq == expectedSeq }
        if (isLatest) {
            runCatching {
                Files.createDirectories(configFile.toAbsolutePath().normalize().parent)
                keepDamagedConfigInternal()
                ReviewQueueFile.writeAtomically(configFile, json.encodeToString(newConfig) + "\n")
                lastConfigStat = TargetFileStat.readOrNull(configFile)
            }.onFailure {
                postNotice(
                    kind = ReviewNoticeKind.Failed,
                    text = agentConnectionNotSavedNotice(),
                    autoDismissMillis = STICKY_NOTICE_MILLIS,
                )
            }
        }
        synchronized(configLock) {
            if (expectedSeq > appliedConfigWriteSeq) {
                appliedConfigWriteSeq = expectedSeq
            }
        }
        val binAvailable = resolvePushAvailability(effectiveAgentApiBin())
        synchronized(pushStateLock) {
            Snapshot.withMutableSnapshot {
                pushBinAvailable = binAvailable
            }
        }
    }
}

internal fun ReviewCommentStore.readClaimsUpdateIfChangedInternal(): List<String>? {
    val stat = TargetFileStat.readOrNull(claimsFile)
    if (stat == lastClaimsStat) return null
    lastClaimsStat = stat
    val ids = if (stat == null) emptySet() else ReviewClaims.readIds(claimsFile) {}
    val sorted = ids.sorted()
    val before = claimedIds.toList()
    if (before == sorted) return null
    ReviewQueueLog.claimsChanged(before, sorted)
    return sorted
}

internal fun ReviewCommentStore.reloadClaimsInternal(): Boolean {
    val updated = readClaimsUpdateIfChangedInternal() ?: return false
    Snapshot.withMutableSnapshot {
        claimedIds.clear()
        claimedIds.addAll(updated)
    }
    return true
}

/** What a discarded comment leaves behind for Undo: the comments before it, and the claim of the agent that had it. */
internal class DiscardedFrom(val idsBefore: Set<String>, val claim: ReviewClaim?)

/**
 * Drops [ids] from the claims sidecar. Must be called inside an active queue transaction.
 *
 * Also used when a comment leaves the queue for good — resolved, deleted or cleared — because
 * a claim on a comment that no longer waits for anybody keeps the HUD counting it as being
 * with an agent for ever.
 *
 * Returns the updated sorted claim IDs if the claims file changed, or `null` if unchanged.
 */
internal fun ReviewCommentStore.releaseClaimsInternal(ids: Collection<String>): List<String>? {
    if (ids.isEmpty()) return null
    val existing = ReviewClaims.read(claimsFile) {}
    if (existing.none { it.id in ids }) return null
    val remaining = ReviewClaims.releasing(existing, ids)
    ReviewClaims.write(claimsFile, remaining)
    lastClaimsStat = TargetFileStat.readOrNull(claimsFile)
    return remaining.map { it.id }.sorted()
}

internal fun ReviewCommentStore.readCommentsUpdateIfChangedInternal(): List<SlideReviewComment>? {
    val stat = TargetFileStat.readOrNull(commentsFile)
    if (stat == null) {
        lastObservedStat = null
        return null
    }
    val hasInFlightApplying = comments.any { it.status == ReviewCommentStatus.Applying }
    if (!hasInFlightApplying && stat == lastObservedStat) {
        return null
    }
    lastObservedStat = stat
    val text = runCatching { commentsFile.readText() }.getOrNull() ?: return null
    if (text.isBlank()) return null
    val parsed = runCatching {
        json.decodeFromString<List<SlideReviewComment>>(text)
    }.getOrNull()
    if (parsed == null) {
        if (stat.size > 0L) copyDamagedStateFile(commentsFile)
        return null
    }
    val before = comments.toList()
    if (before == parsed) return null
    ReviewQueueLog.queueChanged(before, parsed)
    return parsed
}

internal fun ReviewCommentStore.reconcileFromDiskInternal(includeConfig: Boolean = true): Boolean {
    val pendingConfig = if (includeConfig) readApplicableDiskConfig() else null
    val newBinAvailable = pendingConfig?.let {
        resolvePushAvailability(resolveAgentApiBinForConfig(it.config))
    }
    val newComments = readCommentsUpdateIfChangedInternal()
    val newClaims = readClaimsUpdateIfChangedInternal()

    if (pendingConfig == null && newComments == null && newClaims == null) {
        return false
    }

    if (newComments != null) {
        warmAgentMessagePathCacheInternal(newComments)
    }

    var changed = false
    synchronized(configSnapshotLock) {
        synchronized(pushStateLock) {
            val applyConfig = pendingConfig != null && isPendingDiskConfigStillValid(pendingConfig)
            if (!applyConfig && newComments == null && newClaims == null) {
                return@synchronized
            }
            changed = true
            Snapshot.withMutableSnapshot {
                if (applyConfig) {
                    applyConfigSnapshot(pendingConfig.config)
                    if (newBinAvailable != null) {
                        pushBinAvailable = newBinAvailable
                    }
                }
                if (newComments != null) {
                    comments.clear()
                    comments.addAll(newComments)
                }
                if (newClaims != null) {
                    claimedIds.clear()
                    claimedIds.addAll(newClaims)
                }
            }
        }
    }
    return changed
}

internal fun ReviewCommentStore.reloadFromDiskInternal(): Boolean {
    val pendingConfig = readApplicableDiskConfig()
    val newBinAvailable = pendingConfig?.let {
        resolvePushAvailability(resolveAgentApiBinForConfig(it.config))
    }
    val newComments = readCommentsUpdateIfChangedInternal()
    if (pendingConfig == null && newComments == null) return false

    if (newComments != null) {
        warmAgentMessagePathCacheInternal(newComments)
    }

    // One snapshot for all updates: this runs on ioDispatcher/queueLockDispatcher, and
    // composition reading between a clear and add (or across config/comments) would observe
    // a torn state.
    synchronized(configSnapshotLock) {
        synchronized(pushStateLock) {
            val applyConfig = pendingConfig != null && isPendingDiskConfigStillValid(pendingConfig)
            if (!applyConfig && newComments == null) {
                return false
            }
            Snapshot.withMutableSnapshot {
                if (applyConfig) {
                    applyConfigSnapshot(pendingConfig.config)
                    if (newBinAvailable != null) {
                        pushBinAvailable = newBinAvailable
                    }
                }
                if (newComments != null) {
                    comments.clear()
                    comments.addAll(newComments)
                }
            }
        }
    }
    return newComments != null
}

/**
 * Commits [updated] to disk, merged against whatever is there now, releases the claims on
 * [releasedClaimIds], and publishes the comments, the claims and the optional [trashedUpdate] in
 * one atomic snapshot.
 *
 * Must be called inside an active queue transaction: it does not take the locks itself, so that
 * the caller can decide what else belongs in the same transaction — reading claims, say, which
 * has to be atomic with marking a comment `Applying` or two agents get the same note.
 *
 * Returns whether the write reached disk. When it did not, nothing changes: not the comments, not
 * the claims and not the trash. The author sees [failureNotice], which every caller has to give so
 * that a failed write is never silent.
 *
 * [releasedClaimIds] are the claims of comments that leave the queue, and [restoredClaim] is the claim
 * of a comment that comes back to it. A call uses one of the two.
 */
internal fun ReviewCommentStore.persistCommentsInternal(
    updated: List<SlideReviewComment>,
    failureNotice: Pair<String, String>,
    releasedClaimIds: Collection<String> = emptyList(),
    restoredClaim: ReviewClaim? = null,
    trashedUpdate: (() -> Unit)? = null,
): Boolean {
    val believed = comments.toList()
    var committed = updated
    val written = runCatching {
        Files.createDirectories(storyboardDir)
        val raw = ReviewQueueFile.readTextOrNull(commentsFile)?.takeIf { it.isNotBlank() }
        val onDisk = if (raw == null) {
            updated
        } else {
            runCatching { json.decodeFromString<List<SlideReviewComment>>(raw) }.getOrElse {
                // Keep a copy before replacing something we could not read, the way
                // reloadFromDiskInternal does. Overwriting an unreadable queue in silence is
                // how a recoverable mess becomes an unrecoverable one.
                // Without a copy, the write fails and the author is told.
                copyDamagedStateFile(commentsFile) ?: throw IOException("Could not keep a copy of the damaged queue")
                updated
            }
        }
        val merged = mergeOntoDisk(onDisk = onDisk, believed = believed, updated = updated)
        // Before the queue is on disk: without its claim, the next wait would hand the comment out again.
        if (restoredClaim != null) ReviewClaims.write(claimsFile, ReviewClaims.read(claimsFile) {} + restoredClaim)
        ReviewQueueFile.writeAtomically(commentsFile, json.encodeToString(merged) + "\n")
        committed = merged
        // Inside the lock: taken afterwards, a verdict committed in between would be recorded
        // as already seen, and the watcher/reconciler would never come back for it.
        lastObservedStat = TargetFileStat.readOrNull(commentsFile)
    }.isSuccess
    if (!written) {
        if (restoredClaim != null) runCatching { releaseClaimsInternal(listOf(restoredClaim.id)) }
        postNotice(kind = ReviewNoticeKind.Failed, text = failureNotice, autoDismissMillis = STICKY_NOTICE_MILLIS)
        return false
    }
    // Only after the queue is on disk: a claim dropped for a comment that is still waiting in the
    // file would make it look unclaimed to the next wait. The comments are saved by now, so a
    // claims file that cannot be written must not undo them.
    val updatedClaimedIds = try {
        if (restoredClaim != null) {
            lastClaimsStat = TargetFileStat.readOrNull(claimsFile)
            ReviewClaims.readIds(claimsFile) {}.sorted()
        } else {
            releaseClaimsInternal(releasedClaimIds)
        }
    } catch (e: IOException) {
        ReviewQueueLog.claimsNotReleased(releasedClaimIds, e)
        null
    }
    warmAgentMessagePathCacheInternal(committed)
    // Publish what was committed, not what was asked for, and publish claims/trash in the same
    // snapshot so Compose readers never observe a torn comments vs claimedIds state.
    synchronized(trashLock) {
        Snapshot.withMutableSnapshot {
            comments.clear()
            comments.addAll(committed)
            if (updatedClaimedIds != null) {
                claimedIds.clear()
                claimedIds.addAll(updatedClaimedIds)
            }
            trashedUpdate?.invoke()
        }
    }
    return true
}

internal fun ReviewCommentStore.readConfigUpdateIfChangedInternal(force: Boolean = false): ReviewConfig? {
    // One-time copy of the settings an earlier release kept in storyboardDir. An unreadable legacy
    // file is not copied, so the store keeps its current settings, as before.
    migrateLegacyStateFile(legacyConfigFile, configFile, CiacolaLoggers.Review) { raw ->
        json.decodeFromString<ReviewConfig>(raw)
        true
    }
    val stat = TargetFileStat.readOrNull(configFile)
    if (stat == null) {
        lastConfigStat = null
        return null
    }
    if (!force && stat == lastConfigStat) {
        return null
    }
    lastConfigStat = stat
    val parsed = runCatching {
        json.decodeFromString<ReviewConfig>(configFile.readText())
    }.getOrNull() ?: return null
    return if (parsed != config || force) parsed else null
}
