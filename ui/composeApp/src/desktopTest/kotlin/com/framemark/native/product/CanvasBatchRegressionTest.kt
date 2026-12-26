package com.framemark.native.product

import com.framemark.native.shell.desktop.batchPhotoRows
import com.framemark.native.shell.phone.*
import com.framemark.native.shell.canvas.CanvasShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import com.framemark.native.engine.contract.ImageRect
import androidx.compose.ui.unit.IntSize
import kotlin.test.*

class CanvasBatchRegressionTest {
    private val photo = PhotoRef("p", "a.jpg", "a.jpg", widthPx = 3000, heightPx = 2000)
    private val design = PhotoDesign.base("free-canvas")
    private val layer = CanvasLayer("id", "text", x = .4f, y = .8f, w = .2f, h = .1f, text = "Frame")
    private fun job(id: String, d: PhotoDesign = design, hdr: Boolean = false) = BatchJob.forPhoto(
        id, photo.path, null, photo.displayName, d, ExportSettings(preserveHdr = hdr),
        nameIndex = 1, outputDirectory = "A", capturedAt = "2022-07-05 14:13:37",
    )

    @Test fun watermarkDecoderAlwaysStartsAtFullSizeAndRoundsUpBeforeCheckingTheBudget() {
        assertEquals(1, WatermarkAsset.decodeSampleSize(160, 80))
        assertEquals(1, WatermarkAsset.decodeSampleSize(4000, 2000))
        assertEquals(2, WatermarkAsset.decodeSampleSize(4001, 2000))
        assertEquals(2, WatermarkAsset.decodeSampleSize(8193, 1))
        assertEquals(4, WatermarkAsset.decodeSampleSize(1, 16385))
        assertEquals(4, WatermarkAsset.decodeSampleSize(8001, 4000))
        assertEquals(1 shl 20, WatermarkAsset.decodeSampleSize(Int.MAX_VALUE, Int.MAX_VALUE))
        assertFailsWith<IllegalArgumentException> { WatermarkAsset.decodeSampleSize(0, 500) }
        assertFailsWith<IllegalArgumentException> { WatermarkAsset.decodeSampleSize(500, -1) }
    }

    @Test fun changesDoNotReuseOldOutput() {
        val old = job("one")
        val queue = BatchQueue(listOf(old))
        assertIs<SubmitOutcome.Duplicate>(queue.submit(job("two")))
        assertIs<SubmitOutcome.Added>(queue.submit(job("two", hdr = true)))
        assertIs<SubmitOutcome.Added>(queue.submit(job("two", design.withLayers(listOf(layer)))))
        assertNotEquals(job("one", design.withLayers(listOf(layer))).outputReceiptKey,
            job("one", design.withLayers(listOf(layer.copy(text = "Other")))).outputReceiptKey)
    }

    @Test fun unavailableOutputIsSelectedAgain() {
        val done = job("one").copy(status = BatchJobStatus.Done, outputPath = "A/a.jpg")
        val rows = batchPhotoRows(listOf(photo), mapOf("p" to design), ExportSettings(), listOf(done), { it }) {
            it.outputDirectory == "B"
        }
        assertFalse(rows.single().skipByDefault)
    }

    @Test fun clearingHistoryPreservesEverythingInTheProject() {
        val original = Project(id = "project").addPhoto(photo).setDesign("p", design.withLayers(listOf(layer)))
        val hidden = original.hideRecent(setOf("p")).copy(hiddenBatchIds = setOf("p"))
        val loaded = ProjectCodec.decode(ProductJson.parseRoot(ProjectCodec.encode(hidden)))
        assertEquals(hidden, loaded)
        assertEquals(original.photos, loaded.photos)
        assertEquals(original.designs, loaded.designs)
        assertTrue(loaded.removePhoto("p").hiddenRecentIds.isEmpty())
        assertTrue(loaded.removePhoto("p").hiddenBatchIds.isEmpty())
    }

    @Test fun changingBordersKeepsOnlyThisPhotosArtworkAcrossReload() {
        val original = design.withLayers(listOf(layer)).withParam("frameMode", "glass")
        val switched = Project(id = "project").addPhoto(photo).setDesign(photo.id, original)
            .applyCard("wm-classic").applyCard("simple-1")
        assertTrue(switched.activeDesign!!.layers.isEmpty())
        assertEquals(setOf(photo.id), switched.canvasByPhoto.keys)
        val reloaded = ProjectCodec.decode(ProductJson.parseRoot(ProjectCodec.encode(switched)))
        val other = reloaded.addPhoto(photo.copy(id = "q", path = "other.jpg")).selectPhoto("q")
            .applyCard(CANVAS_ID)
        assertTrue(other.activeDesign!!.layers.isEmpty())
        val unframed = other.selectPhoto(photo.id).applyCard(CANVAS_ID)
        assertEquals(listOf(layer), unframed.activeDesign?.layers)
        assertEquals("none", unframed.activeDesign?.params?.get("frameMode"))
        assertTrue(unframed.canvasByPhoto.isEmpty())
        assertEquals(original, reloaded.applyCard(CANVAS_ID, restoreCanvasFrame = true).activeDesign)
        assertTrue(reloaded.removePhoto(photo.id).canvasByPhoto.isEmpty())
    }

    @Test fun switchingCannotReviveDeletedLayersOrSignatures() {
        val wm = ProjectWatermarkSpec(asset = WatermarkAsset.create("mark.png", "image/png", 1, 1, byteArrayOf(1)))
        val regular = Project(id = "p").addPhoto(photo)
            .setDesign(photo.id, design.withLayers(listOf(layer)).withOverlay(wm))
            .applyCard("wm-classic")
        assertNull(regular.canvasByPhoto.getValue(photo.id).overlay)
        val restored = regular.updateActiveDesign { it.withOverlay(null) }.applyCard(CANVAS_ID)
        assertNull(restored.activeDesign?.overlay)
        val withoutLayers = restored.updateActiveDesign { it.withLayers(emptyList()) }
        val back = withoutLayers.applyCard("wm-classic").applyCard(CANVAS_ID)
        assertTrue(back.activeDesign!!.layers.isEmpty())
        assertTrue(back.canvasByPhoto.isEmpty())
        assertFalse(ProjectCodec.encode(back).contains("canvasByPhoto"))
    }

    @Test fun explicitCanvasReplacementDiscardsThePreviousArtwork() {
        val old = Project(id = "p").addPhoto(photo).setDesign(photo.id, design.withLayers(listOf(layer)))
            .applyCard("wm-classic")
        val replacement = layer.copy(id = "second", text = "new")
        val next = old.setDesign(photo.id, design.withLayers(listOf(replacement)))
        assertTrue(next.canvasByPhoto.isEmpty())
        assertEquals(listOf(replacement), next.applyCard("wm-classic").applyCard(CANVAS_ID).activeDesign?.layers)
    }

    @Test fun noBorderKeepsLayersAndSignature() {
        val wm = ProjectWatermarkSpec(asset = WatermarkAsset.create("x.png", "image/png", 10, 10, byteArrayOf(1,2,3)))
        val marked = design.withLayers(listOf(layer)).withOverlay(wm).withParam("frameMode", "white")
        val changed = Project(id = "project").addPhoto(photo).setDesign("p", marked).applyCard("free-canvas")
        assertEquals("none", changed.activeDesign?.params?.get("frameMode"))
        assertEquals(listOf(layer), changed.activeDesign?.layers)
        assertEquals(wm, changed.activeDesign?.overlay)
        assertEquals(wm, changed.applyCard("wm-canon").applyCard("free-canvas").activeDesign?.overlay)
    }

    @Test fun smallMarksHaveAReachableTargetAndExactHitsWin() {
        val geo = PreviewGeo(1000, 750, ImageRect(40f, 30f, 920f, 690f))
        val stage = IntSize(1000, 750)
        val small = layer.copy(x = 0f, y = 0f, w = .01f, h = .01f)
        val nearby = small.copy(id = "near", x = .02f, z = 2)
        val box = assertNotNull(canvasBoxOf(geo, stage, "photo"))
        val frame = Rect(box.left, box.top, box.left + box.width, box.top + box.height)
        val shape = CanvasShape(small, frame)
        assertEquals(40f, shape.ink.left)
        assertEquals("id", phoneCanvasHit(listOf(shape, CanvasShape(nearby, frame)), null, Offset(46f, 35f), 1f)?.id)
        assertEquals("id", phoneCanvasHit(listOf(shape), null, Offset(60f, 35f), 1f)?.id)
    }

    @Test fun noFingerprintStillMatchesTheQueuedPhotoOnly() {
        val other = photo.copy(id = "q", path = "b.jpg")
        val queued = job("one").copy(photoPath = other.path)
        assertEquals(other, queued.resolvePhoto(listOf(photo, other)) { a, b -> a == b })
        assertNull(queued.resolvePhoto(listOf(photo)) { a, b -> a == b })
    }

    @Test fun applyToAllBindsWatermarkToEachPhoto() {
        val portrait = photo.copy(id = "q", widthPx = 2000, heightPx = 3000)
        val wm = ProjectWatermarkSpec(asset = WatermarkAsset.create("x.png", "image/png", 10, 10, byteArrayOf(1,2,3)))
        val batch = Project(id = "project").addPhoto(photo).addPhoto(portrait)
            .setDesign("p", design.withOverlay(wm)).setDesign("q", design)
            .applyWatermarkToAll(displayAspect = { it.watermarkAspect() })
        assertEquals(2f / 3f, batch.designs["q"]?.overlay?.photoAspect)
        assertEquals(1.5f, batch.designs["p"]?.overlay?.photoAspect)
    }

    @Test fun historyRemovalPersistsWithoutDeletingOutputOrPendingWork() {
        val root = java.nio.file.Files.createTempDirectory("fm-history").toFile()
        try {
            val output = root.resolve("a.png").apply { writeText("intact") }
            val fs = com.framemark.native.workflow.JvmProductFileSystem(root.path)
            val store = SessionStore(fs)
            val done = job("done").copy(status = BatchJobStatus.Done, outputPath = output.path)
            val pending = job("pending", hdr = true)
            val failed = job("failed").copy(status = BatchJobStatus.Failed)
            assertIs<StoreResult.Ok<Unit>>(store.saveBatch(BatchQueue(listOf(done, pending, failed))))
            val desktop = com.framemark.native.workflow.DesktopProjectController(root.path)
            desktop.loadBatch()
            desktop.removeBatchJob("failed")
            assertEquals(listOf("done", "pending"), desktop.batchJobs.map { it.id })
            desktop.clearSettledBatch()
            assertEquals(listOf("pending"), assertIs<StoreResult.Ok<BatchQueue>>(store.loadBatch()).value.jobs.map { it.id })
            assertEquals("intact", output.readText())
            assertIs<StoreResult.Ok<Unit>>(store.saveBatch(BatchQueue(listOf(done, pending))))
            val phone = com.framemark.native.workflow.PhonePhotoBatchQueue(fs, { null })
            phone.load()
            phone.clearSettled()
            assertEquals(listOf("pending"), phone.queue.jobs.map { it.id })
            phone.removeJob("pending")
            assertTrue(assertIs<StoreResult.Ok<BatchQueue>>(store.loadBatch()).value.jobs.isEmpty())
            assertEquals("intact", output.readText())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun orientedPhotosUseTheirOwnAspect() {
        assertEquals(1.5f, photo.watermarkAspect())
        assertEquals(2f / 3f, photo.copy(orientation = 6).watermarkAspect())
    }
}
