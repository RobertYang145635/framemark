package com.framemark.native.shell

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.framemark.BuildConfig
import com.framemark.native.product.backup.BackupWorkspace
import com.framemark.native.workflow.backup.ProjectTransfer
import com.framemark.native.workflow.backup.TransferSummary
import com.framemark.native.product.backupWorkspaces
import com.framemark.native.product.update.installStableApp
import com.framemark.native.product.update.stableLaunchIntent
import com.framemark.native.theme.findComponentActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext

private fun localPicker(save: Boolean): Intent {
    val command = if (save) Intent.ACTION_CREATE_DOCUMENT else Intent.ACTION_OPEN_DOCUMENT
    return Intent(command).apply {
        addCategory(Intent.CATEGORY_OPENABLE)
        putExtra(Intent.EXTRA_LOCAL_ONLY, true)
        type = if (save) "application/zip" else "*/*"
        if (save) {
            val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
            putExtra(Intent.EXTRA_TITLE, "FrameMark-备份-$stamp.zip")
        }
    }
}

@Composable
internal actual fun rememberPhoneTransfer(
    store: PhoneProjectStore,
    busy: Boolean,
    beforeReopen: () -> Unit,
): (() -> Unit)? {
    val context = LocalContext.current
    val activity = context.findComponentActivity() ?: return null
    val bridge = BuildConfig.LEGACY_TRANSITION
    val prefs = remember { context.getSharedPreferences("migration-onboarding", Context.MODE_PRIVATE) }
    var open by rememberSaveable { mutableStateOf(bridge && !prefs.getBoolean("seen", false)) }
    val scope = rememberCoroutineScope()
    val service = remember(store) { ProjectTransfer(context.backupWorkspaces()) }
    val resolver = context.contentResolver
    var working by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var failure by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<TransferSummary?>(null) }
    var preview by remember { mutableStateOf<ProjectTransfer.Preview?>(null) }
    var previous by remember { mutableStateOf<List<BackupWorkspace>>(emptyList()) }
    var launchStable by remember { mutableStateOf<Intent?>(null) }

    DisposableEffect(activity) {
        val resumed = LifecycleEventObserver { _, event ->
            if (bridge && event == Lifecycle.Event.ON_RESUME) launchStable = stableLaunchIntent(activity)
        }
        activity.lifecycle.addObserver(resumed)
        onDispose {
            activity.lifecycle.removeObserver(resumed)
            // Unconfirmed slots are safe to release even if an Activity is being destroyed.
            preview?.let { abandoned ->
                java.util.concurrent.ForkJoinPool.commonPool().execute { runCatching { abandoned.close() } }
            }
        }
    }

    fun notice(text: String?, error: Boolean = false) {
        failure = error
        message = text
    }

    fun runTask(initial: String, task: suspend () -> Unit) {
        if (working) return
        if (busy) {
            notice("批量导出进行中，请在队列暂停或完成后再试。", true)
            return
        }
        working = true
        notice(initial)
        scope.launch {
            try {
                check(withContext(Dispatchers.IO) { store.flushBlocking() }) { "当前修改尚未保存，请检查手机空间" }
                task()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val reason = when (error) {
                    is java.util.zip.ZipException -> "压缩包不完整或已损坏，请重新选择"
                    is SecurityException -> "无法访问此文件，请选择手机本地的文件"
                    is java.io.IOException -> "文件读写失败，请检查文件和手机空间"
                    else -> error.message?.take(160)?.takeUnless { it.startsWith("Failed requirement") }
                        ?: "文件内容无效或版本不受支持"
                }
                notice("$reason。当前工程已保留。", true)
            } finally {
                working = false
            }
        }
    }

    fun progress(): (String, Long) -> Unit {
        var last = -1L
        var label = ""
        return { action, bytes ->
            val mib = bytes / (1024 * 1024)
            if (label != action || last != mib) {
                label = action
                last = mib
                message = if (mib == 0L) action else "$action · $mib MB"
            }
        }
    }

    fun openInput(uri: Uri) = requireNotNull(resolver.openInputStream(uri)) { "无法打开备份文件" }

    fun prepare(load: suspend () -> ProjectTransfer.Preview) = runTask("正在检查备份") {
        var pending: ProjectTransfer.Preview? = null
        try {
            withContext(Dispatchers.IO) { pending = load() }
            preview = pending
            pending = null
            notice(null)
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.IO) { pending?.close() }
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        open = true
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            saved = null
            runTask("正在整理工程") {
                val report = progress()
                saved = withContext(Dispatchers.IO) {
                    val job = coroutineContext
                    service.backup(
                        { requireNotNull(resolver.openOutputStream(uri, "wt")) { "无法写入选定的位置" } },
                        { openInput(uri) },
                    ) { text, bytes -> job.ensureActive(); report(text, bytes) }
                }
                notice("备份已保存并通过回读校验")
            }
        } else notice("已取消备份")
    }
    val restore = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        open = true
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null) {
            val report = progress()
            prepare {
                val job = coroutineContext
                service.prepare(openInput(uri)) { text, bytes -> job.ensureActive(); report(text, bytes) }
            }
        } else notice("已取消选择")
    }

    fun dismiss() {
        if (working) return
        val staged = preview
        if (staged != null) {
            scope.launch(Dispatchers.IO) { staged.close() }
            preview = null
            notice("已取消切换，当前工程已保留")
        } else {
            if (bridge) prefs.edit().putBoolean("seen", true).apply()
            open = false
            notice(null)
        }
    }

    fun launch(intent: Intent) {
        runCatching { activity.startActivity(intent) }
            .onFailure { notice("没有可以打开此地址的应用，请试试其他下载方式。", true) }
    }

    if (open) {
        androidx.compose.runtime.LaunchedEffect(service) {
            previous = withContext(Dispatchers.IO) { service.previous() }
            if (bridge) launchStable = stableLaunchIntent(context)
        }
        TransferDialog(
            bridge = bridge,
            preview = preview?.summary,
            saved = saved,
            working = working,
            previous = previous,
            message = message,
            failure = failure,
            canLaunch = launchStable != null,
            onDismiss = ::dismiss,
            onSave = {
                runCatching { export.launch(localPicker(true)) }
                    .onFailure { notice("无法打开系统文件选择器。请启用系统文件管理器后重试。", true) }
            },
            onRestore = {
                runCatching { restore.launch(localPicker(false)) }
                    .onFailure { notice("无法打开系统文件选择器。请启用系统文件管理器后重试。", true) }
            },
            onPrevious = { slot -> prepare { service.inspectPrevious(slot) } },
            onConfirm = {
                val pending = preview
                if (pending != null) runTask("正在切换工程") {
                    withContext(Dispatchers.IO) { service.confirm(pending) }
                    preview = null
                    beforeReopen()
                    activity.recreate()
                }
            },
            onDownload = {
                val installed = launchStable
                if (installed != null) {
                    launch(installed)
                } else runTask("正在获取正式版清单") {
                    val report = progress()
                    val error = withContext(Dispatchers.IO) {
                        installStableApp { count, _ -> report("正在下载正式版", count) }
                    }
                    notice(error ?: "请在系统安装页面确认。安装后打开 FrameMark，进入「设置 → 备份与迁移」。", error != null)
                }
            },
            onLink = { launch(Intent(Intent.ACTION_VIEW, Uri.parse(it))) },
        )
    }
    return { open = true }
}
