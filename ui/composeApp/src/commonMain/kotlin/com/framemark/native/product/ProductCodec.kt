package com.framemark.native.product

import kotlin.math.abs

/** Document ids written into every file; loading checks them before anything else. */
internal object Documents {
    const val PROJECT = "framemark.project"
    const val PRESETS = "framemark.presets"
    const val PRESET = "framemark.preset"
    const val BATCH = "framemark.batch"
}

/**
 * The long edge range the document codec guarantees to read back.
 *
 * The desktop UI is deliberately stricter ([64, 20000]); anything it allows must
 * live inside this range, or the app writes documents it cannot load.
 */
internal const val EXPORT_LONG_EDGE_FLOOR = 64
internal const val EXPORT_LONG_EDGE_CEIL = 200_000

private fun document(documentId: String, version: Int, body: String): String =
    "{\"document\":${ProductJson.quote(documentId)},\"schemaVersion\":$version,$body}"

internal fun encodeExport(settings: ExportSettings): String = buildString {
    append('{')
    append("\"format\":").append(ProductJson.quote(settings.format.id))
    append(",\"quality\":").append(settings.quality)
    append(",\"sizeMode\":").append(ProductJson.quote(settings.sizeMode.id))
    append(",\"longEdge\":").append(settings.longEdge?.toString() ?: "null")
    append(",\"filenamePattern\":").append(ProductJson.quote(settings.filenamePattern))
    append(",\"webpLossless\":").append(settings.webpLossless)
    // Omitted when false so a document that predates the field re-encodes byte for
    // byte (WireFormatFreezeTest).
    if (settings.preserveHdr) append(",\"preserveHdr\":true")
    append('}')
}

internal fun decodeExport(raw: Any?, where: String): ExportSettings {
    if (raw == null) return ExportSettings()
    val map = requireObject(raw, where)
    val formatId = map.requireString("format", where)
    val format = ExportFormat.fromId(formatId)
        ?: throw ProductDecodeException("$where.format 不支持：$formatId")
    val quality = map.requireInt("quality", where)
    if (quality !in 1..100) throw ProductDecodeException("$where.quality 超出 1..100：$quality")
    val sizeModeId = map.requireString("sizeMode", where)
    val sizeMode = ExportSizeMode.fromId(sizeModeId)
        ?: throw ProductDecodeException("$where.sizeMode 不支持：$sizeModeId")
    val longEdge = map.optionalInt("longEdge", where)
    if (sizeMode == ExportSizeMode.LongEdge && longEdge == null) {
        throw ProductDecodeException("$where.longEdge 缺失（自定义长边模式）")
    }
    // A value outside the representable range is a *preference* that an older
    // build could write (the UI used to accept 1..20000 while this decoder only
    // accepted 64..200000), not document corruption. Refusing to open the whole
    // project over a cosmetic number would lose the user's photos and designs, so
    // clamp instead of throwing.
    val safeLongEdge = longEdge?.coerceIn(EXPORT_LONG_EDGE_FLOOR, EXPORT_LONG_EDGE_CEIL)
    // A blank pattern is likewise a legal UI state (the field can be cleared), so
    // it falls back to the default rather than making the project unreadable.
    val pattern = map.optionalString("filenamePattern", where)?.takeIf { it.isNotBlank() }
        ?: "{photo}-{index}"
    return ExportSettings(
        format = format,
        quality = quality,
        sizeMode = sizeMode,
        longEdge = safeLongEdge,
        filenamePattern = pattern,
        webpLossless = map.optionalBool("webpLossless", where) ?: true,
        preserveHdr = map.optionalBool("preserveHdr", where) ?: false,
    )
}

private fun encodeAsset(asset: WatermarkAsset, inline: Boolean): String = buildString {
    append('{')
    append("\"name\":").append(ProductJson.quote(asset.name))
    append(",\"mimeType\":").append(ProductJson.quote(asset.mimeType))
    append(",\"widthPx\":").append(asset.widthPx)
    append(",\"heightPx\":").append(asset.heightPx)
    append(",\"sha256\":").append(ProductJson.quote(asset.sha256.lowercase()))
    if (inline) append(",\"data\":").append(ProductJson.quote(Base64Codec.encode(asset.bytes)))
    append('}')
}

private fun isSha256Hex(value: String): Boolean =
    value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }

internal fun decodeAsset(raw: Any?, where: String, assets: DecodedAssets? = null): WatermarkAsset {
    val map = requireObject(raw, where)
    val name = map.requireString("name", where)
    if (name.isBlank()) throw ProductDecodeException("$where.name 为空")
    val mimeType = map.requireString("mimeType", where)
    if (!mimeType.startsWith("image/")) throw ProductDecodeException("$where.mimeType 不是图片：$mimeType")
    val widthPx = map.requireInt("widthPx", where)
    val heightPx = map.requireInt("heightPx", where)
    if (widthPx <= 0 || heightPx <= 0) throw ProductDecodeException("$where 尺寸无效：${widthPx}x$heightPx")
    val sha256 = map.requireString("sha256", where)
    if (!isSha256Hex(sha256)) throw ProductDecodeException("$where.sha256 不是 64 位十六进制")
    if (assets != null && "data" in map) throw ProductDecodeException("$where 素材引用与内嵌数据冲突")
    val bytes = assets?.watermark(sha256.lowercase())
        ?: decodeWatermarkBytes(map.requireString("data", where), sha256, where)
    return WatermarkAsset(name, mimeType, widthPx, heightPx, sha256.lowercase(), bytes)
}

internal fun decodeWatermarkBytes(encoded: String, sha256: String, where: String): ByteArray {
    if (encoded.length > WatermarkAsset.MAX_BASE64_CHARS) {
        throw ProductDecodeException("$where.data 超过 ${WatermarkAsset.MAX_BYTES / 1024 / 1024}MB 上限")
    }
    val bytes = try {
        Base64Codec.decode(encoded)
    } catch (t: IllegalArgumentException) {
        throw ProductDecodeException("$where.data 不是合法 base64：${t.message}", t)
    }
    if (bytes.isEmpty()) throw ProductDecodeException("$where.data 解出空素材")
    if (bytes.size > WatermarkAsset.MAX_BYTES) {
        throw ProductDecodeException("$where.data 解出 ${bytes.size} 字节，超过上限")
    }
    val actual = Sha256.hex(bytes)
    if (!actual.equals(sha256, ignoreCase = true)) {
        throw ProductDecodeException("$where 水印素材校验失败：记录 $sha256，实际 $actual")
    }
    return bytes
}

private fun encodeOverlay(spec: ProjectWatermarkSpec, assets: DocumentAssets?): String = buildString {
    append('{')
    append("\"anchor\":").append(spec.anchor)
    append(",\"width\":").append(ProductJson.number(spec.width))
    append(",\"opacity\":").append(ProductJson.number(spec.opacity))
    append(",\"dx\":").append(ProductJson.number(spec.dx))
    append(",\"dy\":").append(ProductJson.number(spec.dy))
    if (spec.rotation != 0f) append(",\"rotation\":").append(ProductJson.number(spec.rotation))
    if (spec.photoAspect != 1.5f) append(",\"photoAspect\":").append(ProductJson.number(spec.photoAspect))
    append(",\"asset\":").append(encodeAsset(spec.asset, inline = assets == null))
    append('}')
}

internal fun decodeOverlay(raw: Any?, where: String, assets: DecodedAssets? = null): ProjectWatermarkSpec {
    val map = requireObject(raw, where)
    val anchor = map.requireInt("anchor", where)
    if (anchor !in 0..8) throw ProductDecodeException("$where.anchor 超出 0..8：$anchor")
    val width = map.requireFloat("width", where)
    if (width <= 0f || width > 1f) throw ProductDecodeException("$where.width 超出 (0,1]：$width")
    val opacity = map.requireFloat("opacity", where)
    if (opacity < 0f || opacity > 1f) throw ProductDecodeException("$where.opacity 超出 [0,1]：$opacity")
    val dx = map.requireFloat("dx", where)
    val dy = map.requireFloat("dy", where)
    if (abs(dx) > 4f || abs(dy) > 4f) throw ProductDecodeException("$where 位移超出 ±4 归一化范围")
    val rotation = map.optionalDouble("rotation", where)?.toFloat() ?: 0f
    if (!rotation.isFinite() || abs(rotation) > ProjectWatermarkSpec.MAX_ROTATION) {
        throw ProductDecodeException("$where.rotation 超出 ±${ProjectWatermarkSpec.MAX_ROTATION}：$rotation")
    }
    val photoAspect = map.optionalDouble("photoAspect", where)?.toFloat() ?: 1.5f
    if (!photoAspect.isFinite() || photoAspect <= 0.01f || photoAspect > 20f) {
        throw ProductDecodeException("$where.photoAspect 超出 (0.01,20]：$photoAspect")
    }
    return ProjectWatermarkSpec(
        decodeAsset(map["asset"], "$where.asset", assets),
        anchor,
        width,
        opacity,
        dx,
        dy,
        rotation,
        photoAspect,
    )
}

internal fun encodeDesign(design: PhotoDesign, assets: DocumentAssets? = null): String = buildString {
    append('{')
    append("\"cardId\":").append(ProductJson.quote(design.cardId))
    append(",\"styleId\":").append(design.styleId?.let(ProductJson::quote) ?: "null")
    design.theme?.let { append(",\"theme\":").append(ProductJson.quote(it)) }
    design.ratio?.let { append(",\"ratio\":").append(ProductJson.quote(it)) }
    design.fontScale?.let { append(",\"fontScale\":").append(ProductJson.number(it)) }
    design.logo?.let { append(",\"logo\":").append(ProductJson.quote(it)) }
    append(",\"baseDesign\":").append(design.baseDesign)
    append(",\"params\":").append(ProductJson.encodeValues(design.params))
    append(",\"text\":").append(ProductJson.encodeValues(design.text))
    append(",\"overlay\":").append(design.overlay?.let { encodeOverlay(it, assets) } ?: "null")
    // 空的图层栈不写这个键：没有自由画布的老文档保存后仍然逐字节不变。
    if (design.layers.isNotEmpty()) {
        append(",\"layers\":").append(CanvasLayers.encodeJson(design.layers, assets))
    }
    append('}')
}

internal fun decodeDesign(raw: Any?, where: String, assets: DecodedAssets? = null): PhotoDesign {
    val map = requireObject(raw, where)
    val cardId = map.requireString("cardId", where)
    if (cardId.isBlank()) throw ProductDecodeException("$where.cardId 为空")
    val theme = map.optionalString("theme", where)?.also {
        if (it.isBlank()) throw ProductDecodeException("$where.theme 为空")
        // AU1-05: a preset is shared input whose `theme` becomes an engine argv
        // element (`e2b --theme <value>`). One element carrying quotes or spaces is
        // re-split by the OS into several arguments, so only a value that survives
        // as a single argument is accepted here — the hand engine's six theme names
        // are a subset of that set, while the IR engine legitimately accepts its
        // own swatch ids (`glass`, `texture_*`, …).
        if (!EngineArgs.isArgvSafeLiteral(it)) {
            throw ProductDecodeException(
                "$where.theme 含有无法安全传给引擎的字符：'${it.take(32)}'（只接受字母/数字/-/_/.，长度不超过 64）",
            )
        }
    }
    val ratio = map.optionalString("ratio", where)?.also {
        if (it.isBlank()) throw ProductDecodeException("$where.ratio 为空")
    }
    val fontScale = map.optionalDouble("fontScale", where)?.also {
        if (it <= 0.0) throw ProductDecodeException("$where.fontScale 必须为正数")
    }
    // Empty was written by the auto-match control in an earlier build; it means
    // "not overridden", so recover it as null instead of making the project
    // unreadable. New writes normalize blank to null in PhotoDesign.withLogo.
    val logo = map.optionalString("logo", where)?.takeIf { it.isNotBlank() }
    val params = ProductJson.decodeValues(map["params"], "$where.params")
    val text = ProductJson.decodeValues(map["text"], "$where.text")
    val overlay = map["overlay"]?.let { decodeOverlay(it, "$where.overlay", assets) }
    val layers = CanvasLayers.decode(map["layers"], "$where.layers", assets)
    // Derived, not trusted: a document cannot claim "default" while carrying edits.
    val design = PhotoDesign(
        cardId = cardId,
        styleId = map.optionalString("styleId", where),
        theme = theme,
        ratio = ratio,
        fontScale = fontScale,
        logo = logo,
        params = params,
        text = text,
        overlay = overlay,
        layers = layers,
    )
    return design.copy(
        baseDesign = (map.optionalBool("baseDesign", where) ?: false) && design.isUntouched,
    )
}

private fun encodePhoto(photo: PhotoRef): String = buildString {
    append('{')
    append("\"id\":").append(ProductJson.quote(photo.id))
    append(",\"path\":").append(ProductJson.quote(photo.path))
    append(",\"displayName\":").append(ProductJson.quote(photo.displayName))
    append(",\"orientation\":").append(photo.orientation)
    append(",\"widthPx\":").append(photo.widthPx)
    append(",\"heightPx\":").append(photo.heightPx)
    append(",\"fingerprint\":").append(photo.fingerprint?.let(ProductJson::quote) ?: "null")
    // 只有转码导入才有原图路径；为空时**不写这个键**，老文档的字节保持不变。
    photo.sourcePath?.takeIf { it.isNotBlank() }?.let {
        append(",\"sourcePath\":").append(ProductJson.quote(it))
    }
    // 拍摄时间同样是可缺省的：没有 EXIF 的老照片不写键。
    photo.capturedAt?.takeIf { it.isNotBlank() }?.let {
        append(",\"capturedAt\":").append(ProductJson.quote(it))
    }
    append('}')
}

private fun decodePhoto(raw: Any?, where: String): PhotoRef {
    val map = requireObject(raw, where)
    val id = map.requireString("id", where)
    if (id.isBlank()) throw ProductDecodeException("$where.id 为空")
    val path = map.requireString("path", where)
    if (path.isBlank()) throw ProductDecodeException("$where.path 为空")
    val displayName = map.requireString("displayName", where)
    if (displayName.isBlank()) throw ProductDecodeException("$where.displayName 为空")
    val orientation = map.optionalInt("orientation", where) ?: 1
    if (orientation !in 0..8) throw ProductDecodeException("$where.orientation 超出 0..8：$orientation")
    val widthPx = map.optionalInt("widthPx", where) ?: 0
    val heightPx = map.optionalInt("heightPx", where) ?: 0
    if (widthPx < 0 || heightPx < 0) throw ProductDecodeException("$where 尺寸为负")
    return PhotoRef(
        id = id,
        path = path,
        displayName = displayName,
        orientation = orientation,
        widthPx = widthPx,
        heightPx = heightPx,
        fingerprint = map.optionalString("fingerprint", where),
        sourcePath = map.optionalString("sourcePath", where)?.takeIf { it.isNotBlank() },
        capturedAt = map.optionalString("capturedAt", where)?.takeIf { it.isNotBlank() },
    )
}

internal object ProjectCodec {
    fun encode(project: Project, assets: DocumentAssets? = DocumentAssets.collect(project).takeIf { it.hasRepeats }): String {
        require(project.sharedDesign?.overlay == null) {
            "默认设计不得携带水印（水印按照片独立，只有“应用到全部”才会复制）"
        }
        val body = buildString {
            append("\"id\":").append(ProductJson.quote(project.id))
            append(",\"activePhotoId\":").append(project.activePhotoId?.let(ProductJson::quote) ?: "null")
            append(",\"selectedCardId\":").append(project.selectedCardId?.let(ProductJson::quote) ?: "null")
            append(",\"createdAt\":").append(project.createdAt)
            append(",\"updatedAt\":").append(project.updatedAt)
            if (project.hiddenBatchIds.isNotEmpty()) {
                append(",\"hiddenBatchIds\":")
                append(project.hiddenBatchIds.sorted().joinToString(",", "[", "]", transform = ProductJson::quote))
            }
            if (project.hiddenRecentIds.isNotEmpty()) {
                append(",\"hiddenRecentIds\":")
                append(project.hiddenRecentIds.sorted().joinToString(",", "[", "]", transform = ProductJson::quote))
            }
            append(",\"export\":").append(encodeExport(project.exportSettings))
            append(",\"photos\":[")
            append(project.photos.joinToString(",") { encodePhoto(it) })
            append(']')
            fun writeDesigns(name: String, values: Map<String, PhotoDesign>) {
                append(',').append(ProductJson.quote(name)).append(":{")
                append(values.entries.sortedBy { it.key }.joinToString(",") { (photoId, design) ->
                    ProductJson.quote(photoId) + ":" + encodeDesign(design, assets)
                })
                append('}')
            }
            writeDesigns("designs", project.designs)
            if (project.canvasByPhoto.isNotEmpty()) writeDesigns("canvasByPhoto", project.canvasByPhoto)
            append(",\"sharedDesign\":")
            append(project.sharedDesign?.let { encodeDesign(it, assets) } ?: "null")
            assets?.let { append(",\"assets\":").append(it.encode()) }
        }
        val version = if (assets == null) PROJECT_SCHEMA_VERSION else RESOURCE_DOCUMENT_VERSION
        return document(Documents.PROJECT, version, body)
    }

    fun decode(root: Map<String, Any?>): Project {
        val assets = DecodedAssets.read(root)
        val id = root.requireString("id", "project")
        if (id.isBlank()) throw ProductDecodeException("project.id 为空")
        val photos = requireList(root["photos"] ?: throw ProductDecodeException("project.photos 缺失"), "project.photos")
            .mapIndexed { index, raw -> decodePhoto(raw, "project.photos[$index]") }
        if (photos.map { it.id }.toSet().size != photos.size) {
            throw ProductDecodeException("project.photos 含重复照片 id")
        }
        val activePhotoId = root.optionalString("activePhotoId", "project")
        if (activePhotoId != null && photos.none { it.id == activePhotoId }) {
            throw ProductDecodeException("project.activePhotoId 指向不存在的照片：$activePhotoId")
        }
        val photoIds = photos.mapTo(mutableSetOf()) { it.id }
        fun readDesigns(name: String): Map<String, PhotoDesign> {
            val raw = root[name] ?: return emptyMap()
            return requireObject(raw, "project.$name").mapValues { (photoId, value) ->
                if (photoId !in photoIds) throw ProductDecodeException("project.$name 含未知照片：$photoId")
                decodeDesign(value, "project.$name.$photoId", assets)
            }
        }
        val designs = readDesigns("designs")
        val canvases = readDesigns("canvasByPhoto").filter { (photoId, canvas) ->
            canvas.cardId == CANVAS_ID && canvas.overlay == null &&
                designs[photoId]?.let { it.cardId != CANVAS_ID } == true
        }
        val sharedDesign = root["sharedDesign"]?.let { raw ->
            val design = decodeDesign(raw, "project.sharedDesign", assets)
            if (design.overlay != null) {
                throw ProductDecodeException(
                    "project.sharedDesign 不得携带水印（水印按照片独立，只有“应用到全部”才会复制）",
                )
            }
            design
        }
        return Project(
            id = id,
            photos = photos,
            activePhotoId = activePhotoId,
            hiddenBatchIds = (root["hiddenBatchIds"] as? List<*>)?.filterIsInstance<String>()
                ?.toSet()?.intersect(photos.map { it.id }.toSet()).orEmpty(),
            hiddenRecentIds = (root["hiddenRecentIds"] as? List<*>)?.filterIsInstance<String>()
                ?.toSet()?.intersect(photos.map { it.id }.toSet()).orEmpty(),
            designs = designs,
            canvasByPhoto = canvases,
            sharedDesign = sharedDesign,
            selectedCardId = root.optionalString("selectedCardId", "project"),
            exportSettings = decodeExport(root["export"], "project.export"),
            createdAt = root.optionalLong("createdAt", "project") ?: 0,
            updatedAt = root.optionalLong("updatedAt", "project") ?: 0,
        )
    }
}

internal object PresetCodec {
    fun encodeLibrary(presets: List<ProjectPreset>): String =
        document(Documents.PRESETS, PRESET_SCHEMA_VERSION, "\"presets\":[" + presets.joinToString(",") { encodePreset(it) } + "]")

    fun decodeLibrary(root: Map<String, Any?>): List<ProjectPreset> {
        val raw = requireList(root["presets"] ?: throw ProductDecodeException("presets.presets 缺失"), "presets.presets")
        val ids = HashSet<String>()
        return raw.mapIndexed { index, entry ->
            val preset = decodePreset(entry, "presets.presets[$index]")
            if (!ids.add(preset.id)) throw ProductDecodeException("预设 id 重复：${preset.id}")
            preset
        }
    }

    fun encodeDocument(preset: ProjectPreset): String =
        document(Documents.PRESET, PRESET_SCHEMA_VERSION, "\"preset\":" + encodePreset(preset))

    fun decodeDocument(root: Map<String, Any?>): ProjectPreset =
        decodePreset(root["preset"] ?: throw ProductDecodeException("preset 缺失"), "preset")

    private fun encodePreset(preset: ProjectPreset): String = buildString {
        append('{')
        append("\"id\":").append(ProductJson.quote(preset.id))
        append(",\"name\":").append(ProductJson.quote(preset.name))
        append(",\"createdAt\":").append(preset.createdAt)
        append(",\"updatedAt\":").append(preset.updatedAt)
        append(",\"design\":").append(encodeDesign(preset.design))
        append(",\"export\":").append(encodePresetExport(preset.exportSettings))
        append('}')
    }

    /** JPEG quality is a machine preference and must not travel with a preset. */
    private fun encodePresetExport(settings: ExportSettings): String = buildString {
        append('{')
        append("\"format\":").append(ProductJson.quote(settings.format.id))
        append(",\"sizeMode\":").append(ProductJson.quote(settings.sizeMode.id))
        append(",\"longEdge\":").append(settings.longEdge?.toString() ?: "null")
        append(",\"filenamePattern\":").append(ProductJson.quote(settings.filenamePattern))
        append(",\"webpLossless\":").append(settings.webpLossless)
        if (settings.preserveHdr) append(",\"preserveHdr\":true")
        append('}')
    }

    private fun decodePreset(raw: Any?, where: String): ProjectPreset {
        val map = requireObject(raw, where)
        val id = map.requireString("id", where)
        if (id.isBlank()) throw ProductDecodeException("$where.id 为空")
        val name = map.requireString("name", where)
        if (name.isBlank()) throw ProductDecodeException("$where.name 为空")
        return ProjectPreset(
            id = id,
            name = name,
            design = decodeDesign(map["design"], "$where.design"),
            exportSettings = decodePresetExport(map["export"], "$where.export"),
            createdAt = map.optionalLong("createdAt", where) ?: 0,
            updatedAt = map.optionalLong("updatedAt", where) ?: 0,
        )
    }

    /** Accept old preset files that carried quality; new files default to 100. */
    private fun decodePresetExport(raw: Any?, where: String): ExportSettings {
        val map = requireObject(raw, where)
        val compatible = if ("quality" in map) map else map + ("quality" to 100)
        return decodeExport(compatible, where)
    }
}

internal object BatchCodec {
    fun encode(queue: BatchQueue, assets: DocumentAssets? = DocumentAssets.collect(queue).takeIf { it.hasRepeats }): String =
        encodeWithTable(queue, assets, null)

    fun encodeProgress(queue: BatchQueue, pack: BatchAssetFile.Reference): String =
        encodeWithTable(queue, pack.inputs, pack.sha)

    private fun encodeWithTable(queue: BatchQueue, assets: DocumentAssets?, reference: String?): String {
        val body = buildString {
            append("\"jobs\":[")
            queue.jobs.joinTo(this, ",") { encodeJob(it, assets) }
            append(']')
            if (reference != null) append(",\"assetPackSha256\":").append(ProductJson.quote(reference))
            else assets?.let { append(",\"assets\":").append(it.encode()) }
        }
        val version = if (assets == null) BATCH_SCHEMA_VERSION else RESOURCE_DOCUMENT_VERSION
        return document(Documents.BATCH, version, body)
    }

    fun decode(root: Map<String, Any?>): BatchQueue {
        val assets = DecodedAssets.read(root)
        val raw = requireList(root["jobs"] ?: throw ProductDecodeException("batch.jobs 缺失"), "batch.jobs")
        val ids = HashSet<String>()
        val jobs = raw.mapIndexed { index, entry ->
            val job = decodeJob(entry, "batch.jobs[$index]", assets)
            if (!ids.add(job.id)) throw ProductDecodeException("batch.jobs 含重复任务 id：${job.id}")
            job
        }
        return BatchQueue(jobs)
    }

    private fun encodeJob(job: BatchJob, assets: DocumentAssets?): String = buildString {
        append('{')
        append("\"id\":").append(ProductJson.quote(job.id))
        append(",\"photoPath\":").append(job.photoPath?.let(ProductJson::quote) ?: "null")
        append(",\"photoFingerprint\":").append(job.photoFingerprint?.let(ProductJson::quote) ?: "null")
        append(",\"displayName\":").append(ProductJson.quote(job.displayName))
    // 拍摄时间可缺省：老队列不写这个键，命名的行为与从前一致。
    job.capturedAt?.takeIf { it.isNotBlank() }?.let {
        append(",\"capturedAt\":").append(ProductJson.quote(it))
    }
        append(",\"design\":").append(encodeDesign(job.design, assets))
        append(",\"overlay\":").append(job.overlay?.let { encodeOverlay(it, assets) } ?: "null")
        append(",\"export\":").append(encodeExport(job.exportSettings))
        append(",\"status\":").append(ProductJson.quote(job.status.name))
        if (job.gallery.status != GalleryStatus.LocalOnly) {
            append(",\"galleryStatus\":").append(ProductJson.quote(job.gallery.status.name))
            job.gallery.uri?.let { append(",\"galleryUri\":").append(ProductJson.quote(it)) }
        }
        append(",\"attempts\":").append(job.attempts)
        append(",\"outputPath\":").append(job.outputPath?.let(ProductJson::quote) ?: "null")
        append(",\"nameIndex\":").append(job.nameIndex?.toString() ?: "null")
        append(",\"outputDirectory\":").append(job.outputDirectory?.let(ProductJson::quote) ?: "null")
        append(",\"preparedOutputPath\":").append(job.preparedOutputPath?.let(ProductJson::quote) ?: "null")
        append(",\"preparedOutputBytes\":").append(job.preparedOutputBytes?.toString() ?: "null")
        append(",\"preparedOutputSha256\":").append(job.preparedOutputSha256?.let(ProductJson::quote) ?: "null")
        append(",\"preparedInputKey\":").append(job.preparedInputKey?.let(ProductJson::quote) ?: "null")
        append(",\"error\":").append(
            job.error?.let { "{\"code\":${ProductJson.quote(it.code)},\"message\":${ProductJson.quote(it.message)}}" } ?: "null",
        )
        append(",\"createdAt\":").append(job.createdAt)
        append(",\"startedAt\":").append(job.startedAt?.toString() ?: "null")
        append(",\"finishedAt\":").append(job.finishedAt?.toString() ?: "null")
        append('}')
    }

    private fun decodeJob(raw: Any?, where: String, assets: DecodedAssets?): BatchJob {
        val map = requireObject(raw, where)
        val id = map.requireString("id", where)
        if (id.isBlank()) throw ProductDecodeException("$where.id 为空")
        val displayName = map.requireString("displayName", where)
        if (displayName.isBlank()) throw ProductDecodeException("$where.displayName 为空")
        val statusId = map.requireString("status", where)
        val status = BatchJobStatus.entries.firstOrNull { it.name == statusId }
            ?: throw ProductDecodeException("$where.status 不支持：$statusId")
        val galleryStatus = map.optionalString("galleryStatus", where)?.let { key ->
            GalleryStatus.entries.firstOrNull { it.name == key }
                ?: throw ProductDecodeException("$where.galleryStatus 不支持：$key")
        } ?: GalleryStatus.LocalOnly
        val gallery = GalleryPublication(galleryStatus, map.optionalString("galleryUri", where))
        val attempts = map.optionalInt("attempts", where) ?: 0
        if (attempts < 0) throw ProductDecodeException("$where.attempts 为负")
        val design = decodeDesign(map["design"], "$where.design", assets)
        // The overlay field is authoritative; an overlay still inside the design is
        // lifted instead of dropped so a legacy/buggy writer cannot lose the mark.
        val overlay = map["overlay"]?.let { decodeOverlay(it, "$where.overlay", assets) } ?: design.overlay
        val nameIndex = map.optionalInt("nameIndex", where)
        if (nameIndex != null && nameIndex < 1) throw ProductDecodeException("$where.nameIndex 小于 1")
        val outputDirectory = map.optionalString("outputDirectory", where)
        val preparedPath = map.optionalString("preparedOutputPath", where)
        val preparedBytes = map.optionalLong("preparedOutputBytes", where)
        val preparedSha = map.optionalString("preparedOutputSha256", where)
        val preparedInputKey = map.optionalString("preparedInputKey", where)
        val hasReceiptField = preparedPath != null || preparedBytes != null || preparedSha != null || preparedInputKey != null
        if (hasReceiptField && (preparedPath.isNullOrBlank() || preparedBytes == null || preparedBytes < 0 ||
                preparedSha == null || preparedSha.length != 64 || preparedInputKey.isNullOrBlank())
        ) {
            throw ProductDecodeException("$where 导出回执字段不完整")
        }
        val error = map["error"]?.let { rawError ->
            val errorMap = requireObject(rawError, "$where.error")
            val code = errorMap.requireString("code", "$where.error")
            if (code.isBlank()) throw ProductDecodeException("$where.error.code 为空")
            BatchJobError(code, errorMap.optionalString("message", "$where.error") ?: "")
        }
        return BatchJob(
            id = id,
            photoPath = map.optionalString("photoPath", where),
            photoFingerprint = map.optionalString("photoFingerprint", where),
            displayName = displayName,
            capturedAt = map.optionalString("capturedAt", where)?.takeIf { it.isNotBlank() },
            design = design.copy(overlay = null),
            overlay = overlay,
            exportSettings = decodeExport(map["export"], "$where.export"),
            status = status,
            attempts = attempts,
            outputPath = map.optionalString("outputPath", where),
            nameIndex = nameIndex,
            outputDirectory = outputDirectory,
            preparedOutputPath = preparedPath,
            preparedOutputBytes = preparedBytes,
            preparedOutputSha256 = preparedSha,
            preparedInputKey = preparedInputKey,
            error = error,
            createdAt = map.optionalLong("createdAt", where) ?: 0,
            startedAt = map.optionalLong("startedAt", where),
            finishedAt = map.optionalLong("finishedAt", where),
            gallery = gallery,
        )
    }
}
