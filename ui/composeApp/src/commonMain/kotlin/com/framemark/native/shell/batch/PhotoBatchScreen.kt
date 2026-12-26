package com.framemark.native.shell.batch

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.framemark.native.product.ExportSettings
import com.framemark.native.product.NoticeText
import com.framemark.native.theme.FmPalette
import com.framemark.native.theme.FmRadii
import com.framemark.native.theme.FmSpacing
import com.framemark.native.theme.FmType
import com.framemark.native.workflow.GhostButton
import com.framemark.native.workflow.PhonePhotoBatchQueue
import com.framemark.native.ui.preview.PhotoThumbnail
import com.framemark.native.workflow.batch.submitFeedbackLines

/**
 * 原尺寸 or a long edge, in the words the export sheet uses.
 *
 * 默认档是「原尺寸」，`longEdge` 那时是 null；早先这里按 `sizeMode` 分支却直接印
 * `settings.longEdge`，页脚于是出现「长边 null」。现在与 `PhoneExportOptions`
 * 同一句：`effectiveLongEdge` 为空就是原尺寸（长边档没填数时引擎也不缩放）。
 */
internal fun sizeLabel(settings: ExportSettings): String =
    settings.effectiveLongEdge?.let { "长边 $it px" } ?: "原尺寸"

/**
 * Batch export by photo: every row is one queued job with its own photo, border
 * design and watermark. The rows come from the persisted queue, so opening this
 * sheet after a restart shows the same jobs with the same statuses.
 */
@Composable
fun PhotoBatchScreen(
    queue: PhonePhotoBatchQueue,
    settings: ExportSettings,
    onClose: () -> Unit,
    onAddPhotos: () -> Unit = {},
) {
    val rows = queue.rows()
    val canStart = !queue.running && queue.runnableCount > 0

    Column(modifier = Modifier.fillMaxSize().padding(FmSpacing.lg)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text("批量导出 · 按照片", style = FmType.titleMedium, color = FmPalette.onSurface)
                Text(
                    text = "每张照片保留各自的设计。移除任务不会删除原图或已导出的照片。",
                    style = FmType.labelSmall,
                    color = FmPalette.onSurfaceMuted,
                )
            }
            Text(
                text = "关闭",
                style = FmType.labelMedium,
                color = FmPalette.onSurfaceSecondary,
                modifier = Modifier
                    .clip(RoundedCornerShape(FmRadii.pill))
                    .background(FmPalette.surfaceMuted)
                    .clickable(onClick = onClose)
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(FmSpacing.md))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = buildString {
                    append("本地完成 ${queue.doneCount} · 待导出 ${queue.pendingCount} · 失败 ${queue.failedCount}")
                    // Cancelled jobs are neither done nor failed; hiding them would make
                    // the queue totals silently disagree with the row list.
                    if (queue.cancelledCount > 0) append(" · 已取消 ${queue.cancelledCount}")
                },
                style = FmType.labelMedium,
                color = FmPalette.onSurfaceSecondary,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = if (queue.running) "导出中…" else "开始导出",
                style = FmType.labelMedium,
                color = if (canStart) FmPalette.onPrimary else FmPalette.onSurfaceMuted,
                modifier = Modifier
                    .clip(RoundedCornerShape(FmRadii.pill))
                    .background(if (canStart) FmPalette.primary else FmPalette.surfaceMuted)
                    .clickable(enabled = canStart) { queue.start() }
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            )
        }
        if (!queue.running && queue.doneCount + queue.failedCount + queue.cancelledCount > 0) {
            GhostButton("清除已结束记录（保留文件）", { queue.clearSettled() }, enabled = true)
        }
        queue.lastSubmit?.let { report ->
            submitFeedbackLines(
                selected = report.selected,
                added = report.added,
                undesigned = report.undesigned,
                duplicates = report.duplicates,
                rejected = report.rejected.size,
                tally = queue.tally(report),
            ).forEach { line ->
                Text(line, style = FmType.labelSmall, color = FmPalette.onSurfaceMuted)
            }
        }
        queue.error?.let { message ->
            NoticeText.human(message)?.let { text ->
                Text(text, style = FmType.labelSmall, color = FmPalette.onSurfaceSecondary)
            }
        }
        if (queue.resumed > 0) {
            Text(
                text = "上次中断的 ${queue.resumed} 个任务已回到待导出。",
                style = FmType.labelSmall,
                color = FmPalette.onSurfaceMuted,
            )
        }
        Spacer(Modifier.height(FmSpacing.sm))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (queue.running) GhostButton("完成当前后暂停", { queue.pause() }, enabled = true)
            else GhostButton("加入项目照片", onAddPhotos, enabled = true)
            GhostButton("取消待导出", { queue.cancelPending() }, enabled = queue.pendingCount > 0)
        }
        Spacer(Modifier.height(FmSpacing.sm))
        LazyColumn(
            modifier = Modifier.fillMaxWidth().weight(1f),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (rows.isEmpty()) item {
                Text(
                    "点「加入项目照片」，可以逐张移除后再导出。",
                    style = FmType.bodyMedium, color = FmPalette.onSurfaceMuted,
                    modifier = Modifier.padding(vertical = FmSpacing.md),
                )
            }
            items(rows, key = { it.jobId }) { row ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(FmRadii.card))
                        .background(FmPalette.surface)
                        .border(1.dp, FmPalette.outline, RoundedCornerShape(FmRadii.card))
                        .padding(FmSpacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 认照片靠图不靠文件名：`1000084839.jpg` 这种名字谁也认不出是哪一张。
                    // 缩略图与照片托盘的同一个加载器（平台降采样 + 这张图自己的缓存）。
                    PhotoThumbnail(
                        path = row.photoPath,
                        modifier = Modifier.size(44.dp),
                        maxEdge = 128,
                        cornerRadius = FmRadii.tile,
                    )
                    Spacer(Modifier.width(FmSpacing.md))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(row.photoName, style = FmType.bodyMedium, color = FmPalette.onSurface)
                        Text(
                            text = row.cardName + if (row.hasWatermark) " · 有水印" else " · 无水印",
                            style = FmType.labelSmall,
                            color = FmPalette.onSurfaceMuted,
                        )
                        Text(
                            text = "${sizeLabel(row.settings)} · ${row.settings.format.label}",
                            style = FmType.labelSmall,
                            color = FmPalette.onSurfaceMuted,
                        )
                        row.error?.let { message ->
                            NoticeText.human(message)?.let { text ->
                                Text(text, style = FmType.labelSmall, color = FmPalette.onSurfaceSecondary)
                            }
                        }
                    }
                    Spacer(Modifier.width(FmSpacing.sm))
                    Column(Modifier.widthIn(max = 112.dp), horizontalAlignment = Alignment.End) {
                        Text(
                            text = row.outputName ?: row.status,
                            overflow = TextOverflow.Ellipsis,
                            style = FmType.labelSmall,
                            color = if (row.status == "失败") FmPalette.onSurfaceSecondary else FmPalette.onSurfaceMuted,
                            maxLines = 2,
                        )
                        if (row.status == "失败" || row.retryGallery) {
                            Text(
                                text = if (row.retryGallery) "重试写入相册" else "重试",
                                style = FmType.labelMedium,
                                color = FmPalette.onSurface,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(FmRadii.pill))
                                    .background(FmPalette.surfaceMuted)
                                    .clickable { queue.retry(row.jobId) }
                                    .padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                        if (!queue.running) {
                            Text(
                                text = "移除",
                                style = FmType.labelMedium,
                                color = FmPalette.onSurfaceSecondary,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(FmRadii.pill))
                                    .background(FmPalette.surfaceMuted)
                                    .clickable { queue.removeJob(row.jobId) }
                                    .padding(horizontal = 14.dp, vertical = 9.dp),
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(FmSpacing.sm))
        Text(
            text = "当前编辑的导出设置：${settings.format.label} · ${sizeLabel(settings)}",
            style = FmType.labelSmall,
            color = FmPalette.onSurfaceMuted,
        )
    }
}
