package com.framemark.native.product

/**
 * Document size bound shared with preset transfer. One 32 MiB asset can require about
 * 43 MiB in Base64. Resource tables remove repeated copies, but a collection of distinct
 * images may still exceed the limit. Bounded reads stop at limit + 1 bytes.
 */
const val MAX_DOCUMENT_BYTES: Int = 50 * 1024 * 1024

/** Error codes follow ARCH §7.2 so the UI can show the same text as the rest of the app. */
object StoreCodes {
    const val IO_READ = "FM-E-IO-002"
    const val IO_WRITE = "FM-E-IO-003"
    const val INTERNAL = "FM-E-INTERNAL-001"
    const val PRESET = "FM-E-PRESET-001"
    const val BATCH = "FM-E-BATCH-001"
}

/**
 * A structured failure: the UI shows [message], the log keeps [code]/[path]/[cause].
 * Nothing in the store turns an exception into a silent success.
 */
data class StoreError(
    val code: String,
    val message: String,
    val path: String? = null,
    val retryable: Boolean = false,
    val cause: Throwable? = null,
)

sealed interface StoreResult<out T> {
    data class Ok<T>(val value: T) : StoreResult<T>

    /** The document does not exist yet; not an error. */
    data object Missing : StoreResult<Nothing>

    data class Failed(val error: StoreError) : StoreResult<Nothing>
}

fun <T> StoreResult<T>.valueOrNull(): T? = (this as? StoreResult.Ok)?.value

fun StoreResult<*>.errorOrNull(): StoreError? = (this as? StoreResult.Failed)?.error

/**
 * The only file operations the product core needs. Both targets are JVM, but the
 * interface stays platform-neutral so tests can inject failures and so the store
 * never touches `java.io` directly.
 *
 * [rename] must replace `to` with `from` (same directory/volume), atomically where
 * the filesystem supports it, and return false when the replace did not happen.
 * `File.renameTo` does **not** qualify on Windows (it refuses to replace an
 * existing file), so the platform adapter uses `Files.move(..., ATOMIC_MOVE)` and
 * falls back to `REPLACE_EXISTING` + a target read-back: the fallback is not atomic,
 * and a short write must be reported as a failure, not as a saved document.
 */
interface ProductFileSystem {
    val dataDir: String
    fun exists(path: String): Boolean
    fun readText(path: String): String?

    /** Raw document bytes. Adapters used for backups should override this method. */
    fun readBytes(path: String): ByteArray? = readText(path)?.encodeToByteArray()

    /**
     * Raw bytes of [path], refusing a file larger than [limitBytes].
     *
     * The bound exists because a document embeds its watermark as base64 and can be
     * tens of MiB: the store must refuse an oversized/corrupted file *before* it is
     * materialised. The default asks [fileSize] first and then [readBytes], which is
     * exact for an adapter that keeps its files in memory; the real platform
     * adapters override it with a stream stopped at `limitBytes + 1`. Oversize is
     * reported with [FileTooLargeException] (a value, not an OOM), and a missing
     * file is still `null`.
     */
    fun readBytesBounded(path: String, limitBytes: Int): ByteArray? {
        require(limitBytes > 0) { "limitBytes 必须为正数" }
        if (fileSize(path) > limitBytes) throw FileTooLargeException(path, limitBytes)
        val bytes = readBytes(path) ?: return null
        if (bytes.size > limitBytes) throw FileTooLargeException(path, limitBytes)
        return bytes
    }

    /**
     * SHA-256 (lower-case hex) of the file's bytes, or null when it is absent or
     * unreadable. The default streams through the platform digest ([sha256OfFile]),
     * so verifying a staged document never holds a second full copy of it; an
     * adapter whose files live in memory overrides this with a direct array hash.
     */
    fun sha256Of(path: String): String? = sha256OfFile(path)

    /** True only when every byte reached the file. */
    fun writeBytes(path: String, bytes: ByteArray): Boolean

    /** Creates [path] only when it is absent; false leaves an existing file intact. */
    fun writeBytesIfAbsent(path: String, bytes: ByteArray): Boolean {
        if (exists(path)) return false
        return writeBytes(path, bytes)
    }
    fun fileSize(path: String): Long
    fun rename(from: String, to: String): Boolean
    fun delete(path: String): Boolean
}

enum class DocumentKind(
    val documentId: String,
    val fileName: String,
    val currentVersion: Int,
    val corruptCode: String,
) {
    Project(Documents.PROJECT, "project.json", PROJECT_SCHEMA_VERSION, StoreCodes.INTERNAL),
    PresetLibrary(Documents.PRESETS, "presets.json", PRESET_SCHEMA_VERSION, StoreCodes.PRESET),
    PresetFile(Documents.PRESET, "preset.json", PRESET_SCHEMA_VERSION, StoreCodes.PRESET),
    Batch(Documents.BATCH, "batch-queue.json", BATCH_SCHEMA_VERSION, StoreCodes.BATCH),
}

/**
 * One step of a schema upgrade. [transform] receives the parsed root (envelope
 * included) and must return it with `schemaVersion` bumped to [toVersion]; the
 * store verifies the bump and refuses a migration that silently does nothing.
 */
class SchemaMigration(
    val document: DocumentKind,
    val fromVersion: Int,
    val toVersion: Int,
    val transform: (Map<String, Any?>) -> Map<String, Any?>,
) {
    init {
        require(toVersion > fromVersion) { "迁移必须向前：v$fromVersion → v$toVersion" }
    }
}

/**
 * Reads and writes the project, the preset library, single preset files and the
 * batch queue under `fs.dataDir`.
 *
 * Writes are staged and verified: full bytes into `<path>.tmp`, a size check and a
 * streaming SHA-256 comparison, then a replace over the destination (atomic where
 * the filesystem supports it). A failure at any step returns the old document
 * untouched and a structured error. Durability is bounded by what the OS flushed:
 * the platform adapter requests an atomic move and a parent-directory fsync where
 * the platform allows it, but neither can promise more than the filesystem gives.
 * Reads are bounded by [MAX_DOCUMENT_BYTES] and all-or-nothing: an oversized file,
 * a wrong document id, a future version, a missing migrator or a bad field fails
 * the whole load instead of returning a half-populated model.
 */
private object DocumentWriteLocks {
    private val locks = Array(64) { Any() }
    fun forPath(path: String): Any = locks[(path.replace('\\', '/').lowercase().hashCode() ushr 1) % locks.size]
}

class SessionStore(
    private val fs: ProductFileSystem,
    private val migrations: List<SchemaMigration> = emptyList(),
    /**
     * Read/write bound for one document; defaults to [MAX_DOCUMENT_BYTES]. The
     * parameter exists so tests can exercise the refusal without allocating 50 MiB;
     * no production call site overrides it.
     */
    private val maxDocumentBytes: Int = MAX_DOCUMENT_BYTES,
) {
    init {
        require(maxDocumentBytes > 0) { "文档上限必须为正数" }
    }

    private fun originalPath(kind: DocumentKind) = join(fs.dataDir, kind.fileName)

    private fun resourcePath(kind: DocumentKind) = originalPath(kind).removeSuffix(".json") + ".v2.json"

    /** Keep the last v1 snapshot intact. Once v2 exists it wins, even if unreadable. */
    fun documentPath(kind: DocumentKind): String =
        if ((kind == DocumentKind.Project || kind == DocumentKind.Batch) && fs.exists(resourcePath(kind))) {
            resourcePath(kind)
        } else {
            originalPath(kind)
        }

    private fun <T> readDocument(kind: DocumentKind, block: (String) -> StoreResult<T>): StoreResult<T> {
        val path = try {
            val chosen = documentPath(kind)
            if (kind == DocumentKind.Batch && chosen == originalPath(kind) && fs.exists(batchAssetPath)) {
                return failed(StoreCodes.IO_READ, "批量队列主文件缺失，已停止读取旧记录", resourcePath(kind))
            }
            chosen
        } catch (t: Exception) {
            return failed(StoreCodes.IO_READ, "无法确定文档位置：${t.message}", originalPath(kind), cause = t)
        }
        val result = block(path)
        if (result == StoreResult.Missing && path != originalPath(kind)) {
            return failed(StoreCodes.IO_READ, "读取时新版文档已移走，未回退旧数据", path)
        }
        return result
    }

    /** Serialize the format switch under the original document's write lock. Never downgrade
     * after the last repeated image is removed. Older clients can only touch the v1 file. */
    private fun <T> saveWithAssets(
        kind: DocumentKind,
        model: T,
        collect: (T) -> DocumentAssets,
        encode: (T, DocumentAssets?) -> String,
        decode: (Map<String, Any?>) -> T,
        copyTo: String? = null,
    ): StoreResult<Unit> {
        val original = copyTo ?: originalPath(kind)
        return synchronized(DocumentWriteLocks.forPath(original)) {
            val resources = try {
                collect(model)
            } catch (t: Exception) {
                return@synchronized failed(StoreCodes.IO_WRITE, "无法整理素材：${t.message}", original, cause = t)
            }
            // Lower bound avoids allocating a giant Base64 string for oversized unique assets.
            if (resources.minimumBytes > maxDocumentBytes) {
                return@synchronized failed(StoreCodes.IO_WRITE, "文档素材超过 ${limitLabel(maxDocumentBytes)} 上限", original)
            }
            val hasV2 = try {
                copyTo == null && fs.exists(resourcePath(kind))
            } catch (t: Exception) {
                return@synchronized failed(StoreCodes.IO_WRITE, "无法确定文档位置：${t.message}", original, cause = t)
            }
            val indexed = resources.hasRepeats || hasV2
            val path = if (indexed && copyTo == null) resourcePath(kind) else original
            val validate: ((Map<String, Any?>) -> Unit)? = if (indexed && !hasV2) {
                { root -> check(decode(root) == model) { "新版文档重读不一致" } }
            } else null
            saveAtLocked(path, { encode(model, resources.takeIf { indexed }) }, validate)
        }
    }

    /** Raw text of a document, for callers that must tell legacy from product. */
    fun documentText(kind: DocumentKind): StoreResult<String> = readDocument(kind, ::readTextAt)

    fun saveProject(project: Project): StoreResult<Unit> =
        saveWithAssets(DocumentKind.Project, project, DocumentAssets.Companion::collect, ProjectCodec::encode, ProjectCodec::decode)

    /**
     * Writes the project to an explicit [path] instead of the canonical document.
     *
     * Exists for the window-close guard: when the canonical write fails (a locked
     * or unwritable data directory), the user may still be able to keep the edits
     * by saving a copy somewhere else. Same atomic staged write, same size bound —
     * a copy that would be refused as a document is refused here too.
     */
    fun saveProjectCopy(project: Project, path: String): StoreResult<Unit> =
        saveWithAssets(DocumentKind.Project, project, DocumentAssets.Companion::collect,
            ProjectCodec::encode, ProjectCodec::decode, path)

    fun loadProject(): StoreResult<Project> =
        readDocument(DocumentKind.Project) { loadAt(it, DocumentKind.Project, ProjectCodec::decode) }

    fun savePresets(presets: List<ProjectPreset>): StoreResult<Unit> =
        saveAt(documentPath(DocumentKind.PresetLibrary), { PresetCodec.encodeLibrary(presets) })

    fun loadPresets(): StoreResult<List<ProjectPreset>> =
        loadAt(documentPath(DocumentKind.PresetLibrary), DocumentKind.PresetLibrary, PresetCodec::decodeLibrary)

    /**
     * The sole write path for upgrading the legacy preset library. It validates
     * the exact source rows, makes a byte-for-byte SHA-named backup, and only
     * replaces the legacy file after the staged product document reads back as
     * the complete converted list.
     */
    fun migrateLegacyPresetLibrary(converted: List<ProjectPreset>): StoreResult<List<ProjectPreset>> {
        val path = documentPath(DocumentKind.PresetLibrary)
        return synchronized(DocumentWriteLocks.forPath(path)) {
            migrateLegacyPresetLibraryLocked(path, converted)
        }
    }

    private fun migrateLegacyPresetLibraryLocked(path: String, converted: List<ProjectPreset>): StoreResult<List<ProjectPreset>> {
        val temp = "$path.tmp"
        var tempMayExist = false
        fun stagedFailure(message: String, cause: Throwable? = null): StoreResult.Failed {
            val note = if (tempMayExist) cleanupNote(temp) else ""
            return failed(StoreCodes.IO_WRITE, "$message$note", path, retryable = true, cause = cause)
        }

        val exists = try {
            fs.exists(path)
        } catch (t: Throwable) {
            return failed(StoreCodes.IO_READ, "无法检查旧预设库：${t.message}", path, cause = t)
        }
        if (!exists) return StoreResult.Missing

        val originalBytes = try {
            fs.readBytes(path)
        } catch (t: Throwable) {
            return failed(StoreCodes.IO_READ, "无法读取旧预设库原始字节：${t.message}", path, cause = t)
        } ?: return failed(StoreCodes.IO_READ, "旧预设库存在但无法读取原始字节", path)
        val originalText = try {
            originalBytes.decodeToString(throwOnInvalidSequence = true)
        } catch (t: Throwable) {
            return failed(StoreCodes.PRESET, "旧预设库不是有效 UTF-8，未执行迁移", path, cause = t)
        }
        if (!LegacyDocuments.isLegacyPresetLibrary(originalText)) {
            return failed(StoreCodes.PRESET, "当前文件不是支持迁移的版本 1 旧预设库", path)
        }
        val legacyIds = LegacyDocuments.legacyPresetIds(originalText)
            ?: return failed(StoreCodes.PRESET, "旧预设库包含无效条目，未执行迁移", path)
        val convertedIds = converted.map { it.id }
        val isVerifiedEmptyLegacyLibrary = LegacyDocuments.isEmptyLegacyPresetLibrary(originalText)
        if ((legacyIds.isEmpty() && (!isVerifiedEmptyLegacyLibrary || converted.isNotEmpty())) ||
            legacyIds.size != legacyIds.distinct().size ||
            converted.size != legacyIds.size || convertedIds != legacyIds ||
            convertedIds.size != convertedIds.distinct().size ||
            converted.any { it.schemaVersion != PRESET_SCHEMA_VERSION || it.name.isBlank() }
        ) {
            return failed(StoreCodes.PRESET, "旧预设条目数或 ID 与转换结果不完全匹配，原文件未更改", path)
        }

        val expected = converted.map { it.copy(exportSettings = it.exportSettings.copy(quality = 100)) }
        val encoded = try {
            PresetCodec.encodeLibrary(converted).encodeToByteArray()
        } catch (t: Throwable) {
            return failed(StoreCodes.PRESET, "无法编码迁移后的预设库：${t.message}", path, cause = t)
        }

        val sha = Sha256.hex(originalBytes)
        val backupPath = "$path.legacy-$sha.bak"
        val backupReady = try {
            if (fs.exists(backupPath)) {
                fs.readBytes(backupPath)?.contentEquals(originalBytes) == true
            } else {
                fs.writeBytesIfAbsent(backupPath, originalBytes) ||
                    fs.readBytes(backupPath)?.contentEquals(originalBytes) == true
            }
        } catch (_: Throwable) {
            false
        }
        if (!backupReady || runCatching { fs.readBytes(backupPath)?.contentEquals(originalBytes) != true }.getOrDefault(true)) {
            return failed(StoreCodes.PRESET, "旧预设备份写入或 SHA 内容校验失败；原文件未更改", path)
        }
        if (runCatching { fs.readBytes(path)?.contentEquals(originalBytes) != true }.getOrDefault(true)) {
            return failed(StoreCodes.PRESET, "备份后旧预设库已变化；原文件未更改（备份：$backupPath）", path)
        }

        tempMayExist = true
        val written = try {
            fs.writeBytes(temp, encoded)
        } catch (t: Throwable) {
            return stagedFailure("写入迁移暂存文件失败：${t.message}", t)
        }
        if (!written) return stagedFailure("写入迁移暂存文件失败；原库保持不变")

        val stagedSize = try {
            fs.fileSize(temp)
        } catch (t: Throwable) {
            return stagedFailure("无法检查迁移暂存文件：${t.message}", t)
        }
        if (stagedSize != encoded.size.toLong()) {
            return stagedFailure("迁移暂存文件不完整（$stagedSize/${encoded.size} 字节）；原库保持不变")
        }
        val stagedBytes = try {
            fs.readBytes(temp)
        } catch (t: Throwable) {
            return stagedFailure("无法读取迁移暂存文件：${t.message}", t)
        } ?: return stagedFailure("迁移暂存文件无法读取；原库保持不变")
        if (!stagedBytes.contentEquals(encoded)) {
            return stagedFailure("迁移暂存文件内容被篡改；原库保持不变")
        }
        when (val readback = loadAt(temp, DocumentKind.PresetLibrary, PresetCodec::decodeLibrary)) {
            is StoreResult.Ok -> if (readback.value != expected) {
                return stagedFailure("迁移暂存读回与完整转换列表不一致；原库保持不变")
            }
            is StoreResult.Failed -> return stagedFailure("迁移暂存文档校验失败：${readback.error.message}", readback.error.cause)
            StoreResult.Missing -> return stagedFailure("迁移暂存文件消失；原库保持不变")
        }

        val unchanged = try {
            fs.readBytes(path)?.contentEquals(originalBytes) == true
        } catch (t: Throwable) {
            return stagedFailure("替换前无法复核旧预设库：${t.message}", t)
        }
        if (!unchanged) return stagedFailure("替换前旧预设库已变化；原文件保持不变（备份：$backupPath）")

        val replaced = try {
            fs.rename(temp, path)
        } catch (t: Throwable) {
            return stagedFailure("替换旧预设库失败：${t.message}", t)
        }
        if (!replaced) return stagedFailure("替换旧预设库失败；原文件保持不变")
        tempMayExist = false

        val finalBytes = try {
            fs.readBytes(path)
        } catch (t: Throwable) {
            null
        }
        val finalReadback = loadAt(path, DocumentKind.PresetLibrary, PresetCodec::decodeLibrary)
        val finalPresets = (finalReadback as? StoreResult.Ok)?.value
        if (finalBytes?.contentEquals(encoded) != true || finalPresets != expected) {
            val restored = restoreDocumentBytes(path, originalBytes)
            val restoreNote = if (restored) "；已恢复原始旧库" else "；恢复失败，请使用备份 $backupPath"
            val details = (finalReadback as? StoreResult.Failed)?.error?.message
            return failed(StoreCodes.IO_WRITE, "迁移替换后复核失败${details?.let { "：$it" } ?: ""}$restoreNote", path)
        }
        return StoreResult.Ok(requireNotNull(finalPresets))
    }

    private val batchAssetPath: String get() = join(fs.dataDir, "batch-queue.v2.assets.json")
    private val batchAssets by lazy { BatchAssetFile(fs, batchAssetPath, maxDocumentBytes) }

    private inline fun <T> withQueueLock(action: () -> T): T =
        synchronized(DocumentWriteLocks.forPath(originalPath(DocumentKind.Batch))) { action() }

    fun saveBatch(queue: BatchQueue): StoreResult<Unit> = withQueueLock {
        val saved = saveWithAssets(DocumentKind.Batch, queue, DocumentAssets.Companion::collect,
            BatchCodec::encode, BatchCodec::decode)
        if (saved is StoreResult.Ok) batchAssets.release()
        saved
    }

    /** Keep the first and last snapshots standalone. Active large queues share immutable assets. */
    fun saveBatchProgress(queue: BatchQueue): StoreResult<Unit> = withQueueLock {
        if (queue.jobs.isEmpty() || queue.isSettled ||
            (!batchAssets.inUse && queue.jobs.none { it.status == BatchJobStatus.Running })
        ) return@withQueueLock saveBatch(queue)
        val path = resourcePath(DocumentKind.Batch)
        val pack = try {
            if (!fs.exists(path)) return@withQueueLock saveBatch(queue)
            val inputs = DocumentAssets.collect(queue)
            if (inputs.minimumBytes > maxDocumentBytes) return@withQueueLock saveBatch(queue)
            batchAssets.prepare(inputs) { assetPath, text -> saveAtLocked(assetPath, { text }) }
        } catch (failure: Exception) {
            return@withQueueLock failed(StoreCodes.IO_WRITE, "无法保存队列进度：${failure.message}",
                path, retryable = true, cause = failure)
        } ?: return@withQueueLock saveBatch(queue)
        saveAtLocked(path, { BatchCodec.encodeProgress(queue, pack) }, extraBytes = pack.bytes)
    }

    fun loadBatch(): StoreResult<BatchQueue> = withQueueLock {
        readDocument(DocumentKind.Batch) { path ->
            loadAt(path, DocumentKind.Batch) { root ->
                batchAssets.decode(root) { fs.fileSize(path) }
            }
        }
    }

    /** Writes one portable preset file (watermark bytes inside) to an arbitrary path. */
    fun exportPreset(preset: ProjectPreset, path: String): StoreResult<Unit> =
        saveAt(path, { PresetCodec.encodeDocument(preset) })

    fun importPreset(path: String): StoreResult<ProjectPreset> =
        loadAt(path, DocumentKind.PresetFile, PresetCodec::decodeDocument)

    // ---- write ------------------------------------------------------------

    private fun saveAt(path: String, encode: () -> String): StoreResult<Unit> = synchronized(DocumentWriteLocks.forPath(path)) {
        saveAtLocked(path, encode)
    }

    private fun saveAtLocked(
        path: String,
        encode: () -> String,
        validate: ((Map<String, Any?>) -> Unit)? = null,
        extraBytes: Long = 0,
    ): StoreResult<Unit> {
        val text = try {
            encode()
        } catch (t: Throwable) {
            return failed(StoreCodes.INTERNAL, "无法序列化文档：${t.message}", path, cause = t)
        }
        val bytes = text.encodeToByteArray()
        val temp = "$path.tmp"
        // The same bound as the read path: never publish a document the next launch
        // would refuse to open (an oversized file is already unreadable).
        if (bytes.size + extraBytes > maxDocumentBytes) {
            return failed(
                StoreCodes.IO_WRITE,
                "文档超过 ${limitLabel(maxDocumentBytes)} 上限（${bytes.size + extraBytes} 字节），未写入；原文件保持不变",
                path,
            )
        }

        val written = try {
            fs.writeBytes(temp, bytes)
        } catch (t: Throwable) {
            val note = cleanupNote(temp)
            return failed(StoreCodes.IO_WRITE, "写入临时文件失败：${t.message}$note", path, retryable = true, cause = t)
        }
        if (!written) {
            val note = cleanupNote(temp)
            return failed(StoreCodes.IO_WRITE, "写入临时文件失败$note", path, retryable = true)
        }

        val size = try {
            fs.fileSize(temp)
        } catch (t: Throwable) {
            val note = cleanupNote(temp)
            return failed(StoreCodes.IO_WRITE, "无法校验临时文件：${t.message}$note", path, retryable = true, cause = t)
        }
        if (size != bytes.size.toLong()) {
            val note = cleanupNote(temp)
            return failed(
                StoreCodes.IO_WRITE,
                "临时文件不完整（$size/${bytes.size} 字节），原文件保持不变$note",
                path,
                retryable = true,
            )
        }

        // Compare by streaming digest instead of reading the staged file back into a
        // second full ByteArray: a document embeds its watermark as base64 and can be
        // tens of MiB, and the whole point of the size check above is to avoid
        // materialising it twice.
        val expectedSha = Sha256.hex(bytes)
        val stagedSha = try {
            fs.sha256Of(temp)
        } catch (t: Throwable) {
            val note = cleanupNote(temp)
            return failed(StoreCodes.IO_WRITE, "无法读取并校验暂存文件：${t.message}$note", path, retryable = true, cause = t)
        } ?: run {
            val note = cleanupNote(temp)
            return failed(StoreCodes.IO_WRITE, "暂存文件无法读取；原文件保持不变$note", path, retryable = true)
        }
        if (!stagedSha.equals(expectedSha, ignoreCase = true)) {
            val note = cleanupNote(temp)
            return failed(StoreCodes.IO_WRITE, "暂存文件内容与待写入文档不一致；原文件保持不变$note", path, retryable = true)
        }
        try {
            // The hash proves the staged file holds exactly these bytes, so validating
            // the in-memory text also validates what landed on disk.
            val stagedRoot = ProductJson.parseRoot(text)
            if (stagedRoot.isEmpty()) throw ProductDecodeException("暂存 JSON 对象为空")
            validate?.invoke(stagedRoot)
        } catch (t: Throwable) {
            val note = cleanupNote(temp)
            return failed(StoreCodes.IO_WRITE, "暂存 JSON 结构无效；原文件保持不变：${t.message}$note", path, retryable = true, cause = t)
        }

        val replaced = try {
            fs.rename(temp, path)
        } catch (t: Throwable) {
            val note = cleanupNote(temp)
            return failed(StoreCodes.IO_WRITE, "替换文档失败：${t.message}$note", path, retryable = true, cause = t)
        }
        if (!replaced) {
            val note = cleanupNote(temp)
            return failed(StoreCodes.IO_WRITE, "替换文档失败（rename 未完成），原文件保持不变$note", path, retryable = true)
        }
        return StoreResult.Ok(Unit)
    }

    private fun cleanupNote(temp: String): String = try {
        fs.delete(temp)
        if (fs.exists(temp)) "；临时文件未能清理：$temp" else ""
    } catch (t: Throwable) {
        "；临时文件清理失败：${t.message}"
    }

    private fun restoreDocumentBytes(path: String, bytes: ByteArray): Boolean {
        val temp = "$path.restore.tmp"
        return try {
            if (!fs.writeBytes(temp, bytes) || fs.fileSize(temp) != bytes.size.toLong()) return false
            if (fs.readBytes(temp)?.contentEquals(bytes) != true) return false
            if (!fs.rename(temp, path)) return false
            fs.readBytes(path)?.contentEquals(bytes) == true
        } catch (_: Throwable) {
            false
        } finally {
            runCatching { fs.delete(temp) }
        }
    }

    // ---- read -------------------------------------------------------------

    /**
     * The one bounded document read. A file above [maxDocumentBytes] is refused
     * while reading (`limit + 1` bytes at most), so a corrupted download or a
     * copied media file fails as a structured error instead of OOM-killing the app.
     */
    private fun readTextAt(path: String): StoreResult<String> {
        val exists = try {
            fs.exists(path)
        } catch (t: Throwable) {
            return failed(StoreCodes.IO_READ, "无法访问文档：${t.message}", path, cause = t)
        }
        if (!exists) return StoreResult.Missing

        val bytes = try {
            fs.readBytesBounded(path, maxDocumentBytes)
        } catch (tooLarge: FileTooLargeException) {
            return failed(
                StoreCodes.IO_READ,
                "文档超过 ${limitLabel(tooLarge.limitBytes)} 上限，已拒绝读取（文件可能已被替换或损坏）",
                path,
            )
        } catch (t: Throwable) {
            return failed(StoreCodes.IO_READ, "读取文档失败：${t.message}", path, cause = t)
        } ?: return failed(StoreCodes.IO_READ, "文档存在但无法读取（权限或 IO 错误）", path)

        return try {
            StoreResult.Ok(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (t: Throwable) {
            failed(StoreCodes.IO_READ, "文档存在但不是有效 UTF-8：${t.message}", path, cause = t)
        }
    }

    private fun <T> loadAt(
        path: String,
        kind: DocumentKind,
        decode: (Map<String, Any?>) -> T,
    ): StoreResult<T> {
        val text = when (val read = readTextAt(path)) {
            is StoreResult.Ok -> read.value
            StoreResult.Missing -> return StoreResult.Missing
            is StoreResult.Failed -> return read
        }

        val root = try {
            ProductJson.parseRoot(text)
        } catch (t: Throwable) {
            return failed(kind.corruptCode, "文档已损坏：${t.message}", path, cause = t)
        }

        val documentId = root["document"] as? String
        if (documentId != kind.documentId) { 

            return failed(
                kind.corruptCode,
                "文档类型不符：期望 ${kind.documentId}，实际 ${documentId ?: "缺失"}",
                path,
            )
        }

        val targetVersion = if ((kind == DocumentKind.Project || kind == DocumentKind.Batch) &&
            path == resourcePath(kind)) RESOURCE_DOCUMENT_VERSION else kind.currentVersion
        var version = (root["schemaVersion"] as? Number)?.toInt()
            ?: return failed(kind.corruptCode, "缺少 schemaVersion", path)
        if (version > targetVersion) {
            return failed(
                kind.corruptCode,
                "文档版本过高（v$version > v${targetVersion}），请升级应用后再打开",
                path,
            )
        }

        var current = root
        var hops = 0
        while (version < targetVersion) {
            if (hops++ > 16) return failed(kind.corruptCode, "迁移链过长，已中止", path)
            val migration = migrations.firstOrNull { it.document == kind && it.fromVersion == version }
                ?: return failed(
                    kind.corruptCode,
                    "文档版本过旧（v$version < v${targetVersion}），没有可用的迁移入口",
                    path,
                )
            val migrated = try {
                migration.transform(current)
            } catch (t: Throwable) {
                return failed(
                    kind.corruptCode,
                    "文档迁移失败（v${migration.fromVersion}→v${migration.toVersion}）：${t.message}",
                    path,
                    cause = t,
                )
            }
            val next = (migrated["schemaVersion"] as? Number)?.toInt()
                ?: return failed(kind.corruptCode, "迁移未写入 schemaVersion", path)
            if (next <= version) {
                return failed(kind.corruptCode, "迁移未推进版本（v$version → v$next）", path)
            }
            if (next > targetVersion) {
                return failed(kind.corruptCode, "迁移越过目标版本（v$next > v${targetVersion}）", path)
            }
            current = migrated
            version = next
        }

        return try {
            StoreResult.Ok(decode(current))
        } catch (t: Throwable) {
            failed(kind.corruptCode, "文档字段无效：${t.message}", path, cause = t)
        }
    }

    private fun failed(
        code: String,
        message: String,
        path: String?,
        retryable: Boolean = false,
        cause: Throwable? = null,
    ): StoreResult.Failed = StoreResult.Failed(StoreError(code, message, path, retryable, cause))

    /** "N MB" for a production-sized bound, raw bytes for a small test bound. */
    private fun limitLabel(limitBytes: Int): String =
        if (limitBytes >= 1024 * 1024) "${limitBytes / 1024 / 1024} MB" else "$limitBytes 字节"

    private fun join(dir: String, name: String): String = dir.trimEnd('/', '\\') + "/" + name
}
