package com.framemark.native.ui.preview

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.foundation.shape.RoundedCornerShape
import com.framemark.native.theme.FmPalette
import com.framemark.native.theme.FmRadii
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.framemark.native.workflow.WorkflowEnv

private object PhotoThumbCache {
    private val entries = object : LinkedHashMap<String, ImageBitmap>(12, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ImageBitmap>?): Boolean =
            size > 16
    }

    fun get(key: String): ImageBitmap? = synchronized(entries) { entries[key] }

    fun put(key: String, bitmap: ImageBitmap) = synchronized(entries) { entries[key] = bitmap }
}

/**
 * Decodes a downscaled thumbnail for the photo strip / import hero. The platform
 * does the sampling (a 50 MP JPEG must never be decoded at full size); a missing
 * platform or an unreadable file falls back to the neutral placeholder.
 */
@Composable
fun PhotoThumbnail(
    path: String?,
    modifier: Modifier = Modifier,
    maxEdge: Int = 256,
    cornerRadius: Dp = FmRadii.tile,
    contentScale: ContentScale = ContentScale.Crop,
    contentDescription: String? = null,
    /** 缩略图占位底；按住看原图时传 false，让信箱留白露出舞台底色而不是白底。 */
    showBackdrop: Boolean = true,
) {
    val cacheKey = "$path@$maxEdge"
    // produceState restarts the producer on a key change, but keeps its value.
    // A reused row must never show the previous photo, even while decoding.
    val bitmap by androidx.compose.runtime.key(cacheKey) {
        produceState(initialValue = PhotoThumbCache.get(cacheKey), cacheKey) {
            if (value == null && path != null) {
                value = runCatching {
                    withContext(Dispatchers.Default) {
                        val bytes = WorkflowEnv.platform?.thumbnail(path, maxEdge) ?: return@withContext null
                        LibraryPreviewLoader.decode(bytes)
                    }
                }.getOrNull()?.also { PhotoThumbCache.put(cacheKey, it) }
            }
        }
    }

    val shape = RoundedCornerShape(cornerRadius)
    // WP-D1 §4.9: placeholder gradient is token-driven now (no hard-coded hex).
    val placeholder = Brush.linearGradient(
        listOf(FmPalette.surfaceMuted, FmPalette.track),
    )
    Box(
        modifier = modifier
            .clip(shape)
            .then(if (showBackdrop) Modifier.background(placeholder) else Modifier),
    ) {
        val ready = bitmap
        if (ready != null) {
            Image(
                bitmap = ready,
                // Never the raw path: `path` is the import copy, whose name is the
                // app's own (`user-<stamp>-<n>.jpg`). Callers pass the photo's label.
                contentDescription = contentDescription,
                contentScale = contentScale,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}
