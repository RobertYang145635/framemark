package com.framemark.native.product.update

import com.framemark.BuildConfig
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * Android 的更新检查 HTTP GET。只在协程的 IO 调度器上调用；任何异常都按
 * 「这个源不可用」返回 null，由 [UpdateUrls.apiCandidates] 的候选顺序继续重试。
 */
actual fun fetchUrlText(url: String): String? = runCatching {
    val connection = URL(url).openConnection() as HttpURLConnection
    connection.connectTimeout = 8000
    connection.readTimeout = 8000
    connection.instanceFollowRedirects = true
    connection.setRequestProperty("User-Agent", "FrameMark-UpdateCheck")
    connection.setRequestProperty("Accept", "application/vnd.github+json")
    try {
        if (connection.responseCode !in 200..299) return@runCatching null
        connection.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
    } finally {
        connection.disconnect()
    }
}.getOrNull()


private var updateContext: Context? = null

/** MainActivity 启动时注入 applicationContext（安装 APK 需要 Context）。 */
fun installUpdateContext(context: Context) {
    updateContext = context.applicationContext
}

actual fun updatePlatform(): UpdatePlatform = UpdatePlatform.Android

/**
 * 下载 -> SHA-256 -> 签名比对 -> PackageInstaller。返回 null 表示系统安装确认页已拉起；
 * 否则返回一条可读原因，由 UI 显示并保留「打开发布页」兜底。
 */
actual fun installUpdate(asset: UpdateAsset, versionName: String, onProgress: (Long, Long) -> Unit): String? {
    if (BuildConfig.LEGACY_TRANSITION) return "请通过「备份与迁移」单独安装正式版"
    return installVerified(asset, versionName, false, onProgress)
}

private const val STABLE_PACKAGE = "com.framemark.native"
private const val STABLE_CERT = "a3f8e1d9b22b92cc687c85cc4648f92678a01a50d99fe249cdedd2a7422c873f"

@Suppress("DEPRECATION")
private fun PackageInfo.isStable(): Boolean {
    val signature = signatures?.singleOrNull() ?: return false
    val cert = java.security.MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
        .joinToString("") { "%02x".format(it) }
    return packageName == STABLE_PACKAGE && versionCode >= 63 && cert == STABLE_CERT
}

@Suppress("DEPRECATION")
internal fun stableLaunchIntent(context: Context): Intent? = runCatching {
    val pm = context.packageManager
    if (pm.getPackageInfo(STABLE_PACKAGE, PackageManager.GET_SIGNATURES).isStable()) {
        pm.getLaunchIntentForPackage(STABLE_PACKAGE)
    } else null
}.getOrNull()

/** An explicit, separately labelled install. The trust anchor is pinned in the bridge itself. */
internal suspend fun installStableApp(onProgress: (Long, Long) -> Unit): String? {
    check(BuildConfig.LEGACY_TRANSITION)
    val outcome = checkForUpdate("0.9.1", UpdateSource.Mirror, UpdatePlatform.Android)
    val release = (outcome as? UpdateCheckOutcome.Available)?.manifest
        ?: return "暂时无法读取正式版清单，请用下方的备用下载"
    val asset = release.android ?: return "找不到正式版安装包"
    if (release.channel != "stable" || release.versionCode < 63 ||
        !asset.url.startsWith(UpdateUrls.RELEASE_PAGE + "/download/") ||
        !asset.sha256.matches(Regex("[0-9A-Fa-f]{64}"))) return "正式版清单不完整"
    return installVerified(asset, release.versionName, true, onProgress)
}

private fun installVerified(
    asset: UpdateAsset,
    versionName: String,
    separateStable: Boolean,
    onProgress: (Long, Long) -> Unit,
): String? {
    val context = updateContext ?: return "当前无法获取应用上下文"
    if (!versionName.matches(Regex("[0-9A-Za-z._-]{1,64}"))) return "更新版本号无效"
    if (!context.packageManager.canRequestPackageInstalls()) {
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:${context.packageName}"),
                    ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                )
            }
        }
        return "已打开「安装未知应用」设置，允许后回来再点一次「下载并安装」"
    }
    val name = "FrameMark-$versionName.apk"
    val apk = File(context.cacheDir, "updates/$name")
    val part = File(apk.path + ".part")
    part.parentFile?.mkdirs()
    part.delete()
    apk.delete()

    // 直接下载：OPPO 的 DownloadManager 会把文件写成 .oplusdownload 且不更新系统
    // 状态列，轮询永远等不到完成；自己下载 + 按清单大小判断更可控。
    return runCatching {
        var downloaded = false
        var lastError = "下载失败"
        for (candidate in UpdateUrls.assetCandidates(asset.url, asset.mirrors)) {
            downloaded = runCatching {
                val existing = if (part.isFile) part.length() else 0L
                val connection = java.net.URL(candidate).openConnection() as HttpURLConnection
                connection.connectTimeout = 15_000
                connection.readTimeout = 60_000
                connection.instanceFollowRedirects = true
                connection.setRequestProperty("User-Agent", "FrameMark-Update")
                if (existing > 0) connection.setRequestProperty("Range", "bytes=$existing-")
                try {
                    if (connection.responseCode !in 200..299) return@runCatching false
                    val append = existing > 0 && connection.responseCode == 206
                    if (connection.responseCode == 206 && connection.getHeaderField("Content-Range")
                        ?.startsWith("bytes $existing-") != true) return@runCatching false
                    var done = if (append) existing else 0L
                    val total = asset.size.takeIf { it > 0 } ?: (done + connection.contentLengthLong)
                    connection.inputStream.use { input ->
                        java.io.FileOutputStream(part, append).use { output ->
                            val buffer = ByteArray(1 shl 16)
                            while (true) {
                                val read = input.read(buffer)
                                if (read <= 0) break
                                require(done + read <= 1024L * 1024 * 1024) { "更新包过大" }
                                output.write(buffer, 0, read)
                                done += read
                                onProgress(done, total)
                            }
                        }
                    }
                    if (asset.sha256.isNotBlank() &&
                        !asset.sha256.equals(com.framemark.native.product.sha256OfFile(part.path), ignoreCase = true)) {
                        part.delete()
                        lastError = "更新包校验失败（SHA-256 不符）"
                        false
                    } else true
                } finally {
                    connection.disconnect()
                }
            }.getOrElse { lastError = it.message ?: "下载失败"; false }
            if (downloaded) break
        }
        if (!downloaded) return lastError
        // 体积只是弱校验：发布清单里的 size 写错（例如复用上一版数字）不该让用户没法更新。
        // SHA-256 才是权威 —— 只要哈希对得上就接受，size 不符只记一条日志；
        // 清单没有 sha256 时才退回按大小拦截。
        val hasSha = asset.sha256.isNotBlank()
        if (!hasSha && asset.size > 0 && part.length() != asset.size) {
            part.delete()
            return "下载文件大小不符（${part.length()} != ${asset.size}）"
        }
        if (hasSha && asset.size > 0 && part.length() != asset.size) {
            com.framemark.native.product.FmLog.warn("UPDATE_SIZE_MISMATCH") {
                "len=${part.length()} declared=${asset.size}（sha256 已通过，按通过处理）"
            }
        }
        if (!part.renameTo(apk)) {
            part.copyTo(apk, overwrite = true)
            part.delete()
        }

        // Ordinary upgrades must match this installation. The bridge installs a distinct
        // package only when both the official package id and pinned certificate match.
        val pm = context.packageManager
        @Suppress("DEPRECATION")
        val archive = pm.getPackageArchiveInfo(apk.absolutePath, PackageManager.GET_SIGNATURES)
            ?: return "无法读取安装包签名"
        if (separateStable) {
            if (!BuildConfig.LEGACY_TRANSITION || !archive.isStable()) return "正式版身份校验失败，已拒绝安装"
        } else {
            @Suppress("DEPRECATION")
            val installed = pm.getPackageInfo(context.packageName, PackageManager.GET_SIGNATURES).signatures
            @Suppress("DEPRECATION")
            val signatures = archive.signatures
            if (archive.packageName != context.packageName || installed.isNullOrEmpty() ||
                signatures.isNullOrEmpty() || signatures.toSet() != installed.toSet()) {
                return "更新包与当前应用的包名或签名不一致，已拒绝安装"
            }
        }

        // 系统安装器兜底：OPPO/ColorOS 对 PackageInstaller 的确认页支持不可靠，
        // 统一交给系统安装器（ACTION_VIEW），所有 OEM 行为一致。
        val uri = androidx.core.content.FileProvider.getUriForFile(
            context,
            "${context.packageName}.exports",
            apk,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
        null
    }.getOrElse { "下载或安装失败：${it.message ?: it::class.simpleName ?: "未知错误"}" }
}

