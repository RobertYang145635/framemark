package com.framemark.native.shell

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.framemark.R
import com.framemark.native.product.backup.BackupWorkspace
import com.framemark.native.workflow.backup.TransferSummary
import com.framemark.native.product.update.UpdateUrls
import com.framemark.native.theme.FmPalette
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
internal fun TransferDialog(
    bridge: Boolean,
    preview: TransferSummary?,
    saved: TransferSummary?,
    working: Boolean,
    previous: List<BackupWorkspace>,
    message: String?,
    failure: Boolean,
    canLaunch: Boolean,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
    onRestore: () -> Unit,
    onPrevious: (BackupWorkspace) -> Unit,
    onConfirm: () -> Unit,
    onDownload: () -> Unit,
    onLink: (String) -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false,
            dismissOnBackPress = !working, dismissOnClickOutside = !working && preview == null),
    ) {
        Column(
            modifier = Modifier.widthIn(max = 436.dp).fillMaxWidth().padding(18.dp)
                .background(FmPalette.surface, RoundedCornerShape(22.dp)).padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(when {
                preview != null -> "确认切换工程"
                bridge -> "将作品迁到正式版"
                else -> "备份与迁移"
            }, color = FmPalette.onSurface, fontSize = 21.sp, fontWeight = FontWeight.SemiBold)
            Column(
                modifier = Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (preview != null) {
                    SummaryCard(preview)
                    Hint("切换后将重新打开首页。两个工程会分别保留，不会合并。你可以在「备份与迁移」中切回。")
                    Hint("请先核对照片、水印、预设和批量记录，确认完整后再考虑卸载旧版。")
                    TransferButton("确认切换并打开", !working, onConfirm)
                } else {
                    if (bridge) {
                        Hint("先保留这个迁移版。正式版会单独安装，原有作品仍在这里。")
                    }
                    Hint("备份包含工程、原图副本、水印、画布图层、预设、Logo、设置和批量记录。文件未加密，请存到本机「下载」目录，妥善保管。")
                    if (saved != null) SummaryCard(saved)
                    TransferButton(when {
                        saved != null -> "重新保存备份"
                        bridge -> "1　保存本机备份"
                        else -> "保存本机备份"
                    }, !working, onSave)
                    if (!bridge) {
                        Text("从旧版迁入", color = FmPalette.onSurface, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                        Hint("只选择自己导出的 FrameMark 备份 ZIP。校验后，会先显示照片和预设数量。")
                        TransferButton("选择备份并检查", !working, onRestore)
                    } else {
                        TransferButton(if (canLaunch) "2　打开正式版" else "2　下载并安装正式版", !working, onDownload)
                        Hint("3　打开正式版，在「设置 → 备份与迁移」中选择刚保存的 ZIP。确认作品都能打开，再卸载迁移版。")
                        BackupLinks(!working, onLink)
                    }
                    if (previous.isNotEmpty()) {
                        Text("本机保留的工程", color = FmPalette.onSurface, fontWeight = FontWeight.SemiBold)
                        previous.forEachIndexed { index, slot ->
                            val date = remember(slot) {
                                SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(slot.data.lastModified()))
                            }
                            TextButton(onClick = { onPrevious(slot) }, enabled = !working) {
                                Text(if (index == 0) "切回上一个工程　$date" else "打开保留的工程　$date",
                                    color = FmPalette.primary)
                            }
                        }
                    }
                }
            }
            if (working) LinearProgressIndicator(Modifier.fillMaxWidth(), color = FmPalette.primary)
            if (message != null) Text(message, fontSize = 14.sp, lineHeight = 20.sp,
                color = if (failure) FmPalette.error else FmPalette.primary)
            TextButton(onClick = onDismiss, enabled = !working, modifier = Modifier.align(Alignment.End)) {
                Text(if (preview == null) "关闭" else "取消切换", color = FmPalette.onSurfaceMuted)
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Text(text, fontSize = 14.sp, lineHeight = 21.sp, color = FmPalette.onSurfaceMuted)
}

@Composable
private fun TransferButton(label: String, enabled: Boolean, action: () -> Unit) {
    Button(
        onClick = action, enabled = enabled,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
        shape = RoundedCornerShape(13.dp),
        colors = ButtonDefaults.buttonColors(containerColor = FmPalette.primary, contentColor = FmPalette.onPrimary),
    ) {
        Text(label, fontSize = 15.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun SummaryCard(report: TransferSummary) {
    Column(Modifier.fillMaxWidth().background(FmPalette.primarySoft, RoundedCornerShape(12.dp)).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("${report.photos} 张照片　${report.presets} 个预设　${report.logos} 个 Logo",
            color = FmPalette.onSurface, fontWeight = FontWeight.Medium, fontSize = 15.sp)
        val mib = (report.bytes + 1048575) / 1048576
        Hint("${report.jobs} 条任务 · ${report.outputs} 份成片 · 约 $mib MB")
        if (report.missingOutputs > 0) {
            Text("有 ${report.missingOutputs} 份成片的本机副本缺失，已保留任务记录。请到原手机相册核对。",
                color = FmPalette.error, fontSize = 14.sp)
        }
    }
}

@Composable
private fun BackupLinks(enabled: Boolean, onLink: (String) -> Unit) {
    var show by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
        TextButton(onClick = { show = !show }, enabled = enabled) {
            Text(if (show) "收起备用下载" else "其他下载方式与二维码", color = FmPalette.primary)
        }
        if (show) {
            Hint("二维码和下方链接使用第三方镜像。推荐优先使用上方可校验签名的安装按钮。")
            Image(painterResource(R.drawable.fm_stable_092), contentDescription = "正式版 0.9.2 下载二维码",
                modifier = Modifier.padding(top = 10.dp).size(178.dp))
            Row {
                UpdateUrls.MIRRORS.take(2).forEachIndexed { index, mirror ->
                    TextButton(onClick = { onLink(mirror + UpdateUrls.MIGRATION_APK) }, enabled = enabled) {
                        Text("备用下载 ${index + 1}", color = FmPalette.primary)
                    }
                }
            }
        }
    }
}
