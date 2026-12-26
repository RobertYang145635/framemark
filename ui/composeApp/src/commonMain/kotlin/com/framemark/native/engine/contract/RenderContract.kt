package com.framemark.native.engine.contract

import com.framemark.native.product.GalleryPublication

/** The image formats the export path can produce. */
enum class SampleFormat(val label: String, val extension: String) {
    Jpeg("JPG", "jpg"),
    Png("PNG", "png"),
    WebP("WebP", "webp"),
}

/** Structured export failure shown to the user; the code follows ARCH §7.2. */
class EngineFailure(
    val code: String,
    val userMessage: String,
    cause: Throwable? = null,
) : Exception("[$code] $userMessage", cause)


/**
 * The design inputs the engine actually consumes (render-v1 `design` object).
 *
 * [logoBrand] is the brand-picker key, not image bytes: resolving it to a logo
 * asset is platform work (the desktop reads it out of the runtime's logo set),
 * so the shared model stays free of any asset path.
 */
data class DesignSnapshot(
    val cardId: String,
    val styleId: String?,
    val params: Map<String, Any?>,
    val text: Map<String, Any?>,
    val logoBrand: String? = null,
    /** 自由画布图层；空列表就是普通模板，不影响任何既有卡的渲染。 */
    val layers: List<com.framemark.native.product.CanvasLayer> = emptyList(),
)

/** Axis-aligned rect in image pixels, top-left origin (see [NativeImage.photoRect]). */
data class ImageRect(
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
)

/**
 * Where a native render landed, plus the engine-reported duration.
 *
 * [photoRect] is the engine's photo draw box in **pixels of this image**
 * (top-left origin, same coordinate space as [width]×[height]), so the UI can
 * place an overlay relative to the photo without knowing the canvas scale.
 * Null when the platform/engine did not report it (desktop today).
 *
 * [photoSrc] is the region of the **source photo** the engine really sampled,
 * x/y/w/h in **display pixels** (the EXIF-applied frame the renderer lays the
 * photo out in, not the file's stored raster). It is the engine's own answer to
 * "which part of the photo survived the crop", so no caller has to re-derive the
 * crop and a pre-crop in Kotlin can never compound with it. Null when the engine
 * did not report it (an older binary); the export then falls back to the Kotlin
 * crop computation.
 */
data class NativeImage(
    val path: String,
    val width: Int,
    val height: Int,
    val ms: Long,
    val photoRect: ImageRect? = null,
    /** User-visible caveat about this render (e.g. a template-ratio crop). */
    val note: String? = null,
    /** Renderer-reported text rows in this image's pixel coordinate space. */
    val textSlots: List<TextSlot> = emptyList(),
    /** Source pixels the renderer sampled for the photo; see [NativeImage]'s class doc. */
    val photoSrc: ImageRect? = null,
    /**
     * Engine-reported `fit.source_canvas`: the finished canvas at the **photo's own
     * pixels**, i.e. exactly what "原尺寸" writes. Templates that crop the photo to
     * their own ratio make this differ from the photo size, so no caller can derive
     * it by dividing the preview's photo box. Null when the engine did not report it.
     */
    val canvasPx: Pair<Int, Int>? = null,
)

/**
 * render-v1 `overlay`: a user watermark drawn above the photo and below the
 * template's border/text. The rect is normalised to the photo draw box; the
 * image is contained and centred inside it and [opacity] multiplies its alpha.
 */
data class OverlaySpec(
    val path: String,
    val x: Float,
    val y: Float,
    val w: Float,
    val h: Float,
    val opacity: Float,
    /** Degrees clockwise around the dst centre; 0 keeps the legacy byte path. */
    val angle: Float = 0f,
)

/**
 * Platform renderer behind the frozen render-v1 contract. The desktop installs
 * an implementation that drives the native engine binaries; platforms without
 * one keep the placeholder workflow (the sheets keep saying 示例).
 */
interface NativeRenderApi {
    fun supports(cardId: String): Boolean

    /** False when the platform renders previews only (Android X1: no export encoder yet). */
    fun supportsExport(cardId: String): Boolean = supports(cardId)

    /** True when the export encoder can emit WebP (desktop E5 worker 0.2.0+). */
    fun supportsWebpExport(): Boolean = false

    /** A receipt records whether a committed file was also made visible in the system gallery. */
    val expectsGallery: Boolean get() = false

    suspend fun exportCommitted(
        path: String, previous: GalleryPublication? = null,
    ): GalleryPublication = GalleryPublication()

    suspend fun render(
        cardId: String,
        design: DesignSnapshot,
        mode: String,
        maxEdge: Int?,
        format: SampleFormat?,
        quality: Int?,
        longEdge: Int?,
        outputPath: String?,
        webpLossless: Boolean = true,
        overlay: OverlaySpec? = null,
        /**
         * Per-call photo override (batch pairing). Null keeps the current
         * [PhotoSelection]; EXIF/orientation rules apply to the override exactly
         * like a normally picked photo.
         */
        photoPath: String? = null,
        /**
         * True only for the bounded preview tier that tracks a pointer during a
         * drag. Engines may decode/render that frame from a reduced source, so it
         * must never be set for a final frame, an export or an evidence render.
         */
        interactive: Boolean = false,
    ): NativeImage
}
