package com.framemark.native.workflow

import com.framemark.native.engine.contract.EngineFailure
import com.framemark.native.engine.contract.OverlaySpec
import com.framemark.native.workflow.batch.SubmitReport
import com.framemark.native.workflow.batch.SubmitTally
import com.framemark.native.workflow.batch.BatchSession
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.framemark.native.catalog.model.LibraryCard
import com.framemark.native.product.BatchJob
import com.framemark.native.product.BatchJobError
import com.framemark.native.product.BatchJobStatus
import com.framemark.native.product.BatchQueue
import com.framemark.native.product.ExportSettings
import com.framemark.native.product.ExportSizeMode
import com.framemark.native.product.PhotoDesign
import com.framemark.native.product.ProductFileSystem
import com.framemark.native.product.SessionStore
import com.framemark.native.product.ProjectWatermarkSpec
import com.framemark.native.engine.toDesignSnapshot
import com.framemark.native.engine.toOverlaySpec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.framemark.native.product.FmLog

/**
 * One row of the photo batch, read off the persisted queue: the photo, its own
 * border design, its own watermark and its own export settings. Nothing here is
 * mutable UI state — a row's status is the job's status, so the sheet cannot drift
 * from the queue it displays.
 */
data class PhoneBatchRow(
    val jobId: String,
    val photoName: String,
    val photoPath: String?,
    val cardName: String,
    val hasWatermark: Boolean,
    val settings: ExportSettings,
    val status: String,
    val error: String?,
    val outputName: String?,
    val retryGallery: Boolean,
)

/** Inputs the queue needs for one photo; built by the shell from `product.Project`. */
data class BatchCandidate(
    val photoId: String,
    val photoPath: String?,
    val photoFingerprint: String?,
    val displayName: String,
    val design: PhotoDesign,
    val card: LibraryCard?,
    val settings: ExportSettings,
    val nameIndex: Int = 1,
    val outputDirectory: String? = null,
    val capturedAt: String? = null,
)

/** Writes an embedded watermark out for the engine, once per digest. */
object PhoneOverlayFiles {
    fun pathFor(spec: ProjectWatermarkSpec): String? {
        val platform = WorkflowEnv.platform ?: return null
        val dir = platform.dataDir.trimEnd('/', '\\') + "/overlays"
        return "$dir/${spec.asset.sha256.lowercase()}.png"
    }

    @Synchronized
    fun materialize(spec: ProjectWatermarkSpec, verifyCache: Boolean = false): String? {
        val platform = WorkflowEnv.platform ?: return null
        val path = pathFor(spec) ?: return null
        // A retry must rebuild a damaged cache from the queued snapshot, even when
        // the truncated/replaced content happens to have exactly the expected size.
        val asset = spec.asset
        val reusable = if (verifyCache) {
            matchesCommittedFile(platform, path, asset.byteSize.toLong(), asset.sha256)
        } else {
            platform.exists(path) && platform.fileSize(path) == asset.byteSize.toLong()
        }
        if (reusable) return path
        return if (platform.writeBytes(path, spec.asset.bytes)) path else null
    }
}

/**
 * The phone's photo batch, backed by `product.BatchQueue`.
 *
 * Each job snapshots everything its output depends on — the photo path, the full
 * design, the watermark bytes and the export settings — so resuming after a kill
 * exports **that photo with that design**, not whatever the editor happens to be
 * showing (or the bundled sample). Status changes are persisted as they happen, so
 * an interrupted run continues where it stopped instead of repeating or skipping.
 *
 * A run exports several photos at a time ([batchWorkerCountForFrame]: half the
 * cores, 2..4, capped at 2 for a very large frame) because the engine renders on
 * the CPU — a serial queue used one core of eight. Parallelism changes only *when*
 * a job is claimed: the pick and the durable Running claim happen under one lock,
 * every transition still goes through [BatchQueue]'s legal-source-state guards, and
 * the queue's order, names, statuses and failure isolation stay exactly as they
 * were.
 */
class PhonePhotoBatchQueue(
    fs: ProductFileSystem,
    private val cardLookup: (String) -> LibraryCard?,
    private val clock: () -> Long = { WorkflowEnv.platform?.nowMillis() ?: 0L },
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val publishing = mutableSetOf<String>()
    private val session = BatchSession(
        store = SessionStore(fs),
        recover = { saved ->
            recoverBatchQueue(saved, WorkflowEnv.platform, clock()).also { recovered ->
                resumed = saved.jobs.indices.count { i ->
                    saved.jobs[i].status == BatchJobStatus.Running &&
                        recovered.jobs[i].status == BatchJobStatus.Queued
                }
            }
        },
        publish = { queue = it },
        onFailure = { message ->
            pauseRequested = true
            error = message
            FmLog.warn("FM_PHOTO_QUEUE_SAVE_FAIL") { message }
        },
    )

    var queue by mutableStateOf(BatchQueue())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var running by mutableStateOf(false)
        private set
    /** Counts of the most recent [submit] only; earlier queue rows never contribute. */
    var lastSubmit by mutableStateOf<SubmitReport?>(null)
        private set
    private var pauseRequested by mutableStateOf(false)
    var resumed by mutableStateOf(0)
        private set

    val pendingCount: Int get() = queue.jobs.count { it.status == BatchJobStatus.Queued }
    val runnableCount: Int get() = queue.jobs.count { it.status == BatchJobStatus.Queued && !it.requiresRebuild }
    val doneCount: Int get() = queue.doneCount
    val failedCount: Int get() = queue.failedCount
    val cancelledCount: Int get() = queue.cancelledCount

    /** Recover interrupted jobs from their receipts. Only unfinished outputs return to the queue. */
    fun load(): List<BatchJob> {
        if (running) return queue.jobs
        if (session.load(retryRead = true)) {
            val rebuild = queue.jobs.count { it.requiresRebuild && it.status == BatchJobStatus.Queued }
            error = if (rebuild > 0) "$rebuild 条旧队列任务缺少稳定序号或输出目录；请移除后重新加入，不会猜测原设置。" else null
            if (queue.jobs.isEmpty()) FmLog.info("FM_PHOTO_QUEUE_NONE")
            else FmLog.info("FM_PHOTO_QUEUE_LOADED") {
                "jobs=${queue.jobs.size} done=${queue.doneCount} failed=${queue.failedCount} resumedRunning=$resumed"
            }
        } else {
            FmLog.warn("FM_PHOTO_QUEUE_LOAD_FAIL") { error.orEmpty() }
        }
        return queue.jobs
    }

    /**
     * Queues one job per candidate. A job whose photo + design + watermark + export
     * settings already exist is not added twice ([BatchQueue.submit] dedupes on the
     * idempotency key), so pressing 开始导出 twice cannot duplicate an output.
     */
    fun submit(
        candidates: List<BatchCandidate>,
        selected: Int = candidates.size,
        undesigned: Int = 0,
    ): SubmitReport {
        val now = clock()
        val jobs = mutableListOf<BatchJob>()
        val rejected = mutableListOf<Pair<String, String>>()
        val platform = WorkflowEnv.platform
        candidates.forEach { candidate ->
            val path = candidate.photoPath
            if (path.isNullOrBlank()) {
                rejected += candidate.displayName to "没有照片路径，无法导出"
                return@forEach
            }
            val outputDirectory = candidate.outputDirectory?.takeIf { it.isNotBlank() }
                ?: platform?.exportDir?.takeIf { it.isNotBlank() }
            if (outputDirectory == null || candidate.nameIndex < 1) {
                rejected += candidate.displayName to "无法固定文件序号或输出目录，请稍后重试"
                return@forEach
            }
            jobs += BatchJob.forPhoto(
                id = "job-${candidate.photoId}-${now}-${jobs.size}",
                photoPath = path,
                photoFingerprint = candidate.photoFingerprint,
                displayName = candidate.displayName,
                capturedAt = candidate.capturedAt,
                design = candidate.design,
                exportSettings = candidate.settings,
                now = now,
                nameIndex = candidate.nameIndex,
                outputDirectory = outputDirectory,
            )
        }
        val report = session.submit(jobs, selected, undesigned, rejected) { path ->
            platform?.exists(path) ?: true
        }
        if (report.added > 0) error = null
        lastSubmit = report
        FmLog.info("FM_PHOTO_QUEUE_SUBMIT") {
            "selected=$selected added=${report.added} duplicate=${report.duplicates} " +
                "undesigned=${report.undesigned} rejected=${report.rejected.size} total=${queue.jobs.size}"
        }
        return report
    }

    fun rows(): List<PhoneBatchRow> = queue.jobs.map { job -> rowOf(job) }

    /** Status split of one submission's jobs, read from the live queue. */
    fun tally(report: SubmitReport): SubmitTally = SubmitTally.of(queue, report.addedIds)

    private fun rowOf(job: BatchJob): PhoneBatchRow {
        val card = cardLookup(job.design.cardId)
        return PhoneBatchRow(
            jobId = job.id,
            photoName = job.displayName,
            photoPath = job.photoPath,
            cardName = card?.name ?: job.design.cardId,
            hasWatermark = job.overlay != null || job.design.layers.isNotEmpty(),
            settings = job.exportSettings,
            status = if (job.requiresRebuild) "需重建" else job.status.label(),
            error = if (job.requiresRebuild) {
                "旧任务缺少稳定序号或输出目录；请移除后重新加入。"
            } else {
                job.error?.let { "${it.code} ${it.message}" }
                    ?: job.gallery.takeIf { job.status == BatchJobStatus.Done && !it.published }?.message
            },
            outputName = job.outputPath?.substringAfterLast('/')?.substringAfterLast('\\'),
            retryGallery = job.status == BatchJobStatus.Done && job.gallery.retryable,
        )
    }

    /** Exports every queued job with **its own** photo, design, watermark and settings. */
    @Synchronized
    fun start() {
        if (running || !session.load()) return
        if (queue.jobs.none { it.status == BatchJobStatus.Queued && !it.requiresRebuild }) {
            if (queue.jobs.any { it.status == BatchJobStatus.Queued && it.requiresRebuild }) {
                error = "旧队列任务缺少稳定序号或输出目录；请移除后重新加入。"
            }
            return
        }
        running = true
        pauseRequested = false
        error = null
        // The engine renders on the CPU, so a serial queue left every core but one
        // idle. Workers are bounded by the shared policy (see `BatchConcurrency.kt`):
        // half the cores, 2..4, and only 2 when one frame is very large — the memory
        // ceiling is what decides, not the queue length.
        val workers = batchWorkerCountForFrame(largestFramePixels())
        scope.launch {
            // The batch owns the CPU while it runs, so previews stand down until it
            // ends — a failure, a pause or a cancellation included (hence `finally`).
            PreviewSuspension.suspendRendering()
            try {
                runBatchWorkers(workers, next = { claimNext() }) { job -> exportJob(job) }
                if (!pauseRequested && queue.jobs.any { it.status == BatchJobStatus.Queued && it.requiresRebuild }) {
                    error = "旧队列任务缺少稳定序号或输出目录；请移除后重新加入。"
                }
            } finally {
                // Reopen previews before the run reports itself stopped, so a caller that
                // saw `running == false` can never find the gate still held.
                try {
                    session.reconcileStoppedWorkers()
                } finally {
                    PreviewSuspension.resumeRendering()
                    running = false
                }
            }
        }
    }

    /**
     * Worst-case pixel count of one frame in this run, or null when it cannot be known
     * (原尺寸 keeps the photo's own size, which the queue does not record). Drives the
     * memory cap in [batchWorkerCountForFrame].
     */
    private fun largestFramePixels(): Long? = queue.jobs.maxOfOrNull { job ->
        val settings = job.exportSettings
        val longEdge = if (settings.sizeMode == ExportSizeMode.LongEdge) settings.longEdge else null
        if (longEdge == null) Long.MAX_VALUE else longEdge.toLong() * longEdge.toLong()
    }

    /**
     * Takes the next queued job **and** durably claims it, in one critical section, so
     * two workers can never pick the same photo. Null means "this run has nothing left
     * to start": the queue is drained, the user paused, or the claim could not be
     * written (a failed persist already asked the run to stop).
     */
    private fun claimNext(): BatchJob? =
        if (pauseRequested) null else session.claimNext(clock())

    /**
     * Native encoding finishes the photos already in flight; no **new** photo is
     * started. With more than one worker that is up to `batchWorkerCount()` photos
     * rather than one, which is what 「完成当前后暂停」 now means.
     */
    fun pause() {
        pauseRequested = true
    }

    fun cancelPending() {
        pauseRequested = true
        session.cancelPending()
    }

    /** Re-publish the exact committed file. An album retry must never re-render or rename it. */
    private fun retryGallery(job: BatchJob) {
        if (!synchronized(publishing) { publishing.add(job.id) }) return
        scope.launch(Dispatchers.IO) {
            try {
                val platform = WorkflowEnv.platform
                val api = WorkflowEnv.nativeRender
                val path = job.outputPath
                if (platform == null || api == null || path == null || path != job.preparedOutputPath ||
                    !validPreparedOutput(job, platform)) {
                    error = "本地成片已变化或无法读取，未重试写入相册"
                    return@launch
                }
                val outcome = api.publishLocalOutput(path, job.gallery)
                if (session.change { current ->
                    current.update(job.id) { if (it == job) it.copy(gallery = outcome) else it }
                }) error = null
            } finally {
                synchronized(publishing) { publishing.remove(job.id) }
            }
        }
    }

    fun retry(jobId: String) {
        if (!session.load()) return
        val job = queue.job(jobId) ?: return
        if (job.status == BatchJobStatus.Done && job.gallery.retryable) {
            retryGallery(job)
            return
        }
        if (job.requiresRebuild) {
            error = "旧队列任务缺少稳定序号或输出目录；请移除后重新加入。"
            return
        }
        if (!session.change { it.retry(jobId) }) return
        FmLog.info("FM_PHOTO_QUEUE_RETRY") { "id=$jobId" }
        start()
    }

    fun clearSettled() {
        if (!running && session.clearSettled()) lastSubmit = null
    }

    fun removeJob(jobId: String) {
        if (!running && session.remove(jobId)) lastSubmit = null
    }

    /**
     * Exports one already-claimed job. The claim is what makes a job this worker's own,
     * so nothing here checks the queue again before rendering — but every transition it
     * writes still goes through [BatchQueue]'s legal-source-state guards, so a job that
     * was cancelled or removed meanwhile simply keeps its state instead of being
     * resurrected.
     */
    private suspend fun exportJob(job: BatchJob) {
        FmLog.info("FM_PHOTO_JOB_START") {
            "id=${job.id} photo=${job.photoPath ?: "<missing>"} card=${job.design.cardId} " +
                "wm=${job.overlay?.asset?.sha256?.take(8) ?: "none"} attempt=${job.attempts} " +
                "settings=${job.exportSettings.format.id}/${job.exportSettings.longEdge ?: "original"}"
        }
        val path = job.photoPath
        if (path.isNullOrBlank()) {
            finishFailed(job.id, "FM-E-INPUT-001", "队列里的这条任务没有照片路径，已跳过而不是改用示例照片")
            return
        }
        try {
            // Resolve exactly once. Failure to materialize a requested watermark must
            // never become a valid "no overlay" request.
            val overlay = job.overlayMaterialized()
            if (job.overlay != null && overlay == null) {
                finishFailed(job.id, "FM-E-IO-003", "水印素材无法写出（${job.overlay.asset.name}）")
                return
            }
            val card = cardLookup(job.design.cardId)
            val platform = WorkflowEnv.platform
                ?: throw EngineFailure("FM-E-IO-003", "本地存储不可用")
            val expectedFingerprint = job.photoFingerprint
            if (!expectedFingerprint.isNullOrBlank() && platform.fileFingerprint(path) != expectedFingerprint) {
                throw EngineFailure("FM-E-INPUT-001", "照片内容已变化，请重新加入任务：${job.displayName}")
            }
            if (overlay != null) {
                val asset = requireNotNull(job.overlay).asset
                if (!matchesCommittedFile(platform, overlay.path, asset.byteSize.toLong(), asset.sha256)) {
                    throw EngineFailure("FM-E-IO-003", "水印素材不可用，已停止导出")
                }
            }
            val result = NativeEngine.exportCard(
                cardId = job.design.cardId,
                cardName = card?.name ?: job.design.cardId,
                styleId = job.design.styleId ?: card?.systemStyle,
                settings = job.exportSettings,
                design = job.design.toDesignSnapshot(),
                overlay = overlay,
                photoPath = path,
                nameIndex = job.nameIndex ?: throw EngineFailure("FM-E-BATCH-001", "队列缺少稳定文件序号"),
                photoDisplayName = job.displayName,
                capturedAt = job.capturedAt,
                outputDirectory = job.outputDirectory,
                onOutputPrepared = { preparedPath, size, sha ->
                    session.prepare(job, preparedPath, size, sha, WorkflowEnv.nativeRender?.expectsGallery == true)
                },
            )
            // Crash window W3-12: commitExport succeeded (file on disk), Done not yet saved.
            NativeEngine.crashCheckpointBefore(platform, "beforeDone")
            if (!session.change { it.complete(job.id, result.path, clock(), result.gallery) }) return
            FmLog.info("FM_PHOTO_JOB_DONE") { "id=${job.id} out=${result.path} bytes=${result.bytes}" }
        } catch (c: kotlinx.coroutines.CancellationException) {
            // Recover **this** job only. The queue now runs several photos at once, and a
            // whole-queue recover would turn a sibling worker's in-flight photo into
            // Queued/Done from this coroutine — its own worker must own that transition.
            session.change { current ->
                current.update(job.id) { own ->
                    recoverBatchQueue(BatchQueue(listOf(own)), WorkflowEnv.platform, clock()).jobs.single()
                }
            }
            throw c
        } catch (t: Throwable) {
            val code = (t as? EngineFailure)?.code ?: "FM-E-ENGINE-002"
            val message = t.message ?: "export failed"
            finishFailed(job.id, code, message.take(300))
        }
    }

    private fun finishFailed(jobId: String, code: String, message: String) {
        session.change { it.fail(jobId, BatchJobError(code, message), clock()) }
        FmLog.warn("FM_PHOTO_JOB_FAIL") { "id=$jobId code=$code msg=$message" }
    }
}

private fun BatchJobStatus.label(): String = when (this) {
    BatchJobStatus.Queued -> "待导出"
    BatchJobStatus.Running -> "导出中"
    BatchJobStatus.Done -> "完成"
    BatchJobStatus.Failed -> "失败"
    BatchJobStatus.Cancelled -> "已取消"
}

/** The job's own watermark, written out for the engine call. */
private fun BatchJob.overlayMaterialized(): OverlaySpec? {
    val spec = overlay ?: return null
    val file = PhoneOverlayFiles.materialize(spec, verifyCache = attempts > 1) ?: return null
    val aspect = if (spec.photoAspect.isFinite() && spec.photoAspect > 0.01f) {
        spec.photoAspect
    } else {
        PreviewGeometry.aspectOf(design.cardId) ?: 1.5f
    }
    return spec.toOverlaySpec(file, aspect)
}
