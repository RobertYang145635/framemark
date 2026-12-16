package com.framemark.native.workflow

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.framemark.native.library.LibraryCard
import com.framemark.native.product.BatchJob
import com.framemark.native.product.BatchJobError
import com.framemark.native.product.BatchJobStatus
import com.framemark.native.product.BatchQueue
import com.framemark.native.product.ExportSettings
import com.framemark.native.product.ExportSizeMode
import com.framemark.native.product.PhotoDesign
import com.framemark.native.product.ProductFileSystem
import com.framemark.native.product.Project
import com.framemark.native.product.SessionStore
import com.framemark.native.product.StoreResult
import com.framemark.native.product.SubmitOutcome
import com.framemark.native.product.ProjectWatermarkSpec
import com.framemark.native.product.toDesignSnapshot
import com.framemark.native.product.toOverlaySpec
import com.framemark.native.theme.FmPalette
import com.framemark.native.theme.FmRadii
import com.framemark.native.theme.FmSpacing
import com.framemark.native.theme.FmType
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import com.framemark.native.product.FmLog
import com.framemark.native.product.NoticeText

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
    val cardId: String,
    val cardName: String,
    val styleId: String?,
    val design: DesignSnapshot,
    val overlay: OverlaySpec?,
    val settings: ExportSettings,
    val status: String,
    val error: String?,
    val outputName: String?,
    val attempts: Int,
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

/**
 * An already-existing photo the 「按照片批量」 entry cannot export because it has no
 * border of its own (M01 rule 1). Its real list position is kept so a pre-flight can
 * name it without renumbering anything (M01 rule 3).
 */
data class UndesignedPhoto(val photoId: String, val displayName: String, val nameIndex: Int)

/**
 * The result of a pre-flight check before a batch-by-photo submit is enqueued
 * (M01 rules 1-3). Both the phone (`PhoneShell`) and the desktop (`DesktopProjectController`)
 * reach the same rule here, so the backend — not silent UI filtering — states which
 * photos have their own binding and which are 未应用边框.
 */
data class BatchPreflight(
    val designedPhotoIds: List<String>,
    val undesigned: List<UndesignedPhoto>,
) {
    val designedCount: Int get() = designedPhotoIds.size
    val undesignedCount: Int get() = undesigned.size

    /** Some but not all photos lack a border: needs an explicit 「仅导出已设计的 X 张」 choice. */
    val hasUndesigned: Boolean get() = undesigned.isNotEmpty()

    /** Nothing is exportable: create zero tasks and prompt to apply a border first. */
    val allUndesigned: Boolean get() = designedPhotoIds.isEmpty() && undesigned.isNotEmpty()

    /** The un-borded file names with their original list positions, for the prompt. */
    val undesignedSummary: String
        get() = undesigned.joinToString("、") { "「${it.displayName}」(第${it.nameIndex}张)" }
}

/** Why a pending 「仅导出已设计的 X 张」 confirmation may no longer be honoured. */
enum class BatchConfirmGate { Submit, SelectionChanged, DesignChanged }

/**
 * Re-validates a pending pre-flight confirmation against the state at click time. The
 * desktop sheet holds the confirmation in composable state, so clearing or changing the
 * selection — or an asynchronous project change landing behind it — can leave the panel
 * pointing at a set the user no longer chose. Callers must pass the click through here
 * instead of enqueueing the originally computed ids.
 */
fun batchConfirmGate(
    pendingIds: List<String>,
    currentSelection: Set<String>,
    pending: BatchPreflight,
    current: BatchPreflight,
): BatchConfirmGate = when {
    pendingIds.size != currentSelection.size || pendingIds.toSet() != currentSelection ->
        BatchConfirmGate.SelectionChanged
    current.designedPhotoIds != pending.designedPhotoIds || current.undesigned != pending.undesigned ->
        BatchConfirmGate.DesignChanged
    else -> BatchConfirmGate.Submit
}

/**
 * Splits [photoIds] into exportable (own binding) and 未应用边框 ones using **only**
 * `designs[photo.id]`. A shared / active / selected design is never lent to an existing
 * photo here — borrowing it is the P1 defect M01 rule 1 forbids. The original list
 * index is preserved so filtering cannot renumber a name (M01 rule 3).
 */
fun Project.batchPreflight(photoIds: List<String>): BatchPreflight {
    val designed = ArrayList<String>()
    val undesigned = ArrayList<UndesignedPhoto>()
    photoIds.forEach { id ->
        if (designs.containsKey(id)) {
            designed += id
        } else {
            val photo = photos.firstOrNull { it.id == id } ?: return@forEach
            undesigned += UndesignedPhoto(photo.id, photo.displayName, photos.indexOf(photo) + 1)
        }
    }
    return BatchPreflight(designed, undesigned)
}

/** Writes an embedded watermark out for the engine, once per digest. */
object PhoneOverlayFiles {
    fun pathFor(spec: ProjectWatermarkSpec): String? {
        val platform = WorkflowEnv.platform ?: return null
        val dir = platform.dataDir.trimEnd('/', '\\') + "/overlays"
        return "$dir/${spec.asset.sha256.lowercase()}.png"
    }

    fun materialize(spec: ProjectWatermarkSpec): String? {
        val platform = WorkflowEnv.platform ?: return null
        val path = pathFor(spec) ?: return null
        if (platform.exists(path) && platform.fileSize(path) == spec.asset.byteSize.toLong()) return path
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
    private val store = SessionStore(fs)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val queueLock = Any()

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

    /** Reads the persisted queue and turns an interrupted Running back into Queued. */
    fun load(): List<BatchJob> {
        when (val result = store.loadBatch()) {
            is StoreResult.Ok -> {
                val recovered = recoverBatchQueue(result.value, WorkflowEnv.platform, clock())
                resumed = result.value.jobs.count { it.status == BatchJobStatus.Running }
                queue = recovered
                val rebuildCount = recovered.jobs.count { it.requiresRebuild && it.status == BatchJobStatus.Queued }
                if (rebuildCount > 0) {
                    error = "$rebuildCount 条旧队列任务缺少稳定序号或输出目录；请移除后重新加入，不会猜测原设置。"
                }
                if (recovered != result.value) persist()
                FmLog.info("FM_PHOTO_QUEUE_LOADED") {
                    "jobs=${recovered.jobs.size} done=${recovered.doneCount} " +
                        "failed=${recovered.failedCount} resumedRunning=$resumed"
                }
            }
            StoreResult.Missing -> FmLog.info("FM_PHOTO_QUEUE_NONE")
            is StoreResult.Failed -> {
                error = "${result.error.code} ${result.error.message}"
                FmLog.warn("FM_PHOTO_QUEUE_LOAD_FAIL") { "code=${result.error.code} msg=${result.error.message}" }
            }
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
    ): SubmitReport = synchronized(queueLock) {
        val now = clock()
        var next = queue
        val added = mutableListOf<String>()
        val duplicates = mutableListOf<String>()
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
            val job = BatchJob.forPhoto(
                id = "job-${candidate.photoId}-${now}-${added.size}",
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
            if (platform != null) next = BatchQueue(next.jobs.filterNot { old ->
                old.status == BatchJobStatus.Done && old.outputDirectory == job.outputDirectory &&
                    old.idempotencyKey == job.idempotencyKey && old.outputPath?.let(platform::exists) != true
            })
            when (val outcome = next.submit(job)) {
                is SubmitOutcome.Added -> {
                    next = outcome.queue
                    added += outcome.jobId
                }
                is SubmitOutcome.Duplicate -> duplicates += outcome.existingId
            }
        }
        queue = next
        persist()
        val report = SubmitReport(
            added = added.size,
            duplicates = duplicates.size,
            rejected = rejected.toList(),
            selected = selected,
            undesigned = undesigned,
            addedIds = added.toList(),
        )
        lastSubmit = report
        FmLog.info("FM_PHOTO_QUEUE_SUBMIT") {
            "selected=$selected added=${report.added} duplicate=${report.duplicates} " +
                "undesigned=$undesigned rejected=${report.rejected.size} total=${next.jobs.size}"
        }
        report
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
            cardId = job.design.cardId,
            cardName = card?.name ?: job.design.cardId,
            styleId = job.design.styleId ?: card?.systemStyle,
            design = job.design.toDesignSnapshot(),
            overlay = job.overlayMaterialized(),
            settings = job.exportSettings,
            status = if (job.requiresRebuild) "需重建" else job.status.label(),
            error = if (job.requiresRebuild) {
                "旧任务缺少稳定序号或输出目录；请移除后重新加入。"
            } else {
                job.error?.let { "${it.code} ${it.message}" }
            },
            outputName = job.outputPath?.substringAfterLast('/')?.substringAfterLast('\\'),
            attempts = job.attempts,
        )
    }

    /** Exports every queued job with **its own** photo, design, watermark and settings. */
    fun start() {
        if (running) return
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
                PreviewSuspension.resumeRendering()
                running = false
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
    private fun claimNext(): BatchJob? = synchronized(queueLock) {
        if (pauseRequested) return@synchronized null
        val next = queue.jobs.firstOrNull { it.status == BatchJobStatus.Queued && !it.requiresRebuild }
            ?: return@synchronized null
        queue = queue.claim(next.id, clock())
        val claimed = queue.job(next.id)
        if (claimed?.status != BatchJobStatus.Running) {
            // Something else moved the job out of Queued first: never render a photo
            // this worker did not claim.
            return@synchronized null
        }
        if (!persist()) {
            // The claim never reached the document, so the photo is still "queued" on
            // disk; hand it back in memory too and let the run stop.
            queue = queue.update(next.id) { job ->
                if (job.status == BatchJobStatus.Running) {
                    job.copy(status = BatchJobStatus.Queued, startedAt = null)
                } else {
                    job
                }
            }
            return@synchronized null
        }
        claimed
    }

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
        updateQueue { BatchQueue(it.jobs.map { job ->
            if (job.status == BatchJobStatus.Queued) job.copy(status = BatchJobStatus.Cancelled) else job
        }) }
    }

    fun retry(jobId: String) {
        if (queue.job(jobId)?.requiresRebuild == true) {
            error = "旧队列任务缺少稳定序号或输出目录；请移除后重新加入。"
            return
        }
        val before = queue
        updateQueue { it.retry(jobId) }
        if (queue == before) return
        FmLog.info("FM_PHOTO_QUEUE_RETRY") { "id=$jobId" }
        start()
    }

    private fun changeHistory(keep: (BatchJob) -> Boolean) = synchronized(queueLock) {
        val original = queue
        queue = BatchQueue(original.jobs.filter(keep))
        if (!persist()) queue = original
    }

    fun clearSettled() {
        if (running) return
        changeHistory { it.status == BatchJobStatus.Queued || it.status == BatchJobStatus.Running }
        lastSubmit = null
    }

    fun removeJob(jobId: String) {
        if (running) return
        changeHistory { it.id != jobId || it.status == BatchJobStatus.Running }
        lastSubmit = null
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
        if (job.overlay != null && job.overlayMaterialized() == null) {
            finishFailed(job.id, "FM-E-IO-003", "水印素材无法写出（${job.overlay.asset.name}）")
            return
        }
        val card = cardLookup(job.design.cardId)
        try {
            val platform = WorkflowEnv.platform
                ?: throw EngineFailure("FM-E-IO-003", "本地存储不可用")
            val expectedFingerprint = job.photoFingerprint
            if (!expectedFingerprint.isNullOrBlank() && platform.fileFingerprint(path) != expectedFingerprint) {
                throw EngineFailure("FM-E-INPUT-001", "照片内容已变化，请重新加入任务：${job.displayName}")
            }
            val result = NativeEngine.exportCard(
                cardId = job.design.cardId,
                cardName = card?.name ?: job.design.cardId,
                styleId = job.design.styleId ?: card?.systemStyle,
                settings = job.exportSettings,
                design = job.design.toDesignSnapshot(),
                overlay = job.overlayMaterialized(),
                photoPath = path,
                nameIndex = job.nameIndex ?: throw EngineFailure("FM-E-BATCH-001", "队列缺少稳定文件序号"),
                photoDisplayName = job.displayName,
                capturedAt = job.capturedAt,
                outputDirectory = job.outputDirectory,
                onOutputPrepared = { preparedPath, size, sha ->
                    persistPreparedOutput(job.id, preparedPath, size, sha, job.outputReceiptKey)
                },
            )
            // Crash window W3-12: commitExport succeeded (file on disk), Done not yet saved.
            NativeEngine.crashCheckpointBefore(platform, "beforeDone")
            updateQueue { it.complete(job.id, result.path, clock()) }
            FmLog.info("FM_PHOTO_JOB_DONE") { "id=${job.id} out=${result.path} bytes=${result.bytes}" }
        } catch (c: kotlinx.coroutines.CancellationException) {
            // Recover **this** job only. The queue now runs several photos at once, and a
            // whole-queue recover would turn a sibling worker's in-flight photo into
            // Queued/Done from this coroutine — its own worker must own that transition.
            synchronized(queueLock) {
                val recovered = recoverBatchQueue(
                    BatchQueue(queue.jobs.filter { it.id == job.id }),
                    WorkflowEnv.platform,
                    clock(),
                ).jobs.firstOrNull()
                if (recovered != null) queue = queue.update(job.id) { recovered }
                persist()
            }
            throw c
        } catch (t: Throwable) {
            val code = (t as? EngineFailure)?.code ?: "FM-E-ENGINE-002"
            val message = t.message ?: "export failed"
            finishFailed(job.id, code, message.take(300))
        }
    }

    private fun finishFailed(jobId: String, code: String, message: String) {
        updateQueue { it.fail(jobId, BatchJobError(code, message), clock()) }
        FmLog.warn("FM_PHOTO_JOB_FAIL") { "id=$jobId code=$code msg=$message" }
    }

    private fun updateQueue(transform: (BatchQueue) -> BatchQueue): Boolean = synchronized(queueLock) {
        queue = transform(queue)
        persist()
    }

    private fun persistPreparedOutput(
        jobId: String,
        path: String,
        size: Long,
        sha256: String,
        expectedReceiptKey: String,
    ): Boolean = synchronized(queueLock) {
        val before = queue
        val current = before.job(jobId) ?: return@synchronized false
        if (current.status != BatchJobStatus.Running || current.outputReceiptKey != expectedReceiptKey) {
            return@synchronized false
        }
        val next = before.update(jobId) { running ->
            running.copy(
                preparedOutputPath = path,
                preparedOutputBytes = size,
                preparedOutputSha256 = sha256,
                preparedInputKey = running.outputReceiptKey,
            )
        }
        if (next == before) return@synchronized false
        queue = next
        if (persist()) true else {
            queue = before
            false
        }
    }

    private fun persist(): Boolean =
        when (val result = store.saveBatch(queue)) {
            is StoreResult.Ok -> true
            is StoreResult.Failed -> {
                pauseRequested = true
                error = "${result.error.code} ${result.error.message}"
                FmLog.warn("FM_PHOTO_QUEUE_SAVE_FAIL") { "code=${result.error.code} msg=${result.error.message}" }
                false
            }
            StoreResult.Missing -> false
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
    val file = PhoneOverlayFiles.materialize(spec) ?: return null
    val aspect = if (spec.photoAspect.isFinite() && spec.photoAspect > 0.01f) {
        spec.photoAspect
    } else {
        PreviewGeometry.aspectOf(design.cardId) ?: 1.5f
    }
    return spec.toOverlaySpec(file, aspect)
}

/**
 * Queue result for the UI: how many landed, how many were already there, what was refused.
 *
 * [selected] and [undesigned] make the press self-reconciling without the caller having to
 * remember the pre-flight: selected == added + undesigned + duplicates + rejected.size.
 * [addedIds] lets the panel split *these* jobs by status instead of counting the whole queue.
 */
data class SubmitReport(
    val added: Int,
    val duplicates: Int,
    val rejected: List<Pair<String, String>>,
    val selected: Int = added + duplicates + rejected.size,
    val undesigned: Int = 0,
    val addedIds: List<String> = emptyList(),
) {
    /** True when every photo of the selection is accounted for exactly once. */
    val reconciled: Boolean get() = selected == added + undesigned + duplicates + rejected.size
}

// ---------------------------------------------------------------------------
// Surface
// ---------------------------------------------------------------------------

/**
 * 原尺寸 or a long edge, in the words the export sheet uses.
 *
 * 默认档是「原尺寸」，`longEdge` 那时是 null；早先这里按 `sizeMode` 分支却直接印
 * `settings.longEdge`，页脚于是出现「长边 null」。现在与 `PhoneExportOptions`
 * 同一句：`effectiveLongEdge` 为空就是原尺寸（长边档没填数时引擎也不缩放）。
 */
internal fun sizeLabel(settings: ExportSettings): String =
    settings.effectiveLongEdge?.let { "长边 $it px" } ?: "原尺寸"

/**
 * Batch export by photo: every row is one queued job with its own photo, border
 * design and watermark. The rows come from the persisted queue, so opening this
 * sheet after a restart shows the same jobs with the same statuses.
 */
@Composable
fun PhotoBatchScreen(
    queue: PhonePhotoBatchQueue,
    settings: ExportSettings,
    onClose: () -> Unit,
    onAddPhotos: () -> Unit = {},
) {
    val rows = queue.rows()
    val canStart = !queue.running && queue.runnableCount > 0

    Column(modifier = Modifier.fillMaxSize().padding(FmSpacing.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("批量导出 · 按照片", style = FmType.titleMedium, color = FmPalette.onSurface)
                Text(
                    text = "每张照片保留各自的设计。移除任务不会删除原图或已导出的照片。",
                    style = FmType.labelSmall,
                    color = FmPalette.onSurfaceMuted,
                )
            }
            Text(
                text = "关闭",
                style = FmType.labelMedium,
                color = FmPalette.onSurfaceSecondary,
                modifier = Modifier
                    .clip(RoundedCornerShape(FmRadii.pill))
                    .background(FmPalette.surfaceMuted)
                    .clickable(onClick = onClose)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(FmSpacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = buildString {
                    append("完成 ${queue.doneCount} · 待导出 ${queue.pendingCount} · 失败 ${queue.failedCount}")
                    // Cancelled jobs are neither done nor failed; hiding them would make
                    // the queue totals silently disagree with the row list.
                    if (queue.cancelledCount > 0) append(" · 已取消 ${queue.cancelledCount}")
                },
                style = FmType.labelMedium,
                color = FmPalette.onSurfaceSecondary,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (queue.running) "导出中…" else "开始导出",
                style = FmType.labelMedium,
                color = if (canStart) FmPalette.onPrimary else FmPalette.onSurfaceMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(FmRadii.pill))
                    .background(if (canStart) FmPalette.primary else FmPalette.surfaceMuted)
                    .clickable(enabled = canStart) { queue.start() }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (!queue.running && queue.doneCount + queue.failedCount + queue.cancelledCount > 0) {
            GhostButton("清除已结束记录（保留文件）", { queue.clearSettled() }, enabled = true)
        }
        queue.lastSubmit?.let { report ->
            submitFeedbackLines(
                selected = report.selected,
                added = report.added,
                undesigned = report.undesigned,
                duplicates = report.duplicates,
                rejected = report.rejected.size,
                tally = queue.tally(report),
            ).forEach { line ->
                Text(line, style = FmType.labelSmall, color = FmPalette.onSurfaceMuted)
            }
        }
        queue.error?.let { message ->
            NoticeText.human(message)?.let { text ->
                Text(text, style = FmType.labelSmall, color = FmPalette.onSurfaceSecondary)
            }
        }
        if (queue.resumed > 0) {
            Text(
                text = "上次中断的 ${queue.resumed} 个任务已回到待导出。",
                style = FmType.labelSmall,
                color = FmPalette.onSurfaceMuted,
            )
        }
        Spacer(Modifier.height(FmSpacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (queue.running) GhostButton("完成当前后暂停", { queue.pause() }, enabled = true)
            else GhostButton("加入项目照片", onAddPhotos, enabled = true)
            GhostButton("取消待导出", { queue.cancelPending() }, enabled = queue.pendingCount > 0)
        }
        Spacer(Modifier.height(FmSpacing.sm))
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (rows.isEmpty()) item {
                Text(
                    "点「加入项目照片」，可以逐张移除后再导出。",
                    style = FmType.bodyMedium, color = FmPalette.onSurfaceMuted,
                    modifier = Modifier.padding(vertical = FmSpacing.md),
                )
            }
            items(rows, key = { it.jobId }) { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(FmRadii.card))
                        .background(FmPalette.surface)
                        .border(1.dp, FmPalette.outline, RoundedCornerShape(FmRadii.card))
                        .padding(FmSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 认照片靠图不靠文件名：`1000084839.jpg` 这种名字谁也认不出是哪一张。
                    // 缩略图与照片托盘的同一个加载器（平台降采样 + 这张图自己的缓存）。
                    PhotoThumbnail(
                        path = row.photoPath,
                        modifier = Modifier.size(44.dp),
                        maxEdge = 128,
                        cornerRadius = FmRadii.tile,
                    )
                    Spacer(Modifier.width(FmSpacing.md))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(row.photoName, style = FmType.bodyMedium, color = FmPalette.onSurface)
                        Text(
                            text = row.cardName + if (row.overlay != null || row.design.layers.isNotEmpty()) " · 有水印" else " · 无水印",
                            style = FmType.labelSmall,
                            color = FmPalette.onSurfaceMuted,
                        )
                        Text(
                            text = "${sizeLabel(row.settings)} · ${row.settings.format.label}",
                            style = FmType.labelSmall,
                            color = FmPalette.onSurfaceMuted,
                        )
                        row.error?.let { message ->
                            NoticeText.human(message)?.let { text ->
                                Text(text, style = FmType.labelSmall, color = FmPalette.onSurfaceSecondary)
                            }
                        }
                    }
                    Spacer(Modifier.width(FmSpacing.sm))
                    Column(Modifier.widthIn(max = 112.dp), horizontalAlignment = Alignment.End) {
                        Text(
                            text = row.outputName ?: row.status,
                            overflow = TextOverflow.Ellipsis,
                            style = FmType.labelSmall,
                            color = if (row.status == "失败") FmPalette.onSurfaceSecondary else FmPalette.onSurfaceMuted,
                            maxLines = 2,
                        )
                        if (row.status == "失败") {
                            Text(
                                text = "重试",
                                style = FmType.labelMedium,
                                color = FmPalette.onSurface,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(FmRadii.pill))
                                    .background(FmPalette.surfaceMuted)
                                    .clickable { queue.retry(row.jobId) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        if (!queue.running) {
                            Text(
                                text = "移除",
                                style = FmType.labelMedium,
                                color = FmPalette.onSurfaceSecondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(FmRadii.pill))
                                    .background(FmPalette.surfaceMuted)
                                    .clickable { queue.removeJob(row.jobId) }
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(FmSpacing.sm))
        Text(
            text = "当前编辑的导出设置：${settings.format.label} · ${sizeLabel(settings)}",
            style = FmType.labelSmall,
            color = FmPalette.onSurfaceMuted,
        )
    }
}
