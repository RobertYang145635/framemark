package com.framemark.native.catalog

import com.framemark.native.catalog.model.LibraryCard
import com.framemark.native.resources.Res
import org.jetbrains.compose.resources.ExperimentalResourceApi

/** The encoded resource can be read without starting Compose or its thumbnail cache. */
internal object PreviewAssets {
    @OptIn(ExperimentalResourceApi::class)
    suspend fun loadBytes(card: LibraryCard): ByteArray {
        require(card.previewFile.isNotBlank()) { "no preview row for ${card.id}" }
        return Res.readBytes("files/previews/" + card.previewFile)
    }
}
