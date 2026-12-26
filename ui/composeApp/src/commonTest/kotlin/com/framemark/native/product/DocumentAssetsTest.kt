package com.framemark.native.product

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

class DocumentAssetsTest {
    private val source = sampleProject()
    private val repeated = source.applyWatermarkToAll(watermarkSpec(4)) { it.watermarkAspect() }

    private fun Project.queue(): BatchQueue = BatchQueue(photos.mapIndexed { n, photo ->
        BatchJob.forPhoto(photo.id, photo.path, photo.fingerprint, photo.displayName, designs.getValue(photo.id),
            exportSettings, nameIndex = n + 1, outputDirectory = "/out")
    })

    @Test fun firstSwitchRetainsV1AndNeverRevivesOldRecords() {
        val disk = FakeFs()
        val store = SessionStore(disk)
        store.saveProject(source).ok()
        store.saveBatch(source.queue()).ok()
        val before = disk.files.mapValues { it.value.copyOf() }
        assertEquals(setOf(disk.projectPath, disk.batchPath), before.keys)
        store.saveProject(repeated).ok()
        store.saveBatch(repeated.queue()).ok()
        val reopened = SessionStore(disk)
        assertEquals(repeated, reopened.loadProject().ok())
        assertEquals(repeated.queue(), reopened.loadBatch().ok())
        assertTrue(reopened.documentPath(DocumentKind.Project).endsWith("/project.v2.json"))
        assertTrue(reopened.documentPath(DocumentKind.Batch).endsWith("/batch-queue.v2.json"))
        reopened.saveBatch(BatchQueue()).ok()
        val noLogo = repeated.applyWatermarkToAll(null)
        reopened.saveProject(noLogo).ok()
        for ((name, bytes) in before) assertContentEquals(bytes, disk.files[name])
        assertTrue(SessionStore(disk).loadBatch().ok().jobs.isEmpty())
        assertEquals(noLogo, SessionStore(disk).loadProject().ok())
    }

    @Test fun failedFirstWriteAndUnreadableV2AreDifferent() {
        val disk = FakeFs()
        val store = SessionStore(disk)
        store.saveProject(source).ok()
        disk.failRename = true
        assertTrue(store.saveProject(repeated) is StoreResult.Failed)
        assertEquals(setOf(disk.projectPath), disk.files.keys)
        assertEquals(source, SessionStore(disk).loadProject().ok())
        disk.failRename = false
        store.saveProject(repeated).ok()
        disk.unreadablePath = store.documentPath(DocumentKind.Project)
        assertTrue(SessionStore(disk).loadProject() is StoreResult.Failed)
        disk.unreadablePath = null
        disk.files[store.documentPath(DocumentKind.Project)] = "{}".encodeToByteArray()
        assertTrue(SessionStore(disk).loadProject() is StoreResult.Failed)
    }

    @Test fun onePayloadPreservesNamesPlacementAndFrozenTaskKeys() {
        val first = requireNotNull(repeated.designs["a"]?.overlay)
        val renamed = WatermarkAsset.create("other.png", "image/png", 800, 200, first.asset.bytes.copyOf())
        val other = first.copy(asset = renamed, anchor = 3, rotation = 31f, opacity = 0.3f)
        val project = repeated.setDesign("b", repeated.designs.getValue("b").withOverlay(other))
        val queue = project.queue()
        val encoded = BatchCodec.encode(queue)
        assertEquals(1, encoded.split(Base64Codec.encode(first.asset.bytes)).size - 1)
        val read = BatchCodec.decode(ProductJson.parseRoot(encoded))
        assertEquals(queue, read)
        assertSame(read.jobs[0].overlay!!.asset.bytes, read.jobs[1].overlay!!.asset.bytes)
        assertEquals(queue.jobs.map { it.idempotencyKey }, read.jobs.map { it.idempotencyKey })
        assertEquals(queue.jobs.map { it.outputReceiptKey }, read.jobs.map { it.outputReceiptKey })
        val distinct = project.setDesign("a", project.designs.getValue("a").withOverlay(watermarkSpec(1)))
        val inline = ProjectCodec.encode(distinct)
        assertFalse(inline.contains("\"assets\":"))
        assertEquals(distinct, ProjectCodec.decode(ProductJson.parseRoot(inline)))
    }

    @Test fun corruptOrAbsentPayloadIsAnError() {
        val json = ProjectCodec.encode(repeated)
        val asset = repeated.designs.getValue("a").overlay!!.asset
        val bad = json.replace(Base64Codec.encode(asset.bytes), Base64Codec.encode(watermarkSpec(7).asset.bytes))
        assertFailsWith<ProductDecodeException> { ProjectCodec.decode(ProductJson.parseRoot(bad)) }
        val root = ProductJson.parseRoot(json)
        assertFailsWith<ProductDecodeException> { ProjectCodec.decode(root - "assets") }
        assertFailsWith<ProductDecodeException> {
            ProjectCodec.decode(root + ("assets" to mapOf("watermarks" to emptyMap<String, String>(), "canvas" to emptyMap<String, String>())))
        }
    }

    @Test fun canvasImagesAreIndexedOnlyForStorage() {
        val image = CanvasLayer("im1", "image", x = .3f, y = .2f, w = .2f, h = .1f, dataUrl = "data:image/png;base64,AAEC")
        val design = PhotoDesign(CANVAS_ID, layers = listOf(image, image.copy(id = "im2", rotation = 30f)))
        val project = source.setDesign("a", design)
        val encoded = ProjectCodec.encode(project)
        assertEquals(1, encoded.split(image.dataUrl!!).size - 1)
        assertTrue(encoded.contains("\"dataRef\""))
        val read = ProjectCodec.decode(ProductJson.parseRoot(encoded))
        assertEquals(project, read)
        assertEquals(2, CanvasLayers.encodeJson(read.designs.getValue("a").layers).split(image.dataUrl).size - 1)
        val queue = project.queue()
        assertEquals(queue, BatchCodec.decode(ProductJson.parseRoot(BatchCodec.encode(queue))))
        assertFailsWith<ProductDecodeException> {
            ProjectCodec.decode(ProductJson.parseRoot(encoded.replace("AAEC", "AQEC")))
        }
    }

    @Test fun v1DocumentsWithRepeatedDataStillDecodeBeforeMigration() {
        val inline = ProjectCodec.encode(repeated, null)
        val jobs = BatchCodec.encode(repeated.queue(), null)
        val disk = FakeFs()
        disk.files[disk.projectPath] = inline.encodeToByteArray()
        disk.files[disk.batchPath] = jobs.encodeToByteArray()
        val store = SessionStore(disk)
        assertEquals(repeated, store.loadProject().ok())
        assertEquals(repeated.queue(), store.loadBatch().ok())
        assertEquals(2, disk.files.size)
        store.saveProjectCopy(repeated, "/copy.json").ok()
        assertEquals(repeated, ProjectCodec.decode(ProductJson.parseRoot(disk.readText("/copy.json")!!)))
        assertEquals(inline, disk.readText(disk.projectPath))
        assertEquals(jobs, disk.readText(disk.batchPath))
    }
}
