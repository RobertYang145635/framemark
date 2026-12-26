package com.framemark.native.shell.canvas

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import com.framemark.native.catalog.model.LibraryCard
import com.framemark.native.shell.phone.PreviewGeo
import com.framemark.native.engine.contract.DesignSnapshot
import com.framemark.native.engine.contract.ImageRect
import com.framemark.native.shell.preview.NativeStagePreview
import com.framemark.native.engine.contract.OverlaySpec
import com.framemark.native.engine.contract.TextSlot

// Keep the native photo and border warm. Only committed changes request a new
// composite. During a gesture the local overlay draws on the clean background;
// never paint the new position over a stale copy of the same watermark.
@Composable
internal fun CanvasPreview(
    card: LibraryCard,
    design: DesignSnapshot,
    overlay: OverlaySpec?,
    path: String?,
    editor: CanvasEditor,
    onRendered: (Int, Int, ImageRect?) -> Unit,
    onFailed: ((String) -> Unit)? = null,
    content: @Composable (PreviewGeo, Boolean, List<TextSlot>) -> Unit,
) {
    val base = design.copy(layers = emptyList())
    var geo by remember(base, path) { mutableStateOf<PreviewGeo?>(null) }
    NativeStagePreview(
        card = card, design = base, photoPath = path, modifier = Modifier.fillMaxSize(),
        onRendered = { w, h, rect ->
            geo = PreviewGeo(w, h, rect)
            onRendered(w, h, rect)
        },
        onFailed = { onFailed?.invoke(it) },
    )
    val geometry = geo ?: return
    val hasArt = design.layers.isNotEmpty() || overlay != null
    val inputs = design to overlay
    var accepted by remember(hasArt, path) {
        mutableStateOf<Pair<DesignSnapshot, OverlaySpec?>?>(null)
    }
    val ready = inputs == accepted
    var rows by remember(path, hasArt) { mutableStateOf(emptyList<TextSlot>()) }
    if (hasArt) NativeStagePreview(
        card = card, design = design, photoPath = path, overlay = overlay, finalOnly = true,
        modifier = Modifier.fillMaxSize().drawWithContent {
            if (ready && !editor.previewing) drawContent()
        },
        onRendered = { _, _, _ -> accepted = inputs },
        onTextSlots = { _, _, slots -> rows = slots },
        onFailed = { editor.message = "水印预览失败，当前显示临时效果。请检查图片和文字。" },
    )
    content(geometry, hasArt && ready, rows)
}
