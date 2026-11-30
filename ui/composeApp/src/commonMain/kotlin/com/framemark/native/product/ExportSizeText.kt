package com.framemark.native.product

import kotlin.math.round

/**
 * 「约 4.1 MB」里的那个数字。手机导出面板与桌面导出对话框共用同一份文案。
 *
 * 放在 `product`（层序最底层之一）：`shell-phone` 与 `shell-desktop` 同属第 4 层，
 * 互相 import 会被 ARCH1 的层向规则挡住，所以这句格式化不能住在任何一个 shell 里。
 */
fun formatExportBytes(bytes: Long): String {
    if (bytes <= 0L) return "—"
    val kb = bytes / 1024.0
    return if (kb >= 1024) {
        val mb = round(kb / 1024.0 * 10) / 10.0
        "$mb MB"
    } else {
        val rounded = round(kb * 10) / 10.0
        "$rounded KB"
    }
}
