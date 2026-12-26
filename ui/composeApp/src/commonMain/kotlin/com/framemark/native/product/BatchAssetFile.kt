package com.framemark.native.product

/**
 * While a large v2 queue runs, only its job records change. The queue file is
 * always the commit point. It contains either the full table or a digest of one
 * immutable sibling. The sibling alone can never bring any task back to life.
 *
 * Called under the queue's document lock. An existing file is never overwritten.
 */
internal class BatchAssetFile(
    private val fs: ProductFileSystem,
    private val path: String,
    private val limit: Int,
) {
    data class Reference(val sha: String, val bytes: Long, val inputs: DocumentAssets)

    private var active: Reference? = null
    private var leftoverSha: String? = null
    val inUse: Boolean get() = active != null

    /** Null means a self-contained write is preferable, e.g. when the inputs changed. */
    fun prepare(inputs: DocumentAssets, stage: (String, String) -> StoreResult<Unit>): Reference? {
        active?.let { ref ->
            if (!ref.inputs.samePayloads(inputs)) return null
            check(fs.fileSize(path) == ref.bytes && fs.sha256Of(path) == ref.sha) {
                "队列素材文件丢失或已改变"
            }
            return ref
        }
        if (inputs.minimumBytes < MIN_PACKED_BYTES) return null
        val text = inputs.encode()
        val data = text.encodeToByteArray()
        val digest = Sha256.hex(data)
        if (fs.exists(path)) {
            // An interruption may leave a complete but unreferenced file. Adopt it
            // only when it is exactly the payload we were about to commit.
            if (fs.fileSize(path) != data.size.toLong() || fs.sha256Of(path) != digest) return null
        } else {
            val staged = stage(path, text)
            if (staged !is StoreResult.Ok) {
                error((staged as? StoreResult.Failed)?.error?.message ?: "队列素材暂存失败")
            }
        }
        return Reference(digest, data.size.toLong(), inputs).also { active = it }
    }

    fun decode(root: Map<String, Any?>, fileSize: () -> Long): BatchQueue {
        if ("assetPackSha256" !in root) {
            val queue = BatchCodec.decode(root)
            active = null
            // The process may have stopped between two renames or before final cleanup.
            // A leftover never controls recovery. Only remember one proven to be ours.
            leftoverSha = if ("assets" in root) runCatching {
                if (!fs.exists(path)) return@runCatching null
                val expected = Sha256.hex(DocumentAssets.collect(queue).encode().encodeToByteArray())
                expected.takeIf { fs.sha256Of(path) == it }
            }.getOrNull() else null
            return queue
        }
        val sha = root.requireString("assetPackSha256", "batch")
        require((root["schemaVersion"] as? Number)?.toInt() == RESOURCE_DOCUMENT_VERSION &&
            "assets" !in root && sha.length == 64) { "队列素材引用无效" }
        val queueBytes = fileSize()
        require(queueBytes in 1L until limit.toLong()) { "队列文件大小无效" }
        val payload = fs.readBytesBounded(path, limit - queueBytes.toInt())
            ?: throw ProductDecodeException("队列素材文件无法读取")
        require(Sha256.hex(payload) == sha) { "队列素材文件校验失败" }
        val table = ProductJson.parseRoot(payload.decodeToString(throwOnInvalidSequence = true))
        val restored = BatchCodec.decode((root - "assetPackSha256") + ("assets" to table))
        active = Reference(sha, payload.size.toLong(), DocumentAssets.collect(restored))
        leftoverSha = null
        return restored
    }

    /** Remove only a known payload, and only after a complete queue replacement. */
    fun release() {
        val owned = active?.sha ?: leftoverSha ?: return
        active = null
        leftoverSha = null
        runCatching {
            if (fs.exists(path) && fs.sha256Of(path) == owned) fs.delete(path)
        }
    }

    private companion object {
        // A small document costs less to replace directly than to manage a second file.
        const val MIN_PACKED_BYTES = 256 * 1024
    }
}
