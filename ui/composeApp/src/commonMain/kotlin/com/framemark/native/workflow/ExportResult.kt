package com.framemark.native.workflow

import com.framemark.native.engine.contract.DesignSnapshot
import com.framemark.native.engine.contract.OverlaySpec
import com.framemark.native.product.ExportSettings
import com.framemark.native.product.GalleryPublication

/** Inputs associated with a completed file so actions stay on the right photo. */
data class ExportSource(
    val photoPath: String?,
    val design: DesignSnapshot,
    val settings: ExportSettings,
    val overlay: OverlaySpec?,
    val nameIndex: Int,
    val outputDirectory: String,
    val photoDisplayName: String?,
)

/** File commit and system-gallery publication are distinct results. */
data class ExportResult(
    val path: String,
    val fileName: String,
    val bytes: Int,
    val width: Int?,
    val height: Int?,
    val formatLabel: String,
    /** Rendering or encoding notes, independent of gallery status. */
    val note: String?,
    val source: ExportSource? = null,
    val gallery: GalleryPublication = GalleryPublication(),
    val outputSha256: String? = null,
)
