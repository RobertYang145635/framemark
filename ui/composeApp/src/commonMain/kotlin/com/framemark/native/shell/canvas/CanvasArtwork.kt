package com.framemark.native.shell.canvas

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import com.framemark.native.workflow.WorkflowEnv
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import com.framemark.native.ui.preview.LibraryPreviewLoader
import com.framemark.native.product.Base64Codec
import com.framemark.native.shell.phone.PreviewGeo
import com.framemark.native.shell.phone.canvasBoxOf
import com.framemark.native.engine.contract.TextSlot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class Artwork(
    val shape: CanvasShape,
    val bitmap: ImageBitmap? = null,
    val layout: TextLayoutResult? = null,
)

internal fun TextMeasurer.canvasText(
    content: String, em: androidx.compose.ui.unit.TextUnit, weight: Int?, family: String?,
): TextLayoutResult {
    val w = (weight ?: 500).coerceIn(1, 1000)
    val font = if (family == null || family == "Inter") WorkflowEnv.platform?.canvasTypeface(content, w) else null
    return measure(AnnotatedString(content.ifEmpty { " " }),
        style = TextStyle(fontSize = em, fontFamily = font, fontWeight = FontWeight(w)), softWrap = false, maxLines = 1)
}

@Composable
internal fun rememberArtwork(
    editor: CanvasEditor, geo: PreviewGeo, stage: IntSize, textSlots: List<TextSlot>,
): List<Artwork> {
    val shown = editor.shown ?: return emptyList()
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val em = with(density) { 96f.toSp() }
    var sequence = 0
    return shown.canvasItems().mapNotNull { layer ->
        val box = canvasBoxOf(geo, stage, layer.reference) ?: return@mapNotNull null
        val frame = Rect(box.left, box.top, box.left + box.width, box.top + box.height)
        if (layer.w <= 0f || layer.h <= 0f) return@mapNotNull null
        key(layer.id) {
            if (layer.isText) {
                val content = layer.text.orEmpty()
                val row = textSlots.getOrNull(sequence++)?.takeIf { it.text == content && it.w > 0 }
                val layout = remember(measurer, content, em, layer.weight, layer.font) {
                    measurer.canvasText(content, em, layer.weight, layer.font)
                }
                val measured = row?.fontSize?.takeIf { it > 0 }?.let { (row.w / it).toFloat() }
                    ?: (layout.size.width / 96f).coerceAtLeast(0.3f)
                editor.rememberAspect(layer.id, measured)
                Artwork(CanvasShape(layer, frame, measured), layout = layout)
            } else {
                val mark = shown.overlay?.asset?.takeIf { layer.id == SIGNATURE }
                val url = layer.dataUrl
                val bitmap by key(mark?.sha256, url) {
                    produceState<ImageBitmap?>(null, mark?.sha256, url) {
                        value = withContext(Dispatchers.Default) {
                            runCatching {
                                val bytes = mark?.bytes ?: Base64Codec.decode(requireNotNull(url).substringAfter(','))
                                LibraryPreviewLoader.decode(bytes)
                            }.getOrNull()
                        }
                    }
                }
                val aspect = mark?.aspect ?: bitmap?.let { it.width.toFloat() / it.height }
                if (aspect != null) editor.rememberAspect(layer.id, aspect)
                Artwork(CanvasShape(layer, frame, aspect), bitmap)
            }
        }
    }
}

internal fun DrawScope.paintDraft(art: Artwork) {
    val r = art.shape.ink
    val item = art.shape.item
    val alpha = item.opacity.coerceIn(0f, 1f)
    val bitmap = art.bitmap
    val text = art.layout
    if (bitmap != null) {
        withTransform({
            rotate(item.rotation, r.center)
            translate(r.left, r.top)
            scale(r.width / bitmap.width, r.height / bitmap.height, Offset.Zero)
        }) {
            drawImage(bitmap, alpha = alpha, filterQuality = FilterQuality.Medium)
        }
    } else if (text != null && !item.text.isNullOrBlank()) {
        val color = item.color?.removePrefix("#")?.takeIf { it.length == 6 }?.toLongOrNull(16)
            ?.let { Color(0xff000000L or it) } ?: Color.White
        withTransform({
            // Keep the default middle-baseline correction in sync with fonts.rs.
            translate(r.left, r.center.y - (text.size.height / 192f + .08f) * r.height)
            scale(r.width / text.size.width.coerceAtLeast(1), r.height / 96f, Offset.Zero)
        }) {
            drawText(text, color = color.copy(alpha = alpha), topLeft = Offset.Zero)
        }
    }
}
