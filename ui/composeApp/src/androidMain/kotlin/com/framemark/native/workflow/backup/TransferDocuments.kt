package com.framemark.native.workflow.backup

import com.framemark.native.product.backup.BackupWorkspace

import com.framemark.native.product.BatchJob
import com.framemark.native.product.BatchQueue
import com.framemark.native.product.DocumentKind
import com.framemark.native.product.Project
import com.framemark.native.product.StoreResult
import com.framemark.native.product.readFileBytesBounded
import com.framemark.native.product.sha256OfFile
import com.framemark.native.userlogo.UserLogoLibrary
import com.framemark.native.util.json.Json
import java.io.File
import java.nio.file.Files

internal data class TransferSummary(
    val photos: Int,
    val presets: Int,
    val jobs: Int,
    val logos: Int,
    val outputs: Int,
    val bytes: Long,
    val missingOutputs: Int,
)

internal data class TransferPlan(val files: Map<String, File>, val summary: TransferSummary)

/**
 * Inspect one complete product snapshot. Absolute paths in an imported document are labels
 * only. Resolve the final component under a known directory and never read the old path.
 */
internal class TransferDocuments(private val workspace: BackupWorkspace) {
    private val files = linkedMapOf<String, File>()
    private val store = workspace.store
    private val originalNames = mutableMapOf<String, String>()
    private val absentOutputs = mutableSetOf<String>()
    private var restoring = false

    fun inspect(imported: Set<String>? = null): TransferPlan {
        restoring = imported != null
        val project = project()
        val presets = store.loadPresets().checked("预设")?.size ?: 0
        val jobs = queue()
        val logos = logos()
        for (kind in listOf(DocumentKind.Project, DocumentKind.Batch, DocumentKind.PresetLibrary)) {
            val document = File(store.documentPath(kind))
            if (document.isFile) files[document.name] = document
        }
        val pack = File(workspace.data, "batch-queue.v2.assets.json")
        if (pack.isFile && "batch-queue.v2.json" in files) files[pack.name] = pack
        for (name in TransferArchive.settings) {
            val file = File(workspace.data, name)
            if (file.isFile) {
                val text = readText(file)
                if (name.endsWith(".json")) require(Json.parse(text) is Map<*, *>) { "设置文件损坏" }
                files[name] = file
            }
        }
        check(files.isNotEmpty()) { "还没有可以备份的数据" }
        if (imported != null) {
            // A normalized queue may no longer require the detached asset table. Project/queue
            // document versions can change when the product writer compacts a resource table.
            require(imported - TransferArchive.documents == files.keys - TransferArchive.documents) {
                "备份中的素材与工程不匹配"
            }
        }
        return TransferPlan(files, TransferSummary(project, presets, jobs, logos,
            files.keys.count { it.startsWith("FrameMark/") }, files.values.sumOf { it.length() }, absentOutputs.size))
    }

    private fun project(): Int {
        val saved = store.loadProject().checked("工程") ?: return 0
        val ids = mutableMapOf<String, String>()
        val photos = saved.photos.map { photo ->
            if (photo.id == "photo:sample" && photo.path == "framemark:sample") {
                ids[photo.id] = photo.id
                photo.copy(sourcePath = null)
            } else {
                val local = original(photo.path)
                require(photo.id == photo.path && (photo.sourcePath == null || photo.sourcePath == photo.path)) {
                    "照片引用与手机工程不匹配"
                }
                ids[photo.id] = local
                photo.copy(id = local, path = local, sourcePath = photo.sourcePath?.let { local })
            }
        }
        require(ids.size == photos.size && ids.values.toSet().size == photos.size) { "照片标识重复" }
        if (restoring) {
            val relocated = saved.relocate(ids).copy(photos = photos)
            store.saveProject(relocated).checked("写入工程")
            check(store.loadProject().checked("复核工程") == relocated) { "工程恢复后复核不一致" }
        }
        return photos.count { it.id != "photo:sample" }
    }

    private fun Project.relocate(ids: Map<String, String>): Project = copy(
        activePhotoId = activePhotoId?.let(ids::getValue),
        designs = designs.mapKeys { ids.getValue(it.key) },
        canvasByPhoto = canvasByPhoto.mapKeys { ids.getValue(it.key) },
        hiddenRecentIds = hiddenRecentIds.mapTo(linkedSetOf(), ids::getValue),
        hiddenBatchIds = hiddenBatchIds.mapTo(linkedSetOf(), ids::getValue),
    )

    private fun original(path: String): String {
        val name = leaf(path, "Originals")
        require(originalNames.getOrPut(name) { path } == path) { "同名照片指向不同的文件" }
        val external = File(workspace.originals, name)
        val local = File(workspace.data, "Originals/$name")
        val file = when {
            restoring || path == external.absolutePath -> external
            path == local.absolutePath -> local
            else -> error("工程中有不在本应用目录的照片，已停止备份")
        }
        require(file.isFile && file.length() > 0 && !Files.isSymbolicLink(file.toPath())) {
            "找不到原图副本 $name，请先在旧版检查照片"
        }
        files["Originals/$name"] = file
        val hdr = File(file.parentFile, "$name.hdrsrc")
        val exif = File(file.parentFile!!.parentFile, "exif/${file.nameWithoutExtension}.jpg")
        if (hdr.isFile) files["Originals/${hdr.name}"] = hdr
        if (exif.isFile) files["exif/${exif.name}"] = exif
        return file.absolutePath
    }

    private fun queue(): Int {
        val saved = store.loadBatch().checked("批量队列") ?: return 0
        val jobs = saved.jobs.map { item ->
            val photo = item.photoPath?.let(::original)
            val output = item.outputPath?.let { output(it, required = true) }
            val prepared = item.preparedOutputPath?.let { output(it, required = false) }
            if (!restoring) return@map item
            val oldPrefix = "job-${item.photoPath}-"
            val job = item.copy(
                id = if (photo != null && item.id.startsWith(oldPrefix)) {
                    "job-$photo-" + item.id.removePrefix(oldPrefix)
                } else item.id,
                photoPath = photo,
                outputDirectory = item.outputDirectory?.let { workspace.exports.absolutePath },
                outputPath = output,
                preparedOutputPath = prepared,
                // A MediaStore permission or URI must never travel to a different installation.
                gallery = item.gallery.copy(uri = null),
            )
            if (item.preparedInputKey != null && item.preparedInputKey == item.outputReceiptKey) {
                job.copy(preparedInputKey = job.outputReceiptKey)
            } else {
                job.copy(preparedOutputPath = null, preparedOutputBytes = null,
                    preparedOutputSha256 = null, preparedInputKey = null)
            }
        }
        if (restoring) {
            val relocated = BatchQueue(jobs).recoverAfterRestart(System.currentTimeMillis(), ::validReceipt)
            require(relocated.jobs.map { it.id }.distinct().size == jobs.size) { "批量任务标识重复" }
            store.saveBatch(relocated).checked("写入批量队列")
            check(store.loadBatch().checked("复核批量队列") == relocated) { "队列恢复后复核不一致" }
        }
        return jobs.size
    }

    private fun validReceipt(job: BatchJob): Boolean {
        val path = job.preparedOutputPath ?: return false
        return File(path).length() == job.preparedOutputBytes && sha256OfFile(path) == job.preparedOutputSha256
    }

    private fun output(path: String, required: Boolean): String {
        val name = leaf(path, "FrameMark")
        val file = File(workspace.exports, name)
        require(restoring || file.absolutePath == path) { "导出目录不属于当前工程" }
        if (file.isFile) files["FrameMark/$name"] = file
        else if (required) absentOutputs += name
        return file.absolutePath
    }

    private fun leaf(path: String, folder: String): String {
        val parts = path.replace('\\', '/').split('/')
        val leaf = parts.last()
        require(parts.size >= 2 && parts[parts.size - 2] == folder && parts.none { it == ".." || it == "." } &&
            leaf.isNotBlank() && ':' !in leaf && leaf.none { it.isISOControl() }) { "备份中的照片路径无效" }
        return leaf
    }

    private fun logos(): Int {
        val index = File(workspace.logos, "index.json")
        if (!index.isFile) return 0
        val entries = Json.parse(readText(index)) as? List<*> ?: error("Logo 索引损坏")
        val ids = hashSetOf<String>()
        for (entry in entries) {
            val row = entry as? Map<*, *> ?: error("Logo 条目无效")
            val id = row["id"] as? String ?: error("缺少 Logo 编号")
            require(Regex("ul-[0-9]+-[0-9a-f]{6}").matches(id) && ids.add(id) &&
                !(row["name"] as? String).isNullOrBlank()) { "Logo 编号或名称无效" }
            fun int(key: String) = (row[key] as? Number)?.toInt() ?: 0
            val mime = row["mime"] as? String
            val size = int("sizeBytes")
            UserLogoLibrary.validate(int("width"), int("height"), size, mime)?.let { error(it) }
            val suffix = if (mime == UserLogoLibrary.MIME_PNG) "png" else "webp"
            val file = File(workspace.logos, "$id.$suffix")
            require(file.isFile && file.length() == size.toLong() && !Files.isSymbolicLink(file.toPath()) &&
                row["sha256"] is String && sha256OfFile(file.path) == row["sha256"]) { "Logo 图片缺失或损坏" }
            files["user-logos/${file.name}"] = file
        }
        files["user-logos/index.json"] = index
        return entries.size
    }

    private fun readText(file: File): String {
        require(!Files.isSymbolicLink(file.toPath()))
        return requireNotNull(readFileBytesBounded(file.absolutePath, 1024 * 1024))
            .decodeToString(throwOnInvalidSequence = true)
    }

    private fun <T> StoreResult<T>.checked(label: String): T? = when (this) {
        is StoreResult.Ok -> value
        StoreResult.Missing -> null
        is StoreResult.Failed -> error("$label：${error.message}")
    }
}
