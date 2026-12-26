package com.framemark.native.workflow

import com.framemark.native.engine.contract.NativeRenderApi
import com.framemark.native.product.GalleryPublication
import com.framemark.native.product.GalleryStatus
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal val GalleryPublication.message: String?
    get() = when (status) {
        GalleryStatus.LocalOnly -> null
        GalleryStatus.Unconfirmed -> "本地已保存，尚未确认相册写入结果"
        GalleryStatus.Published -> "已写入相册"
        GalleryStatus.Failed -> "本地已保存，相册写入失败，可单独重试"
        GalleryStatus.Unsupported -> "本地已保存，当前 Android 版本仅支持本地文件及分享"
    }

/** An album failure never turns an already committed local file into a failed render. */
internal suspend fun NativeRenderApi.publishLocalOutput(
    path: String,
    previous: GalleryPublication? = null,
): GalleryPublication = try {
    exportCommitted(path, previous)
} catch (cancelled: CancellationException) {
    throw cancelled
} catch (_: Exception) {
    GalleryPublication(GalleryStatus.Failed)
}

/** A retry may only publish the bytes which the completed single export originally produced. */
internal suspend fun ExportResult.retryPublication(
    platform: WorkflowPlatform, api: NativeRenderApi,
): GalleryPublication? = withContext(Dispatchers.IO) {
    if (!gallery.retryable && !gallery.published) return@withContext null
    if (!matchesCommittedFile(platform, path, bytes.toLong(), outputSha256)) return@withContext null
    api.publishLocalOutput(path, gallery)
}
