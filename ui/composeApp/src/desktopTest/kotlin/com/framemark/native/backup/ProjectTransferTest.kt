package com.framemark.native.backup

import com.framemark.native.product.backup.BackupWorkspace
import com.framemark.native.product.backup.BackupWorkspaces
import com.framemark.native.workflow.backup.ProjectTransfer
import com.framemark.native.workflow.backup.TransferArchive
import com.framemark.native.workflow.backup.TransferDocuments

import com.framemark.native.product.*
import com.framemark.native.product.update.UpdateUrls
import com.framemark.native.product.update.UpdateVersion
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.test.*

class ProjectTransferTest {
    private val home = Files.createTempDirectory("fm-offline-").toFile()
    private fun workspace(label: String): BackupWorkspace {
        val root = File(home, label)
        return BackupWorkspace.original(File(root, "files").apply { mkdirs() },
            File(root, "Pictures").apply { mkdirs() })
    }

    private val old = workspace("com.framemark.native.qa20261106uiv2")
    private val stable = workspace("com.framemark.native")
    private val registry = BackupWorkspaces(stable)
    private val source = ProjectTransfer(BackupWorkspaces(old))
    private val target = ProjectTransfer(registry)
    private val first = File(old.originals, "user-1000-0.png")
    private val second = File(old.originals, "user-1000-1.jpg")
    private val output = File(old.exports, "山谷-1.jpg")
    private val logo = File(old.logos, "ul-123456-cafeba.png")
    private val layers = listOf(
        CanvasLayer("watermark", "text", x = .2f, y = .4f, w = .3f, h = .1f, text = "签名", rotation = 30f),
        CanvasLayer("graphic", "image", x = .5f, y = .2f, w = .3f, h = .1f, z = 1, dataUrl = "data:image/png;base64,AQID"),
    )
    private val design = PhotoDesign.base(CANVAS_ID).withLayers(layers).withOverlay(watermarkSpec(7))
    private val progress: (String, Long) -> Unit = { _, _ -> }
    private val local = Project(id = "stable-user-work")

    @AfterTest fun release() { home.deleteRecursively() }

    private fun seed() {
        old.originals.mkdirs()
        old.exports.mkdirs()
        first.writeText("A")
        second.writeText("B")
        File(first.path + ".hdrsrc").writeText("HDR")
        File(old.pictures, "exif").mkdir()
        File(old.pictures, "exif/user-1000-0.jpg").writeText("EXIF")
        File(old.originals, "user-999-1.jpg").writeText("UNREFERENCED")
        File(old.data, "unrelated.txt").writeText("PRIVATE")
        output.writeText("export")
        File(old.data, "settings").mkdir()
        File(old.data, "settings/appearance.json").writeText("""{"version":2,"palette":"forest"}""")
        File(old.data, "settings/recent-frames.json").writeText("""{"version":1,"cards":["simple-4"]}""")
        File(old.data, "settings/onboarding.txt").writeText("done=true")
        old.logos.mkdirs()
        logo.writeText("logo")
        File(old.logos, "index.json").writeText("""[{"id":"ul-123456-cafeba","name":"我的 Logo","mime":"image/png","width":2,"height":2,"sizeBytes":4,"sha256":"${sha256OfFile(logo.path)}","addedAt":123456}]""")
        val firstId = first.absolutePath
        val secondId = second.absolutePath
        val firstDesign = design.withText("model", firstId)
        val project = Project(id = "source",
            photos = listOf(PhotoRef(firstId, firstId, "原图.png"), PhotoRef(secondId, secondId, "原图.jpg")),
            activePhotoId = firstId,
            designs = mapOf(firstId to firstDesign, secondId to PhotoDesign.base("simple-4").withOverlay(design.overlay)),
            canvasByPhoto = mapOf(secondId to design.withoutOverlay()),
            hiddenRecentIds = setOf(secondId), hiddenBatchIds = setOf(firstId),
            exportSettings = ExportSettings(format = ExportFormat.Png, preserveHdr = true))
        old.store.saveProject(project).ok()
        old.store.savePresets(listOf(ProjectPreset(id = "p1", name = "图层", design = design))).ok()
        val done = BatchJob.forPhoto("job-$firstId-1-0", firstId, "fp", "原图.png", design = design,
            exportSettings = project.exportSettings, now = 1, nameIndex = 1, outputDirectory = old.exports.path)
            .copy(status = BatchJobStatus.Done, outputPath = output.path,
                gallery = GalleryPublication(GalleryStatus.Published, "content://media/external/images/media/23"))
        val queued = done.copy(id = "job-$secondId-1-1", photoPath = secondId, photoFingerprint = null,
            status = BatchJobStatus.Queued, outputPath = null, gallery = GalleryPublication(), nameIndex = 2)
        old.store.saveBatch(BatchQueue(listOf(done, queued))).ok()
        stable.store.saveProject(local).ok()
    }

    private fun archive(): ByteArray {
        val bytes = ByteArrayOutputStream()
        source.backup({ bytes }, { bytes.toByteArray().inputStream() }, progress)
        return bytes.toByteArray()
    }

    @Test fun rc61ToStableRelinksAllPhotoIdentitiesAndKeepsBothOldWorkspaces() {
        seed()
        val bytes = archive()
        val preview = target.prepare(bytes.inputStream(), progress)
        assertEquals(stable, registry.active())
        assertEquals(local, stable.store.loadProject().ok())
        assertEquals(2, preview.summary.photos)
        assertEquals(1, preview.summary.presets)
        assertEquals(1, preview.summary.logos)
        assertEquals(2, preview.summary.jobs)
        assertEquals(1, preview.summary.outputs)
        target.confirm(preview)
        preview.close()
        val restored = BackupWorkspaces(stable).active()
        val session = restored.store
        val project = session.loadProject().ok()
        val a = File(restored.originals, first.name).absolutePath
        val b = File(restored.originals, second.name).absolutePath
        assertEquals(listOf(a, b), project.photos.map { it.path })
        assertEquals(a, project.activePhotoId)
        assertEquals(setOf(a, b), project.designs.keys)
        assertEquals(setOf(b), project.hiddenRecentIds)
        assertEquals(setOf(a), project.hiddenBatchIds)
        assertEquals(layers, project.activeDesign?.layers)
        assertEquals(first.path, project.activeDesign?.text?.get("model"), "User text is never path-replaced")
        assertEquals(design.overlay, project.activeDesign?.overlay)
        assertEquals(layers, project.canvasByPhoto[b]?.layers)
        assertEquals(ExportFormat.Png, project.exportSettings.format)
        assertTrue(project.exportSettings.preserveHdr)
        assertEquals(design, session.loadPresets().ok().single().design)
        assertEquals("A", File(a).readText())
        assertEquals("B", File(b).readText())
        assertEquals("HDR", File("$a.hdrsrc").readText())
        assertEquals("EXIF", File(restored.pictures, "exif/user-1000-0.jpg").readText())
        assertEquals("logo", File(restored.logos, logo.name).readText())
        for (setting in TransferArchive.settings) {
            assertEquals(File(old.data, setting).readText(), File(restored.data, setting).readText())
        }
        assertFalse(File(restored.originals, "user-999-1.jpg").exists())
        assertFalse(File(restored.data, "unrelated.txt").exists())
        val jobs = session.loadBatch().ok().jobs
        assertEquals(listOf(a, b), jobs.map { it.photoPath })
        assertEquals("job-$a-1-0", jobs.first().id)
        assertEquals("export", File(checkNotNull(jobs.first().outputPath)).readText())
        assertNull(jobs.first().gallery.uri)
        assertEquals(GalleryStatus.Published, jobs.first().gallery.status)
        assertEquals(BatchJobStatus.Queued, jobs.last().status)
        assertEquals(restored.exports.absolutePath, jobs.last().outputDirectory)
        assertEquals(first.path, old.store.loadProject().ok().activePhotoId)
        val after = ProjectTransfer(BackupWorkspaces(stable))
        after.confirm(after.inspectPrevious(after.previous().single()))
        assertEquals(local, registry.active().store.loadProject().ok())
        assertEquals(restored, registry.previous().single())
    }

    @Test fun cancellingAndBadDataCannotReplaceExistingEdits() {
        seed()
        val bytes = archive()
        val preview = target.prepare(bytes.inputStream(), progress)
        preview.close()
        assertFalse(preview.workspace.data.exists())
        assertFails { target.confirm(preview) }
        val tampered = bytes.clone().apply { this[65] = (this[65].toInt() xor 33).toByte() }
        for (invalid in listOf(tampered, byteArrayOf(1, 2), bytes.copyOf(bytes.size - 1), bytes.copyOf(bytes.size / 2))) {
            assertFails { target.prepare(invalid.inputStream(), progress) }
        }
        assertEquals(local, registry.active().store.loadProject().ok())
        assertEquals("source", old.store.loadProject().ok().id)
        assertTrue(File(stable.data, "fm-restores").listFiles().orEmpty().none { it.isDirectory })
    }

    @Test fun stopsIfProviderLosesBytesOrProjectChangesDuringWrite() {
        seed()
        assertFails { source.backup({ ByteArrayOutputStream() }, { byteArrayOf().inputStream() }, progress) }
        var mutated = false
        assertFails {
            source.backup({ ByteArrayOutputStream() }, { error("unexpected verification") }) { _, _ ->
                if (!mutated) {
                    mutated = true
                    old.store.savePresets(emptyList()).ok()
                }
            }
        }
        assertTrue(mutated)
        assertTrue(first.delete())
        assertFails { archive() }
        assertTrue(old.store.loadProject().ok().photos.isNotEmpty())
    }

    @Test fun rejectsTraversalConflictingDocumentsAndForeignPathsBeforeActivation() {
        seed()
        val escape = File(home, "outside")
        for (name in listOf("../outside", "Originals/../outside", escape.path, "settings/credentials.json",
            "FrameMark/..\\outside.png", "user-logos/../../outside")) {
            val bad = ByteArrayOutputStream()
            ZipOutputStream(bad).use { it.putNextEntry(ZipEntry(name)); it.write(5) }
            assertFails { target.prepare(bad.toByteArray().inputStream(), progress) }
        }
        assertFalse(escape.exists())
        val files = TransferDocuments(old).inspect().files
        val doc = files.getValue("project.v2.json")
        fun prepare(entries: Map<String, File>) {
            val zip = ByteArrayOutputStream()
            TransferArchive.write(entries, zip, {}, {})
            target.prepare(zip.toByteArray().inputStream(), progress).close()
        }
        assertFails { prepare(files + ("project.json" to doc)) }
        assertFails { prepare(files - "Originals/${first.name}") }
        val forged = Project(id = "forged", photos = listOf(PhotoRef(escape.path, escape.path, "leak.jpg")))
        old.store.saveProject(forged).ok()
        assertFails { prepare(files) }
        assertEquals(local, registry.active().store.loadProject().ok())
    }

    @Test fun refusesInsufficientSpaceAndStaleConfirmation() {
        seed()
        val bytes = archive()
        val stage = registry.stage()
        assertFails { TransferArchive.extract(bytes.inputStream(), stage.data, {}, space = 1024) }
        registry.discard(stage)
        val first = target.prepare(bytes.inputStream(), progress)
        val second = target.prepare(bytes.inputStream(), progress)
        target.confirm(second)
        assertFails { target.confirm(first) }
        first.close()
        assertEquals(second.workspace, registry.active())
        assertEquals(local, stable.store.loadProject().ok())
    }

    @Test fun legacyManifestOnlyPromptsTheOlderLine() {
        for (installed in listOf("0.9.0-rc60-qa", "0.9.0-rc61-qa")) {
            assertTrue(UpdateVersion.isNewer(installed, "0.9.0-rc62"))
        }
        for (installed in listOf(UpdateUrls.TRANSITION, "0.9.1", "0.9.2")) {
            assertFalse(UpdateVersion.isNewer(installed, "0.9.0-rc62"))
        }
        assertTrue(UpdateUrls.MANIFEST_DIRECT.endsWith("/updates/stable.json"))
    }

    @Test fun interruptedLargeQueueRetainsItsDetachedWatermarksAndOnlyResumesUnfinishedWork() {
        seed()
        val store = old.store
        val large = watermarkSpec(15, 280_000)
        val queue = BatchQueue(store.loadBatch().ok().jobs.map { it.copy(overlay = large) })
        store.saveBatch(queue).ok()
        val running = queue.jobs.last().copy(status = BatchJobStatus.Running, startedAt = 123)
        store.saveBatchProgress(BatchQueue(listOf(queue.jobs.first(), running))).ok()
        assertTrue(File(old.data, "batch-queue.v2.assets.json").isFile)
        val preview = target.prepare(archive().inputStream(), progress)
        target.confirm(preview)
        val jobs = registry.active().store.loadBatch().ok().jobs
        assertEquals(listOf(BatchJobStatus.Done, BatchJobStatus.Queued), jobs.map { it.status })
        assertTrue(jobs.all { it.overlay == large })
        assertTrue(File(old.data, "batch-queue.v2.assets.json").isFile)
    }

    @Test fun cleanupOnlyRemovesExplicitAbandonedRestoresAndNeverTheActiveOrOpenOnes() {
        seed()
        val preview = target.prepare(archive().inputStream(), progress)
        registry.cleanInterrupted()
        assertTrue(preview.workspace.data.isDirectory)
        target.confirm(preview)
        val dir = preview.workspace.data.parentFile!!
        File(dir, "pending-" + preview.workspace.data.name).createNewFile()
        val abandoned = File(dir, java.util.UUID.randomUUID().toString()).apply { mkdir() }
        File(dir, "pending-" + abandoned.name).createNewFile()
        val unrelated = File(dir, java.util.UUID.randomUUID().toString()).apply { mkdir() }
        registry.cleanInterrupted()
        assertFalse(abandoned.exists())
        assertTrue(unrelated.isDirectory)
        assertEquals("source", registry.active().store.loadProject().ok().id)
        assertEquals(local, stable.store.loadProject().ok())
    }

    @Test fun corruptLogoAndDeeplyNestedDocumentsStopBeforeSwitching() {
        seed()
        val original = logo.readBytes()
        logo.writeText("XXXX")
        assertFails { archive() }
        logo.writeBytes(original)
        File(old.data, "settings/appearance.json").writeText("[".repeat(5000) + "]".repeat(5000))
        assertFailsWith<IllegalArgumentException> { archive() }
        assertEquals(local, registry.active().store.loadProject().ok())
    }
}
