package com.framemark.native.product

/**
 * Content belongs to a document, placement belongs to a design. A project and a queued
 * export must each remain recoverable without the other's files or the preview cache.
 * The engines and portable presets still use the original inline representation.
 */
internal const val RESOURCE_DOCUMENT_VERSION = 2

internal class DocumentAssets private constructor() {
    private val watermarks = linkedMapOf<String, ByteArray>()
    private val canvasIds = linkedMapOf<String, String>()
    var hasRepeats: Boolean = false
        private set
    var minimumBytes: Long = 0
        private set

    private fun add(spec: ProjectWatermarkSpec?) {
        val asset = spec?.asset ?: return
        val key = asset.sha256.lowercase()
        val first = watermarks[key]
        if (first == null) {
            watermarks[key] = asset.bytes
            minimumBytes += (asset.byteSize.toLong() + 2) / 3 * 4
        } else {
            require(first === asset.bytes || first.contentEquals(asset.bytes)) { "同一水印摘要对应的内容不一致" }
            hasRepeats = true
        }
    }

    private fun add(design: PhotoDesign) {
        add(design.overlay)
        for (layer in design.layers) {
            val url = layer.dataUrl ?: continue
            if (url in canvasIds) {
                hasRepeats = true
            } else {
                minimumBytes += url.length
                canvasIds[url] = Sha256.hex(url.encodeToByteArray())
            }
        }
    }

    fun canvasId(url: String): String = canvasIds.getValue(url)

    fun samePayloads(other: DocumentAssets): Boolean =
        canvasIds == other.canvasIds && watermarks.size == other.watermarks.size &&
            watermarks.all { (sha, original) ->
                val bytes = other.watermarks[sha]
                original === bytes || original.contentEquals(bytes)
            }

    fun encode(): String = buildString {
        append("{\"watermarks\":{")
        watermarks.entries.sortedBy { it.key }.forEachIndexed { i, (key, bytes) ->
            require(bytes.size in 1..WatermarkAsset.MAX_BYTES && Sha256.hex(bytes) == key) { "水印素材校验失败" }
            if (i > 0) append(',')
            append('"').append(key).append("\":\"").append(Base64Codec.encode(bytes)).append('"')
        }
        append("},\"canvas\":{")
        canvasIds.entries.sortedBy { it.value }.forEachIndexed { i, (url, key) ->
            if (i > 0) append(',')
            append('"').append(key).append("\":").append(ProductJson.quote(url))
        }
        append("}}")
    }

    companion object {
        fun collect(project: Project) = DocumentAssets().apply {
            project.designs.values.forEach { add(it) }
            project.canvasByPhoto.values.forEach { add(it) }
            project.sharedDesign?.let { add(it) }
        }

        fun collect(queue: BatchQueue) = DocumentAssets().apply {
            queue.jobs.forEach { add(it.design); add(it.overlay) }
        }
    }
}

/** Validate and decode each payload once. Unknown references are never silently rendered blank. */
internal class DecodedAssets private constructor(
    private val watermarks: Map<String, ByteArray>,
    private val canvas: Map<String, String>,
) {
    fun watermark(id: String): ByteArray = watermarks[id]
        ?: throw ProductDecodeException("工程缺失水印素材 $id")

    fun canvasUrl(id: String): String = canvas[id]
        ?: throw ProductDecodeException("工程缺失画布素材 $id")

    companion object {
        fun read(root: Map<String, Any?>): DecodedAssets? {
            if ((root["schemaVersion"] as? Number)?.toInt() != RESOURCE_DOCUMENT_VERSION) return null
            val assets = requireObject(root["assets"], "assets")
            val images = requireObject(assets["watermarks"], "assets.watermarks").mapValues { (sha, raw) ->
                val data = raw as? String ?: throw ProductDecodeException("水印素材数据无效")
                decodeWatermarkBytes(data, sha, "assets.watermarks")
            }
            val layers = requireObject(assets["canvas"], "assets.canvas").mapValues { (sha, raw) ->
                val url = raw as? String ?: throw ProductDecodeException("画布素材数据无效")
                if (Sha256.hex(url.encodeToByteArray()) != sha) throw ProductDecodeException("画布素材校验失败")
                url
            }
            return DecodedAssets(images, layers)
        }
    }
}
