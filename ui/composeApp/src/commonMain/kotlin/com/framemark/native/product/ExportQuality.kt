package com.framemark.native.product

import kotlin.math.abs

/**
 * 导出画质三档（2026-11-24 用户定：100 / 95 / 90）。
 *
 * 以前 JPEG 质量写死 100：同一张 3072×4096 的照片，原图（≈q95、5.6 MB）经一次导出
 * 重编码变成 **11.6 MB** —— 用户看到的就是「加个水印体积翻倍」（实测 q100 重编码
 * 11,606,478 B，与导出文件只差 0.2%）。三档把选择权交回用户：
 * 存档用 100，日常 95（体积约为 q100 的三分之一、肉眼几乎无差），分享 90。
 *
 * 质量值本身仍是 [ExportSettings.quality]（引擎与 `local-export.properties` 都用 60–100
 * 的整数），这里只提供三档标签与最近档映射，避免出现第二套编码参数。
 */
enum class ExportQuality(val jpeg: Int, val label: String, val note: String) {
    Maximum(100, "高画质", "几乎不压缩 · 存档用"),
    // 不写死倍数：q95 的实际体积取决于编码器的色度采样（4:4:4 约减半、4:2:0 更小），
    // 界面上的具体数字由「预估体积」按真编码给出。
    Standard(95, "标准", "肉眼几乎无差 · 体积明显更小"),
    Compact(90, "省空间", "分享用 · 体积最小");

    companion object {
        /** 默认档：沿用既有行为（质量 100），升级不悄悄改用户的成片。 */
        val DEFAULT: ExportQuality = Maximum

        /** 三档之外的自定义值（桌面 `jpegQuality=86`）落到最近的一档。 */
        fun nearest(jpeg: Int): ExportQuality = entries.minByOrNull { abs(it.jpeg - jpeg) } ?: DEFAULT

        fun of(jpeg: Int): ExportQuality? = entries.firstOrNull { it.jpeg == jpeg }
    }
}
