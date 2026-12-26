package com.framemark.native.product

/** Local output and visibility in the system gallery are separate facts. */
enum class GalleryStatus { LocalOnly, Unconfirmed, Published, Failed, Unsupported }

data class GalleryPublication(
    val status: GalleryStatus = GalleryStatus.LocalOnly,
    val uri: String? = null,
) {
    val published: Boolean get() = status == GalleryStatus.Published
    val retryable: Boolean get() = status == GalleryStatus.Failed || status == GalleryStatus.Unconfirmed

    init {
        require(uri == null || (published && uri.isNotBlank())) { "相册回执无效" }
    }
}
