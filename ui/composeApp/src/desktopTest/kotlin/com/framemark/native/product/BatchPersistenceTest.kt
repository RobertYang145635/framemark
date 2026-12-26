package com.framemark.native.product

import com.framemark.native.workflow.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Random
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.assertFalse

/** Real controllers and a real temporary queue. Faults are injected only in the file adapter. */
class BatchPersistenceTest {
    private val design = PhotoDesign.base("simple-1", "simple-1")
    private fun project(n: Int): Project {
        val photos = (1..n).map { i -> PhotoRef("p$i", "/virtual/p$i.jpg", "p$i.jpg",
            widthPx = 6000, heightPx = 4000) }
        return Project(id = "review", photos = photos, activePhotoId = "p1",
            selectedCardId = design.cardId, designs = photos.associate { it.id to design })
    }
    private fun candidate() = BatchCandidate(photoId = "p1", photoPath = "/virtual/p1.jpg",
        photoFingerprint = null, displayName = "p1.jpg", design = design, card = null,
        settings = ExportSettings(), nameIndex = 1, outputDirectory = "/exports")

    private fun sandbox(block: (File, ProductFileSystem) -> Unit) {
        val root = Files.createTempDirectory("fm-arch-probe-").toFile()
        val old = WorkflowEnv.platform
        try {
            WorkflowEnv.platform = DesktopWorkflowPlatform(root.path, File(root, "exports").path)
            block(root, JvmProductFileSystem(root.path))
        } finally {
            WorkflowEnv.platform = old
            root.deleteRecursively()
        }
    }

    private val readFaults = setOf("transient-read", "future", "truncated")

    private fun queueCase(phone: Boolean, scenario: String) = sandbox { dir, disk ->
        var blockRead = scenario == "transient-read"
        val fs = object : ProductFileSystem by disk {
            override fun readBytesBounded(path: String, limitBytes: Int): ByteArray? =
                if (blockRead && path.endsWith("batch-queue.json")) null
                else disk.readBytesBounded(path, limitBytes)
            override fun writeBytes(path: String, bytes: ByteArray): Boolean =
                if (scenario == "reject-write" && path.endsWith("batch-queue.json.tmp")) false
                else disk.writeBytes(path, bytes)
        }
        val store = SessionStore(fs)
        check(store.saveProject(project(1)) is StoreResult.Ok)
        val batchFile = File(store.documentPath(DocumentKind.Batch))
        val old = BatchJob.forPhoto("old", "/virtual/old.jpg", null, "old.jpg",
            design, ExportSettings(), nameIndex = 2, outputDirectory = "/exports")
        val original = BatchCodec.encode(BatchQueue(listOf(old)))
        when (scenario) {
            "future" -> batchFile.writeText(original.replace("\"schemaVersion\":1", "\"schemaVersion\":2"))
            "truncated" -> batchFile.writeText(original.dropLast(3))
            "normal", "transient-read" -> batchFile.writeText(original)
        }
        val prior = if (batchFile.isFile) batchFile.readText() else null
        val before = store.loadBatch()
        if (scenario in listOf("future", "truncated", "transient-read")) check(before is StoreResult.Failed)
        if (scenario == "transient-read") {
            val validQueue = SessionStore(disk).loadBatch() as StoreResult.Ok
            check(validQueue.value.jobs.single().id == "old")
        }
        val result = if (phone) {
            val q = PhonePhotoBatchQueue(fs, { null }) { 9001L }
            q.load()
            blockRead = false
            if (scenario in readFaults) {
                q.removeJob("old")
                q.clearSettled()
                q.cancelPending()
                q.retry("old")
                q.start()
                assertFalse(q.running)
                assertEquals(prior, batchFile.readText())
            }
            val report = q.submit(listOf(candidate()))
            assertTrue(report.reconciled)
            if (scenario != "normal") {
                assertTrue(report.addedIds.isEmpty())
                assertEquals(1, report.rejected.size)
            }
            Triple(report.added, q.queue.jobs.size, q.error != null)
        } else {
            val c = DesktopProjectController(dir.path, store = store, clock = { 9001L })
            try {
                c.load()
                c.loadBatch()
                blockRead = false
                if (scenario in readFaults) {
                    c.removeBatchJob("old")
                    c.clearSettledBatch()
                    c.retryBatch("old")
                    c.startBatch()
                    assertFalse(c.batchRunning)
                    assertEquals(prior, batchFile.readText())
                }
                val added = c.enqueueBatch(listOf("p1"))
                val report = requireNotNull(c.batchLastSubmit)
                assertTrue(report.reconciled)
                if (scenario != "normal") {
                    assertTrue(report.addedIds.isEmpty())
                    assertEquals(1, report.rejected.size)
                }
                Triple(added, c.batchJobs.size, c.batchError != null)
            } finally {
                c.dispose()
            }
        }
        val diskQueue = SessionStore(disk).loadBatch()
        val jobs = (diskQueue as? StoreResult.Ok)?.value?.jobs.orEmpty()
        val changed = (if (batchFile.isFile) batchFile.readText() else null) != prior
        if (scenario == "normal") {
            assertEquals(Triple(1, 2, false), result)
            assertEquals(2, jobs.size)
            assertTrue(jobs.any { it.id == "old" })
        } else {
            assertEquals(Triple(0, 0, true), result)
            assertFalse(changed, "do not replace a failed load or publish a failed write")
            if (scenario == "transient-read") assertEquals("old", jobs.single().id)
        }
    }
    @Test fun phoneNormal() = queueCase(true, "normal")
    @Test fun desktopNormal() = queueCase(false, "normal")
    @Test fun phoneWriteRejected() = queueCase(true, "reject-write")
    @Test fun desktopWriteRejected() = queueCase(false, "reject-write")
    @Test fun phoneFuture() = queueCase(true, "future")
    @Test fun desktopFuture() = queueCase(false, "future")
    @Test fun phoneTruncated() = queueCase(true, "truncated")
    @Test fun desktopTruncated() = queueCase(false, "truncated")
    @Test fun phoneTransientReadFailure() = queueCase(true, "transient-read")
    @Test fun desktopTransientReadFailure() = queueCase(false, "transient-read")

    @Test fun repeatedWatermarkFitsInProjectAndQueueAndSurvivesRestart() = sandbox { _, disk ->
        val rng = Random(309)
        val bitmap = BufferedImage(512, 512, BufferedImage.TYPE_INT_ARGB)
        for (y in 0 until 512) for (x in 0 until 512) bitmap.setRGB(x,y,rng.nextInt())
        val png = ByteArrayOutputStream().also { check(ImageIO.write(bitmap, "png", it)) }.toByteArray()
        val spec = ProjectWatermarkSpec(WatermarkAsset.create("review.png", "image/png", 512, 512, png))
        val store = SessionStore(disk)
        for (n in listOf(1, 37, 38, 100)) {
            val p = project(n).applyWatermarkToAll(spec) { it.watermarkAspect() }
            val q = BatchQueue(p.photos.mapIndexed { i, photo ->
                BatchJob.forPhoto("task-$i", photo.path, null, photo.displayName, p.designs.getValue(photo.id),
                    p.exportSettings, nameIndex = i + 1, outputDirectory = "/exports")
            })
            val start = System.nanoTime()
            assertTrue(store.saveProject(p) is StoreResult.Ok)
            assertTrue(store.saveBatch(q) is StoreResult.Ok)
            val saved = System.nanoTime()
            val reopened = SessionStore(disk)
            assertEquals(p, (reopened.loadProject() as StoreResult.Ok).value)
            assertEquals(q, (reopened.loadBatch() as StoreResult.Ok).value)
            val loaded = System.nanoTime()
            println("resize-sample n=$n writeMs=${(saved - start) / 1_000_000} readMs=${(loaded - saved) / 1_000_000}")
            for (kind in listOf(DocumentKind.Project, DocumentKind.Batch)) {
                val len = disk.fileSize(reopened.documentPath(kind))
                assertTrue(len in png.size.toLong()..(2L * png.size), "$kind repeated the same image ($len bytes)")
                println("$n photos, one " + png.size + "-byte PNG, " + kind + " document bytes=" + len)
            }
        }
    }
}
