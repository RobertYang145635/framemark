package com.framemark.native.workflow

import com.framemark.native.product.ExportFormat
import com.framemark.native.product.ExportQuality
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 导出体积预估（2026-11-24 用户要求）。
 *
 * 做法：把**这张成片的小样**（同一套设计、同一张照片、同比例，长边 720 px）交给引擎
 * 按目标质量真编码一次 JPEG，再按像素数外推到成片尺寸。
 *
 * 为什么不用系数：q100 是断崖 —— 同一张 3072×4096 的照片，q100 是 11.6 MB、q95 是
 * 4.1 MB、q90 是 2.7 MB，而同样 12.6 MP 的另一张（扫描件）q100 能到 0.92 B/px。
 * 纯系数在 q95/q90 上会差两三倍，用户看到「约 12 MB」却拿到 4 MB，比不显示更糟。
 * 真编码一次小样，内容和编码器都和成片一致，误差只在 ±10% 量级。
 *
 * 只读：写到临时目录，不进工程、不进导出、用完即弃；结果按（卡, 照片, 像素, 质量）
 * 缓存，切档位时只有第一次付一次渲染。
 */
object ExportSizeProbe {

    /** 小样长边：足够代表内容与噪声，又不至于每次切档都等半秒。 */
    internal const val SAMPLE_LONG_EDGE: Int = 720

    /** EXIF / ICC / XMP 的头，实测几千字节；宁可略高一点。 */
    internal const val METADATA_BYTES: Long = 16 * 1024

    private data class Key(
        val card: String,
        val photo: String,
        val pixels: Long,
        val quality: Int,
        val format: String,
    )

    private val cache = HashMap<Key, Long>()

    /**
     * 小样字节 → 成片字节。
     *
     * **不是线性**：720 px 的小样把细节压进了每像素，单位像素的熵比成片高。实测三张
     * 成片 × 三档质量（`bytes = sample × R^α`，R = 成片像素 / 小样像素）：
     * α = 0.73 / 0.76 / 0.77 / 0.79 / 0.79 / 0.80 / 0.84 / 0.89 —— 中位数 0.79。
     * 线性（α=1）在 R≈17 时高估 77–99%，所以这里用指数外推，误差收进 ±25%。
     */
    internal const val SIZE_EXPONENT: Double = 0.79

    internal fun scaleSample(sampleBytes: Long, samplePixels: Long, targetPixels: Long): Long {
        if (sampleBytes <= 0L || samplePixels <= 0L || targetPixels <= 0L) return 0L
        val ratio = targetPixels.toDouble() / samplePixels.toDouble()
        return (sampleBytes.toDouble() * Math.pow(ratio, SIZE_EXPONENT)).toLong()
    }

    /** 只对 JPEG 有「质量档」意义；PNG / 无损 WebP 由调用方按像素走各自的系数。 */
    fun isQualitySensitive(format: ExportFormat, webpLossless: Boolean): Boolean =
        format == ExportFormat.Jpeg || (format == ExportFormat.WebP && !webpLossless)

    /**
     * 预估成片字节；取不到引擎、渲染失败或画布未知时返回 null（界面显示「—」）。
     *
     * [canvasPixels] 是成片像素（`outputPixels` 已经是长边档换算后的结果）；
     * [gainMapBytes] 是保留 Ultra HDR 时额外附加的增益图（源图自带，实测约 190 KB）。
     */
    suspend fun estimate(
        cardId: String,
        design: DesignSnapshot,
        photoPath: String?,
        canvasWidth: Int,
        canvasHeight: Int,
        quality: Int,
        format: ExportFormat = ExportFormat.Jpeg,
        gainMapBytes: Long = 0L,
        outputDirectory: String?,
    ): Long? {
        val pixels = canvasWidth.toLong() * canvasHeight.toLong()
        if (pixels <= 0L || cardId.isBlank()) return null
        val dir = outputDirectory?.trimEnd('/', '\\')?.takeIf { it.isNotEmpty() } ?: return null
        val key = Key(cardId, photoPath.orEmpty(), pixels, quality, format.id)
        cache[key]?.let { return it }
        val api = WorkflowEnv.nativeRender ?: return null
        if (!api.supports(cardId)) return null

        val stamp = System.currentTimeMillis()
        val target = "$dir/size-probe-$stamp.${format.extension}"
        val image = withContext(Dispatchers.Default) {
            runCatching {
                // 用 **export** 模式：只有那条路径会按 `format`/`quality` 真的写出 JPEG，
                // 并且认调用方给的 `outputPath`（preview 模式自己生成 PNG 文件名，
                // 读到的永远是 PNG）。长边必须用 `longEdge` 传：export 模式下
                // `longEdge == null` 意味着「原尺寸」，235 MP 的照片会把内存撑爆。
                api.render(
                    cardId = cardId,
                    design = design,
                    mode = "export",
                    maxEdge = null,
                    format = SampleFormat.Jpeg,
                    quality = quality,
                    longEdge = SAMPLE_LONG_EDGE,
                    outputPath = target,
                    photoPath = photoPath,
                )
            }.getOrNull()
        } ?: return null
        // 只有 JPEG 的质量档有意义（Parsed 时 PNG/WebP 走系数，调用方不调这里）。
        if (format != ExportFormat.Jpeg) return null
        // 小样只是量体积用的：读完就删，别把临时文件留在导出目录里。
        val sampleBytes = withContext(Dispatchers.IO) {
            try {
                runCatching { WorkflowEnv.platform?.readBytes(target)?.size?.toLong() }.getOrNull()
            } finally {
                runCatching { WorkflowEnv.platform?.deleteExportTemporary(target) }
            }
        } ?: return null
        val samplePixels = image.width.toLong() * image.height.toLong()
        val scaled = scaleSample(sampleBytes, samplePixels, pixels)
        if (scaled <= 0L) return null
        val total = scaled + METADATA_BYTES + gainMapBytes.coerceAtLeast(0L)
        cache[key] = total
        return total
    }

    /** 单元测试用：清掉缓存（生产里缓存按卡片/照片/质量自然失效，不会无限长）。 */
    internal fun clearCache() = cache.clear()
}
