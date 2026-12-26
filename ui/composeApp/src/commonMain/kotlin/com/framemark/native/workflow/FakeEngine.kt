package com.framemark.native.workflow

import com.framemark.native.catalog.model.LibraryCard
import com.framemark.native.product.ExportFormat
import com.framemark.native.product.ExportSettings
import com.framemark.native.catalog.PreviewAssets
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.framemark.native.product.FmLog

/** Sample renderer for the explicit demo path. No source photo is opened. */
object FakeEngine {
    /** Historical placeholder size when the document has no long edge yet. */
    private const val DEFAULT_SAMPLE_LONG_EDGE = 1600

    suspend fun export(card: LibraryCard, settings: ExportSettings): ExportResult =
        withContext(Dispatchers.Default) {
            val platform = WorkflowEnv.platform
                ?: throw IllegalStateException("no local storage")
            // The product document may not carry a long edge yet; the placeholder sample
            // keeps the historical 1600 px default.
            val longEdge = (settings.longEdge ?: DEFAULT_SAMPLE_LONG_EDGE).coerceIn(400, 4096)
            val width = longEdge
            val height = (longEdge * 3) / 4

            var bytes = if (settings.format == ExportFormat.WebP) {
                // No placeholder WebP encoder: fall through to the honest
                // preview-copy path instead of writing JPEG bytes as .webp.
                null
            } else {
                platform.encodeSampleImage(width, height, settings.format.toSampleFormat(), settings.quality)
            }
            var formatLabel = settings.format.label
            var extension = settings.format.extension
            var resultWidth: Int? = width
            var resultHeight: Int? = height
            var note: String? = null

            if (bytes == null) {
                // Platform has no encoder for this format: copy the border preview
                // and label the file honestly.
                bytes = PreviewAssets.loadBytes(card)
                formatLabel = "WebP"
                extension = "webp"
                resultWidth = null
                resultHeight = null
                note = "预览图副本"
            }

            val path = ExportNaming.exportPath(platform, settings.filenamePattern, card.name, null, extension)
            check(platform.writeBytes(path, bytes)) { "cannot write sample file" }
            FmLog.info("FM_FAKE_EXPORT") { "path=$path bytes=${bytes.size} format=$formatLabel" }
            ExportResult(
                path = path,
                fileName = path.substringAfterLast('/').substringAfterLast('\\'),
                bytes = bytes.size,
                width = resultWidth,
                height = resultHeight,
                formatLabel = formatLabel,
                note = note,
            )
        }

    /** Filename shown in the sheet before the sample is generated. */
    fun previewName(pattern: String, cardName: String): String = ExportNaming.previewName(pattern, cardName)
}
