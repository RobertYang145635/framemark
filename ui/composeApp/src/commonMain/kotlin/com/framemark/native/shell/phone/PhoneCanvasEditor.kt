package com.framemark.native.shell.phone

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.framemark.native.product.CanvasLayer
import com.framemark.native.shell.canvas.CanvasCorner
import com.framemark.native.shell.canvas.CanvasEditor
import com.framemark.native.shell.canvas.CanvasHit
import com.framemark.native.shell.canvas.CanvasShape
import com.framemark.native.shell.canvas.paintDraft
import com.framemark.native.shell.canvas.rememberArtwork
import com.framemark.native.engine.contract.TextSlot
import com.framemark.native.workflow.WatermarkSpec
import kotlin.math.abs

/** 归一化参照框在舞台像素里的位置与尺寸。 */
internal data class CanvasBox(val left: Float, val top: Float, val width: Float, val height: Float)

/** 舞台像素里的参照框；照片框缺失时返回 null（不退回整块画布，避免选中跑到边框外）。 */
internal fun canvasBoxOf(
    geo: PreviewGeo,
    stage: IntSize,
    reference: String,
): CanvasBox? {
    if (geo.w <= 0 || geo.h <= 0 || stage.width <= 0 || stage.height <= 0) return null
    val scale = minOf(stage.width.toFloat() / geo.w, stage.height.toFloat() / geo.h)
    if (!scale.isFinite() || scale <= 0f) return null
    val offsetX = (stage.width - geo.w * scale) / 2f
    val offsetY = (stage.height - geo.h * scale) / 2f
    val box = if (reference == "canvas") {
        CanvasBox(offsetX, offsetY, geo.w * scale, geo.h * scale)
    } else {
        val photo = geo.photoRect ?: return null
        CanvasBox(
            offsetX + photo.x * scale,
            offsetY + photo.y * scale,
            photo.w * scale,
            photo.h * scale,
        )
    }
    return box.takeIf { it.width > 1f && it.height > 1f }
}

/** A free position is not constrained to any preset's quadrant. */
internal fun canvasAnchor(spec: WatermarkSpec): Int {
    val current = spec.rect(spec.photoAspect)
    return (0..8).firstOrNull { index ->
        val at = spec.copy(anchor = index, dx = 0f, dy = 0f).rect(spec.photoAspect)
        abs(current[0] - at[0]) < .0001f && abs(current[1] - at[1]) < .0001f
    } ?: -1
}

internal data class CanvasAxis(val percent: Float, val travel: Float, private val origin: Float) {
    fun offsetAt(percent: Float) = (1f - travel) / 2 + travel * (percent.coerceIn(0f, 100f) / 100) - origin
}

internal fun canvasAxis(spec: WatermarkSpec, horizontal: Boolean): CanvasAxis {
    val i = if (horizontal) 0 else 1
    val axis = if (horizontal) spec.anchor % 3 else spec.anchor / 3
    val rect = spec.rect(spec.photoAspect)
    val box = spec.aabb(spec.photoAspect)
    val width = spec.width.coerceIn(WatermarkSpec.MIN_WIDTH, WatermarkSpec.MAX_WIDTH)
    val extent = if (horizontal) width else (width * spec.photoAspect / spec.aspect.coerceAtLeast(.01f)).coerceIn(.02f, 1f)
    val origin = when (axis) {
        0 -> WatermarkSpec.MARGIN + extent / 2
        2 -> 1f - WatermarkSpec.MARGIN - extent / 2
        else -> .5f
    }
    val travel = (1f - maxOf(box[i + 2], rect[i + 2])).coerceAtLeast(0f)
    val center = rect[i] + rect[i + 2] / 2
    val percent = if (travel > .0001f) 50f + (center - .5f) / travel * 100 else 50f
    return CanvasAxis(percent.coerceIn(0f, 100f), travel, origin)
}

// The hit area follows the visible ink. Keep the centre of even a tiny mark
// available for moving, and enlarge its four corner targets outwards.
internal fun phoneCanvasHit(
    shapes: List<CanvasShape>, selected: String?, point: Offset, unit: Float,
): CanvasHit? {
    val active = shapes.find { it.item.id == selected }
    val exact = shapes.lastOrNull { it.contains(point) }
    if (active != null) {
        val corner = CanvasCorner.entries.minBy { (active.corner(it, unit) - point).getDistanceSquared() }
        val distance = (active.corner(corner, unit) - point).getDistance()
        val center = (active.ink.center - point).getDistance()
        val onOther = exact != null && exact != active && !active.contains(point)
        if (center > unit * 10f && distance <= unit * (if (onOther) 8f else 18f)) {
            return CanvasHit(active.item.id, corner)
        }
        if (active.contains(point)) return CanvasHit(active.item.id)
    }
    if (exact != null) return CanvasHit(exact.item.id)
    return shapes.asReversed().filter { shape ->
        val d = point - shape.ink.center
        (abs(d.x) <= maxOf(shape.bounds.width / 2, 22f * unit) &&
            abs(d.y) <= maxOf(shape.bounds.height / 2, 22f * unit)) && shape.contains(point, 22f * unit)
    }.minByOrNull { (it.ink.center - point).getDistanceSquared() }?.let { CanvasHit(it.item.id) }
}

internal fun pinchCanvasItem(shape: CanvasShape, start: Offset, span: Float, a: Offset, b: Offset): CanvasLayer {
    val scaled = shape.scale((b - a).getDistance() / span.coerceAtLeast(1f))
    return CanvasShape(scaled, shape.frame, shape.inkAspect).move((a + b) / 2f - start).item
}

@Composable
internal fun PhoneCanvasEditor(
    editor: CanvasEditor, geo: PreviewGeo, stage: IntSize, zoom: Float, nativeReady: Boolean, slots: List<TextSlot>,
    anchors: @Composable BoxScope.() -> Unit = {},
) {
    val unit = LocalDensity.current.density / zoom.coerceAtLeast(1f)
    val artwork = rememberArtwork(editor, geo, stage, slots)
    val shapes = artwork.map { it.shape }
    val latest by rememberUpdatedState(shapes)
    Box(
        Modifier.fillMaxSize().pointerInput(editor, stage, unit) {
            var lastTap: String? = null
            var lastTime = 0L
            var lastPoint = Offset.Zero
            awaitEachGesture {
                // A nine-grid shortcut can coincide with the mark itself. Claim
                // the ink before its child hit target sees the down event.
                val down = awaitFirstDown(pass = PointerEventPass.Initial)
                val point = down.position
                val hit = phoneCanvasHit(latest, editor.selected, point, unit)
                if (hit == null) {
                    lastTap = null
                    // A tap outside deselects. A pinch or pan in the empty area
                    // belongs to the stage and keeps the current selection.
                    while (true) {
                        val event = awaitPointerEvent()
                        val c = event.changes.singleOrNull() ?: break
                        if ((c.position - point).getDistance() > viewConfiguration.touchSlop / zoom) break
                        if (!c.pressed) {
                            editor.select(null)
                            break
                        }
                    }
                    return@awaitEachGesture
                }
                val original = latest.firstOrNull { it.item.id == hit.id } ?: return@awaitEachGesture
                down.consume()
                editor.select(hit.id)
                var moved = false
                var ended = false
                var pinch: CanvasShape? = null
                var pinchCenter = Offset.Zero
                var span = 0f
                try {
                    while (true) {
                        val event = awaitPointerEvent(PointerEventPass.Initial)
                        if (event.changes.any { it.isConsumed }) break
                        val change = event.changes.firstOrNull { it.id == down.id } ?: break
                        val fingers = event.changes.filter { it.pressed }
                        event.changes.forEach { it.consume() }
                        if (fingers.size > 2) break
                        if (fingers.size == 2) {
                            val a = fingers[0].position
                            val b = fingers[1].position
                            if (pinch == null) {
                                if (!moved) editor.begin()
                                moved = true
                                lastTap = null
                                pinch = original.copy(item = editor.current ?: original.item)
                                span = (a - b).getDistance()
                                pinchCenter = (a + b) / 2f
                            }
                            editor.preview(pinchCanvasItem(pinch, pinchCenter, span, a, b))
                            continue
                        }
                        if (pinch != null) {
                            editor.finish()
                            ended = true
                            break
                        }
                        val delta = change.position - point
                        if (!moved && delta.getDistance() > 4f * unit) {
                            moved = true
                            lastTap = null
                            editor.begin()
                        }
                        if (moved) {
                            if (hit.corner != null) editor.preview(original.resized(hit.corner, delta))
                            else {
                                val move = original.move(delta, 3f * unit)
                                editor.preview(move.item, move)
                            }
                        }
                        if (!change.pressed) {
                            ended = true
                            if (moved) editor.finish()
                            else if (hit.corner == null && original.item.isText) {
                                if (hit.id == lastTap && change.uptimeMillis - lastTime in 0..viewConfiguration.doubleTapTimeoutMillis &&
                                    (point - lastPoint).getDistance() <= 18f * unit) {
                                    lastTap = null
                                    editor.editText()
                                } else {
                                    lastTap = hit.id
                                    lastTime = change.uptimeMillis
                                    lastPoint = point
                                }
                            } else lastTap = null
                            break
                        }
                    }
                } finally {
                    if (moved && !ended) editor.cancel()
                }
            }
        },
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (!nativeReady || editor.previewing) {
                val picture = canvasBoxOf(geo, stage, "canvas")
                if (picture != null) clipRect(
                    picture.left, picture.top, picture.left + picture.width, picture.top + picture.height,
                ) { artwork.forEach { paintDraft(it) } }
            }
            val selected = shapes.firstOrNull { it.item.id == editor.selected } ?: return@Canvas
            if (editor.textId != null) return@Canvas
            val guide = editor.guides
            val f = selected.frame
            val accent = Color(0xFF77E4C0)
            guide?.guideX?.let { drawLine(accent, Offset(it, f.top), Offset(it, f.bottom), unit) }
            guide?.guideY?.let { drawLine(accent, Offset(f.left, it), Offset(f.right, it), unit) }
            val points = CanvasCorner.entries.map { selected.corner(it, unit) }
            points.forEachIndexed { i, p ->
                val q = points[(i + 1) % points.size]
                drawLine(Color.Black.copy(alpha = 0.52f), p, q, 2.4f * unit)
                drawLine(Color.White, p, q, 1.2f * unit)
            }
            points.forEach { p ->
                drawCircle(Color.Black.copy(alpha = 0.48f), unit * 6.8f, p)
                drawCircle(Color.White, unit * 5.8f, p)
                drawCircle(Color(0xFF246B56), unit * 3.9f, p)
            }
        }
        anchors()
    }
}
