package com.framemark.native.product

import com.framemark.native.engine.contract.DesignSnapshot
import com.framemark.native.engine.contract.NativeImage
import com.framemark.native.engine.contract.NativeRenderApi
import com.framemark.native.engine.contract.OverlaySpec
import com.framemark.native.engine.contract.SampleFormat
import com.framemark.native.workflow.*
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlinx.coroutines.*
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Real export coordination with a marker-writing renderer, no real pictures or gallery. */
class BatchOutputTest {
    private fun boundary(modeName: String) {
        val dir = Files.createTempDirectory("fm-export-boundary-").toFile()
        val real = DesktopWorkflowPlatform(dir.path, File(dir,"exports").path)
        val oldPlatform = WorkflowEnv.platform
        val oldEngine = WorkflowEnv.nativeRender
        val writes = AtomicInteger(0)
        val captures = java.util.concurrent.CopyOnWriteArrayList<Boolean>()
        val published = AtomicInteger(0)
        val rendersStarted = java.util.concurrent.CountDownLatch(2)
        val platform = object : WorkflowPlatform by real {
            override fun exportScratchStem(finalPath: String): String =
                if (modeName == "scratch") File(dir, "scratch/private").path else real.exportScratchStem(finalPath)

            override fun writeBytes(path: String, bytes: ByteArray): Boolean {
                if (path.replace('\\','/').contains("/overlays/")) {
                    val n = writes.incrementAndGet()
                    if (modeName == "deny" || (modeName in setOf("vanish", "repair-denied") && n > 1)) return false
                }
                return real.writeBytes(path, bytes)
            }
        }
        val engine = object : NativeRenderApi {
            override fun supports(cardId: String) = true
            override fun supportsExport(cardId: String) = true
            override suspend fun render(cardId: String, design: DesignSnapshot, mode: String,
                maxEdge: Int?, format: SampleFormat?, quality: Int?, longEdge: Int?, outputPath: String?,
                webpLossless: Boolean, overlay: OverlaySpec?, photoPath: String?, interactive: Boolean): NativeImage {
                captures.add(overlay != null && File(overlay.path).isFile)
                if (modeName == "parallel") {
                    rendersStarted.countDown()
                    check(rendersStarted.await(8, java.util.concurrent.TimeUnit.SECONDS))
                }
                val dest = requireNotNull(outputPath)
                if (modeName == "scratch") check(File(dest).parentFile == File(dir, "scratch"))
                check(platform.writeBytes(dest,"mock-export".encodeToByteArray()))
                return NativeImage(dest, 1200, 800, 1L)
            }
            override val expectsGallery = true
            override suspend fun exportCommitted(path: String, previous: GalleryPublication?): GalleryPublication {
                published.incrementAndGet()
                if (previous == null && modeName in setOf("album", "album-changed", "album-unknown")) {
                    return GalleryPublication(GalleryStatus.Failed)
                }
                if (previous == null && modeName == "album-throws") error("simulated unavailable gallery")
                return GalleryPublication(GalleryStatus.Published, "content://test/item")
            }
        }
        try {
            WorkflowEnv.platform = platform
            WorkflowEnv.nativeRender = engine
            val bmp = BufferedImage(64,64,BufferedImage.TYPE_INT_ARGB)
            bmp.setRGB(0,0,-1)
            val bytes = ByteArrayOutputStream().also { check(ImageIO.write(bmp, "png", it)) }.toByteArray()
            val mark = ProjectWatermarkSpec(WatermarkAsset.create("test.png", "image/png", 64, 64, bytes))
            val source = File(dir,"input.png").also { it.writeBytes(bytes) }
            val design = PhotoDesign.base("simple-1","simple-1").copy(overlay = mark)
            val fs = JvmProductFileSystem(dir.path)
            val queue = PhonePhotoBatchQueue(fs, { _ ->
                // card lookup is between the pre-check and NativeEngine.exportCard.
                // Exercise a disappearing file and a same-size replacement at that boundary.
                if (modeName in setOf("vanish", "corrupt", "repair", "repair-denied")) {
                    val cache = File(requireNotNull(PhoneOverlayFiles.pathFor(mark)))
                    check(cache.canonicalFile.toPath().startsWith(dir.canonicalFile.toPath()))
                    if (modeName == "vanish") check(cache.delete())
                    else cache.writeBytes(ByteArray(bytes.size))
                }
                null
            }) { 9001L }
            queue.load()
            val input = BatchCandidate(photoId="p1", photoPath=source.path, photoFingerprint=null,
                displayName=source.name, design=design, card=null, settings=ExportSettings(), nameIndex=1,
                outputDirectory=real.exportDir)
            val inputs = if (modeName == "parallel") {
                val second = File(dir, "second.png").also { it.writeBytes(bytes) }
                listOf(input, input.copy(photoId = "p2", photoPath = second.path, displayName = second.name, nameIndex = 2))
            } else listOf(input)
            check(queue.submit(inputs).added == inputs.size)
            check(queue.queue.jobs.all { it.overlay != null })
            if (modeName == "normal") {
                repeat(3) { assertTrue(queue.rows().single().hasWatermark) }
                assertEquals(0, writes.get(), "reading rows must never produce a file")
            }
            queue.start()
            runBlocking { withTimeout(15_000) { while (queue.running) delay(10) } }
            val saved = (SessionStore(fs).loadBatch() as StoreResult.Ok).value
            if (modeName == "parallel") {
                assertEquals(2, saved.doneCount)
                assertEquals(2, saved.jobs.mapNotNull { it.outputPath }.distinct().size)
                assertEquals(listOf(true, true), captures.toList())
                assertEquals(1, writes.get())
                assertEquals(2, published.get())
                return
            }
            val job = saved.jobs.single()
            if (modeName in setOf("repair", "repair-denied")) {
                assertEquals(BatchJobStatus.Failed, job.status)
                assertTrue(captures.isEmpty())
                val reopened = PhonePhotoBatchQueue(fs, { null })
                reopened.load()
                reopened.retry(job.id)
                runBlocking { withTimeout(10_000) { while (reopened.running) delay(10) } }
                val retry = (SessionStore(fs).loadBatch() as StoreResult.Ok).value.jobs.single()
                assertEquals(2, retry.attempts)
                assertEquals(2, writes.get())
                if (modeName == "repair-denied") {
                    assertEquals(BatchJobStatus.Failed, retry.status)
                    assertTrue(captures.isEmpty())
                    assertEquals(0, published.get())
                } else {
                    assertEquals(BatchJobStatus.Done, retry.status)
                    assertEquals(listOf(true), captures.toList())
                    val cached = File(requireNotNull(PhoneOverlayFiles.pathFor(mark)))
                    assertTrue(cached.readBytes().contentEquals(bytes))
                    assertEquals(1, published.get())
                }
                return
            }
            if (modeName == "scratch") {
                assertTrue(File(dir, "scratch").listFiles().orEmpty().isEmpty())
                assertEquals(File(real.exportDir), File(requireNotNull(job.outputPath)).parentFile)
            }
            if (modeName in setOf("deny", "vanish", "corrupt")) {
                assertEquals(BatchJobStatus.Failed, job.status)
                assertTrue(captures.isEmpty())
                assertEquals(0,published.get())
            } else {
                assertEquals(BatchJobStatus.Done, job.status)
                assertEquals(listOf(true), captures.toList())
                assertEquals(1,published.get())
                assertEquals(null, job.error)
                assertTrue(File(requireNotNull(job.outputPath)).isFile)
                val row = queue.rows().single()
                if (modeName.startsWith("album")) {
                    assertTrue(row.error?.contains("相册") == true)
                    assertTrue(row.retryGallery)
                    assertEquals(GalleryStatus.Failed, job.gallery.status)
                    if (modeName == "album-unknown") {
                        // The app terminated after local commit but before persisting the album result.
                        val interrupted = job.copy(status = BatchJobStatus.Running, outputPath = null,
                            finishedAt = null, gallery = GalleryPublication(GalleryStatus.Unconfirmed))
                        check(SessionStore(fs).saveBatch(BatchQueue(listOf(interrupted))) is StoreResult.Ok)
                    }
                    val reopened = PhonePhotoBatchQueue(fs, { null })
                    reopened.load()
                    assertEquals(0, reopened.resumed)
                    assertEquals(BatchJobStatus.Done, reopened.queue.jobs.single().status)
                    if (modeName == "album-changed") {
                        val output = File(requireNotNull(job.outputPath))
                        output.writeBytes(ByteArray(output.length().toInt()))
                        reopened.retry(job.id)
                        runBlocking { withTimeout(10_000) { while (reopened.error == null) delay(10) } }
                        assertTrue(reopened.error.orEmpty().contains("已变化"))
                        assertEquals(1, published.get())
                        assertEquals(1, captures.size)
                        assertEquals(saved, (SessionStore(fs).loadBatch() as StoreResult.Ok).value)
                        return
                    }
                    reopened.retry(job.id)
                    runBlocking { withTimeout(10_000) {
                        while (!reopened.queue.jobs.single().gallery.published) delay(10)
                    } }
                    val retry = (SessionStore(fs).loadBatch() as StoreResult.Ok).value.jobs.single()
                    assertEquals("content://test/item", retry.gallery.uri)
                    assertEquals(job.outputPath, retry.outputPath)
                    assertEquals(job.attempts, retry.attempts)
                    assertEquals(1, captures.size)
                    assertEquals(2, published.get())
                } else {
                    assertEquals(null, row.error)
                }
            }
        } finally {
            WorkflowEnv.nativeRender = oldEngine
            WorkflowEnv.platform = oldPlatform
            dir.deleteRecursively()
        }
    }
    @Test fun normalExport() = boundary("normal")
    @Test fun retryRepairsAReplacedWatermarkAfterRestart() = boundary("repair")
    @Test fun retryStopsWhenWatermarkRepairCannotBeWritten() = boundary("repair-denied")
    @Test fun privateScratchIsCleanedAfterCommitToTheRealDestination() = boundary("scratch")
    @Test fun firstWriteRejected() = boundary("deny")
    @Test fun cacheVanishesAndRewriteRejected() = boundary("vanish")
    @Test fun galleryFailure() = boundary("album")
    @Test fun galleryException() = boundary("album-throws")
    @Test fun modifiedExportCannotBePublishedOnRetry() = boundary("album-changed")
    @Test fun postCommitInterruptionRetriesGalleryWithoutRendering() = boundary("album-unknown")
    @Test fun identicalLengthCorruptWatermarkFailsClosed() = boundary("corrupt")
    @Test fun parallelJobsMaterializeSharedWatermarkOnlyOnce() = boundary("parallel")
}
