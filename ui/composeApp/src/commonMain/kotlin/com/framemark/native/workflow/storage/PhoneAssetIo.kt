package com.framemark.native.workflow.storage

/**
 * Platform reads the phone project needs beyond [com.framemark.native.product.ProductFileSystem]: the raw bytes
 * and pixel size of a watermark asset, and the display size of a photo. Android
 * installs a real implementation; a platform without one falls back to what the
 * picker already reported and keeps working.
 */
interface PhoneAssetIo {
    fun readBytes(path: String): ByteArray?

    /** `[width, height]` of the file, or null when it cannot be decoded. */
    fun imageBounds(path: String): IntArray?

    /** `[width, height, orientation]` after EXIF rotation, or null. */
    fun photoMeta(path: String): IntArray? = imageBounds(path)?.let { intArrayOf(it[0], it[1], 1) }

    fun fingerprint(path: String): String? = null

    /**
     * 照片自己的拍摄时间（`yyyy-MM-dd HH:mm:ss`），导出命名用。平台读不到就返回
     * null —— 命名会退回当前时钟，界面负责说明这一点。
     */
    fun capturedAt(path: String): String? = null
}
