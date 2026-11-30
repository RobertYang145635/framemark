package com.framemark.native.product

import com.framemark.native.workflow.ExportSizeProbe

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * 三档画质（2026-11-24）与体积预估外推的契约。
 *
 * 背景数字来自真机：同一张 3072×4096 的照片，原图（≈q95）5.6 MB，导出后 11.6 MB ——
 * 因为导出固定 q100。三档就是为了把这件事交回用户，预估则必须在切档时跟着变。
 */
class ExportQualityTest {

    @Test
    fun theThreeTiersAreExactlyHundredNinetyFiveNinety() {
        assertEquals(listOf(100, 95, 90), ExportQuality.entries.map { it.jpeg })
        assertEquals(ExportQuality.Maximum, ExportQuality.DEFAULT)
        // 默认沿用既有行为：升级不会悄悄把用户的成片降到 95。
        assertEquals(100, ExportSettings().quality)
        assertEquals(ExportQuality.Maximum, ExportSettings().tier)
    }

    @Test
    fun anyCustomQualitySnapsToTheNearestTier() {
        assertEquals(ExportQuality.Maximum, ExportQuality.nearest(100))
        assertEquals(ExportQuality.Standard, ExportQuality.nearest(94))
        assertEquals(ExportQuality.Standard, ExportQuality.nearest(97))
        assertEquals(ExportQuality.Compact, ExportQuality.nearest(90))
        assertEquals(ExportQuality.Compact, ExportQuality.nearest(60))
        assertNull(ExportQuality.of(87))
    }

    @Test
    fun choosingATierWritesTheIntegerBack() {
        val compact = ExportSettings().withTier(ExportQuality.Compact)
        assertEquals(90, compact.quality)
        assertEquals(ExportQuality.Compact, compact.tier)
        // 其余字段一个都不动。
        assertEquals(ExportSettings().format, compact.format)
        assertEquals(ExportSettings().sizeMode, compact.sizeMode)
    }

    @Test
    fun theSampleScalesTheMeasureToTheFinishedCanvas() {
        // 720 px 小样 120_000 B → 3072×4096 的成片（12.58 MP）线性外推。
        val samplePixels = 720L * 960L
        val canvasPixels = 3072L * 4096L
        val scaled = ExportSizeProbe.scaleSample(120_000, samplePixels, canvasPixels)
        val ratio = canvasPixels.toDouble() / samplePixels.toDouble()
        val expected = (120_000.0 * Math.pow(ratio, ExportSizeProbe.SIZE_EXPONENT)).toLong()
        assertEquals(expected, scaled)
        // 线性外推会高估：指数必须小于 1（实测中位数 0.79）。
        assertTrue(scaled < (120_000.0 * ratio).toLong())
        // 退化输入不炸：返回 0，界面显示「—」。
        assertEquals(0L, ExportSizeProbe.scaleSample(0, samplePixels, canvasPixels))
        assertEquals(0L, ExportSizeProbe.scaleSample(120_000, 0, canvasPixels))
        assertEquals(0L, ExportSizeProbe.scaleSample(120_000, samplePixels, 0))
    }

    @Test
    fun theEstimateLabelStaysHonest() {
        assertEquals("—", formatExportBytes(0))
        assertEquals("1.0 KB", formatExportBytes(1024))
        assertEquals("4.1 MB", formatExportBytes(4_300_000))
        assertTrue(formatExportBytes(11_628_365).endsWith("MB"))
    }

    @Test
    fun onlyJpegAndLossyWebpHaveAQualityTierToEstimate() {
        assertTrue(ExportSizeProbe.isQualitySensitive(ExportFormat.Jpeg, webpLossless = true))
        assertTrue(ExportSizeProbe.isQualitySensitive(ExportFormat.WebP, webpLossless = false))
        assertFalse(ExportSizeProbe.isQualitySensitive(ExportFormat.Png, webpLossless = true))
        assertFalse(ExportSizeProbe.isQualitySensitive(ExportFormat.WebP, webpLossless = true))
        assertNotNull(ExportQuality.Standard.note)
    }

    private fun assertFalse(value: Boolean, message: String? = null) =
        assertTrue(!value, message)
}
