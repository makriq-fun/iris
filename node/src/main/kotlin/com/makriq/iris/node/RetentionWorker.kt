package com.makriq.iris.node

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.io.File

/**
 * Periodically prunes recordings and event snapshots exceeding `retentionDays` or `maxGb`.
 */
class RetentionWorker(
    private val config: StorageConfig,
    private val db: NodeDatabase,
) {
    private val log = LoggerFactory.getLogger(RetentionWorker::class.java)
    private val dataDir = File(config.dir)

    fun start(scope: CoroutineScope): Job = scope.launch(Dispatchers.IO) {
        while (isActive) {
            runCatching { pruneOnce() }
                .onFailure { log.warn("Retention pass failed: {}", it.message) }
            delay(PRUNE_INTERVAL_MS)
        }
    }

    fun pruneOnce(nowMs: Long = System.currentTimeMillis()) {
        val retentionCutoffMs = if (config.retentionDays > 0) {
            nowMs - config.retentionDays * 86_400_000L
        } else {
            0L
        }
        val maxBytes = config.maxBytes
        var stats = db.storageStats()
        var deletedRecordings = 0

        // 1. Delete recordings older than retentionDays or while total size exceeds maxBytes.
        while (true) {
            val batch = db.listOldestRecordings(limit = 200)
            if (batch.isEmpty()) break
            var anyRemovedInBatch = false
            for (row in batch) {
                val expired = retentionCutoffMs > 0L && row.startEpochMs < retentionCutoffMs
                val overQuota = stats.totalRecordingBytes > maxBytes
                if (!expired && !overQuota) break
                val file = File(dataDir, row.filePath)
                runCatching { if (file.exists()) file.delete() }
                cleanupEmptyParents(file.parentFile, stopAt = File(dataDir, "recordings"))
                db.deleteRecording(row.id)
                stats = stats.copy(
                    recordingCount = (stats.recordingCount - 1).coerceAtLeast(0),
                    totalRecordingBytes = (stats.totalRecordingBytes - row.sizeBytes).coerceAtLeast(0L),
                )
                deletedRecordings++
                anyRemovedInBatch = true
            }
            if (!anyRemovedInBatch) break
        }

        // 2. Delete expired events & local detections along with their JPEG snapshots.
        var deletedEvents = 0
        var deletedDetections = 0
        if (retentionCutoffMs > 0L) {
            while (true) {
                val oldEvents = db.listEventsOlderThan(retentionCutoffMs, limit = 200)
                if (oldEvents.isEmpty()) break
                for (ev in oldEvents) {
                    if (ev.imagePath.isNotBlank()) {
                        val imgFile = File(dataDir, ev.imagePath)
                        runCatching { if (imgFile.exists()) imgFile.delete() }
                    }
                    db.deleteEvent(ev.id)
                    deletedEvents++
                }
            }
            while (true) {
                val oldDetections = db.listLocalDetectionsOlderThan(retentionCutoffMs, limit = 200)
                if (oldDetections.isEmpty()) break
                for (det in oldDetections) {
                    if (det.imagePath.isNotBlank()) {
                        val imgFile = File(dataDir, det.imagePath)
                        runCatching { if (imgFile.exists()) imgFile.delete() }
                    }
                    db.deleteLocalDetection(det.id)
                    deletedDetections++
                }
            }
        }

        // 3. Remove orphaned temp muxer files older than 6 hours (crash leftovers).
        val tmpDir = File(dataDir, "tmp")
        var deletedTmp = 0
        if (tmpDir.isDirectory) {
            tmpDir.listFiles()?.forEach { file ->
                if (file.isFile && (nowMs - file.lastModified()) >= ORPHAN_TMP_MAX_AGE_MS) {
                    if (runCatching { file.delete() }.getOrDefault(false)) deletedTmp++
                }
            }
        }

        if (deletedRecordings > 0 || deletedEvents > 0 || deletedDetections > 0 || deletedTmp > 0) {
            log.info(
                "Retention pruned {} recordings, {} events, {} local detections, {} stale temp files (used={} MB / {} MB)",
                deletedRecordings,
                deletedEvents,
                deletedDetections,
                deletedTmp,
                stats.totalRecordingBytes / (1024 * 1024),
                maxBytes / (1024 * 1024),
            )
        }
    }

    private fun cleanupEmptyParents(dir: File?, stopAt: File) {
        var current = dir
        while (current != null && current.absolutePath != stopAt.absolutePath && current.absolutePath.startsWith(stopAt.absolutePath)) {
            val list = current.listFiles()
            if (list != null && list.isEmpty()) {
                current.delete()
                current = current.parentFile
            } else {
                break
            }
        }
    }

    private companion object {
        const val PRUNE_INTERVAL_MS = 5L * 60 * 1_000
        const val ORPHAN_TMP_MAX_AGE_MS = 6L * 3_600_000L
    }
}
