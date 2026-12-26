package com.framemark.native.shell.desktop

import com.framemark.native.shell.canvas.CanvasCorner
import com.framemark.native.shell.canvas.CanvasEditor
import com.framemark.native.shell.canvas.CanvasHit
import com.framemark.native.shell.canvas.CanvasShape
import com.framemark.native.shell.canvas.canvasHit
import com.framemark.native.shell.canvas.paintDraft
import com.framemark.native.shell.canvas.rememberArtwork

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerIcon
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.input.pointer.isAltPressed
import androidx.compose.ui.input.pointer.isCtrlPressed
import androidx.compose.ui.input.pointer.isPrimaryPressed
import androidx.compose.ui.input.pointer.pointerHoverIcon
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import com.framemark.native.shell.phone.PreviewGeo
import com.framemark.native.engine.contract.TextSlot

private fun DrawScope.selection(shape: CanvasShape, unit: Float, hover: CanvasHit?, active: Boolean) {
    val points = CanvasCorner.entries.map { shape.corner(it, unit) }
    val accent = Color(0xFF2384FF)
    for (i in points.indices) {
        val a = points[i]
        val b = points[(i + 1) % 4]
        drawLine(Color.Black.copy(alpha = .55f), a, b, 2.5f * unit)
        drawLine(if (active) Color.White else Color.White.copy(alpha = .75f), a, b, 1.2f * unit)
    }
    if (active) points.forEachIndexed { index, p ->
        val over = hover?.id == shape.item.id && hover.corner == CanvasCorner.entries[index]
        val radius = (if (over) 6f else 4.5f) * unit
        drawCircle(Color.Black.copy(alpha = .5f), radius + 1.2f * unit, p)
        drawCircle(Color.White, radius, p)
        drawCircle(accent, radius - 1.6f * unit, p)
    }
}

/**
 * Keep hit testing, direct manipulation and the temporary local composite on
 * one coordinate system. The native composite takes over when its key matches.
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun DesktopCanvas(
    editor: CanvasEditor, geo: PreviewGeo, zoom: Float, nativeReady: Boolean, slots: List<TextSlot>,
) {
    var stage by remember { mutableStateOf(IntSize.Zero) }
    val unit = LocalDensity.current.density / zoom
    val artwork = rememberArtwork(editor, geo, stage, slots)
    val shapes = artwork.map { it.shape }
    val latest by rememberUpdatedState(shapes)
    var hover by remember { mutableStateOf<CanvasHit?>(null) }
    val focus = remember { FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(editor.focusStage) {
        if (editor.focusStage) {
            focus.requestFocus()
            editor.focusHandled()
        }
    }
    val cursor = when {
        hover?.corner != null -> PointerIcon.Crosshair
        hover != null -> PointerIcon.Hand
        else -> PointerIcon.Default
    }
    Canvas(
        Modifier.fillMaxSize().onSizeChanged { stage = it }.focusRequester(focus).focusable()
            .pointerInput(editor, unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        if (event.type == PointerEventType.Exit) hover = null
                        if (event.type == PointerEventType.Move && !event.buttons.isPrimaryPressed) {
                            hover = event.changes.firstOrNull()?.let { canvasHit(latest, editor.selected, it.position, unit) }
                        }
                    }
                }
            }
            .pointerHoverIcon(cursor)
            .pointerInput(editor, stage, unit) {
                var lastTap: String? = null
                var lastTime = 0L
                var lastPoint = Offset.Zero
                awaitEachGesture {
                    val down = awaitFirstDown()
                    if (down.type == PointerType.Mouse && !currentEvent.buttons.isPrimaryPressed) return@awaitEachGesture
                    val point = down.position
                    val hit = canvasHit(latest, editor.selected, point, unit, currentEvent.keyboardModifiers.isCtrlPressed)
                    if (hit == null) {
                        editor.select(null)
                        lastTap = null
                        return@awaitEachGesture // let the stage pan and double-click to fit
                    }
                    val shape = latest.firstOrNull { it.item.id == hit.id } ?: return@awaitEachGesture
                    down.consume()
                    focus.requestFocus()
                    editor.select(hit.id)
                    hover = hit
                    var moved = false
                    var ended = false
                    try {
                        while (true) {
                            val event = awaitPointerEvent()
                            val change = event.changes.firstOrNull { it.id == down.id } ?: break
                            if (change.isConsumed || event.changes.count { it.pressed } > 1) break
                            val delta = change.position - point
                            change.consume()
                            if (!moved && delta.getDistance() > 2f * unit) {
                                moved = true
                                lastTap = null
                                editor.begin()
                            }
                            if (moved) {
                                if (hit.corner != null) editor.preview(shape.resized(hit.corner, delta))
                                else {
                                    val move = shape.move(delta, if (event.keyboardModifiers.isAltPressed) 0f else 4f * unit)
                                    editor.preview(move.item, move)
                                }
                            }
                            if (!change.pressed) {
                                ended = true
                                if (moved) editor.finish()
                                else if (hit.corner == null && shape.item.isText) {
                                    if (hit.id == lastTap && change.uptimeMillis - lastTime in 0..viewConfiguration.doubleTapTimeoutMillis &&
                                        (point - lastPoint).getDistance() <= 6f * unit) {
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
        if (!nativeReady || editor.previewing) {
            clipRect { artwork.forEach { paintDraft(it) } }
        }
        val selected = shapes.find { it.item.id == editor.selected }
        val guide = editor.guides
        if (guide != null && selected != null) {
            val f = selected.frame
            val line = Color(0xFF17DEFF)
            guide.guideX?.let { drawLine(line, Offset(it, f.top), Offset(it, f.bottom), unit * 1.25f) }
            guide.guideY?.let { drawLine(line, Offset(f.left, it), Offset(f.right, it), unit * 1.25f) }
        }
        if (editor.textId == null) {
            if (selected != null) selection(selected, unit, hover, true)
            if (hover != null && !editor.previewing && hover?.id != editor.selected) {
                shapes.find { it.item.id == hover?.id }?.let { selection(it, unit, null, false) }
            }
        }
    }
}
