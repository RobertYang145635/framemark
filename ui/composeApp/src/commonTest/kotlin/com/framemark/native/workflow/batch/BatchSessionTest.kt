package com.framemark.native.workflow.batch

import com.framemark.native.product.BatchJob
import com.framemark.native.product.BatchJobStatus
import com.framemark.native.product.BatchQueue
import com.framemark.native.product.ExportSettings
import com.framemark.native.product.FakeFs
import com.framemark.native.product.GalleryStatus
import com.framemark.native.product.PhotoDesign
import com.framemark.native.product.SessionStore
import com.framemark.native.product.ok
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BatchSessionTest {
    private val disk = FakeFs()
    private val store = SessionStore(disk)
    private val snapshots = mutableListOf<BatchQueue>()
    private val messages = mutableListOf<String>()
    private fun session() = BatchSession(
        store = store,
        recover = { it.recoverAfterRestart(7L) { true } },
        publish = { snapshots += it },
        onFailure = { messages += it },
    )

    private fun job(id: String, photo: String = "p1") = BatchJob.forPhoto(
        id, "/input/$photo.jpg", null, "$photo.jpg", PhotoDesign.base("simple-1"),
        ExportSettings(), nameIndex = 1, outputDirectory = "/out",
    )

    @Test fun onlyExplicitReadCanLiftProtection() {
        val original = BatchQueue(listOf(job("old")))
        store.saveBatch(original).ok()
        val session = session()
        disk.unreadablePath = disk.batchPath
        assertFalse(session.load())
        disk.unreadablePath = null
        assertNull(session.claimNext(10))
        assertFalse(session.cancelPending())
        assertFalse(session.remove("old"))
        assertFalse(session.change { BatchQueue() })
        assertTrue(snapshots.isEmpty())
        assertEquals(original, store.loadBatch().ok())
        assertTrue(session.load(retryRead = true))
        assertEquals(original, snapshots.single())
        val receipt = session.submit(listOf(job("new", "p2")), 1, 0, emptyList()) { true }
        assertEquals(listOf("new"), receipt.addedIds)
        assertEquals(listOf("old", "new"), store.loadBatch().ok().jobs.map { it.id })
    }

    @Test fun reexportReplacesTheMatchingRecordInOneCommit() {
        val original = BatchQueue(listOf(job("old").copy(status = BatchJobStatus.Done, outputPath = "/out/p1.jpg")))
        store.saveBatch(original).ok()
        val session = session()
        assertTrue(session.load())
        val before = disk.renames.size
        fun submit() = session.submit(listOf(job("new")), 1, 0, emptyList(), setOf("old")) { true }
        disk.failRename = true
        val rejected = submit()
        assertTrue(rejected.reconciled)
        assertEquals(0, rejected.added)
        assertTrue(rejected.addedIds.isEmpty())
        assertEquals(original, snapshots.single())
        assertEquals(original, store.loadBatch().ok())
        disk.failRename = false
        val priorSuccesses = disk.renames.size
        assertTrue(priorSuccesses >= before)
        assertEquals(listOf("new"), submit().addedIds)
        assertEquals(priorSuccesses + 1, disk.renames.size)
        assertEquals("new", store.loadBatch().ok().jobs.single().id)
    }

    @Test fun failedClaimsAndReceiptsNeverEscapeToObservers() {
        val initial = BatchQueue(listOf(job("one")))
        store.saveBatch(initial).ok()
        val session = session()
        assertTrue(session.load())
        disk.failWritePath = disk.batchPath + ".tmp"
        assertNull(session.claimNext(1))
        assertEquals(0, snapshots.single().jobs.single().attempts)
        disk.failWritePath = null
        val running = assertNotNull(session.claimNext(2))
        disk.failWritePath = disk.batchPath + ".tmp"
        assertFalse(session.prepare(running, "/out/p1.jpg", 3, "a".repeat(64)))
        assertNull(snapshots.last().jobs.single().preparedOutputPath)
        assertEquals(snapshots.last(), store.loadBatch().ok())
        assertEquals(2, messages.size)
    }

    @Test fun committedFileWithPendingAlbumSurvivesEndOfRunWriteFailure() {
        val session = session()
        session.submit(listOf(job("a")), 1, 0, emptyList()) { false }
        val running = assertNotNull(session.claimNext(1))
        assertTrue(session.prepare(running, "/out/p1.jpg", 7, "b".repeat(64), expectsGallery = true))
        disk.failRename = true
        assertFalse(session.change { it.complete("a", "/out/p1.jpg", 2) })
        session.reconcileStoppedWorkers()
        disk.failRename = false
        assertNull(session.claimNext(3))
        assertTrue(session.load(retryRead = true))
        val done = store.loadBatch().ok().jobs.single()
        assertEquals(BatchJobStatus.Done, done.status)
        assertEquals(GalleryStatus.Unconfirmed, done.gallery.status)
        assertEquals("/out/p1.jpg", done.outputPath)
        assertEquals(1, done.attempts)
    }

    @Test fun retryIsOneDurableChangeOrNone() {
        val failed = BatchQueue(listOf(
            job("first").copy(status = BatchJobStatus.Failed),
            job("second", "p2").copy(status = BatchJobStatus.Cancelled),
            job("third", "p3").copy(status = BatchJobStatus.Done, outputPath = "/out/third.jpg"),
        ))
        store.saveBatch(failed).ok()
        val session = session()
        assertTrue(session.load())
        val ids = setOf("first", "second", "third", "unknown")
        val initialWrites = disk.renames.size
        disk.failRename = true
        assertEquals(0, session.retry(ids))
        assertEquals(failed, snapshots.single())
        assertEquals(failed, store.loadBatch().ok())
        disk.failRename = false
        assertEquals(2, session.retry(ids))
        assertEquals(initialWrites + 1, disk.renames.size)
        val persisted = store.loadBatch().ok()
        assertEquals(snapshots.last(), persisted)
        assertEquals(listOf(BatchJobStatus.Queued, BatchJobStatus.Queued, BatchJobStatus.Done),
            persisted.jobs.map { it.status })
        assertEquals(0, session.retry(ids))
        assertEquals(initialWrites + 1, disk.renames.size)
    }

    @Test fun pendingSelectionCanResumeButRejectedSubmissionCannotTriggerOtherWork() {
        val session = session()
        val first = job("initial")
        session.submit(listOf(first), 1, 0, emptyList()) { false }
        val match = session.submit(listOf(job("again")), 1, 0, emptyList()) { false }
        assertEquals(1, match.duplicates)
        assertTrue(match.hasPendingMatch)
        disk.failRename = true
        val rejected = session.submit(listOf(job("another"), job("new", "p2")), 2, 0, emptyList()) { false }
        assertEquals(0, rejected.added)
        assertFalse(rejected.hasPendingMatch)
        assertTrue(rejected.reconciled)
        assertEquals(first, store.loadBatch().ok().jobs.single())
    }
}
