package com.framemark.native.workflow.batch

import com.framemark.native.product.BatchJob
import com.framemark.native.product.BatchJobStatus
import com.framemark.native.product.BatchQueue
import com.framemark.native.product.DocumentKind
import com.framemark.native.product.LegacyDocuments
import com.framemark.native.product.GalleryPublication
import com.framemark.native.product.GalleryStatus
import com.framemark.native.product.SessionStore
import com.framemark.native.product.StoreResult
import com.framemark.native.product.SubmitOutcome
import com.framemark.native.product.valueOrNull

/**
 * One writer per active photo queue. All transitions, including worker receipts, go through
 * the same lock. Rendering itself never holds it. The UI gets immutable, durable snapshots.
 * Only an explicit load may retry a failed read. A mutating command cannot unlock a document.
 */
internal class BatchSession(
    private val store: SessionStore,
    private val recover: (BatchQueue) -> BatchQueue,
    private val publish: (BatchQueue) -> Unit,
    private val onFailure: (String) -> Unit,
) {
    private enum class Access { Unloaded, Ready, Blocked }
    private var access = Access.Unloaded
    private var current = BatchQueue()
    private var failure = ""

    @Synchronized
    fun load(retryRead: Boolean = false): Boolean {
        if (access == Access.Ready) return true
        if (access == Access.Blocked && !retryRead) {
            onFailure(failure)
            return false
        }
        access = Access.Blocked
        val saved = when (val result = store.loadBatch()) {
            is StoreResult.Ok -> result.value
            StoreResult.Missing -> BatchQueue()
            is StoreResult.Failed -> return fail("${result.error.code} ${result.error.message}，原队列已保护")
        }
        val recovered = recover(saved)
        if (recovered != saved && !write(recovered)) return false
        accept(recovered)
        return true
    }

    /** The only exception to read protection is a recognized, unchanged pre-product queue. */
    @Synchronized
    fun migrateLegacy(jobs: List<BatchJob>): Boolean {
        if (access != Access.Blocked || jobs.isEmpty()) return false
        val text = store.documentText(DocumentKind.Batch).valueOrNull() ?: return false
        if (LegacyDocuments.legacyBatch(text) != jobs) return fail("旧队列已变化，请重新读取")
        val next = BatchQueue(jobs)
        if (!write(next)) return false
        val saved = store.loadBatch().valueOrNull()
        if (saved != next) return fail("批量队列迁移后重读不一致，请重新读取")
        accept(saved)
        return true
    }

    private fun fail(message: String): Boolean {
        failure = message
        onFailure(message)
        return false
    }

    private fun write(next: BatchQueue, progress: Boolean = false): Boolean = when (
        val result = if (progress) store.saveBatchProgress(next) else store.saveBatch(next)
    ) {
        is StoreResult.Ok -> true
        is StoreResult.Failed -> fail("${result.error.code} ${result.error.message}")
        StoreResult.Missing -> fail("批量队列未写入磁盘")
    }

    private fun accept(next: BatchQueue) {
        access = Access.Ready
        current = next
        publish(next)
    }

    /** Returns true only if a changed snapshot was durably committed. */
    @Synchronized
    fun change(transform: (BatchQueue) -> BatchQueue): Boolean {
        if (!load()) return false
        val next = transform(current)
        if (next == current || !write(next, progress = true)) return false
        accept(next)
        return true
    }

    @Synchronized
    fun submit(
        jobs: List<BatchJob>,
        selected: Int,
        undesigned: Int,
        rejected: List<Pair<String, String>>,
        replaceDoneIds: Set<String> = emptySet(),
        outputExists: (String) -> Boolean,
    ): SubmitReport {
        fun refused() = SubmitReport(
            added = 0, duplicates = 0,
            rejected = rejected + jobs.map { it.displayName to failure },
            selected = selected, undesigned = undesigned,
        )
        if (!load()) return refused()
        val added = mutableListOf<String>()
        var duplicates = 0
        var hasPendingMatch = false
        var next = current
        for (job in jobs) {
            // A request to re-export can only replace its own matching completed record.
            // Keep the old record if the new job is rejected or the final write fails.
            val withoutOld = BatchQueue(next.jobs.filterNot { old ->
                old.status == BatchJobStatus.Done && old.outputDirectory == job.outputDirectory &&
                    old.idempotencyKey == job.idempotencyKey &&
                    (old.id in replaceDoneIds || old.outputPath?.let(outputExists) != true)
            })
            when (val result = withoutOld.submit(job)) {
                is SubmitOutcome.Added -> {
                    next = result.queue
                    added += result.jobId
                }
                is SubmitOutcome.Duplicate -> {
                    duplicates++
                    val existing = next.job(result.existingId)
                    if (existing?.status == BatchJobStatus.Queued && !existing.requiresRebuild &&
                        existing.outputDirectory == job.outputDirectory && existing.idempotencyKey == job.idempotencyKey
                    ) hasPendingMatch = true
                }
            }
        }
        if (added.isNotEmpty()) {
            if (!write(next)) return refused()
            accept(next)
        }
        return SubmitReport(added.size, duplicates, rejected.toList(), selected, undesigned,
            added.toList(), hasPendingMatch)
    }

    @Synchronized
    fun claimNext(now: Long): BatchJob? {
        if (!load()) return null
        val job = current.jobs.firstOrNull { it.status == BatchJobStatus.Queued && !it.requiresRebuild }
            ?: return null
        return if (change { it.claim(job.id, now) }) current.job(job.id) else null
    }

    fun prepare(
        job: BatchJob, path: String, bytes: Long, sha256: String, expectsGallery: Boolean = false,
    ): Boolean = change { queue ->
        queue.update(job.id) { running ->
            if (running.status != BatchJobStatus.Running || running.outputReceiptKey != job.outputReceiptKey) {
                running
            } else {
                running.copy(
                    preparedOutputPath = path, preparedOutputBytes = bytes,
                    preparedOutputSha256 = sha256, preparedInputKey = running.outputReceiptKey,
                    gallery = if (expectsGallery) GalleryPublication(GalleryStatus.Unconfirmed) else GalleryPublication(),
                )
            }
        }
    }

    /** Persist all selected retries in a single replacement, and report only committed jobs. */
    fun retry(ids: Set<String>): Int {
        if (ids.isEmpty()) return 0
        var count = 0
        val committed = change { queue ->
            var next = queue
            for (job in queue.jobs) {
                if (job.id !in ids || job.requiresRebuild) continue
                val retried = next.retry(job.id)
                if (retried !== next) count++
                next = retried
            }
            next
        }
        return if (committed) count else 0
    }

    fun remove(id: String): Boolean = change { queue ->
        BatchQueue(queue.jobs.filterNot { it.id == id && it.status != BatchJobStatus.Running })
    }

    fun clearSettled(): Boolean = change { queue ->
        BatchQueue(queue.jobs.filter { it.status == BatchJobStatus.Queued || it.status == BatchJobStatus.Running })
    }

    fun cancelPending(): Boolean = change { queue ->
        BatchQueue(queue.jobs.map { job ->
            if (job.status == BatchJobStatus.Queued) job.copy(status = BatchJobStatus.Cancelled) else job
        })
    }

    /** If the last write failed after output commit, keep its receipt and recheck before reuse. */
    @Synchronized
    fun reconcileStoppedWorkers() {
        if (access != Access.Ready || current.jobs.none { it.status == BatchJobStatus.Running }) return
        val next = recover(current)
        if (write(next)) accept(next) else access = Access.Blocked
    }
}
